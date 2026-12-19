package io.github.kangqiovo.rinlo

import android.content.Context
import android.content.SharedPreferences
import io.github.kangqiovo.rinlo.ui.RinloAppearance
import io.github.kangqiovo.rinlo.ui.RinloChatSettings
import io.github.kangqiovo.rinlo.ui.RinloGlassAppearance
import io.github.kangqiovo.rinlo.ui.RinloPrivacySettings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

private const val HideNoticePreviews = "privacy_hide_notice_previews"

internal class AppearancePreferences(
    private val store: SharedPreferences,
    private val themeChanged: () -> Unit = {},
) {
    constructor(context: Context) : this(context.getSharedPreferences("rinlo-appearance", Context.MODE_PRIVATE),
        { RinloHomeIcons.refresh(context.applicationContext) })

    // Read at publication time so a paced notification cannot use an older visibility setting.
    fun hideNoticePreviews(): Boolean = store.all[HideNoticePreviews] as? Boolean ?: false

    fun observeAutoTranscribe() = callbackFlow<Boolean> {
        fun publish() { trySend(store.all["chat_auto_transcribe"] == true) }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "chat_auto_transcribe") publish()
        }
        store.registerOnSharedPreferenceChangeListener(listener)
        publish()
        awaitClose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate().distinctUntilChanged()

    fun read(): RinloAppearance = decode(store.all)

    fun decode(saved: Map<String, *>): RinloAppearance {
        val defaults = RinloAppearance()
        // Read one consistent snapshot. A stale field from an earlier install must not prevent launch.
        return RinloAppearance(
            webDestination = saved.enumValue("web_destination", defaults.webDestination),
            theme = saved.enumValue("theme", defaults.theme),
            accent = saved.enumValue("accent", defaults.accent),
            customAccentRgb = (saved["custom_accent_rgb"] as? Int)
                ?.takeIf { it in 0..0xFFFFFF } ?: defaults.customAccentRgb,
            paletteStyle = saved.enumValue("palette_style", defaults.paletteStyle),
            textSize = saved.enumValue("text_size", defaults.textSize),
            navigation = saved.enumValue("navigation_labels", defaults.navigation),
            navigationStyle = saved.enumValue("navigation_style", defaults.navigationStyle),
            compact = saved["compact_list"] as? Boolean ?: defaults.compact,
            seamlessNavigation = saved["seamless_navigation"] as? Boolean ?: defaults.seamlessNavigation,
            paletteGeneration = saved.enumValue("palette_generation", defaults.paletteGeneration),
            glass = RinloGlassAppearance(
                tintOpacity = saved.percent("glass_tint_opacity", defaults.glass.tintOpacity, RinloGlassAppearance.TintRange),
                blurStrength = saved.percent("glass_blur_strength", defaults.glass.blurStrength, RinloGlassAppearance.BlurRange),
                edgeStrength = saved.percent("glass_edge_strength", defaults.glass.edgeStrength, RinloGlassAppearance.EdgeRange),
                headerOpacity = saved.percent("glass_header_opacity", defaults.glass.headerOpacity, RinloGlassAppearance.HeaderRange),
            ),
            privacy = RinloPrivacySettings(
                hideListPreviews = saved["privacy_hide_list_previews"] as? Boolean ?: defaults.privacy.hideListPreviews,
                hideNoticePreviews = saved[HideNoticePreviews] as? Boolean ?: defaults.privacy.hideNoticePreviews,
                hideRecents = saved["privacy_hide_recents"] as? Boolean ?: defaults.privacy.hideRecents,
                blockCapture = saved["privacy_block_capture"] as? Boolean ?: defaults.privacy.blockCapture,
            ),
            chat = RinloChatSettings(
                enterToSend = saved["chat_enter_to_send"] as? Boolean ?: defaults.chat.enterToSend,
                shareTyping = saved["chat_share_typing"] as? Boolean ?: defaults.chat.shareTyping,
                originalMedia = saved["chat_original_media"] as? Boolean ?: defaults.chat.originalMedia,
                showMessageTime = saved["chat_show_message_time"] as? Boolean ?: defaults.chat.showMessageTime,
                showReadTime = saved["chat_show_read_time"] as? Boolean ?: defaults.chat.showReadTime,
                ctrlEnterToSend = saved["chat_ctrl_enter_to_send"] as? Boolean ?: defaults.chat.ctrlEnterToSend,
                textSize = saved.enumValue("chat_text_size", defaults.chat.textSize),
                voiceSpeed = saved.enumValue("chat_voice_speed", defaults.chat.voiceSpeed),
                autoTranscribe = saved["chat_auto_transcribe"] as? Boolean ?: defaults.chat.autoTranscribe,
            ),
        )
    }

    fun portable(appearance: RinloAppearance) = mapOf<String, Any>(
        "web_destination" to appearance.webDestination.name,
        "theme" to appearance.theme.name,
        "accent" to appearance.accent.name,
        "custom_accent_rgb" to appearance.customAccentRgb,
        "palette_style" to appearance.paletteStyle.name,
        "text_size" to appearance.textSize.name,
        "navigation_labels" to appearance.navigation.name,
        "navigation_style" to appearance.navigationStyle.name,
        "compact_list" to appearance.compact,
        "seamless_navigation" to appearance.seamlessNavigation,
        "palette_generation" to appearance.paletteGeneration.name,
        "glass_tint_opacity" to appearance.glass.tintOpacity,
        "glass_blur_strength" to appearance.glass.blurStrength,
        "glass_edge_strength" to appearance.glass.edgeStrength,
        "glass_header_opacity" to appearance.glass.headerOpacity,
        "privacy_hide_list_previews" to appearance.privacy.hideListPreviews,
        HideNoticePreviews to appearance.privacy.hideNoticePreviews,
        "privacy_hide_recents" to appearance.privacy.hideRecents,
        "privacy_block_capture" to appearance.privacy.blockCapture,
        "chat_enter_to_send" to appearance.chat.enterToSend,
        "chat_share_typing" to appearance.chat.shareTyping,
        "chat_original_media" to appearance.chat.originalMedia,
        "chat_show_message_time" to appearance.chat.showMessageTime,
        "chat_show_read_time" to appearance.chat.showReadTime,
        "chat_ctrl_enter_to_send" to appearance.chat.ctrlEnterToSend,
        "chat_text_size" to appearance.chat.textSize.name,
        "chat_voice_speed" to appearance.chat.voiceSpeed.name,
        "chat_auto_transcribe" to appearance.chat.autoTranscribe,
    )

    fun write(appearance: RinloAppearance) {
        val refresh = store.all["theme"] != appearance.theme.name
        val edit = store.edit()
        portable(appearance).forEach { (key, value) ->
            when (value) {
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
                is Boolean -> edit.putBoolean(key, value)
                else -> error("Unsupported appearance preference")
            }
        }
        edit.apply()
        if (refresh) themeChanged()
    }
}

private fun Map<String, *>.percent(key: String, fallback: Int, range: IntRange): Int =
    (this[key] as? Int)?.coerceIn(range) ?: fallback

private inline fun <reified T : Enum<T>> Map<String, *>.enumValue(key: String, fallback: T): T {
    val stored = this[key] as? String ?: return fallback
    return enumValues<T>().firstOrNull { it.name == stored } ?: fallback
}
