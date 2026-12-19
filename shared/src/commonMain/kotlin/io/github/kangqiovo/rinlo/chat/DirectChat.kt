package io.github.kangqiovo.rinlo.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class DirectMembership { INVITED, WAITING, JOINED, ARCHIVED }

enum class DirectRoomOption { PINNED, MUTED }

data class DirectRoom(
    val id: String,
    val peerId: String,
    val label: String,
    val membership: DirectMembership,
    val lastActivityAt: Long? = null,
    val peerAvatarUrl: String? = null,
    val peerProfileKnown: Boolean = false,
    val isSelf: Boolean = false,
    val group: GroupRoomSummary? = null,
    val preview: DirectMessage? = null,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val archivedThrough: String? = null,
    val localHistoryCleared: Boolean = false,
    /** The first local preview lookup has not returned, even an empty result. */
    val previewPending: Boolean = false,
)

enum class DirectMessageStatus { SENDING, SENT, READ, FAILED, ENCRYPTED, REDACTED }

enum class DirectCallState { RINGING, ANSWERED, MISSED, CANCELLED, DECLINED, BUSY, COMPLETED, INTERRUPTED }

data class GroupCallLink(val sender: String, val reference: String) {
    override fun toString() = "GroupCallLink(redacted)"
}

data class DirectCallSummary(
    val video: Boolean,
    val state: DirectCallState,
    val durationSeconds: Long? = null,
    val endsRingingAt: Long? = null,
    /** A room/sender-scoped digest. Never a device identifier, invitation or media capability. */
    val groupReference: String? = null,
    val previousHost: GroupCallLink? = null,
    val nextHost: GroupCallLink? = null,
    val currentHostId: String? = null,
)

enum class GroupMembershipChange { JOINED, LEFT, REMOVED }

/** Display-only group state. It cannot be addressed as a chat message. */
data class GroupMembershipNotice(
    val kind: GroupMembershipChange,
    val memberId: String,
    val displayName: String?,
    val own: Boolean,
) {
    override fun toString(): String = "GroupMembershipNotice(kind=$kind)"
}

/** One shared public profile snapshot. Never include the sender's private alias or account flags. */
data class DirectContactCard(
    val userId: String,
    val nickname: String,
    val avatarUrl: String? = null,
) {
    override fun toString(): String = "DirectContactCard(redacted)"
}

data class DirectMessage(
    val id: String,
    val own: Boolean,
    val text: String,
    val timestamp: Long,
    val status: DirectMessageStatus,
    val eventId: String? = null,
    val image: Boolean = false,
    val replyTo: String? = null,
    val senderId: String? = null,
    val file: ChatFileDetails? = null,
    val senderName: String? = null,
    val readAt: Long? = null,
    val groupReaders: List<GroupMessageReader> = emptyList(),
    val recallDeadline: Long? = null,
    val recalledBySender: Boolean = false,
    val location: DirectLocation? = null,
    val forwardedRecordCount: Int? = null,
    val aiGenerated: Boolean = false,
    val call: DirectCallSummary? = null,
    val originalPhoto: Boolean = false,
    /** Layout hint from the authenticated image event, never a substitute for decoding. */
    val thumbnailRatio: Float? = null,
    val groupAnnouncement: Boolean = false,
    val groupChange: GroupMembershipNotice? = null,
    val contactCard: DirectContactCard? = null,
    val motionPhoto: Boolean = false,
) {
    override fun toString(): String = "DirectMessage(status=$status)"
}

data class GroupMessageReader(val userId: String, val displayName: String?, val avatarUrl: String?) {
    override fun toString(): String = "GroupMessageReader(redacted)"
}

data class DirectTimeline(
    val messages: List<DirectMessage> = emptyList(),
    val canLoadOlder: Boolean = false,
    val canLoadNewer: Boolean = false,
    val atLatest: Boolean = true,
    val loadingHistory: Boolean = false,
    val historyLoadFailed: Boolean = false,
    val latestJump: Long = 0,
    val archivedThrough: String? = null,
    /** Non-zero only after a search jump has resolved, including a rejected or missing target. */
    val locateRequest: Long = 0L,
    val earlierFolded: Boolean = false,
    /** Only a transient failure for this quote may resume on reconnection. */
    val interruptedQuoteRequest: Long = 0L,
    /** Progress even on a saved page containing only state events. Never a lookup anchor. */
    val archivedOldest: String? = null,
)

sealed interface DirectHistoryAction {
    data object OLDER : DirectHistoryAction
    data object NEWER : DirectHistoryAction
    data object LATEST : DirectHistoryAction
    data class Locate(
        val eventId: String,
        val requestId: Long,
        /** The initiating screen alone owns the lifetime of this request. */
        val cancelled: StateFlow<Boolean>? = null,
        /** For an explicit quote click only. Verify its room and decrypted relation before filling gaps. */
        val replySourceId: String? = null,
    ) : DirectHistoryAction {
        private val pages = MutableStateFlow(0L)
        val pagesRead: Long get() = pages.value
        internal fun pageRead() { pages.value++ }

        override fun toString() = "Locate(redacted)"
    }
}

/** Read-only compatibility for messages created before AI attribution was separate. */
const val AutoReplyPrefix = "〔AI〕 "

data class DirectIncoming(
    val eventId: String, val text: String, val timestamp: Long,
    /** Process-local instant of live sync, before any room-key wait. Never serialized. */
    val observedNanos: Long? = null,
) {
    override fun toString(): String = "DirectIncoming()"
}

/** UI reference only. Unsent image bytes live in the signed-in session's composer. */
data class DirectImageDraft(val roomId: String, val id: Long)

enum class DirectChatFailureReason {
    INVALID_CONTACT, INVALID_MESSAGE, INVITE_REQUIRED, CHAT_NOT_READY,
    SESSION_UNAVAILABLE, UNSUPPORTED_ENCRYPTION, OPERATION_FAILED,
    CONTACT_NOT_FOUND, CONTACT_LOOKUP_RATE_LIMITED, RECALL_EXPIRED, RECALL_UNAVAILABLE,
}

class DirectChatFailure(val reason: DirectChatFailureReason) : IllegalStateException("Direct chat unavailable: ${reason.name}")

enum class RoomDirectory { READING, READY, UNAVAILABLE }

data class DirectChatUiState(
    val rooms: List<DirectRoom> = emptyList(),
    val selectedRoomId: String? = null,
    val timeline: DirectTimeline = DirectTimeline(),
    val busy: Boolean = false,
    val error: DirectChatFailureReason? = null,
    val peerTyping: Boolean = false,
    val imageDraft: DirectImageDraft? = null,
    val roomOptionsUpdating: Boolean = false,
    val roomOptionsFailed: Boolean = false,
    val redactionRevision: Long = 0,
    val lastRedactedEventId: String? = null,
    /** Re-evaluate visibility after this room reconnects, even when its rows have not changed. */
    val historyReconnect: Long = 0,
    val directory: RoomDirectory = RoomDirectory.READY,
)
