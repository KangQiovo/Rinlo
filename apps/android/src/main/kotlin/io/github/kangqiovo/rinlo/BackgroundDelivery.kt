package io.github.kangqiovo.rinlo

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.AtomicFile
import androidx.work.*
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import io.github.kangqiovo.rinlo.session.SessionIdentity
import io.github.kangqiovo.rinlo.ui.DeliveryRoute
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * This local lease is separate from the provider generation. No token, account ID, room ID
 * or event is written to WorkManager. Revalidation also runs just before publication.
 */
internal object BackgroundDelivery {
    private const val periodicName = "rinlo-notice-catchup-v1"
    private const val recoveryName = "rinlo-notice-recovery-v1"
    private const val generationKey = "local-generation"
    private const val confirmedKey = "confirmed-generation-digest"
    private const val enrollmentLane = "rinlo-notice-enroll-v1"
    val route = MutableStateFlow(DeliveryRoute.CHECKING)
    val connected = MutableStateFlow(false)
    val resumeOnOpen = MutableStateFlow(false)
    private var pendingGeneration: String? = null

    private fun preference(app: Context) = ContinuityPreference(
        AtomicFile(File(app.applicationContext.noBackupFilesDir, "rinlo-continuity-opt-in")),
    )

    internal fun channelAllowed(app: Context) = app.getSystemService(NotificationManager::class.java)
        ?.getNotificationChannel(MessageContinuityService.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    private fun records(app: Context) = RinloWakeBindings(
        AtomicFile(File(app.applicationContext.noBackupFilesDir, "rinlo-notice-owner.json")),
    )

    fun selected(app: Context, generation: String? = null): RinloWakeBinding? {
        if (DebugServices.blocked || app.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return null
        val binding = records(app).read() ?: return null
        if (generation != null && binding.account.generation != generation) return null
        val active = runCatching { LoginMetadata(app).readAccount() }.getOrNull() ?: return null
        if (active.userSignedOut || active.needsSignIn || active.namespace != binding.account.namespace ||
            active.endpoint != binding.account.endpoint) return null
        val roster = runCatching { LoginMetadata(app).readRoster() }.getOrNull() ?: return null
        if (roster.entries.isNotEmpty() && (roster.activeNamespace != active.namespace ||
                roster.entries.none { it.namespace == active.namespace && !it.requiresSignIn &&
                    it.userId == binding.account.identity.userId })) return null
        if (binding.expiresAtMillis <= System.currentTimeMillis()) return null
        val prefs = PushSelection.from(RinloSystemNotices(app).read())
        val matrix = binding.matrix && prefs.matrix
        val moments = binding.moments && prefs.moments
        if (!matrix && !moments) return null
        return binding.copy(matrix = matrix, moments = moments)
    }

    fun register(app: Context, owner: LoginSessionOwner, desired: PushSelection) {
        val identity = owner.identity ?: return
        owner.ifReadyForPush(identity) {
            if (PushSelection.from(RinloSystemNotices(app).read()) != desired) return@ifReadyForPush
            if (!desired.any) {
                clear(app, owner)
                return@ifReadyForPush
            }
            val bindings = records(app)
            val old = bindings.read()
            val same = old?.account?.takeIf { it.identity == identity && it.namespace == owner.namespace }
            val account = same ?: WakeAccount(RINLO_SERVER_URL, owner.namespace, identity,
                UUID.randomUUID().toString().replace("-", ""))
            val binding = RinloWakeBinding(account, Long.MAX_VALUE, desired.matrix, desired.moments)
            if (old != binding && !bindings.write(old?.account?.generation, binding)) {
                route.value = DeliveryRoute.UNAVAILABLE
                return@ifReadyForPush
            }
            if (!desired.matrix || same == null || !channelAllowed(app)) stop(app)
            try {
                val request = PeriodicWorkRequest.Builder(NoticeCatchUpWorker::class.java, 15, TimeUnit.MINUTES)
                    .setConstraints(network()).setInputData(input(account.generation))
                    .setInitialDelay(15, TimeUnit.MINUTES).build()
                WorkManager.getInstance(app).enqueueUniquePeriodicWork(periodicName, ExistingPeriodicWorkPolicy.UPDATE, request)
                route.value = if (RinloFirebaseTransport.allowsProvider(app)) DeliveryRoute.CHECKING else DeliveryRoute.PERIODIC
            } catch (_: Exception) {
                route.value = DeliveryRoute.UNAVAILABLE
            }
        }
    }

    fun clear(app: Context, owner: LoginSessionOwner) {
        LoginSessionOwner.updateWakeBinding {
            val store = records(app)
            val current = store.read()?.account ?: return@updateWakeBinding
            if (current.identity != owner.identity || current.namespace != owner.namespace) return@updateWakeBinding
            stop(app)
            if (store.clear(current.generation)) {
                PushRenewal(app, current.generation).run { confirmed(pending) }
                route.value = DeliveryRoute.CHECKING
                runCatching {
                    WorkManager.getInstance(app).apply {
                        cancelUniqueWork(periodicName)
                        cancelUniqueWork("$enrollmentLane-${current.generation}")
                        cancelUniqueWork(recoveryName)
                        cancelUniqueWork("${recoveryName}-${current.generation}")
                    }
                }
            }
        }
    }

    fun setConnected(context: Context, enabled: Boolean) = LoginSessionOwner.updateWakeBinding {
        val app = context.applicationContext
        if (!enabled) return@updateWakeBinding stop(app)
        val binding = selected(app)?.takeIf { it.matrix && channelAllowed(app) }
            ?: return@updateWakeBinding stop(app)
        start(app, binding.account)
    }

    /** Session-only is the default. Saving consent requires a running, visible service. */
    fun rememberContinuity(app: Context, enabled: Boolean) = LoginSessionOwner.updateWakeBinding {
        val preference = preference(app)
        val account = selected(app)?.takeIf { it.matrix }?.account
        resumeOnOpen.value = enabled && account != null && pendingGeneration == account.generation &&
            connected.value && channelAllowed(app) && preference.remember(account)
        if (!resumeOnOpen.value) preference.clear()
    }

    /** Called only on return to a resumed, signed-in Activity. No boot receiver or restart job. */
    fun restoreContinuity(app: Context, namespace: String, identity: SessionIdentity) =
        LoginSessionOwner.updateWakeBinding {
            val account = selected(app)?.takeIf { it.matrix }?.account
            if (account == null || account.namespace != namespace || account.identity != identity || !channelAllowed(app)) {
                return@updateWakeBinding stop(app)
            }
            val saved = preference(app)
            resumeOnOpen.value = saved.matches(account)
            if (!resumeOnOpen.value) saved.clear()
            else if (!connected.value) start(app, account)
        }

    private fun start(app: Context, account: WakeAccount) {
        pendingGeneration = account.generation
        runCatching {
            checkNotNull(app.startForegroundService(Intent(app, MessageContinuityService::class.java)
                .putExtra(generationKey, account.generation)))
        }.onFailure { stop(app) }
    }

    private fun stop(app: Context) {
        pendingGeneration = null
        resumeOnOpen.value = false
        preference(app).clear()
        connected.value = false
        app.stopService(Intent(app, MessageContinuityService::class.java))
    }

    fun stopContinuity(app: Context, requested: String?) = LoginSessionOwner.updateWakeBinding {
        if (requested != null && (requested == pendingGeneration ||
                pendingGeneration == null && records(app).read()?.account?.generation == requested)) stop(app)
    }

    fun startGeneration(intent: Intent?): String? = LoginSessionOwner.updateWakeBinding {
        intent?.getStringExtra(generationKey)?.takeIf { it == pendingGeneration }
    }

    private fun network() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    internal fun input(generation: String, matrixOnly: Boolean = false): Data =
        Data.Builder().putString(generationKey, generation).putBoolean("matrix-only", matrixOnly)
            .build()

    /** A failed FCM enqueue is not a generic request to refresh whichever user next signs in. */
    internal fun recoveryAccount(
        local: RinloWakeBinding?, provider: RinloWakeBinding?, envelope: WakeEnvelope, now: Long,
    ): WakeAccount? {
        if (local == null || provider == null || !envelope.isTimely(now) ||
            local.expiresAtMillis <= now || provider.expiresAtMillis <= now ||
            !local.allows(envelope.kind) || !provider.allows(envelope.kind) ||
            local.account.copy(generation = envelope.generation) != provider.account
        ) return null
        return local.account
    }

    internal fun recoveryAccount(app: Context, envelope: WakeEnvelope, generation: String? = null) =
        if (!RinloFirebaseTransport.allowsProvider(app)) null else recoveryAccount(
            selected(app, generation), RinloWakeBindings(app).read(), envelope, System.currentTimeMillis(),
        )

    internal fun recoveryInput(account: WakeAccount, envelope: WakeEnvelope): Data =
        Data.Builder().putAll(RinloPushWork.input(envelope)).putString(generationKey, account.generation).build()

    internal fun recoveryEnvelope(input: Data, now: Long): WakeEnvelope? =
        RinloPushWork.decode(Data.Builder().putAll(input.keyValueMap - generationKey).build(), now)

    fun recoverProvider(app: Context, envelope: WakeEnvelope, account: WakeAccount) {
        if (account != recoveryAccount(app, envelope, account.generation)) return
        // KEEP also covers a first handoff that committed after the callback's timeout.
        schedule(app, RinloPushWork.uniqueLane(envelope), recoveryInput(account, envelope), immediate = true)
    }

    fun recover(app: Context, expected: WakeAccount? = null) {
        val current = selected(app, expected?.generation)?.account ?: return
        if (expected != null && expected != current) return
        schedule(app, "${recoveryName}-${current.generation}", input(current.generation))
    }

    // Unlike an inbound wake, this is local reconciliation. A rotating token
    // invalidates the job even when the same account remains signed in.
    internal fun confirmedInput(local: WakeAccount, provider: RinloWakeBinding): Data =
        Data.Builder().putString(generationKey, local.generation)
            .putString(confirmedKey, noticeFingerprint(local.generation, provider.account.generation)).build()

    internal fun confirmedBinding(
        data: Data, local: RinloWakeBinding?, provider: RinloWakeBinding?, now: Long,
    ): RinloWakeBinding? {
        if (local == null || provider == null || local.expiresAtMillis <= now || provider.expiresAtMillis <= now ||
            provider.account.copy(generation = local.account.generation) != local.account ||
            data != confirmedInput(local.account, provider)
        ) return null
        val matrix = local.matrix && provider.matrix
        val moments = local.moments && provider.moments
        if (!matrix && !moments) return null
        return local.copy(matrix = matrix, moments = moments)
    }

    internal fun afterEnrollment(app: Context, account: WakeAccount, provider: RinloWakeBinding) {
        val data = confirmedInput(account, provider)
        if (confirmedBinding(data, selected(app, account.generation), RinloWakeBindings(app).read(),
                System.currentTimeMillis()) == null) return
        schedule(app, "$enrollmentLane-after-" + data.getString(confirmedKey), data, immediate = true)
    }

    private fun schedule(app: Context, lane: String, data: Data, immediate: Boolean = false) {
        runCatching {
            val job = OneTimeWorkRequest.Builder(NoticeCatchUpWorker::class.java)
                .setInputData(data)
                .apply { if (!immediate) setConstraints(network()) }
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS).build()
            WorkManager.getInstance(app).enqueueUniqueWork(lane, ExistingWorkPolicy.KEEP, job)
        }
    }

    // The first token request can outlive the Activity or the whole process. Give the
    // foreground bind its 35 s timeout before a single, network-constrained fallback.
    // Only the random installation lease is passed to WorkManager, never a token or UID.
    internal fun enrollmentRequest(generation: String): OneTimeWorkRequest =
        OneTimeWorkRequest.Builder(NoticeCatchUpWorker::class.java)
            .setInputData(input(generation)).addTag(enrollmentLane)
            .setInitialDelay(45, TimeUnit.SECONDS).setConstraints(network())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS).build()

