package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.events.m.Mentions
import de.connect2x.trixnity.core.model.events.m.RelatesTo
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.TextBased.Text
import io.github.kangqiovo.rinlo.chat.AutoReplyPrefix

// This custom Matrix format is plain text. It is encrypted inside the room event, so clients
// without the format still get a readable body. No UI disclaimer is stored as message text.
internal const val RinloAiFormat = "io.github.kangqiovo.rinlo.ai.v1"
private const val LiteralTextFormat = "io.github.kangqiovo.rinlo.literal.v1"

// These describe the sender's choice only. No EXIF values or local file paths go into the caption.
private const val OriginalMedia = "io.github.kangqiovo.rinlo.original.v1"
private const val OriginalMediaWithAiCaption = "io.github.kangqiovo.rinlo.original.ai.v1"
internal const val EmojiMessageFormat = "io.github.kangqiovo.rinlo.emoji.v1"

internal fun mediaFormat(original: Boolean, aiCaption: Boolean, emojiMessage: Boolean = false): String? = when {
    original && aiCaption -> OriginalMediaWithAiCaption
    original -> OriginalMedia
    aiCaption -> RinloAiFormat
    emojiMessage -> EmojiMessageFormat
    else -> null
}

internal val RoomMessageEventContent.sentAsOriginal: Boolean
    get() = this is RoomMessageEventContent.FileBased && formattedBody == body &&
        (format == OriginalMedia || format == OriginalMediaWithAiCaption)

internal fun matrixChatText(body: String, aiGenerated: Boolean, reply: RelatesTo? = null): Text {
    val format = when {
        aiGenerated -> RinloAiFormat
        body.hasLegacyAiPrefix() -> LiteralTextFormat
        else -> null
    }
    return Text(body = body, format = format, formattedBody = body.takeIf { format != null },
        relatesTo = reply, mentions = Mentions())
}

internal fun String.hasLegacyAiPrefix(): Boolean =
    startsWith(AutoReplyPrefix) && substring(AutoReplyPrefix.length).isNotBlank()

// The old marker belongs to the author, never to the quoted Matrix fallback.
internal fun Text.hasLegacyAiMarker(authored: String): Boolean =
    format != RinloAiFormat && format != ContactCardFormat && !hasForwardBundleFormat &&
        !(format == LiteralTextFormat && formattedBody == body) && authored.hasLegacyAiPrefix()

internal val RoomMessageEventContent.aiAttributed: Boolean
    get() = format == RinloAiFormat || (format == OriginalMediaWithAiCaption && sentAsOriginal) ||
        (this is Text && hasLegacyAiMarker(body.withoutForwardReplyFallback(relatesTo)))

internal fun Text.autoReplyBody(): String? {
    if (relatesTo != null || format == ContactCardFormat || hasForwardBundleFormat || aiAttributed) return null
    val plain = body.trim()
    if (plain.isEmpty() || plain.startsWith(AutoReplyPrefix.trimEnd()) || plain.startsWith("rinlo://")) return null
    return plain.take(3_000)
}

internal fun RoomMessageEventContent.FileBased.visibleCaption(authored: String): String =
    authored.takeIf { fileName != null && (it != fileName || aiAttributed) }.orEmpty()
