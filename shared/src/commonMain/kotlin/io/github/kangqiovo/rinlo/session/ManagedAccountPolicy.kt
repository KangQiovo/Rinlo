package io.github.kangqiovo.rinlo.session

const val RINLO_SERVER_NAME = "rinlo.invalid"
const val RINLO_SERVER_URL = "https://$RINLO_SERVER_NAME/"
const val MIN_REGISTRATION_PASSWORD_LENGTH = 8
const val MAX_NICKNAME_UNITS = 24
const val MAX_RINLO_ACCOUNTS_PER_DEVICE = 5

internal val issuedAccountNumber = Regex("[1-9][0-9]{7}")
internal val challengeTicket = Regex("[A-Za-z0-9_-]{43}")
private val accountNumberNamespace = Regex("[0-9]{8}")
private val systemNickname = Regex("uid_[0-9]{8}")

/** Every eight-digit number is reserved for account login, including numbers with a leading zero. */
fun normalizedAccountNumber(value: String): String? =
    normalizeCompatibilityCharacters(value.trim()).takeIf(accountNumberNamespace::matches)

/**
 * Public account identifiers for contact lookup, recovery and saved account bindings.
 * The verified directory lowercases both parts of the address. Only the server can
 * check the binding, and only its confirmed Matrix receipt identifies a local store.
 */
fun normalizeLoginIdentifier(value: String): String? {
    if (value.length > 320 || value.any(Char::isISOControl)) return null
    return normalizeContactIdentifier(value)?.lowercase()
}

/** Only the gateway can resolve a nickname, and only to a current administrator.
 * Keep mailbox-like input out of this path even when the address is malformed. */
fun normalizeSignInInput(value: String): String? {
    normalizeLoginIdentifier(value)?.let { return it }
    // Older administrator names can have up to 40 code points. An assigned
    // UID_… name remains an alias here and can never identify a local store.
    if (value.length > 320 || value.any(Char::isISOControl)) return null
    val name = value.trim().replace(nicknameWhitespace, " ")
    if (name.isEmpty() || !validNicknameLength(name, legacy = true)) return null
    val normalized = normalizeCompatibilityCharacters(name).trim()
    if (normalized.isEmpty() || '@' in normalized || "://" in normalized ||
        normalized.equals(RINLO_SERVER_NAME, ignoreCase = true) || normalized.endsWith(":$RINLO_SERVER_NAME", true)
    ) return null
    val digits = if (normalized.startsWith("uid_", ignoreCase = true)) normalized.drop(4) else normalized
    if (digits.length == 8 && digits.all(Char::isDigit) && !accountNumberNamespace.matches(digits)) return null
    return name
}

internal expect fun normalizeCompatibilityCharacters(value: String): String

/** The nickname limit counts ASCII as one unit and every other Unicode code point as two. */
fun isValidNewNickname(value: String): Boolean {
    if (value.length > 320 || value.any(Char::isISOControl)) return false
    val nickname = value.trim().replace(nicknameWhitespace, " ")
    val normalized = normalizeCompatibilityCharacters(nickname).trim()
    if (normalized.isEmpty() || accountNumberNamespace.matches(normalized) || systemNickname.matches(normalized.lowercase()) ||
        normalized.startsWith('@') && ':' in normalized || nickname.startsWith('@') && ':' in nickname
    ) return false
    return validNicknameLength(nickname, legacy = false)
}

private fun validNicknameLength(nickname: String, legacy: Boolean): Boolean {
    val limit = if (legacy) 40 else MAX_NICKNAME_UNITS
    var units = 0
    var index = 0
    while (index < nickname.length) {
        val char = nickname[index++]
        if (char.isHighSurrogate()) {
            if (index >= nickname.length || !nickname[index++].isLowSurrogate()) return false
        } else if (char.isLowSurrogate()) return false
        units += if (legacy || char.code <= 0x7F) 1 else 2
        if (units > limit) return false
    }
    return true
}

private val nicknameWhitespace = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+")

fun passwordCodePointCount(value: CharSequence): Int =
    value.indices.count { index ->
        !(value[index].isLowSurrogate() && index > 0 && value[index - 1].isHighSurrogate())
    }
