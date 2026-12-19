package io.github.kangqiovo.rinlo.ui

import android.animation.ValueAnimator
import android.os.Build
import android.view.View
import android.view.WindowInsetsController
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal actual fun PageDialogWindow(
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    // Dialog owns a separate window and does not inherit Activity.enableEdgeToEdge().
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        DialogSystemBars()
        // A banner in the underlying activity consumes only that window's insets.
        CompositionLocalProvider(LocalBannerConsumesStatusBar provides false, content = content)
    }
}

@Composable
@Suppress("DEPRECATION")
private fun DialogSystemBars() {
    val view = LocalView.current
    val window = remember(view) {
        generateSequence(view) { it.parent as? View }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
    } ?: return
    val darkIcons = LocalRinloColors.current.background.luminance() > .5f
    DisposableEffect(window, darkIcons) {
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        val lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (darkIcons) lightBars else 0, lightBars)
        onDispose { /* The window belongs to this dialog only. */ }
    }
}

@Composable
internal actual fun rememberPageDialogBack(predictive: Boolean, canDismiss: Boolean, onBack: () -> Unit): Modifier {
    val view = LocalView.current
    val window = remember(view) {
        generateSequence(view) { it.parent as? View }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
    }
    val allowed = rememberUpdatedState(canDismiss)
    val currentBack = rememberUpdatedState(onBack)
    val scope = rememberCoroutineScope()
    var progress by remember(window) { mutableFloatStateOf(0f) }

    DisposableEffect(window, predictive, canDismiss) {
        val dialogWindow = window ?: return@DisposableEffect onDispose {}
        // The full-screen page owns its transition. A themed dialog zoom would play on top of it.
        dialogWindow.setWindowAnimations(0)
        val dispatcher = dialogWindow.onBackInvokedDispatcher
        var reset: Job? = null
        val commit = {
            reset?.cancel()
            progress = 0f
            if (allowed.value) currentBack.value()
        }
        val callback = if (predictive && Build.VERSION.SDK_INT >= 34) {
            PageDialogBackApi34.callback(
                start = {
                    reset?.cancel()
                    progress = 0f
                },
                update = { signed ->
                    if (allowed.value && ValueAnimator.areAnimatorsEnabled()) progress = signed
                },
                cancel = {
                    reset?.cancel()
                    if (progress != 0f) {
                        reset = scope.launch {
                            animate(progress, 0f, animationSpec = tween(150)) { value, _ -> progress = value }
                        }
                    }
                },
                commit = commit,
            )
        } else OnBackInvokedCallback { commit() }
        // Register only on this dialog's window so the activity and the IME retain their back ownership.
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        onDispose {
            dispatcher.unregisterOnBackInvokedCallback(callback)
            reset?.cancel()
            progress = 0f
        }
    }
    if (!predictive) return Modifier
    return Modifier.graphicsLayer {
        val signed = if (allowed.value) progress else 0f
        val scale = 1f - abs(signed) * 0.045f
        scaleX = scale
        scaleY = scale
        translationX = signed * 18.dp.toPx()
    }
}

@RequiresApi(34)
private object PageDialogBackApi34 {
    @DoNotInline
    fun callback(
        start: () -> Unit,
        update: (Float) -> Unit,
        cancel: () -> Unit,
        commit: () -> Unit,
    ): OnBackInvokedCallback = object : OnBackAnimationCallback {
        override fun onBackStarted(backEvent: BackEvent) = start()

        override fun onBackProgressed(backEvent: BackEvent) {
            val direction = if (backEvent.swipeEdge == BackEvent.EDGE_RIGHT) -1f else 1f
            update(backEvent.progress.coerceIn(0f, 1f) * direction)
        }

        override fun onBackCancelled() = cancel()

        override fun onBackInvoked() = commit()
    }
}
