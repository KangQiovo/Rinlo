package io.github.kangqiovo.rinlo.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

const val MergedForwardEntryLimit = 64

/** Sort once before partitioning, even when earlier selections are outside the current window.
 * Event ID breaks timestamp ties in the same order used to prepare the Matrix record. */
fun orderedForwardEvents(times: Map<String, Long>, isRedacted: (String) -> Boolean): List<String> =
    times.entries.filterNot { isRedacted(it.key) }
        .sortedWith(compareBy<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
        .map { it.key }

data class ForwardBatchProgress(
    val total: Int,
    val confirmed: Int = 0,
    val unconfirmed: Int = 0,
    val rejected: Int = 0,
    val entryLimit: Boolean = false,
    val byteLimit: Boolean = false,
) {
    val complete: Boolean get() = total > 0 && confirmed == total
    val pending: Int get() = total - confirmed - unconfirmed - rejected
}

/**
 * An in-memory cursor per recipient, never an outbox. Progress counts selected source messages.
 * The Matrix transaction includes the operation, target and exact source IDs. Only advance past
 * acknowledged events, retaining the same slice on a timeout, cancellation or explicit retry.
 */
class ForwardBatch(
    private val operationId: String,
    eventIds: List<String>,
    targets: Set<String>,
    private val merged: Boolean,
) {
    private val events = eventIds.distinct()
    private val recipients = targets.associateWith { Cursor() }
    private class Cursor {
        var next = 0
        var end = 0
        var width = MergedForwardEntryLimit
        var failure: MergedForwardFailure? = null
    }
    private var sending = false
    private var entryFailures = 0
    private var byteFailures = 0
    var progress = ForwardBatchProgress(events.size * recipients.size)
        private set

    fun delivered(target: String): Boolean = recipients[target]?.next == events.size

    suspend fun send(
        individual: suspend (String, String, String) -> MessageForwardResult,
        bundle: (suspend (String, List<String>, String) -> MergedForwardResult)?,
        onProgress: (ForwardBatchProgress) -> Unit,
    ) {
        if (sending || (merged && bundle == null)) return
        sending = true
        try {
            for ((target, cursor) in recipients) {
                while (cursor.next < events.size) {
                    // Even a synchronously completing callback must leave room for stop and redraw.
                    yield()
                    if (cursor.end == cursor.next) {
                        cursor.end = minOf(events.size, cursor.next + if (merged) cursor.width else 1)
                    }
                    val previous = cursor.failure
                    val failure = try {
                        if (merged) {
                            val part = events.subList(cursor.next, cursor.end)
                            (checkNotNull(bundle)(operationId, part, target) as? MergedForwardResult.Rejected)?.reason
                        } else individual(operationId, events[cursor.next], target).failure()
                    } catch (cancelled: CancellationException) {
                        record(cursor, MergedForwardFailure.UNCONFIRMED)
                        onProgress(progress)
                        throw cancelled
                    } catch (_: Exception) {
                        MergedForwardFailure.UNCONFIRMED
                    }
                    // A known pre-send size rejection can be retried as smaller ordered records.
                    // Never repartition a possibly accepted transaction.
                    if (previous == null && cursor.end - cursor.next > 1 &&
                        (failure == MergedForwardFailure.ENTRY_LIMIT || failure == MergedForwardFailure.BYTE_LIMIT)
                    ) {
                        cursor.width = (cursor.end - cursor.next) / 2
                        cursor.end = cursor.next + cursor.width
                        continue
                    }
                    record(cursor, if (failure != null && previous == MergedForwardFailure.UNCONFIRMED) previous else failure)
                    onProgress(progress)
                    currentCoroutineContext().ensureActive()
                    if (failure == MergedForwardFailure.AUTHORIZATION_CHANGED) return
                    if (failure != null) break // Keep order in this chat, allow other recipients to finish.
                }
            }
        } finally {
            sending = false
        }
    }

    private fun record(cursor: Cursor, failure: MergedForwardFailure?) {
        val size = cursor.end - cursor.next
        val previous = cursor.failure
        fun MergedForwardFailure?.uncertain() = if (this == MergedForwardFailure.UNCONFIRMED) size else 0
        fun MergedForwardFailure?.rejected() = if (this == null) 0 else size - uncertain()
        if (previous == MergedForwardFailure.ENTRY_LIMIT) entryFailures--
        if (previous == MergedForwardFailure.BYTE_LIMIT) byteFailures--
        if (failure == MergedForwardFailure.ENTRY_LIMIT) entryFailures++
        if (failure == MergedForwardFailure.BYTE_LIMIT) byteFailures++
        cursor.failure = failure
        if (failure == null) cursor.next = cursor.end
        progress = progress.copy(
            confirmed = progress.confirmed + if (failure == null) size else 0,
            unconfirmed = progress.unconfirmed - previous.uncertain() + failure.uncertain(),
            rejected = progress.rejected - previous.rejected() + failure.rejected(),
            entryLimit = entryFailures > 0,
            byteLimit = byteFailures > 0,
        )
    }
}

private fun MessageForwardResult.failure(): MergedForwardFailure? = when (this) {
    is MessageForwardResult.Accepted -> null
    MessageForwardResult.SourceUnavailable -> MergedForwardFailure.SOURCE_UNAVAILABLE
    MessageForwardResult.DestinationUnavailable -> MergedForwardFailure.DESTINATION_UNAVAILABLE
    MessageForwardResult.TransferFailed -> MergedForwardFailure.TRANSFER_FAILED
    MessageForwardResult.AuthorizationChanged -> MergedForwardFailure.AUTHORIZATION_CHANGED
    MessageForwardResult.Unconfirmed -> MergedForwardFailure.UNCONFIRMED
}
