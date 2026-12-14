package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

data class VoiceTranscriptKey(val roomId: String, val eventId: String) {
    override fun toString() = "VoiceTranscriptKey(redacted)"
}

sealed interface VoiceTranscript {
    data object Queued : VoiceTranscript
    data class Model(val value: VoiceModel) : VoiceTranscript
    data class Reading(val partial: String = "") : VoiceTranscript {
        override fun toString() = "Reading(redacted)"
    }
    data class Complete(val text: String) : VoiceTranscript {
        override fun toString() = "Complete(redacted)"
    }
    data object Failed : VoiceTranscript
}

/** Only an active, joined conversation may bind to its account's in-memory results. */
interface ChatVoiceTranscripts {
    operator fun get(key: VoiceTranscriptKey): VoiceTranscript?
    fun show(key: VoiceTranscriptKey, automatic: Boolean): () -> Unit
    fun request(key: VoiceTranscriptKey, download: Boolean = false)
    fun hide(key: VoiceTranscriptKey)
}

@Composable
internal fun VoiceTranscriptActions(
    transcripts: ChatVoiceTranscripts,
    key: VoiceTranscriptKey,
    copy: (String) -> Unit,
    close: () -> Unit,
) {
    val result = transcripts[key]
    if (result == null || result is VoiceTranscript.Failed || result is VoiceTranscript.Model &&
        result.value != VoiceModel.CHECKING && result.value != VoiceModel.DOWNLOADING
    ) {
        RinloDialogAction(stringResource(Res.string.chat_voice_transcribe), {
            transcripts.request(key)
            close()
        }, modifier = Modifier.fillMaxWidth())
    }
    if (result is VoiceTranscript.Complete) {
        RinloDialogAction(stringResource(Res.string.voice_transcript_copy), {
            if (transcripts[key] === result) copy(result.text)
            close()
        }, modifier = Modifier.fillMaxWidth())
    }
    if (result != null) {
        val stop = result is VoiceTranscript.Reading || result == VoiceTranscript.Queued ||
            result is VoiceTranscript.Model && result.value in listOf(VoiceModel.CHECKING, VoiceModel.DOWNLOADING)
        RinloDialogAction(stringResource(if (stop) Res.string.voice_stop_recognition else Res.string.voice_transcript_hide), {
            transcripts.hide(key)
            close()
        }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun VoiceTranscriptRow(
    transcripts: ChatVoiceTranscripts,
    key: VoiceTranscriptKey,
    incoming: Boolean,
    onMessageActions: () -> Unit,
    modifier: Modifier,
) {
    val automatic = incoming && LocalRinloAppearance.current.chat.autoTranscribe
    DisposableEffect(transcripts, key, automatic) {
        val release = transcripts.show(key, automatic)
        onDispose { release() }
    }
    val result = transcripts[key] ?: return
    Column(modifier) {
        when (result) {
            is VoiceTranscript.Model -> VoiceModelControls(
                key.eventId, result.value, { transcripts.request(key, download = it) }, received = true,
            )
            VoiceTranscript.Failed -> AppButton(
                stringResource(Res.string.voice_transcript_retry), { transcripts.request(key) },
                primary = false, compact = true,
            )
            else -> {
                val text = when (result) {
                    is VoiceTranscript.Complete -> result.text
                    is VoiceTranscript.Reading -> result.partial
                    else -> ""
                }
                if (text.isNotEmpty()) {
                    val transcript = if (result is VoiceTranscript.Complete) linkedChatText(text)
                        else androidx.compose.ui.text.AnnotatedString(text)
                    AppText(transcript, modifier = Modifier.messageTextActions(
                        transcript, stringResource(Res.string.chat_message_actions), onMessageActions,
                    ).padding(horizontal = 8.dp, vertical = 3.dp), style = LocalRinloAppearance.current.chat.textSize.message)
                }
                if (result !is VoiceTranscript.Complete) {
                    AppText(
                        stringResource(if (result == VoiceTranscript.Queued) Res.string.voice_transcript_queued
                            else Res.string.chat_voice_transcribing),
                        modifier = Modifier.padding(horizontal = 8.dp), style = RinloType.caption,
                        color = LocalRinloColors.current.muted,
                    )
                }
            }
        }
    }
}
