package io.github.kangqiovo.rinlo.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val TileCacheBytes = 24L * 1024 * 1024
private const val MaximumTileBytes = 512 * 1024

/** A separate, anonymous HTTPS client. The only transmitted location data is the visible tile area. */
internal class ChatMapTileSource private constructor(directory: File) {
    private val client = OkHttpClient.Builder()
        .cache(Cache(directory, TileCacheBytes))
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(8, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.code == 200 && response.header("Cache-Control") == null && response.header("Expires") == null) {
                response.newBuilder().header("Cache-Control", "max-age=604800").build()
            } else response
        }
        .build()

    suspend fun load(tile: ChatMapTile): ImageBitmap? = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder()
            .url("https://tile.openstreetmap.org/${tile.zoom}/${tile.column}/${tile.row}.png")
            .header("User-Agent", "RinloSource/1 (Android)")
            .header("Accept", "image/png")
            .build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (e is java.net.SocketException || e is java.net.UnknownHostException ||
                    e is java.io.InterruptedIOException || e is java.io.EOFException
                ) continuation.resumeWithException(e) else continuation.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { if (continuation.isActive) decodeTile(it) else null }
                    continuation.resume(result)
                } catch (error: IOException) {
                    if (response.code == 200) continuation.resumeWithException(error) else continuation.resume(null)
                }
            }
        })
    }

    private fun decodeTile(response: Response): ImageBitmap? {
        val type = response.header("Content-Type")?.substringBefore(';')?.trim()
        if (response.code != 200 || !type.equals("image/png", ignoreCase = true)) return null
        val body = response.body
        if (body.contentLength() > MaximumTileBytes) return null
        val bytes = body.byteStream().readNBytes(MaximumTileBytes + 1)
        return decodeTile(bytes)
    }

    suspend fun loadRouted(tile: ChatMapTile, route: RinloMapRoute): ImageBitmap? {
        val bytes = route(tile.zoom, tile.column, tile.row) ?: return null
        return withContext(Dispatchers.Default) { decodeTile(bytes) }
    }

    private fun decodeTile(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty() || bytes.size > MaximumTileBytes) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth != 256 || bounds.outHeight != 256 || bounds.outMimeType != "image/png") return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }

    companion object {
        private var instance: ChatMapTileSource? = null

        @Synchronized
        fun get(context: Context): ChatMapTileSource = instance ?: ChatMapTileSource(
            context.cacheDir.resolve("rinlo-map-tiles"),
        ).also { instance = it }
    }
}
