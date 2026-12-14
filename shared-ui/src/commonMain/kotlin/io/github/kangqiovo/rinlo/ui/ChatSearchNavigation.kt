package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.chat.ChatHistoryRow
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.chat.DirectTimeline
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

/** A non-saveable, room-scoped selection. Never put a search term in the navigation stack. */
internal class ChatSearchNavigation {
    var initial by mutableStateOf(ChatHistoryQuery(""))
    var target by mutableStateOf<SearchTarget?>(null)
        private set

    fun exit() {
        target?.cancel()
        target = null
    }

    fun select(message: DirectMessage, query: ChatHistoryQuery, timeline: DirectTimeline, move: (DirectHistoryAction) -> Unit) =
        selectTarget(message.eventId, query, null, timeline, move)

    fun openQuote(reply: DirectMessage, timeline: DirectTimeline, move: (DirectHistoryAction) -> Unit) {
        val original = reply.replyTo ?: return
        if (target?.let { it.eventId == original && it.phase == SearchTarget.Phase.LOCATING } == true) return
        selectTarget(original, null, reply.eventId, timeline, move)
    }

    private fun selectTarget(
        event: String?, query: ChatHistoryQuery?, replyId: String?, timeline: DirectTimeline,
        move: (DirectHistoryAction) -> Unit,
    ) {
        exit()
        val id = event?.takeIf { it.isNotBlank() }
        val local = id != null && !timeline.loadingHistory && timeline.messages.any {
            it.eventId == id && it.status != DirectMessageStatus.ENCRYPTED
        }
        val request = if (local || id == null) 0L else Random.nextLong(1L, Long.MAX_VALUE)
        val selection = SearchTarget(id.orEmpty(), query, request, replyId)
        target = selection
        selection.lookup?.let(move)
    }
}

internal class SearchTarget(val eventId: String, val query: ChatHistoryQuery?, val request: Long, replyId: String?) {
    enum class Phase { LOCATING, FOUND, MISSING }
    var phase by mutableStateOf(if (eventId.isEmpty()) Phase.MISSING else Phase.LOCATING)
    private val cancellation = MutableStateFlow(false)
    val lookup = if (request == 0L) null else DirectHistoryAction.Locate(eventId, request, cancellation.asStateFlow(), replyId)
    fun matches(message: DirectMessage): Boolean = message.eventId == eventId &&
        (query?.matches(message) ?: (message.status == DirectMessageStatus.SENT || message.status == DirectMessageStatus.READ))

    fun cancel() { cancellation.value = true }
}

@Composable
internal expect fun ChatSearchBack(enabled: Boolean, exit: () -> Unit)

@Composable
internal fun ChatHistoryPages(
    modifier: Modifier,
    showingSearch: Boolean,
    results: @Composable () -> Unit,
    room: @Composable ColumnScope.() -> Unit,
) {
    PageTransition(
        targetState = showingSearch,
        modifier = modifier.fillMaxSize(),
        direction = { _, opening -> if (opening) 1 else -1 },
    ) { search ->
        if (search) results() else Column(Modifier.fillMaxSize(), content = room)
    }
}

@Composable
internal fun ChatSearchStatus(target: SearchTarget) {
    val label = when (target.phase) {
        SearchTarget.Phase.FOUND -> return
        SearchTarget.Phase.MISSING -> Res.string.history_search_missing
        SearchTarget.Phase.LOCATING -> if (target.request == 0L) return else Res.string.history_search_locating
    }
    AppText(stringResource(label), style = RinloType.detail, color = LocalRinloColors.current.muted,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite })
}

/** Wait for the matching window, not a possibly stale response from an earlier selection.
 * Reverse-layout offsets are measured from the editor side. Lock rows also have indices. */
