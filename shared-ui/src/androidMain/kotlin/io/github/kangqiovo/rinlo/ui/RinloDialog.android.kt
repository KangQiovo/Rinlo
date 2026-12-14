package io.github.kangqiovo.rinlo.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import java.util.WeakHashMap
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassDialogDefaults
import top.yukonga.miuix.kmp.material.GlassColorBlendMode
import top.yukonga.miuix.kmp.material.GlassColorLayer
import top.yukonga.miuix.kmp.material.GlassMaterial
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal actual fun RinloDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    secure: Boolean,
    title: String?,
    summary: String?,
    scrollContent: Boolean,
    renderInRootScaffold: Boolean,
    placement: DialogPlacement?,
    translucentGlass: Boolean,
    dismissOnOutside: Boolean,
    content: @Composable () -> Unit,
) {
    // miuix 0.9.5 uses this override to choose centered vs bottom alignment and
    // the corresponding enter/exit motion. Keep its window inset and IME handling.
    // Resolve before miuix moves the body into its root overlay. Account approvals and
    // other secure decisions keep an independent default, even within a bottom menu.
    val anchor = when {
        placement != null -> placement
        secure -> DialogPlacement.Center
        else -> LocalDialogPlacement.current ?: DialogPlacement.Center
    }
    val centered = anchor == DialogPlacement.Center
    // Miuix funnels both scrim taps and system back into one callback. Consume
    // outside taps on decisions and forms, keeping deliberate Back in the dialog.
    val guard = centered || secure || !dismissOnOutside
    val onOutside: () -> Unit = if (guard) ({}) else onDismiss
    val safe = WindowInsets.safeDrawing
    val windowWidth = LocalWindowInfo.current.containerSize.width
    // The root overlay centers in physical window coordinates. Recenter its
    // surface between asymmetric cutouts and side navigation bars, also in RTL.
    val position = Modifier.layout { measurable, constraints ->
        val left = safe.getLeft(this, layoutDirection)
        val right = safe.getRight(this, layoutDirection)
        val width = (windowWidth - left - right).coerceIn(constraints.minWidth, constraints.maxWidth)
        val child = measurable.measure(constraints.copy(maxWidth = width))
        layout(child.width, child.height) {
            child.place((left - right) / 2, 0)
        }
    }
    val backdrop = LocalPageBackdrop.current
    // GlassDialog and OverlayDialog share the activity window, so focus alone cannot gate read receipts.
    val chatDialogs = LocalChatDialogCount.current
    if (show && chatDialogs != null) {
        DisposableEffect(chatDialogs) {
            chatDialogs.intValue++
            onDispose { chatDialogs.intValue-- }
        }
    }
    var closingSecure by remember { mutableStateOf(false) }
    SideEffect {
        if (show && secure) closingSecure = true
    }
    RinloSecureWindow(secure && (show || closingSecure))
    val dismissed = { closingSecure = false }
    val body: @Composable () -> Unit = {
        androidx.activity.compose.BackHandler(enabled = guard && show, onBack = onDismiss)
        val width = Modifier.fillMaxWidth()
        Column(
            modifier = if (scrollContent) width.verticalScroll(rememberScrollState()) else width,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            // The window-wide host sits above the pane that captured the backdrop.
            // Keep the same glass/standard choice for the dialog and all its actions.
            content = {
                CompositionLocalProvider(
                    LocalPageBackdrop provides backdrop,
                    LocalDialogPlacement provides anchor,
                ) { content() }
            },
        )
    }
    if (backdrop != null) {
        val glass = LocalRinloAppearance.current.glass
        val colors = LocalRinloColors.current
        // Update notices sit above a mostly monochrome page. A thinner top layer lets the
        // switch and other live page colours show through without exposing sharp text.
        val base = if (translucentGlass) GlassMaterial(
            blurRadius = 16.dp,
            first = GlassColorLayer(colors.panel.copy(alpha = .34f), GlassColorBlendMode.SrcOver),
        ) else GlassDialogDefaults.material()
        GlassDialog(
            show = show,
            modifier = position,
            largeScreen = centered,
            title = title,
            summary = summary,
            backdrop = backdrop,
            material = glass.material(base, colors.background),
            stroke = glass.stroke(GlassDialogDefaults.stroke()),
            renderInRootScaffold = renderInRootScaffold,
            onDismissRequest = onOutside,
            onDismissFinished = dismissed,
            content = body,
        )
    } else {
        OverlayDialog(
            show = show,
            modifier = position,
            largeScreen = centered,
            title = title,
            summary = summary,
            renderInRootScaffold = renderInRootScaffold,
            onDismissRequest = onOutside,
            onDismissFinished = dismissed,
            content = body,
        )
    }
}

