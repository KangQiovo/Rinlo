package io.github.kangqiovo.rinlo.session

import java.net.InetAddress
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

private const val MaxProofMillis = 120_000L
internal const val TrustedApprovalSeconds = 300
private const val MaxApprovalMillis = TrustedApprovalSeconds * 1_000L
private val Hex16 = Regex("[0-9a-f]{32}")
private val Hex32 = Regex("[0-9a-f]{64}")
private val AsciiDevice = Regex("[A-Za-z0-9._=+/-]{1,128}")

data class TrustedDeviceStatus(
    val enrolled: Boolean,
    val active: TrustedDeviceBinding?,
    val candidateAttempt: UUID?,
)

data class TrustedDeviceBinding(val deviceId: String, val attemptId: UUID, val generation: String, val keySha256: String)

class TrustedDeviceProofChallenge internal constructor(nonce: ByteArray, private val lease: TrustedDeviceLease) {
    private val value = nonce.copyOf()
    fun copyNonce() = value.copyOf()
    fun remainingMillis(elapsedMillis: Long) = lease.remainingMillis(elapsedMillis)
    override fun toString() = "TrustedDeviceProofChallenge(redacted)"
}

class TrustedDeviceApprovedCode internal constructor(code: CharArray, private val lease: TrustedDeviceLease) : AutoCloseable {
    private var chars: CharArray? = code
    fun remainingMillis(elapsedMillis: Long) = lease.remainingMillis(elapsedMillis)
    @Synchronized
    fun copyCode(elapsedMillis: Long): CharArray {
        check(remainingMillis(elapsedMillis) > 0)
        return checkNotNull(chars).copyOf()
    }
    @Synchronized
    override fun close() {
        chars?.fill('\u0000')
        chars = null
    }
    override fun toString() = "TrustedDeviceApprovedCode(redacted)"
}

class TrustedDevicePending internal constructor(
    val challengeId: String,
    val codeIssued: Boolean,
    val loginIp: String?,
    val userAgent: String?,
    val loginRegion: SessionLoginRegion?,
    val loginIsp: String?,
    val loginSuspectedVpn: Boolean,
    private val lease: TrustedDeviceLease,
    val loginVpn: Boolean? = null,
    val modelName: String? = null,
    val vpnWarning: Boolean = false,
    val purpose: TrustedRequestPurpose = TrustedRequestPurpose.Login,
) {
    fun remainingMillis(elapsedMillis: Long) = lease.remainingMillis(elapsedMillis)
    override fun toString() = "TrustedDevicePending(redacted)"
}

enum class TrustedDeviceDecision(internal val token: String, val approved: Boolean) {
    Approve("approve", true), Deny("deny", false),
    ApproveReset("approve_reset", true), DenyReset("deny_reset", false),
}

class TrustedDeviceLoginRequest internal constructor(
    private val account: ManagedLoginIdentifier,
    private val id: String,
    private val proof: String,
    lease: TrustedDeviceLease,
) {
    private val submitted = AtomicBoolean(false)
    private val window = TrustedApprovalWindow(lease)
    internal val expectedUserId: String? get() = account.expectedUserId

    internal fun matches(other: ManagedLoginIdentifier): Boolean =
        account.endpoint == other.endpoint && account.value == other.value

    fun remainingMillis(elapsedMillis: Long) = window.remainingMillis(elapsedMillis)

    fun awaitingApproval(elapsedMillis: Long) = !submitted.get() && remainingMillis(elapsedMillis) > 0L

    internal fun canCheckStatus(elapsed: Long) = !submitted.get() && window.canCheckStatus(elapsed)

    internal fun recordCodeLifetime(start: Long, duration: Long?) {
        if (!submitted.get()) window.recordCodeLifetime(start, duration)
    }

    internal fun statusFields(origin: String): JsonObject {
        require(account.endpoint.toString() == origin)
        return buildJsonObject {
            put("challengeId", id)
            put("requestProof", proof)
        }
    }

    internal fun grantFields(origin: String, password: CharArray, code: CharArray, elapsedMillis: Long): JsonObject {
        require(account.endpoint.toString() == origin)
        check(awaitingApproval(elapsedMillis))
        requireTrustedPassword(password)
        requireTrustedCode(code)
        return buildJsonObject {
            putManagedIdentifier(account)
            put("password", password.concatToString())
            put("challengeId", id)
            put("requestProof", proof)
            put("code", code.concatToString())
        }
    }

    internal fun claim() = check(submitted.compareAndSet(false, true))
    internal fun retryAfterDefiniteRejection() = submitted.set(false)
    override fun toString() = "TrustedDeviceLoginRequest(redacted)"
}

