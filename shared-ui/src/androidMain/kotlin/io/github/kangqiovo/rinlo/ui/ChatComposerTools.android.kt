package io.github.kangqiovo.rinlo.ui

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassCardDefaults
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassFloatingActionButtonDefaults
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.glassSurface
import top.yukonga.miuix.kmp.material.GlassColorBlendMode
import top.yukonga.miuix.kmp.material.GlassColorLayer
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Camera2
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Error1
import top.yukonga.miuix.kmp.icon.symbol.IdCard
import top.yukonga.miuix.kmp.icon.symbol.Phone
import top.yukonga.miuix.kmp.icon.symbol.Keyboard
import top.yukonga.miuix.kmp.icon.symbol.Location
import top.yukonga.miuix.kmp.icon.symbol.Microphone
import top.yukonga.miuix.kmp.icon.symbol.Photos
import top.yukonga.miuix.kmp.icon.symbol.Smile
import top.yukonga.miuix.kmp.icon.symbol.Video
import top.yukonga.miuix.kmp.icon.symbol.VolumeUp
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

private val ComposerCircleSize = 40.dp
private val ComposerGlyphSize = 24.dp

@Composable
internal actual fun ComposerIconButton(symbol: ComposerSymbol, label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalRinloColors.current
    val accent = enabled && symbol == ComposerSymbol.Microphone
    val tint = when {
        accent -> colors.onPrimaryContainer
        enabled && symbol == ComposerSymbol.Send -> colors.primary
        enabled -> colors.content
        else -> colors.muted.readableOn(colors.panel)
    }
    RoundComposerButton(label, enabled, onClick, accent) { ComposerIcon(symbol, tint) }
}

@Composable
internal actual fun ComposerTrayButton(turn: State<Float>, label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalRinloColors.current
    val plus = if (colors.panel.luminance() > 0.5f) Color.Black else colors.content
    RoundComposerButton(label, enabled, onClick) {
        // One glyph and one timeline. Reversing mid-turn also reverses the tint from that exact frame.
        val progress = turn.value.coerceIn(0f, 1f)
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
            contentDescription = null,
            modifier = Modifier.size(ComposerGlyphSize).graphicsLayer {
                rotationZ = progress * 45f
                // Compensate for the narrower projection as the arms approach the diagonal.
                scaleX = 1.04f + progress * progress * 0.34f
                scaleY = scaleX
            },
            tint = if (enabled) lerp(plus, colors.primary, progress) else colors.muted.readableOn(colors.panel),
        )
    }
}

