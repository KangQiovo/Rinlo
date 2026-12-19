package io.github.kangqiovo.rinlo

import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import io.github.kangqiovo.rinlo.session.MOMENTS_VIDEO_LIMIT_BYTES
import io.github.kangqiovo.rinlo.ui.MomentsMediaReference
import io.github.kangqiovo.rinlo.ui.RinloVideoControls
import io.github.kangqiovo.rinlo.ui.ZoomableMedia
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.moments_media_video
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** Only the account-bound callback can read video bytes. No URL, token or unprotected file reaches Media3. */
@OptIn(UnstableApi::class)
@Composable
internal fun MomentStreamPlayer(
    attachment: MomentsMediaReference,
    readVideoRange: suspend (Long, Int) -> ByteArray,
    onLongPress: (() -> Unit)?,
    onFailure: () -> Unit,
) {
    val total = attachment.size
    if (total == null || total !in 1..MOMENTS_VIDEO_LIMIT_BYTES.toLong() || attachment.contentType != "video/mp4") {
        LaunchedEffect(Unit) { onFailure() }
        return
    }
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val name = stringResource(Res.string.moments_media_video)
    val read by rememberUpdatedState(readVideoRange)
    var foreground by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var ratio by remember {
        mutableFloatStateOf((attachment.width ?: 1).coerceAtLeast(1).toFloat() / (attachment.height ?: 1).coerceAtLeast(1))
    }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var software by remember(attachment) { mutableStateOf(false) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player?.pause()
            foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    if (!foreground) return
    DisposableEffect(attachment, lifecycle, software) {
        val lifetime = SupervisorJob()
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (!lifetime.isActive) return
                player.videoSize.let {
                    if (it.width > 0 && it.height > 0 && it.pixelWidthHeightRatio > 0) {
                        ratio = it.width * it.pixelWidthHeightRatio / it.height
                    }
                }
                duration = player.duration.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                position = player.currentPosition.coerceIn(0L, duration.toLong()).toInt()
                playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!lifetime.isActive) return
                // A decoder may advertise support and then reject the first access unit.
                // Retry decoding once through the same authorized range source, never on IO errors.
                if (!software && (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
                ) software = true else onFailure()
            }
        }
        val opened = runCatching {
            val factory = DataSource.Factory { MomentPlayerSource(total, { offset, size -> read(offset, size) }, lifetime) }
            val source = ProgressiveMediaSource.Factory(factory)
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
                .createMediaSource(MediaItem.Builder().setUri(MomentPlayerSource.MovieUri)
                    .setMimeType(MimeTypes.VIDEO_MP4).build())
            val buffering = DefaultLoadControl.Builder()
                .setBufferDurationsMs(3_000, 10_000, 500, 1_200)
                .setTargetBufferBytes(8 * 1024 * 1024)
                .build()
            val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
            if (software) renderers.setMediaCodecSelector(softwareVideoDecoder())
            ExoPlayer.Builder(context, renderers).setLoadControl(buffering)
                .setUsePlatformDiagnostics(false)
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .build().also { media ->
                    player = media
                    media.addListener(listener)
                    media.setMediaSource(source, position.toLong())
                    media.prepare() // render the first frame without starting playback or taking audio focus
                }
        }
        if (opened.isFailure) onFailure()
        onDispose {
            lifetime.cancel()
            player?.let {
                it.removeListener(listener)
                position = it.currentPosition.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                it.release()
            }
            playing = false
            player = null
        }
    }
    val media = player ?: return
    LaunchedEffect(media, playing) {
        while (playing) {
            position = media.currentPosition.coerceIn(0L, duration.toLong()).toInt()
            delay(250L)
        }
    }
    fun toggle() {
        // The delayed single-tap callback can outlive a decoder swap. Resolve its player now.
        val active = player ?: return
        if (!foreground || duration <= 0) return
        if (playing) active.pause() else {
            if (active.playbackState == Player.STATE_ENDED || position >= duration) active.seekTo(0L)
            active.play()
        }
    }
    val menu = onLongPress?.let { show -> { player?.pause(); show() } }
    Column(Modifier.fillMaxSize()) {
        ZoomableMedia(attachment, ratio, Modifier.weight(1f).fillMaxSize(), onTap = ::toggle, onLongPress = menu) {
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                key(media) {
                    AndroidView(
                        modifier = Modifier.width(minOf(maxWidth, maxHeight * ratio)).aspectRatio(ratio),
                        factory = { host -> TextureView(host).also { media.setVideoTextureView(it) } },
                        update = { view ->
                            view.contentDescription = name
                            view.keepScreenOn = playing
                        },
                        onRelease = { it.keepScreenOn = false },
                    )
                }
            }
        }
        RinloVideoControls(duration, position, playing, false, ::toggle) {
            position = it
            player?.seekTo(it.toLong())
        }
    }
}
