package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.Unknown
import de.connect2x.trixnity.core.model.UserId
import io.github.kangqiovo.rinlo.chat.DirectCallState
import io.github.kangqiovo.rinlo.chat.DirectCallSummary
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.GroupCallLink
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val Type = "io.github.kangqiovo.rinlo.group_call_record.v1"
private const val Body = "Group call"
private const val MaxDuration = 365L * 24 * 3600
private val Fields = setOf("msgtype", "body", "scope", "ref", "video", "result", "seconds")
private val Digest = Regex("[a-zA-Z0-9_-]{43}")
private val Outcomes = setOf(DirectCallState.RINGING, DirectCallState.COMPLETED, DirectCallState.MISSED,
    DirectCallState.CANCELLED, DirectCallState.INTERRUPTED)

private fun digest(vararg parts: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(
    MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u0000").encodeToByteArray()),
)

internal fun groupHistoryReference(room: String, host: String, call: String) = digest(Type, room, host, call)

fun GroupSignal.historyLink(room: String): GroupCallLink {
    val first = seats.first().user
    return GroupCallLink(first, groupHistoryReference(room, first, historyId))
}

fun GroupSignal.successorLink(room: String): GroupCallLink {
    require(kind == GroupSignalKind.HANDOFF)
    val next = seats.single { it.tag == to }.user
    return GroupCallLink(next, groupHistoryReference(room, next, "$call.$link"))
}

/** A display record only. The authenticated Olm transport remains the sole authority for joining. */
internal fun groupCallMarker(
    room: String, host: String, call: String, video: Boolean, result: DirectCallState, seconds: Long?,
    previous: GroupCallLink? = null, next: GroupCallLink? = null,
): Unknown {
    require(call.isNotBlank() && result in Outcomes && validTime(result, seconds))
    require(next == null || result == DirectCallState.RINGING)
    fun link(value: GroupCallLink) = buildJsonObject {
        require(value.sender != host && UserId.isValid(value.sender) && Digest.matches(value.reference))
        put("user", value.sender)
        put("ref", value.reference)
    }
    val raw = buildJsonObject {
        put("msgtype", Type)
        put("body", Body)
        put("scope", digest(Type, room, host))
        put("ref", groupHistoryReference(room, host, call))
        put("video", video)
        put("result", result.name)
        put("seconds", seconds ?: -1L)
        previous?.let { put("prev", link(it)) }
        next?.let { put("next", link(it)) }
    }
    return Unknown(type = Type, body = Body, raw = raw)
}

private fun validTime(result: DirectCallState, seconds: Long?) = when (result) {
    DirectCallState.COMPLETED -> seconds != null && seconds in 0..MaxDuration
    DirectCallState.INTERRUPTED -> seconds == null || seconds in 0..MaxDuration
    else -> seconds == null
}

/** Called only for non-redacted, authenticated Megolm group timeline events. */
internal fun Unknown.groupCallSummary(room: String, sender: String, timestamp: Long): DirectCallSummary? {
    if (type != Type || body != Body || relatesTo != null || raw.keys - "prev" - "next" != Fields ||
        timestamp !in 1L..(Long.MAX_VALUE - GroupInviteLifetimeMillis)) return null
    fun value(key: String) = raw[key] as? JsonPrimitive
    fun text(key: String) = value(key)?.takeIf { it.isString }?.content
    if (text("msgtype") != Type || text("body") != Body || text("scope") != digest(Type, room, sender)) return null
    val ref = text("ref")?.takeIf(Digest::matches) ?: return null
    val video = value("video")?.takeUnless { it.isString }?.booleanOrNull ?: return null
    val result = Outcomes.firstOrNull { it.name == text("result") } ?: return null
    val duration = value("seconds")?.takeUnless { it.isString }?.longOrNull ?: return null
    val seconds = duration.takeUnless { it == -1L }
    if (!validTime(result, seconds)) return null
    fun link(key: String): GroupCallLink? {
        val entry = raw[key] as? JsonObject ?: return null
        if (entry.size != 2) return null
        val user = (entry["user"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val digest = (entry["ref"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (user == sender || user.length > 255 || !UserId.isValid(user) || !Digest.matches(digest)) return null
        return GroupCallLink(user, digest)
    }
    val previous = if ("prev" in raw) link("prev") ?: return null else null
    val next = if ("next" in raw) link("next") ?: return null else null
    if (next != null && result != DirectCallState.RINGING) return null
    return DirectCallSummary(video, result, seconds,
        (timestamp + GroupInviteLifetimeMillis).takeIf { result == DirectCallState.RINGING }, ref, previous, next)
}

/** Oldest first. Keep the terminal event even if a delayed start arrives after it.
 * A lone terminal record remains useful when the start lies outside this page. */
internal fun collapseGroupCallMarkers(messages: List<DirectMessage>): List<DirectMessage> {
    val chosen = mutableMapOf<GroupCallLink, Int>()
    val hidden = mutableSetOf<Int>()
    for ((index, message) in messages.withIndex()) {
        val call = message.call ?: continue
        val key = GroupCallLink(message.senderId ?: continue, call.groupReference ?: continue)
        val prior = chosen[key]
        if (prior == null) chosen[key] = index
        else if (messages[prior].call?.state == DirectCallState.RINGING &&
            (call.state != DirectCallState.RINGING || call.nextHost != null && messages[prior].call?.nextHost == null)) {
            hidden.add(prior)
            chosen[key] = index
        } else hidden.add(index)
    }
    // Require matching Megolm markers from BOTH principals. A link alone must never suppress a peer's call.
    val replacements = mutableMapOf<Int, DirectMessage>()
    for ((first, index) in chosen) {
        val root = messages[index]
        val initial = root.call ?: continue
        if (initial.nextHost == null) continue
        if (initial.previousHost?.let { chosen[it] }?.let { messages[it].call?.nextHost } == first) continue
        var key = first
        var tail = initial
        while (true) {
            val next = tail.nextHost ?: break
            val childIndex = chosen[next] ?: break
            val child = messages[childIndex].call ?: break
            if (child.previousHost != key || childIndex == index || !hidden.add(childIndex)) break
            tail = child
            key = next
        }
        if (key != first) replacements[index] = root.copy(call = tail.copy(video = initial.video, currentHostId = key.sender))
    }
    return if (hidden.isEmpty()) messages else messages.mapIndexedNotNull { index, message ->
        if (index in hidden) null else replacements[index] ?: message
    }
}
