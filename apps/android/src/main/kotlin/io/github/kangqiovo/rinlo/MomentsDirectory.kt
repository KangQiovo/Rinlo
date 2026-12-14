package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.MomentsIdentity
import io.github.kangqiovo.rinlo.ui.MomentsAction
import io.github.kangqiovo.rinlo.ui.MomentsRoute
import io.github.kangqiovo.rinlo.ui.MomentsUiState
import io.github.kangqiovo.rinlo.ui.unavailableAudience
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/** Compare only inputs used by the contact picker, unread badges and visible presence.
 * Preserve room order since two conversations can have the same peer but different profiles. */
internal fun sameMomentsDirectory(before: List<DirectRoom>, after: List<DirectRoom>): Boolean {
    if (before === after) return true
    if (before.size != after.size) return false
    for (i in before.indices) {
        val a = before[i]
        val b = after[i]
        if (a === b) continue
        if (a.id != b.id || a.membership != b.membership || a.muted != b.muted || a.isSelf != b.isSelf ||
            (a.group == null) != (b.group == null) || a.peerId != b.peerId ||
            a.label != b.label || a.peerAvatarUrl != b.peerAvatarUrl
        ) return false
    }
    return true
}

internal fun MomentsUiState.removableAudience(action: MomentsAction.RemoveUnavailable): Set<String> {
    if (busy || ownUserId.isBlank() || ownUserId != action.viewerId || route != action.route ||
        (route !is MomentsRoute.Compose && route !is MomentsRoute.Audience)) return emptySet()
    // Never remove a newly missing contact, or one that has just synced back.
    return unavailableAudience().intersect(action.userIds)
}

internal fun MomentsUiState.withChatDirectory(rooms: List<DirectRoom>): MomentsUiState {
    val contacts = mutableListOf<MomentsIdentity>()
    val states = mutableMapOf<String, DirectMembership>()
    for (room in rooms) {
        val peer = room.peerId
        if (room.isSelf || room.group != null || peer.isBlank()) continue
        val previous = states[peer]
        if (previous == DirectMembership.JOINED) continue
        when (room.membership) {
            DirectMembership.JOINED -> {
                contacts.add(MomentsIdentity(peer, room.label, room.peerAvatarUrl))
                states[peer] = DirectMembership.JOINED
            }
            DirectMembership.INVITED -> states[peer] = DirectMembership.INVITED
            DirectMembership.WAITING, DirectMembership.ARCHIVED -> if (previous == null) {
                states[peer] = DirectMembership.WAITING
            }
        }
    }
    return copy(contacts = contacts, directContactStates = states, sentContactRequests = sentContactRequests - states.keys)
}

/** A visibility change adjusts the wait, never cancels an in-flight count/receipt operation.
 * On return from the background, wake immediately if idle or if the background request failed. */
internal suspend fun pollMomentsActivity(
    foreground: StateFlow<Boolean>,
    current: () -> Boolean,
    refresh: suspend () -> Boolean,
) {
    while (currentCoroutineContext().isActive && current()) {
        val startedVisible = foreground.value
        val success = refresh()
        if (!current()) return
        if (!success && !startedVisible && foreground.value) continue
        if (foreground.value) {
            val backgrounded = withTimeoutOrNull(25_000L) { foreground.first { !it } }
            if (backgrounded == null) continue
        }
        withTimeoutOrNull(60_000L) { foreground.first { it } }
    }
}
