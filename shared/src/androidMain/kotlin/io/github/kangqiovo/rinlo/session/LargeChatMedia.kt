package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.media
import de.connect2x.trixnity.client.media.MediaStore
import de.connect2x.trixnity.clientserverapi.model.media.Media
import de.connect2x.trixnity.core.model.events.m.room.EncryptedFile
import de.connect2x.trixnity.utils.ByteArrayFlow
import de.connect2x.trixnity.utils.toByteArrayFlow
import io.ktor.http.ContentType
import io.ktor.utils.io.ByteReadChannel
import java.io.File
import java.util.Base64
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

// Never raise the homeserver body limit. Split only SDK ciphertext, not the source
// stream. The room event points to an SDK-encrypted index for sizes beyond the
// original file limit. Small files keep their existing Matrix representation.
internal const val ChatPartBytes = 8 * 1024 * 1024
private const val IndexLimit = 16_384L
private const val IndexType = "rinlo-chat-parts-v1"
private val localId = Regex("[a-zA-Z0-9_-]{1,255}")
private val largeTransfer = Semaphore(1)

internal class ChatParts(val original: EncryptedFile, val urls: List<String>) {
    fun encode(size: Long): ByteArray = buildString {
        appendLine(IndexType)
        appendLine(size)
        appendLine(Json.encodeToString(EncryptedFile.serializer(), original))
        append(urls.drop(1).joinToString("\n") { it.substringAfterLast('/') })
    }.encodeToByteArray().also { require(it.size <= IndexLimit) }

    companion object {
        fun decode(data: ByteArray, size: Long, server: String, indexUrl: String, length: Int = data.size): ChatParts {
            require(size in (LegacyChatFileLimit + 1)..ChatFileLimit && data.size <= IndexLimit)
            val count = ((size + ChatPartBytes - 1) / ChatPartBytes).toInt()
            val rows = data.decodeToString(endIndex = length, throwOnInvalidSequence = true)
                .split('\n', limit = count + 3)
            require(rows.size == count + 2 && rows[0] == IndexType && rows[1] == size.toString())
            val original = Json.decodeFromString(EncryptedFile.serializer(), rows[2])
            require(original.isForwardMediaFrom(server))
            val urls = listOf(original.url) + rows.drop(3).map {
                require(localId.matches(it))
                "mxc://$server/$it"
            }
            require(indexUrl !in urls && urls.distinct().size == count)
            return ChatParts(original, urls)
        }
    }
}

internal suspend fun splitChatCiphertext(
    source: ByteArrayFlow, size: Long, upload: suspend (ByteArray) -> String,
): List<String> {
    require(size in (LegacyChatFileLimit + 1)..ChatFileLimit)
    val parts = mutableListOf<String>()
    var offset = 0
    var sent = 0L
    var buffer = ByteArray(ChatPartBytes)
    source.collect { bytes ->
        require(bytes.size <= size - sent - offset)
        var from = 0
        while (from < bytes.size) {
            currentCoroutineContext().ensureActive()
            val count = minOf(bytes.size - from, buffer.size - offset)
            bytes.copyInto(buffer, offset, from, from + count)
            from += count
            offset += count
            if (offset == buffer.size) {
                parts += upload(buffer)
                sent += offset
                offset = 0
                buffer = ByteArray(minOf(size - sent, ChatPartBytes.toLong()).toInt())
            }
        }
    }
    check(sent == size && offset == 0 && parts.distinct().size == parts.size)
    return parts
}

