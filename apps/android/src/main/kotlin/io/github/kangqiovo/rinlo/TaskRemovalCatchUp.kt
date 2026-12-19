package io.github.kangqiovo.rinlo

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One short handoff check. Android owns sticky restarts; this work never starts a service. */
internal object TaskRemovalCatchUp {
    private const val lane = "rinlo-direct-task-removal"
    private const val generationKey = "generation"
    private const val runKey = "run"
    private const val pidKey = "pid"
    private const val bootKey = "boot"
    private const val createdKey = "created"

    private fun boot(app: Context) = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)

    internal fun input(run: BackgroundDelivery.Run, pid: Int, boot: Int, now: Long): Data =
        Data.Builder().putString(generationKey, run.generation).putString(runKey, run.id)
            .putInt(pidKey, pid).putInt(bootKey, boot).putLong(createdKey, now).build()

    fun schedule(app: Context, run: BackgroundDelivery.Run) {
        // No network or blocking WorkManager wait on the Service callback.
        try {
            val boot = boot(app)
            if (boot < 0) return
            val job = OneTimeWorkRequest.Builder(TaskRemovalCatchUpWorker::class.java)
                .setInputData(input(run, Process.myPid(), boot, SystemClock.elapsedRealtime()))
                .setInitialDelay(20, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            LoginSessionOwner.updateWakeBinding {
                if (BackgroundDelivery.activeReceiver(app, run.generation, run) != null) {
                    // An older offline job may have expired or belong to a previous PID.
                    WorkManager.getInstance(app).enqueueUniqueWork(lane, ExistingWorkPolicy.REPLACE, job)
                }
            }
        } catch (_: Exception) {
            // Scheduling is optional. The live receiver must keep its lease.
        }
    }

    fun cancel(app: Context) {
        try {
            WorkManager.getInstance(app).cancelUniqueWork(lane)
        } catch (_: Exception) {
            // The durable stop marker has already been revoked.
        }
    }

    internal fun matchesExit(data: Data, boot: Int, now: Long, pid: Int, reason: Int): Boolean {
        val created = data.getLong(createdKey, -1)
        if (created < 0 || now - created !in 0L..120_000L ||
            boot < 0 || data.getInt(bootKey, -1) != boot || pid <= 0 || data.getInt(pidKey, -1) != pid
        ) return false
        // Android's active-apps Stop can leave scheduled work behind. Only
        // accept an identified system reclamation, never a user or unknown exit.
        return reason == ApplicationExitInfo.REASON_LOW_MEMORY || reason == ApplicationExitInfo.REASON_SIGNALED ||
            reason == ApplicationExitInfo.REASON_DEPENDENCY_DIED || reason == ApplicationExitInfo.REASON_FREEZER
    }

    suspend fun runOnce(app: Context, data: Data) {
        val generation = data.getString(generationKey) ?: return
        val id = data.getString(runKey) ?: return
        fun current() = BackgroundDelivery.interruptedRun(app, generation, id)
        val account = current() ?: return // normal case: the sticky receiver is alive
        val exit = app.getSystemService(ActivityManager::class.java)
            ?.getHistoricalProcessExitReasons(app.packageName, 0, 12)?.firstOrNull {
                it.processName == app.packageName && it.realUid == Process.myUid()
            } ?: return
        if (!matchesExit(data, boot(app), SystemClock.elapsedRealtime(), exit.pid, exit.reason)) return
        if (!DebugServices.permitsWake()) return
        val notices = RinloSystemNotices(app)
        for (kind in WakeKind.entries) {
            if (!notices.allowsWake(kind)) continue
            LoginSessionOwner.handleWake(app, WakeRequest(account, kind)) {
                current()?.takeIf {
                    BackgroundDelivery.selected(app, generation)?.allows(kind) == true && notices.allowsWake(kind)
                }
            }
        }
    }
}

class TaskRemovalCatchUpWorker(app: Context, params: WorkerParameters) : CoroutineWorker(app, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            if (runAttemptCount == 0) withTimeoutOrNull(45_000L) {
                TaskRemovalCatchUp.runOnce(applicationContext, inputData)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The normal periodic schedule handles subsequent failures.
        }
        Result.success()
    }
}
