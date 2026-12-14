package io.github.kangqiovo.rinlo.ui

import androidx.compose.ui.text.TextStyle

/** Scale chat styles in sp so Compose still honors the system and app font settings. */
enum class RinloChatTextSize(private val factor: Float) {
    SMALL(0.875f), STANDARD(1f), LARGE(1.125f), EXTRA_LARGE(1.25f);

    // Reuse the same styles for all visible messages without preparing text on app startup.
    internal val message by lazy { scaled(RinloType.body) }
    internal val quote by lazy { scaled(RinloType.detail) }
    internal val attribution by lazy {
        if (factor < 1f) RinloType.caption else scaled(RinloType.caption)
    }

    internal fun scaled(style: TextStyle): TextStyle {
        if (this == STANDARD) return style
        return style.copy(
            fontSize = if (style.fontSize.isSp) style.fontSize * factor else style.fontSize,
            lineHeight = if (style.lineHeight.isSp) style.lineHeight * factor else style.lineHeight,
        )
    }
}
