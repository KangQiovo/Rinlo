package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import io.github.kangqiovo.rinlo.chat.ChatCacheRange
import io.github.kangqiovo.rinlo.chat.ChatStorageActions
import io.github.kangqiovo.rinlo.chat.ChatStoragePreview
import io.github.kangqiovo.rinlo.chat.ChatStorageResult
import io.github.kangqiovo.rinlo.chat.LocalStorageUsage
import io.github.kangqiovo.rinlo.chat.RinloDownloadUsage
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ChatStoragePanel(
    actions: ChatStorageActions,
    insets: PaddingValues,
    focused: Boolean,
    settingsReturn: Int,
    openSystem: () -> Unit,
    readDownloads: suspend () -> RinloDownloadUsage?,
    readUsage: suspend () -> LocalStorageUsage,
) = key(actions) {
    var usage by remember { mutableStateOf<LocalStorageUsage?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var manage by remember { mutableStateOf(false) }
    var range by remember { mutableStateOf(ChatCacheRange.MONTH) }
    var preview by remember { mutableStateOf<ChatStoragePreview?>(null) }
    var confirm by remember { mutableStateOf<ChatStoragePreview?>(null) }
    var result by remember { mutableStateOf<ChatStorageResult?>(null) }
    var attempt by remember { mutableStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var sampleFailed by remember { mutableStateOf(false) }
    // Only poll the volume counters. The encrypted cache inspection below
    // belongs to a user action and must not replace a pending cleanup ticket.
    LaunchedEffect(attempt, focused, settingsReturn) {
        if (!focused) return@LaunchedEffect
        scanning = true
        while (true) {
            val sample = try {
                withTimeoutOrNull(12_000L) { readUsage() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            sampleFailed = sample == null
            if (sample != null) usage = sample
            scanning = false
            delay(8_000L)
        }
    }
    LaunchedEffect(range, attempt, settingsReturn) {
        confirm = null
        manage = false
        preview = null
        failed = false
        preview = try {
            withTimeoutOrNull(12_000L) { actions.inspect(range) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        failed = preview == null
    }
    val options = listOf(
        stringResource(Res.string.chat_cache_month),
        stringResource(Res.string.chat_cache_week),
        stringResource(Res.string.chat_cache_all),
    )
    val snapshot = preview?.takeIf { it.range == range }
    val loading = scanning || (!failed && snapshot == null)
    val refresh: () -> Unit = {
        if (!clearing && !manage && confirm == null) {
            result = null
            preview = null
            attempt++
        }
    }
    PageWithRefresh(
        loading = loading, onRefresh = refresh, topContentPadding = insets.calculateTopPadding(),
        modifier = Modifier.fillMaxSize(), canRefresh = !clearing && !manage && confirm == null, showLoading = false,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(insets).padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val current = usage
                ChatStorageChart(current, scanning, snapshot, focused, readDownloads)
                if (failed || (!scanning && sampleFailed)) {
                    AppCard(Modifier.fillMaxWidth()) {
                        SettingsRow(
                            title = stringResource(Res.string.chat_cache_retry),
                            summary = stringResource(Res.string.chat_cache_failed),
                            enabled = !loading, onClick = refresh,
                        )
                    }
                }
                StorageCard(
                    title = stringResource(Res.string.chat_storage_chats),
                    size = snapshot?.let { sample ->
                        sample.accountDatabaseBytes?.let { formatAdminBytes(it + sample.queuedBytes) }
                            ?: stringResource(Res.string.chat_storage_missing)
                    } ?: "—",
                    summary = stringResource(Res.string.chat_storage_chats_info),
                    action = stringResource(Res.string.chat_storage_manage),
                    enabled = snapshot != null && !clearing,
                    onClick = { if (snapshot != null && preview === snapshot && !clearing) manage = true },
                )
                StorageCard(
                    title = stringResource(Res.string.chat_storage_cache),
                    size = snapshot?.receivedBytes?.let(::formatAdminBytes) ?: "—",
                    summary = when {
                        failed -> stringResource(Res.string.chat_cache_failed)
                        snapshot == null -> stringResource(Res.string.chat_cache_loading)
                        snapshot.eligibleFiles > 0 -> stringResource(Res.string.chat_storage_clearable,
                            formatAdminBytes(snapshot.eligibleBytes))
                        else -> stringResource(Res.string.chat_cache_none)
                    },
                    action = stringResource(Res.string.chat_storage_clear),
                    enabled = snapshot != null && snapshot.eligibleFiles > 0 && !clearing,
                    onClick = { if (preview === snapshot && !clearing) confirm = snapshot },
                )
                AppCard(Modifier.fillMaxWidth()) {
                    SettingsChoice(stringResource(Res.string.chat_cache_range), SettingsIcon.OVERVIEW,
                        options, range.ordinal) { index ->
                        if (confirm == null && !clearing && range.ordinal != index) {
                            result = null
                            preview = null
                            range = ChatCacheRange.entries[index]
                        }
                    }
                    result?.let { actual ->
                        SettingsRow(
                            title = stringResource(Res.string.chat_cache_result, formatAdminBytes(actual.removedBytes)),
                            summary = if (actual.skippedFiles > 0) stringResource(Res.string.chat_cache_skipped,
                                actual.skippedFiles) else null,
                        )
                    }
                }
                AppText(stringResource(Res.string.chat_storage_scope),
                    Modifier.padding(horizontal = 6.dp), color = LocalRinloColors.current.muted, style = RinloType.caption)
                SystemStorageRow(openSystem)
            }
        }
    }
    if (manage && snapshot != null) {
        RinloDialog(
            show = true, title = stringResource(Res.string.chat_storage_chats), onDismiss = { manage = false },
            summary = stringResource(Res.string.chat_cache_scope),
            scrollContent = true, translucentGlass = true, renderInRootScaffold = false,
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsRow(stringResource(Res.string.chat_storage_database),
                    value = snapshot.accountDatabaseBytes?.let(::formatAdminBytes) ?: stringResource(Res.string.chat_storage_missing))
                SettingsRow(stringResource(Res.string.chat_cache_queued), value = formatAdminBytes(snapshot.queuedBytes))
                SettingsRow(stringResource(Res.string.chat_cache_received), value = formatAdminBytes(snapshot.receivedBytes))
                RinloDialogAction(
                    label = stringResource(Res.string.chat_cache_clear),
                    enabled = snapshot.eligibleFiles > 0,
                    onClick = { manage = false; confirm = snapshot },
                    modifier = Modifier.fillMaxWidth(),
                )
                RinloDialogAction(stringResource(Res.string.nickname_cancel), { manage = false },
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }

    confirm?.let { snapshot ->
        RinloDialog(
            show = true,
            onDismiss = { if (!clearing) confirm = null },
            title = stringResource(Res.string.chat_cache_confirm, formatAdminBytes(snapshot.eligibleBytes)),
            summary = stringResource(Res.string.chat_cache_warning, options[snapshot.range.ordinal], snapshot.eligibleFiles),
            scrollContent = true, translucentGlass = true, renderInRootScaffold = false,
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                RinloDialogAction(
                    label = stringResource(if (clearing) Res.string.chat_cache_clearing else Res.string.chat_cache_clear),
                    onClick = {
                        if (!clearing && confirm === snapshot && preview === snapshot) {
                            clearing = true
                            result = null
                            scope.launch {
                                try {
                                    result = withTimeoutOrNull(18_000L) { actions.clear(snapshot) }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    result = null
                                } finally {
                                    preview = null
                                    confirm = null
                                    clearing = false
                                    if (result != null) attempt++ else failed = true
                                }
                            }
                        }
                    },
                    destructive = true, enabled = !clearing, modifier = Modifier.fillMaxWidth(),
                )
                RinloDialogAction(
                    stringResource(Res.string.nickname_cancel), { if (!clearing) confirm = null },
                    enabled = !clearing, modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun StorageCard(
    title: String,
    size: String,
    summary: String,
    action: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    AppCard(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(18.dp)) {
            val stack = maxWidth.value < 260 * LocalDensity.current.fontScale
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        AppText(title, style = RinloType.section)
                        AppText(size, style = RinloType.title)
                    }
                    if (!stack) AppButton(action, onClick, enabled = enabled, compact = true)
                }
                AppText(summary, style = RinloType.detail, color = LocalRinloColors.current.muted)
                if (stack) AppButton(action, onClick, Modifier.fillMaxWidth(), enabled = enabled, compact = true)
            }
        }
    }
}

@Composable
internal fun SystemStorageRow(openSystem: () -> Unit) {
    AppCard(Modifier.fillMaxWidth()) {
        SettingsRow(
            title = stringResource(Res.string.chat_storage_system),
            summary = stringResource(Res.string.chat_storage_system_hint),
            icon = SettingsIcon.DEVICES, onClick = openSystem,
        )
    }
}
