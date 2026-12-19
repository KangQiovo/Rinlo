package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AppearancePage(
    appearance: RinloAppearance,
    wallpaperAvailable: Boolean,
    onChange: (RinloAppearance) -> Unit,
    language: RinloLanguage = RinloLanguage.SYSTEM,
    onLanguageChange: ((RinloLanguage) -> Unit)? = null,
    topPadding: Dp,
) {
    var resetRequested by rememberSaveable { mutableStateOf(false) }
    val pin = LocalHomeIconPin.current
    var chooseIcon by rememberSaveable { mutableStateOf(false) }
    var manualPin by rememberSaveable { mutableStateOf(false) }
    val defaults = RinloAppearance(chat = appearance.chat, privacy = appearance.privacy)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onLanguageChange != null) {
            item("language") {
                SettingsGroup(stringResource(Res.string.settings_general)) {
                    AppearanceChoice(Res.string.appearance_language, SettingsIcon.LANGUAGE, RinloLanguage.entries, language, { value ->
                        when (value) {
                            RinloLanguage.SYSTEM -> Res.string.appearance_system
                            RinloLanguage.SIMPLIFIED_CHINESE -> Res.string.appearance_simplified
                            RinloLanguage.TRADITIONAL_CHINESE -> Res.string.appearance_traditional
                            RinloLanguage.ENGLISH -> Res.string.appearance_english
                        }
                    }, onLanguageChange)
                }
            }
        }
        item("display") {
            SettingsGroup(stringResource(Res.string.settings_display)) {
                AppearanceChoice(Res.string.appearance_theme, SettingsIcon.THEME, RinloThemeMode.entries, appearance.theme, { value ->
                    when (value) {
                        RinloThemeMode.SYSTEM -> Res.string.appearance_system
                        RinloThemeMode.LIGHT -> Res.string.appearance_light
                        RinloThemeMode.DARK -> Res.string.appearance_dark
                    }
                }) { onChange(appearance.copy(theme = it)) }
                if (pin != null) {
                    SettingsRow(
                        title = stringResource(Res.string.home_icons),
                        leading = { RinloAppIcon(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp))) },
                        onClick = { manualPin = false; chooseIcon = true },
                    )
                }
                val accents = RinloAccent.entries.filter { wallpaperAvailable || it != RinloAccent.WALLPAPER }
                val visibleAccent = appearance.accent.takeIf { it in accents } ?: RinloAccent.BRAND
                AppearanceChoice(Res.string.appearance_accent, SettingsIcon.COLOR, accents, visibleAccent, { value ->
                    when (value) {
                        RinloAccent.BRAND -> Res.string.appearance_brand
                        RinloAccent.WALLPAPER -> Res.string.appearance_wallpaper
                        RinloAccent.JADE -> Res.string.appearance_jade
                        RinloAccent.INDIGO -> Res.string.appearance_indigo
                        RinloAccent.AMBER -> Res.string.appearance_amber
                        RinloAccent.CUSTOM -> Res.string.appearance_custom
                    }
                }) { onChange(appearance.copy(accent = it)) }
                if (appearance.accent.isSeedColor) {
                    AppearanceChoice(
                        Res.string.appearance_palette, SettingsIcon.COLOR, RinloPaletteStyle.entries, appearance.paletteStyle,
                        { value ->
                            when (value) {
                                RinloPaletteStyle.SOFT -> Res.string.appearance_soft
                                RinloPaletteStyle.VIVID -> Res.string.appearance_vivid
                                RinloPaletteStyle.MONOCHROME -> Res.string.appearance_monochrome
                                RinloPaletteStyle.NEUTRAL -> Res.string.appearance_palette_neutral
                                RinloPaletteStyle.EXPRESSIVE -> Res.string.appearance_palette_expressive
                                RinloPaletteStyle.RAINBOW -> Res.string.appearance_palette_rainbow
                                RinloPaletteStyle.FRUIT_SALAD -> Res.string.appearance_palette_fruit_salad
                                RinloPaletteStyle.FIDELITY -> Res.string.appearance_palette_fidelity
                                RinloPaletteStyle.CONTENT -> Res.string.appearance_palette_content
                                RinloPaletteStyle.CMF -> Res.string.appearance_palette_cmf
                            }
                        },
                    ) { onChange(appearance.copy(paletteStyle = it)) }
                    if (appearance.paletteStyle.supportsModernGeneration) {
                        AppearanceChoice(Res.string.appearance_palette_generation, SettingsIcon.COLOR,
                            RinloPaletteGeneration.entries, appearance.paletteGeneration, { value ->
                                when (value) {
                                    RinloPaletteGeneration.ORIGINAL -> Res.string.appearance_palette_original
                                    RinloPaletteGeneration.MODERN -> Res.string.appearance_palette_modern
                                }
                            },
                        ) { onChange(appearance.copy(paletteGeneration = it)) }
                    }
                }
                AppearanceChoice(
                    Res.string.appearance_text_size, SettingsIcon.FONT, RinloTextSize.entries, appearance.textSize,
                    { value ->
                        when (value) {
                            RinloTextSize.SYSTEM -> Res.string.appearance_system_text
                            RinloTextSize.LARGE -> Res.string.appearance_large
                            RinloTextSize.EXTRA_LARGE -> Res.string.appearance_extra_large
                        }
                    },
                ) { onChange(appearance.copy(textSize = it)) }
                AppSwitchItem(
                    stringResource(Res.string.appearance_compact),
                    stringResource(Res.string.appearance_compact_description),
                    appearance.compact,
                ) { onChange(appearance.copy(compact = it)) }
            }
        }
        if (appearance.accent == RinloAccent.CUSTOM) {
            item("custom-color") {
                CustomColorEditor(appearance.customAccentRgb) { onChange(appearance.copy(customAccentRgb = it)) }
            }
        }
        item("navigation") {
            SettingsGroup(stringResource(Res.string.settings_navigation)) {
                AppearanceChoice(
                    Res.string.appearance_page_motion, SettingsIcon.APPEARANCE, RinloPageMotion.entries,
                    appearance.pageMotion, { mode ->
                        when (mode) {
                            RinloPageMotion.SEAMLESS -> Res.string.appearance_seamless_navigation
                            RinloPageMotion.PREDICTIVE -> Res.string.appearance_predictive_back
                        }
                    },
                ) { onChange(appearance.copy(seamlessNavigation = it == RinloPageMotion.SEAMLESS)) }
                AppSwitchItem(
                    stringResource(Res.string.appearance_glass),
                    stringResource(Res.string.appearance_glass_description),
                    appearance.navigationStyle == RinloNavigationStyle.GLASS,
                ) { enabled ->
                    onChange(appearance.copy(
                        navigationStyle = if (enabled) RinloNavigationStyle.GLASS else RinloNavigationStyle.STANDARD,
                    ))
                }
                AppearanceChoice(
                    Res.string.appearance_nav_labels, SettingsIcon.NAVIGATION, RinloNavigationLabels.entries, appearance.navigation,
                    { value ->
                        when (value) {
                            RinloNavigationLabels.ALWAYS -> Res.string.appearance_labels_always
                            RinloNavigationLabels.SELECTED -> Res.string.appearance_labels_selected
                            RinloNavigationLabels.ICONS -> Res.string.appearance_icons_only
                        }
                    },
                ) { onChange(appearance.copy(navigation = it)) }
            }
        }
        if (appearance.navigationStyle == RinloNavigationStyle.GLASS) {
            item("glass-material") {
                GlassAppearanceControls(appearance.glass) { onChange(appearance.copy(glass = it)) }
            }
        }
        item("reset") {
            SettingsGroup {
                SettingsRow(
                    stringResource(Res.string.appearance_reset),
                    icon = SettingsIcon.RESET,
                    enabled = appearance != defaults,
                    showArrow = false,
                    onClick = { resetRequested = true },
                )
            }
        }
    }
    if (pin != null) {
        RinloDialog(
            show = chooseIcon, onDismiss = { chooseIcon = false },
            title = stringResource(Res.string.home_icons),
            summary = stringResource(if (manualPin) Res.string.home_icons_manual else Res.string.home_icons_add),
            scrollContent = true, translucentGlass = true, placement = DialogPlacement.Bottom,
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (shape in HomeIconShape.entries) {
                    val (width, height, label) = when (shape) {
                        HomeIconShape.SQUARE -> Triple(38, 38, Res.string.home_icons_square)
                        HomeIconShape.WIDE -> Triple(52, 24, Res.string.home_icons_wide)
                        HomeIconShape.TALL -> Triple(24, 52, Res.string.home_icons_tall)
                    }
                    SettingsRow(
                        title = stringResource(label),
                        leading = {
                            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                                RinloAppIcon(Modifier.size(width.dp, height.dp).clip(RoundedCornerShape(25)))
                            }
                        },
                        showArrow = !manualPin,
                        onClick = if (manualPin) null else ({
                            if (pin(shape)) chooseIcon = false else manualPin = true
                        }),
                    )
                }
                RinloDialogAction(stringResource(Res.string.nickname_cancel), { chooseIcon = false },
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }
    RinloDialog(
        show = resetRequested,
        onDismiss = { resetRequested = false },
        title = stringResource(Res.string.appearance_reset),
        summary = stringResource(Res.string.settings_reset_confirmation),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RinloDialogAction(
                label = stringResource(Res.string.appearance_reset),
                onClick = {
                    resetRequested = false
                    onChange(defaults)
                },
                primary = true,
                modifier = Modifier.fillMaxWidth(),
            )
            RinloDialogAction(
                stringResource(Res.string.nickname_cancel), onClick = { resetRequested = false }, modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun <T> AppearanceChoice(
    title: StringResource,
    icon: SettingsIcon,
    values: List<T>,
    selected: T,
    label: (T) -> StringResource,
    onSelect: (T) -> Unit,
) {
    SettingsChoice(
        title = stringResource(title),
        icon = icon,
        options = values.map { stringResource(label(it)) },
        selectedIndex = values.indexOf(selected),
        onSelect = { index -> onSelect(values[index]) },
    )
}

@Composable
private fun CustomColorEditor(rgb: Int, onApply: (Int) -> Unit) {
    var draft by rememberSaveable(rgb) { mutableStateOf(hexColor(rgb)) }
    val parsed = parseRgb(draft)
    val preview = parsed ?: rgb
    val invalid = draft.isNotBlank() && parsed == null
    val focus = LocalFocusManager.current
    val apply: () -> Unit = {
        // The keyboard can submit in the same frame as the final edit.
        parseRgb(draft)?.let { color ->
            focus.clearFocus()
            draft = hexColor(color)
            if (color != rgb) onApply(color)
        }
    }
    AppCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppSurface(
                    modifier = Modifier.size(40.dp),
                    shape = PanelShape,
                    color = Color(0xFF000000.toInt() or preview),
                    content = {},
                )
                AppSectionTitle(stringResource(Res.string.appearance_color_preview, hexColor(preview)))
            }
            AppField(
                value = draft,
                onValueChange = { if (it.length <= 16) draft = it },
                label = stringResource(Res.string.appearance_hex),
                modifier = Modifier.fillMaxWidth(),
                helper = stringResource(if (invalid) Res.string.appearance_hex_error else Res.string.appearance_hex_hint),
                invalid = invalid,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { apply() }),
            )
            val channels = listOf(
                stringResource(Res.string.appearance_red) to 16,
                stringResource(Res.string.appearance_green) to 8,
                stringResource(Res.string.appearance_blue) to 0,
            )
            channels.forEach { (name, shift) ->
                val channelValue = (preview shr shift) and 0xFF
                AppText(stringResource(Res.string.appearance_channel_value, name, channelValue), style = RinloType.detail)
                AppAppearanceSlider(
                    value = channelValue,
                    range = 0..255,
                    onValueChange = { newValue ->
                        val mask = 0xFF shl shift
                        val changed = ((parseRgb(draft) ?: rgb) and mask.inv()) or (newValue shl shift)
                        draft = hexColor(changed)
                    },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = name },
                )
            }
            AppButton(
                label = stringResource(Res.string.appearance_apply),
                onClick = apply,
                enabled = parsed != null && parsed != rgb,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun hexColor(rgb: Int): String = "#" + rgb.toString(16).padStart(6, '0').uppercase()

private fun parseRgb(text: String): Int? {
    val digits = text.trim().removePrefix("#")
    if (!digits.all { it.digitToIntOrNull(16) != null }) return null
    return when (digits.length) {
        3 -> digits.map { "$it$it" }.joinToString("").toInt(16)
        6 -> digits.toInt(16)
        else -> null
    }
}

@Composable
internal expect fun AppAppearanceSlider(
    value: Int,
    range: IntRange,
    onValueChange: (Int) -> Unit,
    modifier: Modifier,
    onChangeFinished: (() -> Unit)? = null,
)
