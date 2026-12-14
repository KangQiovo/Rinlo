package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.ClassicMatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.unauthenticated
import de.connect2x.trixnity.clientserverapi.client.useApi
import de.connect2x.trixnity.clientserverapi.model.authentication.Login
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.model.UserId
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import java.net.URI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val loginWireJson = Json { ignoreUnknownKeys = true }
private val managedLocalpart = Regex("[A-Za-z0-9._=/+-]{1,255}")

/** For a confirmed or pinned identity only. Public sign-in uses normalizeSignInInput. */
fun managedMatrixLocalpart(value: String, server: String = RINLO_SERVER_NAME): String? {
    if (!value.startsWith('@') || value.length > 255 || !UserId.isValid(value)) return null
    val id = UserId(value)
    return id.localpart.takeIf { id.domain == server && managedLocalpart.matches(it) }
}

/**
 * Mailboxes and administrator names are transient inputs, never Matrix identities. A full MXID is
 * only accepted for an already known local slot and must exactly match that slot.
 */
internal class ManagedLoginIdentifier(
    val endpoint: Url, input: String, reauthenticationAccount: String? = null,
) {
    val reauthenticating = reauthenticationAccount != null
    val value: String
    val expectedUserId: String?

    init {
        val server = URI(endpoint.toString()).authority
        if (reauthenticationAccount != null) {
            if (input != reauthenticationAccount || managedMatrixLocalpart(input, server) == null) {
                throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, SessionFailureReason.INVALID_INPUT)
            }
            value = input
            expectedUserId = input
        } else {
            value = normalizeSignInInput(input)
                ?: throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, SessionFailureReason.INVALID_INPUT)
            expectedUserId = normalizedAccountNumber(value)?.let { "@$it:$server" }
        }
    }

    override fun toString() = "ManagedLoginIdentifier(redacted)"
}

/** Share the same explicit scope across password, trusted-device begin and grant.
 * Never retry without the flag against a gateway that does not understand it. */
internal fun JsonObjectBuilder.putManagedIdentifier(account: ManagedLoginIdentifier) {
    put("identifier", account.value)
    if (account.expectedUserId == null && '@' !in account.value) put("adminNicknameOnly", true)
}

/** Consume the issued device once. Never retry a failed login as a Matrix ID. */
internal suspend fun loginAtManagedServer(
    account: ManagedLoginIdentifier, engine: HttpClientEngine, password: CharArray, code: CharArray? = null,
): IssuedSession {
    val path = if (account.reauthenticating) "/_matrix/client/v3/login" else "/_rinlo/client/v1/login"
    val payload = buildJsonObject {
        put("password", String(password))
        if (account.reauthenticating) {
            put("type", "m.login.password")
            put("identifier", buildJsonObject {
                put("type", "m.id.user")
                put("user", account.value)
            })
            put("initial_device_display_name", "Rinlo Android")
            put("refresh_token", true)
            if (code != null) put("org.rinlo.otp", String(code))
        } else {
            putManagedIdentifier(account)
            if (code != null) put("code", String(code))
        }
    }
    return loginWithReceipt(account.endpoint, engine, path, payload, account.expectedUserId)
}

/** Apply deadlines only to the request. Never wrap session adoption, encrypted
 * bootstrap commit, owner transfer or key storage in a network timeout. */
internal suspend fun <T : Any> boundedLoginExchange(
    limitMillis: Long, exchange: suspend () -> T,
): T {
    var receipt: T? = null
    withTimeoutOrNull(limitMillis) { receipt = exchange() }
    // Timeout can race a completed response on dispatch. Keep that response.
    return receipt ?: throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, SessionFailureReason.LOGIN_TIMEOUT)
}

internal suspend fun <T : Any> verifyLoginIdentity(
    limitMillis: Long = 6_000L, read: suspend () -> T,
): T {
    // Only the read-only identity lookup can be repeated. The accepted login,
    // password, device grant and single-use authenticator code are never replayed.
    try {
        return boundedLoginExchange(limitMillis, read)
    } catch (failure: MatrixSessionFailure) {
        if (failure.reason != SessionFailureReason.LOGIN_TIMEOUT &&
            failure.reason != SessionFailureReason.LOGIN_CONNECTION_FAILED) throw failure
    }
    currentCoroutineContext().ensureActive()
    return boundedLoginExchange(limitMillis, read)
}

private suspend fun loginWithReceipt(
    endpoint: Url, engine: HttpClientEngine, path: String, payload: JsonObject, expectedUserId: String?,
): IssuedSession = withGatewayErrors(SessionStage.PASSWORD_LOGIN) {
    val receipt = boundedLoginExchange(13_000L) {
        MatrixClientAuthProviderData.unauthenticated(endpoint).useApi(
            httpClientEngine = engine,
            httpClientConfig = { passwordLoginTransport() },
        ) { api ->
            api.baseClient.baseClient.preparePost(path) {
                attributes.put(AuthRequired.attributeKey, AuthRequired.NEVER)
                accept(ContentType.Application.Json)
                contentType(ContentType.Application.Json)
                timeout {
                    connectTimeoutMillis = 6_000
                    socketTimeoutMillis = 10_000
                    requestTimeoutMillis = 12_000
                }
                setBody(payload.toString())
            }.execute { response ->
                response.requireGatewayJson()
                // Native Matrix implementations retain fields such as home_server
                // that are absent from the current SDK login model.
                loginWireJson.decodeFromString<Login.Response>(response.bodyAsText())
            }
        }
    }
    confirmPasswordGatewayReceipt(endpoint, engine, receipt, expectedUserId)
}

internal suspend fun confirmPasswordGatewayReceipt(
    endpoint: Url, engine: HttpClientEngine, receipt: Login.Response, expectedUserId: String?,
): IssuedSession {
    if (managedMatrixLocalpart(receipt.userId.full, URI(endpoint.toString()).authority) == null ||
        expectedUserId != null && receipt.userId.full != expectedUserId) {
        throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, SessionFailureReason.ORIGIN_MISMATCH)
    }
    check(receipt.deviceId.isNotBlank() && receipt.accessToken.isNotBlank())
    val auth = ClassicMatrixClientAuthProviderData(
        baseUrl = endpoint,
        accessToken = receipt.accessToken,
        accessTokenExpiresInMs = receipt.accessTokenExpiresInMs,
        refreshToken = receipt.refreshToken,
    )
    return verifyLoginIdentity {
        confirmIssuedSession(auth, SessionIdentity(receipt.userId.full, receipt.deviceId), engine,
            SessionStage.PASSWORD_LOGIN, SessionFailureReason.OPERATION_FAILED)
    }
}
