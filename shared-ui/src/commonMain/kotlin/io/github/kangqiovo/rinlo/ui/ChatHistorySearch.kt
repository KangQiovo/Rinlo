package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatHistoryFilter
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.yield
import org.jetbrains.compose.resources.stringResource

class ChatHistoryLookup(
    val search: (roomId: String, query: ChatHistoryQuery, after: String?) -> Flow<ChatHistorySearchPage>,
    val cachedThumbnail: suspend (roomId: String, message: DirectMessage) -> ByteArray?,
    val inbox: ((String, ChatHistoryQuery, String?) -> Flow<ChatHistorySearchPage>)? = null,
    val groupHistory: GroupHistoryAccess? = null,
    val recalls: (() -> Flow<Pair<String, String>>)? = null,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatHistorySearchPageContent(
    initial: ChatHistoryQuery,
    search: (query: ChatHistoryQuery, after: String?) -> Flow<ChatHistorySearchPage>,
    filtersAvailable: Boolean,
    cachedThumbnail: (suspend (DirectMessage) -> ByteArray?)?,
    senderName: (DirectMessage) -> String?,
    redactionRevision: Long,
    onDismiss: () -> Unit,
    documents: GroupDocumentTools? = null,
    archivedSearch: Boolean = false,
    modifier: Modifier = Modifier,
    onSelect: (DirectMessage, ChatHistoryQuery) -> Unit,
) {
    var input by remember(initial.text) { mutableStateOf(initial.text) }
    var filter by remember(filtersAvailable, initial) { mutableStateOf(initial.filter) }
    var includeOlder by remember(filtersAvailable, initial, archivedSearch) {
        mutableStateOf(filtersAvailable && (documents != null || archivedSearch || initial.includeOlder))
    }
    val query = initial.copy(text = input.trim(), filter = filter, includeOlder = includeOlder)
    var pageStarts by remember(query, redactionRevision) { mutableStateOf<List<String?>>(listOf(null)) }
    // Gaps in an earlier page still affect this query after skipping empty pages
    // or navigating to a different page of valid matches.
    var partialHistory by remember(query, redactionRevision) { mutableStateOf(false) }
    val pageStart = pageStarts.last()
    var attempt by remember { mutableStateOf(0) }
    // Invalidate old rows before the next search starts. A tap during debounce must
    // never send a message ID paired with a different query or a recalled result.
    var contents by remember(query, pageStart, attempt, redactionRevision) {
        mutableStateOf(ChatHistorySearchPage(emptyList()))
    }
    var failed by remember(query, pageStart, attempt, redactionRevision) { mutableStateOf(false) }

    val list = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(list, keyboard) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) keyboard?.hide() }
    }
    LaunchedEffect(query, pageStart, attempt, redactionRevision) {
        list.requestScrollToItem(0)
        if (!query.canSearch) return@LaunchedEffect
        if (query.highlightedEvents?.isEmpty() == true) {
            contents = ChatHistorySearchPage(emptyList(), complete = true)
            return@LaunchedEffect
        }
        delay(250)
        var cursor = pageStart
        var skipped = 0
        val visited = pageStarts.toMutableSet()
        try {
            while (true) {
                val page = search(query, cursor).first { update ->
                    contents = update.copy(examined = skipped + update.examined, complete = false)
                    update.complete
                }
                if (page.partial) partialHistory = true
                val next = page.nextCursor
                // A damaged or invalidated cursor can loop through several cached pages.
                // Detect cycles without limiting the number of legitimate matches.
                if (next != null) check(visited.add(next))
                if (page.matches.isNotEmpty() || next == null) {
                    contents = page.copy(examined = skipped + page.examined)
                    break
                }
                cursor = next
                skipped += page.examined
                yield()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            contents = ChatHistorySearchPage(emptyList())
            failed = true
        }
    }

    val status = when {
        failed -> stringResource(if (includeOlder) Res.string.history_filter_failed else Res.string.history_search_failed)
        !query.canSearch -> stringResource(
            if (includeOlder) Res.string.history_filter_scope else Res.string.history_search_local,
        )
        !contents.complete -> stringResource(
            if (includeOlder) Res.string.history_filter_scanning else Res.string.history_search_scanning,
            contents.examined.toString(),
        )
        partialHistory -> stringResource(Res.string.before_join_partial)
        contents.matches.isEmpty() -> stringResource(
            if (includeOlder) Res.string.history_filter_empty else Res.string.history_search_empty,
        )
        else -> null
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            AppSearchField(
                value = input,
                onValueChange = { if (it.length <= 4096) input = it },
                label = stringResource(Res.string.history_search_hint),
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            )
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (documents != null) item("documents") {
                    // Keep an in-flight policy change or upload alive when this row scrolls off screen.
                    val container = LocalPinnableContainer.current
                    DisposableEffect(container) {
                        val handle = container?.pin()
                        onDispose { handle?.release() }
                    }
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        GroupDocumentPanel(documents, onDismiss)
                    }
                }
                if (filtersAvailable) item("filters") {
                    SettingsGroup {
                        if (!initial.announcementsOnly && initial.filter == ChatHistoryFilter.ALL) SettingsChoice(
                            title = stringResource(Res.string.history_filter_title),
                            icon = SettingsIcon.SEARCH,
                            options = ChatHistoryFilter.entries.map { stringResource(it.labelResource()) },
                            selectedIndex = filter.ordinal,
                            onSelect = { index -> ChatHistoryFilter.entries.getOrNull(index)?.let { filter = it } },
                        )
                        AppSwitchItem(
                            title = stringResource(Res.string.history_filter_include_older),
                            summary = "",
                            checked = includeOlder,
                            onCheckedChange = { includeOlder = it },
                        )
                    }
                }
                if (status != null) item("status") {
                    AppText(
                        status, style = RinloType.detail,
                        color = if (failed) LocalRinloColors.current.error else LocalRinloColors.current.muted,
                        modifier = Modifier.padding(horizontal = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                items(contents.matches, key = { "hit:${it.eventId ?: it.id}" }, contentType = { "hit" }) { message ->
                    AppCard(Modifier.fillMaxWidth()) {
                        Box(Modifier.padding(4.dp)) {
                            HistorySearchResult(message, query, senderName(message), cachedThumbnail,
                                groupDocument = documents != null) { onSelect(message, query) }
                        }
                    }
                }
                if (failed) item("retry") {
                    AppButton(stringResource(Res.string.host_retry), { attempt++ }, modifier = Modifier.fillMaxWidth())
                }
                val next = contents.nextCursor.takeIf { contents.complete }
                val starts = pageStarts
                if (starts.size > 1 || next != null) item("pages") {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val stack = maxWidth < 300.dp * LocalDensity.current.fontScale
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            maxItemsInEachRow = if (stack) 1 else 2,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (starts.size > 1) AppButton(
                                stringResource(Res.string.history_search_previous),
                                { pageStarts = starts.dropLast(1) }, modifier = Modifier.weight(1f),
                                primary = false, compact = true,
                            )
                            if (next != null) AppButton(
                                stringResource(Res.string.history_search_more),
                                { pageStarts = starts + next }, modifier = Modifier.weight(1f), compact = true,
                            )
                        }
                    }
                }
            }
        }
    }
}