@Composable
private fun RoundComposerButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    accent: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = LocalRinloColors.current
    val backdrop = LocalPageBackdrop.current
    val target = Modifier.size(ComposerButtonSize).labelIconAction(label, enabled, action = onClick)
    val fill = if (accent) colors.primaryContainer else colors.panel
    val surface = if (backdrop != null) {
        val glass = LocalRinloAppearance.current.glass
        val tint = fill.copy(alpha = when {
            !enabled -> 0.84f
            accent -> 0.80f
            else -> 0.46f
        })
        val style = GlassDefaults.style(isDark = colors.background.luminance() < 0.5f)
        val material = glass.material(DockMaterial.copy(
            blurRadius = 8.dp, first = GlassColorLayer(tint, GlassColorBlendMode.SrcOver),
        ), fill)
        val stroke = glass.stroke(GlassFloatingActionButtonDefaults.stroke())
        if (enabled) {
            GlassIconButton(
                onClick = onClick,
                modifier = target.padding((ComposerButtonSize - ComposerCircleSize) / 2),
                inheritTopBarMaterial = false,
                backdrop = backdrop,
                size = ComposerCircleSize,
                shape = GlassShape(cornerRadius = ComposerCircleSize / 2, smoothing = 0f),
                style = style, material = material, fill = tint, stroke = stroke, shadow = null,
            ) { content() }
            return
        }
        // GlassIconButton is always clickable. Let a disabled Miuix button own the passive glass.
        glassSurface(backdrop, GlassPopupDefaults.visuals(
            style = style, material = material, stroke = stroke, shadow = null, containerColor = tint,
        ))(CircleShape)
    } else {
        Modifier.background(fill, CircleShape).border(0.75.dp, colors.content.copy(alpha = 0.13f), CircleShape)
    }
    IconButton(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        minWidth = ComposerButtonSize,
        minHeight = ComposerButtonSize,
        modifier = target,
    ) {
        Box(
            Modifier.size(ComposerCircleSize).then(surface),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

@Composable
internal actual fun ComposerToolIcon(symbol: ComposerSymbol, tint: Color) = ComposerIcon(symbol, tint)

@Composable
internal actual fun ComposerToolTile(
    modifier: Modifier,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (LocalPageBackdrop.current != null) {
        // The toolbar already refracts the history. The tiles share that one sampled layer.
        val palette = LocalRinloColors.current
        val dark = palette.background.luminance() < 0.5f
        val strength = LocalRinloAppearance.current.glass.edgeStrength / 100f
        val rim = if (strength <= 0f) Modifier else Modifier.border(
            0.75.dp, Brush.verticalGradient(listOf(
                Color.White.copy(alpha = ((if (dark) 0.22f else 0.95f) * strength).coerceAtMost(1f)),
                palette.content.copy(alpha = (0.08f * strength).coerceAtMost(1f)),
            )), RoundedCornerShape(22.dp),
        )
        GlassDialogButton(
            onClick = onClick,
            modifier = modifier.then(rim).labelIconAction(label, enabled, action = onClick),
            colors = ButtonDefaults.buttonColors(
                color = if (dark) Color.White.copy(alpha = 0.10f) else palette.panel.copy(alpha = 0.72f),
                contentColor = palette.content,
            ),
            enabled = enabled,
            role = GlassDialogButtonRole.Normal,
            cornerRadius = 22.dp,
            minWidth = ComposerButtonSize,
            minHeight = ComposerButtonSize,
            insideMargin = PaddingValues(0.dp),
        ) { content() }
        return
    }
    IconButton(
        onClick = onClick,
        modifier = modifier
            .clip(RoundedCornerShape(CardDefaults.CornerRadius))
            .background(LocalRinloColors.current.panel.copy(alpha = 0.78f))
            .labelIconAction(label, enabled, action = onClick),
        enabled = enabled,
        minWidth = 48.dp,
        minHeight = 48.dp,
    ) { content() }
}

@Composable
internal actual fun ComposerAction(
    label: String, onClick: () -> Unit, modifier: Modifier, enabled: Boolean, primary: Boolean, destructive: Boolean,
) {
    if (LocalPageBackdrop.current == null) {
        if (destructive) RinloDialogAction(label, onClick, destructive = true, enabled = enabled, modifier = modifier)
        else AppButton(label, onClick, modifier, enabled, primary, compact = true)
        return
    }
    GlassDialogButton(
        onClick = onClick, modifier = modifier, enabled = enabled,
        role = when {
            destructive -> GlassDialogButtonRole.Destructive
            primary -> GlassDialogButtonRole.Primary
            else -> GlassDialogButtonRole.Normal
        },
        cornerRadius = 24.dp, minWidth = ComposerButtonSize, minHeight = ComposerButtonSize,
        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    ) { Text(label, style = MiuixTheme.textStyles.button) }
}

@Composable
internal actual fun ComposerPanel(
    modifier: Modifier, tint: Color, content: @Composable () -> Unit,
) {
    val colors = LocalRinloColors.current
    val fill = if (tint == Color.Unspecified) colors.panel else tint
    val radius = 24.dp
    if (LocalPageBackdrop.current == null) {
        Box(modifier.clip(RoundedCornerShape(radius)).background(fill), contentAlignment = Alignment.Center) { content() }
        return
    }
    // Keep this wrapper passive, including while the microphone changes state under a held finger.
    Box(modifier.clip(RoundedCornerShape(radius)), contentAlignment = Alignment.Center) {
        GlassCard(
            modifier = Modifier.matchParentSize(),
            cornerRadius = radius,
            insideMargin = PaddingValues(0.dp),
            colors = GlassCardDefaults.colors(
                color = if (tint == Color.Unspecified) fill.copy(alpha = 0.72f) else tint,
                contentColor = colors.content,
            ),
        ) {}
        content()
    }
}

@Composable
internal actual fun ChatPendingReceipt(label: String) {
    Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
        InfiniteProgressIndicator(
            modifier = Modifier.progressSemantics().semantics { contentDescription = label },
            color = LocalRinloColors.current.primary,
            size = 13.dp,
            strokeWidth = 1.15.dp,
            orbitingDotSize = 1.4.dp,
        )
    }
}

@Composable
internal actual fun ChatFailedReceipt(label: String, onClick: (() -> Unit)?) {
    val colors = LocalRinloColors.current
    val action = onClick ?: {}
    IconButton(
        onClick = action,
        enabled = onClick != null,
        minWidth = 48.dp,
        minHeight = 48.dp,
        modifier = Modifier.size(48.dp).labelIconAction(label, onClick != null, action = action),
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Error1),
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = colors.error,
        )
    }
}

