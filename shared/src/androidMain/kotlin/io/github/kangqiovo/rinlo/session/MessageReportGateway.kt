package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import io.github.kangqiovo.rinlo.chat.ReportCategory
import io.github.kangqiovo.rinlo.chat.ReportOutcome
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal suspend fun MatrixClientServerApiBaseClient.reportEncryptedEvent(
    roomId: RoomId, eventId: EventId, category: ReportCategory,
): ReportOutcome = try {
    baseClient.preparePost("/_rinlo/client/v1/messages/report") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 15_000 }
        setBody(buildJsonObject {
            put("roomId", roomId.full)
            put("eventId", eventId.full)
            put("reason", category.wire)
        }.toString())
    }.execute { response ->
        response.requireGatewayJson()
        val body = response.body<JsonObject>()
        check(body["accepted"] == JsonPrimitive(true))
        when (body["duplicate"]) {
            JsonPrimitive(true) -> ReportOutcome.DUPLICATE
            JsonPrimitive(false) -> ReportOutcome.ACCEPTED
            else -> ReportOutcome.FAILED
        }
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: MatrixServerException) {
    when (failure.statusCode) {
        HttpStatusCode.Forbidden, HttpStatusCode.NotFound -> ReportOutcome.UNAVAILABLE
        HttpStatusCode.TooManyRequests -> ReportOutcome.RATE_LIMITED
        else -> ReportOutcome.FAILED
    }
} catch (_: Exception) {
    ReportOutcome.FAILED
}
