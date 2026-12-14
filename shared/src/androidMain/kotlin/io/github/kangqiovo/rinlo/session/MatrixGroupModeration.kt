package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.user
import de.connect2x.trixnity.clientserverapi.client.SyncState
import de.connect2x.trixnity.clientserverapi.client.getStateEvent
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.events.m.room.PowerLevelsEventContent
import io.github.kangqiovo.rinlo.chat.GroupOwnerChange
import io.github.kangqiovo.rinlo.chat.GroupFileAccess
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePut
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

private const val Admin = 50L
private const val Muted = -1L
private const val PowerType = "m.room.power_levels"
private const val CipherType = "m.room.encrypted"
private const val TextType = "m.room.message"
private const val FileGate = "io.github.kangqiovo.rinlo.group.file"
private val powerEdits = Mutex()

internal fun PowerLevelsEventContent?.groupMembersMuted(): Boolean {
    if (this == null) return false
    return (events?.entries?.firstOrNull { it.key.name == CipherType }?.value ?: eventsDefault) >= Admin
}

private fun JsonObject.level(key: String, fallback: Long): Long =
    get(key)?.jsonPrimitive?.also { check(!it.isString) }?.long ?: fallback

private fun JsonObject.memberLevels(owner: UserId, target: UserId): JsonObject {
    require(target != owner && target.domain == owner.domain &&
        target.localpart != "conduit" && owner.localpart != "conduit")
    val users = get("users")?.jsonObject ?: JsonObject(emptyMap())
    val transferred = get("events")?.jsonObject?.level(OWNER_MARKER, 0L) == 100L
    check(level("users_default", 0) == 0L)
    if (transferred) {
        check(users.level(owner.full, 0) == 100L && users.values.count { it == JsonPrimitive(100) } == 1)
    } else check(owner.full !in users)
    return users
}

/** A power-level PUT replaces the whole event. Keep unknown event types and extension fields verbatim. */
internal fun JsonObject.withGroupAdministrator(owner: UserId, target: UserId, admin: Boolean): JsonObject {
    val users = memberLevels(owner, target)
    val old = users.level(target.full, 0)
    // A muted member must be unmuted explicitly before being granted administrative rights.
    check(old == 0L || old == Admin)
    if (admin) {
        // Delegation must not make the recipient able to delegate further.
        val stateThreshold = level("state_default", Admin)
        check((get("events")?.jsonObject?.level(PowerType, stateThreshold) ?: stateThreshold) > Admin)
    }
    if ((old == Admin) == admin) return this
    val next = if (admin) users + (target.full to JsonPrimitive(Admin)) else users - target.full
    return JsonObject(this + ("users" to JsonObject(next)))
}

private fun JsonObject.checkedMessageGates(): JsonObject {
    check(level("users_default", 0) == 0L && level("events_default", 0) == 0L)
    val events = get("events")?.jsonObject ?: JsonObject(emptyMap())
    val before = events.level(CipherType, 0)
    // Respect custom moderation rules. Never lower a pre-existing higher or asymmetric gate.
    check((before == 0L || before == Admin) && events.level(TextType, 0) == before)
    return events
}

internal fun JsonObject.withGroupMemberMute(owner: UserId, target: UserId, muted: Boolean): JsonObject {
    val users = memberLevels(owner, target)
    checkedMessageGates()
    val old = users.level(target.full, 0)
    check(old == 0L || old == Muted)
    if ((old == Muted) == muted) return this
    // Only edit this user's override. A subsequent all-members unmute must keep it intact.
    val next = if (muted) users + (target.full to JsonPrimitive(Muted)) else users - target.full
    return JsonObject(this + ("users" to JsonObject(next)))
}

internal fun JsonObject.withGroupMute(muted: Boolean): JsonObject {
    val events = checkedMessageGates()
    if ((events.level(CipherType, 0) == Admin) == muted) return this
    val after = events.toMutableMap()
    for (type in listOf(CipherType, TextType)) {
        if (muted) after[type] = JsonPrimitive(Admin) else after.remove(type)
    }
    return JsonObject(this + ("events" to JsonObject(after)))
}

