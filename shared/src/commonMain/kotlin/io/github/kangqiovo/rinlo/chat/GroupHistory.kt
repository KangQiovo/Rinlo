package io.github.kangqiovo.rinlo.chat

/**
 * Read-only copies attested by a current group moderator, oldest first. Their identities
 * deliberately cannot be used as Matrix event IDs for replies, moderation or receipts.
 */
data class GroupHistoryState(
    val messages: List<DirectMessage> = emptyList(),
    val loading: Boolean = false,
    val canLoadOlder: Boolean = true,
    val failed: Boolean = false,
    val incomplete: Boolean = false,
    val sourceId: String? = null,
) {
    override fun toString(): String = "GroupHistoryState(redacted)"
}
