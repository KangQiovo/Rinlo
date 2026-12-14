package io.github.kangqiovo.rinlo.session

import android.content.Context
import android.os.SystemClock
import android.util.JsonReader
import android.util.JsonToken
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.clientserverapi.client.unauthenticated
import de.connect2x.trixnity.clientserverapi.client.useApi
import de.connect2x.trixnity.clientserverapi.model.authentication.Login
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.writeFully
import java.io.StringReader
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

private const val TrustedDevicePath = "/_rinlo/client/v1/trusted-device"
private const val WireLimit = 8192
private val TrustedLoginJson = Json { ignoreUnknownKeys = true }

internal suspend fun MatrixClientServerApiBaseClient.readTrustedDeviceStatus(): TrustedDeviceStatus =
    trustedGet("status").trustedStatus()

internal suspend fun MatrixClientServerApiBaseClient.readPendingTrustedDevice(): TrustedDevicePending? {
    val start = SystemClock.elapsedRealtime()
    return trustedGet("session-pending").trustedPending(start)
}

internal suspend fun MatrixClientServerApiBaseClient.enrollTrustedDevice(
    attemptId: UUID, publicKey: ByteArray, password: CharArray, totp: CharArray,
): TrustedDeviceProofChallenge {
    require(attemptId.version() == 4 && attemptId.variant() == 2 && publicKey.size in 60..128)
    requireTrustedPassword(password)
    requireTrustedCode(totp)
    val start = SystemClock.elapsedRealtime()
    return trustedPost("enroll", buildJsonObject {
        put("attemptId", attemptId.toString())
        put("publicKey", Base64.getEncoder().encodeToString(publicKey))
        put("password", password.concatToString())
        put("totp", totp.concatToString())
    }).trustedChallenge(start)
}

internal suspend fun MatrixClientServerApiBaseClient.activateTrustedDevice(
    attemptId: UUID, nonce: ByteArray, signature: ByteArray,
): TrustedDeviceBinding {
    require(attemptId.version() == 4 && attemptId.variant() == 2)
    return trustedPost("activate", buildJsonObject {
        put("attemptId", attemptId.toString())
        proof(nonce, signature)
    }).trustedActivation().also { check(it.attemptId == attemptId) }
}

internal suspend fun MatrixClientServerApiBaseClient.requestTrustedDeviceProof(
    generation: String, challengeId: String, decision: TrustedDeviceDecision,
): TrustedDeviceProofChallenge {
    val start = SystemClock.elapsedRealtime()
    return trustedPost("proof", buildJsonObject { decision(generation, challengeId, decision) }).trustedChallenge(start)
}

internal suspend fun MatrixClientServerApiBaseClient.decideSessionLogin(
    challengeId: String, approve: Boolean,
): TrustedDeviceApprovedCode? {
    val start = SystemClock.elapsedRealtime()
    val reply = trustedPost("session-decision", buildJsonObject {
        put("challengeId", challengeId)
        put("approve", approve)
    })
    if (approve) return reply.trustedApprovedCode(start)
    check(reply.trustedDecision("denied"))
    return null
}

internal suspend fun MatrixClientServerApiBaseClient.decideTrustedDeviceProof(
    generation: String, challengeId: String, decision: TrustedDeviceDecision, nonce: ByteArray, signature: ByteArray,
): TrustedDeviceApprovedCode? {
    val start = SystemClock.elapsedRealtime()
    val reply = trustedPost("decide", buildJsonObject {
        decision(generation, challengeId, decision)
        proof(nonce, signature)
    })
    return if (decision.approved) reply.trustedApprovedCode(start)
    else {
        check(reply.trustedDecision("denied"))
        null
    }
}

internal suspend fun MatrixClientServerApiBaseClient.revokeTrustedDevice(
    generation: String, password: CharArray, totp: CharArray,
): Boolean {
    requireTrustedGeneration(generation)
    requireTrustedPassword(password)
    requireTrustedCode(totp)
    return trustedPost("revoke", buildJsonObject {
        put("generation", generation)
        put("password", password.concatToString())
        put("totp", totp.concatToString())
    }).trustedDecision("revoked")
}

internal suspend fun beginTrustedDeviceLoginAtGateway(
    endpoint: Url, engine: HttpClientEngine, identifier: String, password: CharArray,
    reauthenticationAccount: String? = null,
    elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
): TrustedDeviceLoginRequest = withGatewayErrors(SessionStage.PASSWORD_LOGIN) {
    val account = ManagedLoginIdentifier(endpoint, identifier, reauthenticationAccount)
    requireTrustedPassword(password)
    val start = elapsedMillis()
    val body = buildJsonObject {
        putManagedIdentifier(account)
        put("password", password.concatToString())
    }
    MatrixClientAuthProviderData.unauthenticated(endpoint).useApi(
        httpClientEngine = engine,
        httpClientConfig = { passwordLoginTransport() },
    ) { it.baseClient.trustedPost("login/begin", body, requireAuth = false) }
        .trustedLoginRequest(account, start)
}

