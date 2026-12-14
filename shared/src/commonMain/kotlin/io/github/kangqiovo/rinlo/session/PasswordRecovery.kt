package io.github.kangqiovo.rinlo.session

enum class PasswordRecoveryMethod { Email, Authenticator, TrustedDevice }
enum class TrustedRequestPurpose { Login, PasswordRecovery }
enum class PasswordRecoveryStatus { Waiting, Approved, Ended }

/** Mail delivery needs the actual address. The other methods also accept a UID. */
fun normalizePasswordRecoveryIdentifier(value: String, method: PasswordRecoveryMethod): String? =
    normalizeLoginIdentifier(value)?.takeIf { method != PasswordRecoveryMethod.Email || '@' in it }

/** The status request stays bound to its original gateway and secret challenge. */
interface TrustedPasswordRecovery {
    fun remainingMillis(): Long
    suspend fun readStatus(): PasswordRecoveryStatus
}

class PasswordRecoveryChallenge(
    internal val id: String,
    val expiresInSeconds: Int,
    val trusted: TrustedPasswordRecovery? = null,
) {
    override fun toString() = "PasswordRecoveryChallenge(redacted)"
}

enum class PasswordRecoveryIssue { Invalid, RateLimited, Unavailable, Ended }

class PasswordRecoveryFailure(val issue: PasswordRecoveryIssue) : Exception()
