package io.github.kangqiovo.rinlo

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.ui.MomentsLocationFix
import io.github.kangqiovo.rinlo.ui.MomentsLocationLookup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull

/** The result slot belongs to the original tap even if that picker or account disappears. */
private class MomentsPermissionSlot {
    var pending: CompletableDeferred<Boolean>? = null
    fun complete(granted: Boolean) {
        val request = pending
        pending = null
        request?.complete(granted)
    }
}

@Composable
internal fun rememberMomentsLocationLookup(lifecycle: Lifecycle, current: () -> Boolean): MomentsLocationLookup {
    val context = LocalContext.current.applicationContext
    val slot = remember { MomentsPermissionSlot() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        slot.complete(context.foregroundLocationAccess() != LocationAccess.NONE)
    }
    return {
        resolveMomentsLocation(lifecycle, current, request = {
            if (!context.shouldRequestLocationForFix()) true
            else if (slot.pending != null) false
            else {
                val request = CompletableDeferred<Boolean>()
                slot.pending = request
                try {
                    context.requestForegroundLocation { launcher.launch(it) }
                } catch (_: RuntimeException) {
                    slot.complete(context.foregroundLocationAccess() != LocationAccess.NONE)
                }
                request.await()
            }
        }, read = { lookupForegroundLocation(context) })
    }
}

internal suspend fun resolveMomentsLocation(
    lifecycle: Lifecycle,
    current: () -> Boolean,
    request: suspend () -> Boolean,
    read: suspend () -> DirectLocation?,
): MomentsLocationFix {
    if (!current() || lifecycle.currentState != Lifecycle.State.RESUMED) return MomentsLocationFix.Unavailable
    if (!request()) return MomentsLocationFix.PermissionDenied
    // A permission sheet can pause the host. Never start a fix until this exact host is back.
    val resumed = withTimeoutOrNull(5_000) {
        lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED || it == Lifecycle.State.DESTROYED }
    }
    if (resumed != Lifecycle.State.RESUMED || !current()) return MomentsLocationFix.Unavailable
    val job = currentCoroutineContext().job
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE) job.cancel()
    }
    lifecycle.addObserver(observer)
    try {
        val point = read()
        return if (point != null && current() && lifecycle.currentState == Lifecycle.State.RESUMED) {
            MomentsLocationFix.Found(point)
        } else MomentsLocationFix.Unavailable
    } finally {
        lifecycle.removeObserver(observer)
    }
}
