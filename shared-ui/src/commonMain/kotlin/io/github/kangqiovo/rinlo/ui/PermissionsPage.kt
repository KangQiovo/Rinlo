package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

data class RinloPermissionStatus(
    val microphoneGranted: Boolean,
    val approximateLocationGranted: Boolean,
    val preciseLocationGranted: Boolean,
    val cameraGranted: Boolean = false,
    val overlayGranted: Boolean = false,
    val fullScreenCallsGranted: Boolean? = null,
)

data class RinloPermissionActions(
    val status: @Composable () -> RinloPermissionStatus,
    val onMicrophone: () -> Unit,
    val onLocation: () -> Unit,
    val onSystemSettings: () -> Unit,
    val settingsUnavailable: Boolean = false,
    val onCamera: () -> Unit = onSystemSettings,
    val onOverlay: () -> Unit = onSystemSettings,
    val onFullScreenCalls: () -> Unit = onSystemSettings,
)

@Composable
internal fun PermissionsPage(
    actions: RinloPermissionActions,
    notices: RinloNoticePreferences?,
    onNotifications: () -> Unit,
    topPadding: Dp,
) {
    val status = actions.status()
    val features = LocalMemberFeatures.current
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("runtime-permissions") {
            SettingsGroup {
                if (notices != null) SettingsRow(
                    title = stringResource(Res.string.notifications_title),
                    icon = SettingsIcon.NOTIFICATIONS,
                    summary = stringResource(Res.string.permissions_notification_types),
                    value = permissionStatus(notices.systemAllowed),
                    onClick = onNotifications,
                )
                if (features.chat) SettingsRow(
                    title = stringResource(Res.string.permissions_microphone),
                    summary = stringResource(Res.string.permissions_microphone_purpose),
                    leading = { ComposerToolIcon(ComposerSymbol.Microphone, LocalRinloColors.current.muted) },
                    value = permissionStatus(status.microphoneGranted),
                    onClick = actions.onMicrophone,
                )
                if (features.canCall) status.fullScreenCallsGranted?.let { granted ->
                    val needsChat = notices != null && RinloNoticeKind.CHAT !in notices.enabled
                    SettingsRow(
                        title = stringResource(Res.string.permissions_incoming_call),
                        summary = stringResource(
                            if (needsChat) Res.string.permissions_incoming_require_chat
                            else Res.string.permissions_incoming_call_detail,
                        ),
                        icon = SettingsIcon.CALL_VOICE,
                        value = permissionStatus(granted && !needsChat && notices?.systemAllowed != false),
                        onClick = if (needsChat) onNotifications else actions.onFullScreenCalls,
                    )
                }
                if (features.canCall) SettingsRow(
                    title = stringResource(Res.string.chat_overlay_title),
                    summary = stringResource(Res.string.chat_overlay_detail),
                    icon = SettingsIcon.CALL_VIDEO,
                    value = permissionStatus(status.overlayGranted),
                    onClick = actions.onOverlay,
                )
                if (features.chat || features.canPublish) SettingsRow(
                    title = stringResource(Res.string.permissions_location),
                    summary = stringResource(Res.string.permissions_location_purpose),
                    leading = { ComposerToolIcon(ComposerSymbol.Location, LocalRinloColors.current.muted) },
                    value = stringResource(when {
                        status.preciseLocationGranted -> Res.string.permissions_precise_location
                        status.approximateLocationGranted -> Res.string.permissions_approximate_location
                        else -> Res.string.permissions_not_allowed
                    }),
                    onClick = actions.onLocation,
                )
            }
        }
        item("system-pickers") {
            SettingsGroup {
                SettingsRow(
                    title = stringResource(Res.string.permissions_camera),
                    summary = stringResource(Res.string.permissions_camera_purpose),
                    leading = { ComposerToolIcon(ComposerSymbol.Camera, LocalRinloColors.current.muted) },
                    value = permissionStatus(status.cameraGranted),
                    onClick = actions.onCamera,
                )
                SettingsRow(
                    title = stringResource(Res.string.permissions_photos_and_files),
                    summary = stringResource(Res.string.permissions_photos_and_files_purpose),
                    leading = { ComposerToolIcon(ComposerSymbol.Photo, LocalRinloColors.current.muted) },
                    showArrow = false,
                )
            }
        }
        item("permissions-android-settings") {
            SettingsGroup {
                SettingsRow(
                    title = stringResource(Res.string.permissions_open_settings),
                    icon = SettingsIcon.PERMISSIONS,
                    onClick = actions.onSystemSettings,
                )
            }
            if (actions.settingsUnavailable) AppText(
                stringResource(Res.string.permissions_settings_unavailable), color = LocalRinloColors.current.error,
            )
        }
    }
}

@Composable
private fun permissionStatus(granted: Boolean): String =
    stringResource(if (granted) Res.string.permissions_allowed else Res.string.permissions_not_allowed)
