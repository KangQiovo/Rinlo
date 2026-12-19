package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.AndroidDownloadSource
import io.github.kangqiovo.rinlo.session.DomesticMirror
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.window.WindowListPopup

@Composable
internal actual fun UpdateMenuButton(active: Boolean, choose: (UpdatePanel) -> Unit) {
    TopBarMenuButton(active, stringResource(Res.string.update_menu),
        stringResource(Res.string.app_update_history), SettingsIcon.APP_UPDATE, { choose(UpdatePanel.HISTORY) },
        stringResource(Res.string.update_source), SettingsIcon.SERVICES, { choose(UpdatePanel.SOURCE) })
}

@Composable
internal actual fun CoverEditButton(enabled: Boolean, onClick: () -> Unit) {
    val click = { if (enabled) onClick() }
    val symbol: @Composable () -> Unit = {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Edit),
            contentDescription = stringResource(Res.string.photo_preview_edit),
            tint = LocalRinloColors.current.content.copy(alpha = if (enabled) 1f else .45f),
        )
    }
    if (LocalPageBackdrop.current != null) GlassIconButton(onClick = click) { symbol() }
    else IconButton(onClick = click, minWidth = 48.dp, minHeight = 48.dp) { symbol() }
}

@Composable
internal actual fun CoverMenuButton(enabled: Boolean, onReplace: () -> Unit, onRemove: () -> Unit) {
    TopBarMenuButton(enabled, stringResource(Res.string.moments_banner_menu),
        stringResource(Res.string.moments_banner_replace), SettingsIcon.EDIT, onReplace,
        stringResource(Res.string.moments_banner_remove), SettingsIcon.DELETE, onRemove, destructive = true)
}

@Composable
private fun TopBarMenuButton(
    active: Boolean, label: String,
    first: String, firstIcon: SettingsIcon, firstAction: () -> Unit,
    second: String, secondIcon: SettingsIcon, secondAction: () -> Unit,
    destructive: Boolean = false,
) {
    var open by remember(active) { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(Rect.Zero) }
    val backdrop = LocalPageBackdrop.current
    val colors = LocalRinloColors.current
    val symbol: @Composable () -> Unit = {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
            contentDescription = label,
            tint = colors.content.copy(alpha = if (active) 1f else .45f),
        )
    }
    fun select(action: () -> Unit) {
        if (!active || !open) return
        open = false
        action()
    }
    val base = if (maxOf(first.length, second.length) > 8) 224 else 176
    val menuWidth = (base * LocalDensity.current.fontScale).coerceIn(176f, 288f).dp
    val rows: @Composable () -> Unit = {
        SettingsRow(first, icon = firstIcon, showArrow = false, onClick = { select(firstAction) })
        SettingsRow(second, icon = secondIcon, destructive = destructive,
            showArrow = false, onClick = { select(secondAction) })
    }
    Box(Modifier.onGloballyPositioned { anchor = it.boundsInWindow() }) {
        val click = { open = active && !open }
        if (backdrop != null) {
            GlassIconButton(onClick = click) { symbol() }
            val glass = LocalRinloAppearance.current.glass
            GlassPopup(
                show = open, onDismissRequest = { open = false },
                anchorBounds = anchor, backdrop = backdrop, sizing = GlassPopupSizing(minWidth = menuWidth),
                visuals = GlassPopupDefaults.visuals(
                    material = glass.material(GlassPopupDefaults.material(), colors.panel),
                    stroke = glass.stroke(GlassPopupDefaults.stroke()),
                ),
            ) { rows() }
        } else {
            IconButton(onClick = click, minWidth = 48.dp, minHeight = 48.dp) { symbol() }
            WindowListPopup(
                show = open, onDismissRequest = { open = false },
                alignment = PopupPositionProvider.Align.End, minWidth = 168.dp,
            ) {
                Column(Modifier.width(menuWidth).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                    rows()
                }
            }
        }
    }
}

