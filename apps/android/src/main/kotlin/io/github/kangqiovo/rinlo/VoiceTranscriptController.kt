package io.github.kangqiovo.rinlo

import androidx.compose.runtime.mutableStateMapOf
import io.github.kangqiovo.rinlo.ui.ChatVoiceTranscripts
import io.github.kangqiovo.rinlo.ui.VoiceModel
import io.github.kangqiovo.rinlo.ui.VoiceTranscript
import io.github.kangqiovo.rinlo.ui.VoiceTranscriptKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Main-thread, account-scoped. Plaintext lives only as long as this timeline. */
internal class VoiceTranscriptController(
    private val scope: CoroutineScope,
    private val eligible: (VoiceTranscriptKey, automatic: Boolean) -> Boolean,
    private val model: suspend (download: Boolean) -> VoiceModel,
    private val read: suspend (VoiceTranscriptKey, progress: suspend (String) -> Unit) -> String?,
) : ChatVoiceTranscripts {
    private class Entry {
        var viewers = 0
        var automatic = false
        var hidden = false
        var job: Job? = null
    }

    private val entries = mutableMapOf<VoiceTranscriptKey, Entry>()
    private val states = mutableStateMapOf<VoiceTranscriptKey, VoiceTranscript>()
    private val serial = Mutex()
    private var unavailable: VoiceModel? = null
    private var closed = false

    override fun get(key: VoiceTranscriptKey): VoiceTranscript? = states[key]

    override fun show(key: VoiceTranscriptKey, automatic: Boolean): () -> Unit {
        if (closed || !eligible(key, false)) return {}
        val entry = entries.getOrPut(key) { Entry() }
        entry.viewers++
        entry.automatic = automatic && eligible(key, true)
        if (entry.automatic && !entry.hidden && states[key] == null) {
            enqueue(key, entry, automatic = true, download = false)
        }
        return {
            if (entries[key] === entry && --entry.viewers == 0) {
                cancel(key, entry)
                if (!entry.hidden && states[key] == null) entries.remove(key)
            }
        }
    }

    override fun request(key: VoiceTranscriptKey, download: Boolean) {
        val entry = entries[key] ?: return
        if (entry.viewers == 0 || entry.job != null || !eligible(key, false)) return
        if (download && states[key] != VoiceTranscript.Model(VoiceModel.DOWNLOADABLE)) return
        entry.hidden = false
        enqueue(key, entry, automatic = false, download)
    }

    override fun hide(key: VoiceTranscriptKey) {
        val entry = entries[key] ?: return
        entry.hidden = true
        cancel(key, entry)
        states.remove(key)
    }

    /** Called on room changes, redactions and membership changes, even before Compose disposes. */
    fun prune() {
        entries.keys.filterNot { eligible(it, false) }.forEach { key ->
            entries.remove(key)?.let { cancel(key, it) }
            states.remove(key)
        }
        if (entries.isEmpty()) unavailable = null
    }

    fun close() {
        closed = true
        entries.values.forEach { it.job?.cancel() }
        entries.clear()
        states.clear()
    }

    private fun cancel(key: VoiceTranscriptKey, entry: Entry) {
        val running = entry.job ?: return
        entry.job = null
        running.cancel()
        states.remove(key)
    }

    private fun enqueue(key: VoiceTranscriptKey, entry: Entry, automatic: Boolean, download: Boolean) {
        states[key] = VoiceTranscript.Queued
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val taskId = checkNotNull(coroutineContext[Job])
            fun current() = taskId.isActive && !closed && entries[key] === entry && entry.job === taskId &&
                entry.viewers > 0 && eligible(key, automatic)
            try {
                serial.withLock {
                    if (!current()) return@withLock
                    val status = unavailable?.takeIf { automatic } ?: run {
                        states[key] = VoiceTranscript.Model(if (download) VoiceModel.DOWNLOADING else VoiceModel.CHECKING)
                        model(download)
                    }
                    if (!current()) return@withLock
                    unavailable = status.takeUnless { it == VoiceModel.READY }
                    if (status != VoiceModel.READY) {
                        states[key] = VoiceTranscript.Model(status)
                        return@withLock
                    }
                    states[key] = VoiceTranscript.Reading()
                    // A user-initiated model download can unblock other visible incoming clips.
                    if (!automatic) resumeWaiting(key)
                    val result = withTimeoutOrNull(300_000L) {
                        read(key) { partial ->
                            if (current()) states[key] = VoiceTranscript.Reading(partial)
                        }
                    }
                    if (current()) states[key] = result?.trim()?.takeIf { it.isNotEmpty() }
                        ?.let { VoiceTranscript.Complete(it) } ?: VoiceTranscript.Failed
                }
            } catch (_: Exception) {
                ensureActive()
                if (current()) states[key] = VoiceTranscript.Failed
            } finally {
                if (entry.job === taskId) {
                    if (!current()) states.remove(key)
                    entry.job = null
                }
            }
        }
        entry.job = task
        task.start()
    }

    private fun resumeWaiting(except: VoiceTranscriptKey) {
        entries.forEach { (key, entry) ->
            if (key == except || entry.job != null || states[key] !is VoiceTranscript.Model) return@forEach
            if (entry.automatic && entry.viewers > 0 && !entry.hidden && eligible(key, true)) {
                enqueue(key, entry, automatic = true, download = false)
            } else {
                // Off-screen rows must not show an obsolete install prompt when they return.
                states.remove(key)
            }
        }
    }
}
