package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.MediaStoreModule
import de.connect2x.trixnity.client.media
import de.connect2x.trixnity.client.media.MediaStore
import de.connect2x.trixnity.client.media.PlatformMedia
import de.connect2x.trixnity.clientserverapi.model.media.FileTransferProgress
import de.connect2x.trixnity.utils.ByteArrayFlow
import de.connect2x.trixnity.utils.toByteArray
import de.connect2x.trixnity.utils.toByteArrayFlow
import io.github.kangqiovo.rinlo.chat.ChatCacheRange
import io.github.kangqiovo.rinlo.chat.ChatStoragePreview
import io.github.kangqiovo.rinlo.chat.ChatStorageResult
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.koin.dsl.module

/** The session sends only SDK-encrypted payloads through this store. No clear temporary file API. */
internal class CiphertextChatMediaStore(
    private val directory: File,
    private val freeBytes: () -> Long = { directory.usableSpace },
) : MediaStore {
    @Volatile
    internal var receipts: DownloadReceipts? = null
    // A slow HTTP body must not hold the lock needed by local reads. Only one part file is
    // staged at a time. Logout, upload moves and explicit removals remain ordered with writes.
    private val writer = Mutex()
    private val mutex = Mutex()
    private class Version {
        var accesses = 0L
        var opened = 0
        var awaitingOpen = 0L
        var reservedUntil: Long? = null
        fun busy(protectRecentReads: Boolean = true): Boolean =
            opened > 0 || (protectRecentReads || awaitingOpen > 0) &&
                reservedUntil?.let { it - System.nanoTime() > 0L } == true
    }
    private val versions = mutableMapOf<File, Version>()
    private val storeIdentity = Any()
    private val writing = mutableMapOf<File, Int>()
    private class Ticket(val file: File, val attributes: BasicFileAttributes, val version: Version) {
        val accesses = version.accesses
    }
    private class Confirmation(val owner: Any, val matches: List<Ticket>) {
        var consumed = false
    }

    private val uploads = File(directory, "queued")
    private val downloads = File(directory, "received")
    private val integrityScratch = File(directory, ChatFileIntegrityDirectory)

    override suspend fun init(coroutineScope: CoroutineScope) = withContext(Dispatchers.IO) {
        for (folder in listOf(directory, uploads, downloads, integrityScratch)) {
            check(folder.canonicalFile == folder.absoluteFile)
            check(folder.isDirectory || folder.mkdir())
        }
        for (folder in listOf(uploads, downloads, integrityScratch)) {
            folder.listFiles().orEmpty().filter(::isStagingFile).forEach { it.delete() }
        }
    }

    enum class Prefetch { CACHED, AVAILABLE, SKIP }

    // A speculative hit is not an open. Don't update LRU time, acquire a read reservation
    // or invalidate a user's pending cleanup just because a chat became visible.
    suspend fun prefetchStatus(url: String, size: Long): Prefetch = withContext(Dispatchers.IO) {
        val target = mediaFile(url)
        if (target.parentFile != downloads || size !in 1L..AutoCacheFileLimit) return@withContext Prefetch.SKIP
        if (isMediaFile(target)) return@withContext Prefetch.CACHED
        // One verified snapshot and one staged cache file. Recheck after the network read.
        if (freeBytes() < ChatMediaDiskReserve + 2 * size || !hasReceiveRoom(size)) Prefetch.SKIP else Prefetch.AVAILABLE
    }

    private fun hasReceiveRoom(size: Long) = files(downloads).sumOf(File::length) <= ReceivedCapacity - size

    override suspend fun addMedia(url: String, content: ByteArrayFlow) {
        write(url, content, prefetchSize = null)
    }

    suspend fun storePrefetched(url: String, size: Long, content: ByteArrayFlow): Boolean {
        require(url.startsWith("mxc://") && size in 1L..AutoCacheFileLimit)
        return write(url, content, prefetchSize = size)
    }

    /** An inline image can be larger than the file prefetch limit. Never evict on scroll. */
    suspend fun storeInlineImage(url: String, ciphertext: ByteArray): Boolean {
        require(url.startsWith("mxc://") && ciphertext.size in 1..ChatImageLimit)
        return write(url, ciphertext.toByteArrayFlow(), prefetchSize = ciphertext.size.toLong())
    }

    private suspend fun write(url: String, content: ByteArrayFlow, prefetchSize: Long?): Boolean = withContext(Dispatchers.IO) {
        val target = mediaFile(url)
        mutex.withLock { writing[target] = (writing[target] ?: 0) + 1 }
        try {
            writer.withLock {
                if (prefetchSize != null) {
                    // Only this writer can grow the cache. Explicit opens may have filled it
                    // while we were downloading. Skip instead of evicting an offline original.
                    if (isMediaFile(target)) return@withLock true
                    if (freeBytes() < ChatMediaDiskReserve + prefetchSize || !hasReceiveRoom(prefetchSize)) {
                        return@withLock false
                    }
                }
                if (!stageMedia(target, content, prefetchSize)) return@withLock false
                // An upload can be renamed to an MXC URL before the sending transaction
                // finishes. Only bytes actually downloaded from Matrix get a receipt.
                if (target.parentFile == downloads) {
                    try {
                        cacheAttributes(target)?.fileKey()?.let { receipts?.record(target.name, it.toString(), url) }
                    } catch (_: IOException) {
                        // An unindexed cache entry remains usable and is never auto-removed.
                    }
                }
                true
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    val remaining = writing.getValue(target) - 1
                    if (remaining == 0) writing.remove(target) else writing[target] = remaining
                }
            }
        }
    }

    private suspend fun stageMedia(target: File, content: ByteArrayFlow, prefetchSize: Long?): Boolean {
        val folder = checkNotNull(target.parentFile)
        if (folder.canonicalFile != folder.absoluteFile) throw MediaUnavailable()
        val queued = if (folder == uploads) MediaBudget(files(uploads).filter { it != target }, QueuedCapacity) else null
        val partial = File.createTempFile("stage-", ".part", folder)
        var size = 0L
        try {
            partial.outputStream().buffered().use { output ->
                val space = MediaSpaceCheck(output::flush, freeBytes)
                content.collect { bytes ->
                    currentCoroutineContext().ensureActive()
                    val next = size + bytes.size
                    if (next > (prefetchSize ?: ChatFileLimit) || queued?.fits(next) == false) throw MediaUnavailable()
                    space.beforeWrite(size, bytes.size)
                    output.write(bytes)
                    size = next
                }
            }
            mutex.withLock {
                currentCoroutineContext().ensureActive()
                if (folder.canonicalFile != folder.absoluteFile) throw MediaUnavailable()
                // Another writer can consume space even after the last chunk. Check after
                // closing the staging stream, before evicting an offline copy or replacing it.
                if (freeBytes() < ChatMediaDiskReserve) throw MediaUnavailable()
                if (prefetchSize != null && size != prefetchSize) return false
                commitMedia(partial, target, size, allowEviction = prefetchSize == null && folder == downloads)
            }
            return true
        } catch (failure: MediaUnavailable) {
            if (prefetchSize == null) throw failure
            return false
        } finally {
            partial.delete()
        }
    }

    override suspend fun getMedia(url: String): PlatformMedia? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = mediaFile(url)
            if (!isMediaFile(file)) return@withLock null
            val length = file.length()
            if (length > ChatFileLimit) {
                if (file.parentFile == downloads) remove(file)
                return@withLock null
            }
            file.setLastModified(System.currentTimeMillis())
            val version = versions.getOrPut(file) { Version() }
            version.accesses++
            // The SDK can request a stream before collecting it. Protect the handoff,
            // but a cache-only existence check must not pin the object indefinitely.
            version.reservedUntil = System.nanoTime() + 15_000_000_000L
            version.awaitingOpen++
            var firstOpen = true
            val stream = flow {
                val opened = mutex.withLock {
                    if (versions[file] !== version || !isMediaFile(file)) throw MediaUnavailable()
                    file.inputStream().also {
                        // Collecting one flow twice must not consume a different reader's handoff.
                        if (firstOpen) {
                            version.awaitingOpen--
                            firstOpen = false
                        }
                        version.opened++
                        version.accesses++
                    }
                }
                try {
                    opened.buffered().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var size = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            size += count
                            if (size > ChatFileLimit) throw MediaUnavailable()
                            emit(buffer.copyOf(count))
                        }
                    }
                } finally {
                    withContext(NonCancellable) { mutex.withLock { version.opened-- } }
                }
            }.flowOn(Dispatchers.IO)
            CiphertextPlatformMedia(stream, length) {
                // A second reader can finish checking an old inode after a clean re-download.
                mutex.withLock {
                    if (file.parentFile == downloads && versions[file] === version && isMediaFile(file)) remove(file)
                }
            }
        }
    }

    // A snapshot is tied to this live SDK owner. Staging files, exports and
    // integrity scratch are not part of either counter or the deletion allowlist.
    suspend fun inspect(range: ChatCacheRange, databaseBytes: Long? = null): ChatStoragePreview = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - range.days * 86_400_000L
        val matches = mutableListOf<Ticket>()
        var received = 0L
        var queued = 0L
        for (folder in listOf(uploads, downloads)) {
            if (!folder.isDirectory || folder.canonicalFile != folder.absoluteFile) throw MediaUnavailable()
            val entries = folder.listFiles() ?: throw MediaUnavailable()
            // Do not wait behind an HTTP body or hold the readers lock for a whole directory.
            for (file in entries) {
                currentCoroutineContext().ensureActive()
                mutex.withLock {
                    val attrs = cacheAttributes(file) ?: return@withLock
                    if (folder == uploads) {
                        queued += attrs.size()
                        return@withLock
                    }
                    received += attrs.size()
                    if (file in writing || range.days > 0 && attrs.lastModifiedTime().toMillis() > cutoff) return@withLock
                    val version = versions.getOrPut(file) { Version() }
                    if (!version.busy()) matches.add(Ticket(file, attrs, version))
                }
            }
        }
        ChatStoragePreview(received, queued, matches.sumOf { it.attributes.size() }, matches.size, range,
            Confirmation(storeIdentity, matches), accountDatabaseBytes = databaseBytes)
    }

    suspend fun clear(preview: ChatStoragePreview, current: () -> Boolean): ChatStorageResult =
        clearConfirmed(preview, null, current)

    private suspend fun clearConfirmed(
        preview: ChatStoragePreview, pass: ReceivedArchivePass?, current: () -> Boolean,
    ): ChatStorageResult =
        withContext(Dispatchers.IO) {
            val plan = preview.confirmation as? Confirmation ?: throw MediaUnavailable()
            mutex.withLock {
                if (plan.owner !== storeIdentity || plan.consumed || !current()) throw MediaUnavailable()
                plan.consumed = true
            }
            var bytes = 0L
            var count = 0
            for (ticket in plan.matches) {
                currentCoroutineContext().ensureActive()
                mutex.withLock {
                    val file = ticket.file
                    if (file.parentFile != downloads || file in writing || versions[file] !== ticket.version ||
                        ticket.version.accesses != ticket.accesses || ticket.version.busy()) return@withLock
                    val attrs = cacheAttributes(file) ?: return@withLock
                    val before = ticket.attributes
                    if (attrs.fileKey() != before.fileKey() || attrs.size() != before.size() ||
                        attrs.lastModifiedTime() != before.lastModifiedTime()) return@withLock
                    currentCoroutineContext().ensureActive()
                    if (!current()) throw MediaUnavailable()
                    if (remove(file)) {
                        bytes += attrs.size()
                        count++
                    }
                }
            }
            ChatStorageResult(bytes, count, plan.matches.size - count).also { result ->
                // No suspension between a successful unlink and the single-ticket checkpoint.
                pass?.record(plan.matches.single().file.name, result, temporaryFailure = false)
            }
        }

    /** An authenticated remote check must succeed before each automatic cache eviction.
     * Reuse the manual cleanup's last-moment owner, inode, reader and writer checks. */
    suspend fun archive(
        range: ChatCacheRange,
        current: () -> Boolean,
        pass: ReceivedArchivePass = ReceivedArchivePass(),
        available: suspend (String, Long) -> Boolean?,
    ): ChatStorageResult = withContext(Dispatchers.IO) {
        require(range == ChatCacheRange.MONTH || range == ChatCacheRange.WEEK)
        check(!pass.complete)
        val preview = inspect(range)
        val matches = (preview.confirmation as Confirmation).matches.sortedBy { it.file.name }
        val sources = receipts?.read().orEmpty()
        var consecutiveFailures = 0
        var probes = 0
        for (ticket in matches) {
            currentCoroutineContext().ensureActive()
            if (!current()) throw MediaUnavailable()
            val name = ticket.file.name
            if (name <= pass.after) continue
            if (probes >= 120 || consecutiveFailures >= 3) return@withContext pass.result
            val receipt = sources[name]
            val size = ticket.attributes.size()
            if (receipt == null || ticket.attributes.fileKey()?.toString() != receipt.fileKey ||
                !receipt.url.startsWith("mxc://") || mediaFile(receipt.url) != ticket.file) {
                pass.record(name, null, temporaryFailure = false)
                continue
            }
            probes++
            val confirmed = available(receipt.url, size)
            currentCoroutineContext().ensureActive()
            if (!current()) throw MediaUnavailable()
            consecutiveFailures = if (confirmed == null) consecutiveFailures + 1 else 0
            if (confirmed != true) {
                pass.record(name, null, temporaryFailure = confirmed == null)
                continue
            }
            val single = ChatStoragePreview(size, 0L, size, 1, range, Confirmation(storeIdentity, listOf(ticket)))
            clearConfirmed(single, pass, current)
        }
        pass.complete = true
        pass.result
    }

    private fun cacheAttributes(file: File): BasicFileAttributes? {
        if (!isMediaFile(file)) return null
        return Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            .takeIf { it.isRegularFile && !it.isSymbolicLink }
    }

    private suspend fun mutate(block: () -> Unit) = withContext(Dispatchers.IO) {
        writer.withLock { mutex.withLock { block() } }
    }

    override suspend fun changeMediaUrl(oldUrl: String, newUrl: String) = mutate {
        val original = mediaFile(oldUrl)
        require(original.parentFile == uploads && isMediaFile(original) && original.length() <= ChatFileLimit)
        val target = mediaFile(newUrl)
        require(target.parentFile == downloads)
        commitMedia(original, target, original.length(), allowEviction = true)
    }

    override suspend fun deleteMedia(url: String) = mutate {
        mediaFile(url).takeIf(::isMediaFile)?.let(::remove)
    }

    override suspend fun deleteAll() = mutate {
        (files(uploads) + files(downloads) + integrityScratch.listFiles().orEmpty().filter(::isStagingFile))
            .forEach { remove(it) }
        versions.clear()
    }

    private fun remove(file: File): Boolean {
        versions.remove(file)
        return file.delete()
    }

    override suspend fun getAvailableSpace(): Long = withContext(Dispatchers.IO) { freeBytes() }

    private fun mediaFile(url: String): File {
        val folder = when {
            url.startsWith("upload://") -> uploads
            url.startsWith("mxc://") -> downloads
            else -> throw MediaUnavailable()
        }
        if (!folder.isDirectory || folder.canonicalFile != folder.absoluteFile) throw MediaUnavailable()
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return File(folder, digest.toHexString())
    }

    /** Both files already occupy disk space. Hold both locks from the budget check through
     * the atomic rename and LRU cleanup, so a failed rename never costs an offline copy. */
    private fun commitMedia(source: File, target: File, size: Long, allowEviction: Boolean) {
        fun publish() {
            Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            versions.remove(source)
            versions.remove(target)
        }
        if (!allowEviction) return publish()
        val received = files(downloads).filter { it != target }
        val budget = MediaBudget(received, ReceivedCapacity)
        if (budget.fits(size)) return publish()
        // Both callers hold the writer and cache locks. Reserve pending handoffs, active
        // readers and replacements, but allow a burst of large completed reads to rotate.
        val candidates = received.mapNotNull { file ->
            if (file in writing || versions[file]?.busy(protectRecentReads = false) == true) return@mapNotNull null
            cacheAttributes(file)?.takeIf { it.size() > 0 }?.let { file to it }
        }
        // Don't evict unrelated offline copies when the new item cannot fit anyway.
        val protected = received - candidates.mapTo(mutableSetOf()) { it.first }
        if (!MediaBudget(protected, ReceivedCapacity).fits(size)) throw IOException("Chat media cache is full")
        val oldestFirst = candidates.sortedBy { it.second.lastModifiedTime() }
        publish()
        for ((file, attrs) in oldestFirst) {
            if (remove(file)) budget.remove(attrs.size())
            if (budget.fits(size)) return
        }
        // The URL has committed even if the filesystem subsequently refused an unlink.
        // Charge surviving files to the next budget check instead of retrying a moved upload.
    }

    private fun files(folder: File) = folder.listFiles()?.filter(::isMediaFile) ?: throw MediaUnavailable()
    private fun isMediaFile(file: File) = MediaName.matches(file.name) && file.canonicalFile == file.absoluteFile && file.isFile
    private fun isStagingFile(file: File) = file.name.startsWith("stage-") && file.name.endsWith(".part") &&
        file.canonicalFile == file.absoluteFile && file.isFile

    private companion object {
        val MediaName = Regex("[0-9a-f]{64}")
        const val QueuedCapacity = 2 * LegacyChatFileLimit
        const val ReceivedCapacity = 3 * LegacyChatFileLimit
    }
}

