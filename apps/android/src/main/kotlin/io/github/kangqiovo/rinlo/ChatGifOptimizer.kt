package io.github.kangqiovo.rinlo

import android.os.ParcelFileDescriptor
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object ChatGifOptimizer {
    private val singleOptimizer = Mutex()
    private val available by lazy {
        try {
            System.loadLibrary("rinlo_gif")
            true
        } catch (_: LinkageError) {
            false
        }
    }

    /** Returns caller-owned scratch space only when a smaller GIF was written. */
    suspend fun optimize(source: File, cacheDirectory: File, limitBytes: Long): File? {
        if (limitBytes <= 0) return null
        var temporary: File? = null
        try {
            val result = singleOptimizer.withLock {
                withContext(Dispatchers.IO) {
                    if (!source.isFile || !cacheDirectory.isDirectory || !available) return@withContext null
                    val output = File.createTempFile("gif-optimized-", ".gif", cacheDirectory)
                    temporary = output
                    val saved = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
                        ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_WRITE_ONLY).use { destination ->
                            optimizeFileDescriptors(input.fd, destination.fd, limitBytes)
                        }
                    }
                    output.takeIf { saved }
                }
            }
            if (result != null) temporary = null
            return result
        } catch (_: IOException) {
            return null
        } catch (_: LinkageError) {
            return null
        } finally {
            temporary?.delete()
        }
    }

    suspend fun edit(source: ByteArray, limitBytes: Int, crop: PhotoCropRegion): ByteArray? =
        singleOptimizer.withLock {
            withContext(Dispatchers.Default) {
                if (!available) return@withContext null
                val bounds = floatArrayOf(crop.left, crop.top, crop.right, crop.bottom)
                val edits = crop.edits
                editAnimation(source, limitBytes, bounds, edits.turns, edits.mirrored, edits.colorMatrix())
            }
        }

    private external fun editAnimation(
        source: ByteArray, limitBytes: Int, bounds: FloatArray, turns: Int, mirrored: Boolean, matrix: FloatArray?,
    ): ByteArray?

    private external fun optimizeFileDescriptors(inputFd: Int, outputFd: Int, limitBytes: Long): Boolean
}
