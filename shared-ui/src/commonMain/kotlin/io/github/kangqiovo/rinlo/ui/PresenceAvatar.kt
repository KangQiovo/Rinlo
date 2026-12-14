package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.kangqiovo.rinlo.session.validatedClientVersion
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PresenceAvatar(
    status: RinloPresenceStatus?,
    modifier: Modifier = Modifier,
    inset: Dp = 0.dp,
    statusLabel: String? = null,
    content: @Composable () -> Unit,
) {
    Box(modifier) {
        content()
        if (status != null) {
            val colors = LocalRinloColors.current
            val lightSurface = colors.panel.luminance() >= 0.4f
            val dotColor = when {
                status.aiActive && lightSurface -> Color(0xFF1459C7)
                status.aiActive -> Color(0xFF7DAFFF)
                status.online && status.idle && lightSurface -> Color(0xFF926400)
                status.online && status.idle -> Color(0xFFF6CA55)
                status.online && lightSurface -> Color(0xFF187849)
                status.online -> Color(0xFF69D49A)
                lightSurface -> Color(0xFF626873)
                else -> Color(0xFF9197A1)
            }
            val label = statusLabel ?: presenceStatusLabel(status)
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .padding(end = inset, bottom = inset)
                    .size(10.dp)
                    .background(colors.panel, CircleShape)
                    .padding(1.5.dp)
                    .background(dotColor, CircleShape)
                    .semantics { contentDescription = label },
            )
        }
    }
}

@Composable
internal fun PresenceStatusText(status: RinloPresenceStatus?, modifier: Modifier = Modifier) {
    if (status == null) return
    val model = if (status.online) status.clients.firstOrNull()?.modelName else null
    AdaptiveClientLine(presenceStatusLabel(status), model, modifier, LocalRinloColors.current.muted)
}

/**
 * Presence is asynchronous and may be withheld. Keep the author and the next post stationary
 * even when a short label becomes a two-line client and model, or a lease is withdrawn.
 */
