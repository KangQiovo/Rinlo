package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class SettingsIcon {
    CALL_VOICE, CALL_VIDEO, PLAYBACK_SPEED, EXTERNAL_BROWSER, DELETE,
    ADMIN, OVERVIEW, MEMBERS, RANK, ROOMS, INVITES, RECALLS, ANNOUNCEMENTS, MOMENTS, ADD, PROFILE, EDIT, COPY, EMAIL, DEVICES, APPEARANCE, AI, PERMISSIONS, NOTIFICATIONS, DIAGNOSTICS, ABOUT,
    SIGN_OUT, RESET, THEME, LANGUAGE, COLOR, FONT, NAVIGATION, SEARCH, ACCOUNT_ID, SWITCH_ACCOUNT, SERVICES, APP_UPDATE, CHAT_SETTINGS, PRIVACY_SETTINGS,
}

@Composable
internal fun SettingsGroup(title: String? = null, cardModifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (title != null) AppSectionTitle(title)
        AppCard(cardModifier.fillMaxWidth(), content)
    }
}

@Composable
internal expect fun SettingsRow(
    title: String,
    icon: SettingsIcon? = null,
    summary: String? = null,
    value: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    showArrow: Boolean = true,
    destructive: Boolean = false,
    modifier: Modifier = Modifier,
    radioSelected: Boolean? = null,
    onClick: (() -> Unit)? = null,
)

@Composable
internal expect fun SettingsIconButton(icon: SettingsIcon, label: String, onClick: () -> Unit)

@Composable
internal expect fun SettingsChoice(
    title: String,
    icon: SettingsIcon,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
)
