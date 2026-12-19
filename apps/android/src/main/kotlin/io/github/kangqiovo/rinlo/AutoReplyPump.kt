package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.chat.AutoReplyPrefix
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.github.kangqiovo.rinlo.chat.DirectIncoming
import io.github.kangqiovo.rinlo.ui.AiIssue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.job
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** The source is attached locally after generation and stays with the reply through media fallback. */
internal class AutoReplyMessage(val sourceEventIds: List<String>, val text: String) {
    constructor(sourceEventId: String, text: String) : this(listOf(sourceEventId), text)
    val sourceEventId: String get() = sourceEventIds.last()

    override fun toString() = "AutoReplyMessage(redacted)"
}

/** The last selection check runs on the SDK dispatcher, after it resolves room membership. */
internal class AutoReplyDraft(
    val text: String,
    val reaction: String? = null,
    val deliver: (suspend (AutoReplyMessage, () -> Boolean) -> Boolean)? = null,
    val isCurrent: () -> Boolean,
) {
    override fun toString() = "AutoReplyDraft(redacted)"
}

internal class AutoReplyRequest(
    val id: Long,
    val roomId: String,
    val incoming: Flow<DirectIncoming>,
    val isAllowed: () -> Boolean,
    val generate: suspend (String) -> AutoReplyDraft?,
    val send: suspend (AutoReplyMessage, () -> Boolean) -> Boolean,
    val report: (AiIssue?) -> Unit = {},
    val sourcesCurrent: suspend (List<String>) -> Boolean = { true },
) {
    var work: Job? = null

    private class Revision(val manualReplyNanos: Long?) {
        val superseded = CompletableDeferred<Unit>()
    }

    // Publish the cutoff and cancellation signal together. The SDK also checks the revision on IO.
    @Volatile private var activeRevision = Revision(null)
    val revision: Deferred<Unit> get() = activeRevision.superseded

    fun revisionFor(observedNanos: Long?): Deferred<Unit>? {
        val snapshot = activeRevision
        val cutoff = snapshot.manualReplyNanos
        // Compare elapsed process time, independent of sender clocks and decryption order.
        if (observedNanos != null && cutoff != null && observedNanos - cutoff <= 0L) return null
        return snapshot.superseded
    }

    fun manualReplySent() {
        val previous = activeRevision
        activeRevision = Revision(System.nanoTime())
        previous.superseded.complete(Unit)
    }

    // Manual sends can suspend for media preparation. Wait outside the SDK lock so they can
    // make progress. Only the final, non-suspending SDK guard reads this from another thread.
    private var manualCount = 0
    @Volatile private var manualDone: CompletableDeferred<Unit>? = null
    val sendingManually: Boolean get() = manualDone != null

    fun beginManual() {
        if (manualCount++ == 0) manualDone = CompletableDeferred()
    }

    fun finishManual(sent: Boolean) {
        if (sent) manualReplySent()
        if (--manualCount == 0) {
            val done = manualDone
            manualDone = null
            done?.complete(Unit)
        }
    }

    suspend fun awaitManual() {
        while (true) (manualDone ?: return).await()
    }
}

internal suspend fun sendManualReply(
    roomId: String,
    active: () -> AutoReplyRequest?,
    send: suspend () -> Boolean,
): Boolean = sendManualBatch(roomId, active) { send() }

internal suspend fun sendManualBatch(
    roomId: String,
    active: () -> AutoReplyRequest?,
    send: suspend (onFirstAccepted: () -> Unit) -> Boolean,
): Boolean {
    val request = active()?.takeIf { it.roomId == roomId && it.isAllowed() } ?: return send {}
    request.beginManual()
    var pending = true
    fun finish(sent: Boolean) {
        if (!pending) return
        pending = false
        request.finishManual(sent && active() === request)
    }
    return try {
        send { finish(true) }.also { finish(it) }
    } finally {
        finish(false)
    }
}

private class QueuedIncoming(val event: DirectIncoming, val revision: Deferred<Unit>)

/** No history is added. The SDK flow is already bound to a single direct room and one peer. */
private class ReplyTurn(first: DirectIncoming) {
    private val started = TimeSource.Monotonic.markNow()
    private var lastArrival = started
    private val firstTimestamp = first.timestamp
    private var lastTimestamp = first.timestamp
    private val inputs = mutableListOf(first)
    private var length = first.text.length