/** Start a challenge without opening a local Matrix repository or creating a device. */
suspend fun beginTrustedDeviceLogin(
    identifier: String, password: CharArray, reauthenticationAccount: String? = null,
    context: Context? = null,
): TrustedDeviceLoginRequest =
    try {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val endpoint = checkedSessionEndpoint(RINLO_SERVER_URL)
            val engine = strictSessionEngine(endpoint, context = context)
            try {
                beginTrustedDeviceLoginAtGateway(endpoint, engine, identifier, password, reauthenticationAccount)
            } finally {
                engine.close()
            }
        }
    } finally {
        password.fill('\u0000')
    }

internal suspend fun trustedDeviceLoginStatusAtGateway(
    endpoint: Url, engine: HttpClientEngine, request: TrustedDeviceLoginRequest, elapsedMillis: Long,
): TrustedLoginStatus {
    if (!request.canCheckStatus(elapsedMillis)) return TrustedLoginStatus.Ended
    val payload = request.statusFields(endpoint.toString())
    val reply = MatrixClientAuthProviderData.unauthenticated(endpoint).useApi(
        httpClientEngine = engine,
        httpClientConfig = { passwordLoginTransport() },
    ) { it.baseClient.trustedPost("login/status", payload, requireAuth = false) }
    currentCoroutineContext().ensureActive()
    return reply.trustedLoginStatus(request, elapsedMillis)
}

/** Poll only this pending approval. A failed check must never grant or invalidate a login. */
suspend fun trustedDeviceLoginStatus(
    request: TrustedDeviceLoginRequest, context: Context? = null,
): TrustedLoginStatus = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val endpoint = checkedSessionEndpoint(RINLO_SERVER_URL)
    val engine = strictSessionEngine(endpoint, context = context)
    try {
        trustedDeviceLoginStatusAtGateway(endpoint, engine, request, SystemClock.elapsedRealtime())
    } finally {
        engine.close()
    }
}

internal suspend fun loginAtTrustedDeviceGateway(
    endpoint: Url, engine: HttpClientEngine, request: TrustedDeviceLoginRequest, password: CharArray, code: CharArray,
    elapsedMillis: () -> Long = SystemClock::elapsedRealtime,
): IssuedSession = withGatewayErrors(SessionStage.PASSWORD_LOGIN) {
    val body = request.grantFields(endpoint.toString(), password, code, elapsedMillis())
    request.claim()
    val receipt = try {
        withGatewayErrors(SessionStage.PASSWORD_LOGIN) {
            MatrixClientAuthProviderData.unauthenticated(endpoint).useApi(
                httpClientEngine = engine,
                httpClientConfig = { passwordLoginTransport() },
            ) { api ->
                val response = api.baseClient.trustedPost("login/grant", body, requireAuth = false)
                TrustedLoginJson.decodeFromJsonElement<Login.Response>(response)
            }
        }
    } catch (failure: MatrixSessionFailure) {
        if (failure.reason == SessionFailureReason.RATE_LIMITED ||
            failure.reason == SessionFailureReason.TOTP_INVALID ||
            failure.reason == SessionFailureReason.TRUSTED_VERIFICATION_FAILED) request.retryAfterDefiniteRejection()
        throw failure
    }
    confirmPasswordGatewayReceipt(endpoint, engine, receipt, request.expectedUserId)
}

private fun kotlinx.serialization.json.JsonObjectBuilder.proof(nonce: ByteArray, signature: ByteArray) {
    require(nonce.size == 32 && signature.size in 8..72)
    put("nonce", Base64.getEncoder().encodeToString(nonce))
    put("signature", Base64.getEncoder().encodeToString(signature))
}

private fun kotlinx.serialization.json.JsonObjectBuilder.decision(
    generation: String, challengeId: String, decision: TrustedDeviceDecision,
) {
    requireTrustedGeneration(generation)
    requireTrustedRequestId(challengeId)
    put("generation", generation)
    put("challengeId", challengeId)
    put("action", decision.token)
}

internal fun HttpRequestBuilder.reportCurrentOffset() {
    val minutes = java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
    if (minutes in -720..840) headers.append("X-Rinlo-UTC-Offset-Minutes", minutes.toString())
}

private suspend fun MatrixClientServerApiBaseClient.trustedGet(path: String): JsonObject =
    baseClient.prepareGet("$TrustedDevicePath/$path") {
        trustedHeaders(true)
        if (path == "session-pending") {
            reportCurrentOffset()
            headers.append("X-Rinlo-Accept-Login-VPN", "1")
            headers.append("X-Rinlo-Accept-Model-Name", "1")
            headers.append("X-Rinlo-Accept-Password-Recovery", "1")
        }
    }.execute { it.trustedJson() }

