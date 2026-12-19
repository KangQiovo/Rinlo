package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.MAX_RINLO_ACCOUNTS_PER_DEVICE
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.account_switch_add
import io.github.kangqiovo.rinlo.ui.resources.account_switch_admin
import io.github.kangqiovo.rinlo.ui.resources.account_switch_current
import io.github.kangqiovo.rinlo.ui.resources.account_switch_limit
import io.github.kangqiovo.rinlo.ui.resources.account_switch_reauth
import io.github.kangqiovo.rinlo.ui.resources.account_switch_retry
import io.github.kangqiovo.rinlo.ui.resources.auth_registered_account
import org.jetbrains.compose.resources.stringResource

data class SwitchableAccount(
    val userId: String,
    val nickname: String? = null,
    val isAdministrator: Boolean = false,
    val requiresSignIn: Boolean = false,
)

@Composable
fun AccountSwitchPage(
    accounts: List<SwitchableAccount>,
    activeUserId: String,
    busy: Boolean,
    onSwitch: (String) -> Unit,
    onAdd: () -> Unit,
    topPadding: Dp,
    switchFailed: Boolean = false,
) {
    val current = activeUserId.takeIf(String::isNotBlank)?.let { id ->
        accounts.firstOrNull { it.userId == id } ?: SwitchableAccount(id)
    }
    val otherAccounts = accounts.filter { it.userId != activeUserId }
    val count = otherAccounts.size + (if (current == null) 0 else 1)
    val atLimit = count >= MAX_RINLO_ACCOUNTS_PER_DEVICE
    val list = rememberLazyListState()
    if (switchFailed && !busy) {
        // A failed switch leaves the original session active. Keep it visible when the
        // dialog closes, even when the selected account was at the end of a short pane.
        LaunchedEffect(activeUserId) {
            if (current != null) list.scrollToItem(0)
        }
        OperationIssueDialog(stringResource(Res.string.account_switch_retry), secure = true)
    }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (busy) item("pending") { AppProgress(Modifier.fillMaxWidth()) }
        if (current != null) {
            item("current") {
                SettingsGroup { AccountSwitchRow(current, current = true, enabled = true, onSwitch = null) }
            }
        }
        if (otherAccounts.isNotEmpty()) {
            item("saved") {
                SettingsGroup {
                    otherAccounts.forEach { account ->
                        AccountSwitchRow(account, current = false, enabled = !busy, onSwitch = { onSwitch(account.userId) })
                    }
                }
            }
        }
        item("add") {
            SettingsGroup {
                SettingsRow(
                    title = stringResource(Res.string.account_switch_add),
                    icon = SettingsIcon.ADD,
                    summary = if (atLimit) stringResource(Res.string.account_switch_limit, MAX_RINLO_ACCOUNTS_PER_DEVICE) else null,
                    enabled = !busy && !atLimit,
                    showArrow = !atLimit,
                    onClick = onAdd.takeUnless { atLimit },
                )
            }
        }
    }
}

@Composable
private fun AccountSwitchRow(account: SwitchableAccount, current: Boolean, enabled: Boolean, onSwitch: (() -> Unit)?) {
    val accountLabel = accountDisplayName(null, account.userId)
    val title = accountDisplayName(account.nickname, account.userId)
    val status = when {
        current -> stringResource(Res.string.account_switch_current)
        account.requiresSignIn -> stringResource(Res.string.account_switch_reauth)
        else -> null
    }
    val identifier = if (visibleAccountNumber(account.userId) != null) {
        stringResource(Res.string.auth_registered_account, accountLabel)
    } else accountLabel
    val summary = listOfNotNull(status, identifier.takeUnless { accountLabel == title }).joinToString(" | ").ifEmpty { null }
    SettingsRow(
        title = title,
        summary = summary,
        leading = { IdentityAvatar(title, size = 36.dp) },
        trailing = if (account.isAdministrator) ({ AccountAdministratorBadge() }) else null,
        enabled = enabled,
        onClick = onSwitch,
    )
}

@Composable
internal fun AccountAdministratorBadge(modifier: Modifier = Modifier) {
    val colors = LocalRinloColors.current
    AppSurface(modifier, shape = RoundedCornerShape(8.dp), color = colors.errorContainer) {
        AppText(
            stringResource(Res.string.account_switch_admin),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = RinloType.caption,
            color = colors.onErrorContainer,
        )
    }
}
