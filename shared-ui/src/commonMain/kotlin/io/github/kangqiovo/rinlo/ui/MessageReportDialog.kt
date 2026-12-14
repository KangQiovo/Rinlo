package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ReportCategory
import io.github.kangqiovo.rinlo.chat.ReportOutcome
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MessageReportDialog(
    eventId: String,
    submit: suspend (String, ReportCategory) -> ReportOutcome,
    onDismiss: () -> Unit,
) = key(eventId) {
    val scope = rememberCoroutineScope()
    var reason by remember { mutableStateOf<ReportCategory?>(null) }
    var sending by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ReportOutcome?>(null) }
    val selected = reason
    val notice = when (result) {
        ReportOutcome.ACCEPTED -> Res.string.chat_report_sent
        ReportOutcome.DUPLICATE -> Res.string.chat_report_duplicate
        ReportOutcome.UNAVAILABLE -> Res.string.chat_report_unavailable
        ReportOutcome.RATE_LIMITED -> Res.string.chat_report_rate
        ReportOutcome.FAILED -> Res.string.chat_report_failed
        null -> if (selected == null) Res.string.chat_report_pick else Res.string.chat_report_privacy
    }
    RinloDialog(
        show = true, onDismiss = { if (!sending) onDismiss() },
        placement = DialogPlacement.Bottom, dismissOnOutside = false,
        title = if (selected == null || result != null) stringResource(Res.string.chat_report_action)
            else stringResource(selected.label),
        summary = stringResource(notice), scrollContent = selected != null, translucentGlass = true,
    ) {
        if (selected == null) {
            // Keep Cancel reachable in short windows, even with large text or seven reasons.
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(
                    Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReportCategory.entries.forEach { category ->
                        RinloDialogAction(stringResource(category.label), { reason = category }, modifier = Modifier.fillMaxWidth())
                    }
                }
                RinloDialogAction(stringResource(Res.string.nickname_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
            }
            return@RinloDialog
        }
        if (result == null || result == ReportOutcome.FAILED) {
            RinloDialogAction(
                stringResource(if (sending) Res.string.chat_report_sending else Res.string.chat_report_submit),
                onClick = {
                    if (!sending) {
                        sending = true
                        scope.launch {
                            try {
                                result = withTimeoutOrNull(20_000) { submit(eventId, selected) } ?: ReportOutcome.FAILED
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                result = ReportOutcome.FAILED
                            } finally {
                                sending = false
                            }
                        }
                    }
                },
                primary = true, enabled = !sending, modifier = Modifier.fillMaxWidth(),
            )
        }
        RinloDialogAction(
            stringResource(if (result == null || result == ReportOutcome.FAILED) Res.string.nickname_cancel else Res.string.rtc_close),
            onDismiss, enabled = !sending, modifier = Modifier.fillMaxWidth(),
        )
    }
}
