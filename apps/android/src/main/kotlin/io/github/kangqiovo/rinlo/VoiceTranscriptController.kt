package io.github.kangqiovo.rinlo

import android.os.SystemClock
import androidx.compose.runtime.mutableStateMapOf
import io.github.kangqiovo.rinlo.chat.DirectChatUiState
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.session.IncomingVoiceUpdate
import io.github.kangqiovo.rinlo.ui.ChatVoiceTranscripts
import io.github.kangqiovo.rinlo.ui.VoiceModel
import io.github.kangqiovo.rinlo.ui.VoiceTranscript
import io.github.kangqiovo.rinlo.ui.VoiceTranscriptKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal fun DirectMessage.voiceEligible(automatic: Boolean) =
    (!automatic || !own) && file?.isRinloVoiceClip == true && (file?.size ?: 1L) in 1L..MaxVoiceBytes &&
        (status == DirectMessageStatus.SENT || status == DirectMessageStatus.READ)

/** The SDK may have decrypted an incoming event before the UI publishes the room or replaces
 * its encrypted placeholder. A missing row alone is normal for an offscreen conversation. */
internal fun DirectChatUiState.voiceEligibility(key: VoiceTranscriptKey, automatic: Boolean): Boolean? {
    if (lastRedactedEventId == key.eventId) return false
    val room = rooms.firstOrNull { it.id == key.roomId } ?: return null
    if (room.membership != DirectMembership.JOINED) return false
    val message = if (selectedRoomId == key.roomId)
        timeline.messages.firstOrNull { it.eventId == key.eventId } else null
    if (message?.status == DirectMessageStatus.ENCRYPTED) return null
    return message?.voiceEligible(automatic) ?: automatic
}

/** The history window is bounded by the SDK. It also covers restoration, delayed decryption and
 * live candidates skipped under overload, including rows that Compose has never bound. */
internal fun DirectChatUiState.incomingVoiceKeys(): List<VoiceTranscriptKey> {
    val room = selectedRoomId ?: return emptyList()
    if (rooms.none { it.id == room && it.membership == DirectMembership.JOINED }) return emptyList()
    return timeline.messages.asReversed().mapNotNull { message ->
        val id = message.eventId ?: return@mapNotNull null
        if (id == lastRedactedEventId || !message.voiceEligible(true)) null else VoiceTranscriptKey(room, id)
    }
}

/** A cold sync can finish before attachment, and a room preview may decrypt after its sync batch. */
internal fun DirectChatUiState.incomingVoicePreviews(): Set<VoiceTranscriptKey> = rooms.asSequence().mapNotNull {
    val message = it.preview ?: return@mapNotNull null
    val id = message.eventId ?: return@mapNotNull null
    if (it.membership != DirectMembership.JOINED || id == lastRedactedEventId || !message.voiceEligible(true)) null
    else VoiceTranscriptKey(it.id, id)
}.take(VoiceTranscriptController.Capacity).toSet()