@Composable
internal fun PositionSearchTarget(
    navigation: ChatSearchNavigation,
    target: SearchTarget,
    timeline: DirectTimeline,
    rows: List<ChatHistoryRow>,
    list: LazyListState,
    lastRedactedEventId: String?,
) {
    val window by rememberUpdatedState(timeline)
    val displayed by rememberUpdatedState(rows)
    val withdrawn = lastRedactedEventId == target.eventId ||
        rows.any { it.message?.eventId == target.eventId && it.message?.status == DirectMessageStatus.REDACTED }
    LaunchedEffect(navigation, target, target.phase) {
        if (target.phase != SearchTarget.Phase.LOCATING) {
            // Neither a highlight nor a missing-hit notice should keep the room in search mode.
            delay(4_000)
            if (navigation.target === target) navigation.exit()
        }
    }
    LaunchedEffect(navigation, target, withdrawn, list) {
        if (withdrawn) {
            target.cancel()
            target.phase = SearchTarget.Phase.MISSING
            return@LaunchedEffect
        }
        if (target.phase != SearchTarget.Phase.LOCATING) return@LaunchedEffect
        fun hitIndex(): Int {
            if (navigation.target !== target) return -1
            if (target.request != 0L && (window.locateRequest != target.request ||
                    window.loadingHistory || window.historyLoadFailed)) return -1
            return displayed.indexOfFirst { row ->
                val item = row.message
                item != null && target.matches(item)
            }
        }
        suspend fun awaitResult(): Boolean {
            val lookup = target.lookup ?: return true
            // Keep waiting while the SDK is making progress through the joined history.
            // A lost request or a stalled cursor still produces a dismissible missing state.
            while (true) {
                val before = lookup.pagesRead
                val ready = withTimeoutOrNull(if (lookup.replySourceId != null) 35_000L else 20_000L) {
                    snapshotFlow { window.locateRequest == target.request && !window.loadingHistory }.first { it }
                }
                if (ready == true) return !window.historyLoadFailed
                if (before == lookup.pagesRead) return false
            }
        }
        val located = try {
            if (!awaitResult()) false else withTimeoutOrNull(20_000L) {
                // On a cold start the same window may be published before the target
                // has been decrypted. Do not treat that intermediate frame as missing.
                if (target.query == null && window.messages.any {
                        it.eventId == target.eventId && it.status == DirectMessageStatus.ENCRYPTED
                    }) {
                    snapshotFlow { window.messages.none {
                        it.eventId == target.eventId && it.status == DirectMessageStatus.ENCRYPTED
                    } }.first { it }
                }
                // Give the results page and keyboard a chance to release their layout.
                // A drag or a different request can invalidate the hit during either suspension.
                withFrameNanos { }
                val index = hitIndex()
                if (index < 0) return@withTimeoutOrNull false
                val key = displayed[index].key
                list.scrollToItem(index)
                snapshotFlow {
                    displayed.getOrNull(hitIndex())?.key != key ||
                        list.layoutInfo.visibleItemsInfo.any { it.key == key }
                }.first { it }
                val layout = list.layoutInfo
                val item = layout.visibleItemsInfo.firstOrNull { it.key == key } ?: return@withTimeoutOrNull false
                val height = (layout.viewportSize.height - layout.beforeContentPadding - layout.afterContentPadding)
                    .coerceAtLeast(1)
                val current = hitIndex()
                if (displayed.getOrNull(current)?.key != key) return@withTimeoutOrNull false
                val offset = if (item.size >= height) item.size - height else (item.size - height) / 2
                list.scrollToItem(current, offset)
                val resolved = hitIndex()
                list.layoutInfo.visibleItemsInfo.any { it.key == key && it.index == resolved }
            }
        } catch (interrupted: CancellationException) {
            // A drag can supersede scrollToItem without cancelling this screen.
            currentCoroutineContext().ensureActive()
            list.layoutInfo.visibleItemsInfo.any { row ->
                displayed.getOrNull(row.index)?.let { it.key == row.key && it.message?.eventId == target.eventId } == true
            }
        }
        if (navigation.target !== target) return@LaunchedEffect
        if (located != true) target.cancel()
        target.phase = if (located == true) SearchTarget.Phase.FOUND else SearchTarget.Phase.MISSING
    }
}
