package io.github.kangqiovo.rinlo.session

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import android.os.CancellationSignal
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

const val ChatFileLimit = 300L * 1024 * 1024
const val ChatFileTransferTimeoutMillis = 30L * 60 * 1_000

// Existing readers reject larger attachments. Keep the original small-file disk budget too.
internal const val LegacyChatFileLimit = 32L * 1024 * 1024

// Providers run in other processes. Even a provider ignoring CancellationSignal cannot
// hold the chooser open or consume every IO thread. Late responses have no UI owner.
private val metadataWorkers = Dispatchers.IO.limitedParallelism(3)

/** Reads untrusted document metadata. The SDK rechecks the actual byte count while encrypting. */
suspend fun inspectChatFile(
    context: Context,
    uri: Uri,
    maxVideoInputSize: Long = ChatFileLimit,
): ChatFileDetails? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    val resolver = context.contentResolver
    return withTimeoutOrNull(8_000L) {
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation {
                Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { signal.cancel() } }
            }
            metadataWorkers.dispatch(EmptyCoroutineContext) {
                if (continuation.isActive) {
                    val details = readDetails(resolver, uri, maxVideoInputSize, signal)
                    continuation.resume(details)
                }
            }
        }
    }
}

private fun readDetails(
    resolver: ContentResolver,
    uri: Uri,
    maxVideoInputSize: Long,
    signal: CancellationSignal,
): ChatFileDetails? {
    return try {
        var name: String? = null
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null, signal)?.use { data ->
            if (data.moveToFirst()) {
                data.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !data.isNull(it) }
                    ?.let { name = data.getString(it) }
                data.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !data.isNull(it) }
                    ?.let { size = data.getLong(it).takeIf { reported -> reported >= 0 } }
            }
        }
        signal.throwIfCanceled()
        val displayName = safeChatFileName(name)
        val providedType = safeChatMimeType(resolver.getType(uri))
        val inferredType = if (providedType == "application/octet-stream") {
            val extension = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            safeChatMimeType(MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension))
        } else providedType
        val limit = if (inferredType.startsWith("video/")) maxVideoInputSize else ChatFileLimit
        if (size != null && size > limit) null else ChatFileDetails(displayName, inferredType, size)
    } catch (_: Exception) {
        null
    }
}

internal fun safeChatFileName(name: String?): String {
    val leaf = name.orEmpty().substringAfterLast('/').substringAfterLast('\\')
    val safe = buildString {
        var length = 0
        val points = leaf.codePoints().iterator()
        while (points.hasNext()) {
            val point = points.nextInt()
            if (Character.isISOControl(point) || Character.getType(point) in UnsafeUnicodeTypes) continue
            val width = when {
                point < 0x80 -> 1
                point < 0x800 -> 2
                point < 0x10000 -> 3
                else -> 4
            }
            if (length + width > 240) break
            if (point < 0x80 && point.toChar() in "<>:\"|?*") append('_') else appendCodePoint(point)
            length += width
        }
    }
    return safe.trim { it == '.' || it.isWhitespace() }.ifEmpty { "attachment" }
}

internal fun safeChatMimeType(value: String?): String {
    val normalized = value.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
    return normalized.takeIf { it.length <= 127 && ChatMimeType.matches(it) } ?: "application/octet-stream"
}

private val UnsafeUnicodeTypes = setOf(Character.FORMAT.toInt(), Character.SURROGATE.toInt(),
    Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt())
private val ChatMimeType = Regex("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")
