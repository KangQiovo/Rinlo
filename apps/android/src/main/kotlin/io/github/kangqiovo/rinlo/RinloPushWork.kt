package io.github.kangqiovo.rinlo

import android.app.Application
import android.content.Context
import android.os.UserManager
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Consumed lazily by WorkManager's enqueuer or system job service. */
class RinloApplication : Application(), Configuration.Provider {
    private var homeIconMode = 0

    override fun onCreate() {
        super.onCreate()
        homeIconMode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        if (BuildConfig.BUILD_TYPE == "debug" && Application.getProcessName() == packageName) {
            DebugServices.install(this)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val next = newConfig.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        if (next != homeIconMode) {
            homeIconMode = next
            if (Application.getProcessName() == packageName) RinloHomeIcons.refresh(this)
        }
    }

    override val workManagerConfiguration: Configuration by lazy {
        Configuration.Builder().setMinimumLoggingLevel(Log.WARN).build()
    }
}

internal enum class WakeEnqueueResult { Accepted, Ignored, Unavailable }
internal enum class WakeRunDecision { Done, Retry }

/** The optional provider hands off only a generic wake and its original delivery time. */
internal object RinloPushWork {
    private const val VersionKey = "v"
    private const val KindKey = "kind"
    private const val GenerationKey = "binding"
    private const val SentAtKey = "sentAt"
    private const val Version = "1"
    private const val AttemptLimit = 3
    private const val BackoffMillis = 10_000L
    private const val DelayedMatrix = "rinlo-matrix-redelivery"
    private val fields = setOf(VersionKey, KindKey, GenerationKey, SentAtKey)

    /** Keep the receiver's total handoff budget below four seconds. WorkManager initialization
     * can outlive a cold callback. Retry registration once, never the sync itself here. */
    suspend fun handoff(
        register: suspend (recovery: Boolean) -> WakeEnqueueResult,
    ): WakeEnqueueResult {
        val first = withTimeoutOrNull(2_600L) { register(false) }
        if (first == WakeEnqueueResult.Accepted || first == WakeEnqueueResult.Ignored) return first
        return withTimeoutOrNull(1_300L) { register(true) } ?: WakeEnqueueResult.Unavailable
    }

    suspend fun enqueue(
        context: Context, payload: Map<String, String>, sentAtMillis: Long, highPriority: Boolean = false,
        recovery: Boolean = false,
    ): WakeEnqueueResult =
        withContext(Dispatchers.IO) {
            if (DebugServices.blocked) return@withContext WakeEnqueueResult.Ignored
            val app = context.applicationContext
            val now = System.currentTimeMillis()
            val envelope = WakeEnvelope.read(payload, sentAtMillis, now) ?: return@withContext WakeEnqueueResult.Ignored
            try {
                if (app.getSystemService(UserManager::class.java)?.isUserUnlocked != true ||
                    !RinloSystemNotices(app).allowsWake(envelope.kind) ||
                    RinloWakeBindings(app).matches(envelope, now)?.let { DeliveryModePreference(app, it).mode.permitsFcm } != true
                ) return@withContext WakeEnqueueResult.Ignored

                // A live packet may reach a device whose default network fails Android's
                // validation probe. Waiting for CONNECTED can consume the entire wake TTL.
                // Let the authenticated SDK try the actual route. run() bounds retries and age.
                val request = OneTimeWorkRequest.Builder(RinloPushWorker::class.java)
                    .setInputData(input(envelope))
                    .apply {
                        // FCM can downgrade deliveries. Use the actual Android priority, never a payload flag.
                        if (highPriority && envelope.kind == WakeKind.Matrix) {
                            setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                        }
                    }
                    .setBackoffCriteria(BackoffPolicy.LINEAR, BackoffMillis, TimeUnit.MILLISECONDS)
                    .build()
                // A timed-out enqueue can still commit. Coalesce recovery for this generation
                // and kind, without cancelling a newer wake, extending TTL or changing priority.
                val policy = if (recovery) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.APPEND_OR_REPLACE
                WorkManager.getInstance(app).enqueueUniqueWork(uniqueLane(envelope), policy, request).await()
                WakeEnqueueResult.Accepted
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                WakeEnqueueResult.Unavailable
            } catch (_: LinkageError) {
                WakeEnqueueResult.Unavailable
            }
        }

