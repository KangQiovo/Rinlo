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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

private const val PushPath = "/_rinlo/client/v1/push"
private val PushRoute = Regex("[A-Za-z0-9_-]{43}")
private val PushGeneration = Regex("[A-Za-z0-9_-]{32}")
private val FirebaseToken = Regex("[A-Za-z0-9:_-]{16,1024}")

data class ManagedPushBinding(val pushKey: String, val generation: String, val expiresAtMillis: Long) {
    init {
        require(PushRoute.matches(pushKey) && PushGeneration.matches(generation) && expiresAtMillis > 0)
    }
    override fun toString() = "ManagedPushBinding(redacted)"
}

internal suspend fun MatrixClientServerApiBaseClient.managedPushBinding(): ManagedPushBinding? =
    baseClient.prepareGet("$PushPath/binding") { pushBindingRequest() }.execute {
        it.requireGatewayJson()
        it.body<JsonObject>().binding()
    }

internal suspend fun MatrixClientServerApiBaseClient.bindManagedPush(
    providerToken: CharArray, matrix: Boolean, moments: Boolean, previousGeneration: String?, packageName: String,
): ManagedPushBinding {
    require(matrix || moments)
    require(packageName == "io.github.kangqiovo.rinlo.source" || packageName == "io.github.kangqiovo.rinlo.source.debug")
    val token = providerToken.concatToString()
    require(FirebaseToken.matches(token))
    require(previousGeneration == null || PushGeneration.matches(previousGeneration))
    val reply = changePushBinding("bind", buildJsonObject {
        put("token", token)
        put("packageName", packageName)
        put("matrix", matrix)
        put("moments", moments)
        if (previousGeneration != null) put("expectedGeneration", previousGeneration)
    })
    return checkNotNull(reply.binding())
}

internal suspend fun MatrixClientServerApiBaseClient.revokeManagedPush(generation: String): Boolean {
    require(PushGeneration.matches(generation))
    val reply = changePushBinding("revoke", buildJsonObject { put("expectedGeneration", generation) })
    check(reply.keys == setOf("revoked"))
    return reply.boolean("revoked")
}

private suspend fun MatrixClientServerApiBaseClient.changePushBinding(action: String, data: JsonObject): JsonObject =
    baseClient.preparePost("$PushPath/$action") {
        pushBindingRequest()
        contentType(ContentType.Application.Json)
        setBody(data.toString())
    }.execute {
        it.requireGatewayJson()
        it.body<JsonObject>()
    }

private fun HttpRequestBuilder.pushBindingRequest() {
    attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
    accept(ContentType.Application.Json)
    retry { maxRetries = 0 }
    timeout { requestTimeoutMillis = 8_000 }
}

private fun JsonObject.binding(): ManagedPushBinding? {
    if (!boolean("bound")) {
        check(keys == setOf("bound"))
        return null
    }
    check(keys == setOf("bound", "pushKey", "binding", "expiresAt"))
    val pushKey = getValue("pushKey") as JsonPrimitive
    val generation = getValue("binding") as JsonPrimitive
    val expires = getValue("expiresAt") as JsonPrimitive
    check(pushKey.isString && generation.isString && !expires.isString)
    return ManagedPushBinding(pushKey.content, generation.content, expires.long)
}

private fun JsonObject.boolean(field: String): Boolean {
    val value = getValue(field) as JsonPrimitive
    check(!value.isString)
    return value.boolean
}
