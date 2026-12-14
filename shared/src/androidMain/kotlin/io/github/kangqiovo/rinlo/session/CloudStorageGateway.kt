package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.github.kangqiovo.rinlo.chat.CloudStorageUsage
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

internal suspend fun MatrixClientServerApiBaseClient.readCloudStorageUsage(owner: String): CloudStorageUsage =
    baseClient.preparePost("/_rinlo/client/v1/chat-storage") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        contentType(ContentType.Application.Json)
        accept(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 12_000L }
        // The server resolves the owner from the session. Never accept a client-supplied account.
        setBody("""{"op":"usage"}""")
    }.execute { response ->
        response.requireGatewayJson()
        parseCloudStorageUsage(response.body<JsonObject>(), owner)
    }

internal fun parseCloudStorageUsage(data: JsonObject, owner: String): CloudStorageUsage {
    require(data.keys == setOf("owner", "momentsBytes", "automaticBytes", "manualBytes"))
    require(data["owner"] == JsonPrimitive(owner))
    fun bytes(key: String): Long? {
        val field = data.getValue(key).jsonPrimitive
        if (field === JsonNull) return null
        require(!field.isString)
        return requireNotNull(field.content.toLongOrNull())
    }
    return CloudStorageUsage(bytes("momentsBytes"), bytes("automaticBytes"), bytes("manualBytes"))
}
