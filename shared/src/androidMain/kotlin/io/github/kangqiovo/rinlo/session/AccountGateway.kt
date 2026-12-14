package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import io.github.kangqiovo.rinlo.admin.AdminFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.writeFully
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class AccountDeletionResult { Deleted, Rejected, AuthenticatorRequired, AuthenticatorRejected, Protected, RateLimited, Unavailable }

private const val AccountDeletionWireLimit = 8192

internal suspend fun MatrixClientServerApiBaseClient.deleteCurrentAccount(
    userId: String, confirmation: String, password: CharArray, code: CharArray?,
): AccountDeletionResult {
    val shortId = userId.removePrefix("@").substringBefore(':')
    if ((confirmation != shortId && confirmation != userId) ||
        Character.codePointCount(password, 0, password.size) !in 1..1024 ||
        code != null && (code.size !in 1..64 || code.any(Char::isISOControl))
    ) return AccountDeletionResult.Rejected

    val payload = buildJsonObject {
        put("confirmation", userId)
        put("password", password.concatToString())
        if (code != null) put("code", code.concatToString())
    }.toString().encodeToByteArray(throwOnInvalidSequence = true)
    return try {
        if (payload.size > AccountDeletionWireLimit) return AccountDeletionResult.Rejected
        val sent = AtomicBoolean()
        baseClient.preparePost("/_rinlo/client/v1/account/delete") {
            attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
            retry { maxRetries = 0 }
            timeout { requestTimeoutMillis = 30_000 }
            accept(ContentType.Application.Json)
            setBody(object : OutgoingContent.WriteChannelContent() {
                override val contentType = ContentType.Application.Json
                override val contentLength = payload.size.toLong()
                override suspend fun writeTo(channel: ByteWriteChannel) {
                    check(sent.compareAndSet(false, true))
                    channel.writeFully(payload)
                }
            })
        }.execute { response ->
            response.requireGatewayJson()
            val bytes = response.bodyAsChannel().readRemaining(4097).readByteArray()
            try {
                check(bytes.size in 1..4096)
                val receipt = parseTrustedGatewayObject(bytes.decodeToString(throwOnInvalidSequence = true))
                check(receipt.keys == setOf("userId", "deactivated") &&
                    receipt["userId"] == JsonPrimitive(userId) && receipt["deactivated"] == JsonPrimitive(true))
                AccountDeletionResult.Deleted
            } finally {
                bytes.fill(0)
            }
        }
    } catch (failure: MatrixServerException) {
        val codeValue = (failure.errorResponse as? ErrorResponse.CustomErrorResponse)?.errorCode
        when {
            failure.statusCode == HttpStatusCode.Unauthorized && codeValue == "M_TOTP_REQUIRED" ->
                AccountDeletionResult.AuthenticatorRequired
            failure.statusCode == HttpStatusCode.Forbidden && codeValue == "M_TOTP_INVALID" ->
                AccountDeletionResult.AuthenticatorRejected
            failure.statusCode == HttpStatusCode.Forbidden && codeValue == "M_RINLO_ACCOUNT_PROTECTED" ->
                AccountDeletionResult.Protected
            failure.statusCode == HttpStatusCode.BadRequest || failure.statusCode == HttpStatusCode.Forbidden ->
                AccountDeletionResult.Rejected
            failure.statusCode == HttpStatusCode.TooManyRequests -> AccountDeletionResult.RateLimited
            else -> AccountDeletionResult.Unavailable
        }
    } finally {
        payload.fill(0)
    }
}

internal val MatrixServerException.loginErrorCode: String?
    get() = when (val error = errorResponse) {
        is ErrorResponse.Forbidden -> "M_FORBIDDEN"
        is ErrorResponse.CustomErrorResponse -> error.errorCode
        else -> null
    }

/** Only the Rinlo gateway's verified, password-bound 403 codes disclose account state.
 * Never infer it from native Matrix lock errors, a bare denial, or a server message. */
internal fun passwordLoginFailure(failure: Throwable, submittedPassword: Boolean = true): SessionFailureReason {
    val status = when (failure) {
        is MatrixServerException -> failure.statusCode.value
        is ResponseException -> failure.response.status.value
        else -> null
    }
    if (status != null) {
        val code = (failure as? MatrixServerException)?.loginErrorCode
        if (status == 429) {
            return if (submittedPassword && code == "M_RINLO_NEW_DEVICE_PAUSE") {
                SessionFailureReason.NEW_DEVICE_PAUSED
            } else SessionFailureReason.RATE_LIMITED
        }
        if (status in 500..599) return SessionFailureReason.LOGIN_SERVER_ERROR
        if (status == 408) return SessionFailureReason.LOGIN_TIMEOUT
        if (!submittedPassword) return SessionFailureReason.OPERATION_FAILED
        return when {
            status == 400 -> SessionFailureReason.INVALID_INPUT
            status == 409 && code == "M_RINLO_ALREADY_SAVED" -> SessionFailureReason.ALREADY_SAVED
            status == 401 && code == "M_TOTP_REQUIRED" -> SessionFailureReason.TOTP_REQUIRED
            status == 403 -> when (code) {
                "M_RINLO_ACCOUNT_LOCKED" -> SessionFailureReason.ACCOUNT_LOCKED
                "M_RINLO_ACCOUNT_DEACTIVATED" -> SessionFailureReason.ACCOUNT_DEACTIVATED
                "M_RINLO_ACCOUNT_LOGIN_DISABLED" -> SessionFailureReason.ACCOUNT_LOGIN_DISABLED
                "M_TOTP_INVALID" -> SessionFailureReason.TOTP_INVALID
                "M_FORBIDDEN" -> SessionFailureReason.CREDENTIALS_REJECTED
                else -> SessionFailureReason.LOGIN_DENIED
            }
            else -> SessionFailureReason.OPERATION_FAILED
        }
    }
    var cause: Throwable? = failure
    repeat(6) {
        val current = cause ?: return SessionFailureReason.OPERATION_FAILED
        when (current) {
            is CancellationException -> throw current
            is javax.net.ssl.SSLPeerUnverifiedException, is javax.net.ssl.SSLHandshakeException,
            is java.security.cert.CertificateException -> return SessionFailureReason.LOGIN_CERTIFICATE_REJECTED
            is HttpRequestTimeoutException, is java.net.SocketTimeoutException -> return SessionFailureReason.LOGIN_TIMEOUT
            is java.net.UnknownHostException, is java.net.SocketException -> return SessionFailureReason.LOGIN_CONNECTION_FAILED
        }
        cause = current.cause
    }
    return SessionFailureReason.OPERATION_FAILED
}

