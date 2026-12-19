package io.github.kangqiovo.rinlo

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import io.github.kangqiovo.rinlo.ui.VideoEdits
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun readPreviewVideo(file: File): VideoEdits? = withContext(Dispatchers.IO) {
    try {
        MediaMetadataRetriever().use { reader ->
            file.inputStream().use { reader.setDataSource(it.fd) }
            if (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return@withContext null
            val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull()
                ?.takeIf { it > 0 } ?: return@withContext null
            VideoEdits(duration, hasAudio = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
        }
    } catch (_: Exception) {
        ensureActive()
        null
    }
}

/** Both paths need a clipping-aware factory, restricted to the caller's local file. */
@OptIn(UnstableApi::class, ExperimentalApi::class)
internal fun previewVideoSources() = DefaultMediaSourceFactory(FileDataSource.Factory())
    .setEnableClippingInMediaPeriod(true)

@OptIn(UnstableApi::class)
internal fun softwareVideoDecoder(exclude: String? = null) = MediaCodecSelector { mime, secure, tunneling ->
    val candidates = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
    if (MimeTypes.isVideo(mime)) candidates.filter { it.softwareOnly && it.name != exclude } else candidates
}

@OptIn(UnstableApi::class)
internal fun VideoEdits.clip(file: File): MediaItem {
    val range = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs.toLong())
    if (endMs < durationMs) range.setEndPositionMs(endMs.toLong())
    return MediaItem.Builder().setUri(Uri.fromFile(file)).setClippingConfiguration(range.build()).build()
}

@OptIn(UnstableApi::class)
internal object PreviewVideoExport {
    private val operation = Mutex()
    private const val DIRECTORY = "rinlo-video-edits"
    private const val PREFIX = "edited-"
    private const val MIN_FREE_BYTES = 8L * 1024 * 1024

    /** The caller owns the original. The new file is private and valid only during saveCopy. */
    suspend fun save(
        context: Context,
        source: File,
        edits: VideoEdits,
        onProgress: (Int?) -> Unit = {},
        saveCopy: suspend (File) -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!operation.tryLock()) return@withContext false
        val app = context.applicationContext
        var output: File? = null
        try {
            val directory = File(app.cacheDir, DIRECTORY)
            if (!directory.isDirectory && !directory.mkdirs()) return@withContext false
            // With only one active writer, leftover files here are interrupted exports.
            directory.listFiles()?.forEach {
                if (it.name.startsWith(PREFIX) && it.extension == "mp4" && it.isFile && it != source) it.delete()
            }
            if (directory.usableSpace < MIN_FREE_BYTES) return@withContext false
            val file = File.createTempFile(PREFIX, ".mp4", directory)
            output = file
            val lengthMs = edits.endMs - edits.startMs
            val result = withTimeoutOrNull(300_000L + 4L * lengthMs) {
                try {
                    transcode(app, source, file, edits, onProgress, MediaCodecSelector.DEFAULT)
                } catch (failure: ExportException) {
                    // Some AVC decoders start successfully and fail only when receiving frames.
                    val codec = failure.codecInfo
                    if (codec != null && (!codec.isVideo || !codec.isDecoder)) throw failure
                    if (failure.errorCode != ExportException.ERROR_CODE_DECODER_INIT_FAILED &&
                        failure.errorCode != ExportException.ERROR_CODE_DECODING_FAILED &&
                        failure.errorCode != ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                    ) throw failure
                    ensureActive()
                    file.outputStream().close()
                    transcode(app, source, file, edits, onProgress, softwareVideoDecoder(codec?.name))
                }
            } ?: return@withContext false
            if (result.videoMimeType != MimeTypes.VIDEO_H264 || result.videoFrameCount <= 0 ||
                file.length() <= 0L || directory.usableSpace < MIN_FREE_BYTES + file.length()
            ) return@withContext false
            val info = readPreviewVideo(file) ?: return@withContext false
            // Reject a missing/extra audio track or an export that silently ignored the selected range.
            if (info.hasAudio != (edits.hasAudio && !edits.muted) ||
                abs(info.durationMs - lengthMs) > minOf(250, lengthMs / 2)
            ) return@withContext false
            withContext(Dispatchers.Main.immediate) {
                onProgress(100)
                ensureActive()
                saveCopy(file)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ensureActive()
            false
        } finally {
            try {
                output?.delete()
            } finally {
                operation.unlock()
            }
        }
    }

    @OptIn(ExperimentalApi::class)
    private suspend fun transcode(
        app: Context, source: File, output: File, edits: VideoEdits, onProgress: (Int?) -> Unit,
        selector: MediaCodecSelector,
    ): ExportResult = withContext(Dispatchers.Main.immediate) {
        val done = CompletableDeferred<ExportResult>()
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                done.complete(exportResult)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                done.completeExceptionally(exportException)
            }
        }
        val decoder = DefaultDecoderFactory.Builder(app).setMediaCodecSelector(selector)
            .setEnableDecoderFallback(true).build()
        val loader = ExoPlayerAssetLoader.Factory(app, decoder, Clock.DEFAULT, previewVideoSources())
        val transformer = Transformer.Builder(app)
            .setUsePlatformDiagnostics(false)
            .setAssetLoaderFactory(loader)
            // Never retain discarded leading frames behind a playback-only MP4 edit list.
            .experimentalSetMp4EditListTrimEnabled(false)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(listener)
            .build()
        val item = EditedMediaItem.Builder(edits.clip(source)).setRemoveAudio(edits.muted)
        if (edits.mirrored || edits.quarterTurns != 0) {
            // Media3 uses counterclockwise degrees in GL coordinates.
            val geometry = ScaleAndRotateTransformation.Builder()
                .setScale(if (edits.mirrored) -1f else 1f, 1f)
                .setRotationDegrees(-90f * edits.quarterTurns)
                .build()
            item.setEffects(Effects(emptyList(), listOf(geometry)))
        }
        try {
            transformer.start(item.build(), output.absolutePath)
            val holder = ProgressHolder()
            while (!done.isCompleted) {
                val available = transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE
                onProgress(if (available) holder.progress.coerceIn(0, 99) else null)
                delay(200)
                check(withContext(Dispatchers.IO) { app.cacheDir.usableSpace >= MIN_FREE_BYTES })
            }
            done.await()
        } finally {
            transformer.removeListener(listener)
            transformer.cancel()
        }
    }
}
