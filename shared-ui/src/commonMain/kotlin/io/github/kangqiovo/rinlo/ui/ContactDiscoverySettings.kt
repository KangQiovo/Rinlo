package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import io.github.kangqiovo.rinlo.chat.ContactDiscovery
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun DiscoverySettings(discovery: ContactDiscovery, ownId: String) = key(ownId, discovery) {
    var checked by remember { mutableStateOf<Boolean?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf(0) }
    LaunchedEffect(action) {
        try {
            val requested = checked?.not().takeIf { saving }
            val confirmed = withTimeoutOrNull(15_000) { discovery.emailSearch(requested) }
            checked = confirmed
            failed = confirmed == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            checked = null
            failed = true
        } finally {
            saving = false
        }
    }
    SettingsGroup(stringResource(Res.string.contact_discovery_heading)) {
        val value = checked
        when {
            failed -> SettingsRow(stringResource(Res.string.contact_discovery_retry), SettingsIcon.PRIVACY_SETTINGS,
                onClick = { failed = false; action++ })
            value == null -> AppProgress(Modifier.fillMaxWidth())
            else -> AppSwitchItem(
                title = stringResource(Res.string.contact_discovery_email),
                summary = stringResource(Res.string.contact_discovery_email_hint),
                checked = value, enabled = !saving,
            ) { next ->
                if (!saving && next != value) {
                    saving = true
                    action++
                }
            }
        }
    }
}
