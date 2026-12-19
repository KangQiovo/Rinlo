package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

enum class ChatVoicePhase { READY, STARTING, RECORDING, FINISHING, TRANSCRIBING, REVIEW, SENDING }
enum class VoiceRelease { SEND, CANCEL, TRANSCRIBE }
enum class ChatVoiceMode { HOLD, TAP }
enum class ChatVoiceIssue { PERMISSION, UNAVAILABLE, BUSY, TOO_SHORT, INTERRUPTED, RECORD_FAILED, SEND_FAILED, TRANSCRIPTION_FAILED }
enum class ChatVoicePlayback { IDLE, LOADING, PLAYING, PAUSED, FAILED }
enum class VoiceModel { CHECKING, DOWNLOADABLE, DOWNLOADING, PENDING, READY, UNAVAILABLE, FAILED }

data class ChatVoiceUiState(
    val roomId: String,
    val microphoneGranted: Boolean,
    val phase: ChatVoicePhase = ChatVoicePhase.READY,
    val mode: ChatVoiceMode? = null,
    val elapsedMs: Long = 0,
    val playback: ChatVoicePlayback = ChatVoicePlayback.IDLE,
    val reachedLimit: Boolean = false,
    val issue: ChatVoiceIssue? = null,
    val waveform: List<Float> = emptyList(),
    val model: VoiceModel = VoiceModel.CHECKING,
    val transcript: String? = null,
) {
    val canTranscribe: Boolean get() = model == VoiceModel.READY
}

class ChatVoiceActions(
    val requestPermission: () -> Unit,
    val openMicrophoneSettings: (() -> Unit)?,
    val beginHold: () -> Boolean,
    val endHold: (release: VoiceRelease) -> Unit,
    val beginTap: () -> Unit,
    val endTap: () -> Unit,
    val cancelRecording: () -> Unit,
    val togglePlayback: () -> Unit,
    val discard: () -> Unit,
    val send: () -> Unit,
    val prepareModel: ((Boolean) -> Unit)? = null,
    val transcribe: (() -> Unit)? = null,
    val stopTranscribing: (() -> Unit)? = null,
)

@Composable
internal fun ChatVoiceControls(
    state: ChatVoiceUiState,
    actions: ChatVoiceActions,
    onKeyboard: () -> Unit,
    onReleaseChange: (VoiceRelease) -> Unit,
    toggleButton: @Composable (Boolean) -> Unit,
) {
    val colors = LocalRinloColors.current
    val tap = state.mode == ChatVoiceMode.TAP
    val review = state.phase == ChatVoicePhase.REVIEW || state.phase == ChatVoicePhase.SENDING
    val converting = state.phase == ChatVoicePhase.TRANSCRIBING
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (tap || review || converting) {
            RecordingControls(state, actions, review, converting)
        } else {
            VoiceInputBar(state, actions, onKeyboard, onReleaseChange, toggleButton)
            if (!state.microphoneGranted) actions.openMicrophoneSettings?.let {
                ComposerAction(stringResource(Res.string.chat_voice_microphone_settings), it, Modifier.fillMaxWidth())
            }
        }
        if (state.reachedLimit) AppText(stringResource(Res.string.chat_voice_limit), color = colors.muted)
        state.issue?.let { issue ->
            val label = when (issue) {
                ChatVoiceIssue.PERMISSION -> Res.string.chat_voice_permission_denied
                ChatVoiceIssue.UNAVAILABLE -> Res.string.chat_voice_unavailable
                ChatVoiceIssue.BUSY -> Res.string.chat_voice_busy
                ChatVoiceIssue.TOO_SHORT -> Res.string.chat_voice_too_short
                ChatVoiceIssue.INTERRUPTED -> Res.string.chat_voice_interrupted
                ChatVoiceIssue.RECORD_FAILED -> Res.string.chat_voice_record_failed
                ChatVoiceIssue.SEND_FAILED -> Res.string.chat_voice_send_failed
                ChatVoiceIssue.TRANSCRIPTION_FAILED -> Res.string.chat_voice_transcription_failed
            }
            AppText(stringResource(label), color = colors.error, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
        }
    }
}

