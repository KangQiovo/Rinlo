package io.github.kangqiovo.rinlo

import android.content.ContentResolver
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.session.ChatFileLimit
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface ChatVideoCompressionResult {
    /** The caller owns the private file until it is consumed by the encrypted attachment pipeline. */
    class Compressed(val file: File, val details: ChatFileDetails) : ChatVideoCompressionResult, AutoCloseable {
        override fun close() { file.delete() }
    }

    /** originalFits describes only the byte limit. Null means the original length is unknown. */
    data class KeepOriginal(val reason: Reason, val originalFits: Boolean?) : ChatVideoCompressionResult

    enum class Reason { AlreadyCompact, Busy, CannotRead, InputTooLarge, LowStorage, UnsupportedVideo, ExportFailed, NotSmaller }
}

/** Android-only, local H.264/MP4 export. The source URI is never handed to a network-capable player. */
@OptIn(UnstableApi::class)
internal class ChatVideoCompressor(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.cacheDir, "rinlo-video-compression")

    /** Null progress means indeterminate. The callback runs on Main. Cancellation propagates. */
    suspend fun compress(uri: Uri, onProgress: (Int?) -> Unit = {}): ChatVideoCompressionResult {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) {
            return keep(Reason.CannotRead, null)
        }
        if (!operation.tryLock()) return keep(Reason.Busy, null)
        var source: File? = null
        var output: File? = null
        var originalFits: Boolean? = null
        var readSource = false
        try {
            withContext(Dispatchers.Main.immediate) { onProgress(null) }
            val input = withContext(Dispatchers.IO) {
                if (!directory.isDirectory && !directory.mkdirs()) return@withContext null
                cleanPreviousProcess()
                if (directory.usableSpace < MaxInputBytes + 2 * MaxEncodedBytes) return@withContext null
                File.createTempFile(SourcePrefix, ".media", directory).also { source = it }
            } ?: return keep(Reason.LowStorage, null)
            // Unknown-length originals can exceed the encoder input budget and still fit as streamed files.
            val sourceSize = copySource(uri, input) ?: return keep(Reason.InputTooLarge, null)
            originalFits = sourceSize in 1..ChatFileLimit
            readSource = true
            val inputInfo = withContext(Dispatchers.IO) { videoInfo(input) }
                ?: return keep(Reason.UnsupportedVideo, originalFits)
            if (isCompact(inputInfo, sourceSize)) return keep(Reason.AlreadyCompact, originalFits)
            val plan = exportPlan(inputInfo, sourceSize) ?: return keep(Reason.UnsupportedVideo, originalFits)
            val file = withContext(Dispatchers.IO) {
                File.createTempFile(OutputPrefix, ".mp4", directory).also { output = it }
            }
            val exported = withTimeoutOrNull(ExportTimeoutMs) { exportWithDecoderFallback(input, file, plan, onProgress) }
                ?: return keep(Reason.ExportFailed, originalFits)
            val bytes = withContext(Dispatchers.IO) { file.length() }
            if (bytes <= 0 || bytes > MaxEncodedBytes || bytes >= sourceSize) return keep(Reason.NotSmaller, originalFits)
            val valid = withContext(Dispatchers.IO) {
                exported.videoMimeType == MimeTypes.VIDEO_H264 && exported.videoFrameCount > 0 &&
                    videoInfo(file)?.let { matchesSource(inputInfo, it) } == true
            }
            if (!valid) return keep(Reason.ExportFailed, originalFits)
            if (!withContext(Dispatchers.IO) { input.delete() || !input.exists() }) {
                return keep(Reason.ExportFailed, originalFits)
            }
            source = null
            withContext(Dispatchers.Main.immediate) { onProgress(100) }
            currentCoroutineContext().ensureActive()
            val result = ChatVideoCompressionResult.Compressed(file, ChatFileDetails("video.mp4", "video/mp4", bytes))
            output = null
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return keep(if (readSource) Reason.ExportFailed else Reason.CannotRead, originalFits)
        } finally {
            try {
                if (source != null || output != null) withContext(NonCancellable + Dispatchers.IO) {
                    source?.delete()
                    output?.delete()
                }
            } finally {
                operation.unlock()
            }
        }
    }

    private suspend fun copySource(uri: Uri, output: File): Long? = withContext(Dispatchers.IO) {
        val buffer = ByteArray(64 * 1024)
        try {
            val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Video input unavailable")
            input.use { from ->
                output.outputStream().use { to ->
                    var bytes = 0L
                    while (true) {
                        ensureActive()
                        val count = from.read(buffer)
                        if (count == -1) break
                        if (count <= 0) throw IOException("Empty video read")
                        bytes += count
                        if (bytes > MaxInputBytes) return@withContext null
                        to.write(buffer, 0, count)
                    }
                    bytes
                }
            }
        } finally {
            buffer.fill(0)
        }
    }

    private suspend fun exportWithDecoderFallback(
        input: File, output: File, plan: ExportPlan, onProgress: (Int?) -> Unit,
    ): ExportResult? = try {
        export(input, output, plan, MediaCodecSelector.DEFAULT, onProgress)
    } catch (failure: ExportException) {
        if (!isRetryableVideoDecodeFailure(failure)) throw failure
        // The first Transformer has been released. Reuse the verified local input and discard its partial MP4.
        val failedDecoder = failure.codecInfo?.name
        val softwareVideo = MediaCodecSelector { mime, secure, tunneling ->
            val candidates = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
            if (MimeTypes.isVideo(mime)) candidates.filter { it.softwareOnly && it.name != failedDecoder } else candidates
        }
        withContext(Dispatchers.IO) { output.outputStream().close() }
        withContext(Dispatchers.Main.immediate) { onProgress(null) }
        export(input, output, plan, softwareVideo, onProgress)
    }

    private suspend fun export(
        input: File, output: File, plan: ExportPlan, decoderSelector: MediaCodecSelector, onProgress: (Int?) -> Unit,
    ): ExportResult? =
        withContext(Dispatchers.Main.immediate) {
            val result = CompletableDeferred<ExportResult>()
            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    result.complete(exportResult)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    result.completeExceptionally(exportException)
                }
            }
            val encoder = DefaultEncoderFactory.Builder(app)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(plan.videoBitrate).build())
                .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(AudioBitrate).build())
                .build()
            val decoder = DefaultDecoderFactory.Builder(app)
                .setMediaCodecSelector(decoderSelector)
                .setEnableDecoderFallback(true)
                .build()
            val loader = ExoPlayerAssetLoader.Factory(
                app, decoder, Clock.DEFAULT,
                ProgressiveMediaSource.Factory(FileDataSource.Factory()),
            )
            val transformer = Transformer.Builder(app)
                .setUsePlatformDiagnostics(false)
                .setAssetLoaderFactory(loader)
                .setEncoderFactory(encoder)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(listener)
                .build()
            val effects = plan.outputHeight?.let { height -> listOf<Effect>(Presentation.createForHeight(height)) }.orEmpty()
            val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input)))
                .setEffects(Effects(emptyList(), effects))
                .build()
            try {
                transformer.start(item, output.absolutePath)
                val holder = ProgressHolder()
                var last: Int? = null
                while (!result.isCompleted) {
                    if (output.length() > plan.outputLimit) return@withContext null
                    val progress = if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        holder.progress.coerceIn(0, 99)
                    } else null
                    if (progress != last) {
                        last = progress
                        onProgress(progress)
                    }
                    delay(200)
                }
                result.await()
            } finally {
                transformer.removeListener(listener)
                transformer.cancel()
            }
        }

    /** These prefixes live in a dedicated, non-provider cache directory. Only a fresh process sweeps them. */
    private fun cleanPreviousProcess() {
        if (cleaned) return
        directory.listFiles()?.forEach {
            if (it.isFile && (it.name.startsWith(SourcePrefix) || it.name.startsWith(OutputPrefix))) it.delete()
        }
        cleaned = true
    }

    private fun isRetryableVideoDecodeFailure(failure: ExportException): Boolean {
        val codec = failure.codecInfo
        if (codec != null && (!codec.isVideo || !codec.isDecoder)) return false
        return failure.errorCode == ExportException.ERROR_CODE_DECODER_INIT_FAILED ||
            failure.errorCode == ExportException.ERROR_CODE_DECODING_FAILED ||
            failure.errorCode == ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
    }

    private fun keep(reason: Reason, originalFits: Boolean?) = ChatVideoCompressionResult.KeepOriginal(reason, originalFits)

    private companion object {
        val operation = Mutex()
        var cleaned = false
        const val SourcePrefix = "video-source-"
        const val OutputPrefix = "video-export-"
        const val ExportTimeoutMs = 5L * 60 * 1_000
    }
}