    fun uniqueLane(envelope: WakeEnvelope): String {
        val generation = MessageDigest.getInstance("SHA-256").digest(envelope.generation.encodeToByteArray()).toHexString()
        // Do not append a new wake to a pre-upgrade chain waiting for network
        // validation. Old work still checks its original expiry and owner.
        return "rinlo-push-v3-${envelope.kind.wireName()}-$generation"
    }

    // All encrypted events are indistinguishable at handoff. A later wake may
    // carry a short-lived call, so it must never depend on a sleeping retry.
    // Only one delayed job per delivery interval is needed for a full incremental
    // sync. A stalled retry cannot absorb a newer interval or refresh its own TTL.
    fun retryLane(envelope: WakeEnvelope) =
        "${uniqueLane(envelope)}-retry-${envelope.sentAtMillis / BackoffMillis}"

    fun attempt(tags: Set<String>, retries: Int) = if (DelayedMatrix in tags) retries + 1 else retries

    suspend fun deferMatrixRetry(work: WorkManager, envelope: WakeEnvelope): Boolean {
        if (envelope.kind != WakeKind.Matrix) return false
        val retry = OneTimeWorkRequest.Builder(RinloPushWorker::class.java)
            .setInputData(input(envelope))
            .addTag(DelayedMatrix)
            .setInitialDelay(BackoffMillis, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.LINEAR, BackoffMillis * 2, TimeUnit.MILLISECONDS)
            .build()
        work.enqueueUniqueWork(retryLane(envelope), ExistingWorkPolicy.KEEP, retry).await()
        return true
    }

    fun input(envelope: WakeEnvelope): Data = Data.Builder()
        .putString(VersionKey, Version)
        .putString(KindKey, envelope.kind.wireName())
        .putString(GenerationKey, envelope.generation)
        .putLong(SentAtKey, envelope.sentAtMillis)
        .build()

    fun decode(input: Data, nowMillis: Long): WakeEnvelope? {
        val values = input.keyValueMap
        if (values.keys != fields) return null
        val version = values[VersionKey] as? String ?: return null
        val kind = values[KindKey] as? String ?: return null
        val generation = values[GenerationKey] as? String ?: return null
        val sentAt = values[SentAtKey] as? Long ?: return null
        return WakeEnvelope.read(mapOf(VersionKey to version, KindKey to kind, GenerationKey to generation), sentAt, nowMillis)
    }

    suspend fun run(
        input: Data,
        attempt: Int,
        nowMillis: () -> Long,
        deliver: suspend (WakeEnvelope) -> WakeResult,
    ): WakeRunDecision {
        if (attempt !in 0 until AttemptLimit) return WakeRunDecision.Done
        val envelope = decode(input, nowMillis()) ?: return WakeRunDecision.Done
        val outcome = try {
            deliver(envelope)
        } catch (_: CancellationException) {
            // WorkManager treats handler-local cancellation as failure and fails waiting descendants.
            currentCoroutineContext().ensureActive()
            WakeResult.RetryLater
        } catch (_: Exception) {
            WakeResult.RetryLater
        } catch (_: LinkageError) {
            WakeResult.RetryLater
        }
        val nextAttempt = attempt + 1
        if (outcome != WakeResult.RetryLater || nextAttempt >= AttemptLimit) return WakeRunDecision.Done
        val now = nowMillis()
        val backoff = nextAttempt * BackoffMillis
        return if (envelope.isTimely(now) && envelope.isTimely(now + backoff)) WakeRunDecision.Retry
        else WakeRunDecision.Done
    }

    private fun WakeKind.wireName(): String = when (this) {
        WakeKind.Matrix -> "matrix"
        WakeKind.Moments -> "moments"
    }
}

/** Runs in the app process and rechecks session ownership before the SDK can restore. */
class RinloPushWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!DebugServices.permitsWake()) return Result.success()
        val attempt = RinloPushWork.attempt(tags, runAttemptCount)
        val decision = RinloPushWork.run(inputData, attempt, System::currentTimeMillis) {
            LoginSessionOwner.handleWake(applicationContext, it)
        }
        if (decision == WakeRunDecision.Done) return Result.success()
        if (attempt != 0) return Result.retry()
        val envelope = RinloPushWork.decode(inputData, System.currentTimeMillis()) ?: return Result.success()
        if (envelope.kind != WakeKind.Matrix) return Result.retry()
        // Commit the independent retry before completing the head. If storage
        // fails, retain WorkManager's bounded fallback instead of losing the wake.
        return try {
            RinloPushWork.deferMatrixRetry(WorkManager.getInstance(applicationContext), envelope)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
