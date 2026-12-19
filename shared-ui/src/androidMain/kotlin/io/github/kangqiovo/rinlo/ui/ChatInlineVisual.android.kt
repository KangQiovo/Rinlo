package io.github.kangqiovo.rinlo.ui

import android.content.Context
import android.content.res.Resources
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

private const val MaxInlineBytes = 8 * 1024 * 1024
private val inlineLoads = Semaphore(2)

private sealed interface InlineVisual {
    data object Loading : InlineVisual
    data object Unavailable : InlineVisual
    class Ready(val drawable: Drawable) : InlineVisual
}

@Composable
internal actual fun ChatInlineVisual(
    identity: Any,
    video: Boolean,
    description: String,
    compact: Boolean,
    load: suspend () -> ByteArray?,
    modifier: Modifier,
    fallback: @Composable () -> Unit,
) {
    InlineVisualContent(identity, video, description, compact, load, modifier, false, fallback)
}

@Composable
actual fun AnimatedCoverImage(
    identity: Any,
    description: String,
    load: suspend () -> ByteArray?,
    modifier: Modifier,
    fit: Boolean,
    onPreviewTap: (() -> Unit)?,
    fallback: @Composable () -> Unit,
) {
    InlineVisualContent(identity, false, description, false, load, modifier, true, fallback, fit, onPreviewTap)
}

@Composable
private fun InlineVisualContent(
    identity: Any,
    video: Boolean,
    description: String,
    compact: Boolean,
    load: suspend () -> ByteArray?,
    modifier: Modifier,
    cover: Boolean,
    fallback: @Composable () -> Unit,
    fit: Boolean = false,
    onPreviewTap: (() -> Unit)? = null,
) {
    key(identity, video, compact, cover, fit) {
        val poster = if (video && !compact && !cover)
            (identity as? ChatVisualIdentity)?.poster as? ChatPosterCache.Key<*> else null
        var attempt by remember { mutableIntStateOf(0) }
        val visual by produceState<InlineVisual>(InlineVisual.Loading, attempt) {
            value = InlineVisual.Loading
            var source: ByteArray? = null
            var animation: AnimatedImageDrawable? = null
            try {
                val drawable = inlineLoads.withPermit {
                    withContext(Dispatchers.IO) {
                        val bytes = load() ?: return@withContext null
                        source = bytes
                        ensureActive()
                        if (bytes.size !in 1..MaxInlineBytes) return@withContext null
                        if (poster == null) decodeInlineVisual(bytes, compact, video, cover)
                        else poster.decode(bytes) { decodeInlineVisual(bytes, compact, video, cover) }
                    }
                }
                if (drawable == null) {
                    value = InlineVisual.Unavailable
                    return@produceState
                }
                animation = drawable as? AnimatedImageDrawable
                value = InlineVisual.Ready(drawable)
                // The native animator reads later frames directly from its source buffer.
                // Keep it alive outside the load permit only until the item leaves composition.
                if (animation != null) awaitCancellation()
            } catch (_: Exception) {
                // Disposing the item cancels this effect. A timeout inside load() only
                // fails the thumbnail, so keep the original attachment accessible.
                ensureActive()
                value = InlineVisual.Unavailable
            } finally {
                try {
                    animation?.let {
                        it.stop()
                        (it.callback as? InlineImageView)?.setImageDrawable(null)
                    }
                } finally {
                    source?.fill(0)
                }
            }
        }
        if (!compact && visual !is InlineVisual.Ready) RetryMissingChatVisual(visual == InlineVisual.Loading) { attempt++ }
        val labeled = modifier.semantics { contentDescription = description }
        when (val state = visual) {
            InlineVisual.Loading -> {
                val ratio = remember(attempt) { poster?.ratio() }
                val bounds = if (ratio == null) Modifier.size(64.dp) else Modifier.heightIn(max = 246.dp).aspectRatio(ratio)
                Box(labeled.then(bounds), contentAlignment = Alignment.Center) {
                    val show by produceState(ratio == null, attempt) {
                        if (ratio != null) { delay(180); value = true }
                    }
                    if (show) AppProgress(Modifier.size(32.dp))
                }
            }
            InlineVisual.Unavailable -> fallback()
            is InlineVisual.Ready -> {
                val image = state.drawable
                val ratio = image.intrinsicWidth.toFloat() / image.intrinsicHeight
                val bounds = if (compact) Modifier.sizeIn(maxWidth = 64.dp, maxHeight = 64.dp)
                    else Modifier.heightIn(max = 246.dp)
                Box(
                    if (cover) labeled else labeled.then(bounds).aspectRatio(ratio)
                        .clip(if (compact) RoundedCornerShape(12.dp) else PanelShape),
                    contentAlignment = Alignment.Center,
                ) {
                    val display: @Composable () -> Unit = { AndroidView(
                        factory = { InlineImageView(it).apply {
                            if (cover) {
                                scaleType = if (fit) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                                (image as? AnimatedImageDrawable)?.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                            }
                            setImageDrawable(image)
                        } },
                        modifier = Modifier.matchParentSize(),
                        onRelease = {
                            (it.drawable as? AnimatedImageDrawable)?.stop()
                            it.setImageDrawable(null)
                        },
                    ) }
                    if (onPreviewTap == null) display()
                    else ZoomableMedia(identity, ratio, onTap = onPreviewTap, content = display)
                    if (video) Box(
                        Modifier.size(if (compact) 26.dp else 42.dp).background(Color.Black.copy(alpha = .5f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Play), contentDescription = null,
                            modifier = Modifier.size(if (compact) 14.dp else 22.dp), tint = Color.White)
                    }
                }
            }
        }
    }
}

private class LargeAnimation : RuntimeException()

private fun decodeInlineVisual(bytes: ByteArray, compact: Boolean, video: Boolean, cover: Boolean): Drawable {
    fun configure(decoder: ImageDecoder, info: ImageDecoder.ImageInfo, firstFrame: Boolean) {
        val width = info.size.width
        val height = info.size.height
        require(width in 1..16384 && height in 1..16384)
        val pixels = width.toLong() * height
        require(pixels <= 32_000_000L)
        require(!video || !info.isAnimated)
        if (!cover && info.isAnimated && pixels > 4_194_304L && !firstFrame) throw LargeAnimation()
        val limit = when {
            cover -> 1_024
            compact -> 192
            else -> 640
        }
        val scale = minOf(1f, limit.toFloat() / maxOf(width, height))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
    }
    val image = try {
        ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            configure(decoder, info, firstFrame = false)
        }
    } catch (_: LargeAnimation) {
        // Large canvases would multiply decoder buffers in the timeline. The viewer keeps full playback.
        val still = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            configure(decoder, info, firstFrame = true)
        }
        BitmapDrawable(Resources.getSystem(), still)
    }
    require(image.intrinsicWidth > 0 && image.intrinsicHeight > 0)
    return image
}

private class InlineImageView(context: Context) : ImageView(context) {
    init {
        scaleType = ImageView.ScaleType.FIT_CENTER
        isClickable = false
        isLongClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isShown && windowVisibility == View.VISIBLE) (drawable as? AnimatedImageDrawable)?.start()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        val animation = drawable as? AnimatedImageDrawable ?: return
        if (isVisible) animation.start() else animation.stop()
    }

    override fun onDetachedFromWindow() {
        (drawable as? AnimatedImageDrawable)?.stop()
        super.onDetachedFromWindow()
    }
}
