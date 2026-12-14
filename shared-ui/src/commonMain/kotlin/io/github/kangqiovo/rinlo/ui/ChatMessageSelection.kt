package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.MessageRecallEntry
import io.github.kangqiovo.rinlo.chat.MessageRecallStatus
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ChatSelectionTitle(count: Int): String = pluralStringResource(Res.plurals.chat_selected_count, count, count)

@Composable
internal fun SelectableChatMessage(
    selected: Boolean,
    enabled: Boolean,
    label: String,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = LocalRinloColors.current
    Box(Modifier.fillMaxWidth().clip(PanelShape).background(
        if (selected) colors.primaryContainer.copy(alpha = 0.35f) else Color.Transparent,
    )) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.padding(start = 6.dp).clearAndSetSemantics { }) {
                MomentsChoiceIndicator(selected, multiple = true)
            }
            Box(Modifier.weight(1f).clearAndSetSemantics { }) { content() }
        }
        Box(Modifier.matchParentSize().toggleable(selected, enabled = enabled, role = Role.Checkbox) { onToggle() }
            .semantics { contentDescription = label })
    }
}

@Composable
@OptIn(kotlin.time.ExperimentalTime::class)
internal fun ChatBatchRecallControls(
    roomId: String,
    selected: Set<String>,
    busy: Boolean,
    observeSelection: ((Set<String>) -> Flow<List<MessageRecallEntry>>)?,
    recall: (suspend (Set<String>) -> List<MessageRecallEntry>)?,
    onClearSelection: () -> Unit,
    onForward: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val currentObserver by rememberUpdatedState(observeSelection)
    var assessment by remember(roomId, selected, observeSelection != null) { mutableStateOf<List<MessageRecallEntry>?>(null) }
    var confirmation by remember(roomId, selected) { mutableStateOf(false) }
    var results by remember(roomId, selected) { mutableStateOf<List<MessageRecallEntry>?>(null) }
    var operation by remember(roomId, selected) { mutableStateOf<Job?>(null) }
    DisposableEffect(roomId, selected) { onDispose { operation?.cancel() } }
    LaunchedEffect(roomId, selected, observeSelection != null) {
        if (selected.isNotEmpty()) {
            // Rapid taps should not start a new set of N SDK observers for every intermediate selection.
            if (selected.size > 1) delay(150)
            currentObserver?.invoke(selected)?.collect { assessment = it }
            if (assessment == null) assessment = emptyList()
        }
    }
    // Keep selection order through partial results. Never reopen a confirmed,
    // skipped or expired row for a subsequent attempt.
    val checked = remember(selected, assessment, results) {
        val latest = assessment.orEmpty().associateBy { it.eventId }
        val previous = results.orEmpty().associateBy { it.eventId }
        selected.map { id ->
            previous[id]?.takeUnless { it.status == MessageRecallStatus.Failed }
                ?: latest[id] ?: MessageRecallEntry(id, MessageRecallStatus.Unavailable)
        }
    }
    val now = recallSelectionTime(checked)
    val ready = checked.count { it.at(now).status == MessageRecallStatus.Ready }
    val colors = LocalRinloColors.current
    val running = operation?.isActive == true
    if (selected.isNotEmpty()) {
        AppSurface(Modifier.fillMaxWidth(), color = colors.panel) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppText(ChatSelectionTitle(selected.size), style = RinloType.detail)
                if (running) {
                    val progress = stringResource(Res.string.chat_recall_batch_working)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        ChatPendingReceipt(progress)
                        AppText(progress, style = RinloType.detail)
                    }
                } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onForward != null) AppButton(stringResource(Res.string.chat_forward_title), onForward,
                        enabled = !busy, primary = false, compact = true)
                    if (ready > 0 && recall != null) AppButton(stringResource(Res.string.chat_recall_batch_action),
                        { confirmation = true }, enabled = !busy && results == null, primary = false, compact = true)
                }
                if (!running && recall != null && ready == 0) {
                    AppText(stringResource(if (assessment == null && observeSelection != null) Res.string.chat_recall_batch_checking
                        else Res.string.chat_recall_batch_none), style = RinloType.caption, color = colors.muted)
                }
            }
        }
    }
    RinloDialog(show = confirmation, onDismiss = { confirmation = false },
        placement = DialogPlacement.Bottom, dismissOnOutside = false,
        title = stringResource(Res.string.chat_recall_batch_action),
        summary = stringResource(Res.string.chat_recall_batch_confirm, ready, selected.size - ready)) {
        RinloDialogAction(stringResource(Res.string.chat_recall_batch_accept), onClick = {
            if (confirmation && !busy && recall != null && operation?.isActive != true) {
                // A message may expire between the last frame and this tap.
                val clickedAt = Clock.System.now().toEpochMilliseconds()
                val items = checked.map { it.at(clickedAt) }
                val requested = items.filter { it.status == MessageRecallStatus.Ready }.mapTo(linkedSetOf()) { it.eventId }
                if (requested.isEmpty()) return@RinloDialogAction
                confirmation = false
                operation = scope.launch {
                    try {
                        val completed = try {
                            recall(requested)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emptyList()
                        }.associateBy { it.eventId }
                        currentCoroutineContext().ensureActive()
                        results = items.map { item ->
                            if (item.eventId !in requested) item else {
                                val response = completed[item.eventId]
                                if (response == null || response.status == MessageRecallStatus.Ready) {
                                    item.copy(status = MessageRecallStatus.Failed)
                                } else response.copy(sentAt = response.sentAt ?: item.sentAt)
                            }
                        }
                    } finally {
                        operation = null
                    }
                }
            }
        }, enabled = !busy && ready > 0, destructive = true, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { confirmation = false }, modifier = Modifier.fillMaxWidth())
    }
    if (!running && !confirmation) results?.let { entries ->
        ChatRecallResults(entries, retry = if (ready > 0 && recall != null && !busy) {
            { confirmation = true }
        } else null, onDismiss = {
            results = null
            onClearSelection()
        })
    }
}