/** Keep the existing 64/96 MiB budgets for ordinary media. Only large files can use
 * the extra space, bounded in total by the increase for one maximum-size attachment. */
private class MediaBudget(files: List<File>, private val capacity: Long) {
    private var total = 0L
    private var ordinary = 0L

    init {
        for (file in files) {
            val size = file.length()
            total += size
            ordinary += minOf(size, LegacyChatFileLimit)
        }
    }

    fun fits(size: Long): Boolean =
        total + size <= capacity + ChatFileLimit - LegacyChatFileLimit &&
            ordinary + minOf(size, LegacyChatFileLimit) <= capacity

    fun remove(size: Long) {
        total -= size
        ordinary -= minOf(size, LegacyChatFileLimit)
    }
}

internal const val ChatMediaDiskReserve = 64L * 1024 * 1024

/** Check from the first byte, including streams without a declared length. */
internal class MediaSpaceCheck(
    private val flush: () -> Unit = {},
    private val freeBytes: () -> Long,
) {
    private var checkedThrough = 0L

    fun beforeWrite(written: Long, count: Int) {
        if (written + count <= checkedThrough) return
        // Do not count bytes still pending in the output buffer as available twice.
        if (written > 0) flush()
        val available = freeBytes() - ChatMediaDiskReserve
        if (available < count) throw MediaUnavailable()
        checkedThrough = written + minOf(available, 4L * 1024 * 1024)
    }
}

