package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.HttpStatement
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.writeFully
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import org.json.JSONException
import org.json.JSONObject

const val MOMENTS_MEDIA_LIMIT_BYTES = 5 * 1024 * 1024
const val MOMENTS_MOTION_LIMIT_BYTES = 16 * 1024 * 1024
const val MOMENTS_GIF_LIMIT_BYTES = MOMENTS_MEDIA_LIMIT_BYTES
const val MOMENTS_VIDEO_LIMIT_BYTES = 500 * 1024 * 1024
const val MOMENTS_VIDEO_DURATION_LIMIT_MS = 60L * 60 * 1000
private const val SingleUploadLimit = 24 * 1024 * 1024

private const val MomentsTransferBufferBytes = 64 * 1024
private const val MomentsTransferTimeoutMs = 180_000L
private val momentsMediaId = Regex("[a-f0-9]{32}")

fun momentsMediaByteLimit(contentType: String): Int? = when (contentType) {
    "image/jpeg" -> MOMENTS_MOTION_LIMIT_BYTES // Transport cap. Ordinary stills keep the 5 MiB policy.
    "image/png", "image/webp" -> MOMENTS_MEDIA_LIMIT_BYTES
    "image/gif" -> MOMENTS_GIF_LIMIT_BYTES
    "video/mp4" -> MOMENTS_VIDEO_LIMIT_BYTES
    else -> null
}

data class MomentsResponse(val status: Int, val bytes: ByteArray, private val errorCode: String? = null) {
    // Depending on the SDK transport, a rejection arrives as a Matrix exception or a raw HTTP body.
    val contentBlocked: Boolean
        get() {
            if (status != 422) return false
            val code = errorCode ?: try {
                if (bytes.size !in 1..2048) return false
                JSONObject(bytes.toString(Charsets.UTF_8)).optString("errcode")
            } catch (_: JSONException) {
                return false
            }
            return code == "M_RINLO_CONTENT_BLOCKED"
        }
}

data class MomentsMediaTransfer internal constructor(val status: Int, val mimeType: String? = null)

// Trixnity can reject a Matrix-shaped HTTP error before execute's response block.
// Keep the same status as the raw-response path. A revoked post or a vanished
// read marker must not turn into an offline retry. Authentication stays with the SDK.
internal suspend fun <T> HttpStatement.executeMoments(
    rejected: (Int, String?) -> T,
    receive: suspend (HttpResponse) -> T,
): T = try {
    execute(receive)
} catch (failure: MatrixServerException) {
    val status = failure.statusCode.value
    if (status !in 400..599 || status == 401) throw failure
    val code = if (status == 422) (failure.errorResponse as? ErrorResponse.CustomErrorResponse)?.errorCode else null
    rejected(status, code)
}

private fun rejectedMomentsResponse(status: Int, code: String?) = MomentsResponse(status, byteArrayOf(), code)

internal suspend fun MatrixClientServerApiBaseClient.momentsGatewayRequest(
    segments: List<String>,
    query: Map<String, String>,
    jsonBody: String?,
    image: ByteArray?,
    download: Boolean,
    coverOnly: Boolean = false,
): MomentsResponse {
    require(segments.isNotEmpty() && segments.size <= 5 && segments.all {
        it.isNotEmpty() && it.length <= 255 && it != "." && it != ".." && '/' !in it && '\\' !in it
    })
    require(jsonBody == null || image == null)
    require(image == null || image.size in 1..MOMENTS_MEDIA_LIMIT_BYTES)
    require(!download || segments.size == 2 && segments[0] == "media")
    require(!coverOnly || download && query.isEmpty() && jsonBody == null && image == null)
    val pathname = "/_rinlo/client/v1/moments/" + segments.joinToString("/") { it.encodeURLPathPart() }
    val preview = segments.singleOrNull() == "publish-region"
    val maximum = when {
        preview -> 2048
        coverOnly -> MOMENTS_MEDIA_LIMIT_BYTES
        download -> MOMENTS_MOTION_LIMIT_BYTES
        else -> 1_048_576
    }
    val request = baseClient.prepareRequest(pathname) {
        method = if (jsonBody != null || image != null) HttpMethod.Post else HttpMethod.Get
        // Older clients decode the activity kind as a closed enum.
        headers.append("X-Rinlo-Mentions", "1")
        if (segments.singleOrNull() == "feed" && "author" in query) {
            headers.append("X-Rinlo-Own-Reposts", "1")
        }
        if (segments.first() == "activity" && (segments.size == 1 ||
                segments.size == 2 && (segments.last() == "count" || segments.last() == "read"))) {
            headers.append("X-Rinlo-Moderation", "1")
        }
        // The old-reader representation is the validated JPEG prefix only. Reserve the
        // large response for an intentional playback or save.
        if (!coverOnly) headers.append("X-Rinlo-Motion", "1")
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        retry { maxRetries = 0 }
        timeout {
            requestTimeoutMillis = when {
                preview -> 6_000L
                download && !coverOnly -> 60_000L
                else -> 25_000L
            }
        }
        if (preview) headers.append(HttpHeaders.CacheControl, "no-store")
        query.forEach { (key, value) -> parameter(key, value) }
        accept(if (download) ContentType.Image.Any else ContentType.Application.Json)
        when {
            jsonBody != null -> {
                contentType(ContentType.Application.Json)
                setBody(jsonBody)
            }
            image != null -> {
                contentType(ContentType.Image.JPEG)
                setBody(image)
            }
        }
    }
    return request.executeMoments(::rejectedMomentsResponse) { response ->
        val body = response.bodyAsChannel().readRemaining(maximum.toLong() + 1).readByteArray()
        check(body.size <= maximum)
        MomentsResponse(response.status.value, body)
    }
}