/** Main-thread, account-scoped. Only verified incoming clips can outlive their UI rows. */
internal class VoiceTranscriptController(
    private val scope: CoroutineScope,
    private val eligible: (VoiceTranscriptKey, automatic: Boolean) -> Boolean,
    private val model: suspend (download: Boolean) -> VoiceModel,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val read: suspend (VoiceTranscriptKey, progress: suspend (String) -> Unit) -> String?,
) : ChatVoiceTranscripts {
    private enum class Request { DOWNLOAD, MANUAL, INCOMING, HISTORY }

    private class Entry {
        var viewers = 0
        var automatic = false
        var manual = false
        var hidden = false
        var pending: Request? = null
        var job: Job? = null

        fun priority(): Int = when (pending) {
            Request.MANUAL, Request.DOWNLOAD -> 0
            else -> if (viewers > 0) 1 else if (pending == Request.INCOMING) 2 else 3
        }
    }

    private val entries = linkedMapOf<VoiceTranscriptKey, Entry>()
    private val states = mutableStateMapOf<VoiceTranscriptKey, VoiceTranscript>()
    private val awaitingRoom = linkedSetOf<VoiceTranscriptKey>()
    private val withdrawn = linkedSetOf<VoiceTranscriptKey>()
    private var scanning = emptySet<VoiceTranscriptKey>()
    private var working = false
    private var unavailable: VoiceModel? = null
    private var retryAt = 0L
    private var closed = false

    override fun get(key: VoiceTranscriptKey): VoiceTranscript? = states[key]

    // Keep only a bounded working set of account-local results, including failed and hidden rows.
    // Never evict an active recognition or a bound row. A saturated queue can be revisited from
    // the SDK history window without persisting plaintext or spawning unbounded waiting jobs.
    private fun acquire(key: VoiceTranscriptKey, visible: Boolean = false): Entry? {
        entries[key]?.let { return it }
        if (entries.size >= Capacity) {
            val oldest = entries.entries.firstOrNull {
                it.value.viewers == 0 && it.value.job == null && it.value.pending == null
            } ?: entries.entries.lastOrNull {
                it.value.viewers == 0 && it.value.pending == Request.HISTORY
            } ?: entries.entries.firstOrNull {
                visible && it.value.viewers == 0 && it.value.pending == Request.INCOMING
            } ?: return null
            discard(oldest.key)
        }
        return Entry().also { entries[key] = it }
    }

    // The account feed and the room directory are separate flows. Hold only IDs until access
    // can be checked. A later message can replace the entire room preview before then.
    fun incoming(update: IncomingVoiceUpdate, chat: DirectChatUiState) {
        if (closed) return
        val key = VoiceTranscriptKey(update.roomId, update.eventId)
        val details = update.details
        if (details == null) {
            // The independent withdrawal feed may overtake a delayed clip or stale preview.
            withdrawn.remember(key)
            discard(key)
        } else if (key !in withdrawn && details.isRinloVoiceClip && (details.size ?: 1L) in 1L..MaxVoiceBytes) {
            acceptIncoming(key, chat)
        }
    }

    private fun acceptIncoming(key: VoiceTranscriptKey, chat: DirectChatUiState) {
        when (chat.voiceEligibility(key, automatic = true)) {
            null -> awaitingRoom.remember(key)
            false -> discard(key)
            true -> {
                awaitingRoom.remove(key)
                received(key)
            }
        }
    }

    private fun MutableSet<VoiceTranscriptKey>.remember(key: VoiceTranscriptKey) {
        if (add(key) && size > Capacity) remove(first())
    }

    fun scan(chat: DirectChatUiState) {
        if (closed) return
        awaitingRoom.toList().forEach { acceptIncoming(it, chat) }
        // Previews can be old. They share the bounded history budget and must yield to the
        // live feed, even during a cold sync with hundreds of unopened conversations.
        val window = (chat.incomingVoiceKeys().asSequence() + chat.incomingVoicePreviews())
            .distinct().take(Capacity).toSet()
        window.forEach { if (it !in scanning) offer(it, Request.HISTORY) }
        scanning = window
    }

    fun received(key: VoiceTranscriptKey) = offer(key, Request.INCOMING)

    private fun offer(key: VoiceTranscriptKey, request: Request) {
        if (closed || key in withdrawn || !eligible(key, true)) return
        val entry = acquire(key) ?: return
        entry.automatic = true
        entry.manual = false
        if (entry.pending == Request.HISTORY && request == Request.INCOMING) entry.pending = request
        if (entry.hidden || entry.job != null || entry.pending != null) return
        val result = states[key]
        if (result == null || result is VoiceTranscript.Model && nowMs() >= retryAt) {
            enqueue(key, entry, request)
        }
    }

    override fun show(key: VoiceTranscriptKey, automatic: Boolean): () -> Unit {
        if (closed || key in withdrawn || !eligible(key, false)) return {}
        val entry = acquire(key, visible = true) ?: return {}
        entry.viewers++
        if (automatic) received(key)
        return {
            if (entries[key] === entry && --entry.viewers == 0) {
                if (entry.manual) cancel(key, entry)
                if (!entry.hidden && states[key] == null) entries.remove(key)
            }
        }
    }

    override fun request(key: VoiceTranscriptKey, download: Boolean) {
        val entry = entries[key] ?: return
        if (entry.viewers == 0 || entry.job != null || entry.pending != null || !eligible(key, false)) return
        if (download && states[key] != VoiceTranscript.Model(VoiceModel.DOWNLOADABLE)) return
        entry.hidden = false
        enqueue(key, entry, if (download) Request.DOWNLOAD else Request.MANUAL)
    }

    override fun hide(key: VoiceTranscriptKey) {
        val entry = entries[key] ?: return
        entry.hidden = true
        cancel(key, entry)
        states.remove(key)
    }

    fun discard(key: VoiceTranscriptKey) {
        awaitingRoom.remove(key)
        entries.remove(key)?.let { cancel(key, it) }
        states.remove(key)
    }

    fun prune() {
        for ((key, entry) in entries.toList()) {
            if (entry.automatic && !eligible(key, true)) {
                if (!entry.manual) {
                    cancel(key, entry)
                    states.remove(key)
                }
                entry.automatic = false
            }
            if (!entry.automatic && !eligible(key, false)) discard(key)
            else if (entry.manual && !eligible(key, false)) cancel(key, entry)
        }
        if (entries.isEmpty()) unavailable = null
    }

    fun resetScan() {
        scanning = emptySet()
        awaitingRoom.clear()
        unavailable = null
        retryAt = 0L
        prune()
    }

    fun close() {
        closed = true
        entries.values.forEach { it.job?.cancel() }
        entries.clear()
        states.clear()
        awaitingRoom.clear()
        withdrawn.clear()
        scanning = emptySet()
    }

    private fun cancel(key: VoiceTranscriptKey, entry: Entry) {
        val running = entry.job
        if (running == null && entry.pending == null) return
        entry.pending = null
        entry.job = null
        running?.cancel()
        states.remove(key)
    }

    private fun enqueue(key: VoiceTranscriptKey, entry: Entry, request: Request) {
        entry.manual = !entry.automatic
        entry.pending = request
        states[key] = VoiceTranscript.Queued
        if (working) return
        working = true
        scope.launch {
            try {
                // One cancellable reader, with no coroutine per waiting item. Re-evaluate
                // visibility after each clip so long histories cannot block a manual request.
                while (isActive && !closed) {
                    val (next, item) = entries.asSequence().filter { it.value.pending != null }
                        .minByOrNull { it.value.priority() } ?: break
                    val action = checkNotNull(item.pending)
                    item.pending = null
                    launch(start = CoroutineStart.UNDISPATCHED) { process(next, item, action) }.join()
                }
            } finally {
                working = false
            }
        }
    }

    private suspend fun process(key: VoiceTranscriptKey, entry: Entry, request: Request) {
        val taskId = checkNotNull(currentCoroutineContext()[Job])
        entry.job = taskId
        fun current() = taskId.isActive && !closed && entries[key] === entry && entry.job === taskId &&
            (!entry.manual || entry.viewers > 0) && eligible(key, !entry.manual)
        try {
            if (!current()) return
            val automatic = request == Request.INCOMING || request == Request.HISTORY
            val cached = unavailable?.takeIf { automatic && nowMs() < retryAt }
            if (cached != null) {
                states[key] = VoiceTranscript.Model(cached)
                return
            }
            val download = request == Request.DOWNLOAD
            states[key] = VoiceTranscript.Model(if (download) VoiceModel.DOWNLOADING else VoiceModel.CHECKING)
            val status = model(download)
            if (!current()) return
            val blocked = unavailable != null
            unavailable = status.takeUnless { it == VoiceModel.READY }
            if (status != VoiceModel.READY) {
                // Local providers may install a model from another screen or finish downloading
                // after a timeout. Recheck on demand, never poll or download without consent.
                retryAt = nowMs() + when (status) {
                    VoiceModel.FAILED, VoiceModel.PENDING -> 15_000L
                    else -> 90_000L
                }
                states[key] = VoiceTranscript.Model(status)
                return
            }
            retryAt = 0L
            states[key] = VoiceTranscript.Reading()
            if (blocked || !automatic) resumeWaiting(key)
            val result = withTimeoutOrNull(300_000L) {
                read(key) { partial ->
                    if (current()) states[key] = VoiceTranscript.Reading(partial)
                }
            }
            if (current()) states[key] = result?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { VoiceTranscript.Complete(it) } ?: VoiceTranscript.Failed
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (current()) states[key] = VoiceTranscript.Failed
        } finally {
            if (entry.job === taskId) {
                if (!current()) states.remove(key)
                entry.job = null
            }
        }
    }

    private fun resumeWaiting(except: VoiceTranscriptKey) {
        entries.forEach { (key, entry) ->
            if (key == except || entry.job != null || states[key] !is VoiceTranscript.Model) return@forEach
            if (entry.automatic && !entry.hidden && eligible(key, true)) {
                enqueue(key, entry, Request.HISTORY)
            } else {
                // Off-screen rows must not show an obsolete install prompt when they return.
                states.remove(key)
            }
        }
    }

    internal companion object {
        const val Capacity = 256
    }
}
