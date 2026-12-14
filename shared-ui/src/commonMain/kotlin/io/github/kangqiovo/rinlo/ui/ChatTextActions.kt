package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString

/** LinkAnnotation installs its own clickable child. Observe before that child handles down,
 * but only claim a stationary hold. Scrolling and ordinary link taps keep their native behavior. */
@Composable
internal fun Modifier.messageTextActions(
    content: AnnotatedString, label: String, onActions: () -> Unit,
): Modifier {
    if (content.getLinkAnnotations(0, content.length).isEmpty()) {
        return combinedClickable(onClick = {}, onLongClickLabel = label, onLongClick = onActions)
    }
    val currentActions by rememberUpdatedState(onActions)
    val haptic = LocalHapticFeedback.current
    return semantics { onLongClick(label) { currentActions(); true } }
        .pointerInput(content.text) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Initial)
                val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    while (true) {
                        val pointer = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                        if (pointer.id != down.id || !pointer.pressed || pointer.isConsumed ||
                            (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
                    }
                    true
                }
                if (ended == true) return@awaitEachGesture
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                currentActions()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
}