@Composable
internal actual fun RinloDialogAction(
    label: String,
    onClick: () -> Unit,
    primary: Boolean,
    destructive: Boolean,
    enabled: Boolean,
    modifier: Modifier,
) {
    if (LocalPageBackdrop.current == null) {
        if (destructive) {
            val colors = LocalRinloColors.current
            TextButton(
                text = label,
                onClick = onClick,
                modifier = modifier,
                enabled = enabled,
                minWidth = 48.dp,
                minHeight = 48.dp,
                colors = ButtonDefaults.textButtonColors(color = colors.errorContainer, textColor = colors.onErrorContainer),
            )
        } else {
            AppButton(label, onClick, modifier = modifier, enabled = enabled, primary = primary)
        }
    } else {
        val role = when {
            destructive -> GlassDialogButtonRole.Destructive
            primary -> GlassDialogButtonRole.Primary
            else -> GlassDialogButtonRole.Normal
        }
        GlassDialogButton(onClick = onClick, modifier = modifier, enabled = enabled, role = role) {
            Text(label, style = MiuixTheme.textStyles.button)
        }
    }
}

private tailrec fun Context.hostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.hostActivity()
    else -> null
}

@Composable
internal fun RinloTaskThumbnail(surface: Color) {
    val activity = LocalContext.current.hostActivity() ?: return
    // Android draws protected task thumbnails itself. Supply one opaque color for
    // the entire fallback surface, including both bars, even during a secure dialog.
    val mask = surface.copy(alpha = 1f).toArgb()
    DisposableEffect(activity, mask) {
        activity.setTaskDescription(
            ActivityManager.TaskDescription.Builder()
                .setPrimaryColor(mask)
                .setBackgroundColor(mask)
                .setStatusBarColor(mask)
                .setNavigationBarColor(mask)
                .build(),
        )
        onDispose {}
    }
}

@Composable
internal fun RinloScreenPrivacy(privacy: RinloPrivacySettings) {
    val activity = LocalContext.current.hostActivity() ?: return
    RinloSecureWindow(privacy.blockCapture)
    val hideRecents = privacy.hideRecents || privacy.blockCapture
    DisposableEffect(activity, hideRecents) {
        activity.setRecentsScreenshotEnabled(!hideRecents)
        // The Activity owns the setting. Do not reveal its last frame during teardown.
        onDispose {}
    }
}

/** Share the same window lease across account challenges, secure dialogs and the privacy switch. */
@Composable
fun RinloSecureWindow(enabled: Boolean) {
    if (!enabled) return
    val window = LocalContext.current.hostActivity()?.window ?: return
    DisposableEffect(window) {
        SecureDialogWindows.acquire(window)
        onDispose { SecureDialogWindows.release(window) }
    }
}

/** Preserve an existing secure flag, including when native overlay transitions overlap. */
private object SecureDialogWindows {
    private data class Lease(val initiallySecure: Boolean, var users: Int = 1)
    private val leases = WeakHashMap<Window, Lease>()
    private const val Flag = WindowManager.LayoutParams.FLAG_SECURE

    fun acquire(window: Window) {
        val active = leases[window]
        if (active == null) {
            leases[window] = Lease(window.attributes.flags and Flag != 0)
            window.addFlags(Flag)
        } else {
            active.users++
        }
    }

    fun release(window: Window) {
        val active = leases[window] ?: return
        if (--active.users == 0) {
            if (!active.initiallySecure) window.clearFlags(Flag)
            leases.remove(window)
        }
    }
}