/** Login and password recovery share timekeeping only. Each request has its own window. */
internal class TrustedApprovalWindow(private val lease: TrustedDeviceLease) {
    @Volatile private var codeLease: TrustedDeviceLease? = null

    fun remainingMillis(elapsed: Long) = (codeLease ?: lease).remainingMillis(elapsed)

    // Approval can occur between the final poll and the request deadline, or while asleep.
    // Only a status check is permitted here. Submission still requires a live lease.
    fun canCheckStatus(elapsed: Long): Boolean =
        remainingMillis(elapsed) > 0L || (codeLease == null &&
            elapsed >= lease.deadline && elapsed - lease.deadline < MaxApprovalMillis)

    // Approval starts a separate lifetime. Later polls can shorten it, never restart it.
    @Synchronized
    fun recordCodeLifetime(start: Long, duration: Long?) {
        require(duration == null || duration in 1L..MaxApprovalMillis)
        if (!canCheckStatus(start)) return
        val previous = codeLease
        if (duration == null) {
            // Older login servers only issue codes valid until the initial request deadline.
            if (previous == null) codeLease = lease
        } else if (previous == null || duration < previous.remainingMillis(start)) {
            val maximum = MaxApprovalMillis - (start - lease.deadline).coerceAtLeast(0L)
            codeLease = TrustedDeviceLease(start, minOf(duration, maximum))
        }
    }
}

internal class TrustedDeviceLease(private val start: Long, duration: Long) {
    init { require(start >= 0L && duration in 1L..MaxApprovalMillis && start <= Long.MAX_VALUE - duration) }
    internal val deadline = start + duration

    internal fun remainingMillis(elapsed: Long): Long =
        if (elapsed < start) 0L else (deadline - elapsed).coerceAtLeast(0L)
}

internal fun requireTrustedPassword(password: CharArray) {
    if (Character.codePointCount(password, 0, password.size) !in 1..1024) {
        throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, SessionFailureReason.CREDENTIALS_REJECTED)
    }
}

internal fun requireTrustedCode(code: CharArray) {
    if (code.size != 6 || code.any { it !in '0'..'9' }) {
        throw MatrixSessionFailure(SessionStage.DEVICE_MANAGEMENT, SessionFailureReason.TOTP_INVALID)
    }
}

internal fun requireTrustedGeneration(value: String) {
    require(Hex16.matches(value))
}

internal fun requireTrustedRequestId(value: String) {
    require(Hex16.matches(value))
}

enum class TrustedLoginStatus { Waiting, Approved, Ended }

internal fun JsonObject.trustedLoginStatus(request: TrustedDeviceLoginRequest, start: Long): TrustedLoginStatus {
    val state = string("state")
    if (state == "approved" && "expiresInMs" in this) exact("state", "expiresInMs") else exact("state")
    return when (state) {
        "waiting" -> TrustedLoginStatus.Waiting
        "approved" -> {
            request.recordCodeLifetime(start, if ("expiresInMs" in this) integer("expiresInMs") else null)
            TrustedLoginStatus.Approved
        }
        "ended" -> TrustedLoginStatus.Ended
        else -> error("Unexpected trusted sign-in state")
    }
}

private fun JsonObject.exact(vararg fields: String) = check(keys == fields.toSet())
private fun JsonObject.string(key: String): String = (getValue(key) as JsonPrimitive).let {
    check(it.isString)
    it.content
}
private fun JsonObject.optionalString(key: String, limit: Int): String? =
    if (get(key) == null || get(key) === JsonNull) null else string(key).also { item ->
        check(item.isNotBlank() && item.length <= limit && item.none(Char::isISOControl))
    }
private fun JsonObject.bool(key: String): Boolean = (getValue(key) as JsonPrimitive).let {
    check(!it.isString)
    it.boolean
}
private fun JsonObject.integer(key: String): Long = (getValue(key) as JsonPrimitive).let {
    check(!it.isString)
    it.long
}
private fun JsonObject.lease(start: Long): TrustedDeviceLease {
    check(integer("expiresAt") > 0L)
    return TrustedDeviceLease(start, integer("expiresInMs"))
}
private fun String.attempt(): UUID = UUID.fromString(this).also { check(it.version() == 4 && it.variant() == 2 && it.toString() == this) }
private fun JsonObject.binding(): TrustedDeviceBinding {
    exact("deviceId", "attemptId", "generation", "keySha256")
    return TrustedDeviceBinding(
        string("deviceId").also { check(AsciiDevice.matches(it)) },
        string("attemptId").attempt(),
        string("generation").also(::requireTrustedGeneration),
        string("keySha256").also { check(Hex32.matches(it)) },
    )
}

