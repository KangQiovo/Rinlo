package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.MediaStoreModule
import de.connect2x.trixnity.client.media
import de.connect2x.trixnity.client.media.MediaStore
import de.connect2x.trixnity.client.media.PlatformMedia
import de.connect2x.trixnity.clientserverapi.model.media.FileTransferProgress
import de.connect2x.trixnity.utils.ByteArrayFlow
import de.connect2x.trixnity.utils.toByteArray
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
internal class CiphertextChatMediaStore(private val directory: File) : MediaStore {
    @Volatile
    internal var receipts: DownloadReceipts? = null
    // A slow HTTP body must not hold the lock needed by local reads. Only one part file is
    // staged at a time. Logout, upload moves and explicit removals remain ordered with writes.
    private val writer = Mutex()
    private val mutex = Mutex()
    private class Version {
        var accesses = 0L
        var opened = 0
        var reservedUntil: Long? = null
        fun busy(): Boolean = opened > 0 || reservedUntil?.let { it - System.nanoTime() > 0L } == true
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

    override suspend fun addMedia(url: String, content: ByteArrayFlow) = withContext(Dispatchers.IO) {
        val target = mediaFile(url)
        mutex.withLock { writing[target] = (writing[target] ?: 0) + 1 }
        try {
            writer.withLock {
                stageMedia(target, content)
                // An upload can be renamed to an MXC URL before the sending transaction
                // finishes. Only bytes actually downloaded from Matrix get a receipt.
                if (target.parentFile == downloads) {
                    try {
                        cacheAttributes(target)?.fileKey()?.let { receipts?.record(target.name, it.toString(), url) }
                    } catch (_: IOException) {
                        // An unindexed cache entry remains usable and is never auto-removed.
                    }
                }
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

    private suspend fun stageMedia(target: File, content: ByteArrayFlow) {
        val folder = checkNotNull(target.parentFile)
        if (folder.canonicalFile != folder.absoluteFile) throw MediaUnavailable()
        val capacity = if (folder == uploads) QueuedCapacity else ReceivedCapacity
        val queuedSize = if (folder == uploads) files(uploads).filter { it != target }.sumOf(File::length) else 0L
        val partial = File.createTempFile("stage-", ".part", folder)
        var size = 0L
        try {
            partial.outputStream().buffered().use { output ->
                content.collect { bytes ->
                    currentCoroutineContext().ensureActive()
                    size += bytes.size
                    if (size > ChatFileLimit || queuedSize + size > capacity) throw MediaUnavailable()
                    output.write(bytes)
                }
            }
            mutex.withLock {
                currentCoroutineContext().ensureActive()
                if (folder.canonicalFile != folder.absoluteFile) throw MediaUnavailable()
                if (folder == downloads) freeReceiveSpace(target, size)
                Files.move(partial.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                versions.remove(target)
            }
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
            val stream = flow {
                val opened = mutex.withLock {
                    if (versions[file] !== version || !isMediaFile(file)) throw MediaUnavailable()
                    file.inputStream().also {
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
            ChatStorageResult(bytes, count, plan.matches.size - count)
        }

    /** An authenticated remote check must succeed before each automatic cache eviction.
     * Reuse the manual cleanup's last-moment owner, inode, reader and writer checks. */
    suspend fun archive(
        range: ChatCacheRange,
        current: () -> Boolean,
        available: suspend (String, Long) -> Boolean,
    ): ChatStorageResult = withContext(Dispatchers.IO) {
        require(range == ChatCacheRange.MONTH || range == ChatCacheRange.WEEK)
        val preview = inspect(range)
        val matches = (preview.confirmation as Confirmation).matches
        val sources = receipts?.read().orEmpty()
        var bytes = 0L
        var count = 0
        for (ticket in matches) {
            currentCoroutineContext().ensureActive()
            if (!current()) throw MediaUnavailable()
            val receipt = sources[ticket.file.name] ?: continue
            val size = ticket.attributes.size()
            if (ticket.attributes.fileKey()?.toString() != receipt.fileKey ||
                !receipt.url.startsWith("mxc://") || mediaFile(receipt.url) != ticket.file ||
                !available(receipt.url, size)) continue
            val single = ChatStoragePreview(size, 0L, size, 1, range, Confirmation(storeIdentity, listOf(ticket)))
            val result = clear(single, current)
            count += result.removedFiles
            bytes += result.removedBytes
        }
        ChatStorageResult(bytes, count, matches.size - count)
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
        freeReceiveSpace(target, original.length())
        Files.move(original.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        versions.remove(original)
        versions.remove(target)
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

    override suspend fun getAvailableSpace(): Long = withContext(Dispatchers.IO) { directory.usableSpace }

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

    private fun freeReceiveSpace(target: File, size: Long) {
        val received = files(downloads).filter { it != target }
        var remaining = received.sumOf(File::length) + size
        for (file in received.sortedBy(File::lastModified)) {
            if (remaining <= ReceivedCapacity) return
            val sizeOnDisk = file.length()
            if (remove(file)) remaining -= sizeOnDisk
        }
        if (remaining > ReceivedCapacity) throw IOException("Chat media cache is full")
    }

    private fun files(folder: File) = folder.listFiles()?.filter(::isMediaFile) ?: throw MediaUnavailable()
    private fun isMediaFile(file: File) = MediaName.matches(file.name) && file.canonicalFile == file.absoluteFile && file.isFile
    private fun isStagingFile(file: File) = file.name.startsWith("stage-") && file.name.endsWith(".part") &&
        file.canonicalFile == file.absoluteFile && file.isFile

    private companion object {
        val MediaName = Regex("[0-9a-f]{64}")
        const val QueuedCapacity = 64L * 1024 * 1024
        const val ReceivedCapacity = 96L * 1024 * 1024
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
        val limit = minOf(maxSize ?: ChatImageLimit.toLong(), ChatFileLimit)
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
