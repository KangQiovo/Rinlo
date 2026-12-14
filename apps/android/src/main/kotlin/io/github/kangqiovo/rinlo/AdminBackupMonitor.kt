package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.admin.AdminBackupJob
import io.github.kangqiovo.rinlo.admin.AdminBackupState
import io.github.kangqiovo.rinlo.admin.AdminFailureKind
import io.github.kangqiovo.rinlo.admin.AdminOverview
import io.github.kangqiovo.rinlo.admin.AdminSection
import io.github.kangqiovo.rinlo.admin.AdminState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** A fresh, authenticated overview is the only status endpoint. Only read while a job is
 * active. Do not replay a write or replace the independently timed disk and inventory data. */
internal suspend fun watchAdminBackup(
    state: MutableStateFlow<AdminState>,
    ownerId: String,
    read: suspend () -> AdminOverview,
    revoked: (AdminFailureKind) -> Unit,
    pollMillis: Long = 10_000L,
    timeoutMillis: Long = 8_000L,
) {
    fun AdminState.pending(): AdminBackupJob? = overview?.backupJob?.takeIf {
        administratorId == ownerId && section == AdminSection.OVERVIEW && !busy && failure == null && it.inProgress
    }
    state.map { it.pending() }.distinctUntilChanged().collectLatest { job ->
        if (job == null) return@collectLatest
        var backoff = 1
        while (state.value.pending() == job) {
            delay(pollMillis * backoff)
            if (state.value.pending() != job) break
            val result = try {
                withTimeoutOrNull(timeoutMillis) { read() }
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                val kind = error.adminFailureKind()
                if (kind == AdminFailureKind.FORBIDDEN || kind == AdminFailureKind.UNAUTHENTICATED) {
                    if (state.value.pending() == job) revoked(kind)
                    return@collectLatest
                }
                null
            }
            currentCoroutineContext().ensureActive()
            // A service restart may briefly return an empty, older, or pre-start receipt.
            // Never enable a second submission on the strength of such a response.
            val fresh = result?.takeIf { response ->
                val latest = response.backupJob ?: return@takeIf false
                val requested = latest.requestedAt ?: return@takeIf false
                latest.local == job.local && requested >= (job.requestedAt ?: 1L) &&
                    latest.state != AdminBackupState.IDLE && latest.state != AdminBackupState.UNAVAILABLE &&
                    !(requested == job.requestedAt && job.state == AdminBackupState.RUNNING &&
                        latest.state == AdminBackupState.QUEUED)
            }
            state.update { current ->
                when {
                    current.pending() != job -> current
                    fresh == null -> current.copy(backupStatusDelayed = true)
                    else -> current.copy(backupStatusDelayed = false, overview = current.overview?.copy(
                        backupJob = fresh.backupJob, hostBackupStatus = fresh.hostBackupStatus,
                    ))
                }
            }
            backoff = if (fresh != null) 1 else (backoff * 2).coerceAtMost(4)
        }
    }
}
