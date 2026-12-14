package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.writeFully
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

private const val MediaPath = "/_rinlo/client/v1/moments/media"
private val mp4 = ContentType.parse("video/mp4")
private const val PartSize = 8 * 1024 * 1024
const val MOMENTS_VIDEO_RANGE_LIMIT = 2 * 1024 * 1024

/** Hold just one replayable part. A lost acknowledgement must never re-open a changing picker URI. */
internal suspend fun MatrixClientServerApiBaseClient.uploadMomentVideoParts(
    size: Long,
    openSource: () -> InputStream,
    onProgress: (Long, Long) -> Unit,
): MomentsResponse {
    val upload = UUID.randomUUID().toString().replace("-", "")
    val control = currentCoroutineContext()[MomentUploadControl]
    var highest = 0L
    onProgress(0, size)
    return openSource().use { input ->
        sendMovieParts(input, size) { offset, bytes, length ->
            val content = object : OutgoingContent.WriteChannelContent() {
                override val contentType = mp4
                override val contentLength = length.toLong()

                override suspend fun writeTo(channel: ByteWriteChannel) {
                    var written = 0
                    while (written < length) {
                        val n = minOf(64 * 1024, length - written)
                        control?.checkpoint()
                        channel.writeFully(bytes, startIndex = written, endIndex = written + n)
                        written += n
                        val progress = offset + written
                        if (progress > highest && (progress - highest >= 256 * 1024 || written == length)) {
                            highest = progress
                            onProgress(progress, size)
                        }
                    }
                }
            }
            retryMomentPart {
                control?.checkpoint()
                baseClient.preparePost(MediaPath) {
                    attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
                    retry { maxRetries = 0 }
                    timeout { requestTimeoutMillis = 180_000L }
                    headers.append("X-Rinlo-Upload-Id", upload)
                    headers.append(HttpHeaders.ContentRange, "bytes $offset-${offset + length - 1}/$size")
                    accept(ContentType.Application.Json)
                    setBody(content)
                }.executeMoments({ status, code -> MomentsResponse(status, byteArrayOf(), code) }) { response ->
                    val body = response.bodyAsChannel().readRemaining(65_537L).readByteArray()
                    check(body.size <= 65_536)
                    MomentsResponse(response.status.value, body)
                }
            }
        }
    }
}

private suspend fun retryMomentPart(send: suspend () -> MomentsResponse): MomentsResponse {
    for (attempt in 0..1) {
        try {
            val response = send()
            if (response.status !in setOf(408, 429, 502, 503, 504)) return response
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
        }
        delay(1_000L shl attempt)
    }
    return send()
}

internal suspend fun sendMovieParts(
    input: InputStream,
    size: Long,
    send: suspend (Long, ByteArray, Int) -> MomentsResponse,
): MomentsResponse {
    require(size in 1..MOMENTS_VIDEO_LIMIT_BYTES.toLong())
    val bytes = ByteArray(minOf(PartSize.toLong(), size).toInt())
    var offset = 0L
    try {
        while (true) {
            currentCoroutineContext().ensureActive()
            currentCoroutineContext()[MomentUploadControl]?.checkpoint()
            val length = minOf(bytes.size.toLong(), size - offset).toInt()
            val end = offset + length
            runInterruptible {
                check(input.readNBytes(bytes, 0, length) == length)
                if (end == size) check(input.read() == -1)
            }
            currentCoroutineContext()[MomentUploadControl]?.checkpoint()
            val response = send(offset, bytes, length)
            if (response.status !in 200..299 || end == size) return response
            val receipt = Json.parseToJsonElement(response.bytes.decodeToString()).jsonObject
            check(receipt["nextOffset"] == JsonPrimitive(end))
            offset = end
        }
    } finally {
        bytes.fill(0)
    }
}

/** Never accept a full-file 200 or a different offset in response to a seek. */
internal suspend fun MatrixClientServerApiBaseClient.momentVideoRange(
    id: String, total: Long, offset: Long, size: Int,
): ByteArray {
    require(id.matches(Regex("[a-f0-9]{32}")))
    val range = momentRange(offset, size, total)
    return baseClient.prepareGet("$MediaPath/$id") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 20_000L }
        headers.append(HttpHeaders.Range, "bytes=$range")
        headers.append(HttpHeaders.AcceptEncoding, "identity")
        headers.append(HttpHeaders.CacheControl, "no-store")
        accept(mp4)
    }.execute { response ->
        val headers = response.headers
        check(response.status.value == 206)
        check(headers.getAll(HttpHeaders.ContentRange)?.singleOrNull() == "bytes $range/$total")
        check(headers.getAll(HttpHeaders.ContentLength)?.singleOrNull()?.toLongOrNull() == size.toLong())
        check(headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim() == "video/mp4")
        val body = response.bodyAsChannel()
        val bytes = ByteArray(size)
        var received = 0
        try {
            while (received < size) {
                val count = body.readAvailable(bytes, received, size - received)
                check(count > 0)
                received += count
            }
            check(body.readAvailable(bytes, 0, 1) == -1)
            bytes
        } catch (failure: Throwable) {
            bytes.fill(0)
            throw failure
        }
    }
}

internal fun momentRange(offset: Long, size: Int, total: Long): String {
    require(total in 1..MOMENTS_VIDEO_LIMIT_BYTES.toLong())
    require(size in 1..MOMENTS_VIDEO_RANGE_LIMIT && offset in 0..total - size)
    return "$offset-${offset + size - 1}"
}
