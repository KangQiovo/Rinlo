package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.UserId
import io.github.kangqiovo.rinlo.chat.*
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

private val groupDigits = Regex("[1-9][0-9]{7}")
private const val MaxCoverLength = 2 * 1024 * 1024

private fun String.checkedBanner() = also {
    check(it.length in 4..MaxCoverLength && it.length % 4 == 0)
}

private fun JsonObject.banner() = get("banner")?.takeUnless { it is JsonNull }?.stringValue()?.checkedBanner()

private val requestId = Regex("[0-9a-f]{32}")

private fun JsonElement.stringValue() = jsonPrimitive.also { check(it.isString) }.content
private fun JsonObject.field(key: String) = getValue(key).stringValue()
private fun String.checkedRoom() = also {
    check(it.startsWith("!") && it.length in 2..255 && it.none { c -> c.isWhitespace() || c.isISOControl() })
}

internal fun JsonObject.groupInfo(owner: UserId): GroupNumberInfo {
    val seen = mutableSetOf<String>()
    val ids = mutableSetOf<String>()
    val applicants = getValue("requests").jsonArray.map { row ->
        val item = row.jsonObject
        val user = item.field("userId")
        check(UserId.isValid(user) && UserId(user).domain == owner.domain && user != owner.full && seen.add(user))
        GroupJoinRequest(item.field("id").also { check(it.matches(requestId) && ids.add(it)) }, user, item.field("name"))
    }
    val visible = getValue("searchable").jsonPrimitive.also { check(!it.isString) }.boolean
    check(visible || applicants.isEmpty())
    return GroupNumberInfo(field("number").also { check(it.matches(groupDigits)) }, visible, applicants,
        field("description"), getValue("createdAt").jsonPrimitive.long.also { check(it >= 0) }, banner())
}

internal fun JsonObject.groupResult(number: String): GroupSearchResult {
    check(number.matches(groupDigits) && number == field("number"))
    val status = GroupSearchStatus.valueOf(field("status").uppercase())
    val room = get("roomId")?.takeUnless { it is JsonNull }?.stringValue()?.checkedRoom()
    check((status == GroupSearchStatus.JOINED || status == GroupSearchStatus.INVITED) == (room != null))
    return GroupSearchResult(number, field("name"), status, room, field("description"), banner())
}

private fun failure(status: HttpStatusCode) = GroupDirectoryException(when (status) {
    HttpStatusCode.NotFound -> GroupDirectoryError.NOT_FOUND
    HttpStatusCode.TooManyRequests -> GroupDirectoryError.LIMITED
    HttpStatusCode.Forbidden -> GroupDirectoryError.FORBIDDEN
    else -> GroupDirectoryError.FAILED
})

internal suspend fun MatrixClientServerApiBaseClient.groupPost(op: String, data: JsonObject): JsonObject = try {
    baseClient.preparePost("/_rinlo/client/v1/groups/$op") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 12_000 }
        setBody(data.toString())
    }.execute { response ->
        if (response.status != HttpStatusCode.OK) throw failure(response.status)
        response.requireGatewayJson()
        response.body<JsonObject>()
    }
} catch (error: MatrixServerException) {
    throw failure(error.statusCode)
}

internal class GroupDirectoryGateway(
    private val send: suspend (String, JsonObject) -> Pair<UserId, JsonObject>,
) : GroupDirectory {
    private suspend fun <T : Any> bounded(action: suspend () -> T): T = try {
        withTimeoutOrNull(15_000) { action() } ?: throw GroupDirectoryException(GroupDirectoryError.FAILED)
    } catch (e: CancellationException) {
        throw e
    } catch (e: GroupDirectoryException) {
        throw e
    } catch (_: Exception) {
        throw GroupDirectoryException(GroupDirectoryError.FAILED)
    }

    private suspend fun manage(op: String, room: String, args: JsonObjectBuilder.() -> Unit = {}) = bounded {
        val (owner, data) = send(op, buildJsonObject { put("roomId", room.checkedRoom()); args() })
        data.groupInfo(owner)
    }

    override suspend fun info(roomId: String) = manage("info", roomId)

    override suspend fun review(roomId: String) = manage("info", roomId) { put("review", true) }

    override suspend fun setBanner(roomId: String, banner: String?) = manage("set", roomId) {
        put("banner", banner?.let { JsonPrimitive(it.checkedBanner()) } ?: JsonNull)
    }

    override suspend fun setSearchable(roomId: String, searchable: Boolean) =
        manage("set", roomId) { put("searchable", searchable) }

    override suspend fun setDescription(roomId: String, description: String) =
        manage("set", roomId) { put("description", description) }

    override suspend fun decide(roomId: String, id: String, approve: Boolean) = manage("decide", roomId) {
        check(id.matches(requestId))
        put("id", id)
        put("approve", approve)
    }

    override suspend fun inbox(): Set<String> = inbox(emptySet())

    override suspend fun inbox(adminRooms: Set<String>): Set<String> = inboxSnapshot(adminRooms).rooms

    override suspend fun inboxSnapshot(adminRooms: Set<String>): GroupInboxSnapshot {
        // Each response also includes the owner's own groups. No request lists or
        // account data are exposed by this operation. Never truncate a long roster.
        val pending = mutableSetOf<String>()
        val revisions = mutableMapOf<String, String>()
        for (batch in adminRooms.chunked(16).ifEmpty { listOf(emptyList()) }) {
            bounded {
                val response = send("inbox", buildJsonObject {
                    if (batch.isNotEmpty()) put("rooms", JsonArray(batch.map { JsonPrimitive(it.checkedRoom()) }))
                }).second
                val rooms = response.getValue("rooms").jsonArray.map { it.stringValue().checkedRoom() }.toSet()
                response["revisions"]?.jsonObject?.let { versions ->
                    check(versions.keys == rooms)
                    for ((room, value) in versions) {
                        revisions[room] = value.stringValue().also { check(it.matches(requestId)) }
                    }
                }
                pending.addAll(rooms)
            }
        }
        return GroupInboxSnapshot(pending, revisions)
    }

    private suspend fun search(op: String, number: String) = bounded {
        check(number.matches(groupDigits))
        send(op, buildJsonObject { put("number", number) }).second.groupResult(number)
    }

    override suspend fun lookup(number: String) = search("lookup", number)
    override suspend fun apply(number: String) = search("apply", number)
}
