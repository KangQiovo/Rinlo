package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.events.m.Mentions
import de.connect2x.trixnity.core.model.events.m.RelatesTo
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.TextBased.Text
import io.github.kangqiovo.rinlo.chat.AutoReplyPrefix

// This custom Matrix format is plain text. It is encrypted inside the room event, so clients
// without the format still get a readable body. No UI disclaimer is stored as message text.
internal const val RinloAiFormat = "io.github.kangqiovo.rinlo.ai.v1"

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

internal fun matrixChatText(body: String, aiGenerated: Boolean, reply: RelatesTo? = null): Text =
    Text(body = body, format = RinloAiFormat.takeIf { aiGenerated },
        formattedBody = body.takeIf { aiGenerated }, relatesTo = reply, mentions = Mentions())

internal fun String.hasLegacyAiPrefix(): Boolean =
    startsWith(AutoReplyPrefix) && substring(AutoReplyPrefix.length).isNotBlank()

internal val RoomMessageEventContent.aiAttributed: Boolean
    get() = format == RinloAiFormat || (format == OriginalMediaWithAiCaption && sentAsOriginal) ||
        (this is Text && format != ContactCardFormat && body.hasLegacyAiPrefix())
