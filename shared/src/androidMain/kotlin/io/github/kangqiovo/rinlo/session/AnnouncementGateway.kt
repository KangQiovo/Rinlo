package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.http.ContentType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

private val announcementIdentifier = Regex("[0-9]{1,19}")

internal suspend fun MatrixClientServerApiBaseClient.activeAnnouncementPage(cursor: String?): ManagedAnnouncementPage {
    require(cursor == null || cursor.matches(announcementIdentifier))
    return baseClient.prepareGet("/_rinlo/client/v1/announcements") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        timeout { requestTimeoutMillis = 5_000 }
        retry { maxRetries = 0 }
        if (cursor != null) parameter("cursor", cursor)
    }.execute { response ->
        response.requireGatewayJson()
        val payload = response.body<JsonObject>()
        val rows = payload.getValue("items") as JsonArray
        val nextCursor = payload["nextCursor"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
        check(nextCursor == null || nextCursor.matches(announcementIdentifier))
        val serverTime = payload.positiveLong("serverTime")
        val nextStartAt = (payload["nextStartAt"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?.takeIf { cursor == null && it > serverTime }
        ManagedAnnouncementPage(
            items = rows.map { row ->
                val item = row.jsonObject
                ManagedAnnouncement(
                    id = item.getValue("id").jsonPrimitive.content.also { check(it.matches(announcementIdentifier)) },
                    revision = item.positiveLong("revision"),
                    title = item.getValue("title").jsonPrimitive.content,
                    markdown = item.getValue("markdown").jsonPrimitive.content,
                    startAt = item.positiveLong("startAt"),
                    endAt = item.positiveLong("endAt"),
                    closeAfter = item["closeAfter"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content?.toLong(),
                ).also { announcement ->
                    check(announcement.endAt > announcement.startAt)
                    check(announcement.closeAfter == null || announcement.closeAfter in announcement.startAt..announcement.endAt)
                }
            },
            nextCursor = nextCursor,
            serverTime = serverTime,
            nextStartAt = nextStartAt,
        )
    }
}

private fun JsonObject.positiveLong(key: String): Long = getValue(key).jsonPrimitive.content.toLong().also { check(it > 0) }
