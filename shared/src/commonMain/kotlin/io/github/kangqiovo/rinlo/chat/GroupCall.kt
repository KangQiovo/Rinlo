package io.github.kangqiovo.rinlo.chat

/** Display projection only. Membership and device ownership are checked again on the live session. */
data class GroupCallInfo(
    val roomId: String,
    val id: String,
    val hostId: String,
    val video: Boolean,
    val open: Boolean,
    val allowInvites: Boolean,
    val participants: List<String>,
    val invited: Set<String>,
    val elapsedSeconds: Long,
    val aloneSecondsLeft: Int?,
    val joining: Boolean = false,
    val participatingElsewhere: Boolean = false,
    val participantCount: Int = participants.size,
    /** Absence means the admitted device hasn't reported its microphone state. */
    val microphoneMuted: Map<String, Boolean> = emptyMap(),
    val recordReference: String? = null,
    /** A fixed local projection of the first live announcement, never the heartbeat time. */
    val announcedAt: Long = 0L,
) {
    override fun toString() = "GroupCallInfo(video=$video, size=${participants.size})"
}
