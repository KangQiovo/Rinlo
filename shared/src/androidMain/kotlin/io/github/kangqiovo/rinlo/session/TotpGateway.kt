package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val totpPath = "/_rinlo/client/v1/totp"

private fun HttpRequestBuilder.totpRequest() {
    attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
    accept(ContentType.Application.Json)
    retry { maxRetries = 0 }
    timeout { requestTimeoutMillis = 30_000 }
}

private fun JsonObject.enabled(): Boolean = getValue("enabled").jsonPrimitive.let {
    check(!it.isString)
    it.boolean
}

internal suspend fun MatrixClientServerApiBaseClient.readTotpEnabled(): Boolean =
    baseClient.prepareGet("$totpPath/status") { totpRequest() }.execute {
        it.requireGatewayJson()
        it.body<JsonObject>().enabled()
    }

private suspend fun MatrixClientServerApiBaseClient.updateTotp(path: String, data: JsonObject): JsonObject =
    baseClient.preparePost("$totpPath/$path") {
        totpRequest()
        contentType(ContentType.Application.Json)
        setBody(data.toString())
    }.execute {
        it.requireGatewayJson()
        it.body<JsonObject>()
    }

internal suspend fun MatrixClientServerApiBaseClient.beginTotpEnrollment(password: CharArray): CharArray {
    if (password.isEmpty()) throw MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, SessionFailureReason.CREDENTIALS_REJECTED)
    val response = updateTotp("begin", buildJsonObject { put("password", String(password)) })
    val secret = response.getValue("secret").jsonPrimitive
    check(secret.isString && secret.content.matches(Regex("[A-Z2-7]{32}")))
    return secret.content.toCharArray()
}

internal suspend fun MatrixClientServerApiBaseClient.enableTotpEnrollment(code: CharArray): List<CharArray> {
    if (code.size != 6 || code.any { it !in '0'..'9' })
        throw MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, SessionFailureReason.TOTP_INVALID)
    val response = updateTotp("enable", buildJsonObject { put("code", String(code)) })
    check(response.enabled())
    val codes = (response.getValue("recoveryCodes") as JsonArray).map {
        val item = it.jsonPrimitive
        check(item.isString && item.content.matches(Regex("[A-Z2-7]{4}(-[A-Z2-7]{4}){5}")))
        item.content
    }
    check(codes.isNotEmpty() && codes.distinct().size == codes.size)
    return codes.map(String::toCharArray)
}

internal suspend fun MatrixClientServerApiBaseClient.disableTotpEnrollment(password: CharArray, code: CharArray) {
    if (password.isEmpty()) throw MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, SessionFailureReason.CREDENTIALS_REJECTED)
    if (code.size !in 1..64) throw MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, SessionFailureReason.TOTP_INVALID)
    val response = updateTotp("disable", buildJsonObject {
        put("password", String(password))
        put("code", String(code))
    })
    check(!response.enabled())
}
