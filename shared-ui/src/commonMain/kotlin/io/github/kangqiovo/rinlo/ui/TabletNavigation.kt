package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun TabletNavigationLayout(
    selected: HomeTab,
    badges: HomeBadgeCounts,
    onSelect: (HomeTab) -> Unit,
    content: @Composable (Dp, Boolean) -> Unit,
) {
    val background = LocalRinloColors.current.background
    val railState = rememberSaveableStateHolder()
    AppNavigationHost {
        // Apply side cutouts once, before choosing either breakpoint. Otherwise the rail and
        // its sibling scaffold each reserve the same landscape navigation bar or cutout.
        BoxWithConstraints(Modifier.fillMaxSize().background(background)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            val safeHeight = maxHeight - with(LocalDensity.current) { (bars.getTop(this) + bars.getBottom(this)).toDp() }
            // Keep this decision independent of the keyboard so focus never moves to a new pane.
            val useRail = maxWidth >= 600.dp && safeHeight >= minimumTabletRailHeight()
            Row(Modifier.fillMaxSize()) {
                if (useRail) railState.SaveableStateProvider("rail") {
                    AppTabletNavigation(selected, badges, onSelect)
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                    // The expanded rail consumes part of the window. Split only the measured content pane.
                    content(maxWidth, useRail)
                }
            }
        }
    }
}

@Composable
internal expect fun AppNavigationHost(content: @Composable () -> Unit)

@Composable
internal expect fun minimumTabletRailHeight(): Dp

@Composable
internal expect fun AppTabletNavigation(
    selected: HomeTab,
    badges: HomeBadgeCounts,
    onSelect: (HomeTab) -> Unit,
)
