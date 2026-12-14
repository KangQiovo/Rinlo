package io.github.kangqiovo.rinlo.chat

/** Display projection only. The SDK's per-event evidence is still used in the details sheet. */
class ChatReadMarkers internal constructor(
    val direct: Set<String>,
    val group: Map<String, List<GroupMessageReader>>,
)

/** Oldest to newest on input. Private read labels are grouped by consecutive sends. */
fun chatReadMarkers(messages: List<DirectMessage>, group: Boolean): ChatReadMarkers {
    if (group) return ChatReadMarkers(emptySet(), latestGroupReads(messages))
    val direct = mutableSetOf<String>()
    var minute: Long? = null
    var nextReadAt: Long? = null
    for (message in messages.asReversed()) {
        if (message.groupChange != null) continue
        if (!message.own || message.status == DirectMessageStatus.REDACTED || message.status == DirectMessageStatus.ENCRYPTED) {
            minute = null
            nextReadAt = null
            continue
        }
        if (message.status != DirectMessageStatus.READ) continue
        // One Matrix marker can cover messages sent in different minutes.
        val sentMinute = message.timestamp / 60_000L
        val sameReceipt = nextReadAt != null && nextReadAt == message.readAt
        if (minute != sentMinute && !sameReceipt) direct.add(message.id)
        minute = sentMinute
        nextReadAt = message.readAt?.takeIf { it > 0 }
    }
    return ChatReadMarkers(direct, emptyMap())
}

/** A group avatar marks one member's last confirmed position across the entire loaded timeline. */
private fun latestGroupReads(messages: List<DirectMessage>): Map<String, List<GroupMessageReader>> {
    val readers = mutableMapOf<String, List<GroupMessageReader>>()
    val seen = mutableSetOf<String>()
    for (message in messages.asReversed()) {
        if (message.groupChange != null || !message.own || message.status !in settled || message.groupReaders.isEmpty()) continue
        // The SDK may report this same reader on every linked older event, even across replies.
        val latest = message.groupReaders.filter { seen.add(it.userId) }
        if (latest.isNotEmpty()) readers[message.id] = latest
    }
    return readers
}

private val settled = setOf(DirectMessageStatus.SENT, DirectMessageStatus.READ)
