package io.github.kangqiovo.rinlo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.GlassColorBlendMode
import top.yukonga.miuix.kmp.material.GlassColorLayer
import top.yukonga.miuix.kmp.material.GlassMaterial

internal fun RinloGlassAppearance.material(base: GlassMaterial, tint: Color): GlassMaterial {
    if (tintOpacity == 0 && blurStrength == 100) return base
    val blur = base.blurRadius * (blurStrength / 100f)
    if (tintOpacity == 0) return base.copy(blurRadius = blur)

    val color = tint.copy(alpha = tintOpacity / 100f)
    val layer = GlassColorLayer(color, GlassColorBlendMode.SrcOver)
    if (base.second == null) return base.copy(blurRadius = blur, second = layer)

    // Miuix accepts three ordered layers. Merge a native tint when possible so the chosen tint stays on top.
    val nativeTint = base.third?.takeIf { it.mode == GlassColorBlendMode.SrcOver }
    val top = if (nativeTint == null) layer else layer.copy(color = color.compositeOver(nativeTint.color))
    return base.copy(blurRadius = blur, third = top)
}

internal fun RinloGlassAppearance.stroke(base: EdgeStroke): EdgeStroke? {
    if (edgeStrength == 0) return null
    if (edgeStrength == 100) return base
    val intensity = edgeStrength / 100f
    return base.copy(
        color = base.color.copy(alpha = (base.color.alpha * intensity).coerceAtMost(1f)),
        primary = base.primary.copy(intensity = base.primary.intensity * intensity),
        secondary = base.secondary.copy(intensity = base.secondary.intensity * intensity),
    )
}