@Composable
internal fun MomentsPresenceLine(label: String?, model: String?) {
    val style = RinloType.caption
    val line = with(LocalDensity.current) { style.lineHeight.toDp() }
    Column(Modifier.fillMaxWidth().height(line * 2)) {
        if (label != null) {
            val muted = LocalRinloColors.current.muted
            AppText(label, style = style, color = muted, maxLines = if (model.isNullOrBlank()) 2 else 1,
                overflow = TextOverflow.Ellipsis)
            if (!model.isNullOrBlank()) {
                AppText(model, style = style, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Measure with the device font and scale. Never leave a separator at a line boundary. */
@Composable
internal fun presenceLine(header: String, modelName: String?, availablePx: Int, style: TextStyle): String {
    val model = modelName?.trim()?.takeIf { it.isNotBlank() } ?: return header
    if (header.isBlank()) return model
    val inline = "$header | $model"
    val width = rememberTextMeasurer().measure(inline, style = style, softWrap = false).size.width
    return if (width <= availablePx) inline else "$header\n$model"
}

@Composable
private fun AdaptiveClientLine(header: String, modelName: String?, modifier: Modifier, color: Color) {
    BoxWithConstraints(modifier) {
        AppText(presenceLine(header, modelName, constraints.maxWidth, RinloType.caption),
            style = RinloType.caption, color = color)
    }
}

internal fun androidClientName(channel: String?, version: String?, compact: Boolean = false): String = buildString {
    if (!compact) append("Rinlo ")
    append("Android")
    when (channel) {
        "debug" -> append(" Debug")
        "beta" -> if (version?.contains("-beta") != true) append(" Beta")
    }
    validatedClientVersion(version)?.let { append(' ').append(it) }
}

@Composable
private fun PresenceClient.clientName(compact: Boolean = false): String = when (platform) {
    PresencePlatform.ANDROID -> androidClientName(channel, version, compact)
    PresencePlatform.IOS -> stringResource(Res.string.client_ios)
    PresencePlatform.HARMONYOS -> stringResource(Res.string.client_harmonyos)
    PresencePlatform.WINDOWS -> stringResource(Res.string.client_windows)
    PresencePlatform.LINUX -> stringResource(Res.string.client_linux)
    PresencePlatform.MACOS -> stringResource(Res.string.client_macos)
    PresencePlatform.WEB -> stringResource(Res.string.client_web)
}

@Composable
internal fun ProfilePresence(status: RinloPresenceStatus?) {
    if (status == null || !status.online || status.clients.isEmpty()) {
        VpnLabeledLine(status?.online == true && status.vpnInChat) { PresenceStatusText(status, it) }
        return
    }
    val colors = LocalRinloColors.current
    val surface = colors.content.copy(alpha = if (colors.panel.luminance() < 0.4f) 0.09f else 0.055f)
        .compositeOver(colors.panel)
    val multiple = status.clients.size > 1
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // VPN and assistance describe the account, not necessarily the first device.
        if (multiple && (status.vpnInChat || status.idle || status.aiActive)) {
            VpnLabeledLine(status.vpnInChat) { modifier ->
                if (status.idle || status.aiActive) {
                    AppText(stringResource(status.labelResource()), modifier, style = RinloType.caption, color = colors.muted)
                }
            }
        }
        status.clients.forEach { client ->
            AppSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    VpnLabeledLine(!multiple && status.vpnInChat) { modifier ->
                        AppText(if (multiple) client.clientName() else presenceStatusLabel(status),
                            modifier, style = RinloType.detail, color = colors.content)
                    }
                    client.modelName?.takeIf { it.isNotBlank() }?.let { model ->
                        AppText(model, style = RinloType.caption, color = colors.muted)
                    }
                }
            }
        }
    }
}

/** Only the most recent live device supplies both network fields. The device itself belongs
 * on the profile, never in a chat header or that header's accessibility description. */
@Composable
internal fun chatNetworkStatus(status: RinloPresenceStatus): String {
    if (!status.online) return stringResource(Res.string.presence_offline)
    val client = status.clients.firstOrNull()
    val kind = client?.networkType
    val network = when (kind) {
        "wifi" -> "Wi-Fi"
        "ethernet" -> stringResource(Res.string.chat_ethernet)
        "cellular", "2g", "3g", "4g", "5g" -> {
            val type = if (kind == "cellular") stringResource(Res.string.chat_cellular) else kind.uppercase()
            val carrier = client.carrierName?.trim()?.takeIf { name ->
                name.length in 1..32 && name.none { it.isISOControl() || it.category == CharCategory.FORMAT }
            }
            if (carrier == null) type else stringResource(Res.string.chat_carrier_network, carrier, type)
        }
        else -> return stringResource(status.labelResource())
    }
    return if (status.idle || status.aiActive)
        stringResource(Res.string.client_activity, network, stringResource(status.labelResource()))
    else stringResource(Res.string.client_online, network)
}

@Composable
internal fun presenceStatusLabel(status: RinloPresenceStatus, compact: Boolean = false): String {
    val primary = status.clients.firstOrNull()
    if (status.online && primary != null) {
        val client = primary.clientName(compact)
        return if (status.aiActive || status.idle)
            stringResource(Res.string.client_activity, client, stringResource(status.labelResource()))
        else stringResource(Res.string.client_online, client)
    }
    val lastSeenAt = status.lastSeenAt
    return if (!status.aiActive && !status.online && lastSeenAt != null) {
        stringResource(Res.string.presence_last_seen, formatTimeWithSeconds(lastSeenAt))
    } else {
        stringResource(status.labelResource())
    }
}

private fun RinloPresenceStatus.labelResource() = when {
    aiActive -> Res.string.presence_ai_active
    online && idle -> Res.string.presence_idle
    online -> Res.string.presence_online
    else -> Res.string.presence_offline
}

@Composable
internal expect fun PresenceChevron(expanded: Boolean)
