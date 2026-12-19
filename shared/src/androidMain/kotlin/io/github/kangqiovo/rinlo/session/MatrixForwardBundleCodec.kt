package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.events.m.Mentions
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.TextBased.Text
import de.connect2x.trixnity.core.model.events.m.room.EncryptedFile
import de.connect2x.trixnity.core.model.events.m.room.ThumbnailInfo
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.Unknown
import io.github.kangqiovo.rinlo.chat.AutoReplyPrefix
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.MomentsMediaLink
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal class ForwardBundleEntry(
    val author: String,
    val conversation: String,
    val sentAt: Long,
    val content: ForwardBundleContent,
) {
    override fun toString(): String = "ForwardBundleEntry(redacted)"
}

internal sealed class ForwardBundleContent {
    class Text(val body: String, val aiGenerated: Boolean = false, val contactCard: DirectContactCard? = null) :
        ForwardBundleContent()
    class Position(val label: String, val location: DirectLocation) : ForwardBundleContent()
    class Media(
        val kind: ForwardMediaKind,
        val caption: String,
        val details: ChatFileDetails,
        val encryptedFile: EncryptedFile,
        val width: Int? = null,
        val height: Int? = null,
        val durationMillis: Long? = null,
        val poster: VideoPoster? = null,
        val aiGenerated: Boolean = false,
    ) : ForwardBundleContent()

    final override fun toString(): String = "ForwardBundleContent(redacted)"
}

internal const val MatrixForwardBundleItemLimit = io.github.kangqiovo.rinlo.chat.MergedForwardEntryLimit
internal const val MatrixForwardBundleMediaLimit = 2 * ChatFileLimit
private const val MatrixForwardBundleJsonLimit = 24_576
private const val BundleFormatPrefix = "io.github.kangqiovo.rinlo.forward."
private const val MatrixForwardBundleType = BundleFormatPrefix + "v1"
internal const val ContactBundleFormat = BundleFormatPrefix + "v2"
internal const val EmojiBundleFormat = BundleFormatPrefix + "v3"
internal const val AuthoredBundleFormat = BundleFormatPrefix + "v4"
internal const val LargeMediaBundleFormat = BundleFormatPrefix + "v5"
private const val UpdateBundleFallback = "[转发消息]\n请更新 Rinlo 查看完整记录"

/** Never send a compatibility notice to an automatic reply provider, even for future versions. */
internal val Text.hasForwardBundleFormat: Boolean get() = format?.startsWith(BundleFormatPrefix) == true

/** Decode only known versions. Unknown versions still display their ordinary text fallback. */
internal val Text.isForwardBundle: Boolean
    get() = format == ContactBundleFormat || format == EmojiBundleFormat ||
        format == AuthoredBundleFormat || format == LargeMediaBundleFormat
private const val ForwardedMessagesFallback = "Forwarded messages"
private const val ForwardBundleLastTimestamp = 253_402_300_799_999L // End of year 9999 UTC.
private val BundleRootFields = setOf("body", "msgtype", "records")
private val BundleEntryFields = setOf("author", "conversation", "sentAt", "content")
private val BundleMediaFields = setOf("type", "kind", "caption", "fileName", "mimeType", "size", "file")
private val BundleMediaOptionalFields = setOf("width", "height", "durationMillis", "thumbnailFile", "thumbnailInfo")
private val BundleMediaKinds = ForwardMediaKind.entries.associateBy { it.name.lowercase() }

/** Handles only the bounded format carried inside an authorized, decrypted room event. */
internal object MatrixForwardBundleCodec {
    // Legacy readers reject an entire v1 transcript for one unknown row. Keep v1
    // unchanged for ordinary bundles. Newer bundles travel in an encrypted m.text
    // with a readable fallback. Only the explicit format can carry structured rows.
    fun encode(entries: List<ForwardBundleEntry>, serverName: String): RoomMessageEventContent? {
        if (!entries.isValidForwardBundle(serverName)) return null
        val summary = entries.fallback(explicitAuthorship = true)
        val raw = buildJsonObject {
            if (summary == null) {
                put("msgtype", MatrixForwardBundleType)
                put("body", ForwardedMessagesFallback)
            }
            put("records", JsonArray(entries.map(ForwardBundleEntry::wireRecord)))
        }
        if (!raw.hasBoundedShape()) return null
        if (summary == null) return Unknown(type = MatrixForwardBundleType, body = ForwardedMessagesFallback, raw = raw)
        val message = Text(body = summary.second, format = summary.first, formattedBody = raw.toString(), mentions = Mentions())
        // Include JSON escaping and the fallback when reserving space before uploading media.
        return message.takeIf {
            Json.encodeToString(RoomMessageEventContent.serializer(), it).encodeToByteArray().size <= MatrixForwardBundleJsonLimit
        }
    }