internal suspend fun MatrixClientServerApiBaseClient.uploadMomentsMediaStream(
    mime: String,
    size: Long,
    openSource: () -> InputStream,
    onProgress: (Long, Long) -> Unit,
    banner: Boolean = false,
): MomentsResponse {
    require(!banner || mime.startsWith("image/"))
    val limit = requireNotNull(momentsMediaByteLimit(mime))
    require(size in 1..limit.toLong())
    val control = currentCoroutineContext()[MomentUploadControl]
    control?.checkpoint()
    if (size > SingleUploadLimit) {
        require(mime == "video/mp4")
        return uploadMomentVideoParts(size, openSource, onProgress)
    }
    val content = object : OutgoingContent.WriteChannelContent() {
        override val contentType = ContentType.parse(mime)
        override val contentLength = size

        override suspend fun writeTo(channel: ByteWriteChannel) {
            withContext(Dispatchers.IO) {
                openSource().use { input ->
                    val buffer = ByteArray(MomentsTransferBufferBytes)
                    try {
                        var sent = 0L
                        onProgress(sent, size)
                        while (sent < size) {
                            val remaining = minOf(buffer.size.toLong(), size - sent).toInt()
                            val read = runInterruptible { input.read(buffer, 0, remaining) }
                            check(read > 0)
                            control?.checkpoint()
                            channel.writeFully(buffer, 0, read)
                            sent += read
                            onProgress(sent, size)
                        }
                        check(runInterruptible { input.read() } == -1)
                    } finally {
                        buffer.fill(0)
                    }
                }
            }
        }
    }
    val path = if (banner) "profiles/me/banner-upload" else "media"
    return baseClient.prepareRequest("/_rinlo/client/v1/moments/$path") {
        method = HttpMethod.Post
        headers.append("X-Rinlo-Motion", "1")
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = MomentsTransferTimeoutMs }
        accept(ContentType.Application.Json)
        setBody(content)
    }.executeMoments(::rejectedMomentsResponse) { response ->
        val bytes = response.bodyAsChannel().readRemaining(65_537).readByteArray()
        check(bytes.size <= 65_536)
        MomentsResponse(response.status.value, bytes)
    }
}

internal suspend fun MatrixClientServerApiBaseClient.downloadMomentsMediaStream(
    id: String,
    expectedMime: String?,
    expectedSize: Long?,
    destination: File,
    onProgress: (Long, Long) -> Unit,
    export: Boolean,
): MomentsMediaTransfer {
    require(momentsMediaId.matches(id))
    require(expectedMime == null || momentsMediaByteLimit(expectedMime) != null)
    require(expectedSize == null || expectedSize in 1..MOMENTS_VIDEO_LIMIT_BYTES.toLong())
    require(!destination.exists() && destination.parentFile?.isDirectory == true)
    return baseClient.prepareRequest("/_rinlo/client/v1/moments/media/${id.encodeURLPathPart()}") {
        method = HttpMethod.Get
        headers.append("X-Rinlo-Motion", "1")
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        retry { maxRetries = 0 }
        timeout {
            requestTimeoutMillis = if (expectedMime == "video/mp4" && (expectedSize ?: 0) > SingleUploadLimit)
                30L * 60 * 1000 else MomentsTransferTimeoutMs
        }
        if (export) parameter("export", "1")
        accept(expectedMime?.let { ContentType.parse(it) } ?: ContentType.Image.Any)
    }.executeMoments({ status, _ -> MomentsMediaTransfer(status) }) { response ->
        val status = response.status.value
        if (status !in 200..299) return@executeMoments MomentsMediaTransfer(status)
        val mime = response.headers[HttpHeaders.ContentType]?.let { ContentType.parse(it).withoutParameters().toString() }
        check(mime != null && (expectedMime?.let { it == mime } ?: (mime in LegacyStillTypes)))
        val limit = checkNotNull(momentsMediaByteLimit(mime))
        val size = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        check(size != null && size in 1..limit.toLong() && (expectedSize == null || size == expectedSize))
        val staged = File.createTempFile(".rinlo-moment-", ".partial", destination.parentFile)
        try {
            val body = response.bodyAsChannel()
            staged.outputStream().buffered(MomentsTransferBufferBytes).use { output ->
                val buffer = ByteArray(MomentsTransferBufferBytes)
                try {
                    var received = 0L
                    onProgress(received, size)
                    while (received < size) {
                        currentCoroutineContext().ensureActive()
                        val read = body.readAvailable(buffer, 0, minOf(buffer.size.toLong(), size - received).toInt())
                        check(read > 0)
                        output.write(buffer, 0, read)
                        received += read
                        onProgress(received, size)
                    }
                    check(body.readAvailable(buffer, 0, 1) == -1)
                } finally {
                    buffer.fill(0)
                }
            }
            currentCoroutineContext().ensureActive()
            Files.move(staged.toPath(), destination.toPath())
            MomentsMediaTransfer(status, mime)
        } finally {
            staged.delete()
        }
    }
}

private val LegacyStillTypes = setOf("image/jpeg", "image/png", "image/webp")
