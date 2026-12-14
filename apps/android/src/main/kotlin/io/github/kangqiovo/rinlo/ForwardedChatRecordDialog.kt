package io.github.kangqiovo.rinlo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.chat.ForwardedRecord
import io.github.kangqiovo.rinlo.chat.ForwardedRecordContent
import io.github.kangqiovo.rinlo.ui.ChatFileAction
import io.github.kangqiovo.rinlo.ui.ChatVoicePlayback
import io.github.kangqiovo.rinlo.ui.ChatFileProgressUiState
import io.github.kangqiovo.rinlo.ui.ForwardedRecordPage
import io.github.kangqiovo.rinlo.ui.ForwardedRecordUiState
import io.github.kangqiovo.rinlo.ui.RinloPageDialog
import kotlinx.coroutines.flow.Flow

@Composable
internal fun ForwardedChatRecordDialog(
    eventId: String,
    progress: ChatFileProgressUiState?,
    observe: (String) -> Flow<ForwardedRecord?>,
    loadInline: suspend (Int, ForwardedRecordContent.Media) -> ByteArray?,
    coverKey: (Int, ForwardedRecordContent.Media) -> Any?,
    onBack: () -> Unit,
    onOpenMedia: (Int, ChatFileAction) -> Unit,
    onOpenLocation: (Int) -> Unit,
    onCopyText: (Int) -> Unit,
    inlineVoice: Pair<Int, ChatVoicePlayback>? = null,
    onOpenContactProfile: ((String) -> Unit)? = null,
) {
    var attempt by remember(eventId) { mutableIntStateOf(0) }
    val record by produceState<ForwardedRecordUiState>(ForwardedRecordUiState.Loading, eventId, attempt) {
        value = ForwardedRecordUiState.Loading
        var opened = false
        observe(eventId).collect { entry ->
            value = if (entry != null) {
                opened = true
                ForwardedRecordUiState.Ready(entry)
            } else if (opened) ForwardedRecordUiState.AccessRevoked
            else ForwardedRecordUiState.Unavailable
        }
    }
    RinloPageDialog(onDismissRequest = onBack) { close ->
        ForwardedRecordPage(
            record, close, onOpenMedia, onOpenLocation, onCopyText,
            onOpenContactProfile = onOpenContactProfile,
            onRetry = { attempt++ }, progress = progress, loadInline = loadInline, coverKey = coverKey, inlineVoice = inlineVoice,
        )
    }
}
