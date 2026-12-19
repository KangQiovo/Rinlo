package io.github.kangqiovo.rinlo

import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import io.github.kangqiovo.rinlo.chat.DirectTimeline
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Main-thread UI intents for one opening of one room. The SDK owns the cursor and the events. */
internal class DirectHistorySelection(val roomId: String) {
    val actions = Channel<DirectHistoryAction>(Channel.CONFLATED)
    val followsLatest = MutableStateFlow(true)
    private var pendingLocate: DirectHistoryAction.Locate? = null
    // A membership/cutoff refresh can replace the SDK cursor before it acknowledges
    // a cancelled lookup. Never keep a replacement cursor waiting for that old ID.
    private val pendingRequest get() = pendingLocate?.takeUnless { it.cancelled?.value == true }?.requestId ?: 0L
    private var requestedLatest = false
    private var observedJump = 0L
    private var displayedJump = 0L
    // A new visit allows the existing bounded retry until an outage is reported.
    // Each visit owns its signal, even when reopening the same room.
    private val connectedNow = MutableStateFlow<Boolean?>(true)
    val visibleConnection = connectedNow.asStateFlow()
    private val online get() = connectedNow.value
    private var page: Page? = null

    private class Page(
        val action: DirectHistoryAction,
        val edge: String?,
        var interrupted: Boolean,
        val requestedAt: Long = SystemClock.elapsedRealtime(),
    ) {
        var loading = false
        var failed = false
    }

    private fun DirectTimeline.edge(action: DirectHistoryAction): String? = when (action) {
        DirectHistoryAction.OLDER -> messages.firstOrNull()?.id
        DirectHistoryAction.NEWER -> messages.lastOrNull()?.id
        else -> null
    }

    private fun DirectTimeline.canLoad(action: DirectHistoryAction): Boolean = when (action) {
        DirectHistoryAction.OLDER -> canLoadOlder
        DirectHistoryAction.NEWER -> canLoadNewer
        else -> false
    }

    fun move(current: DirectTimeline, action: DirectHistoryAction, joined: Boolean): DirectTimeline {
        when (action) {
            is DirectHistoryAction.Locate -> {
                if (action.cancelled?.value == true) return current
                page = null
                requestedLatest = false
                val allowed = joined && action.requestId != 0L
                pendingLocate = action.takeIf { allowed }
                if (allowed) {
                    // Don't follow a sync head between the click and the next Compose frame.
                    followsLatest.value = false
                    actions.trySend(action)
                }
                return current.copy(loadingHistory = allowed, historyLoadFailed = !allowed,
                    locateRequest = if (allowed) 0L else action.requestId)
            }
            DirectHistoryAction.LATEST -> {
                // An explicit jump supersedes even an in-flight prefetch or search.
                pendingLocate = null
                page = null
                requestedLatest = joined
            }
            DirectHistoryAction.OLDER, DirectHistoryAction.NEWER -> {
                if (current.loadingHistory || pendingRequest != 0L || !current.canLoad(action)) return current
                val edge = current.edge(action)
                val previous = page
                // The SDK can consume a request before Compose sees its loading snapshot.
                // Do not permanently block an edge if an empty page produced no new rows.
                if (previous?.action == action && previous.edge == edge && !previous.failed &&
                    SystemClock.elapsedRealtime() - previous.requestedAt < 600L
                ) return current
                requestedLatest = false
                page = if (joined) Page(action, edge, interrupted = online == false) else null
            }
        }
        actions.trySend(action)
        return if (requestedLatest) current.copy(loadingHistory = true, historyLoadFailed = false) else current
    }

    fun viewport(follow: Boolean) {
        page = null
        followsLatest.value = follow
    }

    /** Null means this room is no longer visible. A healthy first observation is not a reconnection. */
    fun connection(connected: Boolean?, current: DirectTimeline): Boolean {
        val reconnected = online == false && connected == true
        connectedNow.value = connected
        when (connected) {
            null -> page = null
            false -> page?.takeUnless { it.failed }?.interrupted = true
            true -> retryInterruptedPage(current)
        }
        return reconnected
    }

    private fun retryInterruptedPage(current: DirectTimeline) {
        val request = page ?: return
        if (!request.failed || online != true || !request.interrupted) return
        page = null
        if (current.historyLoadFailed && !current.loadingHistory && current.locateRequest == 0L &&
            current.archivedThrough == null && current.canLoad(request.action) &&
            request.edge != null && request.edge == current.edge(request.action)
        ) actions.trySend(request.action)
    }

    fun snapshot(incoming: DirectTimeline, joined: Boolean): DirectTimeline {
        val pending = pendingRequest
        if (pending == 0L) pendingLocate = null
        if (!joined || incoming.archivedThrough != null) {
            page = null
            pendingLocate = null
            requestedLatest = false
            observedJump = incoming.latestJump
            displayedJump = incoming.latestJump
            return if (pending == 0L) incoming else incoming.copy(
                loadingHistory = false, historyLoadFailed = true, locateRequest = pending)
        }
        // A head refresh started at the live edge can finish after a drag or a search click.
        // Keep applying authoritative messages (including redactions), without replaying
        // that jump on later receipt, key or membership updates.
        if (incoming.latestJump != observedJump) {
            observedJump = incoming.latestJump
            if (observedJump > 0L && pending == 0L && (requestedLatest || followsLatest.value)) displayedJump++
            requestedLatest = false
        }
        val next = if (displayedJump == observedJump) incoming else incoming.copy(latestJump = displayedJump)
        if (pending != 0L) {
            if (next.locateRequest != pending) {
                return next.copy(loadingHistory = true, historyLoadFailed = false, locateRequest = 0L)
            }
            if (!next.loadingHistory) pendingLocate = null
        }
        page?.let { request ->
            when {
                next.edge(request.action) != request.edge || !next.canLoad(request.action) -> page = null
                next.loadingHistory -> request.loading = true
                next.historyLoadFailed && next.locateRequest == 0L -> {
                    request.failed = true
                    if (request.interrupted) retryInterruptedPage(next) else page = null
                }
                request.loading || request.failed -> page = null
            }
        }
        return next
    }

    fun stopped(current: DirectTimeline): DirectTimeline {
        page = null
        actions.tryReceive() // Discard a buffered action against the dead cursor.
        val pending = pendingRequest
        pendingLocate = null
        requestedLatest = false
        observedJump = 0L
        // Keep the last authorised rows visible. A new cursor starts at the live edge, so
        // only offer a deliberate return to latest instead of paging from the wrong anchor.
        return current.copy(loadingHistory = false, historyLoadFailed = true, locateRequest = pending,
            atLatest = false, canLoadNewer = false, canLoadOlder = current.archivedThrough != null)
    }
}
