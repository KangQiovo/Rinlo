package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

enum class HarnessState { SIGNED_OUT, STARTING, WAITING, SIGNED_IN, SIGNING_OUT, ERROR }

enum class HarnessInstall {
    CHECKING, ABSENT, DOWNLOADING, INSTALLED, UPDATE_REQUIRED, REMOVING, UNSUPPORTED, DOWNLOAD_FAILED, REMOVE_FAILED,
}

data class HarnessAccount(
    val state: HarnessState,
    val model: String = "",
    val signIn: () -> Unit,
    val cancel: () -> Unit,
    val signOut: () -> Unit,
    val agent: RinloAgent? = null,
    val install: HarnessInstall = HarnessInstall.ABSENT,
    val bytes: Long = 0,
    val total: Long = 0,
    val download: () -> Unit = {},
    val remove: () -> Unit = {},
)

/** The host owns the download and browser session. Neither stops when this page leaves composition. */
@Composable
internal fun RinloHarnessCard(account: HarnessAccount, enabled: Boolean) {
    AppCard(Modifier.fillMaxWidth().testTag("rinlo-harness")) {
        Column(Modifier.fillMaxWidth()) {
            when (account.install) {
                HarnessInstall.ABSENT, HarnessInstall.UPDATE_REQUIRED, HarnessInstall.DOWNLOAD_FAILED -> HarnessDownload(account)
                HarnessInstall.DOWNLOADING -> HarnessProgress(account)
                HarnessInstall.INSTALLED -> HarnessLogin(account, enabled)
                HarnessInstall.CHECKING -> HarnessHeader(Res.string.harness_checking, busy = true)
                HarnessInstall.REMOVING -> HarnessHeader(Res.string.harness_removing, busy = true)
                HarnessInstall.UNSUPPORTED -> HarnessHeader(Res.string.harness_unsupported)
                HarnessInstall.REMOVE_FAILED -> HarnessHeader(Res.string.harness_remove_failed)
            }
            val removable = when (account.install) {
                HarnessInstall.INSTALLED, HarnessInstall.UPDATE_REQUIRED, HarnessInstall.REMOVE_FAILED -> true
                HarnessInstall.UNSUPPORTED, HarnessInstall.DOWNLOAD_FAILED -> account.bytes > 0
                else -> false
            }
            if (removable) HarnessRemoval(account)
        }
    }
}

@Composable
private fun HarnessHeader(
    status: StringResource,
    busy: Boolean = false,
    title: StringResource = Res.string.harness_title,
) {
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        SettingsRow(
            title = stringResource(title),
            summary = stringResource(status),
            icon = SettingsIcon.PROFILE,
            trailing = if (busy) ({ AppProgress() }) else null,
            showArrow = false,
        )
    }
}

