package io.github.kangqiovo.rinlo

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import io.github.kangqiovo.rinlo.admin.AdminState
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.admin_appeal_count
import io.github.kangqiovo.rinlo.ui.resources.admin_appeals
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** A reminder is not a receipt. The badge always reflects the server's pending count. */
internal class AppealReminderCount {
    private var announced = 0L
    private var high = 0L

    fun shouldNotify(count: Long, canNotify: Boolean, revision: Long? = null): Boolean {
        if (count < 0L) return false
        val notify = canNotify && count > 0 && (if (revision == null) count > announced else revision > high)
        if (notify && revision != null) high = revision
        if (notify || count < announced) announced = count
        return notify
    }
}

@Composable
internal fun AdminAppealReminder(
    namespace: String,
    state: AdminState,
    foreground: Boolean,
    canNotify: Boolean,
    onShown: (Long, Long?) -> Unit,
    refresh: suspend () -> Unit,
) {
    val account = state.administratorId ?: return
    val reminders = remember(namespace, account) { AppealReminderCount() }
    if (foreground) {
        // Login and resume already check access. Keep the interval independent of UI recomposition.
        val refreshCurrent by rememberUpdatedState(refresh)
        LaunchedEffect(namespace, account) {
            while (true) {
                delay(60_000L)
                refreshCurrent()
            }
        }
    }
    val count = state.pendingAppeals?.takeIf { it >= 0 } ?: return
    val visible = foreground && canNotify && !state.checking
    val context = LocalContext.current
    val title = stringResource(Res.string.admin_appeals)
    val label = stringResource(Res.string.admin_appeal_count, count)
    val revision = state.pendingAppealRevision
    DisposableEffect(reminders, count, visible, revision) {
        // This is an in-app nudge only. Never expose a claimant, a reason or an attachment.
        val hint = if (reminders.shouldNotify(count, visible, revision)) {
            onShown(count, revision)
            Toast.makeText(context, "$title | $label", Toast.LENGTH_SHORT).also { it.show() }
        } else null
        onDispose { hint?.cancel() }
    }
}
