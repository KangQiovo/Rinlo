package io.github.kangqiovo.rinlo.chat

sealed interface MessageForwardResult {
    data class Accepted(val eventId: String) : MessageForwardResult {
        override fun toString(): String = "MessageForwardResult.Accepted(redacted)"
    }

    data object SourceUnavailable : MessageForwardResult
    data object DestinationUnavailable : MessageForwardResult
    data object AuthorizationChanged : MessageForwardResult
    data object TransferFailed : MessageForwardResult
    data object Unconfirmed : MessageForwardResult
}
