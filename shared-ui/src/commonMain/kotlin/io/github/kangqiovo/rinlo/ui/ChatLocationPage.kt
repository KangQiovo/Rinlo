package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

enum class ChatLocationIssue { PERMISSION, UNAVAILABLE, SEND_FAILED }

data class ChatLocationUiState(
    val roomId: String,
    val latitude: String = "",
    val longitude: String = "",
    val measured: DirectLocation? = null,
    val locating: Boolean = false,
    val sending: Boolean = false,
    val issue: ChatLocationIssue? = null,
) {
    val selected: DirectLocation? get() = measured ?: DirectLocation.manual(latitude, longitude)
    override fun toString() = "ChatLocationUiState(redacted)"
}

data class ChatLocationActions(
    val state: ChatLocationUiState,
    val onLocate: () -> Unit,
    val onCoordinates: (String, String) -> Unit,
    val onSend: (DirectLocation) -> Unit,
)

@Composable
internal fun ChatLocationPage(actions: ChatLocationActions, roomLabel: String, topPadding: Dp) {
    val state = actions.state
    val colors = LocalRinloColors.current
    val ready = !state.locating && !state.sending
    var confirming by remember(state.roomId) { mutableStateOf<DirectLocation?>(null) }
    var showingMap by remember(state.roomId) { mutableStateOf(false) }
    var mapStart by remember(state.roomId) { mutableStateOf<DirectLocation?>(null) }
    val selected = state.selected
    val confirmation = confirming
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ComposerAction(stringResource(if (showingMap) Res.string.chat_location_map_hide else Res.string.chat_location_map_show), {
            if (!showingMap) mapStart = selected
            showingMap = !showingMap
        }, modifier = Modifier.fillMaxWidth(), enabled = ready)
        if (showingMap) {
            key(state.roomId) {
                ChatLocationMap(mapStart, ready && confirmation == null, { point ->
                    actions.onCoordinates(point.latitude, point.longitude)
                    showingMap = false
                }, Modifier.fillMaxWidth())
            }
        } else {
            AppText(mapPrivacyNotice(), color = colors.muted, style = RinloType.caption)
        }
        ComposerAction(stringResource(Res.string.chat_location_find), {
            showingMap = false
            actions.onLocate()
        }, modifier = Modifier.fillMaxWidth(), enabled = ready)
        AppText(stringResource(Res.string.chat_location_manual), color = colors.muted, style = RinloType.caption)
        AppField(state.latitude, { actions.onCoordinates(it, state.longitude) }, stringResource(Res.string.chat_location_latitude),
            modifier = Modifier.fillMaxWidth(), enabled = ready, cornerRadius = 24.dp)
        AppField(state.longitude, { actions.onCoordinates(state.latitude, it) }, stringResource(Res.string.chat_location_longitude),
            modifier = Modifier.fillMaxWidth(), enabled = ready, cornerRadius = 24.dp)
        if (selected != null) ComposerPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AppText(stringResource(Res.string.chat_location_destination, roomLabel), style = RinloType.caption, color = colors.muted)
                LocationCoordinates(selected)
            }
        }
        state.issue?.let { issue ->
            AppText(stringResource(when (issue) {
                ChatLocationIssue.PERMISSION -> Res.string.chat_location_permission
                ChatLocationIssue.UNAVAILABLE -> Res.string.chat_location_unavailable
                ChatLocationIssue.SEND_FAILED -> Res.string.chat_location_send_failed
            }), color = colors.error)
        }
        if (!ready) AppProgress(Modifier.fillMaxWidth())
        ComposerAction(stringResource(Res.string.chat_location_send), { confirming = selected },
            modifier = Modifier.fillMaxWidth(), enabled = selected != null && ready && !showingMap, primary = true)
    }
    RinloDialog(
        show = confirmation != null, onDismiss = { confirming = null },
        title = stringResource(Res.string.chat_location_send), summary = stringResource(Res.string.chat_location_destination, roomLabel),
        translucentGlass = true, scrollContent = true,
    ) {
        confirmation?.let { point ->
            LocationCoordinates(point)
            RinloDialogAction(stringResource(Res.string.chat_location_confirm), {
                confirming = null
                actions.onSend(point)
            }, primary = true, enabled = point == selected && ready, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.nickname_cancel), { confirming = null }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun LocationCoordinates(point: DirectLocation) {
    AppText(point.coordinates, style = RinloType.caption)
    point.uncertaintyMeters?.takeIf { it > 0 }?.let { meters ->
        AppText(stringResource(Res.string.chat_location_approximate, meters),
            color = LocalRinloColors.current.muted, style = RinloType.caption)
    }
}
