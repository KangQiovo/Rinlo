package io.github.kangqiovo.rinlo

import android.os.CancellationSignal
import android.os.Process
import android.system.Os
import android.system.OsConstants
import io.github.kangqiovo.rinlo.session.ChatFileLimit
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private val shareReaders = Dispatchers.IO.limitedParallelism(2)

/**
 * Main-thread owned by one confirmed batch. A provider can grant a one-shot pipe or
 * change a document behind its URI. Never read it again after a successful capture.
 */
internal class ExternalShareSource(
    private val directory: File,
    private val expected: Long?,
    private val open: (CancellationSignal) -> InputStream?,
) : Closeable {
    private var closed = false
    private var held: ExternalShareSnapshot? = null

    suspend fun snapshot(): ExternalShareSnapshot {
        check(!closed)
        held?.let { return it }
        val ready = withTimeoutOrNull(45_000L) {
            val received = readProvider()
            if (closed) {
                received.close()
                throw IOException()
            }
            held = received
            true
        }
        if (ready != true) throw IOException()
        return checkNotNull(held)
    }

    private suspend fun readProvider(): ExternalShareSnapshot = suspendCancellableCoroutine { result ->
        val signal = CancellationSignal()
        val active = AtomicReference<InputStream?>()
        result.invokeOnCancellation {
            // Neither a remote cancel nor closing an uncooperative pipe may block Main.
            Dispatchers.IO.dispatch(EmptyCoroutineContext) {
                try { active.getAndSet(null)?.close() } catch (_: Exception) { }
                try { signal.cancel() } catch (_: RuntimeException) { }
            }
        }
        shareReaders.dispatch(EmptyCoroutineContext) {
            if (!result.isActive) return@dispatch
            var scratch: RandomAccessFile? = null
            var stage = "directory"
            try {
                // Android may alias an app's data root. Check the actual directory owner
                // and reject a linked leaf instead of comparing two spellings of the path.
                val stat = Os.lstat(directory.absolutePath)
                check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
                val cache = directory.canonicalFile
                val resolved = Os.lstat(cache.path)
                check(resolved.st_dev == stat.st_dev && resolved.st_ino == stat.st_ino)
                stage = "size"
                check(expected == null || expected in 0L..ChatFileLimit)
                stage = "space"
                if (cache.usableSpace < ChatFileLimit + (expected ?: ChatFileLimit)) throw IOException()
                // Unlink the empty, app-private file BEFORE writing. No FileProvider path,
                // reusable grant or named plaintext survives cancellation or process death.
                stage = "create"
                val path = File.createTempFile("rinlo-import-", ".part", cache)
                val file = try {
                    stage = "descriptor"
                    RandomAccessFile(path, "rw").also { scratch = it }
                } finally {
                    stage = "unlink"
                    check(path.delete())
                }
                stage = "provider"
                val input = open(signal) ?: throw IOException()
                active.set(input)
                stage = "read"
                val size = input.use { stream ->
                    val chunk = ByteArray(64 * 1024)
                    var total = 0L
                    try {
                        while (result.isActive) {
                            val read = stream.read(chunk)
                            if (read == -1) break
                            total += read
                            if (read <= 0 || total > ChatFileLimit || expected != null && total > expected) throw IOException()
                            file.write(chunk, 0, read)
                        }
                        if (expected != null && total != expected) throw IOException()
                        total
                    } finally {
                        chunk.fill(0)
                    }
                }
                if (!result.isActive) return@dispatch
                val copy = ExternalShareSnapshot(file, size)
                scratch = null
                result.resume(copy) { _, abandoned, _ -> abandoned.close() }
            } catch (_: Exception) {
                if (result.isActive) result.resumeWithException(IOException("External import failed during $stage"))
            } finally {
                active.set(null)
                try { scratch?.close() } catch (_: IOException) { }
            }
        }
    }

    override fun close() {
        closed = true
        held?.close()
        held = null
    }
}

/** Independent cursors for the preview and each recipient's Matrix media encryption. */
internal class ExternalShareSnapshot(private val file: RandomAccessFile, val size: Long) : Closeable {
    val descriptor: FileDescriptor get() = file.fd

    fun openStream(): InputStream = object : InputStream() {
        private var position = 0L
        private val single = ByteArray(1)
        override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = synchronized(file) {
            file.seek(position)
            val read = file.read(bytes, offset, length)
            if (read > 0) position += read
            if (read < 0 && position != size) throw IOException()
            read
        }
    }

    override fun close() { try { file.close() } catch (_: IOException) { } }
}