@Composable
private fun ComposerIcon(symbol: ComposerSymbol, tint: Color) {
    val glyph = when (symbol) {
        ComposerSymbol.Send, ComposerSymbol.VoiceMode -> null
        ComposerSymbol.Emoji -> MiuixIcons.Symbol.Smile
        ComposerSymbol.Photo -> MiuixIcons.Symbol.Photos
        ComposerSymbol.Camera -> MiuixIcons.Symbol.Camera2
        ComposerSymbol.Location -> MiuixIcons.Symbol.Location
        ComposerSymbol.Video -> MiuixIcons.Symbol.Video
        ComposerSymbol.Call -> MiuixIcons.Symbol.Phone
        ComposerSymbol.File -> MiuixIcons.Symbol.Document
        ComposerSymbol.ContactCard -> MiuixIcons.Symbol.IdCard
        ComposerSymbol.Microphone -> MiuixIcons.Symbol.Microphone
        ComposerSymbol.Keyboard -> MiuixIcons.Symbol.Keyboard
        ComposerSymbol.VoiceClip -> MiuixIcons.Symbol.VolumeUp
    }
    val painter = when {
        glyph != null -> rememberSymbolPainter(glyph)
        symbol == ComposerSymbol.VoiceMode -> rememberVectorPainter(VoiceWaves)
        else -> rememberVectorPainter(FoldedPlane)
    }
    val size = when (symbol) {
        ComposerSymbol.Send, ComposerSymbol.VoiceMode, ComposerSymbol.Keyboard,
        ComposerSymbol.Emoji, ComposerSymbol.Microphone -> ComposerGlyphSize
        ComposerSymbol.VoiceClip -> 22.dp
        else -> 24.dp
    }
    val motion = if (symbol == ComposerSymbol.Send) {
        Modifier.graphicsLayer { scaleX = 0.92f; scaleY = scaleX }
    } else Modifier
    Icon(painter = painter, contentDescription = null, modifier = Modifier.size(size).then(motion), tint = tint)
}

private val FoldedPlane = ImageVector.Builder("FoldedPlane", 24.dp, 24.dp, 24f, 24f).apply {
    addPath(
        pathData = addPathNodes(
            "M3.56 9.02 L19.45 2.94 Q21.87 2.04 21.06 4.55 L14.98 20.44 " +
                "Q14.05 22.85 12.85 20.46 L10.1 14.56 Q9.88 14.09 10.25 13.69 L16.7 7.82 " +
                "Q17.32 7.04 16.44 7.48 L8.75 12.23 Q8.28 12.54 7.77 12.34 L3.54 11.15 " +
                "Q1.11 10.12 3.56 9.02 Z",
        ),
        fill = SolidColor(Color.Black),
    )
}.build()

private val VoiceWaves = ImageVector.Builder("VoiceWaves", 24.dp, 24.dp, 24f, 24f).apply {
    addPath(
        pathData = addPathNodes(
            "M4.35 10.9 V13.1 M8.36 8.7 C9.92 10.57 9.92 13.43 8.36 15.3 " +
                "M12.18 6.17 C15.13 9.45 15.13 14.55 12.18 17.83 " +
                "M16.02 3.58 C20.43 8.25 20.43 15.75 16.02 20.42",
        ),
        stroke = SolidColor(Color.Black), strokeLineWidth = 2.05f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    )
}.build()

@Composable
internal actual fun rememberNotoEmojiFont(): FontFamily? {
    val assets = LocalContext.current.applicationContext.assets
    return produceState<FontFamily?>(null, assets) {
        value = withContext(Dispatchers.Default) {
            FontFamily(Typeface.createFromAsset(assets, "noto-emoji/Noto-COLRv1.ttf"))
        }
    }.value
}
