package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.flow.Flow
import org.jetbrains.compose.resources.stringResource

class GroupHistoryAccess(
    val observe: (String) -> Flow<GroupHistoryState>,
    val request: (String) -> Unit,
)

internal class GroupHistoryVisit(
    val event: String? = null, val query: ChatHistoryQuery? = null, val source: HistoryPageSource? = null,
)

@Composable
internal fun BeforeJoinHistory(
    state: GroupHistoryState, visit: GroupHistoryVisit,
    load: () -> Unit, senderName: (DirectMessage) -> String,
    image: suspend (String, Boolean) -> ByteArray?, file: ((String, ChatFileAction) -> Unit)?,
    openRecord: ((String) -> Unit)?,
) {
    var viewing by remember(visit) { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val colors = LocalRinloColors.current
    val entries = remember(state.messages) { state.messages.asReversed() }
    val openFile = chatFileOpener(
        owner = visit, inRecord = false,
        details = { id: String -> entries.firstOrNull { it.id == id }?.file },
        open = file,
    )
    val target = remember(visit, entries) { entries.indexOfFirst { it.id == visit.event } }
    LaunchedEffect(visit, target >= 0) {
        if (target >= 0) list.scrollToItem(target)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        AppText(stringResource(Res.string.before_join_explain), Modifier.padding(vertical = 10.dp),
            style = RinloType.caption, color = colors.muted)
        if (visit.event != null && target < 0 && !state.loading && !state.failed) {
            AppText(stringResource(Res.string.history_search_missing), style = RinloType.detail)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, reverseLayout = true,
            contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom)) {
            items(entries, key = { it.id }) { message ->
                val selected = visit.event == message.id
                AppCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AppText(stringResource(Res.string.chat_sender_stamp, senderName(message), formatMessageTime(message.timestamp)),
                            style = RinloType.caption, color = if (selected) colors.primary else colors.muted)
                        val id = message.id
                        if (message.image) {
                            val preview = { viewing = id }
                            ChatImageThumbnail(id, image, message.thumbnailRatio, message.motionPhoto, false, preview, preview)
                        }
                        val attachment = message.file
                        if (attachment != null) {
                            AppButton(attachment.name, { openFile?.invoke(id) },
                                enabled = openFile != null, primary = false)
                        }
                        val call = message.call
                        val card = message.contactCard
                        when {
                            message.forwardedRecordCount != null -> AppButton(stringResource(Res.string.chat_forward_preview),
                                { openRecord?.invoke(id) }, primary = false, enabled = openRecord != null)
                            call != null -> AppText(stringResource(if (call.video) Res.string.direct_video_call else Res.string.direct_voice_call))
                            message.location != null -> AppText(stringResource(Res.string.chat_location_title))
                            card != null -> AppText(card.previewLabel())
                            message.text.isNotBlank() -> FoldableChatText(
                                message.text, query = if (selected) visit.query?.text.orEmpty() else "",
                                links = false, style = RinloType.body.copy(color = colors.content),
                            )
                        }
                    }
                }
            }
            item("history-more") {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        state.loading -> AppProgress(Modifier.size(28.dp))
                        state.failed -> {
                            AppText(stringResource(Res.string.before_join_unavailable), style = RinloType.detail, color = colors.muted)
                            AppButton(stringResource(Res.string.room_history_retry), load, primary = false)
                        }
                        state.canLoadOlder -> AppButton(stringResource(Res.string.chat_load_older), load, primary = false)
                        entries.isEmpty() -> AppText(stringResource(Res.string.before_join_empty), color = colors.muted)
                    }
                    if (state.incomplete) AppText(stringResource(Res.string.before_join_partial),
                        style = RinloType.caption, color = colors.muted)
                }
            }
        }
    }
    viewing?.let { id ->
        val message = entries.firstOrNull { it.id == id && it.image } ?: return@let
        ChatImageViewer(id, image, onBack = { viewing = null }, onForward = null, originalPhoto = message.originalPhoto)
    }
}