internal suspend fun MatrixClient.setGroupAdmin(roomId: String, userId: String, admin: Boolean) {
    require(UserId.isValid(userId))
    val target = UserId(userId)
    require(target != this.userId && target.domain == this.userId.domain && target.localpart != "conduit")
    updateGroupLevels(RoomId(roomId), target) { it.withGroupAdministrator(this.userId, target, admin) }
}

internal suspend fun MatrixClient.setGroupMembersMuted(roomId: String, muted: Boolean) {
    updateGroupLevels(RoomId(roomId), null) { it.withGroupMute(muted) }
}

// This is a policy for Rinlo clients. The homeserver enforces permission to change
// the power-level event but cannot distinguish a document from any other Megolm message.
internal fun JsonObject.withGroupFileUploads(allowed: Boolean): JsonObject {
    val events = get("events")?.jsonObject ?: JsonObject(emptyMap())
    check(events.level(PowerType, level("state_default", Admin)) > Admin)
    val before = events.level(FileGate, 0)
    check(before == 0L || before == Admin)
    if ((before == 0L) == allowed) return this
    val after = if (allowed) events - FileGate else events + (FileGate to JsonPrimitive(Admin))
    return JsonObject(this + ("events" to JsonObject(after)))
}

internal fun JsonObject.groupFileAccess(owner: Boolean, self: UserId): GroupFileAccess {
    val events = get("events")?.jsonObject ?: JsonObject(emptyMap())
    val gate = events.level(FileGate, 0)
    val power = get("users")?.jsonObject?.level(self.full, level("users_default", 0)) ?: level("users_default", 0)
    val minimum = maxOf(gate, events.level(CipherType, level("events_default", 0)),
        events.level(TextType, level("events_default", 0)))
    return GroupFileAccess(
        membersAllowed = gate <= 0,
        mayUpload = owner || power >= minimum,
        mayEdit = owner && (gate == 0L || gate == Admin) && events.level(PowerType, level("state_default", Admin)) > Admin,
    )
}

internal suspend fun MatrixClient.groupFileAccess(id: RoomId): GroupFileAccess {
    check(syncState.value == SyncState.RUNNING)
    val access = MatrixGroups(this).requireJoined(id)
    val current = checkNotNull(room.getState(id, PowerLevelsEventContent::class).first())
    val version = checkNotNull(current.id)
    check(current.content == access.levels && current.unsigned?.redactedBecause == null)
    val path = "/_matrix/client/v3/rooms/${id.full.encodeURLPathPart()}/state/$PowerType"
    val actual = readLevels(id, path, version.full)
    check(room.getState(id, PowerLevelsEventContent::class).first()?.id == version)
    return actual.groupFileAccess(access.ownerId == userId, userId)
}

internal suspend fun MatrixClient.setGroupFileUploads(roomId: String, allowed: Boolean) {
    updateGroupLevels(RoomId(roomId), null) { it.withGroupFileUploads(allowed) }
}

internal suspend fun MatrixClient.setGroupMemberMuted(roomId: String, userId: String, muted: Boolean) {
    require(RoomId.isValid(roomId) && UserId.isValid(userId))
    val target = UserId(userId)
    require(target != this.userId && target.domain == this.userId.domain && target.localpart != "conduit")
    updateGroupLevels(RoomId(roomId), target) { it.withGroupMemberMute(this.userId, target, muted) }
}

internal fun StateEvent<*>.confirmsGroupJoin(room: RoomId, member: UserId, expected: EventId): Boolean =
    roomId == room && stateKey == member.full && sender == member && id == expected &&
        unsigned?.redactedBecause == null && (content as? MemberEventContent)?.membership == Membership.JOIN

private suspend fun MatrixClient.confirmJoinedMember(roomId: RoomId, member: UserId): EventId {
    val known = user.getById(roomId, member).first()?.event
    check(known is StateEvent<*> && known.confirmsGroupJoin(roomId, member, known.id))
    val latest = api.room.getStateEvent<MemberEventContent>(roomId, member.full).getOrThrow()
    check(latest is StateEvent<*> && latest.confirmsGroupJoin(roomId, member, known.id))
    return known.id
}