    fun decode(content: RoomMessageEventContent, serverName: String): List<ForwardBundleEntry>? {
        val raw = when (content) {
            is Unknown -> {
                if (content.type != MatrixForwardBundleType || content.body != ForwardedMessagesFallback ||
                    content.raw.keys != BundleRootFields || content.raw.string("msgtype") != MatrixForwardBundleType ||
                    content.raw.string("body") != ForwardedMessagesFallback
                ) return null
                content.raw
            }
            is Text -> {
                if (!content.isForwardBundle || content.externalUrl != null || content.relatesTo != null) return null
                val payload = content.formattedBody?.takeIf { it.length <= MatrixForwardBundleJsonLimit } ?: return null
                val parsed = try { Json.parseToJsonElement(payload) as? JsonObject } catch (_: IllegalArgumentException) { null }
                parsed?.takeIf { it.keys == setOf("records") } ?: return null
            }
            else -> return null
        }
        if (!raw.hasBoundedShape()) return null
        val records = raw["records"] as? JsonArray ?: return null
        if (records.size !in 1..MatrixForwardBundleItemLimit) return null
        // Historical v1–v3 bundles may already contain ai.text and ai.media. Validate
        // their original envelope even though re-forwarding them now uses v4.
        val explicitAuthorship = content is Text &&
            (content.format == AuthoredBundleFormat || content.format == LargeMediaBundleFormat)
        val entries = records.map { (it as? JsonObject)?.readEntry(serverName, explicitAuthorship) ?: return null }
        if (!entries.isValidForwardBundle(serverName)) return null
        if (entries.fallback(explicitAuthorship) != (content as? Text)?.let { it.format to it.body }) return null
        return entries
    }

    private fun List<ForwardBundleEntry>.fallback(explicitAuthorship: Boolean): Pair<String, String>? {
        // Older readers discard the entire record above 32 MiB per file or 64 MiB total.
        // Keep their existing formats for records they can still open.
        var mediaBytes = 0L
        for (entry in this) {
            val media = entry.content as? ForwardBundleContent.Media ?: continue
            val size = checkNotNull(media.details.size)
            mediaBytes += size + (media.poster?.size ?: 0L)
            if (size > LegacyChatFileLimit || mediaBytes > 2 * LegacyChatFileLimit)
                return LargeMediaBundleFormat to UpdateBundleFallback
        }
        if (explicitAuthorship && any { it.content.needsExplicitAuthorship }) {
            // No excerpts or names in the fallback, including mixed contact and media records.
            return AuthoredBundleFormat to UpdateBundleFallback
        }
        // A v2 client would discard a new row type in a known format. Use a
        // distinct format so it can still display the ordinary text fallback.
        if (any { (it.content as? ForwardBundleContent.Media)?.details?.isEmojiMessage == true })
            return EmojiBundleFormat to "[转发消息] [表情消息]\n请更新 Rinlo 查看完整记录"
        val first = firstNotNullOfOrNull { (it.content as? ForwardBundleContent.Text)?.contactCard } ?: return null
        return ContactBundleFormat to "[转发消息] 联系人名片「${first.nickname}」\n请更新 Rinlo 查看完整记录"
    }
}

private val ForwardBundleContent.needsExplicitAuthorship: Boolean
    get() = when (this) {
        is ForwardBundleContent.Text -> aiGenerated || (contactCard == null && body.hasLegacyAiPrefix())
        is ForwardBundleContent.Media -> aiGenerated
        is ForwardBundleContent.Position -> false
    }

/** Caller uses a verified display label or an appropriately localized fallback. */
internal fun forwardBundleLabel(raw: String?): String? {
    if (raw == null || raw.length > 512) return null
    val label = raw.trim()
    if (label.isEmpty() || label.codePointCount(0, label.length) > 80 || label.any { char ->
            char.isISOControl() || char in '\u202a'..'\u202e' || char in '\u2066'..'\u2069' ||
                char == '\u200e' || char == '\u200f' || char == '\u061c' || char == '\u2028' || char == '\u2029'
        }
    ) return null
    return label
}