private suspend fun MatrixClientServerApiBaseClient.trustedPost(path: String, data: JsonObject, requireAuth: Boolean = true): JsonObject {
    val payload = data.toString().encodeToByteArray(throwOnInvalidSequence = true)
    try {
        check(payload.size in 1..WireLimit)
        val sent = AtomicBoolean()
        return baseClient.preparePost("$TrustedDevicePath/$path") {
            trustedHeaders(requireAuth)
            if (path == "login/begin") reportCurrentOffset()
            setBody(object : OutgoingContent.WriteChannelContent() {
                override val contentType = ContentType.Application.Json
                override val contentLength = payload.size.toLong()
                override suspend fun writeTo(channel: ByteWriteChannel) {
                    check(sent.compareAndSet(false, true))
                    channel.writeFully(payload)
                }
            })
        }.execute { response -> response.trustedJson() }
    } catch (failure: MatrixServerException) {
        if (requireAuth && (path == "enroll" || path == "revoke")) {
            val reason = when (failure.statusCode.value to failure.loginErrorCode) {
                409 to "M_CONFLICT" -> SessionFailureReason.TRUSTED_REQUEST_PENDING
                403 to "M_TOTP_INVALID" -> SessionFailureReason.TOTP_INVALID
                401 to "M_TOTP_REQUIRED" -> SessionFailureReason.TOTP_REQUIRED
                429 to "M_LIMIT_EXCEEDED" -> SessionFailureReason.RATE_LIMITED
                else -> null
            }
            if (reason != null) throw MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, reason)
        }
        // Neither approval endpoint can tell us whether the password was wrong.
        // Authenticated management operations have separate error semantics.
        if (requireAuth || (path != "login/begin" && path != "login/grant")) throw failure
        val reason = when {
            path == "login/grant" && failure.statusCode.value == 429 &&
                failure.loginErrorCode == "M_RINLO_TRUSTED_RESTART" -> SessionFailureReason.TRUSTED_RESTART_REQUIRED
            failure.statusCode.value == 409 && failure.loginErrorCode == "M_CONFLICT" ->
                SessionFailureReason.TRUSTED_REQUEST_PENDING
            failure.statusCode.value == 403 && failure.loginErrorCode == "M_FORBIDDEN" ->
                if (path == "login/begin") SessionFailureReason.TRUSTED_REQUEST_UNAVAILABLE
                else SessionFailureReason.TRUSTED_VERIFICATION_FAILED
            else -> throw failure
        }
        throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, reason)
    } finally {
        payload.fill(0)
    }
}

private fun HttpRequestBuilder.trustedHeaders(requireAuth: Boolean) {
    attributes.put(AuthRequired.attributeKey, if (requireAuth) AuthRequired.YES else AuthRequired.NEVER)
    headers.append("X-Rinlo-Accept-Approval-Ttl", TrustedApprovalSeconds.toString())
    accept(ContentType.Application.Json)
    retry { maxRetries = 0 }
    timeout { requestTimeoutMillis = 30_000 }
}

private suspend fun HttpResponse.trustedJson(): JsonObject {
    requireGatewayJson()
    val bytes = bodyAsChannel().readRemaining(WireLimit.toLong() + 1L).readByteArray()
    try {
        check(bytes.size in 1..WireLimit)
        return parseTrustedGatewayObject(bytes.decodeToString(throwOnInvalidSequence = true))
    } finally {
        bytes.fill(0)
    }
}

/** This route's small JSON objects reject ambiguous keys, arrays, noninteger numbers and trailing input. */
internal fun parseTrustedGatewayObject(input: String): JsonObject =
    JsonReader(StringReader(input)).use { reader ->
        reader.isLenient = false
        val root = reader.readTrustedObject(0)
        check(reader.peek() == JsonToken.END_DOCUMENT)
        root
    }

private fun JsonReader.readTrustedObject(depth: Int): JsonObject {
    check(depth <= 4)
    val fields = linkedMapOf<String, JsonElement>()
    beginObject()
    while (hasNext()) {
        val key = nextName()
        check(fields.size < 32 && key.length in 1..80 && !fields.containsKey(key))
        fields[key] = when (peek()) {
            JsonToken.BEGIN_OBJECT -> readTrustedObject(depth + 1)
            JsonToken.STRING -> JsonPrimitive(nextString())
            JsonToken.NUMBER -> JsonPrimitive(nextString().toLong())
            JsonToken.BOOLEAN -> JsonPrimitive(nextBoolean())
            JsonToken.NULL -> JsonNull.also { nextNull() }
            else -> error("Invalid trusted-device response")
        }
    }
    endObject()
    return JsonObject(fields)
}
