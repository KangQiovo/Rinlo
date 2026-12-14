package io.github.kangqiovo.rinlo.chat

private const val CHAT_BREAK_MILLIS = 30 * 60_000L

/** A notice gets its own stable row. Seeing it cannot mark the following message as read. */
class ChatHistoryRow internal constructor(
    val key: String,
    val message: DirectMessage?,
    val groupChange: GroupMembershipNotice? = null,
) {
    val incomingEventId: String? = message?.takeIf { !it.own && it.status == DirectMessageStatus.SENT }?.eventId
}

/** Newest first, matching the reverse-scrolling conversation. These are display rows only. */
fun chatHistoryRows(timeline: DirectTimeline): List<ChatHistoryRow> {
    val notices = chatEncryptionMarkers(timeline)
    return buildList(timeline.messages.size + notices.size) {
        for (message in timeline.messages.asReversed()) {
            if (message.status == DirectMessageStatus.ENCRYPTED) continue
            // A membership event has a scroll anchor, but no actionable message or read target.
            val key = "message:${message.id}"
            val change = message.groupChange
            if (change != null) {
                add(ChatHistoryRow(key, null, change))
                continue
            }
            add(ChatHistoryRow(key, message))
            if (message.id in notices) add(ChatHistoryRow("lock:${message.id}", null))
        }
    }
}

/**
 * Display positions for a joined, SDK-confirmed encrypted room. This is a projection of the current
 * history window, never a synthetic message, a read receipt or an assertion about a missing key.
 */
fun chatEncryptionMarkers(timeline: DirectTimeline): Set<String> = buildSet {
    val reachedStart = !timeline.canLoadOlder && !timeline.loadingHistory && !timeline.historyLoadFailed
    var latest: Long? = null
    for (message in timeline.messages) {
        if (message.groupChange != null || message.eventId.isNullOrBlank() || message.timestamp < 0L) continue
        if (message.status != DirectMessageStatus.SENT && message.status != DirectMessageStatus.READ) continue
        val previous = latest
        if (previous == null) {
            if (reachedStart) add(message.id)
        } else if (message.timestamp - previous >= CHAT_BREAK_MILLIS) {
            add(message.id)
        }
        if (previous == null || message.timestamp > previous) latest = message.timestamp
    }
}