private fun List<ForwardBundleEntry>.isValidForwardBundle(serverName: String): Boolean {
    if (size !in 1..MatrixForwardBundleItemLimit) return false
    var previousTime = 0L
    var mediaBytes = 0L
    for (entry in this) {
        if (entry.author != forwardBundleLabel(entry.author) || entry.conversation != forwardBundleLabel(entry.conversation) ||
            entry.sentAt !in 1..ForwardBundleLastTimestamp || entry.sentAt < previousTime
        ) return false
        previousTime = entry.sentAt
        when (val content = entry.content) {
            is ForwardBundleContent.Text -> {
                val card = content.contactCard
                if (card != null) {
                    if (content.aiGenerated || content.body != card.nickname || !card.isValidCard(serverName)) return false
                } else if (content.body.isBlank() || !content.body.isForwardBundleText()) return false
            }
            is ForwardBundleContent.Position -> if (!content.label.isForwardBundleText() ||
                DirectLocation.fromGeoUri(content.location.geoUri()) == null
            ) return false
            is ForwardBundleContent.Media -> {
                if (!content.isValidMedia(serverName)) return false
                mediaBytes += checkNotNull(content.details.size) + (content.poster?.size ?: 0L)
                if (mediaBytes > MatrixForwardBundleMediaLimit) return false
            }
        }
    }
    return true
}

private fun ForwardBundleContent.Media.isValidMedia(serverName: String): Boolean {
    val size = details.size ?: return false
    if (details.isEmojiMessage) {
        val expected = if (details.mimeType == "image/gif") ForwardMediaKind.Gif else ForwardMediaKind.File
        if (kind != expected || !ChatFileDetails.validEmoji(details.mimeType, size) ||
            caption.isNotEmpty() || aiGenerated || poster != null) return false
    }
    val limit = if (kind == ForwardMediaKind.Photo) ChatImageLimit.toLong() else ChatFileLimit
    if ((aiGenerated && caption.isBlank()) || size !in 0..limit || (size == 0L && kind != ForwardMediaKind.File) ||
        !caption.isForwardBundleText() || details.name != safeChatFileName(details.name) ||
        details.mimeType != safeChatMimeType(details.mimeType) || !encryptedFile.isForwardMediaFrom(serverName) ||
        (width != null && width !in 1..65_535) || (height != null && height !in 1..65_535) ||
        (durationMillis != null && durationMillis !in 0..86_400_000) ||
        (kind == ForwardMediaKind.Photo && !details.mimeType.startsWith("image/"))
    ) return false
    if (poster != null && (kind != ForwardMediaKind.Video || toDownloadFile().videoPoster(serverName)?.size != poster.size)) {
        return false
    }
    return true
}

private fun String.isForwardBundleText(): Boolean = length <= ForwardTextLimit &&
    encodeToByteArray().size <= ForwardTextLimit && MomentsMediaLink.parse(this) == null

private fun ForwardBundleEntry.wireRecord() = buildJsonObject {
    put("author", author)
    put("conversation", conversation)
    put("sentAt", sentAt)
    put("content", content.wireContent())
}

private fun ForwardBundleContent.wireContent() = buildJsonObject {
    when (val message = this@wireContent) {
        is ForwardBundleContent.Text -> {
            if (message.contactCard != null) {
                put("type", "contact")
                put("card", message.contactCard.metadata())
            } else put("type", when {
                message.aiGenerated -> "ai.text"
                message.body.hasLegacyAiPrefix() -> "literal.text"
                else -> "text"
            })
            put("body", message.body)
        }
        is ForwardBundleContent.Position -> {
            put("type", "location")
            put("label", message.label)
            put("geoUri", message.location.geoUri())
        }
        is ForwardBundleContent.Media -> {
            put("type", when {
                message.details.isEmojiMessage -> "emoji.media"
                message.aiGenerated -> "ai.media"
                else -> "media"
            })
            put("kind", message.kind.name.lowercase())
            put("caption", message.caption)
            put("fileName", message.details.name)
            put("mimeType", message.details.mimeType)
            put("size", checkNotNull(message.details.size))
            // v1 readers reject the entire bundle on unknown fields. Only single-media events
            // carry the original-quality marker until the peers can negotiate a new schema.
            put("file", Json.encodeToJsonElement(EncryptedFile.serializer(), message.encryptedFile))
            message.poster?.let {
                put("thumbnailFile", Json.encodeToJsonElement(EncryptedFile.serializer(), it.file))
                put("thumbnailInfo", Json.encodeToJsonElement(ThumbnailInfo.serializer(), it.info))
            }
            message.width?.let { put("width", it) }
            message.height?.let { put("height", it) }
            message.durationMillis?.let { put("durationMillis", it) }
        }
    }
}

private fun JsonObject.readEntry(serverName: String, explicitAuthorship: Boolean): ForwardBundleEntry? {
    if (keys != BundleEntryFields) return null
    val author = string("author") ?: return null
    val conversation = string("conversation") ?: return null
    val time = number("sentAt") ?: return null
    val payload = (this["content"] as? JsonObject)?.readContent(serverName, explicitAuthorship) ?: return null
    return ForwardBundleEntry(author, conversation, time, payload)
}

