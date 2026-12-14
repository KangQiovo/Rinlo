package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.ClassicMatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.UIA
import de.connect2x.trixnity.clientserverapi.client.unauthenticated
import de.connect2x.trixnity.clientserverapi.client.useApi
import de.connect2x.trixnity.clientserverapi.model.authentication.Register
import de.connect2x.trixnity.clientserverapi.model.uia.AuthenticationRequest
import de.connect2x.trixnity.clientserverapi.model.uia.AuthenticationType
import de.connect2x.trixnity.clientserverapi.model.uia.UIAState
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.UserId
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException

internal val registrationUsername = Regex("[a-z0-9._=+/\\-]{1,128}")
internal const val MAX_REGISTRATION_CODE_LENGTH = 256
internal val registrationToken = Regex("[a-zA-Z0-9._~\\-]{0,$MAX_REGISTRATION_CODE_LENGTH}")

internal data class IssuedSession(
    val auth: ClassicMatrixClientAuthProviderData,
    val identity: SessionIdentity? = null,
    val registrationRank: Long? = null,
) {
    override fun toString(): String = "IssuedSession(redacted)"
}

internal fun UIAState.supportsRegistrationWith(type: AuthenticationType): Boolean =
    !session.isNullOrBlank() && completed.isEmpty() &&
        flows.any { it.stages == listOf(type) }

/** Uses Matrix UIA and creates at most the single device returned by registration. */
internal suspend fun registerMatrixAccount(
    endpoint: Url,
    engine: HttpClientEngine,
    username: String,
    password: CharArray,
    inviteCode: String,
): IssuedSession {
    val usesInvite = inviteCode.isNotEmpty()
    val authentication = if (usesInvite) AuthenticationRequest.RegistrationToken(inviteCode)
        else AuthenticationRequest.Dummy
    val authenticationType = checkNotNull(authentication.type)
    val registration = MatrixClientAuthProviderData.unauthenticated(endpoint).useApi(
        httpClientEngine = engine,
        httpClientConfig = { passwordLoginTransport() },
    ) { api ->
        val availability = api.authentication.isUsernameAvailable(username)
        when (val failure = availability.exceptionOrNull()) {
            null -> if (!availability.getOrThrow()) registrationFailed(SessionFailureReason.USERNAME_TAKEN)
            is CancellationException -> throw failure
            is MatrixServerException -> if (
                failure.statusCode != HttpStatusCode.NotFound &&
                failure.errorResponse !is ErrorResponse.Unrecognized
            ) throw failure.toRegistrationFailure(inviteSubmitted = false)
            else -> throw failure
        }

        when (val challenge = api.authentication.register(
            username = username,
            password = String(password),
            initialDeviceDisplayName = "Rinlo Android",
            inhibitLogin = false,
            refreshToken = true,
        ).registrationResult(inviteSubmitted = false)) {
            is UIA.Step -> {
                if (!challenge.state.supportsRegistrationWith(authenticationType)) {
                    registrationFailed(SessionFailureReason.REGISTRATION_UNAVAILABLE)
                }
                when (val authenticated =
                    challenge.authenticate(authentication).registrationResult(inviteSubmitted = usesInvite)
                ) {
                    is UIA.Success -> authenticated.value
                    is UIA.Error -> registrationFailed(authenticated.errorResponse.registrationReason(inviteSubmitted = usesInvite))
                    is UIA.Step -> registrationFailed(
                        if (usesInvite) SessionFailureReason.INVITE_REJECTED else SessionFailureReason.REGISTRATION_UNAVAILABLE,
                    )
                }
            }
            is UIA.Error -> registrationFailed(challenge.errorResponse.registrationReason(inviteSubmitted = false))
            is UIA.Success -> {
                if (usesInvite) registrationFailed(SessionFailureReason.REGISTRATION_UNAVAILABLE)
                challenge.value
            }
        }
    }

    val identity = registration.identityFor(username)
    val auth = ClassicMatrixClientAuthProviderData(
        baseUrl = endpoint,
        accessToken = registration.accessToken?.takeIf(String::isNotBlank)
            ?: registrationFailed(SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED),
        accessTokenExpiresInMs = registration.accessTokenExpiresInMs,
        refreshToken = registration.refreshToken,
    )
    return confirmIssuedSession(auth, identity, engine, SessionStage.REGISTRATION,
        SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED)
}

