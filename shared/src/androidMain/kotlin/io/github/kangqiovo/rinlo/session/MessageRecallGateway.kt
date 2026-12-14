package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.github.kangqiovo.rinlo.chat.MessageRecallEntry
import io.github.kangqiovo.rinlo.chat.MessageRecallStatus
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val RECALL_WINDOW_MS = 120_000L

internal fun unavailableRecall(eventId: String) = MessageRecallEntry(eventId, MessageRecallStatus.Unavailable)

internal fun recallCandidate(
    room: RoomId, requested: String, owner: UserId, event: RoomEvent<*>?, clock: MessageRecallClock,
    permittedSender: (UserId) -> Boolean,
): MessageRecallEntry {
    if (event == null || event.roomId != room || event.id.full != requested ||
        !encryptedMessagePreviewEvent(event) || !permittedSender(event.sender)
    ) return unavailableRecall(requested)
    val redaction = event.messageRedaction()
    return when {
        // The gateway may have succeeded before its response was lost. A sender tombstone
        // confirms that specific operation even if its original two minutes have elapsed.
        redaction == MessageRedaction.Sender && event.sender == owner ->
            MessageRecallEntry(requested, MessageRecallStatus.Recalled, event.originTimestamp)
        redaction != null -> unavailableRecall(requested)
        event.sender != owner -> MessageRecallEntry(requested, MessageRecallStatus.OtherSender, event.originTimestamp)
        else -> MessageRecallEntry(requested, MessageRecallStatus.Ready, event.originTimestamp,
            clock.localDeadline(event.originTimestamp) ?: return unavailableRecall(requested))
    }
}

internal suspend fun MessageRecallEntry.submitRecall(clock: MessageRecallClock, send: suspend () -> Unit): MessageRecallEntry {
    if (status != MessageRecallStatus.Ready) return this
    val timestamp = sentAt ?: return unavailableRecall(eventId)
    if (clock.expired(timestamp)) return copy(status = MessageRecallStatus.Expired)
    currentCoroutineContext().ensureActive()
    val outcome = try {
        send()
        MessageRecallStatus.Recalled
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: DirectChatFailure) {
        when (failure.reason) {
            DirectChatFailureReason.RECALL_EXPIRED -> MessageRecallStatus.Expired
            DirectChatFailureReason.RECALL_UNAVAILABLE -> MessageRecallStatus.Unavailable
            else -> MessageRecallStatus.Failed
        }
    }
    return copy(status = outcome)
}

internal suspend fun MatrixClientServerApiBaseClient.requestMessageRecall(roomId: RoomId, eventId: EventId): EventId =
    try {
        baseClient.preparePost("/_rinlo/client/v1/messages/recall") {
            attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
            accept(ContentType.Application.Json)
            contentType(ContentType.Application.Json)
            retry { maxRetries = 0 }
            timeout { requestTimeoutMillis = 20_000 }
            setBody(buildJsonObject { put("roomId", roomId.full); put("eventId", eventId.full) }.toString())
        }.execute { response ->
            response.requireGatewayJson()
            val redaction = response.body<JsonObject>()["eventId"] as? JsonPrimitive
            check(redaction?.isString == true && EventId.isValid(redaction.content) && redaction.content != eventId.full)
            EventId(redaction.content)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: MatrixServerException) {
        val code = (failure.errorResponse as? ErrorResponse.CustomErrorResponse)?.errorCode
        val reason = when (failure.statusCode) {
            HttpStatusCode.Conflict -> if (code == "M_RINLO_RECALL_EXPIRED") DirectChatFailureReason.RECALL_EXPIRED
                else DirectChatFailureReason.RECALL_UNAVAILABLE
            HttpStatusCode.Forbidden, HttpStatusCode.NotFound -> DirectChatFailureReason.RECALL_UNAVAILABLE
            else -> DirectChatFailureReason.OPERATION_FAILED
        }
        throw DirectChatFailure(reason)
    } catch (_: Exception) {
        throw DirectChatFailure(DirectChatFailureReason.OPERATION_FAILED)
    }
