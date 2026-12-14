package io.github.kangqiovo.rinlo.ui

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.kangqiovo.rinlo.media.MotionPhoto
import io.github.kangqiovo.rinlo.media.motionPhoto
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal actual fun MotionActions(onClick: () -> Unit) {
    RinloFloatingAction(stringResource(Res.string.media_preview_actions), 44.dp, onClick, .58f, tint = Color.Black) {
        Icon(rememberSymbolPainter(MiuixIcons.Symbol.More), null, Modifier.size(23.dp), tint = Color.White)
    }
}

/** Keep the decrypted movie exclusively in memory, exposed to the player as a finite local source. */
internal class MotionSource(private val bytes: ByteArray, private val clip: MotionPhoto) : MediaDataSource() {
    override fun getSize() = clip.length.toLong()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= clip.length) return -1
        val count = minOf(size, clip.length - position.toInt())
        val start = clip.offset + position.toInt()
        bytes.copyInto(buffer, offset, start, start + count)
        return count
    }
    override fun close() { bytes.fill(0) }
}

@Composable
internal actual fun MotionPlayback(load: suspend () -> ByteArray?, done: (Boolean) -> Unit) {
    val finish by rememberUpdatedState(done)
    var source by remember { mutableStateOf<MotionSource?>(null) }
    var visible by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose { finish(true) }
    }
    LaunchedEffect(Unit) {
        var image: ByteArray? = null
        try {
            // Allow the full 60 s original-media request and a short local handoff on a slow link.
            val data = withTimeoutOrNull(65_000) { load()?.also { image = it } }
            val clip = data?.let { withContext(Dispatchers.Default) { motionPhoto(it) } }
            if (data == null || clip == null) {
                finish(false)
                return@LaunchedEffect
            }
            source = MotionSource(data, clip)
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            finish(false)
        } finally {
            image?.fill(0)
        }
    }
    Box(Modifier.fillMaxSize().then(if (visible) Modifier.background(Color.Black) else Modifier),
        contentAlignment = Alignment.Center) {
        val data = source
        if (data != null) {
            AndroidView(
                factory = { context -> MotionView(context, data, { visible = true }, { finish(it) }) },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.release() },
            )
            LaunchedEffect(data) {
                delay(15_000)
                if (!visible) finish(false)
            }
        }
        if (!visible) DelayedPageContent { AppProgress(Modifier.size(26.dp)) }
    }
}

private class MotionView(
    context: Context,
    private val source: MotionSource,
    private val ready: () -> Unit,
    private val finish: (Boolean) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var ratio = 0f

    init {
        isOpaque = false
        alpha = 0f
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        try {
            val output = Surface(texture).also { surface = it }
            val engine = MediaPlayer()
            player = engine
            engine.setSurface(output)
            engine.setDataSource(source)
            // A press in a timeline should not interrupt a call or the user's current audio.
            engine.setVolume(0f, 0f)
            engine.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) {
                    ratio = w.toFloat() / h
                    fit()
                }
            }
            engine.setOnInfoListener { media, info, _ ->
                if (player === media && info == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    alpha = 1f
                    ready()
                }
                false
            }
            engine.setOnPreparedListener { media ->
                if (player === media) try { media.start() } catch (_: IllegalStateException) { finish(false) }
            }
            engine.setOnCompletionListener { if (player === it) finish(true) }
            engine.setOnErrorListener { media, _, _ -> if (player === media) finish(false); true }
            engine.prepareAsync()
        } catch (_: Exception) {
            release()
            finish(false)
        }
    }

    private fun fit() {
        if (width <= 0 || height <= 0 || ratio <= 0f) return
        val factor = ratio * height / width
        setTransform(Matrix().apply {
            setScale(minOf(1f, factor), minOf(1f, 1f / factor), width / 2f, height / 2f)
        })
    }

    fun release() {
        val engine = player
        player = null
        engine?.release()
        surface?.release()
        surface = null
    }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = fit()
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (player != null) {
            release()
            finish(true)
        }
        return true
    }
}
