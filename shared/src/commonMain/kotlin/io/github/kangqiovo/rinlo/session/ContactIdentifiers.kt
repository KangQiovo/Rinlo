package io.github.kangqiovo.rinlo.session

private val mailbox = Regex("[a-zA-Z0-9!#$%&'*+/=?^_`{|}~.-]{1,64}@[a-zA-Z0-9.-]{3,190}")

fun normalizeContactEmail(value: String): String? {
    val email = value.trim()
    if (!mailbox.matches(email)) return null
    val local = email.substringBefore('@')
    if (local.startsWith('.') || local.endsWith('.') || ".." in local) return null
    val domain = email.substringAfter('@')
    val labels = domain.split('.')
    if (labels.size < 2 || labels.any { it.isEmpty() || it.length > 63 || it.startsWith('-') || it.endsWith('-') }) {
        return null
    }
    return "$local@${domain.lowercase()}"
}

fun normalizeContactIdentifier(value: String): String? =
    normalizedAccountNumber(value) ?: normalizeContactEmail(value)

data class VerifiedEmailStatus(val emailBound: Boolean, val verificationAvailable: Boolean)
