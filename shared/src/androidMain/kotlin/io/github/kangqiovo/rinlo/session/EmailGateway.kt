package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.clientserverapi.client.unauthenticated
import de.connect2x.trixnity.clientserverapi.client.useApi
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal const val emailClientPath = "/_rinlo/client/v1/email"

suspend fun sendRegistrationEmailCode(email: String, proof: SignupTurnstileProof? = null): SignupEmailReply =
    withPublicEmailGateway { requestEmailCode(email, requireAuth = false, proof = proof) }

suspend fun verifyRegistrationEmailCode(challengeId: String, code: CharArray): CharArray = try {
    withPublicEmailGateway { verifyEmailCode(challengeId, code) }
} finally {
    code.fill('\u0000')
}

private suspend fun <T> withPublicEmailGateway(action: suspend MatrixClientServerApiBaseClient.() -> T): T {
    val endpoint = Url(RINLO_SERVER_URL)
    return strictSessionEngine(endpoint).use { engine ->
        MatrixClientAuthProviderData.unauthenticated(endpoint).useApi(
            httpClientEngine = engine,
            httpClientConfig = { passwordLoginTransport() },
        ) { api -> api.baseClient.action() }
    }
}

internal suspend fun MatrixClientServerApiBaseClient.sendEmailCode(email: String, requireAuth: Boolean): EmailCodeChallenge =
    requestEmailCode(email, requireAuth) as? EmailCodeChallenge
        ?: throw EmailVerificationFailure(EmailVerificationReason.Unavailable)

internal suspend fun MatrixClientServerApiBaseClient.requestEmailCode(
    email: String, requireAuth: Boolean, proof: SignupTurnstileProof? = null,
): SignupEmailReply =
    withEmailVerificationErrors {
        val normalized = normalizeContactEmail(email) ?: throw EmailVerificationFailure(EmailVerificationReason.InvalidEmail)
        val response = emailRequest("send", requireAuth, buildJsonObject {
            put("email", normalized)
            if (proof != null) {
                check(!requireAuth)
                put("turnstileState", proof.challenge.state)
                put("turnstileToken", proof.token)
            }
        })
        if ("turnstile" in response) {
            check(!requireAuth && proof == null && response.size == 1)
            val widget = response.getValue("turnstile") as JsonObject
            check(widget.keys == setOf("siteKey", "state"))
            fun field(name: String) = widget.getValue(name).jsonPrimitive.also { check(it.isString) }.content
            return@withEmailVerificationErrors SignupTurnstile(field("siteKey"), field("state"))
        }
        val expires = response.getValue("expiresInSeconds").jsonPrimitive.also { check(!it.isString) }.int
        val retryAfter = response.getValue("retryAfterSeconds").jsonPrimitive.also { check(!it.isString) }.int
        check(expires in 1..3600 && retryAfter in 1..expires)
        EmailCodeChallenge(response.emailOpaqueValue("challengeId"), expires, retryAfter)
    }

internal suspend fun MatrixClientServerApiBaseClient.verifyEmailCode(challengeId: String, code: CharArray): CharArray =
    withEmailVerificationErrors {
        emailRequest("verify", requireAuth = false, emailCodePayload(challengeId, code))
            .emailOpaqueValue("verificationTicket").toCharArray()
    }

internal fun emailCodePayload(challengeId: String, code: CharArray): JsonObject {
    val value = code.concatToString()
    if (!challengeTicket.matches(challengeId) || !isVerificationCode(value)) {
        throw EmailVerificationFailure(EmailVerificationReason.InvalidCode)
    }
    return buildJsonObject {
        put("challengeId", challengeId)
        put("code", value)
    }
}

internal suspend fun MatrixClientServerApiBaseClient.emailRequest(path: String, requireAuth: Boolean, body: JsonObject): JsonObject =
    baseClient.preparePost("$emailClientPath/$path") {
        attributes.put(AuthRequired.attributeKey, if (requireAuth) AuthRequired.YES else AuthRequired.NEVER)
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 20_000 }
        setBody(body.toString())
    }.execute { response ->
        response.requireGatewayJson()
        response.body<JsonObject>()
    }

private fun JsonObject.emailOpaqueValue(key: String): String = getValue(key).jsonPrimitive.let {
    check(it.isString && challengeTicket.matches(it.content))
    it.content
}

internal suspend fun <T> withEmailVerificationErrors(action: suspend () -> T): T = try {
    action()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: EmailVerificationFailure) {
    throw failure
} catch (failure: MatrixServerException) {
    val error = failure.errorResponse
    val code = (error as? ErrorResponse.CustomErrorResponse)?.errorCode
    val reason = when {
        failure.statusCode == HttpStatusCode.TooManyRequests -> EmailVerificationReason.RateLimited
        code == "M_INVALID_CAPTCHA" -> throw SignupTurnstileRejected()
        code == "M_INVALID_EMAIL" -> EmailVerificationReason.InvalidEmail
        code == "M_INVALID_VERIFICATION_CODE" -> EmailVerificationReason.InvalidCode
        code == "M_EMAIL_IN_USE" -> EmailVerificationReason.AlreadyInUse
        else -> EmailVerificationReason.Unavailable
    }
    val retryAfter = (error as? ErrorResponse.LimitExceeded)?.retryAfterMillis?.takeIf { it > 0 }
        ?.coerceAtMost(86_400_000)?.let { ((it + 999L) / 1000L).toInt() }
    throw EmailVerificationFailure(reason, retryAfter)
} catch (_: Exception) {
    throw EmailVerificationFailure(EmailVerificationReason.Unavailable)
}
