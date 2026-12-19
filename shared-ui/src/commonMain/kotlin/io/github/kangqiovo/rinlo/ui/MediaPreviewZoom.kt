package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.media_preview_actions
import io.github.kangqiovo.rinlo.ui.resources.motion_photo_play
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private data class PreviewTransform(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun move(view: IntSize, ratio: Float, center: Offset, pan: Offset, factor: Float): PreviewTransform {
        if (!factor.isFinite() || factor <= 0f) return this
        val next = (scale * factor).coerceIn(1f, 5f)
        if (next == 1f) return PreviewTransform()
        // The point under the previous centroid follows the fingers, even at a scale limit.
        val pivot = center - Offset(view.width / 2f, view.height / 2f)
        val translation = pivot + (offset - pivot) * (next / scale) + pan
        // Clamp to the fitted picture, excluding any letterbox area.
        val limitX = (minOf(view.width.toFloat(), view.height * ratio) * next - view.width).coerceAtLeast(0f) / 2f
        val limitY = (minOf(view.height.toFloat(), view.width / ratio) * next - view.height).coerceAtLeast(0f) / 2f
        return PreviewTransform(next, Offset(translation.x.coerceIn(-limitX, limitX), translation.y.coerceIn(-limitY, limitY)))
    }
}

/** Full-size, center-fitted media only. Navigation, playback controls and badges stay outside the layer. */
@Composable
fun ZoomableMedia(
    identity: Any,
    ratio: Float?,
    modifier: Modifier = Modifier.fillMaxSize(),
    onTap: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    motion: (suspend () -> ByteArray?)? = null,
    content: @Composable () -> Unit,
) = key(identity) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var transform by remember(viewport, ratio) { mutableStateOf(PreviewTransform()) }
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val tap by rememberUpdatedState(onTap)
    val hold by rememberUpdatedState<(() -> Unit)?>(if (motion != null) ({ failed = false; playing = true }) else onLongPress)
    val holdLabel = stringResource(if (motion != null) Res.string.motion_photo_play else Res.string.media_preview_actions)
    val feedback = LocalHapticFeedback.current
    Box(modifier.clipToBounds().onSizeChanged { viewport = it }.semantics(mergeDescendants = true) {
        if (tap != null) onClick { tap?.invoke(); true }
        if (hold != null) onLongClick(holdLabel) { hold?.invoke(); true }
    }) {
        Box(Modifier.matchParentSize().graphicsLayer {
            scaleX = transform.scale
            scaleY = transform.scale
            translationX = transform.offset.x
            translationY = transform.offset.y
        }, contentAlignment = Alignment.Center) {
            content()
            if (motion != null && playing) MotionPlayback(motion) { success ->
                playing = false
                failed = !success
            }
        }
        // A separate hit target keeps AndroidView and Compose media on the same gesture path.
        Box(Modifier.matchParentSize().pointerInput(viewport, ratio) {
            val aspect = ratio?.takeIf { it.isFinite() && it > 0f }
            coroutineScope {
                var previous: PointerInputChange? = null
                var pendingTap: Job? = null
                var animation: Job? = null
                awaitEachGesture {
                    val down = awaitFirstDown()
                    animation?.cancel()
                    pendingTap?.cancel()
                    val doubleTap = previous?.let {
                        down.uptimeMillis - it.uptimeMillis <= viewConfiguration.doubleTapTimeoutMillis &&
                            (down.position - it.position).getDistance() <= viewConfiguration.touchSlop * 5
                    } == true
                    previous = null
                    var moved = false
                    var claimed = false
                    var held = false
                    val timer = if (hold == null) null else launch {
                        delay(viewConfiguration.longPressTimeoutMillis)
                        hold?.let {
                            held = true
                            feedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            it()
                        }
                    }
                    try {
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.any { it.isConsumed }) break
                            val finger = event.changes.singleOrNull()
                            if (finger == null || (finger.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                moved = true
                                timer?.cancel()
                            }
                            // Never hand the tail of a pinch to a parent pager, even after reaching 1x.
                            if (finger == null || (moved && transform.scale > 1f)) claimed = true
                            if (claimed && !held && aspect != null && event.changes.any { it.pressed && it.previousPressed }) {
                                transform = transform.move(size, aspect, event.calculateCentroid(useCurrent = false),
                                    event.calculatePan(), event.calculateZoom())
                            }
                            if (held || claimed) event.changes.forEach { it.consume() }
                            else if (!moved && finger != null && !finger.pressed) {
                                finger.consume()
                                if (doubleTap && aspect != null) {
                                    val start = transform
                                    val target = if (start.scale > 1f) 1f else 2.5f
                                    animation = launch {
                                        animate(start.scale, target, animationSpec = tween(180)) { scale, _ ->
                                            transform = start.move(viewport, aspect, finger.position, Offset.Zero, scale / start.scale)
                                        }
                                    }
                                } else {
                                    previous = finger
                                    if (tap != null) pendingTap = launch {
                                        delay(viewConfiguration.doubleTapTimeoutMillis)
                                        tap?.invoke()
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        timer?.cancel()
                    }
                }
            }
        })
        if (motion != null) {
            MotionBadge(Modifier.align(Alignment.TopStart).padding(8.dp), failed)
            if (onLongPress != null) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                MotionActions { playing = false; onLongPress() }
            }
        }
    }
}
