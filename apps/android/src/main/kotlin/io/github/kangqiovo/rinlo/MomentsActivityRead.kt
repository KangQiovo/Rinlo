package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.ui.MomentsActivity
import io.github.kangqiovo.rinlo.ui.RinloNoticeCounts
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun RinloNoticeCounts.hasReadActivity(id: String, exact: String?, through: Long?): Boolean {
    if (activity == 0 || exact == id) return true
    val number = id.toLongOrNull() ?: return false
    return (through != null && number <= through) || oldestUnreadActivityId?.let { number < it } == true
}

// The global oldest ID can stay put while another device reads the last event of one kind.
internal fun RinloNoticeCounts.hasReadActivity(item: MomentsActivity, exact: String?, through: Long?): Boolean =
    this[item.kind.noticeKind()] == 0 || hasReadActivity(item.id, exact, through)

internal data class MomentsReadTarget(val id: String, val through: Boolean) {
    fun covers(other: MomentsReadTarget): Boolean = this == other ||
        (through && other.id.toLong() <= id.toLong())
}

/** Owned by one attachment. All writes and retries run under the same counts lock. */
internal class MomentsReadReceipts(
    private val send: suspend (MomentsReadTarget) -> RinloNoticeCounts,
) {
    private val pending = linkedSetOf<MomentsReadTarget>()
    private var closed = false

    fun close() {
        closed = true
        pending.clear()
    }

    suspend fun write(target: MomentsReadTarget): RinloNoticeCounts {
        currentCoroutineContext().ensureActive()
        check(!closed)
        require((target.id.toLongOrNull() ?: 0L) > 0L)
        val result = try {
            send(target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (!closed && failure.isTransientReadFailure()) pending.add(target)
            else pending.remove(target)
            throw failure
        }
        currentCoroutineContext().ensureActive()
        if (result.activity == 0) pending.clear() else pending.removeAll(target::covers)
        return result
    }

    // Reuse a successful count poll as the connectivity signal. Never re-fetch a page
    // to infer the boundary, nor hold the lock through a retry delay.
    suspend fun retryAfterPoll(counts: RinloNoticeCounts): Pair<MomentsReadTarget, RinloNoticeCounts>? {
        if (closed || pending.isEmpty()) return null
        // A lost response may already have committed. A simultaneous newer event keeps
        // the total positive, but a later oldest-unread marker still settles the retry.
        pending.removeAll { counts.hasReadActivity(it.id, null, null) }
        if (pending.isEmpty()) return null
        val target = pending.asSequence().filter { it.through }.maxByOrNull { it.id.toLong() } ?: pending.first()
        return try {
            val result = write(target)
            if (closed) null else target to result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}

internal fun Exception.isTransientReadFailure(): Boolean = when (this) {
    is MomentsRequestFailure -> retryable
    is MatrixSessionFailure -> reason == SessionFailureReason.NICKNAME_UNAVAILABLE ||
        reason == SessionFailureReason.OPERATION_FAILED || reason == SessionFailureReason.RATE_LIMITED
    is IOException -> true
    else -> false
}

/**
 * The account owns this operation. A departing page can stop awaiting it without
 * cancelling a read the user requested. Leaving the account cancels both steps.
 */
internal fun CoroutineScope.readMomentsActivityOnEntry(
    countsLock: Mutex,
    currentAccount: () -> Boolean,
    fetch: suspend () -> Pair<MomentsResults<MomentsActivity>, RinloNoticeCounts>,
    showPage: suspend (MomentsResults<MomentsActivity>) -> Unit,
    markThrough: suspend (String) -> RinloNoticeCounts,
    receive: (RinloNoticeCounts, String?) -> Unit,
): Deferred<Unit> = async(start = CoroutineStart.UNDISPATCHED) {
    ensureActive()
    if (!currentAccount()) return@async
    // Capture the first authorized page immediately, even if a notice refresh is still in flight.
    val (page, counts) = fetch()
    ensureActive()
    if (!currentAccount()) return@async
    val boundary = page.values.firstOrNull()?.id
    showPage(page)
    countsLock.withLock {
        ensureActive()
        if (!currentAccount()) return@withLock
        receive(counts, null)
        if (counts.activity == 0 || boundary == null) return@withLock
        val receipt = markThrough(boundary)
        ensureActive()
        if (currentAccount()) receive(receipt, boundary)
    }
}
