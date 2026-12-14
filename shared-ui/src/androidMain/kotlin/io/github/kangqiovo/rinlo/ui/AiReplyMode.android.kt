package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRowDefaults

@Composable
internal actual fun AiSegmentedTabs(tabs: List<String>, secondSelected: Boolean, onSelect: (Boolean) -> Unit) {
    val selected = if (secondSelected) 1 else 0
    val modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
    val height = with(LocalDensity.current) { maxOf(48.dp, 24.sp.toDp() + 16.dp) }
    val backdrop = LocalPageBackdrop.current
    if (backdrop != null) {
        val glass = LocalRinloAppearance.current.glass
        GlassSegmentedTabRow(
            tabs = tabs,
            selectedIndex = selected,
            onSelect = { onSelect(it == 1) },
            backdrop = backdrop,
            modifier = modifier,
            height = height,
            material = glass.material(GlassSegmentedTabRowDefaults.material(), LocalRinloColors.current.background),
            stroke = glass.stroke(GlassSegmentedTabRowDefaults.stroke()),
        )
    } else {
        TabRowWithContour(
            tabs = tabs,
            selectedTabIndex = selected,
            onTabSelected = { onSelect(it == 1) },
            modifier = modifier,
            height = height,
        )
    }
}
