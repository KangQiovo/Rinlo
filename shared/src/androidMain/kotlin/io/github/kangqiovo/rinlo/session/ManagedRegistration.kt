package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.ClassicMatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.unauthenticated
import de.connect2x.trixnity.clientserverapi.client.useApi
import de.connect2x.trixnity.clientserverapi.model.authentication.Register
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val registerPath = "/_rinlo/client/v1/register"
private val managedRegistrationJson = Json { ignoreUnknownKeys = true }

data class ManagedRegistrationResult(val identity: SessionIdentity, val rank: Long?)

/** Validate both first-time and additional signups before requesting a new account. */
internal fun checkManagedRegistration(
    nickname: String, password: CharArray, inviteCode: CharArray, verificationTicket: CharArray,
) {
    if (!isValidNewNickname(nickname)) registrationFailure(SessionFailureReason.INVALID_NICKNAME)
    if (Character.codePointCount(password, 0, password.size) !in MIN_REGISTRATION_PASSWORD_LENGTH..1024) {
        registrationFailure(SessionFailureReason.PASSWORD_REJECTED)
    }
    if (inviteCode.size > MAX_REGISTRATION_CODE_LENGTH || !registrationToken.matches(inviteCode.concatToString())) {
        registrationFailure(SessionFailureReason.INVITE_REJECTED)
    }
    if (!challengeTicket.matches(verificationTicket.concatToString())) {
        registrationFailure(SessionFailureReason.REGISTRATION_VERIFICATION_REQUIRED)
    }
}

internal suspend fun registerAtManagedGateway(
    endpoint: Url,
    engine: HttpClientEngine,
    nickname: String,
    password: CharArray,
    inviteCode: String,
    verificationTicket: String,
): IssuedSession = withRegistrationErrors {
    val (receipt, rank) = MatrixClientAuthProviderData.unauthenticated(endpoint).useApi(
        httpClientEngine = engine,
        httpClientConfig = { passwordLoginTransport() },
    ) { api ->
        api.baseClient.baseClient.preparePost(registerPath) {
            attributes.put(AuthRequired.attributeKey, AuthRequired.NEVER)
            accept(ContentType.Application.Json)
            contentType(ContentType.Application.Json)
            timeout { requestTimeoutMillis = 30_000 }
            setBody(buildJsonObject {
                put("nickname", nickname)
                put("password", String(password))
                if (inviteCode.isNotEmpty()) put("inviteCode", inviteCode)
                put("verificationTicket", verificationTicket)
            }.toString())
        }.execute { response ->
            response.requireGatewayJson()
            val envelope = managedRegistrationJson.parseToJsonElement(response.bodyAsText())
            val order = (envelope as? JsonObject)?.get("org.rinlo.registration_rank") as? JsonPrimitive
            managedRegistrationJson.decodeFromJsonElement<Register.Response>(envelope) to
                order?.takeUnless(JsonPrimitive::isString)?.longOrNull?.takeIf { it > 0 }
        }
    }
    val localpart = receipt.userId.localpart
    if (!issuedAccountNumber.matches(localpart) || receipt.userId.full != "@$localpart:$RINLO_SERVER_NAME") {
        registrationFailure(SessionFailureReason.ORIGIN_MISMATCH)
    }
    val identity = SessionIdentity(receipt.userId.full, receipt.deviceId?.takeIf(String::isNotBlank)
        ?: registrationFailure(SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED))
    val auth = ClassicMatrixClientAuthProviderData(
        baseUrl = endpoint,
        accessToken = receipt.accessToken?.takeIf(String::isNotBlank)
            ?: registrationFailure(SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED),
        accessTokenExpiresInMs = receipt.accessTokenExpiresInMs,
        refreshToken = receipt.refreshToken,
    )
    confirmIssuedSession(auth, identity, engine, SessionStage.REGISTRATION, SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED)
        .copy(registrationRank = rank)
}

private suspend inline fun <T> withRegistrationErrors(action: () -> T): T = try {
    action()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: MatrixSessionFailure) {
    throw failure
} catch (failure: MatrixServerException) {
    val code = (failure.errorResponse as? ErrorResponse.CustomErrorResponse)?.errorCode
    val reason = when {
        failure.statusCode == HttpStatusCode.TooManyRequests -> SessionFailureReason.RATE_LIMITED
        code == "M_INVALID_NICKNAME" -> SessionFailureReason.INVALID_NICKNAME
        failure.statusCode == HttpStatusCode.Conflict && code == "M_NICKNAME_RESERVED" -> SessionFailureReason.NICKNAME_RESERVED
        code == "M_WEAK_PASSWORD" -> SessionFailureReason.PASSWORD_REJECTED
        code == "M_INVALID_REGISTRATION_TOKEN" -> SessionFailureReason.INVITE_REJECTED
        code == "M_REGISTRATION_VERIFICATION_REQUIRED" -> SessionFailureReason.REGISTRATION_VERIFICATION_REQUIRED
        code == "M_REGISTRATION_SIGN_IN_REQUIRED" || code == "M_REGISTRATION_PROFILE_PENDING" ->
            SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED
        else -> failure.errorResponse.registrationReason(inviteSubmitted = false)
    }
    registrationFailure(reason)
} catch (_: Exception) {
    registrationFailure(SessionFailureReason.REGISTRATION_UNAVAILABLE)
}

private fun registrationFailure(reason: SessionFailureReason): Nothing =
    throw MatrixSessionFailure(SessionStage.REGISTRATION, reason)
