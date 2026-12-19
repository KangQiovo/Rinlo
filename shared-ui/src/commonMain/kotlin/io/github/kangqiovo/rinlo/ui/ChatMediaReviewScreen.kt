package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** The host retains URI grants. This view receives no account, provider or file identities. */
@Composable
fun ChatMediaReviewScreen(
    count: Int,
    initialIndex: Int,
    failed: (Int) -> Boolean,
    ready: (Int) -> Boolean,
    editable: (Int) -> Boolean,
    onPage: (Int) -> Unit,
    onBack: () -> Unit,
    onRemove: (Int) -> Unit,
    onEdit: (Int) -> Unit,
    onConfirm: () -> Unit,
    thumbnail: @Composable (Int) -> Unit,
    preview: @Composable (Int) -> Unit,
) {
    val colors = LocalRinloColors.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = initialIndex, pageCount = { count })
    val selectedIndex = pager.currentPage
    val strip = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val invalid = (0 until count).firstOrNull(failed)
    val complete = (0 until count).all(ready)
    val stable = !pager.isScrollInProgress
    LaunchedEffect(selectedIndex) {
        onPage(selectedIndex)
        if (strip.layoutInfo.visibleItemsInfo.none { it.index == selectedIndex }) {
            strip.animateScrollToItem((selectedIndex - 1).coerceAtLeast(0))
        }
    }
    RinloFrame(
        title = stringResource(Res.string.chat_media_index, selectedIndex + 1, count),
        onBack = onBack,
        trailingContent = if (count > 1) {
            { ComposerAction(stringResource(Res.string.chat_remove_file), { onRemove(selectedIndex) }, enabled = stable) }
        } else null,
    ) { top ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(top = top)) {
            val compact = maxHeight < 360.dp
            val tile = if (compact) 48.dp else 64.dp
            Column(Modifier.fillMaxSize().padding(bottom = if (compact) 4.dp else 12.dp)) {
                HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f)) { index ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        when {
                            failed(index) -> AppText(stringResource(Res.string.chat_media_unavailable, index + 1),
                                Modifier.padding(16.dp), style = RinloType.detail, color = colors.muted)
                            !ready(index) -> AppProgress(Modifier.fillMaxWidth().padding(horizontal = 24.dp))
                            index == selectedIndex -> preview(index)
                            else -> thumbnail(index)
                        }
                    }
                }
                if (count > 1) LazyRow(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = if (compact) 3.dp else 10.dp),
                    state = strip, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    items(count) { index ->
                        val active = index == selectedIndex
                        val shape = RoundedCornerShape(14.dp)
                        val error = failed(index)
                        val label = if (error) stringResource(Res.string.chat_media_unavailable, index + 1)
                            else stringResource(Res.string.chat_media_index, index + 1, count)
                        Box(
                            Modifier.size(tile).clip(shape).background(colors.panel)
                                .border(if (active) 2.dp else 1.dp, if (active) colors.primary else colors.divider, shape)
                                .clickable(role = Role.Button, onClickLabel = label) { scope.launch { pager.scrollToPage(index) } }
                                .semantics { selected = active }.testTag("chat-media-item-$index")
                                .padding(3.dp).clip(RoundedCornerShape(11.dp)),
                        ) {
                            if (ready(index)) thumbnail(index)
                            AppText(if (error) "!" else (index + 1).toString(), Modifier.align(Alignment.TopEnd)
                                .background(when { error -> colors.errorContainer; active -> colors.primary; else -> colors.panel },
                                    RoundedCornerShape(8.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                style = RinloType.caption, color = when {
                                    error -> colors.onErrorContainer
                                    active -> colors.onPrimary
                                    else -> colors.content
                                })
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (editable(selectedIndex)) ComposerAction(
                        stringResource(Res.string.photo_preview_edit), { onEdit(selectedIndex) },
                        Modifier.weight(1f).testTag("chat-media-edit"), enabled = stable,
                    )
                    if (invalid != null && invalid != selectedIndex) {
                        ComposerAction(stringResource(Res.string.chat_media_check, invalid + 1),
                            { scope.launch { pager.scrollToPage(invalid) } }, Modifier.weight(1.5f), primary = true)
                    } else ComposerAction(stringResource(Res.string.chat_media_confirm, count), onConfirm,
                        Modifier.weight(1.5f).testTag("chat-media-confirm"), enabled = complete && stable, primary = true)
                }
            }
        }
    }
}
