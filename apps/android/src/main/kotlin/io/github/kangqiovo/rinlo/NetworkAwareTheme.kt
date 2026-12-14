package io.github.kangqiovo.rinlo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.kangqiovo.rinlo.session.observeSessionNetwork
import io.github.kangqiovo.rinlo.ui.HomeRoute
import io.github.kangqiovo.rinlo.ui.NetworkStatusLayout
import io.github.kangqiovo.rinlo.ui.NetworkWarning
import io.github.kangqiovo.rinlo.ui.RinloAppearance
import io.github.kangqiovo.rinlo.ui.RinloBuildNotice
import io.github.kangqiovo.rinlo.ui.RinloBuildNoticeLayer
import io.github.kangqiovo.rinlo.ui.RinloTheme

internal fun HomeRoute.usesNetwork(): Boolean = when (this) {
    HomeRoute.APPEARANCE, HomeRoute.CHAT_SETTINGS, HomeRoute.CHAT_STORAGE_LOCAL,
    HomeRoute.CHAT_MIGRATION, HomeRoute.OTHER_SETTINGS, HomeRoute.PRIVACY_SETTINGS, HomeRoute.PERMISSIONS, HomeRoute.NOTIFICATIONS, HomeRoute.ABOUT,
    HomeRoute.APP_CREDITS, HomeRoute.APP_PRIVACY, HomeRoute.APP_AUTHOR, HomeRoute.CHAT_CAMERA,
    HomeRoute.CHAT_VOICE -> false
    else -> true
}

@Composable
internal fun NetworkAwareTheme(
    appearance: RinloAppearance, showStatus: Boolean, buildNotice: RinloBuildNotice?,
    content: @Composable (NetworkHealth) -> Unit,
) {
    val app = LocalContext.current.applicationContext
    if (appearance.privacy.hideNoticePreviews) {
        LaunchedEffect(app) { dismissVisibleNoticePreviews(app) }
    }
    val health by remember(app) { NetworkHealthMonitor.observe(app) }
        .collectAsStateWithLifecycle(initialValue = NetworkHealth.HEALTHY)
    DisposableEffect(app) {
        val registration = observeSessionNetwork {
            val sample = NetworkHealthMonitor.beginRequest()
            val finish: (Boolean) -> Unit = { success ->
                if (success) sample.response() else sample.timeout()
            }
            finish
        }
        onDispose { registration.close() }
    }
    val warning = when (health) {
        NetworkHealth.HEALTHY -> null
        NetworkHealth.OFFLINE -> NetworkWarning.OFFLINE
        NetworkHealth.WEAK -> NetworkWarning.WEAK
    }
    RinloTheme(appearance) {
        RinloBuildNoticeLayer(buildNotice) {
            NetworkStatusLayout(if (showStatus) warning else null) { content(health) }
        }
    }
}