@Composable
internal actual fun UpdateSourceOptions(
    state: AppUpdateState,
    onSelect: (AndroidDownloadSource, String?) -> Unit,
) {
    val current = (state.candidate ?: state.downloadOffer)?.asset
    val asset = remember(current, state.releases) {
        current ?: state.releases.asSequence().flatMap { it.assets.asSequence() }
            .firstOrNull { it.canTryDomestic && it.domesticRegions.isNotEmpty() }
    }
    val regions = asset?.domesticRegions.orEmpty()
    if (asset?.publicTag != null) {
        // The sheet already scrolls. Keep all public routes in that same scroll
        // surface so a tap on a host always selects it, even on a short display.
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            val domestic = AndroidDownloadSource.DOMESTIC
            if (asset.canTryDomestic) {
                val chosen = state.source == domestic
                val selected = state.domesticRegion?.takeIf { regions[it].selectable() }
                AppSectionTitle(stringResource(Res.string.update_public_routes))
                AppText(stringResource(Res.string.update_public_routes_detail),
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                    style = RinloType.detail, color = LocalRinloColors.current.muted)
                SourceOption(stringResource(Res.string.update_regions_auto), null, chosen && selected == null,
                    !state.busy) { onSelect(domestic, null) }
                for ((host, status) in regions) {
                    SourceOption(host, if (status.selectable()) null else stringResource(Res.string.update_domestic_missing),
                        chosen && selected == host, !state.busy && status.selectable()) { onSelect(domestic, host) }
                }
                AppSectionTitle(stringResource(Res.string.update_other_routes))
            }
            for (source in listOf(AndroidDownloadSource.GITHUB, AndroidDownloadSource.RINLO, AndroidDownloadSource.PROXY)) {
                if (!state.supportsSource(source)) continue
                val detail = if (source == AndroidDownloadSource.GITHUB) Res.string.update_public_github
                    else source.description(state)
                SourceOption(stringResource(source.label), stringResource(detail), state.source == source,
                    !state.busy) { onSelect(source, null) }
            }
        }
        return
    }
    var expanded by remember(state.source) { mutableStateOf(state.source == AndroidDownloadSource.DOMESTIC) }
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        for (source in listOf(AndroidDownloadSource.DOMESTIC, AndroidDownloadSource.RINLO,
            AndroidDownloadSource.PROXY, AndroidDownloadSource.GITHUB)) {
            val chosen = state.source == source
            val available = !state.busy && state.supportsSource(source)
            // A legacy, configured single bucket has no regional selector.
            if (source == AndroidDownloadSource.DOMESTIC && (regions.isNotEmpty() || !state.supportsSource(source))) {
                val selectedRegion = state.domesticRegion?.takeIf { regions[it].selectable() }
                BasicComponent(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics { selected = chosen },
                    title = stringResource(source.label),
                    summary = when {
                        !state.supportsSource(source) -> stringResource(source.description(state))
                        chosen -> regionLabel(selectedRegion)
                        else -> stringResource(Res.string.update_regions_choose, regions.size.toString())
                    },
                    insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                    endActions = { PresenceChevron(expanded) },
                    role = Role.Button, enabled = !state.busy,
                    onClick = { if (!state.busy) expanded = !expanded },
                )
                AnimatedVisibility(visible = expanded) {
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp)) {
                        if (state.supportsSource(source)) {
                            SourceOption(regionLabel(null), stringResource(Res.string.update_regions_order),
                                chosen && selectedRegion == null, available) { onSelect(source, null) }
                        }
                        for ((code, status) in regions) {
                            val detail = when (status) {
                                DomesticMirror.AVAILABLE -> Res.string.update_region_ready
                                DomesticMirror.UNCHECKED -> Res.string.update_region_pending
                                else -> Res.string.update_domestic_missing
                            }
                            SourceOption(regionLabel(code), stringResource(detail), chosen && selectedRegion == code,
                                available && status.selectable()) {
                                onSelect(source, code)
                            }
                        }
                        if (!state.supportsSource(source)) {
                            AppText(stringResource(Res.string.update_regions_none),
                                Modifier.fillMaxWidth().padding(end = 8.dp, bottom = 8.dp),
                                style = RinloType.detail, color = LocalRinloColors.current.muted)
                        }
                    }
                }
                AnimatedVisibility(visible = expanded) { AppSectionTitle(stringResource(Res.string.update_other_routes)) }
            } else {
                SourceOption(stringResource(source.label), stringResource(source.description(state)),
                    chosen, available) { onSelect(source, null) }
            }
        }
    }
}

@Composable
private fun SourceOption(title: String, summary: String?, chosen: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    BasicComponent(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics { selected = chosen },
        title = title,
        summary = summary,
        insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
        endActions = { RadioButton(chosen, onClick = null, modifier = Modifier.clearAndSetSemantics {}) },
        role = Role.RadioButton,
        enabled = enabled,
        onClick = { if (enabled) onSelect() },
    )
}

@Composable
private fun regionLabel(code: String?) = stringResource(when (code) {
    "cn-hangzhou" -> Res.string.update_region_hangzhou
    "cn-shanghai" -> Res.string.update_region_shanghai
    "cn-beijing" -> Res.string.update_region_beijing
    "cn-shenzhen" -> Res.string.update_region_shenzhen
    "cn-guangzhou" -> Res.string.update_region_guangzhou
    "cn-chengdu" -> Res.string.update_region_chengdu
    "cn-qingdao" -> Res.string.update_region_qingdao
    "cn-zhangjiakou" -> Res.string.update_region_zhangjiakou
    "cn-wulanchabu" -> Res.string.update_region_wulanchabu
    "cn-heyuan" -> Res.string.update_region_heyuan
    "cn-nanjing" -> Res.string.update_region_nanjing
    "cn-fuzhou" -> Res.string.update_region_fuzhou
    "cn-wuhan-lr" -> Res.string.update_region_wuhan
    else -> Res.string.update_regions_auto
})

@Composable
internal actual fun UpdateChannelChoices(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        options.forEachIndexed { index, text ->
            val chosen = index == selected
            BasicComponent(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { this.selected = chosen },
                title = text,
                insideMargin = PaddingValues(start = 48.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                endActions = { RadioButton(chosen, onClick = null, modifier = Modifier.clearAndSetSemantics {}) },
                role = Role.RadioButton,
                onClick = { onSelect(index) },
            )
        }
    }
}