private suspend fun MatrixClient.readLevels(roomId: RoomId, path: String, expected: String): JsonObject {
    val event = api.baseClient.baseClient.prepareGet("$path?format=event") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 5_000L }
    }.execute {
        it.requireGatewayJson()
        it.body<JsonObject>()
    }
    check(event["room_id"] == JsonPrimitive(roomId.full) && event["type"] == JsonPrimitive(PowerType) &&
        event["event_id"] == JsonPrimitive(expected) && event["state_key"] == JsonPrimitive("") &&
        event["unsigned"]?.takeUnless { it === JsonNull }?.jsonObject?.containsKey("redacted_because") != true)
    return event.getValue("content").jsonObject
}

private suspend fun MatrixClient.updateGroupLevels(
    id: RoomId, target: UserId?, change: (JsonObject) -> JsonObject,
) {
    check(withTimeoutOrNull(18_000L) {
        powerEdits.withLock {
            check(syncState.value == SyncState.RUNNING)
            val access = MatrixGroups(this@updateGroupLevels).requireJoined(id)
            check(access.ownerId == userId && access.inviter == null && access.levels != null)
            val cached = checkNotNull(room.getState(id, PowerLevelsEventContent::class).first())
            val version = checkNotNull(cached.id)
            check(cached.unsigned?.redactedBecause == null && cached.content == access.levels)
            val ownerJoin = confirmJoinedMember(id, userId)
            val targetJoin = target?.let { confirmJoinedMember(id, it) }
            val path = "/_matrix/client/v3/rooms/${id.full.encodeURLPathPart()}/state/$PowerType"
            val before = readLevels(id, path, version.full)
            val updated = change(before)
            // A leave/rejoin while fetching the full power event invalidates the selection.
            check(syncState.value == SyncState.RUNNING)
            check(user.getById(id, userId).first()?.event?.id == ownerJoin)
            if (target != null) check(user.getById(id, target).first()?.event?.id == targetJoin)
            check(room.getState(id, PowerLevelsEventContent::class).first()?.id == version)
            if (updated != before) {
                val receipt = api.baseClient.baseClient.preparePut(path) {
                    attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
                    accept(ContentType.Application.Json)
                    contentType(ContentType.Application.Json)
                    retry { maxRetries = 0 }
                    timeout { requestTimeoutMillis = 7_000L }
                    setBody(updated.toString())
                }.execute {
                    it.requireGatewayJson()
                    it.body<JsonObject>()
                }
                val committed = receipt.getValue("event_id").jsonPrimitive.content
                check(EventId.isValid(committed) && committed != version.full)
                check(readLevels(id, path, committed) == updated)
            }
            true
        }
    } == true)
}

internal suspend fun MatrixClient.changeGroupOwner(raw: String, change: GroupOwnerChange) {
    require(RoomId.isValid(raw))
    val id = RoomId(raw)
    val target = when (change) {
        GroupOwnerChange.Disband -> null
        is GroupOwnerChange.Transfer -> UserId(change.target).also {
            require(it != userId && it.domain == userId.domain && it.localpart != "conduit")
        }
    }
    check(withTimeoutOrNull(25_000L) {
        powerEdits.withLock {
            check(syncState.value == SyncState.RUNNING)
            val access = MatrixGroups(this@changeGroupOwner).requireJoined(id)
            check(access.ownerId == userId && access.levels != null)
            if (target != null) check(access.power(target) in setOf(0L, Admin))
            val cached = checkNotNull(room.getState(id, PowerLevelsEventContent::class).first())
            check(cached.unsigned?.redactedBecause == null && cached.content == access.levels)
            val version = checkNotNull(cached.id)
            val ownJoin = confirmJoinedMember(id, userId)
            val targetJoin = target?.let { confirmJoinedMember(id, it) }
            check(syncState.value == SyncState.RUNNING && room.getState(id, PowerLevelsEventContent::class).first()?.id == version)
            val action = if (target == null) "disband" else "transfer"
            val result = api.baseClient.groupPost("set", buildJsonObject {
                put("roomId", raw)
                put("lifecycle", action)
                put("previous", version.full)
                put("ownerJoin", ownJoin.full)
                if (target != null) {
                    put("target", target.full)
                    put("targetJoin", checkNotNull(targetJoin).full)
                }
            })
            val updated = result.getValue("eventId").jsonPrimitive.content
            check(result["lifecycle"] == JsonPrimitive(action) && EventId.isValid(updated) && updated != version.full)
            true
        }
    } == true)
}
