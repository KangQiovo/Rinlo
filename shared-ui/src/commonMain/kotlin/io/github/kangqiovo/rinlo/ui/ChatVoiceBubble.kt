package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ChatFileDetails.bubbleLabel(): String = when {
    isEmojiMessage -> stringResource(Res.string.chat_emoji_preview)
    isRinloVoiceClip -> stringResource(Res.string.chat_voice_title)
    else -> name
}

@Composable
internal fun ChatVoiceBubble(
    own: Boolean,
    playback: ChatVoicePlayback = ChatVoicePlayback.IDLE,
    onPlay: (() -> Unit)? = null,
    onMessageActions: (() -> Unit)? = null,
) {
    val colors = LocalRinloColors.current
    val actions = stringResource(Res.string.chat_message_actions)
    val toggle = onPlay ?: onMessageActions
    val gesture = if (toggle == null) Modifier else Modifier.combinedClickable(
        role = Role.Button,
        onClickLabel = if (onPlay == null) actions else stringResource(when (playback) {
            ChatVoicePlayback.IDLE -> Res.string.chat_voice_play
            ChatVoicePlayback.FAILED -> Res.string.chat_voice_inline_retry
            ChatVoicePlayback.LOADING -> Res.string.chat_voice_stop_playback
            ChatVoicePlayback.PLAYING -> Res.string.chat_voice_inline_pause
            ChatVoicePlayback.PAUSED -> Res.string.chat_voice_inline_resume
        }),
        onClick = toggle,
        onLongClickLabel = actions.takeIf { onMessageActions != null },
        onLongClick = onMessageActions,
    )
    Row(
        modifier = gesture.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!own) ComposerToolIcon(ComposerSymbol.VoiceClip, colors.primary)
        AppText(
            stringResource(when (playback) {
                ChatVoicePlayback.IDLE -> Res.string.chat_voice_title
                ChatVoicePlayback.LOADING -> Res.string.chat_voice_inline_loading
                ChatVoicePlayback.PLAYING -> Res.string.chat_voice_inline_playing
                ChatVoicePlayback.PAUSED -> Res.string.chat_voice_inline_paused
                ChatVoicePlayback.FAILED -> Res.string.chat_voice_inline_retry
            }),
            modifier = Modifier.weight(1f, fill = false),
            style = RinloType.body,
        )
        if (own) Box(Modifier.scale(scaleX = -1f, scaleY = 1f)) {
            ComposerToolIcon(ComposerSymbol.VoiceClip, colors.onPrimaryContainer)
        }
    }
}
