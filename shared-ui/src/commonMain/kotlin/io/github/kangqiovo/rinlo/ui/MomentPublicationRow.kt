package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MomentDraftExitDialog(request: MomentDraftExit, action: (MomentsAction) -> Unit) {
    fun decide(choice: MomentDraftDecision) = action(MomentsAction.ResolveDraftExit(request, choice))
    RinloDialog(
        show = true,
        onDismiss = { decide(MomentDraftDecision.RESUME) },
        title = stringResource(Res.string.mp_keep_question),
        summary = stringResource(if (request.uploading) Res.string.mp_transfer_paused else Res.string.mp_exit_editor),
        scrollContent = true,
        translucentGlass = true,
        dismissOnOutside = false,
    ) {
        RinloDialogAction(stringResource(Res.string.mp_keep), { decide(MomentDraftDecision.KEEP) },
            primary = true, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.mp_discard), { decide(MomentDraftDecision.DISCARD) },
            destructive = true, modifier = Modifier.fillMaxWidth())
    }
}

internal fun LazyListScope.publicationRow(state: MomentsUiState, action: (MomentsAction) -> Unit) {
    val upload = state.publication ?: return
    item("publish-progress") {
        val stage = upload.stage
        val label = when (stage) {
            MomentPublishStage.PREPARING -> Res.string.mp_preparing
            MomentPublishStage.UPLOADING -> Res.string.mp_uploading
            MomentPublishStage.PROCESSING -> Res.string.mp_processing
            MomentPublishStage.PUBLISHING -> Res.string.mp_publishing
            MomentPublishStage.FAILED -> Res.string.mp_failed
            MomentPublishStage.COMPLETE -> Res.string.mp_complete
        }
        AppCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppText(stringResource(label), Modifier.weight(1f), style = RinloType.body)
                    when (stage) {
                        MomentPublishStage.COMPLETE -> Unit
                        MomentPublishStage.FAILED -> AppButton(stringResource(Res.string.mp_edit),
                            { action(MomentsAction.ReopenPublication) }, compact = true)
                        MomentPublishStage.PUBLISHING -> AppProgress(Modifier.size(22.dp))
                        else -> AppText("${upload.index} / ${upload.count}", style = RinloType.caption)
                    }
                }
                if (stage != MomentPublishStage.COMPLETE && stage != MomentPublishStage.FAILED) {
                    val live = if (stage == MomentPublishStage.PROCESSING && upload.processedPercent != null)
                        upload.processedPercent / 100f else upload.fraction
                    val shown by animateFloatAsState(live, tween(140))
                    ChatFileProgressBar(shown, Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (stage == MomentPublishStage.UPLOADING) {
                            AppText("${formatAdminBytes(upload.sent)} / ${formatAdminBytes(upload.size)}",
                                Modifier.weight(1f), style = RinloType.caption, color = LocalRinloColors.current.muted)
                        } else if (stage == MomentPublishStage.PROCESSING && upload.processedPercent != null) {
                            AppText("${upload.processedPercent}%", Modifier.weight(1f), style = RinloType.caption)
                        } else Spacer(Modifier.weight(1f))
                        if (stage != MomentPublishStage.PUBLISHING) AppButton(stringResource(Res.string.mp_stop),
                            { action(MomentsAction.CancelPublication) }, primary = false, compact = true)
                    }
                }
            }
        }
    }
}