@Composable
private fun HarnessActions(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@Composable
private fun HarnessDownload(account: HarnessAccount) {
    val retry = account.install == HarnessInstall.DOWNLOAD_FAILED
    val update = account.install == HarnessInstall.UPDATE_REQUIRED
    HarnessHeader(when {
        retry -> Res.string.harness_download_failed
        update -> Res.string.harness_update_required
        else -> Res.string.harness_optional
    })
    HarnessActions {
        val size = if (account.total > 0) stringResource(Res.string.harness_download_size, formatAdminBytes(account.total))
            else stringResource(Res.string.harness_size_unknown)
        AppText(size, style = RinloType.detail, color = LocalRinloColors.current.muted)
        AppButton(
            label = stringResource(when {
                retry -> Res.string.harness_download_retry
                update -> Res.string.harness_update
                else -> Res.string.harness_download
            }),
            onClick = account.download,
            modifier = Modifier.fillMaxWidth().testTag("rinlo-harness-download"),
            primary = false,
        )
    }
}

@Composable
private fun HarnessProgress(account: HarnessAccount) {
    val done = account.bytes.coerceAtLeast(0L)
    HarnessHeader(Res.string.harness_background, busy = account.total <= 0, title = Res.string.harness_downloading)
    HarnessActions {
        if (account.total > 0) {
            val fraction = (done.toDouble() / account.total).coerceIn(0.0, 1.0)
            ChatFileProgressBar(fraction.toFloat(), Modifier.fillMaxWidth().testTag("rinlo-harness-progress"))
            AppText(
                stringResource(Res.string.harness_download_progress, formatAdminBytes(done),
                    formatAdminBytes(account.total), "${(fraction * 100).toInt()}%"),
                style = RinloType.detail,
            )
        } else {
            AppText(stringResource(Res.string.harness_downloaded, formatAdminBytes(done)), style = RinloType.detail)
        }
        AppButton(
            label = stringResource(Res.string.harness_download_cancel),
            onClick = account.remove,
            modifier = Modifier.fillMaxWidth().testTag("rinlo-harness-download-cancel"),
            primary = false,
        )
    }
}

@Composable
private fun HarnessLogin(account: HarnessAccount, enabled: Boolean) {
    val agent = account.agent?.takeIf { enabled && account.state == HarnessState.SIGNED_IN && account.model.isNotBlank() }
    if (agent != null) {
        RinloAgentEntry(
            agent = agent,
            model = account.model,
            host = "api.deepseek.com",
            title = stringResource(Res.string.agent_title),
            initiallyExpanded = true,
            requestError = Res.string.harness_request_failed,
            summary = stringResource(Res.string.harness_signed_in),
            icon = SettingsIcon.PROFILE,
            tag = "rinlo-harness-agent",
        )
    } else {
        val busy = account.state == HarnessState.STARTING || account.state == HarnessState.WAITING ||
            account.state == HarnessState.SIGNING_OUT
        val status = when {
            account.state == HarnessState.SIGNING_OUT -> Res.string.harness_signing_out
            account.state == HarnessState.STARTING -> Res.string.harness_starting
            account.state == HarnessState.WAITING -> Res.string.harness_waiting
            !enabled -> Res.string.harness_disabled
            account.state == HarnessState.ERROR -> Res.string.harness_error
            account.state == HarnessState.SIGNED_IN -> Res.string.harness_unavailable
            else -> Res.string.harness_browser
        }
        HarnessHeader(status, busy)
    }
    if (account.state == HarnessState.SIGNING_OUT) return
    HarnessActions {
        val button = Modifier.fillMaxWidth()
        when (account.state) {
            HarnessState.SIGNED_OUT, HarnessState.ERROR -> {
                if (enabled) AppText(
                    stringResource(Res.string.harness_session_note),
                    style = RinloType.detail,
                    color = LocalRinloColors.current.muted,
                )
                AppButton(
                    label = stringResource(if (account.state == HarnessState.ERROR) Res.string.harness_retry
                        else Res.string.harness_sign_in),
                    onClick = account.signIn,
                    enabled = enabled,
                    modifier = button.testTag("rinlo-harness-sign-in"),
                )
            }
            HarnessState.STARTING, HarnessState.WAITING -> AppButton(
                stringResource(Res.string.harness_cancel),
                onClick = account.cancel,
                modifier = button.testTag("rinlo-harness-cancel"),
                primary = false,
            )
            HarnessState.SIGNED_IN -> AppButton(
                stringResource(Res.string.harness_sign_out),
                onClick = account.signOut,
                modifier = button.testTag("rinlo-harness-sign-out"),
                primary = false,
            )
            HarnessState.SIGNING_OUT -> Unit
        }
    }
}

@Composable
private fun HarnessRemoval(account: HarnessAccount) {
    var confirm by remember(account.install) { mutableStateOf(false) }
    val dismiss = { confirm = false }
    Box(Modifier.testTag("rinlo-harness-remove")) {
        SettingsRow(
            title = stringResource(if (account.install == HarnessInstall.REMOVE_FAILED) Res.string.harness_remove_retry
                else Res.string.harness_remove),
            summary = stringResource(Res.string.harness_storage, formatAdminBytes(account.bytes.coerceAtLeast(0))),
            icon = SettingsIcon.RESET,
            destructive = true,
            showArrow = false,
            onClick = { confirm = true },
        )
    }
    RinloDialog(
        show = confirm, onDismiss = dismiss, scrollContent = true,
        title = stringResource(Res.string.harness_remove_title),
    ) {
        AppText(stringResource(Res.string.harness_remove_warning))
        RinloDialogAction(
            stringResource(Res.string.harness_remove),
            onClick = {
                if (confirm) {
                    confirm = false
                    account.remove()
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("rinlo-harness-remove-confirm"),
            destructive = true,
        )
        RinloDialogAction(
            stringResource(Res.string.nickname_cancel),
            onClick = dismiss,
            modifier = Modifier.fillMaxWidth().testTag("rinlo-harness-remove-cancel"),
        )
    }
}
