package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

/** The platform owns the checks. Session details must be redacted before display. */
@Composable
fun RinloApp(
    status: String,
    details: List<String>,
    checking: Boolean,
    onRetry: () -> Unit,
    topPadding: Dp = 0.dp,
    refreshing: Boolean = false,
    diagnostics: DeviceDiagnostics? = null,
) {
    var report by remember(diagnostics?.ip) { mutableStateOf(false) }
    var feedback by remember { mutableStateOf(false) }
    AppSurface(
        modifier = Modifier.fillMaxSize(),
        color = LocalRinloColors.current.background,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            AppPullToRefresh(
                isRefreshing = refreshing,
                onRefresh = onRetry,
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                topContentPadding = topPadding,
                canRefresh = !checking,
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 24.dp, top = topPadding + 24.dp, end = 24.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (diagnostics != null) {
                        item("diagnostics-server") { ServerDiagnostics(diagnostics) }
                        item("diagnostics-network") { NetworkDiagnostics(diagnostics) { report = true } }
                        if (diagnostics.signedIn) {
                            item("diagnostics-route") { RouteDiagnostics(diagnostics) }
                        }
                        if (diagnostics.onOpenBrowser != null || diagnostics.system != null) {
                            item("diagnostics-browser") { BrowserDiagnostics(diagnostics) }
                            item("diagnostics-system") { SystemDiagnostics(diagnostics) }
                        }
                        item("diagnostics-cameras") { CameraDiagnostics(diagnostics) }
                    }
                    item("diagnostics-results") {
                        DiagnosticResults(status, details, checking && !refreshing)
                    }
                    if (diagnostics != null) {
                        item("diagnostics-feedback") {
                            SettingsGroup {
                                SettingsRow(
                                    stringResource(Res.string.diag_feedback), SettingsIcon.EDIT,
                                    summary = if (diagnostics.onFeedback == null) stringResource(Res.string.diag_login)
                                        else diagnostics.feedbackWaitLabel(),
                                    enabled = diagnostics.onFeedback != null && diagnostics.feedbackWaitSeconds == 0,
                                    onClick = { feedback = true },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (diagnostics != null) {
        if (report && diagnostics.signedIn && !diagnostics.ip.isNullOrBlank() &&
            (diagnostics.onReport != null || diagnostics.reported)) {
            DiagnosticsForm(diagnostics, correction = true) { report = false }
        } else if (feedback && diagnostics.onFeedback != null) {
            DiagnosticsForm(diagnostics, correction = false) { feedback = false }
        }
    }
}

@Composable
private fun DiagnosticResults(status: String, details: List<String>, checking: Boolean) {
    SettingsGroup(stringResource(Res.string.diagnostics_results)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppText(
                text = status,
                style = RinloType.section,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (checking) {
                AppProgress(modifier = Modifier.fillMaxWidth())
            }
            details.forEach { detail ->
                AppText(text = detail, style = RinloType.detail)
            }
        }
    }
}
