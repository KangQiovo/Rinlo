package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.chat.AutoReplyPrefix
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.github.kangqiovo.rinlo.chat.DirectIncoming
import io.github.kangqiovo.rinlo.ui.AiIssue
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** The last selection check runs on the SDK dispatcher, after it resolves room membership. */
internal class AutoReplyDraft(
    val text: String,
    val reaction: String? = null,
    val deliver: (suspend (String, () -> Boolean) -> Boolean)? = null,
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
    val send: suspend (String, () -> Boolean) -> Boolean,
    val report: (AiIssue?) -> Unit = {},
) {
    var work: Job? = null
}

/** No history is added. The SDK flow is already bound to a single direct room and one peer. */
private class ReplyTurn(first: DirectIncoming) {
    private val started = TimeSource.Monotonic.markNow()
    private var lastArrival = started
    private val firstTimestamp = first.timestamp
    private var lastTimestamp = first.timestamp
    private val input = StringBuilder(first.text)

    val remainingMs get() = MAX_TURN_MS - started.elapsedNow().inWholeMilliseconds
    val quietMs get() = minOf(remainingMs, QUIET_MS - lastArrival.elapsedNow().inWholeMilliseconds)

    fun prompt() = input.toString()

    fun append(next: DirectIncoming, generating: Boolean): Boolean {
        // Respect sender timestamps too, so separate turns in one sync batch stay separate.
        val maxGap = if (generating) MAX_TURN_MS else QUIET_MS
        if (remainingMs <= 0 || next.timestamp !in (firstTimestamp - MAX_TURN_MS)..(firstTimestamp + MAX_TURN_MS) ||
            next.timestamp !in (lastTimestamp - maxGap)..(lastTimestamp + maxGap) ||
            input.length + 1 + next.text.length > AUTO_TURN_MAX_LENGTH
        ) return false
        input.append('\n').append(next.text)
        lastTimestamp = next.timestamp
        lastArrival = TimeSource.Monotonic.markNow()
        return true
    }
}

/** One ordered subscription keeps its replay guard while retrying. Never buffer a backlog of decrypted chat. */
private fun AutoReplyRequest.freshMessages(allowed: () -> Boolean): Flow<DirectIncoming> {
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
        event.copy(text = text.take(AUTO_TURN_MAX_LENGTH))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun AutoReplyRequest.respondWhileAllowed(
    allowed: () -> Boolean,
    progress: (Boolean) -> Unit,
) = coroutineScope {
    val inbox = freshMessages(allowed).buffer(0).produceIn(this)
    var pending: DirectIncoming? = null
    try {
        while (allowed()) {
            val first = pending ?: inbox.receiveCatching().getOrNull() ?: break
            pending = null
            if (first.timestamp < System.currentTimeMillis() - MAX_MESSAGE_AGE_MS) continue
            val turn = ReplyTurn(first)
            try {
                while (allowed()) {
                    while (turn.quietMs > 0) {
                        // A select cannot lose a newly arrived event to a competing timeout.
                        val next = select<DirectIncoming?> {
                            inbox.onReceiveCatching { it.getOrNull() }
                            onTimeout(turn.quietMs.coerceAtLeast(0L)) { null }
                        } ?: break
                        if (!turn.append(next, generating = false)) {
                            pending = next
                            break
                        }
                    }
                    if (!allowed()) break
                    progress(true)
                    var extended = false
                    val draft = supervisorScope {
                        val generation = async { withTimeoutOrNull(GENERATION_TIMEOUT_MS) { generate(turn.prompt()) } }
                        // Before delivery we may still replace a draft. Once sending starts we never retry it.
                        val extra = if (pending == null && turn.remainingMs > 0) select<DirectIncoming?> {
                            inbox.onReceiveCatching { it.getOrNull() }
                            generation.onJoin { null }
                            onTimeout(turn.remainingMs.coerceAtLeast(0L)) { null }
                        } else null
                        if (extra != null && turn.append(extra, generating = true)) {
                            extended = true
                            generation.cancelAndJoin()
                            null
                        } else {
                            if (extra != null) pending = extra
                            generation.await()
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    if (!allowed()) break
                    if (extended) continue
                    deliverTurn(draft, allowed)
                    break
                }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (failure.lostAuthorization()) throw failure
                if (allowed()) report(failure.uiIssue())
            } finally {
                if (allowed()) progress(false)
            }
        }
    } finally {
        inbox.cancel()
    }
}

private suspend fun AutoReplyRequest.deliverTurn(draft: AutoReplyDraft?, allowed: () -> Boolean) {
    if (draft == null) return report(AiIssue.UNAVAILABLE)
    if (!draft.isCurrent()) return
    val body = draft.text.trim().removePrefix(AutoReplyPrefix).trim().take(MAX_RESPONSE_LENGTH)
    val sent = body.isNotBlank() && withTimeoutOrNull(SEND_TIMEOUT_MS) {
        allowed() && (draft.deliver ?: send)(body, draft.isCurrent)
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
