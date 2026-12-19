package io.github.kangqiovo.rinlo

import android.media.MediaDataSource
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import io.github.kangqiovo.rinlo.session.MOMENTS_VIDEO_LIMIT_BYTES
import io.github.kangqiovo.rinlo.session.MOMENTS_VIDEO_RANGE_LIMIT
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking

/** A single private window per preview, never a disk cache or an authenticated URL shared with a player. */
private class MovieWindow(
    val total: Long,
    private val fetch: suspend (Long, Int) -> ByteArray,
    private val thumbnail: Boolean,
) {
    init { require(total in 1..MOMENTS_VIDEO_LIMIT_BYTES.toLong()) }

    private var start = 0L
    private var bytes = ByteArray(0)
    private var requests = 0

    // Called only on a media loader thread or MediaMetadataRetriever's data-source callback.
    @Synchronized
    fun copy(lifetime: Job, position: Long, output: ByteArray, offset: Int, length: Int): Int {
        if (!lifetime.isActive) throw IOException("Video source closed")
        if (position < 0 || offset < 0 || length < 0 || offset > output.size - length) {
            throw IOException("Invalid video read")
        }
        if (length == 0) return 0
        if (position >= total) return -1
        if (position !in start until start + bytes.size) {
            if (thumbnail && requests >= 8) throw IOException("Cover read budget reached")
            val sequential = bytes.isNotEmpty() && position == start + bytes.size
            val block = if (sequential && !thumbnail) MOMENTS_VIDEO_RANGE_LIMIT else 256 * 1024
            val count = minOf(total - position, block.toLong()).toInt()
            clear()
            requests++
            val data = try {
                runBlocking(lifetime) { fetch(position, count) }
            } catch (_: CancellationException) {
                // MediaDataSource and Media3 report read failures through IOException.
                throw IOException("Video range cancelled")
            } catch (_: Exception) {
                throw IOException("Video range unavailable")
            }
            if (data.size != count || !lifetime.isActive) {
                data.fill(0)
                throw IOException("Invalid video range")
            }
            start = position
            bytes = data
        }
        val source = (position - start).toInt()
        val copied = minOf(length, bytes.size - source)
        bytes.copyInto(output, offset, source, source + copied)
        return copied
    }

    @Synchronized
    fun clear() {
        bytes.fill(0)
        bytes = ByteArray(0)
    }
}

/** Feed posters get at most 2 MiB per attempt, including seeks to a trailing MP4 index. */
internal class MomentMovieDataSource(
    total: Long, owner: Job, read: suspend (Long, Int) -> ByteArray,
) : MediaDataSource() {
    // Validate first. A failed constructor cannot close a child job attached to the decoder.
    private val window = MovieWindow(total, read, thumbnail = true)
    // The tile can cancel a running range. Closing the source or a failed fetch must not cancel the tile.
    private val lifetime = SupervisorJob(owner)

    override fun getSize(): Long = window.total

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
        window.copy(lifetime, position, buffer, offset, size)

    override fun close() {
        lifetime.cancel()
        window.clear()
    }
}

@OptIn(UnstableApi::class)
internal class MomentPlayerSource(
    total: Long, fetch: suspend (Long, Int) -> ByteArray, private val lifetime: Job,
) : BaseDataSource(true) {
    private val window = MovieWindow(total, fetch, thumbnail = false)
    private var position = 0L
    private var end = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        if (dataSpec.uri != MovieUri || dataSpec.position !in 0..window.total) throw IOException("Invalid seek")
        position = dataSpec.position
        val available = window.total - position
        val length = if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else minOf(dataSpec.length, available)
        end = position + length
        opened = true
        transferStarted(dataSpec)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!opened || position >= end) return C.RESULT_END_OF_INPUT
        val count = window.copy(lifetime, position, buffer, offset, minOf(length.toLong(), end - position).toInt())
        if (count > 0) {
            position += count
            bytesTransferred(count)
        }
        return count
    }

    override fun getUri(): Uri? = MovieUri.takeIf { opened }

    override fun close() {
        window.clear()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    companion object {
        val MovieUri: Uri = Uri.parse("rinlo-movie:///preview.mp4")
    }
}
