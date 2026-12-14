package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun ReportPresenceViewport(
    actions: RinloPresenceActions?,
    active: Boolean,
    listState: LazyListState,
    usersByRow: Map<String, String>,
    topPadding: Dp,
    bottomPadding: Dp,
) {
    if (actions == null || !active) return
    val source = remember(actions.ownerKey, listState) { Any() }
    val latestUsers by rememberUpdatedState(usersByRow)
    val latestReport by rememberUpdatedState(actions.onVisibleUsers)
    val density = LocalDensity.current
    val topInset by rememberUpdatedState(with(density) { topPadding.roundToPx() })
    val bottomInset by rememberUpdatedState(with(density) { bottomPadding.roundToPx() })
    val minimumVisible by rememberUpdatedState(with(density) { 24.dp.roundToPx() })
    DisposableEffect(source) {
        onDispose { actions.onVisibleUsers(source, emptySet()) }
    }
    LaunchedEffect(source) {
        snapshotFlow {
            val viewport = listState.layoutInfo
            val start = viewport.viewportStartOffset + topInset
            val end = viewport.viewportEndOffset - bottomInset
            viewport.visibleItemsInfo.mapNotNullTo(mutableSetOf()) { row ->
                val visiblePixels = minOf(row.offset + row.size, end) - maxOf(row.offset, start)
                val key = row.key as? String ?: return@mapNotNullTo null
                if (row.size > 0 && visiblePixels >= minOf(minimumVisible, row.size)) latestUsers[key] else null
            }
        }.collect { latestReport(source, it) }
    }
}
