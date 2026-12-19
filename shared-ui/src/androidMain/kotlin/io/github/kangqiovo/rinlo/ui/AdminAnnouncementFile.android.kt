package io.github.kangqiovo.rinlo.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.kangqiovo.rinlo.admin.AdminAnnouncementFile
import io.github.kangqiovo.rinlo.session.MaxAnnouncementBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

@Composable
internal actual fun rememberAnnouncementFilePicker(
    onResult: (AdminAnnouncementFile?) -> Unit,
): () -> Unit {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val scope = rememberCoroutineScope()
    val result by rememberUpdatedState(onResult)
    var reading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null && !reading) {
            reading = true
            scope.launch {
                try {
                    val file = try {
                        runInterruptible(Dispatchers.IO) { resolver.readAnnouncement(uri) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    result(file)
                } finally {
                    reading = false
                }
            }
        }
    }
    return {
        if (!reading) try {
            // Markdown is also advertised as plain text or binary by some document providers.
            picker.launch(arrayOf("text/*", "application/markdown", "application/x-markdown",
                "application/octet-stream", "application/xhtml+xml"))
        } catch (_: RuntimeException) {
            result(null)
        }
    }
}

private fun ContentResolver.readAnnouncement(uri: Uri): AdminAnnouncementFile? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
    } ?: return null
    // Providers can omit or under-report SIZE. Read one extra byte so truncation is never accepted.
    return openInputStream(uri)?.use { input ->
        AdminAnnouncementFile.decode(name, input.readNBytes(MaxAnnouncementBytes + 1))
            ?.also { if (it.isHtml && !validAnnouncementHtml(it.text)) return null }
    }
}