internal suspend fun confirmIssuedSession(
    auth: ClassicMatrixClientAuthProviderData,
    identity: SessionIdentity,
    engine: HttpClientEngine,
    stage: SessionStage,
    unavailable: SessionFailureReason,
): IssuedSession {
    val confirmed = auth.useApi(
        httpClientEngine = engine,
        httpClientConfig = { passwordLoginTransport() },
    ) { it.authentication.whoAmI() }.getOrElse { failure ->
        if (failure is CancellationException) throw failure
        if (stage == SessionStage.PASSWORD_LOGIN) {
            throw MatrixSessionFailure(stage, passwordLoginFailure(failure, submittedPassword = false))
        }
        throw MatrixSessionFailure(stage, unavailable)
    }
    if (confirmed.userId.full != identity.userId || confirmed.deviceId != identity.deviceId) {
        throw MatrixSessionFailure(stage, SessionFailureReason.ORIGIN_MISMATCH)
    }
    return IssuedSession(auth, identity)
}

private fun Register.Response.identityFor(username: String): SessionIdentity {
    if (!UserId.isValid(userId.full) || userId.localpart != username) {
        registrationFailed(SessionFailureReason.ORIGIN_MISMATCH)
    }
    val device = deviceId?.takeIf(String::isNotBlank)
        ?: registrationFailed(SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED)
    return SessionIdentity(userId.full, device)
}

private fun Result<UIA<Register.Response>>.registrationResult(inviteSubmitted: Boolean): UIA<Register.Response> =
    getOrElse {
        when (it) {
            is CancellationException -> throw it
            is MatrixServerException -> throw it.toRegistrationFailure(inviteSubmitted)
            else -> registrationFailed(SessionFailureReason.OPERATION_FAILED)
        }
    }

private fun MatrixServerException.toRegistrationFailure(inviteSubmitted: Boolean): MatrixSessionFailure =
    MatrixSessionFailure(
        SessionStage.REGISTRATION,
        if (statusCode == HttpStatusCode.TooManyRequests) SessionFailureReason.RATE_LIMITED
        else errorResponse.registrationReason(inviteSubmitted),
    )

internal fun ErrorResponse.registrationReason(inviteSubmitted: Boolean): SessionFailureReason = when (this) {
    is ErrorResponse.UserInUse -> SessionFailureReason.USERNAME_TAKEN
    is ErrorResponse.InvalidUsername, is ErrorResponse.Exclusive -> SessionFailureReason.INVALID_USERNAME
    is ErrorResponse.LimitExceeded -> SessionFailureReason.RATE_LIMITED
    is ErrorResponse.Forbidden -> if (inviteSubmitted) SessionFailureReason.INVITE_REJECTED
        else SessionFailureReason.REGISTRATION_UNAVAILABLE
    is ErrorResponse.CustomErrorResponse -> when (errorCode) {
        "M_WEAK_PASSWORD", "M_BAD_PASSWORD" -> SessionFailureReason.PASSWORD_REJECTED
        "M_INVALID_REGISTRATION_TOKEN" -> SessionFailureReason.INVITE_REJECTED
        else -> SessionFailureReason.OPERATION_FAILED
    }
    else -> SessionFailureReason.OPERATION_FAILED
}

private fun registrationFailed(reason: SessionFailureReason): Nothing =
    throw MatrixSessionFailure(SessionStage.REGISTRATION, reason)
