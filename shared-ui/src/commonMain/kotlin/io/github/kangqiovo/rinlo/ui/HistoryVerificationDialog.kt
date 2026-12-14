package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.HistoryVerificationPhase.*
import io.github.kangqiovo.rinlo.session.HistoryVerificationStep
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
fun HistoryVerificationDialog(
    step: HistoryVerificationStep?,
    restoreWithPhrase: ((HistoryVerificationStep) -> Unit)? = null,
    answer: (HistoryVerificationStep, Boolean) -> Unit,
) {
    val phase = step?.phase
    val summary = when (phase) {
        WAITING -> Res.string.history_transfer_waiting
        REQUEST -> Res.string.history_transfer_request
        COMPARE -> Res.string.history_transfer_compare
        SYNCING -> Res.string.history_transfer_syncing
        FINISHED -> Res.string.history_transfer_finished
        CONFIRMED -> Res.string.history_transfer_confirmed
        MISMATCH -> Res.string.history_transfer_mismatch
        NO_DEVICE -> Res.string.history_transfer_missing
        NO_BACKUP -> Res.string.history_transfer_no_backup
        NOT_READY -> Res.string.history_transfer_not_ready
        TIMED_OUT -> Res.string.history_transfer_timed_out
        SYNC_PENDING -> Res.string.history_transfer_pending
        PEER_STOPPED -> Res.string.history_transfer_stopped
        FAILED -> Res.string.history_transfer_failed
        null -> null
    }
    RinloDialog(
        show = step != null, secure = true, placement = DialogPlacement.Center,
        onDismiss = {
            if (step != null && phase != REQUEST && phase != COMPARE) answer(step, false)
        },
        title = stringResource(Res.string.history_transfer_title), summary = summary?.let { stringResource(it) },
        scrollContent = true,
    ) {
        if (step == null) return@RinloDialog
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            step.device?.let {
                AppText(stringResource(Res.string.history_transfer_other, it), style = RinloType.detail)
            }
            if (phase == COMPARE) {
                FlowRow(Modifier.fillMaxWidth().clearAndSetSemantics {},
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (value in step.numbers) AppText(value.toString(),
                        style = RinloType.title.copy(fontFamily = FontFamily.Monospace), color = LocalRinloColors.current.content)
                }
            }
            if (phase == COMPARE || phase == REQUEST) {
                RinloDialogAction(
                    stringResource(if (phase == COMPARE) Res.string.history_transfer_match else Res.string.history_transfer_ready),
                    { answer(step, true) }, primary = true, modifier = Modifier.fillMaxWidth(),
                )
            }
            if (step.canRetry) {
                RinloDialogAction(stringResource(Res.string.host_retry), { answer(step, true) },
                    primary = true, modifier = Modifier.fillMaxWidth())
                if (restoreWithPhrase != null) {
                    RinloDialogAction(stringResource(Res.string.history_phrase_restore), { restoreWithPhrase(step) },
                        modifier = Modifier.fillMaxWidth())
                }
            }
            val label = when (phase) {
                COMPARE -> Res.string.history_transfer_different
                REQUEST -> Res.string.history_transfer_cancel
                WAITING, SYNCING -> Res.string.history_transfer_minimize
                else -> Res.string.history_transfer_close
            }
            RinloDialogAction(stringResource(label), { answer(step, false) }, destructive = phase == COMPARE,
                modifier = Modifier.fillMaxWidth())
        }
    }
}
