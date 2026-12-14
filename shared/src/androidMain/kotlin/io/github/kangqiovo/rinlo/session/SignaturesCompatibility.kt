package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.clientserverapi.model.key.AddSignatures
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.keys.Key.Ed25519Key
import de.connect2x.trixnity.core.model.keys.SignedCrossSigningKeys
import de.connect2x.trixnity.core.model.keys.SignedDeviceKeys
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement

/** Trixnity 5.10.1 requires failures; Continuwuity 26.11.1 serializes an all-success result as {}. */
internal suspend fun MatrixClientServerApiBaseClient.uploadSignaturesCompatible(
    devices: Set<SignedDeviceKeys>, crossSigning: Set<SignedCrossSigningKeys>,
): Result<AddSignatures.Response> = try {
    // Retain the native SDK's signed objects and serializers; never reconstruct or sign their contents.
    val objects = mutableMapOf<UserId, MutableMap<String, JsonElement>>()
    fun add(user: UserId, id: String, value: JsonElement) {
        check(objects.getOrPut(user) { mutableMapOf() }.put(id, value) == null)
    }
    for (device in devices) add(device.signed.userId, device.signed.deviceId, json.encodeToJsonElement(device))
    for (cross in crossSigning) {
        val key = cross.signed.keys.filterIsInstance<Ed25519Key>().single()
        add(cross.signed.userId, key.value.value, json.encodeToJsonElement(cross))
    }
    val payload = JsonObject(objects.entries.associate { it.key.full to JsonObject(it.value) })
    val result = baseClient.preparePost("/_matrix/client/v3/keys/signatures/upload") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        retry { maxRetries = 0 }
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        setBody(payload.toString())
    }.execute {
        it.requireGatewayJson()
        decodeSignatureReceipt(json, it.body<JsonObject>())
    }
    Result.success(result)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}

internal fun decodeSignatureReceipt(json: Json, payload: JsonObject): AddSignatures.Response {
    if (payload.isEmpty()) return AddSignatures.Response(emptyMap())
    require(payload["failures"] is JsonObject)
    return json.decodeFromJsonElement(AddSignatures.Response.serializer(), payload)
}
