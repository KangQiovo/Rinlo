package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun DeviceDiagnostics.feedbackWaitLabel(): String? {
    val seconds = feedbackWaitSeconds
    if (seconds <= 0) return null
    val time = listOfNotNull(
        (seconds / 3600).takeIf { it > 0 }, seconds / 60 % 60, seconds % 60,
    ).joinToString(":") { it.toString().padStart(2, '0') }
    return stringResource(Res.string.diag_feedback_wait, time)
}

@Composable
internal fun DiagnosticsForm(data: DeviceDiagnostics, correction: Boolean, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val knownRegion = !data.region.isNullOrBlank()
    var incorrect by remember(knownRegion) { mutableStateOf(!knownRegion) }
    var region by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val submitted = done || (correction && data.reported)
    val waitLabel = if (correction) null else data.feedbackWaitLabel()
    LaunchedEffect(waitLabel != null) { if (waitLabel != null) failed = false }
    val valid = if (correction) if (!incorrect) knownRegion else region.length <= 64 && message.length <= 500
        else message.isNotBlank() && message.length <= 500
    val dismiss = { if (!sending) onClose() }
    val title = when {
        submitted -> Res.string.diag_sent
        correction -> Res.string.diag_check
        else -> Res.string.diag_feedback
    }
    RinloDialog(
        show = true, onDismiss = dismiss, title = stringResource(title), secure = true,
        scrollContent = true, translucentGlass = true, dismissOnOutside = false,
    ) {
        if (submitted) {
            RinloDialogAction(stringResource(Res.string.cs_ok), onClose, primary = true, modifier = Modifier.fillMaxWidth())
            return@RinloDialog
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (correction) {
                val current = listOfNotNull(data.region, data.carrier).filter(String::isNotBlank)
                AppText(if (current.isEmpty()) stringResource(Res.string.diag_unknown) else current.joinToString(" | "),
                    style = RinloType.section)
                AppText(stringResource(Res.string.diag_data), style = RinloType.caption, color = LocalRinloColors.current.muted)
                if (knownRegion) BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val wrong = stringResource(Res.string.diag_incorrect)
                    if (maxWidth < 212.dp * LocalDensity.current.fontScale) {
                        AppSwitchItem(wrong, "", incorrect, enabled = !sending) { incorrect = it; failed = false }
                    } else {
                        AiSegmentedTabs(listOf(stringResource(Res.string.diag_correct), wrong), incorrect) {
                            if (!sending) {
                                incorrect = it
                                failed = false
                            }
                        }
                    }
                }
                if (incorrect) AppField(
                    region, { region = it; failed = false }, stringResource(Res.string.diag_region_input),
                    enabled = !sending, invalid = region.length > 64, helper = if (region.length > 64) "${region.length}/64" else null,
                    cornerRadius = 16.dp,
                )
            }
            if (!correction || incorrect) AppField(
                message, { message = it; failed = false },
                stringResource(if (correction) Res.string.diag_note else Res.string.diag_message),
                maxLines = 5, helper = "${message.length}/500", enabled = !sending,
                invalid = message.length > 500, cornerRadius = 16.dp,
            )
            if (waitLabel != null) AppText(waitLabel, style = RinloType.detail, color = LocalRinloColors.current.muted)
            else if (failed) AppText(stringResource(Res.string.diag_retry), style = RinloType.detail,
                color = LocalRinloColors.current.error)
            RinloDialogAction(
                stringResource(if (sending) Res.string.diag_sending else Res.string.diag_submit),
                onClick = {
                    if (!sending && !done && (!correction || !data.reported) && valid && waitLabel == null) {
                        failed = false
                        sending = true
                        scope.launch {
                            try {
                                done = withTimeoutOrNull(25_000) {
                                    if (correction) data.onReport?.invoke(!incorrect,
                                        if (incorrect) region.trim() else "", if (incorrect) message.trim() else "")
                                    else data.onFeedback?.invoke(message.trim())
                                } == true
                                failed = !done
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                sending = false
                            }
                        }
                    }
                }, primary = true, enabled = valid && !sending && waitLabel == null, modifier = Modifier.fillMaxWidth(),
            )
            RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss,
                enabled = !sending, modifier = Modifier.fillMaxWidth())
        }
    }
}
