package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.ForwardBatch
import io.github.kangqiovo.rinlo.chat.ForwardBatchProgress
import io.github.kangqiovo.rinlo.chat.MergedForwardEntryLimit
import io.github.kangqiovo.rinlo.chat.MergedForwardResult
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalUuidApi::class)
internal class ChatForwardSelection(val eventIds: List<String>) {
    val operationId: String = Uuid.random().toString()
}

private enum class ForwardMode { INDIVIDUAL, MERGED }

@Composable
internal fun ChatForwardDialog(
    request: ChatForwardSelection?,
    rooms: List<DirectRoom>,
    enabled: Boolean,
    onForward: suspend (String, String, String) -> MessageForwardResult,
    onForwardMerged: (suspend (String, List<String>, String) -> MergedForwardResult)?,
    onClose: (completed: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var chosen by remember(request) { mutableStateOf(setOf<String>()) }
    var query by remember(request) { mutableStateOf("") }
    var running by remember(request) { mutableStateOf(false) }
    var job by remember(request) { mutableStateOf<Job?>(null) }
    var mode by remember(request) { mutableStateOf(ForwardMode.INDIVIDUAL) }
    var batch by remember(request, chosen, mode) { mutableStateOf<ForwardBatch?>(null) }
    var progress by remember(request, chosen, mode) { mutableStateOf(ForwardBatchProgress(0)) }
    DisposableEffect(request) { onDispose { job?.cancel() } }
    val events = request?.eventIds.orEmpty()
    val merged = mode == ForwardMode.MERGED
    val finished = progress.complete
    val canChange = !running && progress.confirmed == 0 && progress.unconfirmed == 0
    val eligible = remember(request, rooms) {
        if (request == null) emptyList() else rooms.filter { it.membership == DirectMembership.JOINED }
    }
    val hasRecipients = batch != null || chosen.isNotEmpty() && eligible.any { it.id in chosen }
    val canSend = enabled && !running && hasRecipients && (!merged || onForwardMerged != null)
    val colors = LocalRinloColors.current

    RinloDialog(
        show = request != null,
        placement = DialogPlacement.Bottom, dismissOnOutside = false,
        onDismiss = { if (!running) onClose(finished) },
        title = stringResource(Res.string.chat_forward_title),
        scrollContent = true,
        summary = when {
            merged && events.size > MergedForwardEntryLimit -> stringResource(Res.string.chat_forward_split,
                events.size, 1 + (events.size - 1) / MergedForwardEntryLimit)
            merged -> stringResource(Res.string.chat_forward_merged_summary, events.size)
            events.size > 1 -> stringResource(Res.string.chat_forward_individual, events.size)
            else -> null
        },
    ) {
        if (events.size > 1 && onForwardMerged != null && canChange) {
            SettingsGroup {
                SettingsChoice(
                    title = stringResource(Res.string.chat_forward_mode),
                    icon = SettingsIcon.NAVIGATION,
                    options = listOf(
                        stringResource(Res.string.chat_forward_send),
                        stringResource(Res.string.chat_forward_merge),
                    ),
                    selectedIndex = mode.ordinal,
                    onSelect = { index ->
                        val next = ForwardMode.entries[index]
                        if (canChange) mode = next
                    },
                )
            }
        }
        if (eligible.isEmpty()) {
            AppText(stringResource(Res.string.chat_image_no_recipients), style = RinloType.detail)
        } else {
            val matching = remember(eligible, query, canChange) {
                if (canChange) eligible.matchingDestinations(query) else eligible
            }
            if (canChange) {
                AppSearchField(query, { query = it }, stringResource(Res.string.chat_find_recipients), Modifier.fillMaxWidth())
                val ids = remember(matching) { matching.mapTo(linkedSetOf(), DirectRoom::id) }
                RecipientSelectionRow(ids, chosen, query.isNotBlank(), enabled) { add ->
                    if (!running) chosen = chosen.withRecipientScope(ids, add)
                }
                if (matching.isEmpty()) AppText(stringResource(Res.string.home_no_matching_contacts), style = RinloType.detail)
            }
            LazyColumn(Modifier.heightIn(max = 240.dp)) {
                items(matching, key = DirectRoom::id) { room ->
                    val completed = progress.confirmed > 0 && batch?.delivered(room.id) == true
                    ChatDestinationRow(
                        room = room,
                        selected = room.id in chosen,
                        enabled = enabled && canChange,
                        completed = completed,
                        confirmedForward = true,
                        onClick = {
                            if (!running) chosen = if (room.id in chosen) chosen - room.id else chosen + room.id
                        },
                    )
                }
            }
        }
        if (running) {
            AppText(stringResource(Res.string.chat_forward_progress, progress.confirmed, progress.total),
                style = RinloType.detail)
            AppProgress(Modifier.fillMaxWidth())
        }
        if (!running && (progress.entryLimit || progress.byteLimit)) AppText(
            stringResource(if (progress.entryLimit) Res.string.chat_forward_entry_limit else Res.string.chat_forward_byte_limit),
            color = colors.error, style = RinloType.detail,
        )
        if (!running && batch != null) {
            AppText(
                stringResource(Res.string.chat_forward_summary, progress.confirmed, progress.unconfirmed, progress.rejected),
                color = if (finished) colors.muted else colors.error,
                style = RinloType.detail,
            )
            if (progress.pending > 0) AppText(stringResource(Res.string.chat_forward_pending, progress.pending),
                style = RinloType.detail, color = colors.muted)
        }
        if (!finished && !running) RinloDialogAction(
            if (batch != null) stringResource(Res.string.chat_forward_retry)
            else stringResource(if (merged) Res.string.chat_forward_merge else Res.string.chat_forward_send),
            onClick = {
                if (request != null && canSend && !running) {
                    // Capture this exact user selection before starting any background work.
                    val recipients = chosen
                    val retry = batch
                    running = true
                    job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            val work = retry ?: withContext(Dispatchers.Default) {
                                ForwardBatch(request.operationId, events,
                                    eligible.mapNotNullTo(linkedSetOf()) { it.id.takeIf(recipients::contains) }, merged)
                            }
                            batch = work
                            progress = work.progress
                            work.send(onForward, onForwardMerged) { progress = it }
                        } finally {
                            running = false
                        }
                    }
                }
            },
            primary = true,
            enabled = canSend,
            modifier = Modifier.fillMaxWidth(),
        )
        RinloDialogAction(
            stringResource(when {
                running -> Res.string.chat_forward_stop
                finished -> Res.string.chat_forward_done
                else -> Res.string.nickname_cancel
            }),
            { if (running) job?.cancel() else onClose(finished) },
            primary = finished,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
