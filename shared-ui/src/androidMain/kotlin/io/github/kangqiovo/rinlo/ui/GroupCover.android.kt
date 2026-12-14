package io.github.kangqiovo.rinlo.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import io.github.kangqiovo.rinlo.media.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.io.encoding.Base64
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.stringResource

private const val MaxGroupCoverBytes = 1536 * 1024

private suspend fun Context.originalCoverGif(uri: Uri): String? = withContext(Dispatchers.IO) {
    if (uri.scheme != "content" || contentResolver.getType(uri)?.startsWith("video/", true) == true)
        return@withContext null
    val bytes = contentResolver.openInputStream(uri)?.use { it.readNBytes(MaxGroupCoverBytes + 1) }
        ?: return@withContext null
    try {
        if (bytes.size !in 14..MaxGroupCoverBytes || bytes.last() != 0x3b.toByte() ||
            bytes.decodeToString(0, 6) !in setOf("GIF87a", "GIF89a")) return@withContext null
        Base64.encode(bytes)
    } finally {
        bytes.fill(0)
    }
}

@Composable
internal actual fun GroupCoverControls(hasImage: Boolean, busy: Boolean, save: (String?) -> Unit) {
    val context = LocalContext.current.applicationContext
    val visibility = LocalCoverPickerVisibility.current
    val commit by rememberUpdatedState(save)
    var source by remember { mutableStateOf<Uri?>(null) }
    var crop by remember { mutableStateOf<AndroidPhotoCropDocument?>(null) }
    var gif by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var encoding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun reset() {
        gif = null
        crop = null
        source = null
        removing = false
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) {
        visibility(false)
        source = it
    }
    DisposableEffect(Unit) { onDispose { visibility(false) } }
    val uri = source
    if (uri != null) LaunchedEffect(uri) {
        var owned: AndroidPhotoCropDocument? = null
        try {
            withTimeout(20_000) {
                when (val selected = readPhotoCropSelection(context, uri)) {
                    is AndroidPhotoCropSelection.Still -> crop = selected.document.also { owned = it }
                    AndroidPhotoCropSelection.KeepOriginal -> gif = checkNotNull(context.originalCoverGif(uri))
                    AndroidPhotoCropSelection.Unavailable -> error("unsupported image")
                }
            }
            awaitCancellation()
        } catch (_: Exception) {
            ensureActive()
            failed = true
            reset()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { owned?.close() }
        }
    }
    val document = crop
    if (document != null) {
        RinloPageDialog(onDismissRequest = { if (!encoding) reset() }, canDismiss = !encoding) { close ->
            PhotoCropEditor(remember(document) { document.bitmap.asImageBitmap() }, PhotoCropShape.Banner,
                busy = encoding, onBack = close, onUsePhoto = { region ->
                    if (!encoding && !busy) {
                        encoding = true
                        scope.launch {
                            try {
                                val result = withTimeoutOrNull(15_000) {
                                    withContext(Dispatchers.IO) {
                                        document.encode(region, 1500, MaxGroupCoverBytes)?.let { bytes ->
                                            try { Base64.encode(bytes) } finally { bytes.fill(0) }
                                        }
                                    }
                                }
                                ensureActive()
                                if (result == null) failed = true else commit(result)
                                reset()
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                failed = true
                                reset()
                            } finally { encoding = false }
                        }
                    }
                })
        }
    }
    val preview = gif
    val title = stringResource(if (hasImage) Res.string.group_cover_change else Res.string.group_cover_pick)
    val hint = stringResource(Res.string.group_cover_visibility)
    val remove = stringResource(Res.string.group_cover_remove)
    val enabled = !busy && uri == null && !removing
    SettingsRow(title = title, icon = SettingsIcon.APPEARANCE, summary = hint, enabled = enabled, onClick = {
        if (enabled) {
            failed = false
            visibility(true)
            try { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
            catch (_: Exception) { visibility(false); failed = true }
        }
    })
    if (hasImage) SettingsRow(title = remove, icon = SettingsIcon.RESET, enabled = enabled,
        showArrow = false, destructive = true, onClick = { removing = true })
    if (uri != null && document == null && preview == null) AppProgress()
    if (failed) AppText(stringResource(Res.string.group_cover_invalid), color = LocalRinloColors.current.error)
    if (removing || preview != null) {
        RinloDialog(show = true, title = if (removing) remove else title, onDismiss = ::reset,
            placement = LocalDialogPlacement.current ?: DialogPlacement.Bottom,
            translucentGlass = true, scrollContent = true, dismissOnOutside = false) {
            if (preview != null) GroupCover(preview)
            AppText(if (removing) stringResource(Res.string.group_cover_remove_hint) else hint,
                style = RinloType.detail, color = LocalRinloColors.current.muted)
            RinloDialogAction(if (removing) remove else stringResource(Res.string.group_settings_save),
                { if (!busy && (removing || preview != null)) { commit(preview); reset() } },
                enabled = !busy, destructive = removing, primary = !removing, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.nickname_cancel), ::reset, modifier = Modifier.fillMaxWidth())
        }
    }
}
