package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.*
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

private fun RinloAdminActions.reviewEvent(roomId: String, eventId: String) {
    load(AdminSection.REPORTS, 1, AdminReportFilter("all", roomId, eventId).searchKey(), false, AdminAccountFilter.ALL)
}

@Composable
internal fun AdminRecallCard(event: AdminRecall, state: AdminState, actions: RinloAdminActions) {
    SettingsGroup {
        AdminMetadataLinks(event.userId, event.roomId, state, actions)
        SettingsRow(stringResource(Res.string.admin_room_event),
            summary = defaultServerIdentifierLabel(event.eventId), showArrow = false)
        SettingsRow(stringResource(Res.string.admin_sent), summary = formatAdminTime(event.sentAtMs), showArrow = false)
        SettingsRow(stringResource(Res.string.admin_recalled), summary = formatAdminTime(event.requestedAtMs), showArrow = false)
        SettingsRow(stringResource(Res.string.admin_review_event), icon = SettingsIcon.SEARCH,
            summary = stringResource(Res.string.admin_review_recalled), enabled = !state.busy,
            onClick = { actions.reviewEvent(event.roomId, event.eventId) })
    }
}

@Composable
internal fun AdminCleanupMessages(
    preview: AdminRoomCleanup.Preview,
    state: AdminState,
    actions: RinloAdminActions,
    close: () -> Unit,
) {
    var expanded by remember(preview) { mutableStateOf(false) }
    var page by remember(preview) { mutableIntStateOf(0) }
    SettingsRow(
        title = stringResource(Res.string.admin_review_batch), icon = SettingsIcon.SEARCH,
        trailing = { PresenceChevron(expanded) }, showArrow = false,
        enabled = !state.busy, onClick = { expanded = !expanded },
    )
    if (!expanded) return
    val pages = remember(preview) { preview.messages.chunked(4) }
    val muted = LocalRinloColors.current.muted
    AppText(stringResource(Res.string.admin_review_batch_note), style = RinloType.detail, color = muted)
    if (pages.size > 1) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            AppButton(stringResource(Res.string.admin_previous_page), { if (page > 0) page-- },
                Modifier.weight(1f), enabled = page > 0, compact = true, primary = false)
            AppText("${page + 1}/${pages.size}", style = RinloType.caption)
            AppButton(stringResource(Res.string.admin_next_page), { if (page < pages.lastIndex) page++ },
                Modifier.weight(1f), enabled = page < pages.lastIndex, compact = true, primary = false)
        }
    }
    pages[page].forEach { message ->
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AppText(defaultServerIdentifierLabel(message.userId) + " ｜ " + formatAdminTime(message.sentAtMs),
                style = RinloType.section)
            AppText(stringResource(Res.string.admin_review_megolm) + " ｜ " + formatAdminBytes(message.contentBytes),
                style = RinloType.detail, color = muted)
            AppText(stringResource(Res.string.admin_room_event) + " ｜ " + defaultServerIdentifierLabel(message.eventId),
                style = RinloType.detail)
            RinloDialogAction(stringResource(Res.string.admin_review_event), {
                if (!state.busy && state.roomCleanup === preview && preview.remainingMillis() > 0) {
                    close()
                    actions.reviewEvent(preview.roomId, message.eventId)
                }
            }, enabled = !state.busy, modifier = Modifier.fillMaxWidth())
        }
    }
}
