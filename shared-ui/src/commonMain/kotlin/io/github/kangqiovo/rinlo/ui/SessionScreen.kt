package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.delay
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.auth_waiting
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun RinloFrame(
    title: String,
    onBack: (() -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    content: @Composable (topPadding: Dp) -> Unit,
) {
    AppScaffold(
        topBar = {
            AppTopBar(title, onBack = onBack, actionLabel = actionLabel, onAction = onAction,
                trailingContent = trailingContent)
        },
    ) { insets ->
        val direction = LocalLayoutDirection.current
        Box(
            Modifier.fillMaxSize()
                .padding(
                    start = insets.calculateStartPadding(direction),
                    end = insets.calculateEndPadding(direction),
                    bottom = insets.calculateBottomPadding(),
                )
                .consumeWindowInsets(insets),
        ) {
            content(insets.calculateTopPadding())
        }
    }
}

/** Stable across storage, restore and sync. Keep account data out of this composition. */
@Composable
fun SessionLoadingOverlay(status: String, showProgressLabel: Boolean = false) {
    var slow by remember(status) { mutableStateOf(false) }
    LaunchedEffect(status, showProgressLabel) {
        if (showProgressLabel) {
            delay(4_000L)
            slow = true
        }
    }
    val colors = LocalRinloColors.current
    AppSurface(modifier = Modifier.fillMaxSize(), color = colors.background) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().safeDrawingPadding(),
            contentAlignment = Alignment.Center,
        ) {
            val roomForLabel = maxHeight >= 152.dp
            val compact = maxHeight < 244.dp || maxWidth < 200.dp
            val showMark = maxHeight >= 112.dp && maxWidth >= 64.dp
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
            ) {
                if (showMark) {
                    AppSurface(
                        modifier = Modifier.size(if (compact) 52.dp else 80.dp),
                        shape = PanelShape,
                        color = colors.primary,
                    ) {
                        AppIcon(RinloBrandMark, modifier = Modifier.fillMaxSize(), tint = colors.onPrimary)
                    }
                }
                if (!compact) AppText("Rinlo", style = RinloType.display)
                val label = if (showProgressLabel && slow && !compact) stringResource(Res.string.auth_waiting, status)
                    else status
                AppProgress(Modifier.semantics(mergeDescendants = true) {
                    contentDescription = label
                    liveRegion = LiveRegionMode.Polite
                })
                if (showProgressLabel && roomForLabel) {
                    AppText(
                        label,
                        // The progress indicator already announces this exact status.
                        modifier = Modifier.widthIn(max = 360.dp).padding(horizontal = 16.dp).clearAndSetSemantics {},
                        style = RinloType.detail.copy(textAlign = TextAlign.Center), color = colors.muted,
                    )
                }
            }
        }
    }
}

@Composable
fun SessionScreen(
    title: String,
    detail: String,
    busy: Boolean,
    accountLabel: String?,
    issue: String?,
    actionLabel: String?,
    onAction: () -> Unit,
    topPadding: Dp = 0.dp,
) {
    val colors = LocalRinloColors.current
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 24.dp, top = topPadding + 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppText(
                title,
                style = RinloType.title,
                modifier = Modifier.semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                },
            )
            AppText(detail, color = colors.muted)
            if (busy) AppProgress(Modifier.fillMaxWidth())
            if (!accountLabel.isNullOrBlank()) AppText(accountLabel, style = RinloType.section)
            if (issue != null && !busy) AuthFailureNotice(issue)
            if (actionLabel != null) AppButton(actionLabel, onAction, modifier = Modifier.fillMaxWidth())
        }
    }
}
