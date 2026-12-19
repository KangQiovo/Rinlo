package io.github.kangqiovo.rinlo

import android.os.CancellationSignal
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import io.github.kangqiovo.rinlo.session.ChatFileLimit
import io.github.kangqiovo.rinlo.session.ChatFileTransferTimeoutMillis
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private val shareReaders = Dispatchers.IO.limitedParallelism(2)
private const val ProviderIdleMillis = 45_000L
private const val StorageCheckStep = 4L * 1024 * 1024
private const val StorageReserve = 32L * 1024 * 1024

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
        val ready = withTimeoutOrNull(ChatFileTransferTimeoutMillis) {
            // A cloud document can keep making progress well beyond the provider stall timeout.
            val lastRead = AtomicLong(SystemClock.elapsedRealtime())
            val reader = async {
                val received = readProvider(lastRead)
                if (closed) {
                    received.close()
                    throw IOException()
                }
                held = received
            }
            while (!reader.isCompleted) {
                val remaining = ProviderIdleMillis - (SystemClock.elapsedRealtime() - lastRead.get())
                if (remaining <= 0L) {
                    reader.cancel()
                    return@withTimeoutOrNull false
                }
                withTimeoutOrNull(remaining) { reader.join() }
            }
            reader.await()
            true
        }
        if (ready != true) throw IOException()
        return checkNotNull(held)
    }

    private suspend fun readProvider(lastRead: AtomicLong): ExternalShareSnapshot = suspendCancellableCoroutine { result ->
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
                // Allow space for this snapshot and its encrypted copy, including small files on low storage.
                if (cache.usableSpace < 2 * (expected ?: StorageCheckStep) + StorageReserve) throw IOException()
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
                    var nextCheck = StorageCheckStep
                    copyExternalShare(stream, expected, { result.isActive }) { chunk, read, total ->
                        if (total >= nextCheck) {
                            val projected = expected ?: minOf(ChatFileLimit, total + StorageCheckStep)
                            if (cache.usableSpace < 2 * projected - (total - read) + StorageReserve) throw IOException()
                            nextCheck = total + StorageCheckStep
                        }
                        file.write(chunk, 0, read)
                        lastRead.set(SystemClock.elapsedRealtime())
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

/** Count the granted stream even when the provider reports no length or changes its contents. */
internal fun copyExternalShare(
    input: InputStream,
    expected: Long?,
    active: () -> Boolean,
    write: (ByteArray, Int, Long) -> Unit,
): Long {
    val chunk = ByteArray(64 * 1024)
    var total = 0L
    try {
        while (active()) {
            val count = input.read(chunk)
            if (count == -1) {
                if (expected != null && total != expected) throw IOException()
                return total
            }
            total += count
            if (count !in 1..chunk.size || total > ChatFileLimit || expected != null && total > expected) throw IOException()
            write(chunk, count, total)
        }
        throw IOException()
    } finally {
        chunk.fill(0)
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
