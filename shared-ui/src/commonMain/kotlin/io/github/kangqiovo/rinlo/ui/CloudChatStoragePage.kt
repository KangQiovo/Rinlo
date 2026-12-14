package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import io.github.kangqiovo.rinlo.chat.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private enum class CloudStep(val label: StringResource, val detail: StringResource, val command: BackupCommand? = null) {
    SAVE(Res.string.cs_save, Res.string.cs_save_detail, BackupCommand.SAVE),
    RESTORE(Res.string.cs_restore, Res.string.cs_restore_detail, BackupCommand.RESTORE),
    DELETE(Res.string.cs_delete, Res.string.cs_delete_detail, BackupCommand.DELETE),
    EXPORT(Res.string.cs_export, Res.string.cs_export_detail),
    IMPORT(Res.string.cs_import, Res.string.cs_import_detail),
}

private suspend fun <T> guardedCloudCall(block: suspend () -> T): T? = try {
    withTimeoutOrNull(25_000L) { block() }
} catch (_: Exception) {
    // Propagate cancellation when leaving this page, but allow retry after an SDK/request timeout.
    currentCoroutineContext().ensureActive()
    null
}

// A missing snapshot is a successful settings read and permits the first save.
private data class SavedPreferences(val timestamp: Long?)
private data class CloudResult(val step: CloudStep, val message: StringResource)

private class CloudSection<T : Any> {
    var value by mutableStateOf<T?>(null)
    var reading by mutableStateOf(true)
    var running by mutableStateOf<CloudStep?>(null)
    var revision by mutableIntStateOf(0)
    val busy get() = reading || running != null

    fun reload() {
        if (busy) return
        reading = true
        revision++
    }
}

@Composable
private fun <T : Any> rememberCloudSection(active: Boolean, version: Int = 0, read: suspend () -> T?): CloudSection<T> {
    val section = remember { CloudSection<T>() }
    LaunchedEffect(active, section.revision, version) {
        if (!active) {
            section.running = null
            return@LaunchedEffect
        }
        section.reading = true
        section.value = guardedCloudCall(read)
        section.reading = false
    }
    return section
}

private suspend fun CloudSection<BackupStatus>.applyCommand(actions: ChatStorageActions, command: BackupCommand): Boolean {
    val request = actions.cloud ?: return false
    var remaining = Int.MAX_VALUE
    // Each restore page gets its own deadline. Advance only with the server's next checked revision.
    do {
        val previous = value ?: return false
        val next = withTimeoutOrNull(25_000L) { request(command, previous) } ?: return false
        if (command == BackupCommand.RESTORE && next.remaining >= remaining) return false
        value = next
        remaining = next.remaining
    } while (command == BackupCommand.RESTORE && remaining > 0)
    return true
}