    val remainingMs get() = MAX_TURN_MS - started.elapsedNow().inWholeMilliseconds
    val quietMs get() = minOf(remainingMs, QUIET_MS - lastArrival.elapsedNow().inWholeMilliseconds)

    // A missing key may let a later message decrypt first. Reconstruct the observed order
    // only inside this turn. Never block unrelated turns waiting for an older key.
    fun snapshot(): List<DirectIncoming> =
        if (inputs.all { it.observedNanos != null }) inputs.sortedBy { it.observedNanos }
        else inputs.toList()

    fun append(next: DirectIncoming, generating: Boolean): Boolean {
        // Respect sender timestamps too, so separate turns in one sync batch stay separate.
        val maxGap = if (generating) MAX_TURN_MS else QUIET_MS
        if (remainingMs <= 0 || next.timestamp !in (firstTimestamp - MAX_TURN_MS)..(firstTimestamp + MAX_TURN_MS) ||
            next.timestamp !in (lastTimestamp - maxGap)..(lastTimestamp + maxGap) ||
            length + 1 + next.text.length > AUTO_TURN_MAX_LENGTH
        ) return false
        length += 1 + next.text.length
        inputs.add(next)
        lastTimestamp = next.timestamp
        lastArrival = TimeSource.Monotonic.markNow()
        return true
    }
}