    internal fun watchEnrollment(app: Context, generation: String) {
        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork("$enrollmentLane-$generation",
                ExistingWorkPolicy.KEEP, enrollmentRequest(generation))
        }
    }

    internal fun settledEnrollment(app: Context, generation: String) {
        runCatching { WorkManager.getInstance(app).cancelUniqueWork("$enrollmentLane-$generation") }
    }

    internal fun onlyEnrollment(tags: Set<String>) = enrollmentLane in tags

    suspend fun catchUp(app: Context, input: Data, enrollmentOnly: Boolean = false): WakeResult {
        val generation = input.getString(generationKey) ?: return WakeResult.Stale
        if (enrollmentOnly && input != this.input(generation)) return WakeResult.Stale
        val confirmed = confirmedKey in input.keyValueMap
        if (!confirmed && input.keyValueMap.keys.any { it != generationKey && it != "matrix-only" }) {
            val envelope = recoveryEnvelope(input, System.currentTimeMillis()) ?: return WakeResult.Stale
            val account = recoveryAccount(app, envelope, generation) ?: return WakeResult.Stale
            return LoginSessionOwner.handleWake(app, WakeRequest(account, envelope.kind)) {
                recoveryAccount(app, envelope, generation)
            }
        }
        val provider = RinloWakeBindings(app)
        fun authorized(): RinloWakeBinding? {
            val local = selected(app, generation) ?: return null
            if (!confirmed) return local
            if (!RinloFirebaseTransport.allowsProvider(app)) return null
            return confirmedBinding(input, local, provider.read(), System.currentTimeMillis())
        }
        val current = authorized() ?: return WakeResult.Stale
        var outcome = WakeResult.Completed
        val renewal = PushRenewal(app, generation)
        val shouldRenew = !confirmed && !input.getBoolean("matrix-only", false) && RinloFirebaseTransport.allowsProvider(app) &&
            renewal.due(provider.read()?.expiresAtMillis)
        // A late worker must not sync another account, replay a successful registration,
        // or turn a disabled Firebase provider into a new polling path.
        if (enrollmentOnly && (!shouldRenew || renewal.pending == null)) return WakeResult.Stale
        var renew = shouldRenew
        var relayed = false
        for (kind in WakeKind.entries) {
            if (kind != WakeKind.Matrix && input.getBoolean("matrix-only", false)) continue
            if (!current.allows(kind) || !RinloSystemNotices(app).allowsWake(kind)) continue
            val request = WakeRequest(current.account, kind)
            val result = LoginSessionOwner.handleWake(app, request, renew) {
                authorized()?.takeIf { it.allows(kind) && RinloSystemNotices(app).allowsWake(kind) }?.account
            }
            if (result == WakeResult.UsedForeground) relayed = true
            if (result == WakeResult.Completed || relayed) renew = false
            if (result == WakeResult.Stale) return result
            if (result == WakeResult.RetryLater) outcome = result
        }
        if (shouldRenew && selected(app, generation) != null) {
            val result = if (relayed) WakeResult.UsedForeground else outcome
            val status = renewal.afterWake(result, provider.read()?.expiresAtMillis) {
                RinloPushEnrollment.signalReceiverRetry()
            }
            if (status == WakeResult.RetryLater) return status
        }
        return outcome
    }
}

class NoticeCatchUpWorker(app: Context, params: WorkerParameters) : CoroutineWorker(app, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!DebugServices.permitsWake()) return@withContext Result.success()
        val result = try {
            withTimeoutOrNull(55_000) {
                BackgroundDelivery.catchUp(applicationContext, inputData, BackgroundDelivery.onlyEnrollment(tags))
            }
                ?: WakeResult.RetryLater
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            WakeResult.RetryLater
        }
        if (result == WakeResult.RetryLater && runAttemptCount < 2) Result.retry() else Result.success()
    }
}