/** Takes ownership of the staged upload. The caller owns the returned upload. */
internal suspend fun MatrixClient.prepareChatParts(
    staged: EncryptedFile, size: Long, progress: (Long) -> Unit, authorize: suspend () -> Boolean,
): EncryptedFile {
    if (size <= LegacyChatFileLimit) return staged
    try {
        return largeTransfer.withPermit {
            val source = di.get<MediaStore>().getMedia(staged.url) ?: throw MediaUnavailable()
            val prefix = "mxc://${userId.domain}/"
            var sent = 0L
            val urls = splitChatCiphertext(source, size) { bytes ->
                if (!authorize()) throw MediaUnavailable()
                val part = Media(ByteReadChannel(bytes), bytes.size.toLong(), ContentType.Application.OctetStream, null)
                val url = api.media.upload(part, timeout = 120.seconds).getOrThrow().contentUri
                check(url.startsWith(prefix) && localId.matches(url.removePrefix(prefix)))
                sent += bytes.size
                progress(sent)
                url
            }
            val index = ChatParts(staged.copy(url = urls.first()), urls).encode(size)
            try {
                media.prepareUploadEncryptedMedia(index.toByteArrayFlow())
            } finally {
                index.fill(0)
            }
        }
    } finally {
        withContext(NonCancellable) { runCatching { media.removeCachedMedia(staged.url) } }
    }
}

internal class ChatPayload(val file: EncryptedFile, val ciphertext: ByteArrayFlow)

// The decryptor zeroes each borrowed buffer as soon as emit returns. Retaining
// those buffers until the flow completes would parse an all-zero manifest.
internal suspend fun ByteArrayFlow.readChatIndex(
    size: Long, server: String, indexUrl: String,
): ChatParts {
    val data = ByteArray(IndexLimit.toInt())
    var length = 0
    try {
        collect { bytes ->
            require(bytes.size <= data.size - length)
            bytes.copyInto(data, length)
            length += bytes.size
        }
        return ChatParts.decode(data, size, server, indexUrl, length)
    } finally {
        data.fill(0)
    }
}

internal suspend fun MatrixClient.openChatParts(
    index: EncryptedFile, size: Long, directory: File, cacheOnly: Boolean,
    progress: (Long) -> Unit, authorize: suspend () -> Boolean,
): ChatPayload? = largeTransfer.withPermit {
    if (size !in (LegacyChatFileLimit + 1)..ChatFileLimit ||
        !index.isForwardMediaFrom(userId.domain) || !authorize()) return@withPermit null
    val wire = chatCiphertext(index.url, null, IndexLimit, cacheOnly) ?: return@withPermit null
    val key = Base64.getUrlDecoder().decode(index.key.key)
    val parts = try {
        withVerifiedChatCiphertext(wire, directory, null, IndexLimit,
            Base64.getDecoder().decode(index.hashes.getValue("sha256")), key,
            Base64.getDecoder().decode(index.initialisationVector), authorize,
        ) { _, decoded ->
            decoded.readChatIndex(size, userId.domain, index.url)
        }
    } finally {
        key.fill(0)
    } ?: return@withPermit null
    val store = di.get<MediaStore>()
    // A local cache namespace that cannot collide with a valid individual MXC.
    val cacheKey = index.url + "/assembled/" + parts.original.hashes.getValue("sha256")
    store.getMedia(cacheKey)?.let { return@withPermit ChatPayload(parts.original, it) }
    if (cacheOnly) return@withPermit null
    val stream = channelFlow {
        var received = 0L
        for (url in parts.urls) {
            if (!authorize()) throw MediaUnavailable()
            val expected = minOf(size - received, ChatPartBytes.toLong())
            api.media.download(url, timeout = 120.seconds, maxSize = expected) { part ->
                var count = 0L
                part.content.toByteArrayFlow().collect { bytes ->
                    count += bytes.size
                    if (count > expected) throw MediaUnavailable()
                    send(bytes)
                }
                if (count != expected) throw MediaUnavailable()
            }.getOrThrow()
            received += expected
            progress(received)
        }
    }.buffer(1)
    val digest = Base64.getDecoder().decode(parts.original.hashes.getValue("sha256"))
    // Finish network I/O before taking the shared cache writer. A bad transfer
    // must never replace the previous copy or expose unverified plaintext.
    withVerifiedCiphertextFile(stream, directory, size, size, digest, authorize) { _, verified ->
        store.addMedia(cacheKey, verified)
        store.getMedia(cacheKey)?.let { ChatPayload(parts.original, it) }
    }
}
