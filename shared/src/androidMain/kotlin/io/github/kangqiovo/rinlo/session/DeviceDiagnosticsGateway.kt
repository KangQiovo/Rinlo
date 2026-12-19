package io.github.kangqiovo.rinlo.session

import android.net.InetAddresses
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A short-lived server observation, only valid for the account and device that requested it. */
class NetworkInspection internal constructor(
    val ip: String?,
    val region: String?,
    val carrier: String?,
    val vpn: Boolean,
    val checkedAt: Long,
    val source: String,
    val sampleId: String?,
    internal val owner: SessionIdentity,
    val reported: Boolean = false,
) {
    override fun toString() = "NetworkInspection(redacted)"
}

class NetworkInspectionExpiredException : IllegalStateException("Refresh the network inspection")

internal const val DIAGNOSTICS_PATH = "/_rinlo/client/v1/diagnostics"
private val sampleToken = Regex("[a-zA-Z0-9_-]{32}")

internal suspend fun MatrixClientServerApiBaseClient.readNetworkInspection(owner: SessionIdentity): NetworkInspection {
    val data = diagnosticsExchange()
    fun string(key: String, limit: Int = 128): String? {
        val value = data.getValue(key)
        if (value == JsonNull) return null
        check(value is JsonPrimitive && value.isString)
        return value.content.also { text ->
            check(text.isNotBlank() && text.length <= limit && text.none(Char::isISOControl))
        }
    }
    val ip = string("ip", 64)?.also { check(InetAddresses.isNumericAddress(it)) }
    val sampleId = string("sampleId")?.also { check(ip != null && sampleToken.matches(it)) }
    val time = data.getValue("checkedAt")
    check(time is JsonPrimitive && !time.isString && time.long > 0L)
    val vpn = data.getValue("vpn")
    check(vpn == JsonPrimitive(true) || vpn == JsonPrimitive(false))
    val reported = when (data["reported"]) {
        null, JsonPrimitive(false) -> false
        JsonPrimitive(true) -> true
        else -> error("Invalid report status")
    }
    check(!reported || sampleId == null)
    return NetworkInspection(
        ip, string("region"), string("operator"), vpn == JsonPrimitive(true), time.long,
        checkNotNull(string("source", 32)), sampleId, owner, reported,
    )
}

/** Send a proof of the observation, never the client-supplied IP or the cached carrier name. */
internal suspend fun MatrixClientServerApiBaseClient.reportNetworkInspection(
    owner: SessionIdentity, inspection: NetworkInspection, correct: Boolean, region: String, message: String,
): Boolean {
    if (owner != inspection.owner || inspection.sampleId == null) return false
    require(!correct || inspection.region != null)
    val payload = buildJsonObject {
        put("kind", if (correct) "correct" else "incorrect")
        put("sampleId", inspection.sampleId)
        if (!correct) {
            region.trim().takeIf { it.isNotEmpty() }?.let {
                require(it.codePointCount(0, it.length) <= 64 && it.none(Char::isISOControl))
                put("region", it)
            }
            message.trim().takeIf { it.isNotEmpty() }?.let { put("message", it.validFeedback()) }
        }
    }
    return try {
        diagnosticsExchange(payload)
        true
    } catch (_: NetworkInspectionExpiredException) {
        false
    } catch (failure: MatrixServerException) {
        if (failure.statusCode != HttpStatusCode.Conflict) throw failure
        false
    }
}

/** Short, authenticated test of a fixed service path. No IP, destination or proxy credential. */
class DiagnosticRouteResult internal constructor(val region: String?, val carrier: String?, val active: Boolean) {
    override fun toString() = "DiagnosticRouteResult(redacted)"
}

private val routeId = Regex("[0-9a-f]{32}")
private val networkAddress = Regex("""(?:\d{1,3}\.){3}\d{1,3}|:""")

private suspend fun MatrixClientServerApiBaseClient.routeRequest(id: String, action: String): JsonObject {
    require(routeId.matches(id))
    return diagnosticsExchange(buildJsonObject {
        put("kind", "route")
        put("id", id)
        put("action", action)
    })
}

internal suspend fun MatrixClientServerApiBaseClient.connectDiagnosticRoute(id: String, monitor: Boolean = false): DiagnosticRouteResult {
    val data = routeRequest(id, if (monitor) "monitor" else "connect")
    check(data.keys == setOf("accepted", "region", "operator", "active"))
    fun label(name: String): String? {
        val field = data.getValue(name)
        if (field == JsonNull) return null
        check(field is JsonPrimitive && field.isString && field.content.length <= 128)
        return field.content.trim().takeIf { value ->
            value.isNotEmpty() && !networkAddress.containsMatchIn(value) && value.none(Char::isISOControl)
        }
    }
    val active = data["active"]
    check(active == JsonPrimitive(true) || active == JsonPrimitive(false))
    return DiagnosticRouteResult(label("region"), label("operator"), active == JsonPrimitive(true))
}

internal suspend fun MatrixClientServerApiBaseClient.disconnectDiagnosticRoute(id: String) {
    routeRequest(id, "disconnect")
}

internal suspend fun MatrixClientServerApiBaseClient.reportDeviceFeedback(text: String) {
    try {
        diagnosticsExchange(buildJsonObject {
            put("kind", "feedback")
            put("message", text.trim().validFeedback())
        })
    } catch (failure: MatrixServerException) {
        // The Matrix HTTP validator may consume the response before execute().
        if (failure.statusCode != HttpStatusCode.TooManyRequests) throw failure
        throw diagnosticLimit((failure.errorResponse as? ErrorResponse.LimitExceeded)?.retryAfterMillis?.toLong())
    }
}

private fun diagnosticLimit(retry: Long?) = MatrixSessionFailure(
    SessionStage.DEVICE_MANAGEMENT, SessionFailureReason.RATE_LIMITED,
    retryAfterMillis = retry?.takeIf { it > 0 }?.coerceAtMost(86_400_000L),
)

private fun String.validFeedback(): String {
    require(isNotBlank() && codePointCount(0, length) <= 500)
    return this
}

private suspend fun MatrixClientServerApiBaseClient.diagnosticsExchange(payload: JsonObject? = null): JsonObject =
    baseClient.prepareRequest(DIAGNOSTICS_PATH) {
        method = if (payload == null) HttpMethod.Get else HttpMethod.Post
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        headers.append("Cache-Control", "no-store")
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 12_000L }
        if (payload != null) {
            contentType(ContentType.Application.Json)
            setBody(payload.toString())
        }
    }.execute { response ->
        if (response.status == HttpStatusCode.Conflict) throw NetworkInspectionExpiredException()
        if (response.status == HttpStatusCode.TooManyRequests) {
            val body = response.bodyAsChannel().readRemaining(8193L).readByteArray()
            val retry = try {
                if (body.size > 8192) null else {
                    val value = Json.parseToJsonElement(body.decodeToString()).jsonObject["retry_after_ms"]
                    (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                }
            } catch (_: IllegalArgumentException) {
                null
            } finally {
                body.fill(0)
            }
            throw diagnosticLimit(retry)
        }
        response.requireGatewayJson()
        val bytes = response.bodyAsChannel().readRemaining(8193L).readByteArray()
        try {
            check(bytes.size <= 8192)
            val result = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            if (payload != null) check(result["accepted"] == JsonPrimitive(true))
            result
        } finally {
            bytes.fill(0)
        }
    }
