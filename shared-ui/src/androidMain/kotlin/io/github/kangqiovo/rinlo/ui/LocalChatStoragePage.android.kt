package io.github.kangqiovo.rinlo.ui

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatStorageActions
import io.github.kangqiovo.rinlo.chat.LocalStorageUsage
import io.github.kangqiovo.rinlo.chat.RinloDownloadStorage
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

@Suppress("DEPRECATION")
private fun Context.hasUsageAccess(): Boolean = try {
    getSystemService(AppOpsManager::class.java)?.checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName,
    ) == AppOpsManager.MODE_ALLOWED
} catch (_: SecurityException) {
    false
}

private suspend fun Context.localUsage(): LocalStorageUsage = withContext(Dispatchers.IO) {
    check(hasUsageAccess())
    val uuid = checkNotNull(getSystemService(StorageManager::class.java)).getUuidForPath(dataDir)
    val stats = checkNotNull(getSystemService(StorageStatsManager::class.java))
    val own = stats.queryStatsForUid(uuid, Process.myUid())
    val profile = stats.queryStatsForUser(uuid, Process.myUserHandle())
    val disk = StatFs(dataDir.absolutePath)
    LocalStorageUsage(
        total = maxOf(stats.getTotalBytes(uuid), disk.totalBytes),
        available = disk.availableBytes,
        ownCode = own.appBytes,
        ownData = own.dataBytes,
        ownCache = own.cacheBytes,
        profileCode = profile.appBytes,
        profileData = profile.dataBytes,
    )
}

@Composable
internal actual fun LocalChatStoragePage(actions: ChatStorageActions, topPadding: Dp, active: Boolean) = key(actions) {
    val context = LocalContext.current.applicationContext
    val view = LocalView.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val insets = PaddingValues(top = topPadding)
    var allowed by remember(context) { mutableStateOf<Boolean?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var settingsReturn by remember { mutableIntStateOf(0) }
    var unavailable by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // A result code is not an authorization decision. Also refresh after external cache changes.
        settingsReturn++
        revision++
    }
    DisposableEffect(view, context) {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val listener = AppOpsManager.OnOpChangedListener { _, _ -> view.post { revision++ } }
        runCatching { ops?.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, context.packageName, listener) }
        onDispose { runCatching { ops?.stopWatchingMode(listener) } }
    }
    LaunchedEffect(active, focused, revision) {
        if (active) allowed = withContext(Dispatchers.IO) { context.hasUsageAccess() }
    }
    val target = Uri.fromParts("package", context.packageName, null)
    val openSystem: () -> Unit = {
        if (active && focused) {
            // Newer Settings exports this package-specific activity. Restrict the vendor action
            // to Settings and fall back to the public app info intent on earlier Android versions.
            unavailable = runCatching {
                launcher.launch(Intent("com.android.settings.APP_STORAGE_SETTINGS", target)
                    .setPackage("com.android.settings"))
            }.recoverCatching {
                launcher.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, target))
            }.isFailure
        }
    }
    when (allowed) {
        null -> Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) { AppProgress() }
        true -> ChatStoragePanel(actions, insets, focused && active, settingsReturn, openSystem,
            readDownloads = {
                val sample = withContext(Dispatchers.IO) {
                    if (!context.hasUsageAccess()) null
                    else RinloDownloadStorage.read(context.noBackupFilesDir, context.cacheDir)
                        .takeIf { context.hasUsageAccess() }
                }
                if (sample == null) allowed = false
                sample
            },
        ) {
            // Some vendors omit AppOps callbacks. Check both sides of the asynchronous stats query.
            val usage = try {
                context.localUsage()
            } finally {
                if (!withContext(Dispatchers.IO) { context.hasUsageAccess() }) allowed = false
            }
            check(allowed == true)
            usage
        }
        false -> UsageAccessGate(context, insets, openSystem) {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            runCatching { launcher.launch(Intent(intent).setData(target)) }
                .recoverCatching { launcher.launch(intent) }.isSuccess
        }
    }
    if (unavailable) {
        val dismiss = { unavailable = false }
        RinloDialog(
            show = true, onDismiss = dismiss, title = stringResource(Res.string.chat_storage_system),
            summary = stringResource(Res.string.chat_storage_system_unavailable), translucentGlass = true,
        ) {
            RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun UsageAccessGate(
    context: Context, insets: PaddingValues, openSystem: () -> Unit, launchSettings: () -> Boolean,
) {
    var explain by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var requested by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        val first = withContext(Dispatchers.IO) {
            val prefs = context.getSharedPreferences("local-storage-access", Context.MODE_PRIVATE)
            if (prefs.getBoolean("explained", false)) false else {
                prefs.edit().putBoolean("explained", true).apply()
                true
            }
        }
        if (first && !requested) explain = true
    }
    val grant = {
        explain = false
        requested = true
        unavailable = !launchSettings()
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(insets).padding(horizontal = 16.dp, vertical = 18.dp)) {
            Box(Modifier.fillMaxWidth().height(268.dp), contentAlignment = Alignment.Center) {
                AppButton(stringResource(Res.string.chat_storage_access), grant)
            }
            SystemStorageRow(openSystem)
        }
    }
    if (explain || unavailable) {
        val dismiss = { explain = false; unavailable = false }
        RinloDialog(
            show = true, onDismiss = dismiss, title = stringResource(Res.string.chat_storage_rationale),
            summary = stringResource(if (unavailable) Res.string.chat_storage_unavailable else Res.string.chat_storage_explanation),
            scrollContent = true, translucentGlass = true, dismissOnOutside = false, renderInRootScaffold = false,
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!unavailable) RinloDialogAction(
                    stringResource(Res.string.chat_storage_access), grant, primary = true, modifier = Modifier.fillMaxWidth(),
                )
                RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
