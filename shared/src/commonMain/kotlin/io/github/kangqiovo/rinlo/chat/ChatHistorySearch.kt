package io.github.kangqiovo.rinlo.chat

import kotlinx.coroutines.flow.Flow

enum class ChatHistoryFilter { ALL, IMAGE, VIDEO, FILE, VOICE, LINK }

/** Used for both the local index scan and a user-requested walk of the joined room.
 * Neither the text nor the filter is passed to a server. */
data class ChatHistoryQuery(
    val text: String,
    val filter: ChatHistoryFilter = ChatHistoryFilter.ALL,
    val includeOlder: Boolean = false,
    val announcementsOnly: Boolean = false,
    val highlightedEvents: Set<String>? = null,
) {
    val canSearch get() = highlightedEvents != null || announcementsOnly || filter != ChatHistoryFilter.ALL || text.isNotBlank()

    fun matches(message: DirectMessage, allowedLink: (String) -> Boolean = { true }): Boolean {
        if (!canSearch || message.groupChange != null || message.status !in searchable) return false
        if (announcementsOnly && !message.groupAnnouncement) return false
        if (highlightedEvents != null && message.eventId !in highlightedEvents) return false
        val needle = text.trim()
        val file = message.file
        if (needle.isNotEmpty() && !message.text.contains(needle, ignoreCase = true) &&
            file?.name?.contains(needle, ignoreCase = true) != true
        ) return false
        return when (filter) {
            ChatHistoryFilter.ALL -> true
            ChatHistoryFilter.LINK -> chatWebLinkRanges(message.text, allowedLink).isNotEmpty()
            else -> message.historyMediaFilter() == filter
        }
    }

    override fun toString() = "ChatHistoryQuery(redacted)"

    private companion object {
        val searchable = setOf(DirectMessageStatus.SENT, DirectMessageStatus.READ)
    }
}

/** Classify only decoded content. A shared Moments photo remains an ACL-protected reference. */
fun DirectMessage.historyMediaFilter(): ChatHistoryFilter? {
    if (image) return ChatHistoryFilter.IMAGE
    if (file != null) return when {
        file.isVideo -> ChatHistoryFilter.VIDEO
        file.visualMedia -> ChatHistoryFilter.IMAGE
        file.isRinloVoiceClip -> ChatHistoryFilter.VOICE
        else -> ChatHistoryFilter.FILE
    }
    if (aiGenerated) return null
    return when (MomentsMediaLink.parse(text)?.kind) {
        MomentsMediaLink.Kind.GIF, MomentsMediaLink.Kind.PHOTO -> ChatHistoryFilter.IMAGE
        MomentsMediaLink.Kind.VIDEO -> ChatHistoryFilter.VIDEO
        null -> null
    }
}

/** Reopen a transcript page under the current membership. Never embed its full rows in a search result. */
fun interface HistoryPageSource {
    fun open(): Flow<GroupHistoryState>
}

data class ChatHistorySearchPage(
    val matches: List<DirectMessage>,
    val nextCursor: String? = null,
    val examined: Int = 0,
    val complete: Boolean = false,
    /** A verified batch can be kept even when the remainder of this flow fails. */
    val committedBatch: Boolean = false,
    /** Some original events were unavailable, even if this particular request finished. */
    val partial: Boolean = false,
    val source: HistoryPageSource? = null,
) {
    override fun toString(): String = "ChatHistorySearchPage(examined=$examined, complete=$complete)"
}
