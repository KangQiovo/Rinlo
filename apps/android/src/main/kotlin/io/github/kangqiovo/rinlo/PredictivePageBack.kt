package io.github.kangqiovo.rinlo

import android.animation.ValueAnimator
import android.view.Window
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toDrawable
import io.github.kangqiovo.rinlo.ui.RinloPageMotion
import io.github.kangqiovo.rinlo.ui.rinloPageBackground
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Match both the Compose gutter and the underlying Android window to the live page. */
@Composable
internal fun Modifier.pageBackSurface(window: Window, preview: Modifier): Modifier {
    val pageColor = rinloPageBackground()
    DisposableEffect(window, pageColor) {
        val original = window.decorView.background
        val surface = pageColor.toArgb().toDrawable()
        window.setBackgroundDrawable(surface)
        onDispose {
            if (window.decorView.background === surface) window.setBackgroundDrawable(original)
        }
    }
    // The stationary paint must precede the moving graphics layer.
    return background(pageColor).then(preview)
}

private class PageBackState {
    var progress by mutableFloatStateOf(0f)
    var reset: Job? = null
    var gesture = 0L
    var committed = false
}

/** A cancelled gesture restores the same screen without applying the navigation action. */
@Composable
internal fun Modifier.rememberPredictivePageBack(
    enabled: Boolean,
    destination: Any,
    motion: RinloPageMotion,
    previewsPage: Boolean = true,
    onBack: () -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    val scale = scope.coroutineContext[MotionDurationScale]
    val preview = motion == RinloPageMotion.PREDICTIVE && previewsPage &&
        (scale?.scaleFactor ?: 1f) > 0f && ValueAnimator.areAnimatorsEnabled()
    // A -> B -> A during a gesture is a new visit, even if A has the same route key.
    val state = remember(destination, enabled, motion, previewsPage, preview) { PageBackState() }
    val current = rememberUpdatedState(state)
    val allowed = rememberUpdatedState(enabled)
    val currentBack = rememberUpdatedState(onBack)
    DisposableEffect(state) {
        onDispose {
            state.gesture++
            state.reset?.cancel()
        }
    }
    PredictiveBackHandler(enabled = enabled) { events ->
        val start = current.value
        val gesture = ++start.gesture
        fun ownsGesture() = current.value === start && start.gesture == gesture && allowed.value
        start.reset?.cancel()
        start.progress = 0f
        try {
            events.collect { event ->
                if (preview && ownsGesture() && !start.committed) {
                    val sign = if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                    start.progress = event.progress.coerceIn(0f, 1f) * sign
                }
            }
            if (ownsGesture() && !start.committed) {
                start.progress = 0f
                // Two hardware/gesture commits before the next composition share one navigation.
                start.committed = true
                scope.launch { withFrameNanos { start.committed = false } }
                currentBack.value()
            }
        } finally {
            if (ownsGesture() && start.progress != 0f) {
                start.reset = scope.launch {
                    animate(start.progress, 0f, animationSpec = tween(150)) { value, _ -> start.progress = value }
                }
            }
        }
    }
    // Seamless navigation plays PageTransition only after the system commits the gesture.
    if (!preview) return this
    return graphicsLayer {
        val signed = state.progress
        val scale = 1f - kotlin.math.abs(signed) * 0.045f
        scaleX = scale
        scaleY = scale
        translationX = signed * 18.dp.toPx()
    }
}
