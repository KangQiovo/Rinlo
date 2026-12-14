package io.github.kangqiovo.rinlo

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One open preview owns one index and at most one outgoing copy, including during retries. */
internal class AvatarShareSender(
    private val original: ByteArray,
    private val sameOwner: () -> Boolean,
    private val rooms: () -> List<DirectRoom>,
    private val send: suspend (String, ByteArray) -> Unit,
) {
    private val index = ShareRoomIndex()
    private val lane = Mutex()
    @Volatile private var closed = false

    fun active() = !closed && sameOwner()

    fun release() {
        closed = true
        original.fill(0)
    }

    private fun eligible(target: DirectRoom): Boolean {
        if (!active() || target.membership != DirectMembership.JOINED) return false
        val live = index.resolve(rooms(), target.id) ?: return false
        return live.membership == DirectMembership.JOINED && live.peerId == target.peerId &&
            live.isSelf == target.isSelf && (live.group == null) == (target.group == null)
    }

    suspend fun enqueue(target: DirectRoom): Boolean = withContext(Dispatchers.Default) {
        lane.withLock {
            if (!eligible(target)) return@withLock false
            val copy = original.copyOf()
            try {
                // The preview can close or the room can change while indexing or copying.
                if (!eligible(target) || !active()) return@withLock false
                currentCoroutineContext().ensureActive()
                send(target.id, copy)
                true
            } finally {
                copy.fill(0)
            }
        }
    }
}

/** Each login owner has its own small in-memory cache, including lookups for unsynced invitees. */
internal class AvatarImages(
    private val resolveLocation: suspend (String) -> String?,
    private val download: suspend (String) -> ByteArray?,
) {
    private data class Location(val value: String?, val expiresAt: Long)

    private val locations = LruCache<String, Location>(48)
    private val images = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val requests = List(3) { Mutex() }

    fun cached(userId: String?, mxc: String?): ImageBitmap? {
        val url = mxc ?: userId?.let(::cachedLocation)?.value ?: return null
        return images.get(url)?.asImageBitmap()
    }

    suspend fun load(userId: String?, mxc: String?, preview: Boolean = false): ImageBitmap? = withContext(Dispatchers.IO) {
        val key = mxc ?: userId ?: return@withContext null
        // The list reuses its small thumbnails. An open preview holds its larger bitmap only while displayed.
        requests[(key.hashCode() and Int.MAX_VALUE) % requests.size].withLock {
            try {
                val url = mxc ?: lookup(checkNotNull(userId)) ?: return@withLock null
                if (!preview) images.get(url)?.let { return@withLock it.asImageBitmap() }
                val bytes = download(url) ?: return@withLock null
                val decoded = decodeAvatar(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), if (preview) 512 else 192)
                if (!preview) images.put(url, decoded)
                decoded.asImageBitmap()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun original(userId: String?, mxc: String?): AvatarBytes? {
        var pending: ByteArray? = null
        try {
            return withContext(Dispatchers.IO) {
                val key = mxc ?: userId ?: return@withContext null
                requests[(key.hashCode() and Int.MAX_VALUE) % requests.size].withLock {
                    val url = mxc ?: lookup(checkNotNull(userId)) ?: return@withLock null
                    val bytes = download(url) ?: return@withLock null
                    pending = bytes
                    var mime = ""
                    val bitmap = decodeAvatar(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), 2048) { mime = it }
                    val extension = when (mime) {
                        "image/jpeg" -> "jpg"
                        "image/png" -> "png"
                        "image/webp" -> "webp"
                        else -> return@withLock null
                    }
                    AvatarBytes(bitmap.asImageBitmap(), bytes, mime, extension)
                }
            }?.also { pending = null }
        } finally {
            pending?.fill(0)
        }
    }

    private fun cachedLocation(userId: String): Location? =
        locations.get(userId)?.takeIf { it.expiresAt > SystemClock.elapsedRealtime() }

    private suspend fun lookup(userId: String): String? {
        val now = SystemClock.elapsedRealtime()
        val cached = cachedLocation(userId)
        if (cached != null) return cached.value
        val url = resolveLocation(userId)
        locations.put(userId, Location(url, now + 60_000L))
        return url
    }
}

private fun decodeAvatar(source: ImageDecoder.Source, maximumSide: Int, onMime: (String) -> Unit = {}): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        onMime(info.mimeType)
        val width = info.size.width
        val height = info.size.height
        require(width > 0 && height > 0 && width.toLong() * height <= 100_000_000L)
        val ratio = minOf(1f, maximumSide.toFloat() / maxOf(width, height))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize((width * ratio).roundToInt().coerceAtLeast(1), (height * ratio).roundToInt().coerceAtLeast(1))
    }

internal class AvatarBytes(
    val bitmap: ImageBitmap,
    val bytes: ByteArray,
    val mime: String,
    private val extension: String,
) {
    suspend fun save(resolver: ContentResolver, current: () -> Boolean): Uri? {
        if (!current()) return null
        val data = bytes.copyOf()
        try {
            return withContext(Dispatchers.IO) {
                val attributes = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "Rinlo-Avatar-" + UUID.randomUUID() + "." + extension)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Rinlo")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val uri = resolver.insert(collection, attributes) ?: return@withContext null
                var published = false
                try {
                    resolver.openOutputStream(uri, "w")?.use { it.write(data) } ?: return@withContext null
                    if (!withContext(Dispatchers.Main.immediate) { current() }) return@withContext null
                    currentCoroutineContext().ensureActive()
                    val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    published = resolver.update(uri, ready, null, null) == 1
                    uri.takeIf { published }
                } finally {
                    if (!published) {
                        try {
                            resolver.delete(uri, null, null)
                        } catch (_: RuntimeException) {
                            // Keep the original failure. An unavailable provider must not turn a pending row into a success.
                        }
                    }
                }
            }
        } finally {
            data.fill(0)
        }
    }
}
