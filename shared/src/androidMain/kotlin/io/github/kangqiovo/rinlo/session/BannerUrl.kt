package io.github.kangqiovo.rinlo.session

import java.net.IDN
import java.net.URI

private val encodedControl = Regex("%(?:[01][0-9a-f]|7f)", RegexOption.IGNORE_CASE)
private val bannerAuthority = Regex("""(\[[0-9a-fA-F:.]+]|[^:\[\]]+)(?::([0-9]{1,5}))?""")
private val numericSuffix = Regex("0x[0-9a-f]*|[0-9]+", RegexOption.IGNORE_CASE)

/** Never resolve, preview or fetch an administrator's destination during validation. */
actual fun validBannerUrl(value: String): Boolean {
    if (value.length !in 9..2048 || !value.startsWith("https://", ignoreCase = true) ||
        value.any { it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT } ||
        encodedControl.containsMatchIn(value)) return false
    return try {
        value.encodeToByteArray(throwOnInvalidSequence = true)
        val authority = URI(value).rawAuthority ?: return false
        if ('@' in authority || '%' in authority) return false
        val (raw, port) = bannerAuthority.matchEntire(authority)?.destructured ?: return false
        if (port.isNotEmpty() && port.toInt() !in 1..65535) return false
        if (raw.startsWith("[")) return true // URI has already validated the bracketed IPv6 literal.
        val host = IDN.toASCII(raw, IDN.USE_STD3_ASCII_RULES).removeSuffix(".")
        if (host.length !in 1..253) return false
        if (!numericSuffix.matches(host.substringAfterLast('.'))) return true
        val octets = host.split('.')
        octets.size == 4 && octets.all { it.toIntOrNull() in 0..255 && it.toIntOrNull().toString() == it }
    } catch (_: Exception) {
        false
    }
}
