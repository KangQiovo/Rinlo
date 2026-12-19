package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.media
import de.connect2x.trixnity.client.media.MediaStore
import de.connect2x.trixnity.clientserverapi.model.media.FileTransferProgress
import de.connect2x.trixnity.core.model.events.m.room.EncryptedFile
import de.connect2x.trixnity.core.model.events.m.room.FileInfo
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.FileBased.File as MatrixFile
import de.connect2x.trixnity.crypto.core.decryptAes256Ctr
import de.connect2x.trixnity.utils.ByteArrayFlow
import de.connect2x.trixnity.utils.toByteArrayFlow
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Base64
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** File encryption and upload scheduling use the existing Matrix SDK room and media services. */
internal class EncryptedChatFiles(private val sdk: MatrixClient, private val scratchDirectory: File) {
    private val uploads = Semaphore(1)
    private val downloads = ChatMediaReadGate()

    suspend fun <T> enqueue(
        source: () -> InputStream?,
        details: ChatFileDetails,
        caption: String,
        poster: ByteArray?,
        onProgress: (Long, Long?) -> Unit,
        authorizeParts: suspend () -> Boolean = { true },
        queue: suspend (MatrixFile) -> T,
    ): T = uploads.withPermit {
        require(details.size == null || details.size in 0L..ChatFileLimit)
        requireStagingSpace(scratchDirectory.usableSpace, details.size)
        val name = safeChatFileName(details.name)
        var size = 0L
        val input = chatUploadSource(source, details.size) { read ->
            size = read
            if (details.size == null || details.size > LegacyChatFileLimit) onProgress(read / 2, details.size)
            else onProgress(read, details.size?.takeIf { expected -> expected >= read })
        }
        val staged = sdk.media.prepareUploadEncryptedMedia(input)
        val encrypted = sdk.prepareChatParts(staged, size, { sent -> onProgress((size + sent) / 2, size) }, authorizeParts)
        var thumbnail: EncryptedFile? = null
        var queued = false
        try {
            currentCoroutineContext().ensureActive()
            val mime = safeChatMimeType(details.mimeType)
            val thumbnailInfo = if (poster == null || !mime.startsWith("video/")) null else {
                // Optional media is staged after the original. Cache pressure or a bad frame must
                // never discard the primary file, or attach a plaintext thumbnail URL.
                try {
                    videoPosterInfo(poster)?.also {
                        thumbnail = sdk.media.prepareUploadEncryptedMedia(poster.toByteArrayFlow())
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            currentCoroutineContext().ensureActive()
            queue(MatrixFile(
                body = caption.ifBlank { name },
                fileName = name,
                info = FileInfo(mimeType = mime, size = size, thumbnailFile = thumbnail, thumbnailInfo = thumbnailInfo),
                file = encrypted,
            )).also { queued = true }
        } finally {
            if (!queued) withContext(NonCancellable) {
                runCatching { sdk.media.removeCachedMedia(encrypted.url) }
                thumbnail?.let { runCatching { sdk.media.removeCachedMedia(it.url) } }
            }
        }
    }

    suspend fun loadPoster(message: MatrixFile, authorize: suspend () -> Boolean, cacheOnly: Boolean = false): ByteArray? {
        val thumbnail = message.videoPoster(sdk.userId.domain) ?: return null
        return downloads.withPermit(cacheOnly) { readPoster(thumbnail, authorize, cacheOnly) }
    }

    // Caller holds a download permit, including when forwarding a video.
    private suspend fun readPoster(thumbnail: VideoPoster, authorize: suspend () -> Boolean, cacheOnly: Boolean = false): ByteArray? {
        val file = thumbnail.file
        if (!authorize()) return null
        val key = Base64.getUrlDecoder().decode(file.key.key)
        var result: ByteArray? = null
        try {
            val wire = sdk.chatCiphertext(file.url, thumbnail.size, VideoPosterMaxBytes, cacheOnly) ?: return null
            val valid = withVerifiedChatCiphertext(
                wire, scratchDirectory, thumbnail.size, VideoPosterMaxBytes,
                Base64.getDecoder().decode(file.hashes.getValue("sha256")), key,
                Base64.getDecoder().decode(file.initialisationVector), authorize,
            ) { size, decoded ->
                val bytes = ByteArray(size.toInt())
                result = bytes
                var offset = 0
                decoded.collect { chunk ->
                    chunk.copyInto(bytes, offset)
                    offset += chunk.size
                }
                offset == bytes.size && videoPosterInfo(bytes) == thumbnail.info
            }
            if (valid != true || !authorize()) return null
            currentCoroutineContext().ensureActive()
            return result.also { result = null }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        } finally {
            result?.fill(0)
            key.fill(0)
        }
    }

    /** Warm only the SDK ciphertext cache. No viewer, exported URI or decryption sink. */
    suspend fun cacheIncoming(
        message: MatrixFile,
        expected: ChatFileDetails,
        authorized: suspend () -> Boolean,
    ): Boolean = downloads.withPermit {
        if (!expected.canAutoCache() || message.chatFileDetails() != expected) return@withPermit false
        val size = expected.size ?: return@withPermit false
        val file = message.file?.takeIf { it.isForwardMediaFrom(sdk.userId.domain) } ?: return@withPermit false
        val store = sdk.di.get<MediaStore>() as? CiphertextChatMediaStore ?: return@withPermit false
        if (!authorized()) return@withPermit false
        // An explicit open always verifies the cached ciphertext again before decrypting it.
        when (store.prefetchStatus(file.url, size)) {
            CiphertextChatMediaStore.Prefetch.CACHED -> return@withPermit true
            CiphertextChatMediaStore.Prefetch.SKIP -> return@withPermit false
            CiphertextChatMediaStore.Prefetch.AVAILABLE -> if (!authorized()) return@withPermit false
        }
        val hash = Base64.getDecoder().decode(file.hashes.getValue("sha256"))
        sdk.api.media.download(file.url, timeout = 12.seconds, maxSize = size) { media ->
            if (!authorized()) return@download false
            // Don't hold the SDK's shared media writer while reading the network response.
            withVerifiedCiphertextFile(
                media.content.toByteArrayFlow(), scratchDirectory, size, size, hash, authorized,
            ) { _, ciphertext ->
                store.storePrefetched(file.url, size, flow {
                    emitAll(ciphertext)
                    if (!authorized()) throw MediaUnavailable()
                })
            } == true
        }.getOrThrow()
    }

    suspend fun save(
        message: MatrixFile,
        destination: () -> OutputStream?,
        onProgress: (Long, Long?) -> Unit,
        authorizeDestination: suspend () -> Boolean,
        cacheOnly: Boolean = false,
    ): Boolean = downloads.withPermit(cacheOnly) {
        val details = message.chatFileDetails() ?: return@withPermit false
        val index = checkNotNull(message.file)
        val prefix = "mxc://${sdk.userId.domain}/"
        if (!index.url.startsWith(prefix) || !MediaId.matches(index.url.removePrefix(prefix))) return@withPermit false
        try {
            val parts = details.size?.takeIf { it > LegacyChatFileLimit }?.let { size ->
                sdk.openChatParts(index, size, scratchDirectory, cacheOnly,
                    { received -> onProgress(received, size) }, authorizeDestination) ?: return@withPermit false
            }
            val file = parts?.file ?: index
            val expectedHash = Base64.getDecoder().decode(file.hashes["sha256"] ?: return@withPermit false)
            val key = Base64.getUrlDecoder().decode(file.key.key)
            try {
                val iv = Base64.getDecoder().decode(file.initialisationVector)
                if (key.size != 32 || iv.size != 16 || expectedHash.size != 32) return@withPermit false
                val progress = MutableStateFlow<FileTransferProgress?>(null)
                val wire = parts?.ciphertext ?: coroutineScope {
                    val report = launch {
                        progress.collect { transfer ->
                            if (transfer != null) onProgress(transfer.transferred, transfer.total ?: details.size)
                        }
                    }
                    try {
                        sdk.chatCiphertext(file.url, details.size, LegacyChatFileLimit, cacheOnly, progress)
                    } finally {
                        report.cancel()
                    }
                } ?: return@withPermit false
                verifyCiphertextAndCopy(
                    wire, scratchDirectory, details.size, expectedHash, key, iv, destination,
                    onProgress = { read ->
                        if (parts == null || cacheOnly) onProgress(maxOf(read, progress.value?.transferred ?: 0L), details.size)
                    },
                    authorizeDestination = authorizeDestination,
                )
            } finally {
                key.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    /** Re-encrypts an integrity-checked original using fresh SDK media credentials. */
    private suspend fun forwardPoster(source: VideoPoster, authorize: suspend () -> Boolean): VideoPoster? {
        val jpeg = readPoster(source, authorize) ?: return null
        try {
            val encrypted = sdk.media.prepareUploadEncryptedMedia(jpeg.toByteArrayFlow())
            try {
                if (!authorize()) return null
                val url = sdk.media.uploadMedia(encrypted.url, MutableStateFlow<FileTransferProgress?>(null),
                    keepMediaInCache = false).getOrThrow()
                val file = encrypted.copy(url = url)
                if (!file.isForwardMediaFrom(sdk.userId.domain) || !authorize()) return null
                return VideoPoster(file, source.info, source.size)
            } finally {
                withContext(NonCancellable) { runCatching { sdk.media.removeCachedMedia(encrypted.url) } }
            }
        } finally {
            jpeg.fill(0)
        }
    }

    suspend fun reencryptForForward(
        input: MatrixForwardInputMedia,
        onProgress: (Long, Long?) -> Unit,
        authorize: suspend () -> Boolean,
    ): UploadedForwardMedia? = downloads.withPermit {
        val parts = input.details.size?.takeIf { it > LegacyChatFileLimit }?.let { size ->
            if (size > input.byteLimit) return@withPermit null
            sdk.openChatParts(input.encryptedFile, size, scratchDirectory, false, {}, authorize) ?: return@withPermit null
        }
        val original = parts?.file ?: input.encryptedFile
        val hash = Base64.getDecoder().decode(original.hashes.getValue("sha256"))
        val key = Base64.getUrlDecoder().decode(original.key.key)
        try {
            val iv = Base64.getDecoder().decode(original.initialisationVector)
            if (hash.size != 32 || key.size != 32 || iv.size != 16) return@withPermit null
            val wire = parts?.ciphertext ?: sdk.media.getMedia(original.url,
                maxSize = minOf(input.byteLimit, LegacyChatFileLimit), expectedSize = input.details.size).getOrThrow()
            withVerifiedChatCiphertext(
                wire, scratchDirectory, input.details.size, input.byteLimit, hash, key, iv, authorize,
            ) { size, decoded ->
                val staged = sdk.media.prepareUploadEncryptedMedia(decoded)
                val fresh = sdk.prepareChatParts(staged, size, { sent -> onProgress(sent, size) }, authorize)
                try {
                    currentCoroutineContext().ensureActive()
                    if (!authorize()) return@withVerifiedChatCiphertext null
                    val progress = MutableStateFlow<FileTransferProgress?>(null)
                    val mxc = coroutineScope {
                        val report = launch {
                            progress.collect { transfer ->
                                if (transfer != null && size <= LegacyChatFileLimit) onProgress(transfer.transferred, size)
                            }
                        }
                        try {
                            sdk.media.uploadMedia(fresh.url, progress, keepMediaInCache = false).getOrThrow()
                        } finally {
                            report.cancel()
                        }
                    }
                    val prefix = "mxc://${sdk.userId.domain}/"
                    if (!mxc.startsWith(prefix) || !MediaId.matches(mxc.removePrefix(prefix)) || mxc == original.url) {
                        return@withVerifiedChatCiphertext null
                    }
                    val copy = completeForwardMedia(input, fresh.copy(url = mxc), size, authorize, ::forwardPoster)
                        ?: return@withVerifiedChatCiphertext null
                    onProgress(size, size)
                    copy
                } finally {
                    withContext(NonCancellable) { runCatching { sdk.media.removeCachedMedia(fresh.url) } }
                }
            }
        } finally {
            key.fill(0)
        }
    }
}

internal class UploadedForwardMedia(val encryptedFile: EncryptedFile, val size: Long, val poster: VideoPoster? = null) {
    override fun toString(): String = "UploadedForwardMedia(redacted)"
}

/** A missing frame can be omitted. A failed permission check at any stage invalidates the entire transfer. */
internal suspend fun completeForwardMedia(
    input: MatrixForwardInputMedia,
    file: EncryptedFile,
    size: Long,
    authorize: suspend () -> Boolean,
    copyPoster: suspend (VideoPoster, suspend () -> Boolean) -> VideoPoster?,
): UploadedForwardMedia? {
    currentCoroutineContext().ensureActive()
    val originalOnly = UploadedForwardMedia(file, size)
    if (!originalOnly.isFreshCopyOf(input)) return null
    val source = input.poster ?: return originalOnly
    var authorizationLost = false
    val frame = try {
        copyPoster(source) {
            if (authorizationLost) false else {
                // readPoster also returns null on permission loss or an exception. Keep that failure sticky.
                authorizationLost = true
                authorize().also { authorizationLost = !it }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    currentCoroutineContext().ensureActive()
    if (authorizationLost) return null
    if (frame == null) {
        if (!authorize()) return null
        currentCoroutineContext().ensureActive()
        return originalOnly
    }
    return UploadedForwardMedia(file, size, frame).takeIf { it.isFreshCopyOf(input) }
}

internal fun MatrixFile.chatFileDetails(): ChatFileDetails? {
    val attachment = file ?: return null
    if (url != null || externalUrl != null || info?.thumbnailUrl != null ||
        attachment.version != "v2" || attachment.key.algorithm != "A256CTR" || attachment.key.keyType != "oct" ||
        "decrypt" !in attachment.key.keyOperations || !attachment.hashes.containsKey("sha256")
    ) return null
    val length = info?.size
    if (length != null && length !in 0L..ChatFileLimit) return null
    val mime = safeChatMimeType(info?.mimeType)
    val emoji = format == EmojiMessageFormat && formattedBody == body && body == fileName &&
        ChatFileDetails.validEmoji(mime, length) && info?.thumbnailFile == null
    return ChatFileDetails(safeChatFileName(fileName ?: body.withoutForwardReplyFallback(relatesTo)), mime, length,
        originalMedia = sentAsOriginal, isEmojiMessage = emoji)
}

/** Validate one immutable snapshot of ciphertext before opening the explicit user destination. */
internal suspend fun verifyCiphertextAndCopy(
    source: ByteArrayFlow,
    directory: File,
    expectedSize: Long?,
    expectedHash: ByteArray,
    key: ByteArray,
    iv: ByteArray,
    destination: () -> OutputStream?,
    onProgress: (Long) -> Unit,
    authorizeDestination: suspend () -> Boolean = { true },
): Boolean = withVerifiedChatCiphertext(source, directory, expectedSize, ChatFileLimit, expectedHash, key, iv,
    authorizeDestination) { _, decoded ->
    val output = runInterruptible { destination() } ?: throw MediaUnavailable()
    output.use { stream ->
        var written = 0L
        decoded.collect { bytes ->
            runInterruptible { stream.write(bytes) }
            written += bytes.size
            onProgress(written)
        }
    }
    true
} == true

internal suspend fun <T : Any> withVerifiedChatCiphertext(
    source: ByteArrayFlow,
    directory: File,
    expectedSize: Long?,
    byteLimit: Long,
    expectedHash: ByteArray,
    key: ByteArray,
    iv: ByteArray,
    authorize: suspend () -> Boolean,
    consume: suspend (size: Long, plaintext: ByteArrayFlow) -> T?,
): T? = withVerifiedCiphertextFile(source, directory, expectedSize, byteLimit, expectedHash, authorize) { size, ciphertext ->
    val plaintext = flow {
        var written = 0L
        ciphertext.decryptAes256Ctr(key = key, initialisationVector = iv).collect { bytes ->
            try {
                emit(bytes)
                written += bytes.size
            } finally {
                bytes.fill(0)
            }
        }
        check(written == size)
    }
    consume(size, plaintext)
}

/** Verify a bounded ciphertext snapshot before either caching it or decrypting on explicit open. */
internal suspend fun <T : Any> withVerifiedCiphertextFile(
    source: ByteArrayFlow,
    directory: File,
    expectedSize: Long?,
    byteLimit: Long,
    expectedHash: ByteArray,
    authorize: suspend () -> Boolean,
    freeBytes: () -> Long = { directory.usableSpace },
    consume: suspend (size: Long, ciphertext: ByteArrayFlow) -> T?,
): T? {
    check(directory.isDirectory && directory.canonicalFile == directory.absoluteFile)
    if (expectedSize != null && expectedSize !in 0L..byteLimit) return null
    requireStagingSpace(freeBytes(), expectedSize)
    val space = MediaSpaceCheck(freeBytes = freeBytes)
    val scratch = File.createTempFile("stage-", ".part", directory)
    try {
        RandomAccessFile(scratch, "rw").use { ciphertext ->
            // POSIX lets the open descriptor survive unlink. A crash then leaves no staging path.
            scratch.delete()
            val hash = MessageDigest.getInstance("SHA-256")
            var size = 0L
            var oversized = false
            source.takeWhile { bytes ->
                size += bytes.size
                oversized = size > byteLimit || expectedSize != null && size > expectedSize
                !oversized
            }.collect { bytes ->
                space.beforeWrite(size - bytes.size, bytes.size)
                hash.update(bytes)
                runInterruptible { ciphertext.write(bytes) }
            }
            currentCoroutineContext().ensureActive()
            requireStagingSpace(freeBytes(), 0L)
            if (oversized || expectedSize != null && size != expectedSize || !MessageDigest.isEqual(hash.digest(), expectedHash)) {
                // A downstream permission, output or upload failure must not evict a verified source.
                source.discardCorruptCiphertext()
                return null
            }
            ciphertext.seek(0)
            if (!authorize()) throw MediaUnavailable()
            currentCoroutineContext().ensureActive()
            return consume(size, fileChunks(read = ciphertext::read))
        }
    } finally {
        scratch.delete()
    }
}

private fun requireStagingSpace(freeBytes: Long, expectedSize: Long?) {
    if (freeBytes < ChatMediaDiskReserve + (expectedSize ?: 0L)) throw MediaUnavailable()
}

/** An early EOF must abort SDK staging, before the truncated payload acquires its own valid hash. */
internal fun chatUploadSource(
    source: () -> InputStream?,
    expectedSize: Long?,
    onRead: (Long) -> Unit,
): ByteArrayFlow = flow {
    if (expectedSize != null && expectedSize !in 0L..ChatFileLimit) throw MediaUnavailable()
    val stream = runInterruptible { source() } ?: throw MediaUnavailable()
    stream.use { input ->
        var received = 0L
        emitAll(fileChunks(read = input::read) { read ->
            received = read
            onRead(read)
        })
        currentCoroutineContext().ensureActive()
        if (expectedSize != null && received < expectedSize) throw MediaUnavailable()
    }
}

private fun fileChunks(read: (ByteArray) -> Int, onRead: (Long) -> Unit = {}): ByteArrayFlow = flow {
    val buffer = ByteArray(64 * 1024)
    var size = 0L
    try {
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = runInterruptible { read(buffer) }
            if (count == -1) break
            if (count !in 1..buffer.size) throw MediaUnavailable()
            size += count
            if (size > ChatFileLimit) throw MediaUnavailable()
            emit(buffer.copyOf(count))
            onRead(size)
        }
    } finally {
        buffer.fill(0)
    }
}

private val MediaId = Regex("[A-Za-z0-9_-]{1,255}")
internal const val ChatFileIntegrityDirectory = "integrity"
