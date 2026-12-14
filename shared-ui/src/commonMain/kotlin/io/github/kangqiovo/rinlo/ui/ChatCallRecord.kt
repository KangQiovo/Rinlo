package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectCallState
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.GroupCallInfo
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.time.Clock
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

@OptIn(kotlin.time.ExperimentalTime::class)
@Composable
internal fun ChatCallRecord(
    message: DirectMessage, choose: (() -> Unit)?, onReport: (() -> Unit)? = null,
    groupSender: String? = null, groupLive: GroupCallInfo? = null,
) {
    val call = message.call ?: return
    val group = call.groupReference != null
    val live = groupLive?.takeIf { group && it.recordReference == call.groupReference &&
        it.hostId == (call.currentHostId ?: message.senderId) && call.state == DirectCallState.RINGING }
    val recordState by produceState(call.state, call) {
        value = call.state
        call.endsRingingAt?.let {
            delay((it - Clock.System.now().toEpochMilliseconds()).coerceIn(0L, if (group) 300_000L else 45_000L))
            value = if (group) DirectCallState.INTERRUPTED else DirectCallState.MISSED
        }
    }
    val state = if (live != null) DirectCallState.RINGING else recordState
    val video = live?.video ?: call.video
    val colors = LocalRinloColors.current
    val failed = state == DirectCallState.INTERRUPTED || state == DirectCallState.MISSED && !message.own
    val accent = if (failed) colors.error else colors.primary
    val summary = if (live != null) stringResource(Res.string.group_record_live) else stringResource(when (state) {
        DirectCallState.RINGING -> Res.string.chat_call_ringing
        DirectCallState.ANSWERED -> Res.string.chat_call_answered
        DirectCallState.DECLINED -> if (message.own) Res.string.chat_call_declined else Res.string.chat_call_rejected
        DirectCallState.MISSED -> if (group) Res.string.group_record_unanswered
            else if (message.own) Res.string.chat_call_no_answer else Res.string.chat_call_missed
        DirectCallState.BUSY -> Res.string.chat_call_busy
        DirectCallState.COMPLETED -> Res.string.chat_call_completed
        DirectCallState.INTERRUPTED -> Res.string.chat_call_interrupted
        DirectCallState.CANCELLED -> Res.string.chat_call_cancelled
    })
    val duration = (live?.elapsedSeconds?.takeIf { it > 0 } ?: call.durationSeconds)?.let { total ->
        val seconds = (total % 60).toString().padStart(2, '0')
        val minutes = (total / 60 % 60).toString().padStart(2, '0')
        if (total >= 3600) "${total / 3600}:$minutes:$seconds" else "$minutes:$seconds"
    }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.own) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val time = formatMessageTime(message.timestamp).takeIf { LocalRinloAppearance.current.chat.showMessageTime }
        val byline = listOfNotNull(groupSender?.takeIf { group }, time).joinToString(" | ")
        if (byline.isNotEmpty()) {
            AppText(byline, style = RinloType.caption, color = colors.muted)
        }
        val action = if (choose == null || state == DirectCallState.RINGING && live == null ||
            groupLive != null && live == null) Modifier
            else Modifier.combinedClickable(
                role = Role.Button,
                onClickLabel = stringResource(Res.string.chat_tool_calls),
                onClick = choose,
                onLongClickLabel = if (onReport != null) stringResource(Res.string.chat_report_action) else null,
                onLongClick = onReport,
            )
        Row(
            modifier = Modifier.widthIn(max = 336.dp).clip(RoundedCornerShape(20.dp)).background(colors.panel)
                .then(action).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ComposerToolIcon(if (video) ComposerSymbol.Video else ComposerSymbol.Call, accent)
            Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                AppText(stringResource(when {
                    group && video -> Res.string.group_call_video
                    group -> Res.string.group_call_voice
                    video -> Res.string.direct_video_call
                    else -> Res.string.direct_voice_call
                }),
                    color = colors.content)
                AppText(if (duration != null) "$summary  $duration" else summary, style = RinloType.caption,
                    color = if (failed) accent else colors.muted)
            }
        }
    }
}