private class CiphertextPlatformMedia(
    private val bytes: ByteArrayFlow,
    private val length: Long,
    val discard: suspend () -> Unit,
) : PlatformMedia, ByteArrayFlow by bytes {
    override fun transformByteArrayFlow(transformer: (ByteArrayFlow) -> ByteArrayFlow): PlatformMedia =
        CiphertextPlatformMedia(transformer(bytes), length, discard)

    override suspend fun toByteArray(coroutineScope: CoroutineScope?, expectedSize: Long?, maxSize: Long?): ByteArray? {
        // Large files must always use the streaming interface, even with an explicit SDK maxSize.
        val limit = minOf(maxSize ?: ChatImageLimit.toLong(), LegacyChatFileLimit)
        return if (length > limit) null else bytes.toByteArray(limit)
    }

    override suspend fun getTemporaryFile(): Result<PlatformMedia.TemporaryFile> =
        Result.failure(MediaUnavailable())
}

internal suspend fun ByteArrayFlow.discardCorruptCiphertext() {
    if (this is CiphertextPlatformMedia) discard()
}

/** Keep offline previews bounded, but independent of network calls waiting for a timeout. */
internal class ChatMediaReadGate {
    private val network = Semaphore(2)
    private val local = Semaphore(1)

    suspend fun <T> withPermit(cacheOnly: Boolean = false, read: suspend () -> T): T =
        (if (cacheOnly) local else network).withPermit { read() }
}

internal suspend fun MatrixClient.chatCiphertext(
    url: String, expectedSize: Long?, maxSize: Long, cacheOnly: Boolean,
    progress: MutableStateFlow<FileTransferProgress?> = MutableStateFlow(null),
): PlatformMedia? = if (cacheOnly) {
    di.get<MediaStore>().getMedia(url)
} else {
    media.getMedia(url, maxSize = maxSize, expectedSize = expectedSize, progress = progress).getOrThrow()
}

internal fun ciphertextChatMediaModule(directory: File) = MediaStoreModule {
    module { single<MediaStore> { CiphertextChatMediaStore(directory) } }
}
