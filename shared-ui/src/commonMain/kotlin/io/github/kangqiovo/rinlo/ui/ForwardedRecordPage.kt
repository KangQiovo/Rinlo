package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ForwardedMediaKind
import io.github.kangqiovo.rinlo.chat.ForwardedRecord
import io.github.kangqiovo.rinlo.chat.ForwardedRecordContent
import io.github.kangqiovo.rinlo.chat.ForwardedRecordEntry
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

sealed interface ForwardedRecordUiState {
    data object Loading : ForwardedRecordUiState
    data object Unavailable : ForwardedRecordUiState
    data object AccessRevoked : ForwardedRecordUiState
    data class Ready(val record: ForwardedRecord) : ForwardedRecordUiState
}

/** The host resolves each selected entry against the currently open authorized room and event. */
@Composable
fun ForwardedRecordPage(
    state: ForwardedRecordUiState,
    onBack: () -> Unit,
    onOpenMedia: ((entryIndex: Int, action: ChatFileAction) -> Unit)? = null,
    onOpenLocation: ((entryIndex: Int) -> Unit)? = null,
    onCopyText: ((entryIndex: Int) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    progress: ChatFileProgressUiState? = null,
    loadInline: (suspend (Int, ForwardedRecordContent.Media) -> ByteArray?)? = null,
    coverKey: (Int, ForwardedRecordContent.Media) -> Any? = { _, _ -> null },
    inlineVoice: Pair<Int, ChatVoicePlayback>? = null,
    onOpenContactProfile: ((String) -> Unit)? = null,
) {
    RinloFrame(title = stringResource(Res.string.forwarded_record_title), onBack = onBack) { topPadding ->
        ForwardedRecordBody(state, topPadding, onOpenMedia, onOpenLocation, onCopyText, onRetry, progress,
            loadInline, coverKey, inlineVoice, onOpenContactProfile)
    }
}

@Composable
fun ForwardedRecordBody(
    state: ForwardedRecordUiState,
    topPadding: Dp,
    onOpenMedia: ((entryIndex: Int, action: ChatFileAction) -> Unit)? = null,
    onOpenLocation: ((entryIndex: Int) -> Unit)? = null,
    onCopyText: ((entryIndex: Int) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    progress: ChatFileProgressUiState? = null,
    loadInline: (suspend (Int, ForwardedRecordContent.Media) -> ByteArray?)? = null,
    coverKey: (Int, ForwardedRecordContent.Media) -> Any? = { _, _ -> null },
    inlineVoice: Pair<Int, ChatVoicePlayback>? = null,
    onOpenContactProfile: ((String) -> Unit)? = null,
) {
    var copyEntry by remember(state) { mutableStateOf<Int?>(null) }
    val fileOpener = chatFileOpener(
        owner = state, inRecord = true,
        details = { index ->
            val entry = (state as? ForwardedRecordUiState.Ready)?.record?.entries?.firstOrNull { it.index == index }
            (entry?.content as? ForwardedRecordContent.Media)?.details
        },
        open = onOpenMedia,
    )
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (state) {
                ForwardedRecordUiState.Loading -> item(key = "loading") {
                    ForwardedRecordStatus(stringResource(Res.string.forwarded_record_loading), loading = true)
                }
                ForwardedRecordUiState.AccessRevoked -> item(key = "access-revoked") {
                    ForwardedRecordStatus(stringResource(Res.string.forwarded_record_access_revoked))
                }
                ForwardedRecordUiState.Unavailable -> item(key = "unavailable") {
                    ForwardedRecordStatus(stringResource(Res.string.forwarded_record_unavailable), onRetry = onRetry)
                }
                is ForwardedRecordUiState.Ready -> {
                    val entries = state.record.entries
                    if (entries.isEmpty()) {
                        item(key = "empty") {
                            ForwardedRecordStatus(stringResource(Res.string.forwarded_record_unavailable), onRetry = onRetry)
                        }
                    }
                    items(entries, key = ForwardedRecordEntry::index) { entry ->
                        val requestCopy = onCopyText?.let { { copyEntry = entry.index } }
                        ForwardedEntryCard(
                            entry, fileOpener, onOpenLocation, requestCopy,
                            progress = progress?.takeIf { it.forwardedEntry == entry.index },
                            loadInline = loadInline,
                            coverKey = coverKey,
                            voicePlayback = inlineVoice?.takeIf { it.first == entry.index }?.second,
                            onOpenContactProfile = onOpenContactProfile,
                        )
                    }
                }
            }
        }
    }
    val chosen = copyEntry
    RinloDialog(
        placement = DialogPlacement.Bottom,
        show = chosen != null && onCopyText != null,
        onDismiss = { copyEntry = null },
        title = stringResource(Res.string.chat_message_actions),
        renderInRootScaffold = false,
    ) {
        if (chosen != null && onCopyText != null) {
            RinloDialogAction(stringResource(Res.string.chat_copy_text), {
                copyEntry = null
                onCopyText(chosen)
            }, modifier = Modifier.fillMaxWidth())
        }
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { copyEntry = null },
            modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun ForwardedRecordStatus(text: String, loading: Boolean = false, onRetry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppText(text, color = LocalRinloColors.current.muted,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (loading) AppProgress(Modifier.fillMaxWidth())
        if (onRetry != null) {
            AppButton(stringResource(Res.string.forwarded_record_retry), onRetry, primary = false)
        }
    }
}

@Composable
private fun ForwardedEntryCard(
    entry: ForwardedRecordEntry,
    onOpenMedia: ((Int) -> Unit)?,
    onOpenLocation: ((Int) -> Unit)?,
    onRequestCopy: (() -> Unit)?,
    progress: ChatFileProgressUiState?,
    loadInline: (suspend (Int, ForwardedRecordContent.Media) -> ByteArray?)?,
    coverKey: (Int, ForwardedRecordContent.Media) -> Any?,
    voicePlayback: ChatVoicePlayback?,
    onOpenContactProfile: ((String) -> Unit)?,
) {
    val muted = LocalRinloColors.current.muted
    AppCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            AppText(entry.author, style = RinloType.section, modifier = Modifier.semantics { heading() })
            AppText(
                stringResource(Res.string.forwarded_record_source, entry.conversation),
                style = RinloType.caption, color = muted,
            )
            AppText(formatTimeWithSeconds(entry.sentAt), style = RinloType.caption, color = muted)
            when (val content = entry.content) {
                is ForwardedRecordContent.Text -> {
                    val card = content.contactCard
                    if (card == null) ForwardedCopyableText(content.body, onRequestCopy)
                    else ContactCardBubble(card, onOpenContactProfile, onRequestCopy)
                }
                is ForwardedRecordContent.Position -> {
                    val label = content.label.ifBlank { stringResource(Res.string.forwarded_record_location) }
                    AppText(label, modifier = Modifier.padding(top = 4.dp))
                    LocationCoordinates(content.location)
                    if (onOpenLocation != null) {
                        AppButton(
                            stringResource(Res.string.forwarded_record_open_map),
                            { onOpenLocation(entry.index) },
                            primary = false,
                        )
                    }
                }
                is ForwardedRecordContent.Media -> {
                    if (content.caption.isNotBlank()) ForwardedCopyableText(content.caption, onRequestCopy)
                    AppText(stringResource(if (content.details.isEmojiMessage) Res.string.chat_emoji_preview else when (content.kind) {
                        ForwardedMediaKind.PHOTO -> Res.string.forwarded_record_photo
                        ForwardedMediaKind.GIF -> Res.string.forwarded_record_gif
                        ForwardedMediaKind.VIDEO -> Res.string.forwarded_record_video
                        ForwardedMediaKind.AUDIO -> Res.string.forwarded_record_audio
                        ForwardedMediaKind.FILE -> Res.string.forwarded_record_file
                    }), style = RinloType.caption, color = muted)
                    if (content.details.isRinloVoiceClip) ChatVoiceBubble(
                        own = false,
                        playback = voicePlayback ?: ChatVoicePlayback.IDLE,
                        onPlay = onOpenMedia?.let { open -> { open(entry.index) } },
                    ) else ChatFileRow(
                        content.details,
                        onClick = onOpenMedia?.let { open -> { open(entry.index) } },
                        visualKey = remember(entry.index, content, coverKey(entry.index, content)) { Any() },
                        load = loadInline?.let { read -> { read(entry.index, content) } },
                    )
                    if (progress != null) ChatFileProgress(progress)
                }
            }
            if (entry.content.aiGenerated) AiReplyDisclosure()
        }
    }
}

@Composable
private fun ForwardedCopyableText(text: String, onRequestCopy: (() -> Unit)?) {
    var modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
    if (onRequestCopy != null) {
        val label = stringResource(Res.string.chat_message_actions)
        modifier = modifier.pointerInput(onRequestCopy) {
            detectTapGestures(onLongPress = { onRequestCopy() })
        }.semantics {
            onLongClick(label) {
                onRequestCopy()
                true
            }
        }
    }
    AppText(linkedChatText(text), modifier = modifier)
}
