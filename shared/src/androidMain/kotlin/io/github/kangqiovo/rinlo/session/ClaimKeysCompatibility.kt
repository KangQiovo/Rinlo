package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.clientserverapi.model.key.ClaimKeys
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.keys.KeyAlgorithm
import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Trixnity 5.10.1 requires the optional `failures` field in a key-claim response.
 * A successful Continuwuity response omits it when empty. Keep the SDK transport,
 * serializers and key verification while supplying that one protocol default.
 */
internal suspend fun MatrixClientServerApiBaseClient.claimKeysCompatible(
    oneTimeKeys: Map<UserId, Map<String, KeyAlgorithm>>,
    timeout: Long?,
): Result<ClaimKeys.Response> = try {
    val request = ClaimKeys.Request(oneTimeKeys, timeout)
    val claimed = baseClient.preparePost("/_matrix/client/v3/keys/claim") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        setBody(json.encodeToString(ClaimKeys.Request.serializer(), request))
    }.execute { response ->
        check(response.status == HttpStatusCode.OK)
        check(response.contentType()?.withoutParameters() == ContentType.Application.Json)
        decodeKeyClaim(json, response.body<JsonObject>())
    }
    Result.success(claimed)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}

internal fun decodeKeyClaim(json: Json, payload: JsonObject): ClaimKeys.Response {
    require(payload["one_time_keys"] is JsonObject) { "Invalid Matrix key claim response" }
    val normalized = if ("failures" in payload) payload
    else JsonObject(payload + ("failures" to JsonObject(emptyMap())))
    return json.decodeFromJsonElement(ClaimKeys.Response.serializer(), normalized)
}
