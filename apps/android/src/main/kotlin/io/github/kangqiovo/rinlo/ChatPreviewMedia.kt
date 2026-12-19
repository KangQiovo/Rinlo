package io.github.kangqiovo.rinlo

import android.graphics.SurfaceTexture
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.widget.ImageView
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.kangqiovo.rinlo.ui.RinloVideoControls
import io.github.kangqiovo.rinlo.ui.SessionScreen
import io.github.kangqiovo.rinlo.ui.ZoomableMedia
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.file_preview_failed
import io.github.kangqiovo.rinlo.ui.resources.file_preview_loading
import io.github.kangqiovo.rinlo.ui.resources.media_preview_actions
import java.io.File
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

class ChatPreviewProvider : FileProvider()

/** Keep quick taps for playback. Only a stationary hold takes ownership of the release. */
@Composable
internal fun Modifier.previewMenu(file: Any, onLongPress: (() -> Unit)?): Modifier {
    if (onLongPress == null) return this
    val open by rememberUpdatedState(onLongPress)
    val haptics = LocalHapticFeedback.current
    val label = stringResource(Res.string.media_preview_actions)
    return semantics { onLongClick(label) { open(); true } }.pointerInput(file) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val releasedOrMoved = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != down.id || !change.pressed ||
                        (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                    ) break
                }
                true
            }
            if (releasedOrMoved == true) return@awaitEachGesture
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            open()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

@Composable
internal fun ChatPreviewMedia(file: File, name: String, onLongPress: (() -> Unit)?) =
    ChatPreviewMedia(Uri.fromFile(file), name, onLongPress)

@Composable
internal fun ChatPreviewMedia(uri: Uri, name: String, onLongPress: (() -> Unit)?) {
    var ratio by remember(uri) { mutableStateOf<Float?>(null) }
    var texture by remember(uri) { mutableStateOf<SurfaceTexture?>(null) }
    var video by remember(uri) { mutableStateOf<MediaPlayer?>(null) }
    var playback by remember(uri) { mutableStateOf(VideoPlayback()) }
    var focusRequest by remember(uri) { mutableStateOf<AudioFocusRequest?>(null) }
    val context = LocalContext.current
    val audioManager = checkNotNull(context.getSystemService(AudioManager::class.java))
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun releaseAudioFocus() {
        val request = focusRequest ?: return
        focusRequest = null
        audioManager.abandonAudioFocusRequest(request)
    }
    fun pausePlayback() {
        video?.let { player ->
            if (playback.playing) player.pause()
            playback = playback.copy(playing = false, position = player.currentPosition)
        }
        releaseAudioFocus()
    }
    val showMenu = onLongPress?.let { open ->
        {
            if (playback.playing) pausePlayback()
            open()
        }
    }
    fun togglePlayback() {
        val player = video ?: return
        if (playback.duration <= 0 || playback.failed || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (playback.playing) {
            pausePlayback()
        } else {
            lateinit var request: AudioFocusRequest
            request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener({ change ->
                    if (change < 0 && focusRequest === request) pausePlayback()
                }, Handler(Looper.getMainLooper()))
                .build()
            if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
            focusRequest = request
            if (playback.position >= playback.duration) player.seekTo(0)
            player.start()
            playback = playback.copy(playing = true, position = player.currentPosition)
        }
    }
    // TextureView participates in the same clipped graphics layer as photos. Its player
    // lives for the surface lifetime, independent of scale, pan and control recompositions.
    texture?.let { surfaceTexture ->
        DisposableEffect(uri, surfaceTexture) {
            val player = MediaPlayer()
            fun fail() {
                video = null
                playback = VideoPlayback(failed = true)
                releaseAudioFocus()
            }
            try {
                val surface = Surface(surfaceTexture)
                try { player.setSurface(surface) } finally { surface.release() }
                player.setOnPreparedListener {
                    ratio = mediaRatio(it.videoWidth, it.videoHeight)
                    val duration = it.duration.coerceAtLeast(0)
                    val position = playback.position.coerceIn(0, duration)
                    playback = VideoPlayback(duration, position)
                    video = it
                    // Render a paused frame without requesting audio focus.
                    if (ratio != null && duration > 0) it.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
                }
                player.setOnCompletionListener {
                    playback = playback.copy(position = playback.duration, playing = false)
                    releaseAudioFocus()
                }
                player.setOnErrorListener { _, _, _ -> fail(); true }
                player.setDataSource(context, uri)
                player.prepareAsync()
            } catch (_: Exception) {
                fail()
            }
            onDispose {
                video = null
                player.release()
                releaseAudioFocus()
            }
        }
    }
    DisposableEffect(lifecycle, video) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) pausePlayback()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(video, playback.playing) {
        val player = video ?: return@LaunchedEffect
        while (playback.playing) {
            delay(250)
            if (playback.playing) playback = playback.copy(position = player.currentPosition)
        }
    }
    Column(Modifier.fillMaxSize()) {
        ZoomableMedia(uri, ratio, Modifier.weight(1f).fillMaxSize(),
            onTap = ::togglePlayback, onLongPress = showMenu,
        ) {
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                AndroidView(
                    modifier = fitMedia(ratio),
                    factory = { host ->
                        TextureView(host).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(output: SurfaceTexture, width: Int, height: Int) {
                                    texture = output
                                }
                                override fun onSurfaceTextureDestroyed(output: SurfaceTexture): Boolean {
                                    pausePlayback()
                                    texture = null
                                    return true
                                }
                                override fun onSurfaceTextureSizeChanged(output: SurfaceTexture, width: Int, height: Int) = Unit
                                override fun onSurfaceTextureUpdated(output: SurfaceTexture) = Unit
                            }
                        }
                    },
                    onRelease = {
                        it.surfaceTextureListener = null
                        it.keepScreenOn = false
                    },
                    update = { view ->
                        view.contentDescription = name
                        view.keepScreenOn = playback.playing
                    },
                )
            }
        }
        RinloVideoControls(playback.duration, playback.position, playback.playing, playback.failed,
            onToggle = ::togglePlayback,
            onSeek = { position ->
                video?.seekTo(position)
                playback = playback.copy(position = position)
            },
        )
    }
}