@Composable
internal fun CloudChatStoragePage(
    actions: ChatStorageActions, topPadding: Dp, active: Boolean,
    onTransfer: (() -> Unit)?, onUsePhrase: (() -> Unit)?,
): Unit = key(actions) {
    val keys = rememberCloudSection(active) { actions.cloud?.invoke(BackupCommand.STATUS, null) }
    var usageVersion by remember { mutableIntStateOf(0) }
    val statistics = actions.usage?.let { read ->
        rememberCloudSection(active, usageVersion) { read() }
    }
    val settings = actions.preferences
    val preferences = settings?.let { backup ->
        rememberCloudSection(active) { SavedPreferences(backup.read()) }
    }
    var pending by remember { mutableStateOf<CloudStep?>(null) }
    val results = remember { mutableStateListOf<CloudResult>() }
    var overlayMounted by remember { mutableStateOf(false) }
    val idle = active && pending == null && results.isEmpty() && !overlayMounted
    val reading = keys.reading || preferences?.reading == true
    val canRefresh = idle && !keys.busy && preferences?.busy != true

    LaunchedEffect(active, keys.running) {
        if (!active) {
            pending = null
            results.clear()
            return@LaunchedEffect
        }
        val step = keys.running ?: return@LaunchedEffect
        val error = try {
            if (keys.applyCommand(actions, checkNotNull(step.command))) null else Res.string.cs_failed
        } catch (failure: ChatBackupFailure) {
            when (failure.issue) {
                ChatBackupIssue.VERIFY_DEVICE -> Res.string.cs_verify
                ChatBackupIssue.REFRESH_REQUIRED -> Res.string.cs_outdated
                ChatBackupIssue.CONFLICT -> Res.string.cs_conflict
            }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            Res.string.cs_failed
        }
        keys.running = null
        usageVersion++
        results.add(CloudResult(step, when {
            error != null -> error
            step == CloudStep.RESTORE -> Res.string.cs_recovered
            else -> Res.string.cs_success
        }))
        // Successful key operations already returned a fresh status. On conflict, discard stale tickets.
        if (error != null) keys.reload()
    }
    if (settings != null && preferences != null) LaunchedEffect(active, preferences.running) {
        if (!active) return@LaunchedEffect
        val step = preferences.running ?: return@LaunchedEffect
        val success = guardedCloudCall {
            if (step == CloudStep.EXPORT) settings.save()
            else settings.restore(checkNotNull(preferences.value?.timestamp))
        } != null
        preferences.running = null
        results.add(CloudResult(step, if (success) Res.string.cs_success else Res.string.cs_failed))
        preferences.reload()
    }

    PageWithRefresh(
        loading = reading, onRefresh = {
            keys.reload()
            preferences?.reload()
            statistics?.reload()
        }, topContentPadding = topPadding,
        modifier = Modifier.fillMaxSize(), canRefresh = canRefresh, showLoading = false,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(top = topPadding).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (statistics != null) {
                    CloudUsageChart(statistics.value, statistics.reading)
                    if (statistics.value == null && !statistics.reading) {
                        SettingsGroup { CloudRetryRow(idle, statistics::reload) }
                    }
                }
                HistoryRestoreActions(onTransfer, onUsePhrase, idle && keys.running == null && preferences?.running == null)
                SettingsGroup(stringResource(Res.string.cs_keys)) {
                    val state = keys.value
                    val writable = idle && !keys.busy && state?.available == true && state.compatible
                    val hasManual = (state?.manual ?: 0) > 0
                    if (state == null && !keys.reading) {
                        CloudRetryRow(idle, keys::reload)
                    } else {
                        SettingsRow(stringResource(Res.string.cs_active), SettingsIcon.ROOMS,
                            summary = stringResource(when {
                                state == null -> Res.string.device_trust_loading
                                !state.available -> Res.string.cs_none
                                !state.compatible -> Res.string.cs_changed
                                else -> Res.string.cs_scope
                            }),
                            value = if (state?.available == true) stringResource(Res.string.cs_count, state.automatic) else null,
                            trailing = if (keys.busy) ({ AppProgress() }) else null, showArrow = false)
                    }
                    // Keep rows mounted on retry so the independent preferences stay under the user's finger.
                    SettingsRow(stringResource(Res.string.cs_manual), SettingsIcon.COPY,
                        summary = state?.savedAt?.let { formatTimeWithSeconds(it) + " | " + formatAdminBytes(state.bytes) }
                            ?: if (state != null) stringResource(Res.string.cs_empty) else null,
                        value = if (state != null && hasManual) stringResource(Res.string.cs_count, state.manual) else null,
                        showArrow = false)
                    SettingsRow(stringResource(Res.string.cs_save), enabled = writable && (state?.automatic ?: 0) > 0,
                        onClick = { pending = CloudStep.SAVE })
                    SettingsRow(stringResource(Res.string.cs_restore), enabled = writable && hasManual,
                        summary = if (keys.running == CloudStep.RESTORE && state != null && state.remaining > 0)
                            stringResource(Res.string.cs_left, state.remaining) else null,
                        onClick = { pending = CloudStep.RESTORE })
                    SettingsRow(stringResource(Res.string.cs_delete), enabled = writable && hasManual, destructive = true,
                        onClick = { pending = CloudStep.DELETE })
                }
                if (preferences != null) SettingsGroup(stringResource(Res.string.cs_config)) {
                    val saved = preferences.value
                    val writable = idle && !preferences.busy && saved != null
                    if (saved == null && !preferences.reading) {
                        CloudRetryRow(idle, preferences::reload)
                    } else {
                        SettingsRow(stringResource(Res.string.cs_export), SettingsIcon.CHAT_SETTINGS,
                            summary = stringResource(Res.string.cs_options), enabled = writable,
                            trailing = if (preferences.busy) ({ AppProgress() }) else null,
                            onClick = { pending = CloudStep.EXPORT })
                    }
                    SettingsRow(stringResource(Res.string.cs_import), SettingsIcon.RESET,
                        summary = saved?.timestamp?.let { formatTimeWithSeconds(it) }
                            ?: if (saved != null) stringResource(Res.string.cs_empty) else null,
                        enabled = writable && saved?.timestamp != null,
                        onClick = { pending = CloudStep.IMPORT })
                }
                ArchivePreferences(actions)
            }
        }
    }
    val choice = pending
    val target = if (choice?.command != null) keys else preferences
    val result = results.firstOrNull().takeIf { choice == null }
    val dismiss: () -> Unit = {
        if (choice != null) pending = null
        else if (result != null && results.firstOrNull() === result) results.removeAt(0)
    }
    val step = choice ?: result?.step
    RinloDialog(show = active && (choice != null && target != null || result != null),
        title = step?.let { stringResource(it.label) },
        summary = (result?.message ?: choice?.detail)?.let { stringResource(it) },
        onDismiss = dismiss, scrollContent = true, translucentGlass = true, dismissOnOutside = false) {
        DisposableEffect(Unit) {
            overlayMounted = true
            onDispose { overlayMounted = false }
        }
        if (choice != null && target != null) {
            RinloDialogAction(stringResource(choice.label), primary = true, destructive = choice == CloudStep.DELETE,
                modifier = Modifier.fillMaxWidth(), enabled = !target.busy, onClick = {
                    if (target.busy || pending != choice) return@RinloDialogAction
                    target.running = choice
                    pending = null
                })
            RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss, modifier = Modifier.fillMaxWidth())
        } else if (result != null) {
            RinloDialogAction(stringResource(Res.string.cs_ok), dismiss, primary = true, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun CloudRetryRow(enabled: Boolean, retry: () -> Unit) {
    SettingsRow(stringResource(Res.string.chat_cache_retry), SettingsIcon.DIAGNOSTICS,
        summary = stringResource(Res.string.cs_unavailable), enabled = enabled, onClick = retry)
}

@Composable
internal fun HistoryRestoreActions(onTransfer: (() -> Unit)?, onUsePhrase: (() -> Unit)?, ready: Boolean) {
    if (onTransfer == null && onUsePhrase == null) return
    SettingsGroup(stringResource(Res.string.history_recovery_title)) {
        if (onTransfer != null) SettingsRow(
            stringResource(Res.string.history_transfer_action), SettingsIcon.DEVICES,
            enabled = ready, onClick = onTransfer,
        )
        if (onUsePhrase != null) SettingsRow(
            stringResource(Res.string.history_phrase_restore), SettingsIcon.PRIVACY_SETTINGS,
            enabled = ready, onClick = onUsePhrase,
        )
    }
}
