package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.AdminAccountFilter
import io.github.kangqiovo.rinlo.admin.AdminDiagnostic
import io.github.kangqiovo.rinlo.admin.AdminDiagnosticKind
import io.github.kangqiovo.rinlo.admin.AdminSection
import io.github.kangqiovo.rinlo.admin.AdminState
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

private val AdminDiagnosticKind.label
    get() = when (this) {
        AdminDiagnosticKind.CORRECT -> Res.string.admin_diagnostics_correct
        AdminDiagnosticKind.INCORRECT -> Res.string.admin_diagnostics_incorrect
        AdminDiagnosticKind.FEEDBACK -> Res.string.admin_diagnostics_feedback
    }

@Composable
internal fun AdminDiagnosticTools(state: AdminState, actions: RinloAdminActions) {
    val report = state.diagnostics
    val kinds = AdminDiagnosticKind.entries
    val current = kinds.indexOfFirst { it.wire == state.userSearch } + 1
    SettingsGroup(stringResource(Res.string.admin_diagnostics_period)) {
        if (report != null) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (kind in kinds) {
                    Column(Modifier.widthIn(min = 76.dp).weight(1f).semantics(mergeDescendants = true) {}) {
                        AppText(stringResource(kind.label), style = RinloType.detail, color = LocalRinloColors.current.muted)
                        AppText(report.count(kind).toString(), style = RinloType.title)
                    }
                }
            }
        }
        SettingsChoice(
            stringResource(Res.string.admin_diagnostics_filter), SettingsIcon.SEARCH,
            listOf(stringResource(Res.string.admin_diagnostics_all)) + kinds.map { stringResource(it.label) },
            current,
        ) { index ->
            if (!state.busy && index != current && index in 0..kinds.size) {
                val filter = kinds.getOrNull(index - 1)?.wire.orEmpty()
                actions.load(AdminSection.DIAGNOSTICS, 1, filter, false, AdminAccountFilter.ALL)
            }
        }
    }
}

@Composable
internal fun AdminDiagnosticCard(item: AdminDiagnostic, enabled: Boolean, open: () -> Unit) {
    SettingsGroup {
        SettingsRow(defaultServerIdentifierLabel(item.userId), summary = formatAdminTime(item.createdAt),
            value = stringResource(item.kind.label), enabled = enabled, onClick = open)
        Column(
            Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = open)
                .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) { DiagnosticBody(item, preview = true) }
    }
}

@Composable
private fun DiagnosticBody(item: AdminDiagnostic, preview: Boolean) {
    if (item.kind != AdminDiagnosticKind.FEEDBACK) {
        val region = item.region ?: stringResource(Res.string.moments_region_unknown)
        val location = listOfNotNull(region, item.carrier?.takeIf(String::isNotBlank)).joinToString(" ｜ ")
        VpnLabeledLine(item.vpn == true) { modifier ->
            AppText(stringResource(Res.string.admin_diagnostics_observed, location), modifier, style = RinloType.detail)
        }
        item.correction?.takeIf(String::isNotBlank)?.let {
            AppText(stringResource(Res.string.admin_diagnostics_suggested, it), style = RinloType.section)
        }
    }
    item.message?.takeIf(String::isNotBlank)?.let {
        AppText(it, style = RinloType.body, maxLines = if (preview) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun AdminDiagnosticDialog(item: AdminDiagnostic, actions: RinloAdminActions, close: () -> Unit) {
    RinloDialog(
        true, close, secure = true, translucentGlass = true, scrollContent = true,
        title = stringResource(item.kind.label),
        summary = defaultServerIdentifierLabel(item.userId) + " ｜ " + formatAdminTime(item.createdAt),
    ) {
        DiagnosticBody(item, preview = false)
        RinloDialogAction(stringResource(Res.string.admin_diagnostics_account), {
            close()
            actions.load(AdminSection.USERS, 1, item.userId, false, AdminAccountFilter.ALL)
        }, primary = true, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.announcement_close), close, modifier = Modifier.fillMaxWidth())
    }
}
