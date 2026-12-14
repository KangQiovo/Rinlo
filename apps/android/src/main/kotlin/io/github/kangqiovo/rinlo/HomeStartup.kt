package io.github.kangqiovo.rinlo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import io.github.kangqiovo.rinlo.chat.RoomDirectory
import io.github.kangqiovo.rinlo.ui.SessionLoadingOverlay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** New per login, retained by the view model through window and keyboard changes. */
internal class HomeStartup {
    var revealed by mutableStateOf(false)
        private set
    fun reveal() { revealed = true }
}

/**
 * Compose the actual inbox behind the existing restore cover. Don't wait for media,
 * history keys, or individual presence. None of them is guaranteed to be available.
 */
@Composable
internal fun HomeStartupFrame(
    startup: HomeStartup,
    directory: RoomDirectory,
    online: Boolean,
    bypass: Boolean,
    status: String,
    prepareFeed: suspend () -> Unit,
    content: @Composable () -> Unit,
) {
    val currentDirectory by rememberUpdatedState(directory)
    val currentOnline by rememberUpdatedState(online)
    val feedScope = rememberCoroutineScope()
    val covered = !startup.revealed && !bypass
    // Do not restart the clock on a change of network or a repeated projection.
    LaunchedEffect(startup, bypass) {
        if (startup.revealed) return@LaunchedEffect
        if (!bypass) {
            val connected = currentOnline
            val feed = if (connected) feedScope.launch { prepareFeed() } else null
            try {
                // Bound the join itself. An uncooperative transport doing cancellation
                // cleanup must not pin the UI behind a timeout.
                withTimeoutOrNull(if (connected) 2_400L else 650L) {
                    if (feed != null) withTimeoutOrNull(900L) { feed.join() }
                    snapshotFlow { currentDirectory != RoomDirectory.READING || (connected && !currentOnline) }
                        .first { it }
                    withFrameNanos { }
                    withFrameNanos { }
                }
            } finally {
                feed?.cancel()
            }
        }
        startup.reveal()
    }
    Box(Modifier.fillMaxSize()) {
        Box(if (covered) Modifier.clearAndSetSemantics { } else Modifier) { content() }
        if (!bypass) {
            AnimatedVisibility(
                visible = covered,
                enter = EnterTransition.None,
                exit = fadeOut(tween(160)),
            ) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }) {
                    SessionLoadingOverlay(status)
                }
            }
        }
    }
}
