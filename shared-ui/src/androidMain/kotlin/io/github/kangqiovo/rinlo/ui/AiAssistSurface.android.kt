package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.ai_assist
import io.github.kangqiovo.rinlo.ui.resources.ai_auto_stop
import io.github.kangqiovo.rinlo.ui.resources.ai_panel_collapsed
import io.github.kangqiovo.rinlo.ui.resources.ai_panel_expanded
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbar
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbarDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal actual fun AiAssistSurface(expanded: Boolean, content: @Composable () -> Unit) {
    val backdrop = LocalPageBackdrop.current
    if (backdrop == null) {
        AppCard(Modifier.fillMaxWidth(), content)
        return
    }
    val colors = LocalRinloColors.current
    val glass = LocalRinloAppearance.current.glass
    val alpha by animateFloatAsState(if (expanded) 0.88f else 0.68f, tween(205), label = "assistGlass")
    GlassFloatingToolbar(
        modifier = Modifier.fillMaxWidth(),
        backdrop = backdrop,
        cornerRadius = 24.dp,
        outSidePadding = PaddingValues(0.dp),
        style = GlassDefaults.style(isDark = colors.background.luminance() < 0.5f),
        material = glass.material(DockMaterial, colors.background),
        fill = colors.panel.copy(alpha = alpha),
        stroke = glass.stroke(GlassFloatingToolbarDefaults.stroke()),
    ) { content() }
}

@Composable
internal actual fun AiAssistHeader(
    modifier: Modifier, expanded: Boolean, summary: String,
    toggle: () -> Unit, stop: (() -> Unit)?,
) {
    val colors = LocalRinloColors.current
    val rotation by animateFloatAsState(if (expanded) 90f else -90f, tween(200), label = "assistChevron")
    val description = stringResource(if (expanded) Res.string.ai_panel_expanded else Res.string.ai_panel_collapsed)
    Column(modifier.fillMaxWidth().padding(top = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(32.dp, 4.dp).background(colors.muted.copy(alpha = 0.45f), CircleShape))
        Row(
            Modifier.fillMaxWidth().padding(end = if (stop == null) 0.dp else 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicComponent(
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                    stateDescription = description
                    if (expanded) collapse { toggle(); true } else expand { toggle(); true }
                },
                title = stringResource(Res.string.ai_assist),
                summary = summary,
                startAction = {
                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.Ai), null, Modifier.size(22.dp), colors.primary)
                },
                endActions = {
                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward), null,
                        Modifier.size(18.dp).rotate(rotation), colors.muted)
                },
                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
                onClick = toggle,
                role = Role.Button,
            )
            if (stop != null) AppButton(
                label = stringResource(Res.string.ai_auto_stop), onClick = stop, compact = true, primary = false,
            )
        }
    }
}