private fun JsonObject.readContent(
    serverName: String, explicitAuthorship: Boolean,
): ForwardBundleContent? = when (val type = string("type")) {
    "contact" -> if (keys == setOf("type", "body", "card")) string("body")?.let { body ->
        (get("card") as? JsonObject)?.readContactCard(body, serverName)?.let { card ->
            ForwardBundleContent.Text(body, contactCard = card)
        }
    } else null
    "text", "ai.text", "literal.text" -> if (keys == setOf("type", "body")) string("body")?.let { body ->
        when {
            type == "ai.text" -> ForwardBundleContent.Text(body, aiGenerated = true)
            type == "literal.text" ->
                if (explicitAuthorship && body.hasLegacyAiPrefix()) ForwardBundleContent.Text(body) else null
            !body.hasLegacyAiPrefix() -> ForwardBundleContent.Text(body)
            explicitAuthorship -> null // v4 requires an unambiguous type for a leading legacy marker.
            else -> ForwardBundleContent.Text(body.removePrefix(AutoReplyPrefix), aiGenerated = true)
        }
    } else null
    "location" -> if (keys == setOf("type", "label", "geoUri")) {
        val label = string("label")
        val location = string("geoUri")?.let(DirectLocation::fromGeoUri)
        if (label != null && location != null) ForwardBundleContent.Position(label, location) else null
    } else null
    "media", "ai.media", "emoji.media" -> readMedia()
    else -> null
}

private fun JsonObject.readMedia(): ForwardBundleContent.Media? {
    if (!keys.containsAll(BundleMediaFields) || keys.any { it !in BundleMediaFields && it !in BundleMediaOptionalFields }) return null
    val kind = BundleMediaKinds[string("kind")] ?: return null
    val caption = string("caption") ?: return null
    val name = string("fileName") ?: return null
    val mime = string("mimeType") ?: return null
    val size = number("size") ?: return null
    val width = number("width")?.takeIf { it in 1..65_535 }?.toInt()
    val height = number("height")?.takeIf { it in 1..65_535 }?.toInt()
    val duration = number("durationMillis")
    if ((containsKey("width") && width == null) || (containsKey("height") && height == null) ||
        (containsKey("durationMillis") && duration == null)
    ) return null
    val rawFile = this["file"] as? JsonObject ?: return null
    val descriptor = try { Json.decodeFromJsonElement(EncryptedFile.serializer(), rawFile) }
    catch (_: SerializationException) { return null }
    val poster = if ("thumbnailFile" in this || "thumbnailInfo" in this) {
        val file = this["thumbnailFile"] as? JsonObject ?: return null
        val info = this["thumbnailInfo"] as? JsonObject ?: return null
        try {
            val metadata = Json.decodeFromJsonElement(ThumbnailInfo.serializer(), info)
            VideoPoster(Json.decodeFromJsonElement(EncryptedFile.serializer(), file), metadata, metadata.size ?: return null)
        } catch (_: SerializationException) { return null }
    } else null
    val aiGenerated = string("type") == "ai.media"
    if (aiGenerated && caption.isBlank()) return null
    val details = ChatFileDetails(name, mime, size, isEmojiMessage = string("type") == "emoji.media")
    return ForwardBundleContent.Media(kind, caption, details, descriptor,
        width, height, duration, poster, aiGenerated)
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
private fun JsonObject.number(key: String): Long? = (this[key] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.longOrNull

/** Check depth and primitive lengths with an iterative walk before recursively writing JSON. */
private fun JsonObject.hasBoundedShape(): Boolean {
    val pending = ArrayDeque<Pair<JsonElement, Int>>()
    pending.add(this to 0)
    var primitivesAndKeys = 0
    var nodes = 0
    while (pending.isNotEmpty()) {
        val (value, depth) = pending.removeLast()
        if (depth > 8 || ++nodes > 2_500) return false
        when (value) {
            is JsonObject -> {
                if (value.size > 12) return false
                for ((key, child) in value) {
                    if (key.length > 64) return false
                    primitivesAndKeys += key.length
                    pending.add(child to depth + 1)
                }
            }
            is JsonArray -> {
                if (value.size > MatrixForwardBundleItemLimit) return false
                value.forEach { pending.add(it to depth + 1) }
            }
            is JsonPrimitive -> {
                if (value.content.length > MatrixForwardBundleJsonLimit) return false
                primitivesAndKeys += value.content.length
            }
        }
        if (primitivesAndKeys > MatrixForwardBundleJsonLimit) return false
    }
    return toString().encodeToByteArray().size <= MatrixForwardBundleJsonLimit
}
