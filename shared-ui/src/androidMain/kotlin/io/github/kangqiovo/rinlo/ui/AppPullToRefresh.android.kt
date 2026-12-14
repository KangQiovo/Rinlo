package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.pull_refresh_action
import io.github.kangqiovo.rinlo.ui.resources.pull_refresh_pull
import io.github.kangqiovo.rinlo.ui.resources.pull_refresh_release
import io.github.kangqiovo.rinlo.ui.resources.pull_refresh_running
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.PullToRefresh

@Composable
internal actual fun AppPullToRefresh(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier,
    topContentPadding: Dp,
    canRefresh: Boolean,
    content: @Composable () -> Unit,
) {
    val actionLabel = stringResource(Res.string.pull_refresh_action)
    val pullLabel = stringResource(Res.string.pull_refresh_pull)
    val releaseLabel = stringResource(Res.string.pull_refresh_release)
    val loadingLabel = stringResource(Res.string.pull_refresh_running)
    val acceptsRequest by rememberUpdatedState(canRefresh && !isRefreshing)
    val request by rememberUpdatedState(onRefresh)
    // miuix 0.9.5-rc06 starts its indicator before calling onRefresh and has no enabled
    // parameter. Stop only unused downward drag at the list's top while unavailable.
    // Keep the list mounted across state changes so its position and draft fields survive.
    val gate = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (!acceptsRequest && source == NestedScrollSource.UserInput && available.y > 0f) {
                    Offset(0f, available.y)
                } else Offset.Zero
        }
    }
    val requestRefresh = {
        if (acceptsRequest) {
            request()
            true
        } else {
            false
        }
    }

    PullToRefresh(
        isRefreshing = isRefreshing,
        onRefresh = { requestRefresh() },
        modifier = modifier.semantics {
            // The animated label is drawn by miuix and has no separate TalkBack node.
            if (isRefreshing) stateDescription = loadingLabel
            if (canRefresh && !isRefreshing) {
                customActions = listOf(CustomAccessibilityAction(actionLabel, requestRefresh))
            }
        },
        contentPadding = PaddingValues(top = topContentPadding),
        // All pages use the native indicator, size, colour and animation.
        refreshTexts = listOf(
            pullLabel,
            releaseLabel,
            loadingLabel,
            // The native completion motion runs after both success and failure.
            "",
        ),
    ) {
        Box(Modifier.nestedScroll(gate), propagateMinConstraints = true) { content() }
    }
}