internal fun JsonObject.trustedStatus(): TrustedDeviceStatus {
    exact("enrolled", "active", "candidateAttempt")
    val active = getValue("active").takeUnless { it === JsonNull }?.let { (it as JsonObject).binding() }
    val enrolled = bool("enrolled")
    check(enrolled || active == null)
    return TrustedDeviceStatus(enrolled, active, optionalString("candidateAttempt", 36)?.attempt())
}

internal fun JsonObject.trustedActivation(): TrustedDeviceBinding {
    exact("active")
    return (getValue("active") as JsonObject).binding()
}

internal fun JsonObject.trustedChallenge(start: Long): TrustedDeviceProofChallenge {
    exact("nonce", "expiresAt", "expiresInMs")
    check(integer("expiresInMs") in 1L..MaxProofMillis)
    val encoded = string("nonce")
    check(encoded.length == 44)
    val nonce = Base64.getDecoder().decode(encoded)
    check(nonce.size == 32 && Base64.getEncoder().encodeToString(nonce) == encoded)
    return TrustedDeviceProofChallenge(nonce, lease(start))
}

internal fun JsonObject.trustedDecision(field: String): Boolean {
    exact(field)
    return bool(field)
}

internal fun JsonObject.trustedPending(start: Long): TrustedDevicePending? {
    exact("pending")
    val item = getValue("pending").takeUnless { it === JsonNull } as JsonObject? ?: return null
    val basic = setOf("challengeId", "codeIssued", "loginIp", "userAgent", "expiresAt", "expiresInMs")
    check(item.keys.containsAll(basic) && (item.keys - basic).all {
        it == "loginRegion" || it == "loginIsp" || it == "loginSuspectedVpn" || it == "loginVpn" ||
            it == "modelName" || it == "vpnWarning" || it == "purpose"
    })
    val purpose = when {
        "purpose" !in item -> TrustedRequestPurpose.Login
        item.string("purpose") == "password_recovery" -> TrustedRequestPurpose.PasswordRecovery
        else -> error("Unknown approval purpose")
    }
    val region = item["loginRegion"]?.let {
        val objectValue = it as JsonObject
        check(objectValue.keys.all { name -> name in setOf("country", "province", "city", "countryCode") })
        objectValue.optionalString("countryCode", 2)?.let { code -> check(code.matches(Regex("[A-Z]{2}"))) }
        SessionLoginRegion(objectValue.optionalString("country", 120), objectValue.optionalString("province", 120),
            objectValue.optionalString("city", 120))
    }
    return TrustedDevicePending(
        item.string("challengeId").also(::requireTrustedRequestId),
        item.bool("codeIssued"),
        item.optionalString("loginIp", 45)?.also(::requireIpLiteral),
        item.optionalString("userAgent", 256),
        region,
        item.optionalString("loginIsp", 128),
        "loginSuspectedVpn" in item && item.bool("loginSuspectedVpn"),
        item.lease(start),
        item.loginVpnReport(),
        item.optionalString("modelName", 160),
        "vpnWarning" in item && item.bool("vpnWarning") && !item.bool("codeIssued"),
        purpose,
    )
}

private fun requireIpLiteral(value: String) {
    if (':' in value) {
        check(value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' })
        InetAddress.getByName(value) // A colon and the validated alphabet restrict this to a literal.
    } else {
        val octets = value.split(".")
        check(octets.size == 4 && octets.all { it.length in 1..3 && it.all { c -> c in '0'..'9' } && it.toInt() <= 255 })
    }
}

internal fun JsonObject.trustedApprovedCode(start: Long): TrustedDeviceApprovedCode {
    exact("code", "expiresAt", "expiresInMs")
    val chars = string("code").toCharArray()
    return try {
        requireTrustedCode(chars)
        TrustedDeviceApprovedCode(chars, lease(start))
    } catch (failure: Exception) {
        chars.fill('\u0000')
        throw failure
    }
}

internal fun JsonObject.trustedLoginRequest(account: ManagedLoginIdentifier, start: Long): TrustedDeviceLoginRequest {
    exact("challengeId", "requestProof", "expiresAt", "expiresInMs")
    val id = string("challengeId").also(::requireTrustedRequestId)
    val proof = string("requestProof").also { check(Hex32.matches(it)) }
    return TrustedDeviceLoginRequest(account, id, proof, lease(start))
}