@Composable
private fun RecordingControls(
    state: ChatVoiceUiState, actions: ChatVoiceActions, review: Boolean, converting: Boolean,
) {
    val colors = LocalRinloColors.current
    val available = state.phase == ChatVoicePhase.REVIEW
    val playing = state.playback == ChatVoicePlayback.PLAYING || state.playback == ChatVoicePlayback.LOADING
    val play = stringResource(if (playing) Res.string.voice_review_stop else Res.string.voice_review_play)
    val convert = stringResource(Res.string.chat_voice_transcribe)
    var modelOptions by remember(state.roomId, available) { mutableStateOf(false) }
    // Reserve the waveform and action slots from recorder start through playback.
    // Updating recorder/model/player state must never insert a transient row.
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        ComposerPanel(
            modifier = Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(24.dp))
                .combinedClickable(
                    enabled = available, role = Role.Button, onClickLabel = play,
                    onLongClickLabel = convert,
                    onLongClick = {
                        if (state.canTranscribe) actions.transcribe?.invoke() else modelOptions = true
                    },
                    onClick = actions.togglePlayback,
                ),
        ) {
            when {
                converting -> AppText(stringResource(Res.string.chat_voice_transcribing), style = RinloType.detail)
                state.phase == ChatVoicePhase.STARTING || state.phase == ChatVoicePhase.FINISHING ||
                    state.phase == ChatVoicePhase.SENDING || state.playback == ChatVoicePlayback.LOADING ->
                    AppProgress(Modifier.widthIn(max = 60.dp))
                else -> VoiceWaveform(state.waveform, colors.primary)
            }
        }
        AppText(formatVoiceDuration(state.elapsedMs), color = colors.primary, style = RinloType.detail)
    }
    val gap = 8.dp
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
        when {
            review -> {
                ComposerAction(play, actions.togglePlayback, Modifier.weight(1f), enabled = available)
                ComposerAction(stringResource(Res.string.voice_review_discard), actions.discard, Modifier.weight(1f),
                    enabled = available, destructive = true)
                ComposerAction(stringResource(Res.string.chat_send), actions.send, Modifier.weight(1f),
                    enabled = available, primary = true)
            }
            converting -> actions.stopTranscribing?.let {
                ComposerAction(stringResource(Res.string.voice_stop_recognition), it, Modifier.fillMaxWidth())
            }
            else -> {
                val enabled = state.phase != ChatVoicePhase.FINISHING
                ComposerAction(stringResource(Res.string.chat_voice_cancel), actions.cancelRecording,
                    Modifier.weight(1f), enabled = enabled, destructive = true)
                ComposerAction(stringResource(Res.string.chat_voice_stop), actions.endTap, Modifier.weight(1f),
                    enabled = enabled, primary = true)
            }
        }
    }
    if (available && state.playback == ChatVoicePlayback.FAILED) {
        AppText(stringResource(Res.string.chat_voice_play_failed), color = colors.error)
    }
    if (modelOptions) RinloDialog(show = true, title = convert, onDismiss = { modelOptions = false },
        translucentGlass = true) {
        if (state.canTranscribe) {
            RinloDialogAction(convert, { modelOptions = false; actions.transcribe?.invoke() },
                modifier = Modifier.fillMaxWidth(), primary = true)
        } else actions.prepareModel?.let { VoiceModelControls(state.roomId, state.model, it) }
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { modelOptions = false },
            modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun VoiceInputBar(
    state: ChatVoiceUiState,
    actions: ChatVoiceActions,
    onKeyboard: () -> Unit,
    onReleaseChange: (VoiceRelease) -> Unit,
    toggleButton: @Composable (Boolean) -> Unit,
) {
    val ready = state.phase == ChatVoicePhase.READY
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = ComposerButtonGap
        val scale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
        val controlsWidth = (ComposerButtonSize + gap) * (if (state.microphoneGranted) 3 else 2)
        val labelWidth = if (state.microphoneGranted) 104.dp else 170.dp
        // Keep the hold target in the same slot from first down through release.
        val stacked = maxWidth < controlsWidth + labelWidth * scale && maxHeight >= 120.dp
        val center: @Composable (Modifier) -> Unit = { modifier ->
            if (state.microphoneGranted) {
                VoiceHoldControl(state, actions, modifier, onReleaseChange)
            } else {
                ComposerAction(stringResource(Res.string.chat_voice_allow_microphone), actions.requestPermission,
                    modifier = modifier, enabled = ready, primary = true)
            }
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (stacked) center(Modifier.fillMaxWidth())
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ComposerIconButton(ComposerSymbol.Keyboard, stringResource(Res.string.chat_voice_keyboard), ready, onKeyboard)
                if (stacked) Spacer(Modifier.weight(1f)) else center(Modifier.weight(1f))
                if (state.microphoneGranted) {
                    ComposerIconButton(ComposerSymbol.Microphone, stringResource(Res.string.chat_voice_tap_start),
                        ready, actions.beginTap)
                }
                toggleButton(ready)
            }
        }
    }
}

