package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

private const val devicesPath = "/_rinlo/client/v1/devices"

// The HTTP timeout alone cannot bound a queued mutex acquisition or a stalled SDK response.
// A null payload is legitimate for approval polls. Never retry an ambiguous write here.
internal suspend fun <T> deviceExchange(timeoutMillis: Long, request: suspend () -> T): T = try {
    withTimeout(timeoutMillis) { request() }
} catch (cancelled: CancellationException) {
    // Account retirement, leaving the page and explicit caller cancellation must propagate.
    currentCoroutineContext().ensureActive()
    val reason = if (cancelled is TimeoutCancellationException) SessionFailureReason.DEVICE_TIMEOUT
        else SessionFailureReason.OPERATION_FAILED
    throw MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, reason)
}

internal suspend fun MatrixClientServerApiBaseClient.listDevices(): List<SessionDevice> =
    baseClient.prepareGet(devicesPath) {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 20_000 }
    }.execute { response ->
        response.requireGatewayJson()
        val items = response.body<JsonObject>().getValue("devices") as JsonArray
        items.map { item ->
            val device = item.jsonObject
            val current = device.getValue("current").jsonPrimitive
            check(!current.isString)
            SessionDevice(
                id = checkNotNull(device.optionalString("id")).also { check(it.isNotBlank()) },
                name = device.optionalString("name"),
                userAgent = device.optionalString("userAgent"),
                client = device.optionalString("client"),
                clientVersion = validatedClientVersion((device["clientVersion"] as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content),
                clientChannel = (device["clientChannel"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?.takeIf { it == "release" || it == "debug" || it == "beta" },
                loggedInAt = device.optionalTimestamp("loggedInAt"),
                lastActiveAt = device.optionalTimestamp("lastActiveAt"),
                loginIp = device.optionalString("loginIp"),
                current = current.boolean,
                webSession = (device["webSession"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
                modelName = device.optionalString("modelName"),
                loginRegion = (device["loginRegion"] as? JsonObject)?.let { region ->
                    SessionLoginRegion(region.optionalString("country"), region.optionalString("province"), region.optionalString("city"))
                },
                loginIsp = device.optionalString("loginIsp"),
                loginVpn = device.loginVpnReport(),
                loginSuspectedVpn = (device["loginSuspectedVpn"] as? JsonPrimitive)?.let {
                    !it.isString && it.booleanOrNull == true
                } ?: false,
                firstRecordedDevice = device["firstRecordedDevice"]?.jsonPrimitive?.let {
                    check(!it.isString)
                    it.boolean
                } ?: false,
            )
        }
    }

internal fun JsonObject.loginVpnReport(): Boolean? =
    (get("loginVpn") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

private fun JsonObject.optionalString(key: String): String? =
    get(key)?.takeUnless { it === JsonNull }?.let {
        check(it is JsonPrimitive && it.isString)
        it.content
    }

private fun JsonObject.optionalTimestamp(key: String): Long? =
    get(key)?.takeUnless { it === JsonNull }?.jsonPrimitive?.let {
        check(!it.isString)
        it.long
    }

internal suspend fun MatrixClientServerApiBaseClient.revokeLoginDevice(deviceId: String, password: CharArray): Boolean {
    require(deviceId.isNotBlank())
    return acknowledgeDeviceAction("revoke", "revoked", password, deviceId)
}

internal suspend fun MatrixClientServerApiBaseClient.confirmDevicePassword(password: CharArray): Boolean =
    acknowledgeDeviceAction("confirm", "confirmed", password)

internal suspend fun MatrixClientServerApiBaseClient.claimTrustSetup(password: CharArray): Boolean =
    acknowledgeDeviceAction("trust/bootstrap", "claimed", password)

private suspend fun MatrixClientServerApiBaseClient.acknowledgeDeviceAction(
    path: String, resultField: String, password: CharArray, deviceId: String? = null,
): Boolean {
    if (password.isEmpty()) throw MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, SessionFailureReason.CREDENTIALS_REJECTED)
    return baseClient.preparePost("$devicesPath/$path") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 30_000 }
        setBody(buildJsonObject {
            if (deviceId != null) put("deviceId", deviceId)
            put("password", String(password))
        }.toString())
    }.execute { response ->
        response.requireGatewayJson()
        val acknowledged = response.body<JsonObject>().getValue(resultField).jsonPrimitive
        check(!acknowledged.isString && acknowledged.boolean)
        true
    }
}