@OptIn(kotlin.time.ExperimentalTime::class)
@Composable
private fun recallSelectionTime(entries: List<MessageRecallEntry>): Long {
    val now by produceState(Clock.System.now().toEpochMilliseconds(), entries) {
        while (true) {
            val current = Clock.System.now().toEpochMilliseconds()
            value = current
            val next = entries.asSequence().filter { it.status == MessageRecallStatus.Ready }
                .mapNotNull(MessageRecallEntry::deadline).filter { it > current && it != Long.MAX_VALUE }.minOrNull() ?: break
            delay(next - current)
        }
    }
    return now
}

@Composable
private fun ChatRecallResults(entries: List<MessageRecallEntry>, retry: (() -> Unit)?, onDismiss: () -> Unit) {
    fun count(status: MessageRecallStatus) = entries.count { it.status == status }
    RinloDialog(
        placement = DialogPlacement.Bottom, scrollContent = true,
        show = true, onDismiss = onDismiss, title = stringResource(Res.string.chat_recall_batch_results),
        summary = stringResource(Res.string.chat_recall_batch_summary,
            count(MessageRecallStatus.Recalled), count(MessageRecallStatus.Expired),
            count(MessageRecallStatus.OtherSender) + count(MessageRecallStatus.Unavailable), count(MessageRecallStatus.Failed),
        )) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
            itemsIndexed(entries, key = { _, entry -> entry.eventId }) { index, entry ->
                val label = stringResource(Res.string.chat_recall_batch_item, index + 1)
                val title = entry.sentAt?.let { stringResource(Res.string.chat_recall_batch_item_time, label, formatMessageTime(it)) }
                    ?: label
                val result = when (entry.status) {
                    MessageRecallStatus.Recalled -> Res.string.chat_recall_result_recalled
                    MessageRecallStatus.Expired -> Res.string.chat_recall_result_expired
                    MessageRecallStatus.OtherSender -> Res.string.chat_recall_result_other
                    MessageRecallStatus.Failed -> Res.string.chat_recall_result_failed
                    else -> Res.string.chat_recall_result_unavailable
                }
                AppListItem(title, stringResource(result), compact = true)
            }
        }
        if (retry != null) RinloDialogAction(stringResource(Res.string.chat_recall_batch_retry), retry,
            modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.dismiss), onDismiss, modifier = Modifier.fillMaxWidth())
    }
}
