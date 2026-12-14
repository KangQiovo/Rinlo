package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.*
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal val AdminReportReason.label: StringResource
    get() = when (this) {
        AdminReportReason.SPAM -> Res.string.admin_report_spam
        AdminReportReason.SCAM -> Res.string.admin_report_scam
        AdminReportReason.ABUSE -> Res.string.admin_report_abuse
        AdminReportReason.SEXUAL -> Res.string.admin_report_sexual
        AdminReportReason.VIOLENCE -> Res.string.admin_report_violence
        AdminReportReason.PRIVACY -> Res.string.admin_report_privacy
        AdminReportReason.OTHER -> Res.string.admin_report_other
    }

private val AdminReportStatus.label: StringResource
    get() = when (this) {
        AdminReportStatus.OPEN -> Res.string.admin_report_open
        AdminReportStatus.RESOLVED -> Res.string.admin_report_resolved
        AdminReportStatus.DISMISSED -> Res.string.admin_report_dismissed
    }

internal val AdminReportStatus.actionLabel: StringResource
    get() = when (this) {
        AdminReportStatus.OPEN -> error("A decision must close the report")
        AdminReportStatus.RESOLVED -> Res.string.admin_report_resolve
        AdminReportStatus.DISMISSED -> Res.string.admin_report_dismiss
    }

private fun RinloAdminActions.lookup(section: AdminSection, value: String) {
    load(section, 1, value, false, AdminAccountFilter.ALL)
}

@Composable
internal fun AdminReportTools(state: AdminState, actions: RinloAdminActions) {
    val filters = AdminReportStatus.entries.map { it.wire } + "all"
    val current = AdminReportFilter.parse(state.userSearch)
    val selected = filters.indexOf(current.status)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsGroup {
            SettingsChoice(
                stringResource(Res.string.admin_report_status), SettingsIcon.NOTIFICATIONS,
                AdminReportStatus.entries.map { stringResource(it.label) } + stringResource(Res.string.admin_report_all),
                selected,
            ) { index ->
                if (!state.busy && selected != index) actions.lookup(AdminSection.REPORTS,
                    AdminReportFilter(filters[index], current.roomId, current.eventId).searchKey())
            }
            current.roomId?.let { room ->
                SettingsRow(stringResource(Res.string.admin_review_all_rooms), icon = SettingsIcon.ROOMS,
                    summary = stringResource(Res.string.admin_review_current, defaultServerIdentifierLabel(room)) +
                        (current.eventId?.let { "\n" + stringResource(Res.string.admin_room_event) +
                            " ｜ " + defaultServerIdentifierLabel(it) } ?: ""),
                    enabled = !state.busy, onClick = { actions.lookup(AdminSection.REPORTS, current.status) })
            }
        }
        AppText(stringResource(Res.string.admin_report_help), style = RinloType.detail,
            color = LocalRinloColors.current.muted)
    }
}

@Composable
internal fun AdminMetadataTools(
    state: AdminState, actions: RinloAdminActions, search: String, onSearchChange: (String) -> Unit,
) {
    val rooms = state.section == AdminSection.ROOMS
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppText(stringResource(if (rooms) Res.string.admin_room_help else Res.string.admin_recall_help),
            style = RinloType.detail, color = LocalRinloColors.current.muted)
        AppSearchField(search, { onSearchChange(it.take(255)) },
            stringResource(if (rooms) Res.string.admin_room_query else Res.string.admin_recall_query))
        AppButton(stringResource(Res.string.admin_metadata_find), {
            actions.lookup(state.section, search.trim())
        }, enabled = !state.busy, primary = false, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun AdminMetadataLinks(userId: String, roomId: String, state: AdminState, actions: RinloAdminActions) {
    SettingsRow(
        stringResource(Res.string.admin_report_sender), icon = SettingsIcon.PROFILE,
        summary = defaultServerIdentifierLabel(userId), enabled = !state.busy,
        onClick = { actions.lookup(AdminSection.USERS, userId) },
    )
    SettingsRow(
        stringResource(Res.string.admin_report_room), icon = SettingsIcon.ROOMS,
        summary = defaultServerIdentifierLabel(roomId), enabled = !state.busy,
        onClick = { actions.lookup(AdminSection.ROOMS, roomId) },
    )
}

@Composable
internal fun AdminReportCard(
    report: AdminReport, state: AdminState, actions: RinloAdminActions, onReview: (AdminReportStatus) -> Unit,
) {
    var expanded by remember(report) { mutableStateOf(false) }
    SettingsGroup {
        SettingsRow(
            stringResource(Res.string.admin_report_heading, report.id, stringResource(report.reason.label)),
            summary = stringResource(Res.string.admin_reported_at, formatAdminTime(report.reportedAtMs)),
            value = stringResource(report.status.label), showArrow = false,
        )
        AdminMetadataLinks(report.userId, report.roomId, state, actions)
        SettingsRow(
            stringResource(if (expanded) Res.string.admin_report_less else Res.string.admin_report_more),
            icon = SettingsIcon.SEARCH, showArrow = false, onClick = { expanded = !expanded },
        )
        if (expanded) {
            SettingsRow(stringResource(Res.string.admin_reporter), summary = defaultServerIdentifierLabel(report.reporterId),
                showArrow = false)
            SettingsRow(stringResource(Res.string.admin_sent), summary = formatAdminTime(report.sentAtMs), showArrow = false)
            SettingsRow(stringResource(Res.string.admin_room_event), summary = defaultServerIdentifierLabel(report.eventId),
                showArrow = false)
            SettingsRow(stringResource(Res.string.admin_report_recall), icon = SettingsIcon.RECALLS,
                enabled = !state.busy, onClick = { actions.lookup(AdminSection.RECALLS, report.eventId) })
        }
        if (report.status == AdminReportStatus.OPEN) {
            for (decision in listOf(AdminReportStatus.RESOLVED, AdminReportStatus.DISMISSED)) {
                SettingsRow(stringResource(decision.actionLabel), enabled = state.canResolveReport(report, decision),
                    onClick = { onReview(decision) })
            }
        } else if (report.handledBy != null && report.handledAtMs != null) {
            SettingsRow(stringResource(Res.string.admin_report_handler),
                summary = stringResource(Res.string.admin_report_handled,
                    defaultServerIdentifierLabel(checkNotNull(report.handledBy)), formatAdminTime(checkNotNull(report.handledAtMs))),
                showArrow = false)
        }
    }
}
