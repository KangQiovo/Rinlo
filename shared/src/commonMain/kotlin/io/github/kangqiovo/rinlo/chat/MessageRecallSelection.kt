package io.github.kangqiovo.rinlo.chat

enum class MessageRecallStatus { Ready, Recalled, Expired, OtherSender, Unavailable, Failed }

/** Only presentation metadata is retained while the user selects or reviews a message. */
data class MessageRecallEntry(
    val eventId: String,
    val status: MessageRecallStatus,
    val sentAt: Long? = null,
    val deadline: Long? = null,
) {
    fun at(now: Long): MessageRecallEntry = when {
        status != MessageRecallStatus.Ready -> this
        deadline == null -> copy(status = MessageRecallStatus.Unavailable)
        now >= deadline -> copy(status = MessageRecallStatus.Expired)
        else -> this
    }

    override fun toString(): String = "MessageRecallEntry(status=$status)"
}
