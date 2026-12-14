package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.tab_with_unread_count
import io.github.kangqiovo.rinlo.ui.resources.tablet_rail_collapse
import io.github.kangqiovo.rinlo.ui.resources.tablet_rail_expand
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailDefaults
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.NavigationRailValue
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.rememberNavigationRailState
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.glassSurface

// A root dialog must dim and block the rail as well as the selected pane. Keep the same
// host across adaptive breakpoints. The inner scaffold still owns bars, insets and blur.
@Composable
internal actual fun AppNavigationHost(content: @Composable () -> Unit) {
    Scaffold(
        containerColor = LocalRinloColors.current.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { content() }
}

private val railVerticalMargin = 8.dp
private val toggleHeight = with(NavigationRailDefaults) {
    IconSize + ExpandedItemContentVerticalPadding * 2 + HeaderSpacing
}

private fun Density.expandedRailSlot() = with(NavigationRailDefaults) {
    ExpandedItemContentVerticalPadding * 2 + maxOf(IconSize, ExpandedLabelFontSize.toDp() * 1.35f)
}

private fun Density.collapsedRailSlot() = with(NavigationRailDefaults) {
    ItemVerticalPadding * 2 + IconSize + CollapsedIndicatorVerticalPadding * 2 +
        IconTextSpacing + LabelFontSize.toDp() * 1.35f
}

@Composable
internal actual fun minimumTabletRailHeight(): Dp = with(LocalDensity.current) {
    // Both states need to fit before showing the toggle. Otherwise collapsing the rail can
    // strand the last destination below the fold, even in the absence of a keyboard.
    (railVerticalMargin + NavigationRailDefaults.VerticalPadding + toggleHeight) * 2 +
        maxOf(expandedRailSlot(), collapsedRailSlot()) * LocalMemberFeatures.current.homeTabs().size
}

@Composable
internal actual fun AppTabletNavigation(
    selected: HomeTab,
    badges: HomeBadgeCounts,
    onSelect: (HomeTab) -> Unit,
) {
    val colors = LocalRinloColors.current
    val appearance = LocalRinloAppearance.current
    val glass = appearance.navigationStyle == RinloNavigationStyle.GLASS
    val labels = appearance.navigation
    val state = rememberNavigationRailState(
        if (labels == RinloNavigationLabels.ICONS) NavigationRailValue.Collapsed else NavigationRailValue.Expanded,
    )
    LaunchedEffect(labels) {
        if (labels == RinloNavigationLabels.ICONS) state.collapse()
    }
    val backdrop = rememberLayerBackdrop(backgroundColor = colors.background)
    val corners = RoundedCornerShape(20.dp)
    val density = LocalDensity.current
    val defaults = NavigationRailDefaults
    val destinations = LocalMemberFeatures.current.homeTabs()
    val titles = destinations.map { stringResource(it.titleRes) }
    val measurer = rememberTextMeasurer()
    val labelWidth = remember(titles, measurer, labels, density) {
        if (labels == RinloNavigationLabels.ICONS) 0.dp else with(density) {
            val style = TextStyle(fontSize = defaults.ExpandedLabelFontSize, fontWeight = FontWeight.Medium)
            titles.maxOf { measurer.measure(it, style = style, maxLines = 1).size.width }.toDp()
        }
    }
    val labelAndIconWidth = (defaults.ExpandedItemHorizontalMargin + defaults.ExpandedItemContentHorizontalPadding) * 2 +
        defaults.IconSize + defaults.ExpandedItemIconTextSpacing + labelWidth + 4.dp
    val collapsedWidth = (labelWidth * 0.75f + 12.dp).coerceIn(defaults.MinWidth, 128.dp)
    val itemHeight by animateDpAsState(
        if (state.isExpanded) density.expandedRailSlot() else density.collapsedRailSlot(),
        label = "tablet rail items",
    )
    BoxWithConstraints(
        modifier = Modifier.fillMaxHeight().windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical),
        ).padding(horizontal = if (glass) 10.dp else 0.dp, vertical = railVerticalMargin),
        contentAlignment = Alignment.CenterStart,
    ) {
        val expandedWidth = labelAndIconWidth.coerceIn(190.dp, minOf(defaults.ExpandedWidth, maxWidth - 360.dp))
        // In landscape the keyboard can leave enough height for the tabs but not for
        // the header and its counterweight. Keep the width and the expansion state.
        val tabsHeight = defaults.VerticalPadding * 2 + itemHeight * destinations.size
        val typingCompact = imeOccupiesSpace() && maxHeight < tabsHeight + toggleHeight * 2
        val minimum = tabsHeight + toggleHeight
        val balance = (maxHeight - minimum).coerceIn(0.dp, toggleHeight)
        if (glass) Box(Modifier.matchParentSize().layerBackdrop(backdrop).background(colors.background))
        val surface = if (glass) {
            glassSurface(backdrop, GlassPopupDefaults.visuals(
                material = appearance.glass.material(GlassPopupDefaults.material(), colors.background),
                stroke = appearance.glass.stroke(GlassPopupDefaults.stroke()),
            ))(corners)
        } else Modifier
        val tabs: @Composable () -> Unit = {
            destinations.forEachIndexed { index, tab ->
                val count = badges.count(tab)
                val label = titles[index]
                val showLabel = labels == RinloNavigationLabels.ALWAYS ||
                    labels == RinloNavigationLabels.SELECTED && tab == selected
                val description = if (count > 0) stringResource(Res.string.tab_with_unread_count, label, count) else null
                NavigationRailItem(
                    selected = tab == selected,
                    onClick = { onSelect(tab) },
                    icon = tab.icon,
                    label = if (showLabel) label else "",
                    modifier = Modifier.semantics {
                        if (!showLabel) contentDescription = label
                        if (description != null) stateDescription = description
                    },
                    badge = if (count > 0) ({ NavigationCountBadge(count) }) else null,
                )
            }
        }
        val color = if (glass) Color.Transparent else colors.background
        if (typingCompact) {
            NavigationRail(
                expanded = state.isExpanded,
                modifier = Modifier.height(tabsHeight.coerceAtMost(maxHeight)).then(surface),
                color = color,
                showDivider = false,
                defaultWindowInsetsPadding = false,
                minWidth = collapsedWidth,
                expandedWidth = expandedWidth,
            ) { tabs() }
        } else {
            NavigationRail(
                state = state,
                modifier = Modifier.height((minimum + balance).coerceAtMost(maxHeight)).then(surface),
                color = color,
                showDivider = false,
                defaultWindowInsetsPadding = false,
                minWidth = collapsedWidth,
                expandedWidth = expandedWidth,
                expandContentDescription = stringResource(Res.string.tablet_rail_expand),
                collapseContentDescription = stringResource(Res.string.tablet_rail_collapse),
            ) {
                tabs()
                Spacer(Modifier.height(balance))
            }
        }
    }
}