private data class VideoPlayback(
    val duration: Int = 0,
    val position: Int = 0,
    val playing: Boolean = false,
    val failed: Boolean = false,
)

@Composable
internal fun ChatPreviewImage(
    file: File,
    name: String,
    onLongPress: (() -> Unit)?,
    onDecodeFailure: (() -> Unit)? = null,
) {
    val preview by key(file) {
        produceState(ImagePlayback(loading = true)) {
            value = ImagePlayback(loading = false, drawable = decodeChatAnimation(file))
        }
    }
    val image = preview.drawable
    val failed = !preview.loading && image == null
    val failureCallback by rememberUpdatedState(onDecodeFailure)
    LaunchedEffect(file, failed) {
        if (failed) failureCallback?.invoke()
    }
    if (image == null) {
        Box(Modifier.fillMaxSize().previewMenu(file, onLongPress.takeIf { failed && onDecodeFailure == null })) {
            SessionScreen(
                title = stringResource(if (preview.loading) Res.string.file_preview_loading else Res.string.file_preview_failed),
                detail = "", busy = preview.loading, accountLabel = null, issue = null, actionLabel = null, onAction = {},
            )
        }
        return
    }
    val ratio = mediaRatio(image.intrinsicWidth, image.intrinsicHeight)
    ZoomableMedia(file, ratio, onLongPress = onLongPress) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AndroidView(
                modifier = fitMedia(ratio),
                factory = { context -> ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
                update = { view ->
                    view.contentDescription = name
                    if (view.drawable !== image) {
                        (view.drawable as? Animatable)?.stop()
                        view.setImageDrawable(image)
                        (image as? Animatable)?.start()
                    }
                },
                onRelease = { (it.drawable as? Animatable)?.stop() },
            )
        }
    }
}

private data class ImagePlayback(val loading: Boolean, val drawable: Drawable? = null)

private fun mediaRatio(width: Int, height: Int): Float? =
    if (width > 0 && height > 0) width.toFloat() / height else null

private fun BoxWithConstraintsScope.fitMedia(ratio: Float?): Modifier =
    if (ratio == null) Modifier.fillMaxSize() else Modifier.width(minOf(maxWidth, maxHeight * ratio)).aspectRatio(ratio)
