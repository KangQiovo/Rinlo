package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

internal class InboxSelection(val hit: ChatHistoryHit, val query: ChatHistoryQuery)

internal class InboxViewport {
    val list = LazyListState()
    private var anchor: Pair<Pair<String, String?>, Int>? = null

    // The outgoing pane can grow as the dock disappears. Capture the clicked row
    // before that remeasure, using event identity because earlier rows may be recalled.
    fun leaving(hit: ChatHistoryHit) {
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.key == hit.listKey() } ?: return
        val atEnd = item.index == info.totalItemsCount - 1
        val maxOffset = (info.viewportEndOffset - item.size).coerceAtLeast(0)
        anchor = (hit.roomId to hit.message.eventId) to if (atEnd) 0 else item.offset.coerceIn(0, maxOffset)
    }

    suspend fun restore(hits: List<ChatHistoryHit>, hasRetry: Boolean) {
        val (id, offset) = anchor ?: return
        val index = hits.indexOfFirst { it.roomId == id.first && it.message.eventId == id.second }
        anchor = null
        if (index < 0) return
        val target = index + (if (hasRetry) 1 else 0)
        // Navigation insets are applied after the first layout. Correct only on a
        // resize during the return animation and never fight a new scroll gesture.
        withTimeoutOrNull(1_200L) {
            snapshotFlow { list.layoutInfo.viewportSize.height to list.isScrollInProgress }
                .takeWhile { !it.second }
                .collect { (height, _) ->
                    if (height > 0) list.requestScrollToItem(target, -offset)
                }
        }
    }
}

private fun ChatHistoryHit.listKey() = "${roomId.length}:$roomId${message.eventId}"

internal fun DirectRoom.inSearchScope() = membership == DirectMembership.JOINED ||
    (membership == DirectMembership.ARCHIVED && archivedThrough != null)

/** One foreground search visit. Neither decrypted hits nor the query belong in saved state. */
internal class InboxHistoryState(
    val query: ChatHistoryQuery,
    val rooms: Map<String, DirectRoom>,
    val viewport: InboxViewport,
    resultState: State<GlobalChatResults>,
    withdrawnState: State<Set<Pair<String, String>>>,
    val retry: () -> Unit,
) {
    val results by resultState
    val withdrawn by withdrawnState

    fun canOpen(selection: InboxSelection) = selection.query == query && selection.hit.roomId in rooms &&
        selection.hit.withdrawalKey() !in withdrawn
}

private fun ChatHistoryHit.withdrawalKey() = roomId to message.eventId.orEmpty().removePrefix("history:")

@Composable
internal fun rememberInboxHistory(
    rooms: List<DirectRoom>, input: String, revisions: Map<String, Int>,
    lookup: (String, ChatHistoryQuery, String?) -> Flow<ChatHistorySearchPage>,
    recalls: (() -> Flow<Pair<String, String>>)?,
): InboxHistoryState {
    val query = remember(input) { ChatHistoryQuery(input.trim()) }
    val byRoom = remember(rooms) { rooms.associateBy { it.id } }
    // Presence, a reorder and a fresh preview must not keep restarting a long scan.
    // A second clear can move the local cutoff without changing localHistoryCleared.
    val scope by remember(rooms, revisions) {
        derivedStateOf { rooms.associate { it.id to Triple(it.localHistoryCleared, it.archivedThrough, revisions[it.id]) } }
    }
    var attempt by remember { mutableIntStateOf(0) }
    val results = remember(scope, query, attempt) { mutableStateOf(GlobalChatResults()) }
    val viewport = remember(results) { InboxViewport() }
    val withdrawn = remember { mutableStateOf(emptySet<Pair<String, String>>()) }
    LaunchedEffect(recalls != null) {
        recalls?.invoke()?.catch { if (it !is Exception || it is kotlinx.coroutines.CancellationException) throw it }
            ?.collect { withdrawn.value = withdrawn.value + it }
    }
    val search by rememberUpdatedState(lookup)
    LaunchedEffect(results) {
        if (!query.canSearch) return@LaunchedEffect
        delay(270)
        searchAllChatHistory(scope.keys.toList(), query, search).collect { results.value = it }
    }
    return remember(query, byRoom, viewport) {
        InboxHistoryState(query, byRoom, viewport, results, withdrawn) { attempt++ }
    }
}

@Composable
internal fun InboxHistory(
    state: InboxHistoryState, ownLabel: String, styles: ConversationStyles?, input: String,
    edit: (String) -> Unit, active: Boolean, backInPane: Boolean, onBack: () -> Unit, onOpen: (InboxSelection) -> Unit,
) {
    val query = state.query
    val results = state.results
    val withdrawn = state.withdrawn
    val hits = remember(results, withdrawn) {
        if (withdrawn.isEmpty()) results.hits else results.hits.filterNot { it.withdrawalKey() in withdrawn }
    }
    val colors = LocalRinloColors.current
    val hasRetry = results.complete && results.failedRooms > 0
    LaunchedEffect(state.viewport, active, backInPane, hits, hasRetry) {
        if (active && !backInPane) state.viewport.restore(hits, hasRetry)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (backInPane) AppButton(stringResource(Res.string.tab_messages), onBack, primary = false, compact = true)
        AppSearchField(input, { if (it.length <= 4096) edit(it) },
            stringResource(Res.string.history_search_hint), Modifier.fillMaxWidth().padding(vertical = 10.dp))
        if (!query.canSearch) return@Column
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!results.complete) AppProgress(Modifier.size(20.dp))
            AppText(stringResource(if (results.complete) Res.string.inbox_search_count else Res.string.inbox_search_progress,
                hits.size.toString()), style = RinloType.caption, color = colors.muted)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state.viewport.list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasRetry) item("partial") {
                AppButton(stringResource(Res.string.inbox_search_retry, results.failedRooms.toString()), state.retry,
                    Modifier.fillMaxWidth(), primary = false)
            }
            items(hits, key = { it.listKey() }) { hit ->
                val room = state.rooms[hit.roomId] ?: return@items
                val alias = if (room.group != null) styles?.get(room.id)?.groupAlias else room.localFriendAlias(styles)
                val name = alias?.takeIf(String::isNotBlank) ?: room.contactDisplayName(ownLabel)
                val message = hit.message
                val sender = when {
                    message.own -> stringResource(Res.string.tab_profile)
                    room.group == null -> null
                    else -> message.senderId?.let { accountDisplayName(message.senderName, it) }
                }
                AppCard(Modifier.fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
                        HistorySearchResult(message, query, listOfNotNull(name, sender).joinToString(" · "), null) {
                            if (active) {
                                if (!backInPane) state.viewport.leaving(hit)
                                onOpen(InboxSelection(hit, query))
                            }
                        }
                    }
                }
            }
        }
    }
}
