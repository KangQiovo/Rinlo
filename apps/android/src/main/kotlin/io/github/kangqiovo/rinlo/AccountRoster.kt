package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.session.MAX_RINLO_ACCOUNTS_PER_DEVICE

internal const val MAX_SAVED_RINLO_ACCOUNTS = MAX_RINLO_ACCOUNTS_PER_DEVICE

internal data class SavedRinloAccount(val namespace: String, val userId: String, val requiresSignIn: Boolean = false)

internal data class AccountRoster(
    val entries: List<SavedRinloAccount> = emptyList(),
    val activeNamespace: String? = null,
)

internal enum class AccountRosterIssue { CAPACITY, DUPLICATE, ACCOUNT_MISMATCH, FOREGROUND_CHANGED }

internal class AccountRosterFailure(val issue: AccountRosterIssue) :
    IllegalStateException("Rinlo local account selection: ${issue.name}")

internal data class StoredRinloAccount(val userId: String, val host: LoginHostRecord, val requiresSignIn: Boolean = false) {
    fun visible() = SavedRinloAccount(host.namespace, userId, requiresSignIn)
}

internal data class StoredAccountRoster(val active: LoginHostRecord, val entries: List<StoredRinloAccount>) {
    fun visible() = AccountRoster(entries.map(StoredRinloAccount::visible),
        active.namespace.takeIf { !active.needsSignIn && entries.any { entry -> entry.host == active && !entry.requiresSignIn } })

    fun withActive(host: LoginHostRecord) = copy(
        active = host,
        entries = entries.map { if (it.host.namespace == host.namespace) it.copy(host = host) else it },
    )

    fun retire(namespace: String, replacement: LoginHostRecord, signedOut: Boolean) = copy(
        active = replacement,
        entries = if (signedOut) entries.filterNot { it.host.namespace == namespace } else entries.map {
            if (it.host.namespace == namespace) it.copy(requiresSignIn = true) else it
        },
    )
}