private typealias Reason = ChatVideoCompressionResult.Reason

private data class VideoInfo(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val mime: String,
    val audioTracks: Int,
) {
    val longSide: Int get() = maxOf(width, height)
}

private data class ExportPlan(val videoBitrate: Int, val outputHeight: Int?, val outputLimit: Long)

internal const val ChatVideoInputLimit = 128L * 1024 * 1024
private const val MaxInputBytes = ChatVideoInputLimit
private const val MaxEncodedBytes = 32L * 1024 * 1024
private const val MaxDurationMs = 10L * 60 * 1_000
private const val MaxDisplaySide = 1280
private const val AudioBitrate = 128_000
private const val MaxVideoBitrate = 2_400_000
private const val MinVideoBitrate = 200_000

private fun videoInfo(file: File): VideoInfo? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        var videoMime: String? = null
        var audioTracks = 0
        for (index in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) {
                if (videoMime != null) return null
                videoMime = mime
            } else if (mime.startsWith("audio/")) audioTracks++
        }
        if (videoMime == null || audioTracks > 1) return null
        return MediaMetadataRetriever().use { metadata ->
            metadata.setDataSource(file.absolutePath)
            val width = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                ?.takeIf { it > 0 } ?: return null
            val height = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                ?.takeIf { it > 0 } ?: return null
            val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?.takeIf { it > 0 } ?: return null
            val rotation = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            when (rotation) {
                0, 180 -> VideoInfo(width, height, duration, videoMime, audioTracks)
                90, 270 -> VideoInfo(height, width, duration, videoMime, audioTracks)
                else -> null
            }
        }
    } catch (_: RuntimeException) {
        return null
    } catch (_: IOException) {
        return null
    } finally {
        extractor.release()
    }
}

