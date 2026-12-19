package io.github.kangqiovo.rinlo

import android.app.Application
import android.net.Uri
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.chat.ChatMediaCompression
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A large original can still stream through the attachment pipeline without a local transcode. */
internal fun ChatFileDetails.canCompressForChat(): Boolean = when (compression) {
    ChatMediaCompression.GIF -> (size ?: 0L) <= ChatImageWorkLimit
    ChatMediaCompression.VIDEO -> (size ?: 0L) <= ChatVideoInputLimit
    null -> false
}

internal class ChatMediaPreparation(private val app: Application) {
    private val gifCache = File(app.cacheDir, "rinlo-gif-compression")
    private val video = ChatVideoCompressor(app)

    class Variant(val file: File, val details: ChatFileDetails) : AutoCloseable {
        override fun close() { file.delete() }
    }

    fun cleanupExpiredGifFiles() {
        val cutoff = System.currentTimeMillis() - GifScratchMaxAgeMs
        gifCache.listFiles()?.filter {
            it.isFile && it.extension == "gif" && it.lastModified() in 1L..cutoff &&
                (it.name.startsWith("gif-source-") || it.name.startsWith("gif-optimized-"))
        }?.forEach { it.delete() }
    }

    suspend fun compress(source: Uri, details: ChatFileDetails): Variant? =
        when (details.compression) {
            ChatMediaCompression.GIF -> optimizeGif(details) { app.contentResolver.openInputStream(source) }
            ChatMediaCompression.VIDEO -> when (val result = video.compress(source)) {
                is ChatVideoCompressionResult.Compressed -> Variant(result.file, result.details)
                is ChatVideoCompressionResult.KeepOriginal -> {
                    if (result.originalFits == false) throw IOException("Video exceeds the attachment limit")
                    null
                }
            }
            null -> null
        }

    suspend fun optimizeGif(details: ChatFileDetails, openSource: () -> InputStream?): Variant? {
        var input: File? = null
        var output: File? = null
        try {
            val file = withContext(Dispatchers.IO) {
                if (!gifCache.isDirectory && !gifCache.mkdirs()) return@withContext null
                val temporary = File.createTempFile("gif-source-", ".gif", gifCache).also { input = it }
                openSource()?.use { stream ->
                    temporary.outputStream().use { sink ->
                        val buffer = ByteArray(64 * 1024)
                        try {
                            var total = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = stream.read(buffer)
                                if (count < 0) break
                                if (count == 0) throw IOException("Empty GIF read")
                                total += count
                                if (total > ChatImageWorkLimit) return@withContext null
                                sink.write(buffer, 0, count)
                            }
                        } finally { buffer.fill(0) }
                    }
                    temporary
                }
            } ?: return null
            val compressed = ChatGifOptimizer.optimize(file, gifCache, ChatImageWorkLimit)?.also { output = it } ?: return null
            val result = Variant(compressed, details.copy(size = compressed.length()))
            output = null
            return result
        } finally {
            withContext(Dispatchers.IO + NonCancellable) {
                input?.delete()
                output?.delete()
            }
        }
    }
}

private const val GifScratchMaxAgeMs = 6L * 60 * 60 * 1000