private const val RestrictionPrefix = "Rinlo restriction | "

internal fun MatrixServerException.restrictionReason(reason: SessionFailureReason): String? {
    if (statusCode.value != 403 || reason !in setOf(
            SessionFailureReason.ACCOUNT_LOCKED, SessionFailureReason.ACCOUNT_DEACTIVATED,
        )) return null
    val message = (errorResponse as? ErrorResponse.CustomErrorResponse)?.error ?: return null
    if (!message.startsWith(RestrictionPrefix)) return null
    return message.removePrefix(RestrictionPrefix).takeIf { text ->
        text.isNotBlank() && text.length <= 200 && text.none {
            it.isISOControl() || it.category == CharCategory.FORMAT || it == '\u2028' || it == '\u2029'
        }
    }
}

internal suspend inline fun <T> withGatewayErrors(stage: SessionStage, action: () -> T): T {
    val unavailable = if (stage == SessionStage.NICKNAME_PROFILE) SessionFailureReason.NICKNAME_UNAVAILABLE
        else SessionFailureReason.OPERATION_FAILED
    return try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: MatrixSessionFailure) {
        throw failure
    } catch (failure: EmailVerificationFailure) {
        throw failure
    } catch (failure: MapRelayUnavailable) {
        throw failure
    } catch (failure: io.github.kangqiovo.rinlo.chat.ChatBackupFailure) {
        throw failure
    } catch (failure: io.github.kangqiovo.rinlo.chat.GroupDirectoryException) {
        throw failure
    } catch (failure: DirectChatFailure) {
        throw failure
    } catch (failure: AdminFailure) {
        throw failure
    } catch (failure: MatrixServerException) {
        if (stage == SessionStage.PASSWORD_LOGIN) {
            val reason = passwordLoginFailure(failure)
            throw MatrixSessionFailure(stage, reason, failure.restrictionReason(reason))
        }
        if (stage == SessionStage.DEVICE_MANAGEMENT && failure.statusCode.value in setOf(408, 504))
            throw MatrixSessionFailure(stage, SessionFailureReason.DEVICE_TIMEOUT)
        val errorCode = (failure.errorResponse as? ErrorResponse.CustomErrorResponse)?.errorCode
        if (failure.statusCode == HttpStatusCode.Unauthorized && errorCode == "M_TOTP_REQUIRED")
            throw MatrixSessionFailure(stage, SessionFailureReason.TOTP_REQUIRED)
        if (failure.statusCode == HttpStatusCode.Forbidden && errorCode == "M_TOTP_INVALID")
            throw MatrixSessionFailure(stage, SessionFailureReason.TOTP_INVALID)
        val reason = when (failure.statusCode) {
            HttpStatusCode.Forbidden -> if (stage == SessionStage.DEVICE_MANAGEMENT)
                SessionFailureReason.CREDENTIALS_REJECTED else unavailable
            HttpStatusCode.Conflict -> if (stage == SessionStage.NICKNAME_PROFILE && errorCode == "M_NICKNAME_RESERVED")
                SessionFailureReason.NICKNAME_RESERVED else unavailable
            HttpStatusCode.BadRequest -> when (stage) {
                SessionStage.NICKNAME_PROFILE -> SessionFailureReason.INVALID_NICKNAME
                else -> unavailable
            }
            HttpStatusCode.TooManyRequests -> SessionFailureReason.RATE_LIMITED
            else -> unavailable
        }
        throw MatrixSessionFailure(stage, reason)
    } catch (failure: Exception) {
        if (stage == SessionStage.PASSWORD_LOGIN) throw MatrixSessionFailure(stage, passwordLoginFailure(failure))
        if (stage == SessionStage.DEVICE_MANAGEMENT &&
            (failure is HttpRequestTimeoutException || failure is java.net.SocketTimeoutException))
            throw MatrixSessionFailure(stage, SessionFailureReason.DEVICE_TIMEOUT)
        throw MatrixSessionFailure(stage, unavailable)
    } catch (_: LinkageError) {
        throw MatrixSessionFailure(stage, unavailable)
    }
}

internal fun HttpResponse.requireGatewayJson() {
    check(status == HttpStatusCode.OK && contentType()?.withoutParameters() == ContentType.Application.Json)
}