private fun isCompact(info: VideoInfo, sourceBytes: Long): Boolean =
    sourceBytes <= MaxEncodedBytes && info.longSide <= MaxDisplaySide &&
        (sourceBytes < 512 * 1024 || sourceBytes * 8_000 / info.durationMs <= MaxVideoBitrate + AudioBitrate)

private fun exportPlan(info: VideoInfo, sourceBytes: Long): ExportPlan? {
    if (info.durationMs > MaxDurationMs || info.longSide > 4096 || info.width.toLong() * info.height > 9_000_000) return null
    val limit = minOf(MaxEncodedBytes, sourceBytes - 1)
    val byteBudget = limit * 85 / 100
    val audioBudget = if (info.audioTracks == 0) 0 else AudioBitrate
    val bitRate = minOf(MaxVideoBitrate.toLong(), byteBudget * 8_000 / info.durationMs - audioBudget).toInt()
    if (bitRate < MinVideoBitrate) return null
    val longSide = when {
        bitRate < 600_000 -> 640
        bitRate < 1_200_000 -> 960
        else -> MaxDisplaySide
    }
    val height = if (info.longSide > longSide) {
        ((info.height * longSide / info.longSide) / 2 * 2).takeIf { it >= 2 } ?: return null
    } else null
    return ExportPlan(bitRate, height, limit)
}

private fun matchesSource(source: VideoInfo, encoded: VideoInfo): Boolean {
    if (encoded.mime != MimeTypes.VIDEO_H264 || encoded.audioTracks != source.audioTracks) return false
    if (encoded.longSide > minOf(source.longSide, MaxDisplaySide) + 4) return false
    val durationTolerance = (source.durationMs / 100).coerceIn(60L, 500L).coerceAtMost(source.durationMs / 3)
    if (abs(source.durationMs - encoded.durationMs) > durationTolerance) return false
    val expected = source.width.toDouble() / source.height
    val actual = encoded.width.toDouble() / encoded.height
    return abs(expected - actual) <= expected * 0.02
}
