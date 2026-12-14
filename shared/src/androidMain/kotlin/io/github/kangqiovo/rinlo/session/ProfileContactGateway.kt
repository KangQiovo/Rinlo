package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.UserId
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal suspend fun MatrixClientServerApiBaseClient.resolveVerifiedContact(email: String, ownId: UserId): String =
    try {
        val result = baseClient.preparePost("/_rinlo/client/v1/contacts/resolve") {
            attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
            accept(ContentType.Application.Json)
            contentType(ContentType.Application.Json)
            retry { maxRetries = 0 }
            timeout { requestTimeoutMillis = 20_000 }
            setBody(buildJsonObject { put("identifier", email) }.toString())
        }.execute { response ->
            response.requireGatewayJson()
            response.body<JsonObject>()
        }
        val value = result.getValue("userId")
        check(value is JsonPrimitive && value.isString && UserId.isValid(value.content))
        val peer = UserId(value.content)
        check(peer.domain == ownId.domain)
        peer.full
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: DirectChatFailure) {
        throw failure
    } catch (failure: MatrixServerException) {
        val reason = when (failure.statusCode) {
            HttpStatusCode.BadRequest -> DirectChatFailureReason.INVALID_CONTACT
            HttpStatusCode.NotFound -> DirectChatFailureReason.CONTACT_NOT_FOUND
            HttpStatusCode.TooManyRequests -> DirectChatFailureReason.CONTACT_LOOKUP_RATE_LIMITED
            else -> DirectChatFailureReason.OPERATION_FAILED
        }
        throw DirectChatFailure(reason)
    } catch (_: Exception) {
        throw DirectChatFailure(DirectChatFailureReason.OPERATION_FAILED)
    }

internal suspend fun MatrixClientServerApiBaseClient.matchesVerifiedLoginEmail(email: String, ownId: UserId): Boolean {
    val normalized = normalizeLoginIdentifier(email)?.takeIf { '@' in it } ?: return false
    return try {
        resolveVerifiedContact(normalized, ownId) == ownId.full
    } catch (failure: DirectChatFailure) {
        when (failure.reason) {
            DirectChatFailureReason.INVALID_CONTACT, DirectChatFailureReason.CONTACT_NOT_FOUND -> false
            DirectChatFailureReason.CONTACT_LOOKUP_RATE_LIMITED ->
                throw MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, SessionFailureReason.RATE_LIMITED)
            else -> throw failure
        }
    }
}

internal suspend fun MatrixClientServerApiBaseClient.readVerifiedEmailStatus(): VerifiedEmailStatus =
    withEmailVerificationErrors {
        baseClient.prepareGet("$emailClientPath/status") {
            attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
            accept(ContentType.Application.Json)
            retry { maxRetries = 0 }
            timeout { requestTimeoutMillis = 20_000 }
        }.execute { response ->
            response.requireGatewayJson()
            val json = response.body<JsonObject>()
            VerifiedEmailStatus(json.requiredBoolean("emailBound"), json.requiredBoolean("verificationAvailable"))
        }
    }

internal suspend fun MatrixClientServerApiBaseClient.bindVerifiedEmail(challengeId: String, code: CharArray) =
    withEmailVerificationErrors {
        val json = emailRequest("bind", requireAuth = true, emailCodePayload(challengeId, code))
        check(json.requiredBoolean("emailBound"))
    }

private fun JsonObject.requiredBoolean(key: String): Boolean {
    val value = getValue(key)
    check(value is JsonPrimitive && !value.isString)
    return value.boolean
}

internal suspend fun MatrixClientServerApiBaseClient.emailSearchSetting(enabled: Boolean?): Boolean =
    baseClient.preparePost("/_rinlo/client/v1/contacts/discovery") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 10_000 }
        setBody(buildJsonObject { if (enabled != null) put("emailSearch", enabled) }.toString())
    }.execute { response ->
        response.requireGatewayJson()
        val actual = response.body<JsonObject>().requiredBoolean("emailSearch")
        check(enabled == null || actual == enabled)
        actual
    }
