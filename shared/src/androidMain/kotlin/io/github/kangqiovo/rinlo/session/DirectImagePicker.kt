package io.github.kangqiovo.rinlo.session

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val ChatImageLimit = 16 * 1024 * 1024

/** Read only a system-selected content URI. No file URI, external network request or persistent copy. */
suspend fun readChatImage(context: Context, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return@withContext null
    try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = input.readNBytes(ChatImageLimit + 1)
            if (bytes.isNotEmpty() && bytes.size <= ChatImageLimit) bytes
            else {
                bytes.fill(0)
                null
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
