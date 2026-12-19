package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.LocalMigrationActions
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun LocalMigrationInvite(onOpen: () -> Unit, onLater: () -> Unit, onNever: () -> Unit) {
    RinloDialog(
        show = true, onDismiss = onLater, placement = DialogPlacement.Center,
        title = stringResource(Res.string.mt_invite_title), summary = stringResource(Res.string.mt_invite_message),
        scrollContent = true, translucentGlass = true, dismissOnOutside = false,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RinloDialogAction(stringResource(Res.string.mt_invite_open), onOpen,
                primary = true, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.mt_invite_later), onLater, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.mt_invite_never), onNever, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun LocalMigrationPage(
    actions: LocalMigrationActions, topPadding: Dp, visible: Boolean, foreground: Boolean,
    onTransfer: (() -> Unit)?, onUsePhrase: (() -> Unit)?,
) = key(actions) {
    var confirm by remember { mutableStateOf(false) }
    var overlayMounted by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var remaining by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<StringResource?>(null) }
    // The other application must be in the foreground to receive. Cancel on navigation or
    // owner loss, never merely because the source activity is paused.
    LaunchedEffect(visible, running) {
        if (!visible || !running) return@LaunchedEffect
        try {
            if (actions.source) {
                var window: AutoCloseable? = null
                try {
                    withTimeout(25_000L) { window = actions.offer() }
                    val started = TimeSource.Monotonic.markNow()
                    while (actions.isOffering()) {
                        remaining = (300 - started.elapsedNow().inWholeSeconds.toInt()).coerceIn(0, 300)
                        if (remaining == 0) break
                        delay(1_000L)
                    }
                } finally {
                    window?.close()
                }
                result = Res.string.mt_closed
            } else {
                withTimeout(30_000L) { actions.receive() }
                result = Res.string.mt_success
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            result = if (actions.source) Res.string.mt_prepare_failed else Res.string.mt_receive_failed
        } finally {
            remaining = 0
            running = false
        }
    }
    val interactive = visible && foreground && !overlayMounted && !confirm && result == null
    val button = stringResource(if (actions.source) Res.string.mt_start else Res.string.mt_receive)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(top = topPadding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SettingsGroup(stringResource(Res.string.mt_from)) {
                SettingsRow(stringResource(Res.string.mt_start_info), SettingsIcon.SWITCH_ACCOUNT,
                    summary = stringResource(Res.string.mt_scope))
            }
            if (remaining > 0) {
                SettingsGroup {
                    SettingsRow(stringResource(Res.string.mt_remaining, remaining), SettingsIcon.DEVICES,
                        summary = stringResource(Res.string.mt_switch))
                    SettingsRow(stringResource(Res.string.mt_cancel), destructive = true, enabled = interactive, onClick = {
                        remaining = 0
                        running = false
                    })
                }
            } else if (running) {
                Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) { AppProgress() }
            } else {
                SettingsGroup {
                    SettingsRow(button, SettingsIcon.DEVICES, enabled = interactive,
                        onClick = if (interactive) ({ confirm = true }) else null)
                }
            }
            AppText(stringResource(Res.string.mt_history), Modifier.padding(horizontal = 6.dp),
                style = RinloType.detail, color = LocalRinloColors.current.muted)
            if (!actions.source) HistoryRestoreActions(onTransfer, onUsePhrase, !running && visible && foreground)
        }
    }
    val message = result
    // Keep the same Miuix overlay host across cancel, stop and restart. Removing it mid-exit can
    // leave an invisible touch shield on the next offer. Never dismiss an active transfer on pause.
    val dismiss = { confirm = false; result = null }
    RinloDialog(show = visible && foreground && (confirm || message != null),
            onDismiss = dismiss, title = stringResource(Res.string.mt_title),
            summary = stringResource(message ?: if (actions.source) Res.string.mt_confirm_source else Res.string.mt_confirm_receive),
            scrollContent = true, translucentGlass = true, dismissOnOutside = false) {
            // Miuix removes the scrim after its exit transition. Keep controls underneath
            // inactive until they can receive touch again, including rapid cancel/reopen.
            DisposableEffect(Unit) {
                overlayMounted = true
                onDispose { overlayMounted = false }
            }
            if (message != null) RinloDialogAction(stringResource(Res.string.cs_ok), dismiss, primary = true,
                modifier = Modifier.fillMaxWidth())
            else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                RinloDialogAction(button, { if (confirm && !running) { confirm = false; running = true } },
                    primary = true, modifier = Modifier.fillMaxWidth())
                RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss, modifier = Modifier.fillMaxWidth())
            }
    }
}
