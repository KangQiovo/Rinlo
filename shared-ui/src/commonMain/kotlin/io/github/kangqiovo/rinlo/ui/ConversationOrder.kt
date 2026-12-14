package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom

internal fun DirectRoom.activityTime(callStart: Long?): Long? {
    val sent = preview?.timestamp ?: lastActivityAt
    if (group == null || membership != DirectMembership.JOINED || callStart == null || callStart <= 0L) return sent
    return maxOf(sent ?: 0L, callStart)
}

internal fun orderedConversations(
    rooms: List<DirectRoom>, callStarts: Map<String, Long>, styles: ConversationStyles?,
): List<DirectRoom> {
    val (pinned, others) = rooms.partition { it.pinned }
    // Pins never move on arrival of a message. Before the first drag, break ties by stable identity.
    val fixed = pinned.sortedWith(compareBy<DirectRoom> { styles?.pinnedPosition(it.id) }.thenBy { it.id })
    val chronological = compareByDescending<DirectRoom> { it.activityTime(callStarts[it.id]) }
    val ordered = if ((1 until others.size).any { chronological.compare(others[it - 1], others[it]) > 0 })
        others.sortedWith(chronological) else others
    return fixed + ordered
}
