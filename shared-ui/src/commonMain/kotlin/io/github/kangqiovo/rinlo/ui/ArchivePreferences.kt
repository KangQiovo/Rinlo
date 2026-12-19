package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.*
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import io.github.kangqiovo.rinlo.chat.ArchiveWindow
import io.github.kangqiovo.rinlo.chat.ChatStorageActions
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun rememberArchiveSearch(actions: ChatStorageActions?, foreground: Boolean): Boolean {
    val archive = actions?.archive ?: return false
    val window by archive.window.collectAsState()
    LaunchedEffect(archive) {
        try {
            archive.load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed read must leave automatic removals disabled.
        }
    }
    LaunchedEffect(archive, foreground, window) {
        if (!foreground || window?.range == null) return@LaunchedEffect
        // Avoid startup work. Backgrounding or switching accounts cancels the current sweep.
        delay(15_000L)
        while (true) {
            val next = try {
                withTimeoutOrNull(45_000L) { archive.checkIfDue() } ?: 60_000L
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the ciphertext and retry later.
                3_600_000L
            }
            delay(next)
        }
    }
    return window?.range != null
}

@Composable
internal fun ArchivePreferences(actions: ChatStorageActions) {
    val archive = actions.archive ?: return
    val window by archive.window.collectAsState()
    val report by archive.lastRun.collectAsState()
    val scope = rememberCoroutineScope()
    var failed by remember(archive) { mutableStateOf(false) }
    var pending by remember(archive) { mutableStateOf<ArchiveWindow?>(null) }
    fun set(value: ArchiveWindow) {
        if (pending != null) return
        pending = value
        scope.launch {
            try {
                archive.select(value)
                failed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                pending = null
            }
        }
    }
    SettingsGroup(stringResource(Res.string.archive_title)) {
        SettingsChoice(
            stringResource(Res.string.archive_retention), SettingsIcon.OVERVIEW,
            listOf(stringResource(Res.string.archive_off), stringResource(Res.string.archive_week),
                stringResource(Res.string.archive_month)),
            (pending ?: window ?: ArchiveWindow.OFF).ordinal,
        ) { index ->
            val choice = ArchiveWindow.entries[index]
            if (choice != window) set(choice)
        }
        SettingsRow(
            title = stringResource(Res.string.archive_search),
            summary = stringResource(Res.string.archive_scope),
            showArrow = false,
        )
        if (failed || (window == null && pending == null)) {
            SettingsRow(title = stringResource(Res.string.archive_failed),
                onClick = { set(ArchiveWindow.OFF) })
        }
        report?.let { last ->
            SettingsRow(
                title = stringResource(Res.string.chat_cache_result, formatAdminBytes(last.removedBytes)),
                summary = if (last.skippedFiles > 0) stringResource(Res.string.chat_cache_skipped, last.skippedFiles) else null,
                showArrow = false,
            )
        }
    }
}