@Composable
private fun VoiceHoldControl(
    state: ChatVoiceUiState,
    actions: ChatVoiceActions,
    modifier: Modifier,
    onReleaseChange: (VoiceRelease) -> Unit,
) {
    val colors = LocalRinloColors.current
    val enabled by rememberUpdatedState(state.phase == ChatVoicePhase.READY)
    val transcriptionAvailable by rememberUpdatedState(state.canTranscribe)
    val begin by rememberUpdatedState(actions.beginHold)
    val end by rememberUpdatedState(actions.endHold)
    val changeRelease by rememberUpdatedState(onReleaseChange)
    val holding = state.mode == ChatVoiceMode.HOLD
    val tapLabel = stringResource(Res.string.chat_voice_tap_start)
    ComposerPanel(
        modifier = modifier.heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick(tapLabel) { if (enabled) { actions.beginTap(); true } else false }
            }
            .pointerInput(state.roomId) {
                val threshold = 60.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (!enabled || !begin()) return@awaitEachGesture
                    val canTranscribe = transcriptionAvailable
                    down.consume()
                    var released = false
                    changeRelease(VoiceRelease.SEND)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val active = event.changes.singleOrNull() ?: break
                            if (active.id != down.id || active.isConsumed) break
                            val release = when {
                                active.position.y > down.position.y + threshold -> VoiceRelease.CANCEL
                                active.position.y > down.position.y - threshold -> VoiceRelease.SEND
                                canTranscribe && active.position.x > size.width / 2f -> VoiceRelease.TRANSCRIBE
                                else -> VoiceRelease.CANCEL
                            }
                            changeRelease(release)
                            active.consume()
                            if (!active.pressed) {
                                released = true
                                end(release)
                                break
                            }
                        }
                    } finally {
                        if (!released) end(VoiceRelease.CANCEL)
                    }
                }
            },
        tint = if (holding) colors.primaryContainer.copy(alpha = 0.88f) else Color.Unspecified,
    ) {
        AppText(
            if (holding) formatVoiceDuration(state.elapsedMs) else stringResource(Res.string.chat_voice_hold),
            modifier = Modifier.padding(4.dp),
            style = RinloType.section.copy(textAlign = TextAlign.Center),
            color = if (holding) colors.onPrimaryContainer else colors.content,
        )
    }
}

@Composable
private fun VoiceWaveform(samples: List<Float>, tint: Color) {
    Canvas(Modifier.width(128.dp).height(34.dp)) {
        val step = size.width / 24f
        repeat(24) { index ->
            val amplitude = samples.getOrNull(index + samples.size - 24) ?: 0f
            val radius = size.height * (0.045f + 0.42f * amplitude.coerceIn(0f, 1f))
            val x = (index + 0.5f) * step
            drawLine(tint, Offset(x, center.y - radius), Offset(x, center.y + radius),
                strokeWidth = step * 0.56f, cap = StrokeCap.Round)
        }
    }
}

