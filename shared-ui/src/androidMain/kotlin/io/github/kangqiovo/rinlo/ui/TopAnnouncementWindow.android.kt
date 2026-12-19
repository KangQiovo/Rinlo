package io.github.kangqiovo.rinlo.ui

import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.announcement_close
import io.github.kangqiovo.rinlo.ui.resources.announcement_loading
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

/**
 * A normal, Activity-owned window can cover an existing full-screen preview, call or WebView
 * without dismantling its composition. Never attach an announcement to the system overlay.
 * Null is reserved for an explicit notification launch that is still checking the account.
 */
@Composable
fun TopAnnouncementWindow(
    announcement: ManagedAnnouncement?,
    canClose: Boolean,
    fullScreen: Boolean = false,
    pageRemainingSeconds: Int = announcement?.pageSeconds ?: 0,
    onClose: () -> Unit,
) {
    DismissUnderlyingKeyboard()
    val dismiss = { if (announcement == null || canClose) onClose() }
    PageDialogWindow(onDismissRequest = dismiss) {
        BackHandler(onBack = dismiss)
        key(announcement?.id, announcement?.revision) {
            if (announcement?.displayMode == "page") {
                AnnouncementDisplayPage(announcement, canClose, pageRemainingSeconds, onClose)
            } else if (announcement == null || fullScreen || announcement.newYear2027) {
                AnnouncementReader(announcement, canClose, onClose)
            } else {
                // A layer from the parent window cannot sample content in this window. Give
                // Miuix its own backdrop and scaffold, including for a native browser surface.
                val backdrop = if (LocalRinloAppearance.current.navigationStyle == RinloNavigationStyle.GLASS)
                    rememberLayerBackdrop(backgroundColor = LocalRinloColors.current.background) else null
                CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                    Scaffold(containerColor = Color.Transparent) {
                        val capture = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier
                        Box(Modifier.fillMaxSize().then(capture)) {
                            ManagedAnnouncementDialog(announcement, canClose, onClose)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal actual fun AnnouncementPageLayer(
    translucent: Boolean,
    background: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val window = remember(view) {
        generateSequence(view) { it.parent as? View }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
    }
    val blur = with(LocalDensity.current) { if (translucent) 24.dp.roundToPx() else 0 }
    DisposableEffect(window, blur) {
        // The article owns its own background. Dialog dim would otherwise darken even
        // a ten-percent page. Keep Android's modal touch and focus handling intact.
        val previousDim = window?.attributes?.dimAmount
        window?.setDimAmount(0f)
        window?.setBackgroundBlurRadius(blur)
        onDispose {
            if (previousDim != null) window?.setDimAmount(previousDim)
            window?.setBackgroundBlurRadius(0)
        }
    }
    // Capture only the backdrop in this window, never the close button itself.
    val layer = if (LocalRinloAppearance.current.navigationStyle == RinloNavigationStyle.GLASS)
        rememberLayerBackdrop(backgroundColor = if (translucent) Color.Transparent else LocalRinloColors.current.background)
    else null
    CompositionLocalProvider(LocalPageBackdrop provides layer) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val capture = if (layer != null) Modifier.layerBackdrop(layer) else Modifier
            Box(Modifier.fillMaxSize().then(capture)) { background() }
            content()
        }
    }
}

@Composable
internal actual fun AnnouncementPageClose(onClose: () -> Unit) {
    val colors = LocalRinloColors.current
    RinloFloatingAction(stringResource(Res.string.announcement_close), 48.dp, onClose,
        opacity = .72f, tint = colors.panel) {
        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1), null, Modifier.size(20.dp), colors.content)
    }
}

@Composable
private fun AnnouncementReader(announcement: ManagedAnnouncement?, canClose: Boolean, onClose: () -> Unit) {
    val colors = LocalRinloColors.current
    AppScaffold(topBar = {}) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (announcement?.newYear2027 == true && pageMotionAllowed()) NewYearFireworks(announcement.newYearSeconds)
            Column(
                Modifier.safeDrawingPadding().widthIn(max = 720.dp).fillMaxSize()
                    .padding(horizontal = 22.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (announcement == null) {
                    Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                        AppProgress()
                        AppText(stringResource(Res.string.announcement_loading), color = colors.muted)
                    }
                } else {
                    // Let long titles scroll with the message on short or landscape displays.
                    // The action and close deadline stay outside that viewport.
                    AnnouncementContent(announcement.markdown, announcement.html, Modifier.weight(1f).fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            if (announcement.newYear2027) AppText(announcement.newYearText, style = RinloType.title, color = colors.primary)
                            AppText(announcement.title, Modifier.semantics { heading() }, style = RinloType.title)
                        }
                    }
                }
                AnnouncementFooter(announcement, canClose, onClose)
            }
        }
    }
}
