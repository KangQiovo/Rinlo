package io.github.kangqiovo.rinlo

import android.media.MediaMetadataRetriever
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.kangqiovo.rinlo.ui.MomentsMediaReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private typealias CoverReader = suspend (Long, Int) -> ByteArray

private suspend fun decodeVideoCover(size: Long, read: CoverReader): ImageBitmap? =
    withContext(Dispatchers.IO) {
        MomentMovieDataSource(size, coroutineContext.job, read).use { stream ->
            MediaMetadataRetriever().use { decoder ->
                decoder.setDataSource(stream)
                decoder.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 512, 512)
                    ?.asImageBitmap()
            }
        }
    }

/**
 * Decoded first frames live only in the active account's memory. An authorized page can
 * renew access to an immutable attachment without fetching another MP4 or decoding it.
 * Scrolling and cache hits never extend the permission window themselves.
 */
internal class MomentVideoCovers(
    maxBytes: Int = 12 * 1024 * 1024,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val decode: suspend (Long, CoverReader) -> ImageBitmap? = ::decodeVideoCover,
) {
    private val workers = Semaphore(2)
    // Bound bookkeeping even for a long timeline. Concurrent tiles showing the same
    // clip wait for one decode, while a memory hit never queues behind another video.
    private val lanes = Array(32) { Mutex() }
    private class Poster(val image: ImageBitmap, var checkedAt: Long)
    private val posters = object : LruCache<MomentsMediaReference, Poster>(maxBytes) {
        override fun sizeOf(key: MomentsMediaReference, value: Poster): Int =
            value.image.asAndroidBitmap().allocationByteCount
    }
    @Volatile private var generation = 0L

    @Synchronized fun clear() {
        generation++
        posters.evictAll()
    }

    @Synchronized fun cached(media: MomentsMediaReference): ImageBitmap? =
        posters.get(media)?.takeIf { now() - it.checkedAt in 0L..<30_000L }?.image

    /** Call only for the actual response rows, never retained pages or a speculative route. */
    @Synchronized fun authorized(media: MomentsMediaReference) {
        posters.get(media)?.checkedAt = now()
    }

    suspend fun get(
        media: MomentsMediaReference, visible: () -> Boolean, read: CoverReader,
    ): ImageBitmap? {
        val size = media.size ?: return null
        val version = generation
        fun current() = generation == version && visible()
        if (!current()) return null
        cached(media)?.let { return it }
        return lanes[media.id.hashCode() and (lanes.size - 1)].withLock {
            if (!current()) return@withLock null
            cached(media)?.let { return@withLock it }
            val image = try {
                val retained = posters.get(media)?.image
                if (retained != null) {
                    // A retained feed may be visible before its refresh returns. Keep the
                    // previous 30 s access bound even then, without another frame extraction.
                    val proof = read(0L, 1)
                    proof.fill(0)
                    if (proof.size != 1) return@withLock null
                    retained
                } else workers.withPermit {
                    if (current()) decode(size, read) else null
                }
            } catch (_: Exception) {
                // The retriever can translate a cancelled read into a decoder failure.
                // Propagate tile cancellation while allowing an individual failed cover to fall back.
                currentCoroutineContext().ensureActive()
                null
            } ?: return@withLock null
            currentCoroutineContext().ensureActive()
            if (!current()) return@withLock null
            synchronized(this) {
                if (generation != version) return@withLock null
                posters.put(media, Poster(image, now()))
            }
            image
        }
    }
}
