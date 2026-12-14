package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.AdminProbeStatus
import io.github.kangqiovo.rinlo.admin.AdminService
import io.github.kangqiovo.rinlo.admin.AdminState
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_NAME
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
private fun AdminService.displayName(): String = when (id) {
    "ingress" -> stringResource(Res.string.admin_service_ingress)
    "matrix" -> stringResource(Res.string.admin_service_matrix)
    "account" -> stringResource(Res.string.admin_service_account)
    "admin" -> stringResource(Res.string.admin_service_admin)
    "database" -> stringResource(Res.string.admin_service_database)
    "media" -> stringResource(Res.string.admin_service_media)
    "backup" -> stringResource(Res.string.admin_service_backup)
    "mail" -> stringResource(Res.string.admin_service_mail)
    "maps" -> stringResource(Res.string.admin_service_maps)
    "map-relay" -> stringResource(Res.string.admin_service_map_relay)
    "push" -> stringResource(Res.string.admin_service_push)
    "runtime" -> stringResource(Res.string.admin_service_runtime)
    "models" -> stringResource(Res.string.admin_service_models)
    "geo" -> stringResource(Res.string.admin_service_geo)
    "moments" -> stringResource(Res.string.admin_service_moments)
    else -> name.replace(RINLO_SERVER_NAME, "Rinlo", ignoreCase = true)
}

@Composable
internal fun AdminServiceControls(state: AdminState, probe: (AdminService?) -> Unit) {
    val checking = state.probing
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppText(
            stringResource(Res.string.admin_service_hint), modifier = Modifier.padding(horizontal = 8.dp),
            style = RinloType.detail, color = LocalRinloColors.current.muted,
        )
        if (state.services.isNotEmpty()) {
            AppButton(
                stringResource(Res.string.admin_probe_all), onClick = { probe(null) },
                enabled = !state.busy, modifier = Modifier.fillMaxWidth(),
            )
        } else if (!state.busy && state.failure == null) {
            AppText(stringResource(Res.string.admin_empty), color = LocalRinloColors.current.muted)
        }
        if (checking != null) {
            AppText(
                stringResource(Res.string.admin_probe_current, checking.displayName()),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = RinloType.detail,
            )
            AppProgress(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun AdminServiceCard(service: AdminService, state: AdminState, probe: (AdminService?) -> Unit) {
    val colors = LocalRinloColors.current
    val checking = state.probing == service
    val result = state.serviceResults[service].takeUnless { checking }
    val status = when (result?.status) {
        null -> if (checking) Res.string.admin_probe_running else Res.string.admin_probe_pending
        AdminProbeStatus.OK -> Res.string.admin_probe_ok
        AdminProbeStatus.ERROR -> Res.string.admin_probe_error
        AdminProbeStatus.UNAVAILABLE -> Res.string.admin_probe_unavailable
        AdminProbeStatus.DISABLED -> Res.string.admin_disabled
    }
    SettingsGroup {
        SettingsRow(
            title = service.displayName(), summary = stringResource(status),
            value = stringResource(Res.string.admin_probe_one), showArrow = false,
            enabled = !state.busy, onClick = { probe(service) },
        )
        if (result != null) {
            // Keep the timestamp and server latency out of the narrow trailing action.
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val detail = result.failure?.let { stringResource(it.message) }
                    ?: result.detail.replace(RINLO_SERVER_NAME, "Rinlo", ignoreCase = true)
                if (detail.isNotBlank()) AppText(
                    detail, style = RinloType.detail,
                    color = if (result.status == AdminProbeStatus.ERROR || result.status == AdminProbeStatus.UNAVAILABLE)
                        colors.error else colors.content,
                )
                result.elapsedMs?.let { elapsed ->
                    AppText(stringResource(Res.string.admin_probe_latency, elapsed), style = RinloType.detail)
                }
                AppText(
                    stringResource(
                        if (result.failure == null) Res.string.admin_probe_checked else Res.string.admin_probe_attempted,
                        formatAdminTime(result.checkedAt),
                    ),
                    style = RinloType.caption, color = colors.muted,
                )
            }
        }
    }
}
