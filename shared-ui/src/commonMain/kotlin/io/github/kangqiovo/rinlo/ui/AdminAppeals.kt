package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

private val AppealStatus.label
    get() = when (this) {
        AppealStatus.PENDING -> Res.string.admin_appeal_pending
        AppealStatus.ACCEPTED -> Res.string.admin_appeal_accepted
        AppealStatus.REJECTED -> Res.string.admin_appeal_rejected
    }

@Composable
internal fun AdminAppealTools(state: AdminState, actions: RinloAdminActions) {
    val current = AppealStatus.fromSearch(state.userSearch)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsGroup {
            SettingsChoice(
                stringResource(Res.string.admin_report_status), SettingsIcon.EMAIL,
                AppealStatus.entries.map { stringResource(it.label) }, current.ordinal,
            ) { index ->
                if (!state.busy && index != current.ordinal) {
                    actions.load(AdminSection.APPEALS, 1, AppealStatus.entries[index].wire, false, AdminAccountFilter.ALL)
                }
            }
        }
        AppText(stringResource(Res.string.admin_appeal_help), style = RinloType.detail, color = LocalRinloColors.current.muted)
    }
}

@Composable
internal fun AdminAppealCard(
    item: AdminAppeal, state: AdminState, actions: RinloAdminActions, onReview: (AppealStatus?) -> Unit,
) {
    val enabled = state.hasCurrentAppeal(item)
    SettingsGroup {
        SettingsRow(defaultServerIdentifierLabel(item.userId), icon = SettingsIcon.PROFILE,
            summary = formatAdminTime(item.createdAt), enabled = enabled, value = stringResource(item.status.label),
            onClick = { actions.load(AdminSection.USERS, 1, item.userId, false, AdminAccountFilter.ALL) })
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AccountRestrictionBadge(item.deactivated)
            AppText(item.text, style = RinloType.body)
            val reviewTime = item.reviewedAt
            val reviewer = item.reviewer
            if (reviewTime != null && reviewer != null) {
                AppText(stringResource(Res.string.admin_appeal_reviewed, defaultServerIdentifierLabel(reviewer),
                    formatAdminTime(reviewTime)), style = RinloType.detail, color = LocalRinloColors.current.muted)
            }
        }
        if (item.hasImage) SettingsRow(stringResource(Res.string.admin_appeal_evidence), icon = SettingsIcon.SEARCH,
            enabled = enabled, onClick = { onReview(null) })
        if (item.status == AppealStatus.PENDING && item.userId != state.administratorId) {
            SettingsRow(stringResource(Res.string.admin_appeal_accept), enabled = enabled,
                onClick = { onReview(AppealStatus.ACCEPTED) })
            SettingsRow(stringResource(Res.string.admin_appeal_reject), enabled = enabled, destructive = true,
                onClick = { onReview(AppealStatus.REJECTED) })
        }
    }
}

@Composable
internal fun AdminAppealDialog(
    item: AdminAppeal, decision: AppealStatus?, actions: RinloAdminActions, close: () -> Unit,
) {
    val label = stringResource(when (decision) {
        null -> Res.string.admin_appeal_evidence
        AppealStatus.ACCEPTED -> Res.string.admin_appeal_accept
        AppealStatus.REJECTED -> Res.string.admin_appeal_reject
        AppealStatus.PENDING -> return
    })
    RinloDialog(true, close, secure = true, title = label, translucentGlass = true, scrollContent = true) {
        AppText(defaultServerIdentifierLabel(item.userId) + " ｜ " + formatAdminTime(item.createdAt), style = RinloType.detail)
        if (decision != null) {
            AppText(stringResource(Res.string.admin_appeal_help), style = RinloType.body)
            RinloDialogAction(label, {
                actions.resolveAppeal(item, decision)
                close()
            }, primary = decision == AppealStatus.ACCEPTED, destructive = decision == AppealStatus.REJECTED,
                modifier = Modifier.fillMaxWidth())
        } else {
            var loaded by remember(item) { mutableStateOf(false) }
            var bitmap by remember(item) { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(item) {
                try {
                    bitmap = withTimeoutOrNull(20_000L) {
                        val bytes = actions.appealEvidence(item) ?: return@withTimeoutOrNull null
                        try {
                            ensureActive()
                            decodeDirectImage(bytes, 1440)
                        } finally {
                            bytes.fill(0)
                        }
                    }
                } catch (_: Exception) {
                    ensureActive()
                } finally {
                    loaded = true
                }
            }
            val image = bitmap
            when {
                !loaded -> AppProgress(Modifier.size(32.dp))
                image == null -> AppText(stringResource(Res.string.admin_appeal_unavailable))
                else -> Image(image, label, Modifier.fillMaxWidth().heightIn(max = 440.dp), contentScale = ContentScale.Fit)
            }
        }
        RinloDialogAction(stringResource(if (decision == null) Res.string.announcement_close else Res.string.nickname_cancel),
            close, modifier = Modifier.fillMaxWidth())
    }
}
