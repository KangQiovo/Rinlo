package io.github.kangqiovo.rinlo

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.os.UserManager
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object RinloFirebaseTransport {
    private val setupLock = Any()
    private val tokenRevision = MutableStateFlow(0L)
    val tokenChanges = tokenRevision.asStateFlow()

    fun isConfigured(context: Context): Boolean = config(context) != null

    fun allowsProvider(context: Context): Boolean =
        available(context) && BackgroundDelivery.providerSelected(context)

    /** A capability probe must not create a Firebase app, fetch a token or enroll. */
    fun available(context: Context): Boolean {
        if (DebugServices.blocked || !isConfigured(context) || context.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return false
        return try {
            GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    private var nextRetryAt = 0L

    @Synchronized
    fun signalTokenChanged(retry: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (retry && now < nextRetryAt) return
        nextRetryAt = now + 10_000L
        tokenRevision.update { it + 1 }
    }

    /** Only the authenticated SDK owner with current notification permission may register. */
    @Suppress("DEPRECATION") // Rinlo's HTTP v1 gateway is scoped to the token route.
    suspend fun token(context: Context): CharArray? = useProvider {
        messaging(context)?.token?.await()?.toCharArray()
    }

    /** Invalidate only this installation's messaging token after a verified account change. */
    @Suppress("DEPRECATION")
    suspend fun retireToken(context: Context, isCurrent: () -> Boolean): Boolean = useProvider {
        val provider = messaging(context) ?: return@useProvider false
        if (!isCurrent()) return@useProvider false
        provider.deleteToken().await()
        true
    } == true

    private suspend fun <T> useProvider(action: suspend () -> T?): T? = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(7_000) { action() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    /** The init provider is disabled. Initialize the default app for a receiver-only process too. */
    fun initializeForDelivery(context: Context): Boolean = try {
        messaging(context) != null
    } catch (_: Exception) {
        false
    } catch (_: LinkageError) {
        false
    }

    private fun messaging(context: Context): FirebaseMessaging? = synchronized(setupLock) {
        val app = context.applicationContext
        if (!allowsProvider(app)) return@synchronized null
        val options = config(app) ?: return@synchronized null
        val firebase = FirebaseApp.getApps(app).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
            ?: FirebaseApp.initializeApp(app, options)
        if (firebase.options != options) return@synchronized null
        FirebaseMessaging.getInstance()
    }

    private fun config(context: Context): FirebaseOptions? {
        val resources = context.resources
        if (!resources.getBoolean(R.bool.rinlo_firebase_enabled) ||
            resources.getString(R.string.rinlo_firebase_android_package) != context.packageName
        ) return null
        val sender = resources.getString(R.string.rinlo_firebase_sender_id)
        val id = resources.getString(R.string.rinlo_firebase_app_id)
        val project = resources.getString(R.string.rinlo_firebase_project_id)
        val apiKey = resources.getString(R.string.rinlo_firebase_api_key)
        if (!sender.matches(Regex("[0-9]{6,32}")) || !id.matches(Regex("1:$sender:android:[a-f0-9]{16,64}")) ||
            !project.matches(Regex("[a-z][a-z0-9-]{4,62}")) || !apiKey.matches(Regex("[A-Za-z0-9_-]{20,128}"))
        ) return null
        return FirebaseOptions.Builder().setApplicationId(id).setGcmSenderId(sender)
            .setApiKey(apiKey).setProjectId(project).build()
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener(Executor { it.run() }) { completed ->
            if (completed.isSuccessful) continuation.resume(completed.result)
            else continuation.resumeWithException(IOException("Firebase token unavailable"))
        }
    }
}

/** Never translate a rejected envelope into an unrestricted local wake. */
internal suspend fun handoffFirebaseWake(
    current: () -> WakeAccount?,
    register: suspend (Boolean) -> WakeEnqueueResult,
    recover: (WakeAccount) -> Unit,
): WakeEnqueueResult {
    val original = current() ?: return WakeEnqueueResult.Ignored
    val result = RinloPushWork.handoff { retry ->
        if (current() == original) register(retry) else WakeEnqueueResult.Ignored
    }
    if (result == WakeEnqueueResult.Unavailable && current() == original) recover(original)
    return result
}

/** Firebase services run callbacks on a worker thread, including when no Activity is open. */
class RinloFirebaseWakeService : FirebaseMessagingService() {
    override fun handleIntent(intent: Intent) {
        if (!RinloFirebaseTransport.allowsProvider(this) || intent.action == ACTION_DIRECT_BOOT_REMOTE_INTENT) return
        // With the pinned SDK, a notification payload could be displayed before onMessageReceived.
        val received = if (intent.action == "com.google.android.c2dm.intent.RECEIVE") {
            runCatching { intent.extras?.let { RemoteMessage(it) }?.takeIf { it.notification == null } }
                .getOrNull() ?: return
        } else null
        if (!RinloFirebaseTransport.initializeForDelivery(this)) {
            if (received != null) {
                val original = WakeEnvelope.read(received.data, received.sentTime, System.currentTimeMillis()) ?: return
                val account = BackgroundDelivery.recoveryAccount(applicationContext, original) ?: return
                BackgroundDelivery.recoverProvider(applicationContext, original, account)
            }
            return
        }
        super.handleIntent(intent)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.notification != null) return
        val data = message.data.toMap()
        val sent = message.sentTime
        val original = WakeEnvelope.read(data, sent, System.currentTimeMillis()) ?: return
        val highPriority = message.priority == RemoteMessage.PRIORITY_HIGH
        runBlocking {
            if (!DebugServices.permitsWake()) return@runBlocking
            handoffFirebaseWake(
                current = { BackgroundDelivery.recoveryAccount(applicationContext, original) },
                register = { retry -> RinloPushWork.enqueue(applicationContext, data, sent, highPriority, retry) },
                recover = { account -> BackgroundDelivery.recoverProvider(applicationContext, original, account) },
            )
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onNewToken(token: String) {
        if (RinloFirebaseTransport.allowsProvider(this)) {
            val account = RinloPushEnrollment.tokenRotated(applicationContext) ?: return
            RinloFirebaseTransport.signalTokenChanged()
            BackgroundDelivery.recoverProviderCallback(applicationContext, account)
        }
    }

    override fun onDeletedMessages() {
        if (!RinloFirebaseTransport.allowsProvider(applicationContext)) return
        val provider = RinloWakeBindings(applicationContext).read() ?: return
        val active = BackgroundDelivery.selected(applicationContext) ?: return
        if (provider.expiresAtMillis > System.currentTimeMillis() &&
            provider.account.copy(generation = active.account.generation) == active.account &&
            WakeKind.entries.any { provider.allows(it) && active.allows(it) }
        ) BackgroundDelivery.recoverProviderCallback(applicationContext, active.account)
    }
}
