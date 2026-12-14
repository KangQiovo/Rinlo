package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.network_offline
import io.github.kangqiovo.rinlo.ui.resources.network_weak
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

enum class NetworkWarning { OFFLINE, WEAK }

internal val LocalBannerConsumesStatusBar = compositionLocalOf { false }

/** Keep the same page composition while the connection changes. Reserve space above
 * the navigation host, consuming the status inset exactly once when a banner is shown. */
@Composable
fun NetworkStatusLayout(warning: NetworkWarning?, content: @Composable () -> Unit) {
    val colors = LocalRinloColors.current
    val safe = WindowInsets.safeDrawing
    Column(
        Modifier.fillMaxSize().background(colors.background)
            .then(if (warning == null) Modifier else Modifier.windowInsetsPadding(safe.only(WindowInsetsSides.Top))),
    ) {
        if (warning != null) {
            AppSurface(color = colors.errorContainer, contentColor = colors.onErrorContainer) {
                Row(
                    Modifier.fillMaxWidth().windowInsetsPadding(safe.only(WindowInsetsSides.Horizontal))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painter = rememberSymbolPainter(MiuixIcons.Symbol.Info), contentDescription = null,
                        tint = colors.onErrorContainer, modifier = Modifier.size(18.dp))
                    AppText(
                        stringResource(if (warning == NetworkWarning.OFFLINE) Res.string.network_offline else Res.string.network_weak),
                        style = RinloType.detail, color = colors.onErrorContainer,
                    )
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), propagateMinConstraints = true) {
            CompositionLocalProvider(
                LocalBannerConsumesStatusBar provides (warning != null),
                LocalChatMediaOffline provides (warning == NetworkWarning.OFFLINE),
                content = content,
            )
        }
    }
}
