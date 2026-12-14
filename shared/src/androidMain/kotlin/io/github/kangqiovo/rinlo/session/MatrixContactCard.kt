package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.m.Mentions
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.TextBased.Text
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Both fields travel inside the ordinary encrypted m.room.message. Earlier clients
// see just the nickname. Pasting text or a URL never creates a clickable identity.
internal const val ContactCardFormat = "io.github.kangqiovo.rinlo.contact.v1"

internal fun DirectContactCard.isValidCard(serverName: String): Boolean =
    userId.length in 1..255 && userId.all { it in '!'..'~' } && !userId.startsWith("@conduit:") &&
        UserId.isValid(userId) && UserId(userId).domain == serverName &&
        nickname == forwardBundleLabel(nickname) && !UserId.isValid(nickname) &&
        avatarUrl?.let { isLocalAvatarMedia(it, serverName) } != false

internal fun DirectContactCard.metadata(): JsonObject = buildJsonObject {
    put("user", userId)
    avatarUrl?.let { put("avatar", it) }
}

internal fun JsonObject.readContactCard(nickname: String, serverName: String): DirectContactCard? {
    if (keys.any { it != "user" && it != "avatar" }) return null
    fun string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    val id = string("user") ?: return null
    val avatar = if ("avatar" in this) string("avatar") ?: return null else null
    return DirectContactCard(id, nickname, avatar).takeIf { it.isValidCard(serverName) }
}

internal fun DirectContactCard.matrixContent(serverName: String): Text? {
    if (!isValidCard(serverName)) return null
    return Text(body = nickname, format = ContactCardFormat, formattedBody = metadata().toString(), mentions = Mentions())
}

internal fun RoomMessageEventContent?.contactCard(serverName: String): DirectContactCard? {
    if (this !is Text || format != ContactCardFormat || externalUrl != null || relatesTo != null) return null
    val raw = formattedBody?.takeIf { it.length <= 1024 } ?: return null
    val data = try { Json.parseToJsonElement(raw) as? JsonObject } catch (_: IllegalArgumentException) { null }
    return data?.readContactCard(body, serverName)
}
