package io.github.kangqiovo.rinlo

import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import io.github.kangqiovo.rinlo.ui.RinloVideoControls
import io.github.kangqiovo.rinlo.ui.VideoEditControls
import io.github.kangqiovo.rinlo.ui.VideoEdits
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job

// A configuration change can restore the selection, never a file path, decoded frame or save request.
private val VideoEditsSaver = Saver<VideoEdits?, IntArray>(
    save = { edits ->
        edits?.let {
            intArrayOf(it.durationMs, if (it.hasAudio) 1 else 0, it.startMs, it.endMs, it.quarterTurns,
                if (it.mirrored) 1 else 0, if (it.muted) 1 else 0)
        }
    },
    restore = { VideoEdits(it[0], it[1] != 0, it[2], it[3], it[4], it[5] != 0, it[6] != 0) },
)

@Composable
internal fun PreviewVideoEditor(file: File, onClose: () -> Unit, saveCopy: suspend (File) -> Boolean) = key(file) {
    val app = LocalContext.current.applicationContext
    val close by rememberUpdatedState(onClose)
    val publish by rememberUpdatedState(saveCopy)
    var edits by rememberSaveable(stateSaver = VideoEditsSaver) { mutableStateOf<VideoEdits?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf<VideoEdits?>(null) }
    var progress by remember { mutableStateOf<Int?>(null) }
    var failed by remember { mutableStateOf(false) }
    var task by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(file) {
        val source = readPreviewVideo(file)
        if (edits?.reset() != source) edits = source
        unavailable = source == null
        loaded = true
    }
    // Remove the player from composition before requesting another decoder for the export.
    export?.let { selection ->
        LaunchedEffect(selection) {
            task = coroutineContext.job
            try {
                if (PreviewVideoExport.save(app, file, selection, { progress = it }, publish)) close()
                else failed = true
            } finally {
                task = null
                export = null
                progress = null
            }
        }
    }
    VideoEditControls(
        edits = if (loaded) edits else null, unavailable = unavailable, saving = export != null,
        progress = progress, saveFailed = failed,
        onChange = { edits = it; failed = false },
        onClose = onClose,
        onSave = { if (export == null) { failed = false; export = edits } },
        onCancel = { if (progress != 100) task?.cancel() },
    ) { pause ->
        edits?.let { EditedVideoPreview(file, it, pause) }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun EditedVideoPreview(file: File, edits: VideoEdits, pause: Boolean) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var ratio by remember { mutableFloatStateOf(1f) }
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var software by remember { mutableStateOf(false) }

    DisposableEffect(app, lifecycle, software) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!software && (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
                ) software = true else failed = true
            }

            override fun onEvents(player: Player, events: Player.Events) {
                val ended = player.playbackState == Player.STATE_ENDED
                playing = player.playWhenReady && !ended && !failed
                duration = player.duration.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                position = if (ended) duration else player.currentPosition.toInt()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    val renderers = DefaultRenderersFactory(app).setEnableDecoderFallback(true)
                    if (software) renderers.setMediaCodecSelector(softwareVideoDecoder())
                    player = ExoPlayer.Builder(app, renderers)
                        .setMediaSourceFactory(previewVideoSources())
                        .setUsePlatformDiagnostics(false)
                        .setHandleAudioBecomingNoisy(true)
                        .build().also { it.addListener(listener) }
                }
                Lifecycle.Event.ON_PAUSE -> player?.pause()
                Lifecycle.Event.ON_STOP -> {
                    player?.release()
                    player = null
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player?.release()
            player = null
        }
    }
    val current = player ?: return
    LaunchedEffect(current, edits.startMs, edits.endMs) {
        current.pause()
        failed = false
        current.setMediaItem(edits.clip(file))
        current.prepare()
    }
    LaunchedEffect(current, edits.muted) {
        current.volume = if (edits.muted) 0f else 1f
        current.setAudioAttributes(AudioAttributes.DEFAULT, edits.hasAudio && !edits.muted)
    }
    LaunchedEffect(current, pause) { if (pause) current.pause() }
    LaunchedEffect(current, playing) {
        while (playing) {
            delay(100)
            if (playing) position = current.currentPosition.toInt()
        }
    }
    fun toggle() {
        if (failed || pause || duration <= 0) return
        if (playing) current.pause() else {
            if (current.playbackState == Player.STATE_ENDED || position >= duration) current.seekTo(0)
            current.play()
        }
    }
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
            // ExoPlayer applies the source rotation. Size the texture before applying the user's turns.
            val swap = edits.quarterTurns % 2 == 1
            val width = if (swap) minOf(maxHeight, maxWidth * ratio) else minOf(maxWidth, maxHeight * ratio)
            key(current) {
                AndroidView(
                    modifier = Modifier.requiredSize(width, width / ratio)
                        .rotate(90f * edits.quarterTurns).scale(if (edits.mirrored) -1f else 1f, 1f),
                    factory = { TextureView(it).also(current::setVideoTextureView) },
                    update = { it.setOnClickListener { toggle() } },
                )
            }
        }
        RinloVideoControls(duration, position, playing, failed, ::toggle) { current.seekTo(it.toLong()) }
    }
}
