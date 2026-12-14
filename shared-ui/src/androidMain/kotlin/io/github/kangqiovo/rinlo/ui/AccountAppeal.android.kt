package io.github.kangqiovo.rinlo.ui

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.media.*
import io.github.kangqiovo.rinlo.session.AccountAppeals
import io.github.kangqiovo.rinlo.session.AppealIssue
import io.github.kangqiovo.rinlo.session.AppealFailure
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal actual fun AccountAppealEntry(initial: String) {
    var open by remember(initial) { mutableStateOf(false) }
    SettingsRow(stringResource(Res.string.appeal_account), icon = SettingsIcon.EDIT, onClick = { open = true })
    if (open) AccountAppealForm(initial) { open = false }
}

@Composable
private fun AccountAppealForm(initial: String, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    var email by remember { mutableStateOf(initial.takeIf { it.contains('@') && !it.startsWith('@') }.orEmpty()) }
    var ticket by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var jpeg by remember { mutableStateOf<ByteArray?>(null) }
    var photo by remember { mutableStateOf<Uri?>(null) }
    var editor by remember { mutableStateOf<AndroidPhotoCropDocument?>(null) }
    var issue by remember { mutableStateOf<StringResource?>(null) }
    var submitted by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var retryAt by remember { mutableLongStateOf(0L) }
    var seconds by remember { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { photo = it }
    LaunchedEffect(retryAt) {
        while (true) {
            seconds = ((retryAt - SystemClock.elapsedRealtime() + 999L) / 1000L).coerceIn(0, 60).toInt()
            if (seconds == 0) break
            delay(500)
        }
    }
    DisposableEffect(Unit) { onDispose { jpeg?.fill(0); code = ""; ticket = null } }
    fun start(action: suspend () -> Unit) {
        if (busy) return
        issue = null
        busy = true
        scope.launch {
            try {
                withTimeout(30_000) { action() }
            } catch (error: Exception) {
                ensureActive()
                issue = when ((error as? AppealFailure)?.issue) {
                    AppealIssue.INVALID -> Res.string.appeal_invalid
                    AppealIssue.DUPLICATE -> Res.string.appeal_duplicate
                    AppealIssue.SLOW -> Res.string.appeal_slow
                    else -> Res.string.appeal_failed
                }
            } finally { busy = false }
        }
    }
    val selected = photo
    if (selected != null) LaunchedEffect(selected) {
        var document: AndroidPhotoCropDocument? = null
        try {
            val result = withTimeout(20_000) { readPhotoCropSelection(context, selected) }
            document = (result as AndroidPhotoCropSelection.Still).document
            editor = document
            awaitCancellation()
        } catch (_: Exception) {
            ensureActive()
            issue = Res.string.appeal_bad_image
            photo = null
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { document?.close() }
        }
    }
    val crop = editor
    if (crop != null) {
        fun reset() { editor = null; photo = null }
        RinloPageDialog(onDismissRequest = { if (!busy) reset() }, canDismiss = !busy) { back ->
            RinloSecureWindow(true)
            PhotoCropEditor(remember(crop) { crop.bitmap.asImageBitmap() }, PhotoCropShape.Free,
                busy = busy, onBack = back, onUsePhoto = { area ->
                    start {
                        try {
                            val data = crop.encode(area, 1500, 256 * 1024)
                            if (data == null) issue = Res.string.appeal_bad_image
                            else {
                                jpeg?.fill(0)
                                jpeg = data
                            }
                        } finally { reset() }
                    }
                })
        }
        return
    }
    val title = stringResource(Res.string.appeal_account)
    if (submitted) {
        RinloDialog(true, close, secure = true, title = title, summary = stringResource(Res.string.appeal_done),
            translucentGlass = true) {
            RinloDialogAction(stringResource(Res.string.dismiss), close, primary = true)
        }
        return
    }
    RinloDialog(show = true, onDismiss = { if (!busy) close() }, secure = true, title = title,
        summary = stringResource(Res.string.appeal_scope), scrollContent = true, translucentGlass = true,
        dismissOnOutside = false) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppField(email, {
                if (!busy && it.length <= 320 && it.none(Char::isISOControl)) {
                    email = it
                    ticket = null
                    code = ""
                    issue = null
                }
            }, stringResource(Res.string.recovery_email), enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            AuthButton(if (seconds > 0) stringResource(Res.string.appeal_again, seconds)
                else stringResource(Res.string.recovery_send_code), AuthIcon.SendCode, {
                start {
                    ticket = AccountAppeals.sendCode(email)
                    code = ""
                    retryAt = SystemClock.elapsedRealtime() + 60_000
                }
            }, enabled = !busy && email.contains('@') && seconds == 0)
            if (ticket != null) AppField(code, { if (it.length <= 6 && it.all { ch -> ch in '0'..'9' }) code = it },
                stringResource(Res.string.appeal_code), enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                visualTransformation = PasswordVisualTransformation())
            AppField(text, { if (it.codePointCount(0, it.length) <= 800) text = it },
                stringResource(Res.string.appeal_message), enabled = !busy, maxLines = 6)
            SettingsRow(stringResource(if (jpeg == null) Res.string.appeal_photo else Res.string.appeal_remove),
                icon = SettingsIcon.MOMENTS, enabled = !busy && selected == null, onClick = {
                    if (jpeg != null) {
                        jpeg?.fill(0)
                        jpeg = null
                    } else runCatching { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                        .onFailure { issue = Res.string.appeal_bad_image }
                })
            issue?.let { AppText(stringResource(it), style = RinloType.detail) }
            RinloDialogAction(stringResource(Res.string.appeal_submit), {
                val challenge = ticket ?: return@RinloDialogAction
                start {
                    AccountAppeals.submit(challenge, code, text, jpeg)
                    code = ""
                    ticket = null
                    jpeg?.fill(0)
                    submitted = true
                }
            }, primary = true, enabled = !busy && selected == null && ticket != null && code.length == 6 && text.isNotBlank())
            if (busy || selected != null) AppProgress()
            RinloDialogAction(stringResource(Res.string.nickname_cancel), close, enabled = !busy)
        }
    }
}
