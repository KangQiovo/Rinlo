package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.moments_new
import io.github.kangqiovo.rinlo.ui.resources.moments_search_title
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassFloatingActionButton
import top.yukonga.miuix.kmp.glass.GlassFloatingActionButtonDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.material.GlassColorBlendMode
import top.yukonga.miuix.kmp.material.GlassColorLayer
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassMaterial
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal actual fun MomentsPostLayer(
    modifier: Modifier,
    bottomPadding: Dp,
    active: Boolean,
    search: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = LocalRinloColors.current
    // Only sample the scrolling feed or profile. The scaffold backdrop also contains the button itself.
    val backdrop = if (LocalPageBackdrop.current != null) rememberLayerBackdrop(backgroundColor = colors.background) else null
    Box(modifier) {
        val capture = if (backdrop == null) Modifier else Modifier.layerBackdrop(backdrop)
        Box(Modifier.fillMaxSize().then(capture)) { content() }
        if (!active) return@Box
        val size = 56.dp
        val label = stringResource(if (search) Res.string.moments_search_title else Res.string.moments_new)
        val symbol: @Composable () -> Unit = {
            Icon(
                painter = rememberSymbolPainter(if (search) MiuixIcons.Symbol.Search else MiuixIcons.Symbol.Add),
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = colors.primary,
            )
        }
        Box(
            Modifier.align(Alignment.BottomEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(end = 18.dp, bottom = bottomPadding + 20.dp),
        ) {
            androidx.compose.runtime.CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                RinloFloatingAction(label, size, onClick, opacity = 0.18f, symbol = symbol)
            }
        }
    }
}

/** Use the nearest content layer so a floating control never captures itself. */
@Composable
internal fun RinloFloatingAction(
    label: String, size: Dp, onClick: () -> Unit, opacity: Float,
    material: GlassMaterial = DockMaterial,
    tint: Color? = null,
    showStroke: Boolean = true,
    symbol: @Composable () -> Unit,
) {
    val colors = LocalRinloColors.current
    val backdrop = LocalPageBackdrop.current
    val button = Modifier.size(size).labelIconAction(label, enabled = true, action = onClick)
    val fill = tint ?: colors.panel
    if (backdrop != null) {
        val glass = LocalRinloAppearance.current.glass
        // With a live backdrop, Miuix samples the material instead of the fallback fill.
        val base = if (tint == null) material else material.copy(
            first = GlassColorLayer(tint.copy(alpha = opacity), GlassColorBlendMode.SrcOver),
        )
        GlassFloatingActionButton(
            onClick = onClick,
            modifier = button,
            backdrop = backdrop,
            size = size,
            shape = GlassShape(cornerRadius = size / 2f, smoothing = 0f),
            style = GlassDefaults.style(isDark = colors.background.luminance() < 0.5f),
            material = glass.material(base, tint ?: colors.background),
            fill = fill.copy(alpha = opacity),
            stroke = if (showStroke) glass.stroke(GlassFloatingActionButtonDefaults.stroke()) else null,
        ) { symbol() }
    } else {
        IconButton(
            onClick = onClick,
            modifier = button.shadow(6.dp, CircleShape).clip(CircleShape).background(fill),
            minWidth = size, minHeight = size,
        ) { symbol() }
    }
}
