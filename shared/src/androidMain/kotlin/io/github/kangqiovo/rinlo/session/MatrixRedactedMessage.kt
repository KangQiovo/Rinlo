package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent
import de.connect2x.trixnity.core.model.events.RedactedMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.RedactionEventContent

internal const val MatrixEncryptedMessage = "m.room.encrypted"

internal fun encryptedMessagePreviewEvent(event: RoomEvent<*>): Boolean = event is RoomEvent.MessageEvent<*> &&
    (event.content is MegolmEncryptedMessageEventContent ||
        (event.content as? RedactedMessageEventContent)?.eventType == MatrixEncryptedMessage)

internal enum class MessageRedaction { Sender, Other }

/** Only the original encrypted-message event is eligible for a tombstone. Ignore the redaction reason. */
internal fun RoomEvent<*>.messageRedaction(): MessageRedaction? {
    if (!encryptedMessagePreviewEvent(this)) return null
    val redaction = unsigned?.redactedBecause
    val targetsThisEvent = redaction != null && redaction.roomId == roomId &&
        (redaction.content as? RedactionEventContent)?.redacts == id
    return when {
        targetsThisEvent && redaction.sender == sender -> MessageRedaction.Sender
        // Missing or inconsistent unsigned metadata cannot attribute the removal to the
        // sender. Never render residual ciphertext/plaintext from a redacted event.
        redaction != null || content is RedactedMessageEventContent -> MessageRedaction.Other
        else -> null
    }
}

/** Do not retain the target's body in a reply. The cached event must still match after decryption. */
internal fun matchesReplyTarget(
    room: RoomId, target: EventId, original: RoomEvent<*>, current: RoomEvent<*>?,
): Boolean = original is RoomEvent.MessageEvent<*> && current is RoomEvent.MessageEvent<*> &&
    original.roomId == room && original.id == target && current.roomId == room && current.id == target &&
    original.content is MegolmEncryptedMessageEventContent && original.content == current.content &&
    current.sender == original.sender && current.originTimestamp == original.originTimestamp &&
    original.unsigned?.redactedBecause == null && current.unsigned?.redactedBecause == null
