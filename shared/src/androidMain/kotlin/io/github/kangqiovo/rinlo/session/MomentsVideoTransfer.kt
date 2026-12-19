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
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

private const val MediaPath = "/_rinlo/client/v1/moments/media"
private val mp4 = ContentType.parse("video/mp4")
private const val PartSize = 8 * 1024 * 1024
private val movieId = Regex("[a-f0-9]{32}")
private val retryablePartStatuses = setOf(408, 429, 500, 502, 503, 504)
const val MOMENTS_VIDEO_RANGE_LIMIT = 2 * 1024 * 1024

/** Hold just one replayable part. A lost acknowledgement must never re-open a changing picker URI. */
internal suspend fun MatrixClientServerApiBaseClient.uploadMomentVideoParts(
    size: Long,
    openSource: () -> InputStream,
    onProgress: (Long, Long) -> Unit,
): MomentsResponse {
    val upload = UUID.randomUUID().toString().replace("-", "")
    val control = currentCoroutineContext()[MomentUploadControl]
    currentCoroutineContext().ensureActive()
    control?.checkpoint()
    var highest = 0L
    onProgress(0, size)
    control?.checkpoint()
    val result = openSource().use { input ->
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
                        // Reserve 100% for the server's final receipt, even when the last
                        // write succeeded but its response was lost.
                        if (progress < size && progress > highest &&
                            (progress - highest >= 256 * 1024 || written == length)) {
                            control?.checkpoint()
                            highest = progress
                            onProgress(progress, size)
                        }
                    }
                }
            }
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
    currentCoroutineContext().ensureActive()
    control?.checkpoint()
    if (result.status in 200..299) onProgress(size, size)
    return result
}

/** A truncated success body is a lost acknowledgement. An explicit wrong offset or
 * different video is a protocol error and must never advance or restart the upload. */
private fun MomentsResponse.validatePartReceipt(end: Long, total: Long) {
    val receipt = try {
        Json.parseToJsonElement(bytes.decodeToString()).jsonObject
    } catch (_: SerializationException) {
        throw IOException("Incomplete video acknowledgement")
    }
    if (receipt.isEmpty()) throw IOException("Missing video acknowledgement")
    if (end < total) {
        check(receipt.size == 1 && receipt["nextOffset"] == JsonPrimitive(end))
        return
    }
    val id = receipt["id"] as? JsonPrimitive
    check("nextOffset" !in receipt && id != null && id.isString && movieId.matches(id.content))
    check(receipt["kind"] == JsonPrimitive("video") && receipt["contentType"] == JsonPrimitive("video/mp4"))
    check(receipt["size"] == JsonPrimitive(total))
    for (key in listOf("width", "height")) {
        val value = receipt[key] as? JsonPrimitive
        check(value != null && !value.isString && (value.content.toIntOrNull() ?: 0) > 0)
    }
}

private suspend fun retryMomentPart(end: Long, total: Long, send: suspend () -> MomentsResponse): MomentsResponse {
    val context = currentCoroutineContext()
    val control = context[MomentUploadControl]
    var retries = 0
    while (true) {
        context.ensureActive()
        control?.checkpoint()
        try {
            val response = send()
            context.ensureActive()
            control?.checkpoint()
            if (response.status in 200..299) response.validatePartReceipt(end, total)
            if (retries == 2 || response.status !in retryablePartStatuses) return response
        } catch (failure: IOException) {
            context.ensureActive()
            control?.checkpoint()
            if (retries == 2) throw failure
        }
        delay(1_000L shl retries)
        retries++
    }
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
            val response = retryMomentPart(end, size) { send(offset, bytes, length) }
            if (response.status !in 200..299 || end == size) return response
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
    require(id.matches(movieId))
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
