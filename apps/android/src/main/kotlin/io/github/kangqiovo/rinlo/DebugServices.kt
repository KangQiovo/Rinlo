package io.github.kangqiovo.rinlo

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.work.WorkManager
import io.github.kangqiovo.rinlo.admin.AdminDebugPolicy
import io.github.kangqiovo.rinlo.admin.validDebugNotice
import io.github.kangqiovo.rinlo.session.DebugChannelTransport
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import io.github.kangqiovo.rinlo.session.RestrictedAndroidUpdates
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Only the fixed, TLS-protected service can change this state. No launch extras, chat
 * messages, notifications, remote URLs or local timestamps are accepted as instructions. */
internal data class DebugPolicy(val revision: Long, val disabled: Boolean, val message: String) {
    override fun toString() = "DebugPolicy(revision=$revision, disabled=$disabled)"
    fun encode(): String = JSONObject().put("revision", revision).put("disabled", disabled)
        .put("message", message).toString()

    companion object {
        val Initial = DebugPolicy(-1L, false, "")
        fun parse(body: String, denial: Boolean = false): DebugPolicy? {
            if (body.length !in 1..8192) return null
            return try {
                val json = JSONObject(body)
                val flag = json.opt("disabled") as? Boolean ?: return null
                if (denial && (!flag || json.opt("errcode") != "M_RINLO_DEBUG_DISABLED")) return null
                val version = when (val value = json.opt("revision")) {
                    is Int -> value.toLong()
                    is Long -> value
                    else -> return null
                }
                val message = json.opt("message") as? String ?: return null
                if (version !in 0..9_007_199_254_740_991L || !validDebugNotice(message)) return null
                DebugPolicy(version, flag, if (flag) message.trim() else "")
            } catch (_: Exception) { null }
        }
    }
}

/** A delayed request or a temporary outage cannot undo an administrator decision. */
internal class DebugPolicyState(initial: DebugPolicy, private val save: (DebugPolicy) -> Unit) {
    private val mutable = MutableStateFlow(initial)
    val current = mutable.asStateFlow()

    @Volatile var global = initial
        private set

    // A role can be granted or revoked without editing the global policy. Never
    // persist the effective per-session decision as the device-wide policy.
    @Synchronized fun accept(policy: DebugPolicy, exempt: Boolean = false) {
        if (policy.revision < global.revision || policy.revision == global.revision && policy != global) return
        if (policy.revision > global.revision) {
            global = policy
            save(policy)
        }
        mutable.value = if (exempt && policy.disabled) policy.copy(disabled = false, message = "") else policy
    }

    fun authenticated(body: String) {
        val next = DebugPolicy.parse(body) ?: return
        accept(next, JSONObject(body).opt("exempt") == true)
    }
}

