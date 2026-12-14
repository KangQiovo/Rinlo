package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.ui.MomentsIssue
import io.github.kangqiovo.rinlo.ui.MomentsShareResult
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** One preflight at a time. "sent" means accepted by the encrypted SDK outbox, not remote delivery. */
internal suspend fun dispatchMomentsShare(
    requestId: String,
    recipients: Set<String>,
    roomFor: suspend (String) -> String?,
    authorize: suspend (String) -> Unit,
    enqueue: suspend (String, String) -> Unit,
    batchTimeoutMillis: Long = maxOf(60_000L, recipients.size * 4_000L),
    onWorker: (Job) -> Unit = {},
    onProgress: (Int) -> Unit = {},
): MomentsShareResult = coroutineScope {
    val sent = linkedSetOf<String>()
    val failed = linkedMapOf<String, MomentsIssue>()
    var submitting: String? = null
    // Explicit stop cancels only this child. Parent cancellation still discards all UI work.
    val worker = launch(start = CoroutineStart.LAZY) {
        withTimeoutOrNull(batchTimeoutMillis) {
            for (peer in recipients) {
                yield()
                try {
                    val room = roomFor(peer) ?: throw MomentsRequestFailure(MomentsIssue.ACCESS)
                    // Includes time waiting for the profile request lane.
                    withTimeoutOrNull(25_000L) { authorize(peer) } ?: throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
                    currentCoroutineContext().ensureActive()
                    if (roomFor(peer) != room) throw MomentsRequestFailure(MomentsIssue.ACCESS)
                    submitting = peer
                    withTimeoutOrNull(25_000L) { enqueue(room, peer) } ?: throw MomentsRequestFailure(MomentsIssue.SHARE)
                    sent.add(peer)
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    failed[peer] = when {
                        submitting == peer -> MomentsIssue.SHARE
                        failure is MomentsRequestFailure -> failure.issue
                        else -> MomentsIssue.UNAVAILABLE
                    }
                }
                submitting = null
                onProgress(sent.size + failed.size)
            }
        }
    }
    onWorker(worker)
    worker.join()
    currentCoroutineContext().ensureActive()
    if (sent.size + failed.size < recipients.size) {
        // A timed-out SDK write may still be queued. Only untouched recipients can be safely retried.
        for (peer in recipients) {
            if (peer !in sent && peer !in failed) {
                failed[peer] = if (peer == submitting) MomentsIssue.SHARE else MomentsIssue.UNAVAILABLE
            }
        }
    }
    MomentsShareResult(requestId, sent, failed, stopped = worker.isCancelled)
}
