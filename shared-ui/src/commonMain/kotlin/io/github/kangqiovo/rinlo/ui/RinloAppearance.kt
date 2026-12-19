package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

enum class RinloThemeMode {
    SYSTEM, LIGHT, DARK,
}

enum class RinloPageMotion { SEAMLESS, PREDICTIVE }

enum class RinloAccent {
    BRAND, WALLPAPER, JADE, INDIGO, AMBER, CUSTOM,
}

enum class RinloPaletteStyle {
    SOFT, VIVID, MONOCHROME, NEUTRAL, EXPRESSIVE, RAINBOW, FRUIT_SALAD, FIDELITY, CONTENT, CMF,
}

enum class RinloPaletteGeneration {
    ORIGINAL, MODERN,
}

enum class RinloTextSize(val scale: Float) {
    SYSTEM(1f),
    LARGE(1.15f),
    EXTRA_LARGE(1.3f),
}

enum class RinloNavigationLabels {
    ALWAYS, SELECTED, ICONS,
}

enum class RinloNavigationStyle {
    STANDARD, GLASS,
}

enum class RinloLanguage(val tag: String?) {
    SYSTEM(null),
    SIMPLIFIED_CHINESE("zh-Hans"),
    TRADITIONAL_CHINESE("zh-Hant"),
    ENGLISH("en"),
}

@Immutable
data class RinloGlassAppearance(
    val tintOpacity: Int = 0,
    val blurStrength: Int = 100,
    val edgeStrength: Int = 100,
    val headerOpacity: Int = 100,
) {
    companion object {
        val TintRange = 0..85
        val BlurRange = 0..160
        val EdgeRange = 0..150
        val HeaderRange = 25..100
    }
}

enum class ChatVoiceSpeed(val multiplier: Float, val label: String) {
    SLOW(0.75f, "0.75×"), NORMAL(1f, "1×"), FAST(1.25f, "1.25×"), FASTER(1.5f, "1.5×"), DOUBLE(2f, "2×"),
}

@Immutable
data class RinloChatSettings(
    val enterToSend: Boolean = false,
    val shareTyping: Boolean = true,
    val originalMedia: Boolean = false,
    val showMessageTime: Boolean = true,
    val showReadTime: Boolean = true,
    val ctrlEnterToSend: Boolean = false,
    val textSize: RinloChatTextSize = RinloChatTextSize.STANDARD,
    val voiceSpeed: ChatVoiceSpeed = ChatVoiceSpeed.NORMAL,
    val autoTranscribe: Boolean = false,
)

/** Applies to every account on this device. No conversation identifiers or content are stored. */
@Immutable
data class RinloPrivacySettings(
    val hideListPreviews: Boolean = false,
    val hideNoticePreviews: Boolean = false,
    val hideRecents: Boolean = false,
    val blockCapture: Boolean = false,
)

@Immutable
enum class WebDestination { ASK, INTERNAL, EXTERNAL }

data class RinloAppearance(
    val theme: RinloThemeMode = RinloThemeMode.SYSTEM,
    val accent: RinloAccent = RinloAccent.BRAND,
    val customAccentRgb: Int = 0x287146,
    val paletteStyle: RinloPaletteStyle = RinloPaletteStyle.SOFT,
    val textSize: RinloTextSize = RinloTextSize.SYSTEM,
    val navigation: RinloNavigationLabels = RinloNavigationLabels.ALWAYS,
    val navigationStyle: RinloNavigationStyle = RinloNavigationStyle.GLASS,
    val compact: Boolean = false,
    val seamlessNavigation: Boolean = true,
    val paletteGeneration: RinloPaletteGeneration = RinloPaletteGeneration.ORIGINAL,
    val glass: RinloGlassAppearance = RinloGlassAppearance(),
    val chat: RinloChatSettings = RinloChatSettings(),
    val privacy: RinloPrivacySettings = RinloPrivacySettings(),
    val webDestination: WebDestination = WebDestination.ASK,
) {
    // Keep the original preference and agent action as the single stored choice.
    val pageMotion: RinloPageMotion
        get() = if (seamlessNavigation) RinloPageMotion.SEAMLESS else RinloPageMotion.PREDICTIVE
}

// Glass controls update continuously while dragging. Invalidate only their readers.
internal val LocalRinloAppearance = compositionLocalOf { RinloAppearance() }

internal val RinloAccent.isSeedColor: Boolean
    get() = this != RinloAccent.BRAND && this != RinloAccent.WALLPAPER

internal val RinloPaletteStyle.supportsModernGeneration: Boolean
    get() = this == RinloPaletteStyle.SOFT || this == RinloPaletteStyle.NEUTRAL ||
        this == RinloPaletteStyle.VIVID || this == RinloPaletteStyle.EXPRESSIVE

/**
 * Two rows can fire before the parent recomposes. Apply edits to the last submitted
 * value until a new value arrives from the owner. A recycled row must also use the
 * current callback, rather than a copy of the entire settings page from an earlier frame.
 */
@Composable
internal fun <T> rememberSettingsEditor(value: T, onChange: (T) -> Unit): (T.() -> T) -> Unit {
    val pending = remember(value) { mutableStateOf(value) }
    val applyEdit by rememberUpdatedState<(T.() -> T) -> Unit> { edit ->
        val next = pending.value.edit()
        if (next != pending.value) {
            pending.value = next
            onChange(next)
        }
    }
    return remember { { edit -> applyEdit(edit) } }
}
