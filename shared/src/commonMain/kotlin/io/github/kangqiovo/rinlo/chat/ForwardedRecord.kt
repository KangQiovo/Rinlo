package io.github.kangqiovo.rinlo.chat

/** Plain display values from a record that the current room has decrypted. */
data class ForwardedRecord(val entries: List<ForwardedRecordEntry>) {
    override fun toString(): String = "ForwardedRecord(redacted)"
}

data class ForwardedRecordEntry(
    val index: Int,
    val author: String,
    val conversation: String,
    val sentAt: Long,
    val content: ForwardedRecordContent,
) {
    override fun toString(): String = "ForwardedRecordEntry(redacted)"
}

sealed class ForwardedRecordContent {
    open val aiGenerated: Boolean get() = false

    data class Text(
        val body: String,
        override val aiGenerated: Boolean = false,
        val contactCard: DirectContactCard? = null,
    ) : ForwardedRecordContent()
    data class Position(val label: String, val location: DirectLocation) : ForwardedRecordContent()
    data class Media(
        val kind: ForwardedMediaKind,
        val caption: String,
        val details: ChatFileDetails,
        val width: Int?,
        val height: Int?,
        val durationMillis: Long?,
        override val aiGenerated: Boolean = false,
    ) : ForwardedRecordContent()

    final override fun toString(): String = "ForwardedRecordContent(redacted)"
}

enum class ForwardedMediaKind { PHOTO, GIF, VIDEO, AUDIO, FILE }

sealed interface MergedForwardResult {
    data class Accepted(val eventId: String) : MergedForwardResult {
        override fun toString(): String = "MergedForwardResult.Accepted(redacted)"
    }

    data class Rejected(val reason: MergedForwardFailure) : MergedForwardResult
}

enum class MergedForwardFailure {
    SOURCE_UNAVAILABLE, DESTINATION_UNAVAILABLE, ENTRY_LIMIT, BYTE_LIMIT,
    AUTHORIZATION_CHANGED, TRANSFER_FAILED, UNCONFIRMED,
}
