package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.session.RINLO_SERVER_NAME

private const val defaultServerSuffix = ":$RINLO_SERVER_NAME"

/** Keep provider-owned technical references short in labels and copy actions. */
fun defaultServerIdentifierLabel(value: String): String {
    when (value.firstOrNull()) {
        '@', '!', '$' -> Unit
        else -> return value
    }
    if (!value.endsWith(defaultServerSuffix, ignoreCase = true)) return value
    val reference = value.dropLast(defaultServerSuffix.length)
    if (reference.length < 2 || reference.any { it == ':' || it.isWhitespace() || it.isISOControl() }) return value
    return if (reference.startsWith('@')) reference.removePrefix("@") else reference
}

/** Account IDs stay in routing and lookup. UI labels use a nickname or the local account label. */
internal fun accountDisplayName(nickname: String?, userId: String): String {
    val name = nickname.orEmpty().trim()
    return if (name.isNotEmpty() && !(name.startsWith('@') && ':' in name)) name else userId.localAccountLabel()
}

internal fun visibleAccountNumber(userId: String): String? =
    userId.localAccountLabel().takeIf { it.length == 8 && it.all { digit -> digit in '0'..'9' } }

private fun String.localAccountLabel() = removePrefix("@").substringBefore(':')