@Composable
internal fun VoiceRecordingOverlay(state: ChatVoiceUiState, release: VoiceRelease) {
    val colors = LocalRinloColors.current
    val cancel = release == VoiceRelease.CANCEL
    val bubble = if (cancel) colors.errorContainer else colors.primaryContainer
    val foreground = if (cancel) colors.onErrorContainer else colors.onPrimaryContainer
    // Remain a sibling of the pressed control so the original pointer stream is not cancelled.
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.63f))
        .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() } }) {
        val compact = maxHeight < 300.dp
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 28.dp)) {
            Box(contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.size(18.dp).rotate(45f).background(bubble, RoundedCornerShape(3.dp)))
                ComposerPanel(Modifier.padding(bottom = 7.dp), tint = bubble.copy(alpha = 0.94f)) {
                    Box(Modifier.padding(horizontal = 24.dp, vertical = if (compact) 5.dp else 18.dp)) {
                        VoiceWaveform(state.waveform, foreground)
                    }
                }
            }
            Row(Modifier.widthIn(max = 500.dp).fillMaxWidth().padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val actions = if (state.canTranscribe) listOf(VoiceRelease.CANCEL, VoiceRelease.TRANSCRIBE)
                    else listOf(VoiceRelease.CANCEL)
                actions.forEach { action ->
                    val selected = release == action
                    ComposerPanel(Modifier.weight(1f),
                        tint = if (selected) bubble.copy(alpha = 0.94f) else Color.White.copy(alpha = 0.16f)) {
                        AppText(stringResource(if (action == VoiceRelease.CANCEL) Res.string.chat_voice_cancel_slide
                            else Res.string.chat_voice_transcribe), color = if (selected) foreground else Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = if (compact) 8.dp else 16.dp),
                            style = RinloType.body.copy(textAlign = TextAlign.Center))
                    }
                }
            }
            val surface = if (cancel) bubble else colors.panel
            Box(Modifier.fillMaxWidth().drawBehind {
                val rise = size.height * 0.3f
                drawPath(Path().apply {
                    moveTo(0f, rise)
                    quadraticTo(size.width / 2f, -rise, size.width, rise)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }, surface)
            }.padding(horizontal = 16.dp, vertical = if (compact) 14.dp else 32.dp),
                contentAlignment = Alignment.Center) {
                AppText(stringResource(when (release) {
                    VoiceRelease.CANCEL -> Res.string.chat_voice_release_cancel
                    VoiceRelease.TRANSCRIBE -> Res.string.chat_voice_transcribe_release
                    VoiceRelease.SEND -> Res.string.chat_voice_send_release
                }) + "  " + formatVoiceDuration(state.elapsedMs),
                    style = RinloType.section.copy(textAlign = TextAlign.Center),
                    color = if (cancel) foreground else colors.content)
            }
        }
    }
}

@Composable
fun RinloVoicePlaybackControls(state: ChatVoicePlayback, enabled: Boolean, onToggle: () -> Unit) {
    val label = when (state) {
        ChatVoicePlayback.IDLE, ChatVoicePlayback.PAUSED, ChatVoicePlayback.FAILED -> Res.string.chat_voice_play
        ChatVoicePlayback.LOADING, ChatVoicePlayback.PLAYING -> Res.string.chat_voice_stop_playback
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AppButton(stringResource(label), onToggle, enabled = enabled, primary = false)
        if (state == ChatVoicePlayback.LOADING) AppProgress(Modifier.fillMaxWidth())
        if (state == ChatVoicePlayback.FAILED) AppText(
            stringResource(Res.string.chat_voice_play_failed), color = LocalRinloColors.current.error,
        )
    }
}

private fun formatVoiceDuration(durationMs: Long): String {
    val seconds = durationMs.coerceAtLeast(0) / 1_000
    return "${(seconds / 60).toString().padStart(2, '0')}:${(seconds % 60).toString().padStart(2, '0')}"
}
