package io.github.kangqiovo.rinlo

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.kangqiovo.rinlo.ui.HarnessInstall
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class HarnessStorage(
    val state: HarnessInstall = HarnessInstall.CHECKING,
    val bytes: Long = 0,
    val total: Long = 0,
)

private const val LANE = "rinlo-agent-runtime"
private const val RECEIVED = "received"
private const val DOWNLOAD = "download"
private const val VERIFY = "verify"
private const val CANCEL = "cancel"
private const val REMOVE = "remove"
private const val MODE = "operation"
private val storageGate = Mutex()

/** A user action is the only enqueue path. The job owns the transfer, not a Compose scope. */
internal object RinloHarnessWork {
    fun suspendDownloads(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag("rinlo-harness-transfer")
    }

    fun download(context: Context) {
        if (!DebugServices.blocked) schedule(context, DOWNLOAD)
    }

    /** Recheck a complete local archive without requesting any network capability or retries. */
    fun finishDownload(context: Context) = schedule(context, VERIFY)

    fun remove(context: Context, confirmed: Boolean) = schedule(context, if (confirmed) REMOVE else CANCEL)

    private fun schedule(context: Context, operation: String) {
        val downloading = operation == DOWNLOAD || operation == VERIFY
        if (downloading && !RinloHarnessFiles.supportsRuntime()) return
        val request = OneTimeWorkRequest.Builder(RinloHarnessWorker::class.java)
            .setInputData(Data.Builder().putString(MODE, operation).build())
            .addTag(operation)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 15L, TimeUnit.SECONDS)
        if (operation == DOWNLOAD) {
            request.addTag("rinlo-harness-transfer")
            request.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        }
        WorkManager.getInstance(context).enqueueUniqueWork(
            LANE, if (downloading) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, request.build(),
        )
    }

    internal fun localStorage(root: File, spec: HarnessPackage?, downloadFailed: Boolean = false): HarnessStorage {
        val interrupted = RinloHarnessFiles.interruptedBytes(root)
        if (spec != null && RinloHarnessFiles.installed(root, spec) != null) {
            return HarnessStorage(HarnessInstall.INSTALLED, spec.installedSize + interrupted, spec.archive.size)
        }
        val installed = RinloHarnessFiles.installedBytes(root)
        val state = when {
            spec == null -> HarnessInstall.UNSUPPORTED
            downloadFailed -> HarnessInstall.DOWNLOAD_FAILED
            installed > 0 -> HarnessInstall.UPDATE_REQUIRED
            interrupted > 0 -> HarnessInstall.DOWNLOAD_FAILED
            else -> HarnessInstall.ABSENT
        }
        return HarnessStorage(state, installed + interrupted, spec?.archive?.size ?: 0L)
    }

    internal fun storage(root: File, spec: HarnessPackage?, jobs: List<WorkInfo>): HarnessStorage {
        val work = jobs.firstOrNull { !it.state.isFinished }
        if (work != null) {
            if (REMOVE in work.tags || CANCEL in work.tags) return HarnessStorage(HarnessInstall.REMOVING)
            // A transfer queued by an earlier build may still be waiting for a network.
            // On an unsupported device it must not hide the storage removal action.
            if (spec != null && (DOWNLOAD in work.tags || VERIFY in work.tags)) {
                return HarnessStorage(HarnessInstall.DOWNLOADING,
                    work.progress.getLong(RECEIVED, RinloHarnessFiles.partialBytes(root, spec)), spec.archive.size)
            }
        }
        val failed = jobs.firstOrNull { it.state == WorkInfo.State.FAILED }
        if (failed != null && REMOVE in failed.tags) {
            return HarnessStorage(HarnessInstall.REMOVE_FAILED,
                RinloHarnessFiles.installedBytes(root) + RinloHarnessFiles.interruptedBytes(root))
        }
        return localStorage(root, spec, downloadFailed = failed != null)
    }

    fun observe(context: Context): Flow<HarnessStorage> = flow {
        val spec = RinloHarnessFiles.descriptor(context)
        val root = context.noBackupFilesDir.canonicalFile
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(LANE).collect { jobs ->
            emit(storage(root, spec, jobs))
        }
    }.flowOn(Dispatchers.IO)
}

class RinloHarnessWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        storageGate.withLock {
            val root = applicationContext.noBackupFilesDir.canonicalFile
            val mode = inputData.getString(MODE)
            if (mode == DOWNLOAD && DebugServices.blocked) return@withContext Result.success()
            var retryTransfer = false
            try {
                when (mode) {
                    CANCEL, REMOVE -> RinloHarnessFiles.remove(root, includeInstalled = mode == REMOVE)
                    DOWNLOAD, VERIFY -> {
                        val spec = RinloHarnessFiles.descriptor(applicationContext) ?: return@withLock Result.failure()
                        var last = -1L
                        val size = spec.archive.size
                        suspend fun show(received: Long) {
                            retryTransfer = received < size
                            val time = SystemClock.elapsedRealtime()
                            if (last >= 0 && time - last < 650 && received != size) return
                            last = time
                            setForeground(ForegroundInfo(HARNESS_DOWNLOAD_NOTICE_ID,
                                harnessDownloadNotice(applicationContext, received, size),
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
                            setProgress(Data.Builder().putLong(RECEIVED, received).build())
                        }
                        show(RinloHarnessFiles.partialBytes(root, spec))
                        if (mode == VERIFY) RinloHarnessFiles.install(root, spec)
                        else RinloHarnessFiles.download(root, spec, ::show)
                    }
                    else -> return@withLock Result.failure()
                }
                Result.success()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                if (mode == DOWNLOAD && retryTransfer && failure is IOException && runAttemptCount < 3) {
                    Result.retry()
                } else {
                    if (mode == DOWNLOAD) try {
                        RinloHarnessFiles.remove(root, includeInstalled = false)
                    } catch (_: Exception) {
                        // Preserve anything that failed the installer ownership checks.
                    }
                    Result.failure()
                }
            }
        }
    }
}
