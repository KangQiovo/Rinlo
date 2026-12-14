package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePut
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val nicknamePath = "/_rinlo/client/v1/nickname"

internal suspend fun MatrixClientServerApiBaseClient.readNickname(): String? =
    baseClient.prepareGet(nicknamePath) {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        timeout { requestTimeoutMillis = 20_000 }
    }.execute { it.readProfileValue() }

internal suspend fun MatrixClientServerApiBaseClient.writeNickname(nickname: String): String {
    if (!isValidNewNickname(nickname)) {
        throw MatrixSessionFailure(SessionStage.NICKNAME_PROFILE, SessionFailureReason.INVALID_NICKNAME)
    }
    return baseClient.preparePut(nicknamePath) {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        timeout { requestTimeoutMillis = 20_000 }
        setBody(buildJsonObject { put("nickname", nickname) }.toString())
    }.execute { checkNotNull(it.readProfileValue()) }
}

private suspend fun HttpResponse.readProfileValue(): String? {
    requireGatewayJson()
    val value = body<JsonObject>().getValue("nickname")
    if (value === JsonNull) return null
    check(value is JsonPrimitive && value.isString && value.content.isNotBlank())
    return value.content
}
