package io.github.kangqiovo.rinlo.session

enum class EmailVerificationReason { InvalidEmail, InvalidCode, RateLimited, AlreadyInUse, Unavailable }

class EmailVerificationFailure(val reason: EmailVerificationReason, val retryAfterSeconds: Int? = null) :
    IllegalStateException("Email verification unavailable: ${reason.name}")

sealed interface SignupEmailReply

class EmailCodeChallenge(val challengeId: String, val expiresInSeconds: Int, val retryAfterSeconds: Int) : SignupEmailReply

/** Short-lived public widget configuration. The website secret is never sent to the client. */
class SignupTurnstile(val siteKey: String, val state: String) : SignupEmailReply {
    init {
        require(Regex("[A-Za-z0-9_-]{1,128}").matches(siteKey))
        require(Regex("[A-Za-z0-9_-]{43}").matches(state))
    }

    override fun toString() = "SignupTurnstile(redacted)"
}

sealed interface SignupTurnstileResult {
    data object Cancelled : SignupTurnstileResult
    data object Failed : SignupTurnstileResult
    /** Only a fixed stage and numeric code are retained. No URL, script or provider text. */
    class Error(val stage: Stage, val code: Int = 0) : SignupTurnstileResult {
        enum class Stage { Startup, Page, Script, Http, Renderer, Port, Challenge, Timeout }
    }
}

class SignupTurnstileProof(val challenge: SignupTurnstile, internal val token: String) : SignupTurnstileResult {
    init { require(token.length in 1..2048 && token.all { it in '!'..'~' }) }
    override fun toString() = "SignupTurnstileProof(redacted)"
}

class SignupTurnstileRejected : IllegalStateException("Registration challenge expired or rejected")

fun isValidVerificationEmail(value: String): Boolean = normalizeContactEmail(value) != null

fun isVerificationCode(value: CharSequence): Boolean = value.length == 6 && value.all { it in '0'..'9' }