internal object DebugServices {
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var application: Application
    @Volatile private var owner: LoginSessionOwner? = null
    @Volatile private var signingIn = false
    private var generation = 0L
    @Volatile private var pending: Job? = null
    @Volatile private var lastCheck = -1L
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(6, TimeUnit.SECONDS).connectTimeout(4, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false).cache(null).build()
    }
    private lateinit var policies: DebugPolicyState
    val current get() = policies.current
    val blocked get() = BuildConfig.BUILD_TYPE == "debug" && ::policies.isInitialized && current.value.disabled

    val runtimeOwner get() = owner?.takeIf { policies.global.disabled && !blocked }

    fun install(app: Application) {
        if (BuildConfig.BUILD_TYPE != "debug") return
        application = app
        val prefs = app.getSharedPreferences("debug-services", Context.MODE_PRIVATE)
        val saved = prefs.getString("policy", null)?.let { DebugPolicy.parse(it) }
        policies = DebugPolicyState(saved ?: DebugPolicy.Initial) { policy ->
            prefs.edit().putString("policy", policy.encode()).commit()
        }
        DebugChannelTransport.install({ blocked && !signingIn }) { body ->
            val denied = DebugPolicy.parse(body, denial = true)
            // A stale owner or an anonymous request must not lock a live admin out.
            if (denied != null && owner == null) policies.accept(denied) else refresh(force = true)
        }
        work.launch(Dispatchers.Main.immediate) {
            current.collect { if (it.disabled) suspendWork(app) }
        }
        refresh()
    }

    private inline fun stopIndependently(stop: () -> Unit) {
        try { stop() } catch (_: RuntimeException) {
            // A missing platform service must not prevent the remaining owners from closing.
        }
    }

    private fun suspendWork(app: Application) {
        DebugChannelTransport.cancelOrdinaryRequests()
        stopIndependently { AutoReplySession.stop(app) }
        stopIndependently { BackgroundDelivery.setConnected(app, false) }
        stopIndependently { app.stopService(Intent(app, RinloCallService::class.java)) }
        stopIndependently { app.getSystemService(NotificationManager::class.java)?.cancelAll() }
        work.launch {
            stopIndependently { WorkManager.getInstance(app).cancelAllWorkByTag(RinloPushWorker::class.java.name) }
            stopIndependently { RinloHarnessWork.suspendDownloads(app) }
        }
    }

    /** A cold FCM wake may arrive while the authenticated policy read is still in flight.
     * Only wait for that bounded check. A push is never evidence of administrative rights. */
    suspend fun permitsWake(): Boolean {
        if (!blocked) return true
        refresh()
        withTimeoutOrNull(3_000L) { pending?.join() }
        return !blocked
    }

    @Synchronized fun adminLogin(active: Boolean) {
        signingIn = active && blocked
        if (!active) refresh(force = true)
    }

    @Synchronized fun ownerReady(active: LoginSessionOwner) {
        if (!::policies.isInitialized) return
        owner = active
        refresh(force = true)
    }

    @Synchronized fun ownerClosed(active: LoginSessionOwner) {
        if (owner !== active) return
        owner = null
        generation++
        pending?.cancel()
        // A new owner is verified separately, even with the same policy revision.
        if (policies.global.disabled) refresh(force = true)
    }

    fun adminReceipt(receipt: AdminDebugPolicy, actor: LoginSessionOwner? = null) {
        if (!::policies.isInitialized) return
        work.launch {
            synchronized(this@DebugServices) {
                if (actor != null && actor !== owner) return@launch
                generation++
                pending?.cancel()
                policies.accept(DebugPolicy(receipt.revision, receipt.disabled, receipt.message), actor != null)
            }
        }
    }

    private fun publicPolicy(): DebugPolicy? {
        val request = Request.Builder().url(RINLO_SERVER_URL + "_rinlo/client/v1/debug-policy")
            .header("X-Rinlo-Channel", "debug").header("Cache-Control", "no-cache, no-store")
            .header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200 || response.body.contentType()?.subtype != "json") return null
            val bytes = response.peekBody(8193).bytes()
            return if (bytes.size <= 8192) DebugPolicy.parse(bytes.decodeToString(throwOnInvalidSequence = true)) else null
        }
    }

    @Synchronized fun refresh(force: Boolean = false) {
        if (!::policies.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        if (!force && (pending?.isActive == true || lastCheck >= 0 && now - lastCheck < 2_000)) return
        lastCheck = now
        val ticket = ++generation
        val active = owner
        pending?.cancel()
        pending = work.launch {
            try {
                if (active != null) {
                    val body = active.session.debugServicePolicy(checkNotNull(active.identity))
                    synchronized(this@DebugServices) {
                        if (generation == ticket && active === owner) policies.authenticated(body)
                    }
                    return@launch
                }
                // On a suspended cold start check the stored foreground session directly.
                // Do not make administrators wait for two sequential round trips.
                val known = policies.global
                val global = if (known.disabled) known else publicPolicy() ?: return@launch
                // A stopped app has no SDK owner. Only the foreground slot may
                // reopen from the protected store, never a different saved user.
                val metadata = LoginMetadata(application)
                val host = if (global.disabled) metadata.readAccount()?.takeIf {
                    !it.needsSignIn && !it.userSignedOut && it.endpoint == RINLO_SERVER_URL
                } else null
                val body = if (host != null) try {
                    RestrictedAndroidUpdates.open(application, host.namespace).debugServicePolicy()
                } catch (_: Exception) { null } else null
                val fallback = if (known.disabled && body == null) publicPolicy() ?: global else global
                synchronized(this@DebugServices) {
                    if (ticket != generation || owner != null) return@launch
                    if (body != null && metadata.readAccount() == host &&
                        (DebugPolicy.parse(body)?.revision ?: -1) >= global.revision
                    ) policies.authenticated(body)
                    else policies.accept(fallback)
                }
            } catch (_: Exception) {
                // Preserve the last decision on an outage. Server-side gates still
                // check the live membership for every request, including role revocation.
            }
        }
    }
}
