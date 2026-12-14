package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.time.Clock
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun redactedMessageLabel(message: DirectMessage, senderName: String? = null): String = when {
    !message.recalledBySender -> stringResource(Res.string.chat_message_removed)
    message.own -> stringResource(Res.string.chat_recalled_own)
    !senderName.isNullOrBlank() -> stringResource(Res.string.chat_recalled_by, senderName)
    else -> stringResource(Res.string.chat_recalled_generic)
}

@OptIn(kotlin.time.ExperimentalTime::class)
internal fun recallStillAllowed(deadline: Long?): Boolean =
    deadline != null && deadline > Clock.System.now().toEpochMilliseconds()

@OptIn(kotlin.time.ExperimentalTime::class)
@Composable
internal fun recallAvailable(deadline: Long?): Boolean {
    if (deadline == null) return false
    // No trusted time sample yet. The server decides and the next projection supplies a real deadline.
    if (deadline == Long.MAX_VALUE) return true
    val active by key(deadline) {
        produceState(recallStillAllowed(deadline)) {
            val remaining = deadline - Clock.System.now().toEpochMilliseconds()
            if (remaining > 0) delay(remaining)
            value = false
        }
    }
    return active && recallStillAllowed(deadline)
}
