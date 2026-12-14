package io.github.kangqiovo.rinlo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.ui.MomentsPublishOrigin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Composed only on the foreground draft. Nothing is persisted or used to authorize publication. */
@Composable
internal fun rememberPublishOrigin(
    namespace: String, ownerId: String, online: Boolean, model: LoginViewModel,
): MomentsPublishOrigin {
    val revision by NetworkHealthMonitor.routeChanges.collectAsState()
    var attempt by remember(namespace, ownerId) { mutableIntStateOf(0) }
    // Drop a stale label in the very frame that changes route, even if the old request was slow.
    var sample by remember(namespace, ownerId, revision, online, attempt) {
        mutableStateOf(MomentsPublishOrigin(ownerId, loading = online))
    }
    LaunchedEffect(namespace, ownerId, revision, online, attempt) {
        if (!online) return@LaunchedEffect
        // A default network handover often produces multiple adjacent link callbacks.
        delay(300)
        while (true) {
            val next = try {
                withTimeoutOrNull(7_000L) { model.loadPublishOrigin(namespace, ownerId) }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            currentCoroutineContext().ensureActive()
            if (NetworkHealthMonitor.routeChanges.value !== revision) return@LaunchedEffect
            sample = next ?: MomentsPublishOrigin(ownerId)
            // A mobile carrier can change its public egress without a local network callback.
            delay(60_000)
        }
    }
    return if (online && !sample.loading && sample.region == null) sample.copy(retry = { attempt++ }) else sample
}
