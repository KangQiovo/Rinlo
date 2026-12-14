package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ProfileSearchPage(
    route: MomentsRoute.Search, state: MomentsUiState, onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader, modifier: Modifier, active: Boolean,
) {
    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    var input by remember { mutableStateOf(route.query) }
    val query = input.trim()
    val pending = query != route.query
    val dispatch by rememberUpdatedState(onAction)
    val results = state.profilePosts
    LaunchedEffect(Unit) {
        if (active && route.query.isEmpty()) requester.requestFocus()
    }
    fun search() {
        if (active && (pending || state.issue != null)) {
            dispatch(MomentsAction.Search(state.ownUserId, route, query))
        }
    }
    LaunchedEffect(query, route, active) {
        if (!pending || !active) return@LaunchedEffect
        if (query.isNotEmpty()) delay(350)
        search()
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppSearchField(
            input,
            { next ->
                if (next.length > 240) return@AppSearchField
                val clean = if (next.none(Char::isISOControl)) next
                    else next.map { if (it.isISOControl()) ' ' else it }.joinToString("")
                if (clean.count { !it.isLowSurrogate() } <= 120) input = clean
            },
            stringResource(Res.string.moments_search_hint),
            Modifier.fillMaxWidth().focusRequester(requester),
            onSubmit = { focus.clearFocus(); search() },
        )
        if (query.isEmpty()) return@Column
        if (pending || results.loading && results.items.isEmpty()) {
            DelayedPageContent { AppProgress(Modifier.size(30.dp).align(Alignment.CenterHorizontally)) }
            return@Column
        }
        val list = rememberLazyListState()
        LaunchedEffect(list) {
            list.interactionSource.interactions.collect { if (it is DragInteraction.Start) focus.clearFocus() }
        }
        LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (results.items.isEmpty() && state.issue == null) item {
                AppCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AppText(stringResource(Res.string.moments_search_empty))
                        AppText(stringResource(Res.string.moments_search_again), style = RinloType.detail,
                            color = LocalRinloColors.current.muted)
                    }
                }
            }
            items(results.items, key = { it.id }) { post ->
                ProfileSearchResult(post, query, loadImage) {
                    if (active && input.trim() == route.query) {
                        focus.clearFocus()
                        onAction(MomentsAction.Open(MomentsRoute.Post(post.id)))
                    }
                }
            }
            if (results.loading) item { AppProgress(Modifier.size(28.dp)) }
            else if (state.issue != null || results.hasMore) item {
                AppButton(
                    stringResource(if (state.issue != null) Res.string.host_retry else Res.string.moments_load_more),
                    onClick = { if (results.hasMore) onAction(MomentsAction.LoadMore) else search() },
                    modifier = Modifier.fillMaxWidth(), primary = false,
                )
            }
        }
    }
}

@Composable
private fun ProfileSearchResult(
    post: MomentsPost, query: String, loadImage: MomentsImageLoader, onOpen: () -> Unit,
) {
    val colors = LocalRinloColors.current
    val snippet = remember(post, query) {
        val body = momentsShareText(post.text, post.mentionNames)
        val text = listOfNotNull(body, post.publishRegion, post.location?.coordinates)
            .firstOrNull { it.contains(query, ignoreCase = true) } ?: body
        val hit = text.indexOf(query, ignoreCase = true).coerceAtLeast(0)
        var start = (hit - 20).coerceAtLeast(0)
        if (start < text.length) while (start > 0 && text.insideGlyph(start)) start--
        var end = (hit + query.length + 80).coerceAtMost(text.length)
        while (end < text.length && text.insideGlyph(end)) end++
        (if (start > 0) "…" else "") + text.substring(start, end).replace('\n', ' ').replace('\r', ' ') +
            (if (end < text.length) "…" else "")
    }
    AppCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .clickable(role = Role.Button, onClickLabel = stringResource(Res.string.moments_post), onClick = onOpen)
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            post.attachments.firstOrNull()?.let { media ->
                MomentsImageView(
                    if (media.kind == MomentsMediaKind.VIDEO) "cover:" + media.id else media.id,
                    stringResource(media.kind.label()), loadImage, Modifier.size(56.dp),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppText(formatTimeWithSeconds(post.createdAt), style = RinloType.caption, color = colors.muted)
                if (snippet.isNotBlank()) AppText(highlightedHistoryText(snippet, query),
                    style = RinloType.body.copy(color = colors.content), maxLines = 3, overflow = TextOverflow.Ellipsis)
                post.repost?.let { original ->
                    AppText(stringResource(Res.string.moments_repost_author,
                        accountDisplayName(original.author.nickname, original.author.userId)),
                        style = RinloType.detail, color = colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