/** One ordered subscription keeps its replay guard while retrying. Never buffer a backlog of decrypted chat. */
private fun AutoReplyRequest.freshMessages(allowed: () -> Boolean): Flow<QueuedIncoming> {
    val seen = linkedMapOf<String, Long>()
    var retryDelay = 1_000L
    return incoming.retryWhen { failure, _ ->
        if (!allowed() || failure !is Exception || failure is CancellationException ||
            failure.lostAuthorization()
        ) return@retryWhen false
        report(AiIssue.UNAVAILABLE)
        delay(retryDelay)
        retryDelay = (retryDelay * 2).coerceAtMost(15_000L)
        allowed()
    }.mapNotNull { event ->
        if (!allowed()) return@mapNotNull null
        retryDelay = 1_000L
        val now = System.currentTimeMillis()
        if (event.eventId.isBlank() || event.timestamp !in (now - MAX_MESSAGE_AGE_MS)..(now + CLOCK_SKEW_MS)) {
            return@mapNotNull null
        }
        val text = event.text.trim()
        if (text.isEmpty() || text.startsWith(AutoReplyPrefix.trimEnd()) || text.startsWith("rinlo://")) {
            return@mapNotNull null
        }
        while (seen.isNotEmpty() && seen.values.first() < now - MAX_MESSAGE_AGE_MS - CLOCK_SKEW_MS) {
            seen.remove(seen.keys.first())
        }
        if (seen.putIfAbsent(event.eventId, now) != null) return@mapNotNull null
        // Keep even a late decryption in the replay guard. Queue only under the revision we checked.
        val accepted = revisionFor(event.observedNanos) ?: return@mapNotNull null
        QueuedIncoming(event.copy(text = text.take(AUTO_TURN_MAX_LENGTH)), accepted)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun AutoReplyRequest.respondWhileAllowed(
    allowed: () -> Boolean,
    progress: (Boolean) -> Unit,
) = coroutineScope {
    val inbox = freshMessages(allowed).buffer(0).produceIn(this)
    var pending: QueuedIncoming? = null
    try {
        while (allowed()) {
            val first = pending ?: inbox.receiveCatching().getOrNull() ?: break
            pending = null
            if (first.revision !== revision || first.event.timestamp < System.currentTimeMillis() - MAX_MESSAGE_AGE_MS) continue
            val current = { first.revision === revision && allowed() }
            val turn = ReplyTurn(first.event)
            try {
                while (current()) {
                    while (turn.quietMs > 0) {
                        // A select cannot lose a newly arrived event to a competing timeout.
                        val next = select<QueuedIncoming?> {
                            inbox.onReceiveCatching { it.getOrNull() }
                            first.revision.onAwait { null }
                            onTimeout(turn.quietMs.coerceAtLeast(0L)) { null }
                        } ?: break
                        if (next.revision !== first.revision || !turn.append(next.event, generating = false)) {
                            pending = next
                            break
                        }
                    }
                    if (!current()) break
                    progress(true)
                    // Bind the whole prompt to its input events. A pending event belongs to the next turn.
                    val inputs = turn.snapshot()
                    val sourceEventIds = inputs.map { it.eventId }
                    var extended = false
                    var withdrawn = false
                    val draft = supervisorScope {
                        val generation = async {
                            withTimeoutOrNull(GENERATION_TIMEOUT_MS) {
                                do {
                                    awaitManual()
                                    if (!current()) return@withTimeoutOrNull null
                                    // A manual upload may have started while the SDK was reading.
                                    // Recheck after it fails. Success invalidates this entire turn.
                                    withdrawn = !sourcesCurrent(sourceEventIds)
                                    if (withdrawn) return@withTimeoutOrNull null
                                } while (sendingManually)
                                if (current()) generate(inputs.joinToString("\n") { it.text }) else null
                            }
                        }
                        val cancellation = first.revision.invokeOnCompletion { generation.cancel() }
                        generation.invokeOnCompletion { cancellation.dispose() }
                        // Before delivery we may still replace a draft. Once sending starts we never retry it.
                        val extra = if (pending == null && turn.remainingMs > 0) select<QueuedIncoming?> {
                            inbox.onReceiveCatching { it.getOrNull() }
                            generation.onJoin { null }
                            onTimeout(turn.remainingMs.coerceAtLeast(0L)) { null }
                        } else null
                        if (extra != null && extra.revision === first.revision && turn.append(extra.event, generating = true)) {
                            extended = true
                            generation.cancelAndJoin()
                            null
                        } else {
                            if (extra != null) pending = extra
                            generation.await()
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    if (!current()) break
                    if (extended) continue
                    if (!withdrawn) deliverTurn(sourceEventIds, draft, current)
                    break
                }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (failure.lostAuthorization()) throw failure
                if (current()) report(failure.uiIssue())
            } finally {
                if (allowed()) progress(false)
            }
        }
    } finally {
        inbox.cancel()
    }
}

private suspend fun AutoReplyRequest.deliverTurn(sourceEventIds: List<String>, draft: AutoReplyDraft?, allowed: () -> Boolean) {
    if (draft == null) return report(AiIssue.UNAVAILABLE)
    awaitManual()
    if (!allowed()) return
    if (!draft.isCurrent()) return
    val body = draft.text.trim().removePrefix(AutoReplyPrefix).trim().take(MAX_RESPONSE_LENGTH)
    val sent = body.isNotBlank() && withTimeoutOrNull(SEND_TIMEOUT_MS) {
        // The SDK resolves the joined peer under its own mutex. A stop, account change or
        // notification revocation during that wait invalidates even an unchanged model.
        val attempt = currentCoroutineContext().job
        val stillAllowed = { allowed() && !sendingManually && draft.isCurrent() && attempt.isActive }
        stillAllowed() && (draft.deliver ?: send)(AutoReplyMessage(sourceEventIds, body), stillAllowed)
    } == true
    if (allowed() && draft.isCurrent()) report(if (sent) null else AiIssue.UNAVAILABLE)
}

private const val QUIET_MS = 2_000L
private const val MAX_TURN_MS = 6_000L
internal const val AUTO_TURN_MAX_LENGTH = 3_000

private fun Exception.lostAuthorization(): Boolean = this is DirectChatFailure && when (reason) {
    DirectChatFailureReason.SESSION_UNAVAILABLE,
    DirectChatFailureReason.UNSUPPORTED_ENCRYPTION,
    DirectChatFailureReason.INVALID_CONTACT -> true
    else -> false
}

private const val MAX_RESPONSE_LENGTH = 1_000
private const val GENERATION_TIMEOUT_MS = 35_000L
private const val SEND_TIMEOUT_MS = 15_000L
private const val MAX_MESSAGE_AGE_MS = 120_000L
private const val CLOCK_SKEW_MS = 30_000L
