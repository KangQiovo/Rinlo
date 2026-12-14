package io.github.kangqiovo.rinlo

import android.app.Application
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

/** Private, bound-only host. A single runtime lives exactly as long as this child process. */
class RinloHarnessService : Service() {
    private val worker = HandlerThread("RinloHarnessIO", Process.THREAD_PRIORITY_BACKGROUND)
    private val watchdog = Handler(Looper.getMainLooper())
    private val pending = AtomicReference<Reply?>()
    private val callback = HarnessBrowserCallback()
    private var messenger: Messenger? = null
    private lateinit var requests: ParcelFileDescriptor.AutoCloseOutputStream
    private lateinit var responses: ParcelFileDescriptor.AutoCloseInputStream

    private fun inHostProcess() = Application.getProcessName() == "$packageName:rinlo_agent"

    override fun onBind(intent: Intent): IBinder? {
        if (!inHostProcess() || !Process.is64Bit()) return null
        if (messenger == null) {
            worker.start()
            messenger = Messenger(Handler(worker.looper) { message ->
                if (message.sendingUid == Process.myUid()) exchange(message)
                true
            })
        }
        return messenger?.binder
    }

    override fun onDestroy() {
        super.onDestroy()
        terminateHost()
    }

    private fun terminateHost() {
        // Fail closed even if the process name is accidentally removed from the manifest.
        if (!inHostProcess()) return
        pending.getAndSet(null)?.send(null)
        Process.killProcess(Process.myPid())
    }

    private fun startHost() {
        val directory = RinloHarnessFiles.verifiedDirectory(this) ?: throw IOException()
        if (directory != directory.canonicalFile ||
            !directory.path.startsWith(noBackupFilesDir.canonicalPath + "/")
        ) throw IOException()
        System.loadLibrary("rinlo_harness")
        val commands = ParcelFileDescriptor.createPipe()
        val results = ParcelFileDescriptor.createPipe()
        requests = ParcelFileDescriptor.AutoCloseOutputStream(commands[1])
        responses = ParcelFileDescriptor.AutoCloseInputStream(results[0])
        // Transfer the two host ends to the native runtime. Process exit closes all four ends.
        Thread(null, Runnable {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                runVerifiedHost(directory.path, commands[0].detachFd(), results[1].detachFd())
            } catch (_: Exception) {
                // Never propagate a loader path or a runtime diagnostic to Android logs.
            } catch (_: LinkageError) {
                // Native startup failures use the same empty failure response.
            } finally {
                terminateHost()
            }
        }, "RinloHarness", 8L * 1024 * 1024).start()
    }

    private external fun runVerifiedHost(directory: String, readFd: Int, writeFd: Int)

    private fun exchange(message: Message) {
        val reply = Reply(message.replyTo ?: return, message.arg1)
        val request = try {
            if (message.what != REQUEST) throw IOException()
            val line = message.data.getString("json") ?: throw IOException()
            checkLine(line)
            val payload = JSONObject(line)
            if (payload.optString("op") == HARNESS_BROWSER_RESULT) {
                // Never pass browser data to the command interpreter or start a fresh host for it.
                val accepted = ::requests.isInitialized && callback.accept(payload)
                reply.send(JSONObject().put("accepted", accepted).toString())
                return
            }
            line.encodeToByteArray(throwOnInvalidSequence = true).also {
                if (it.size > MAX_BYTES) throw IOException()
            }
        } catch (_: Exception) {
            reply.send(null)
            return
        }
        pending.set(reply)
        val timeout = Runnable {
            if (pending.compareAndSet(reply, null)) {
                reply.send(null)
                terminateHost()
            }
        }
        watchdog.postDelayed(timeout, 75_000L)
        try {
            if (!::requests.isInitialized) startHost()
            requests.write(request)
            requests.write('\n'.code)
            requests.flush()
            val response = readResponse()
            callback.observe(JSONObject(response))
            if (pending.compareAndSet(reply, null)) reply.send(response)
        } catch (_: Exception) {
            // An interrupted or malformed exchange must not leave a stale reply for the next caller.
            terminateHost()
        } catch (_: LinkageError) {
            terminateHost()
        } finally {
            request.fill(0)
            watchdog.removeCallbacks(timeout)
        }
    }

    private fun readResponse(): String {
        val bytes = ByteArray(MAX_BYTES + 1)
        try {
            var size = 0
            while (size < bytes.size) {
                val read = responses.read(bytes, size, bytes.size - size)
                if (read <= 0) throw IOException()
                for (i in size until size + read) {
                    if (bytes[i] != '\n'.code.toByte()) continue
                    if (i != size + read - 1) throw IOException()
                    return bytes.decodeToString(0, i, throwOnInvalidSequence = true).also(::checkLine)
                }
                size += read
            }
            throw IOException()
        } finally {
            bytes.fill(0)
        }
    }

    private fun checkLine(line: String) {
        if (line.length !in 1..MAX_BYTES || '\n' in line || '\r' in line || '\u0000' in line) throw IOException()
        JsonReader(StringReader(line)).use { reader ->
            if (reader.peek() != JsonToken.BEGIN_OBJECT) throw IOException()
            reader.skipValue()
            if (reader.peek() != JsonToken.END_DOCUMENT) throw IOException()
        }
    }

    private class Reply(private val target: Messenger, private val id: Int) {
        fun send(json: String?) {
            try {
                target.send(Message.obtain().apply {
                    what = if (json == null) FAILURE else RESPONSE
                    arg1 = id
                    if (json != null) data.putString("json", json)
                })
            } catch (_: Exception) {
                // The owner has gone away. Do not retain or retry its reply.
            }
        }
    }

    private companion object {
        const val REQUEST = 1
        const val RESPONSE = 2
        const val FAILURE = 3
        const val MAX_BYTES = 32_768
    }
}
