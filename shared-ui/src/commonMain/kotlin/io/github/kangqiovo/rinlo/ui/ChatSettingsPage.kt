package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatStorageActions
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal expect fun LocalChatStoragePage(actions: ChatStorageActions, topPadding: Dp, active: Boolean)

@Composable
internal fun ChatSettingsPage(
    settings: RinloChatSettings,
    topPadding: Dp,
    listState: LazyListState,
    migrationAvailable: Boolean,
    openStorage: ((HomeRoute) -> Unit)?,
    onChange: (RinloChatSettings) -> Unit,
) {
    val edit = rememberSettingsEditor(settings, onChange)
    val hasKeyboard = hasHardwareTypingKeyboard()
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("input") {
            SettingsGroup(stringResource(Res.string.chat_settings_input)) {
                AppSwitchItem(
                    stringResource(Res.string.chat_settings_enter_to_send),
                    stringResource(if (hasKeyboard) Res.string.chat_settings_enter_to_send_hardware_summary
                        else Res.string.chat_settings_enter_to_send_summary),
                    settings.enterToSend,
                ) { edit { copy(enterToSend = it) } }
                if (hasKeyboard) {
                    AppSwitchItem(
                        stringResource(Res.string.chat_settings_ctrl_enter_to_send),
                        stringResource(Res.string.chat_settings_ctrl_enter_to_send_summary),
                        settings.ctrlEnterToSend,
                    ) { edit { copy(ctrlEnterToSend = it) } }
                }
                AppSwitchItem(
                    stringResource(Res.string.chat_settings_share_typing),
                    stringResource(Res.string.chat_settings_share_typing_summary),
                    settings.shareTyping,
                ) { edit { copy(shareTyping = it) } }
            }
        }
        item("media") {
            SettingsGroup(stringResource(Res.string.chat_settings_media)) {
                AppSwitchItem(
                    stringResource(Res.string.chat_settings_original_media),
                    stringResource(Res.string.chat_settings_original_media_summary),
                    settings.originalMedia,
                ) { edit { copy(originalMedia = it) } }
            }
        }
        item("playback") {
            SettingsGroup(stringResource(Res.string.chat_playback)) {
                AppSwitchItem(
                    stringResource(Res.string.voice_auto_transcribe),
                    stringResource(Res.string.voice_auto_transcribe_summary),
                    settings.autoTranscribe,
                ) { edit { copy(autoTranscribe = it) } }
                SettingsChoice(
                    title = stringResource(Res.string.chat_voice_speed),
                    icon = SettingsIcon.PLAYBACK_SPEED,
                    options = ChatVoiceSpeed.entries.map { it.label },
                    selectedIndex = settings.voiceSpeed.ordinal,
                    onSelect = { edit { copy(voiceSpeed = ChatVoiceSpeed.entries[it]) } },
                )
            }
        }
        if (openStorage != null) item("chat-storage") {
            SettingsGroup(stringResource(Res.string.chat_cache_storage)) {
                SettingsRow(stringResource(Res.string.chat_storage_local), icon = SettingsIcon.DEVICES,
                    onClick = { openStorage(HomeRoute.CHAT_STORAGE_LOCAL) })
                SettingsRow(stringResource(Res.string.chat_storage_cloud), icon = SettingsIcon.SERVICES,
                    onClick = { openStorage(HomeRoute.CHAT_STORAGE_CLOUD) })
                if (migrationAvailable) SettingsRow(stringResource(Res.string.mt_title), icon = SettingsIcon.SWITCH_ACCOUNT,
                    onClick = { openStorage(HomeRoute.CHAT_MIGRATION) })
            }
        }
        item("chat-text-size") {
            SettingsGroup(stringResource(Res.string.chat_text_heading)) {
                val sizes = RinloChatTextSize.entries
                SettingsChoice(
                    title = stringResource(Res.string.chat_text_size),
                    icon = SettingsIcon.FONT,
                    options = sizes.map { size ->
                        stringResource(when (size) {
                            RinloChatTextSize.SMALL -> Res.string.chat_text_small
                            RinloChatTextSize.STANDARD -> Res.string.chat_text_standard
                            RinloChatTextSize.LARGE -> Res.string.chat_text_large
                            RinloChatTextSize.EXTRA_LARGE -> Res.string.chat_text_extra_large
                        })
                    },
                    selectedIndex = sizes.indexOf(settings.textSize),
                    onSelect = { edit { copy(textSize = sizes[it]) } },
                )
                ChatTextPreview(settings.textSize)
            }
        }
        item("display") {
            SettingsGroup(stringResource(Res.string.chat_settings_display)) {
                AppSwitchItem(
                    stringResource(Res.string.chat_settings_show_message_time),
                    stringResource(Res.string.chat_settings_show_message_time_summary),
                    settings.showMessageTime,
                ) { edit { copy(showMessageTime = it) } }
                AppSwitchItem(
                    stringResource(Res.string.chat_settings_show_read_time),
                    stringResource(Res.string.chat_settings_show_read_time_summary),
                    settings.showReadTime,
                ) { edit { copy(showReadTime = it) } }
            }
        }
    }
}

@Composable
private fun ChatTextPreview(size: RinloChatTextSize) {
    val colors = LocalRinloColors.current
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppText(stringResource(Res.string.chat_text_scope), style = RinloType.detail, color = colors.muted)
        AppSurface(
            modifier = Modifier.align(Alignment.End),
            shape = PanelShape,
            color = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
        ) {
            Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AppText(
                    stringResource(Res.string.chat_text_sample_quote),
                    modifier = Modifier.background(colors.background, PanelShape).padding(horizontal = 10.dp, vertical = 5.dp),
                    style = size.quote, color = colors.content,
                )
                AppText(stringResource(Res.string.chat_text_sample_reply), style = size.message)
            }
        }
    }
}
