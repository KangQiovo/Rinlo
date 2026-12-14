package io.github.kangqiovo.rinlo

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import androidx.annotation.MainThread
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

/** One foreground owner's private, serial connection. Never replay an interrupted request. */
internal class RinloHarnessClient(context: Context, val onLost: () -> Unit = {}) : AutoCloseable {
    private val app = context.applicationContext
    private val service = ComponentName(app, RinloHarnessService::class.java)
    private val serial = Mutex()
    private var closed = false
    private var generation = 0L
    private var connection: Binding? = null

    private inner class Binding : ServiceConnection {
        val ready = CompletableDeferred<Messenger>()
        var pending: Request? = null

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (connection !== this) return
            if (name != service) release(this) else ready.complete(Messenger(binder))
        }

        override fun onServiceDisconnected(name: ComponentName) = release(this)
        override fun onBindingDied(name: ComponentName) = release(this)
        override fun onNullBinding(name: ComponentName) = release(this)
    }

    private class Request(val id: Int) {
        val response = CompletableDeferred<JSONObject>()
    }

    private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
        val binding = connection ?: return@Handler true
        val request = binding.pending ?: return@Handler true
        if (message.sendingUid != Process.myUid() || request.id != message.arg1) return@Handler true
        if (message.what == FAILURE) {
            request.response.completeExceptionally(IOException())
        } else {
            // Never propagate parser diagnostics, exception causes or service failure details.
            val result = try {
                if (message.what != RESPONSE) throw IOException()
                val input = JSONTokener(checkLine(message.data.getString("json")))
                val value = input.nextValue() as? JSONObject ?: throw IOException()
                if (input.nextClean() != '\u0000') throw IOException()
                value
            } catch (_: Exception) {
                null
            }
            if (result == null) release(binding)
            else request.response.complete(result)
        }
        true
    })

    suspend fun call(request: JSONObject): JSONObject = withContext(Dispatchers.Main.immediate) {
        if (closed) throw CancellationException()
        val submitted = generation
        val payload = try {
            checkLine(request.toString())
        } catch (_: Exception) {
            throw IOException()
        }
        serial.withLock {
            currentCoroutineContext().ensureActive()
            if (closed) throw CancellationException()
            if (submitted != generation || lastId == Int.MAX_VALUE) throw IOException()
            val binding = connection ?: bind(create = request.optString("op") != HARNESS_BROWSER_RESULT)
            val exchange = Request(++lastId)
            binding.pending = exchange
            try {
                val remote = withTimeoutOrNull(8_000L) { binding.ready.await() }
                currentCoroutineContext().ensureActive()
                if (remote == null || connection !== binding) throw IOException()
                remote.send(Message.obtain().apply {
                    what = REQUEST
                    arg1 = exchange.id
                    data.putString("json", payload)
                    replyTo = replies
                })
                val result = withTimeoutOrNull(80_000L) { exchange.response.await() }
                if (closed) throw CancellationException()
                if (result == null || connection !== binding) throw IOException()
                result
            } catch (cancelled: CancellationException) {
                release(binding)
                throw cancelled
            } catch (_: Exception) {
                // A normal negative reply finishes the exchange without dropping the login.
                if (!exchange.response.isCompleted) release(binding)
                throw IOException()
            } finally {
                binding.pending = null
            }
        }
    }

    private fun bind(create: Boolean): Binding {
        val binding = Binding()
        connection = binding
        try {
            val intent = Intent(app, RinloHarnessService::class.java)
            if (app.bindService(intent, binding, if (create) Context.BIND_AUTO_CREATE else 0)) return binding
        } catch (_: Exception) {
            // Platform failures must not expose parcel contents.
        }
        release(binding)
        throw IOException()
    }

    private fun release(binding: Binding) {
        if (connection !== binding) return
        connection = null
        generation++
        val reply = binding.pending?.response
        binding.pending = null
        try {
            app.unbindService(binding)
        } catch (_: IllegalArgumentException) {
            // A rejected bind may have no registered connection.
        }
        if (closed) {
            binding.ready.cancel()
            reply?.cancel()
        } else {
            binding.ready.completeExceptionally(IOException())
            reply?.completeExceptionally(IOException())
            onLost()
        }
    }

    @MainThread
    override fun close() {
        check(Looper.myLooper() == Looper.getMainLooper())
        closed = true
        connection?.let(::release)
    }

    private companion object {
        const val REQUEST = 1
        const val RESPONSE = 2
        const val FAILURE = 3
        const val MAX_BYTES = 32_768
        var lastId = 0 // Allocated exclusively on the main looper across all client instances.

        fun checkLine(line: String?): String {
            if (line == null || line.length !in 1..MAX_BYTES || '\n' in line || '\r' in line || '\u0000' in line ||
                line.encodeToByteArray(throwOnInvalidSequence = true).size > MAX_BYTES
            ) throw IOException()
            return line
        }
    }
}
