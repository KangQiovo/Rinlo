package io.github.kangqiovo.rinlo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import io.github.kangqiovo.rinlo.ui.VoiceRelease
import io.github.kangqiovo.rinlo.ui.VoiceModel
import io.github.kangqiovo.rinlo.ui.ChatVoiceIssue
import io.github.kangqiovo.rinlo.ui.ChatVoiceMode
import io.github.kangqiovo.rinlo.ui.ChatVoicePhase
import io.github.kangqiovo.rinlo.ui.ChatVoicePlayback
import io.github.kangqiovo.rinlo.ui.ChatVoiceUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Retained by the login ViewModel. All owner transitions and gestures are handled on Main. */
internal class ChatVoiceController(
    context: Context,
    private val scope: CoroutineScope,
    private val canUseRoom: (LoginSessionOwner, String) -> Boolean,
    private val sendVoice: suspend (LoginSessionOwner, String, ChatVoiceClip) -> Boolean,
) {
    private val app = context.applicationContext
    private val recorder = ChatVoiceRecorder(app, scope)
    private val recognizer = ChatVoiceTranscriber(app)
    private val mutableState = MutableStateFlow<ChatVoiceUiState?>(null)
    val state = mutableState.asStateFlow()
    private val player = ChatVoicePrivatePlayer(app) { playback ->
        val current = target
        if (current != null) update(current) { it.copy(playback = playback) }
    }
    private var target: Target? = null
    private var foreground = false

    init {
        scope.launch {
            recorder.state.collect { recording ->
                val current = target ?: return@collect
                if (current.mode == null) return@collect
                when (recording) {
                    ChatVoiceRecordingState.Idle -> Unit
                    ChatVoiceRecordingState.Preparing -> update(current) { it.copy(phase = ChatVoicePhase.STARTING) }
                    is ChatVoiceRecordingState.Recording -> update(current) {
                        it.copy(phase = ChatVoicePhase.RECORDING, elapsedMs = recording.elapsedMs, waveform = recording.waveform)
                    }
                    ChatVoiceRecordingState.Finishing -> update(current) { it.copy(phase = ChatVoicePhase.FINISHING) }
                }
            }
        }
    }

    fun open(owner: LoginSessionOwner, roomId: String): Boolean {
        if (target?.sending?.isActive == true || !canUseRoom(owner, roomId)) return false
        close()
        val current = Target(owner, roomId)
        target = current
        mutableState.value = ChatVoiceUiState(roomId, hasPermission())
        checkModel(current, false)
        return true
    }

    private fun checkModel(current: Target, download: Boolean) {
        if (current.probe?.isActive == true) return
        current.model = if (download) VoiceModel.DOWNLOADING else VoiceModel.CHECKING
        update(current) { it.copy(model = current.model) }
        current.probe = scope.launch {
            val model = recognizer.model(download)
            if (!allowed(current)) return@launch
            // A probe finishing mid-gesture must not turn a cancellation into a transcription.
            current.model = model
            if (current.mode == null) update(current) { it.copy(model = model) }
        }
    }

    fun prepareModel(download: Boolean) {
        val current = target?.takeIf(::allowed) ?: return
        if (!foreground || mutableState.value?.phase != ChatVoicePhase.REVIEW || current.clip == null) return
        if (download && current.model != VoiceModel.DOWNLOADABLE) return
        checkModel(current, download)
    }

    fun transcribeDraft() {
        val current = target?.takeIf(::allowed) ?: return
        val clip = current.clip ?: return
        if (!foreground || mutableState.value?.phase != ChatVoicePhase.REVIEW || current.model != VoiceModel.READY) return
        transcribe(current, clip)
    }

    fun stopTranscribing() {
        val current = target?.takeIf(::allowed) ?: return
        if (mutableState.value?.phase != ChatVoicePhase.TRANSCRIBING || current.clip == null) return
        current.transcribing?.cancel()
        update(current) { it.copy(phase = ChatVoicePhase.REVIEW, transcript = null, issue = null) }
    }

    fun setForeground(active: Boolean) {
        foreground = active
        if (active) refreshPermission() else {
            player.stop()
            if (target?.mode != null) recorder.cancel()
        }
        // The recorder rechecks this retained flag before starting and throughout recording.
    }

    fun refreshPermission(requestWasDenied: Boolean = false) {
        val current = target ?: return
        update(current) {
            val granted = hasPermission()
            val issue = when {
                granted && it.issue == ChatVoiceIssue.PERMISSION -> null
                !granted && requestWasDenied -> ChatVoiceIssue.PERMISSION
                else -> it.issue
            }
            it.copy(microphoneGranted = granted, issue = issue)
        }
    }

    fun beginHold(): Boolean = begin(ChatVoiceMode.HOLD)

    fun endHold(release: VoiceRelease) {
        val current = target?.takeIf { it.mode == ChatVoiceMode.HOLD } ?: return
        current.release = release
        if (release == VoiceRelease.CANCEL || !foreground) recorder.cancel() else recorder.stop()
    }

    fun beginTap() { begin(ChatVoiceMode.TAP) }

    fun endTap() {
        if (target?.mode == ChatVoiceMode.TAP) recorder.stop()
    }

    fun cancelRecording() { recorder.cancel() }

    fun interruptForCall() {
        player.stop()
        if (target?.mode != null) recorder.cancel()
    }

    private fun begin(mode: ChatVoiceMode): Boolean {
        val current = target?.takeIf(::allowed) ?: return false
        if (!foreground || mutableState.value?.phase != ChatVoicePhase.READY || current.mode != null) return false
        current.release = VoiceRelease.CANCEL
        current.mode = mode
        val result = recorder.start({ foreground && allowed(current) }) { finish(current, mode, it) }
        val issue = when (result) {
            ChatVoiceStart.Started -> null
            ChatVoiceStart.PermissionDenied -> ChatVoiceIssue.PERMISSION
            ChatVoiceStart.Unavailable -> ChatVoiceIssue.UNAVAILABLE
            ChatVoiceStart.Busy -> ChatVoiceIssue.BUSY
        }
        if (issue != null) current.mode = null
        update(current) {
            it.copy(microphoneGranted = hasPermission(), issue = issue, elapsedMs = 0,
                phase = if (issue == null) ChatVoicePhase.STARTING else ChatVoicePhase.READY, mode = current.mode)
        }
        return issue == null
    }

    private fun finish(current: Target, mode: ChatVoiceMode, result: ChatVoiceRecordingResult) {
        if (!allowed(current) || current.mode != mode) {
            (result as? ChatVoiceRecordingResult.Recorded)?.clip?.close()
            return
        }
        current.mode = null
        if (result is ChatVoiceRecordingResult.Recorded) {
            current.clip = result.clip
            update(current) { it.copy(phase = ChatVoicePhase.REVIEW, mode = null, model = current.model, elapsedMs = result.clip.durationMs,
                reachedLimit = result.reachedLimit, issue = null) }
            if (mode == ChatVoiceMode.HOLD && !result.reachedLimit && foreground) {
                when (current.release) {
                    VoiceRelease.SEND -> send()
                    VoiceRelease.TRANSCRIBE -> transcribe(current, result.clip)
                    VoiceRelease.CANCEL -> discard()
                }
            }
        } else {
            val issue = when (result) {
                ChatVoiceRecordingResult.TooShort -> ChatVoiceIssue.TOO_SHORT
                ChatVoiceRecordingResult.Interrupted -> ChatVoiceIssue.INTERRUPTED
                ChatVoiceRecordingResult.Failed -> ChatVoiceIssue.RECORD_FAILED
                else -> null
            }
            reset(current, issue)
        }
    }

    private fun reset(current: Target, issue: ChatVoiceIssue? = null) {
        update(current) { ChatVoiceUiState(current.roomId, hasPermission(), issue = issue, model = current.model) }
    }

    private fun transcribe(current: Target, clip: ChatVoiceClip) {
        if (current.transcribing?.isActive == true) return
        player.stop()
        update(current) { it.copy(phase = ChatVoicePhase.TRANSCRIBING, issue = null, transcript = null) }
        current.transcribing = scope.launch {
            val text = recognizer.transcribe(clip.file)
            if (!allowed(current) || current.clip !== clip ||
                mutableState.value?.phase != ChatVoicePhase.TRANSCRIBING) return@launch
            // The UI explicitly inserts the text in this account's current room. Never auto-send on recognition.
            update(current) { it.copy(phase = ChatVoicePhase.REVIEW, transcript = text,
                issue = if (text.isNullOrBlank()) ChatVoiceIssue.TRANSCRIPTION_FAILED else null) }
            if (text.isNullOrBlank()) checkModel(current, false)
        }
    }

    fun togglePlayback() {
        val current = target?.takeIf(::allowed) ?: return
        val clip = current.clip ?: return
        if (!foreground || mutableState.value?.phase != ChatVoicePhase.REVIEW) return
        player.toggle(clip.file) { foreground && allowed(current) && current.clip === clip }
    }

    fun discard() {
        val current = target ?: return
        if (current.sending?.isActive == true) return
        player.stop()
        current.clip?.close()
        current.clip = null
        reset(current)
    }

    fun send() {
        val current = target?.takeIf(::allowed) ?: return
        val clip = current.clip ?: return
        if (!foreground || current.sending?.isActive == true || mutableState.value?.phase != ChatVoicePhase.REVIEW) return
        player.stop()
        update(current) { it.copy(phase = ChatVoicePhase.SENDING, issue = null) }
        current.sending = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var sent = false
            try {
                sent = allowed(current) && sendVoice(current.owner, current.roomId, clip)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the clip available for an explicit retry in the original room.
            } finally {
                if (sent || !allowed(current)) {
                    clip.close()
                    current.clip = null
                }
                if (target === current) {
                    current.sending = null
                    if (!allowed(current)) close()
                    else if (sent) reset(current)
                    else update(current) { it.copy(phase = ChatVoicePhase.REVIEW, issue = ChatVoiceIssue.SEND_FAILED) }
                }
            }
        }
    }

    fun close() {
        val current = target ?: return
        target = null
        current.probe?.cancel()
        current.transcribing?.cancel()
        recorder.cancel()
        player.stop()
        val pending = current.sending
        if (pending?.isActive == true) pending.cancel() else current.clip?.close()
        mutableState.value = null
    }

    fun dispose() {
        close()
        recorder.close()
        player.stop()
    }

    private fun allowed(value: Target): Boolean = target === value && canUseRoom(value.owner, value.roomId)

    private fun hasPermission(): Boolean = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private inline fun update(value: Target, transform: (ChatVoiceUiState) -> ChatVoiceUiState) {
        val current = mutableState.value ?: return
        if (target === value) mutableState.value = transform(current)
    }

    private class Target(val owner: LoginSessionOwner, val roomId: String) {
        var mode: ChatVoiceMode? = null
        var clip: ChatVoiceClip? = null
        var sending: Job? = null
        var model = VoiceModel.CHECKING
        var probe: Job? = null
        var transcribing: Job? = null
        var release = VoiceRelease.CANCEL
    }
}
