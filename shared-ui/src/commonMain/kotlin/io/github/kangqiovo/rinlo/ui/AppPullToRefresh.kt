package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Hosts a scrollable page, including its empty state. The caller keeps [isRefreshing] in
 * sync with the refresh requested by [onRefresh]. [topContentPadding] offsets the indicator
 * below an overlapping header. Apply the same inset to the scrollable page separately.
 */
@Composable
internal expect fun AppPullToRefresh(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    topContentPadding: Dp = 0.dp,
    canRefresh: Boolean = true,
    content: @Composable () -> Unit,
)

/**
 * Admin and update pages can load on entry, on a timer or in response to a gesture. Only the
 * gesture should pull the content down. Other loads can show a non-layout-changing indicator.
 */
@Composable
internal fun PageWithRefresh(
    loading: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier,
    topContentPadding: Dp,
    canRefresh: Boolean,
    showLoading: Boolean = true,
    content: @Composable () -> Unit,
) {
    var requested by remember { mutableStateOf(false) }
    LaunchedEffect(requested, loading) {
        if (requested && !loading) requested = false
    }
    AppPullToRefresh(
        isRefreshing = requested && loading,
        onRefresh = { requested = true; onRefresh() },
        modifier = modifier,
        topContentPadding = topContentPadding,
        canRefresh = canRefresh && !loading,
    ) {
        Box(Modifier.fillMaxSize()) {
            content()
            if (loading && !requested && showLoading) DelayedPageContent {
                AppProgress(Modifier.align(Alignment.TopCenter).padding(top = topContentPadding + 4.dp).size(36.dp))
            }
        }
    }
}
