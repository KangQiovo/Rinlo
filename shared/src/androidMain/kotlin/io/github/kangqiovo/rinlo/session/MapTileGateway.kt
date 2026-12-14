package io.github.kangqiovo.rinlo.session

import android.graphics.BitmapFactory
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.utils.io.readRemaining
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.readByteArray

private const val TileLimit = 512 * 1024
private const val SevenDays = 604_800L

// Only temporary transport/server failures may switch the visible map to anonymous tiles.
internal class MapRelayUnavailable : IOException()

internal suspend fun MatrixClientServerApiBaseClient.mapTileRequest(
    zoom: Int, x: Int, y: Int, cacheRoot: File,
): ByteArray? {
    require(zoom in 1..19 && x in 0 until (1 shl zoom) && y in 0 until (1 shl zoom))
    val path = "/_rinlo/client/v1/tiles/$zoom/$x/$y.png"
    val key = MessageDigest.getInstance("SHA-256").digest(path.encodeToByteArray()).toHexString()
    val file = cacheRoot.resolve("rinlo-routed-tiles").resolve("$key.tile")
    currentCoroutineContext().ensureActive()
    TileCache.read(file)?.let { return it }
    // Trixnity installs its own validator, independent of Ktor's expectSuccess flag.
    // Do not retry HTTP errors or expose their response bodies in the UI.
    return try {
        baseClient.prepareGet(path) {
            attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
            retry { maxRetries = 0 }
            timeout { requestTimeoutMillis = 12_000 }
            accept(ContentType.Image.PNG)
        }.execute { response ->
            if (response.status.value in 500..599 || response.status.value == 408) throw MapRelayUnavailable()
            val type = response.headers["Content-Type"]?.substringBefore(';')?.trim()
            if (response.status.value != 200 || !type.equals("image/png", true)) return@execute null
            val length = response.headers["Content-Length"]?.let { it.toIntOrNull() ?: return@execute null }
            if (length != null && length !in 1..TileLimit) return@execute null
            val bytes = response.bodyAsChannel().readRemaining(TileLimit + 1L).readByteArray()
            if ((length != null && bytes.size != length) || !validTile(bytes)) return@execute null
            currentCoroutineContext().ensureActive()
            val now = System.currentTimeMillis()
            val ttl = tileFreshness(response.headers, now)
            if (ttl > 0) TileCache.store(file, bytes, now + ttl)
            bytes
        }
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        val code = when (failure) {
            is ResponseException -> failure.response.status.value
            is MatrixServerException -> failure.statusCode.value
            is java.net.SocketException, is java.net.UnknownHostException, is java.io.EOFException,
            is java.io.InterruptedIOException, is io.ktor.client.plugins.HttpRequestTimeoutException ->
                throw MapRelayUnavailable()
            else -> throw failure
        }
        if (code in 500..599 || code == 408) throw MapRelayUnavailable()
        null
    }
}

private fun validTile(bytes: ByteArray): Boolean {
    if (bytes.size !in 1..TileLimit) return false
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    return options.outWidth == 256 && options.outHeight == 256 && options.outMimeType == "image/png"
}

internal fun tileFreshness(headers: Headers, now: Long): Long {
    fun directives(name: String) = headers.getAll(name).orEmpty().flatMap { line ->
        line.split(',').map { it.trim().lowercase() }
    }
    // Only cache the common PNG representation. Never persist Vary keys or authentication headers.
    if (directives("Vary").any { it !in setOf("accept", "accept-encoding", "origin") }) return 0
    val control = directives("Cache-Control")
    if (control.any { it.substringBefore('=').trim() in setOf("no-cache", "no-store") } ||
        "no-cache" in directives("Pragma")) return 0
    val maxAge = control.filter { it.substringBefore('=').trim() == "max-age" }
    fun date(value: String) = runCatching {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()
    val sent = headers["Date"]?.let { date(it) ?: return 0 } ?: now
    val age = headers["Age"]?.let { it.toLongOrNull()?.takeIf { age -> age >= 0 } ?: return 0 } ?: 0
    val lifetime = when {
        maxAge.isNotEmpty() -> {
            val seconds = maxAge.singleOrNull()?.substringAfter('=')?.trim()?.trim('"')?.toLongOrNull() ?: return 0
            seconds.coerceIn(0, Int.MAX_VALUE.toLong()) * 1000
        }
        headers["Expires"] != null -> (date(checkNotNull(headers["Expires"])) ?: return 0) - sent
        else -> SevenDays * 1000
    }
    return (lifetime - maxOf(now - sent, age.coerceAtMost(Int.MAX_VALUE.toLong()) * 1000)).coerceAtLeast(0)
}

// The Matrix transport deliberately disables HTTP caching. Retain only public PNG bytes and expiry.
private object TileCache {
    private const val Limit = 8L * 1024 * 1024
    private val filename = Regex("[0-9a-f]{64}\\.tile")

    @Synchronized
    fun read(file: File): ByteArray? = try {
        if (file.length() !in 9L..(TileLimit + 8L)) null else DataInputStream(file.inputStream().buffered()).use {
            if (it.readLong() <= System.currentTimeMillis()) null
            else it.readNBytes(TileLimit + 1).takeIf(::validTile)
        }
    } catch (_: IOException) { null }

    @Synchronized
    fun store(file: File, bytes: ByteArray, expires: Long) {
        val directory = file.parentFile ?: return
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return
            val entries = directory.listFiles()?.filter { filename.matches(it.name) } ?: return
            var total = entries.sumOf { it.length() } + bytes.size + 8
            if (total > Limit) for (entry in entries.sortedBy { it.lastModified() }) {
                val size = entry.length()
                if (entry.delete()) total -= size
                if (total <= Limit) break
            }
            if (total > Limit) return
            val staging = directory.resolve("incoming.part")
            DataOutputStream(staging.outputStream().buffered()).use {
                it.writeLong(expires)
                it.write(bytes)
            }
            if (!staging.renameTo(file)) staging.delete()
        } catch (_: IOException) {
            // A full cache volume must not make a valid response unusable.
            directory.resolve("incoming.part").delete()
        }
    }
}
