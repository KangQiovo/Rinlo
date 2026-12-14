package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

// Keep the upstream controller (including wallpaper changes and glass mode), then
// apply the same resolved palette to native controls and Rinlo's shared colors.
@Composable
internal fun ReadableMiuixTheme(controller: ThemeController, content: @Composable () -> Unit) {
    MiuixTheme(controller = controller) {
        val original = MiuixTheme.colorScheme
        val readable by remember(original) { derivedStateOf { original.readableText() } }
        MiuixTheme(colors = readable, content = content)
    }
}

private fun Colors.readableText(): Colors {
    if (surface.luminance() < 0.5f) return this
    val paper = listOf(surface, surfaceContainer, surfaceVariant, surfaceContainerHigh)
        .map { it.compositeOver(Color.White) }.minBy { it.luminance() }
    val accent = primary.readableOn(paper)
    val alert = error.readableOn(paper)
    return copy(
        onSurface = onSurface.readableOn(paper),
        onSurfaceContainer = onSurfaceContainer.readableOn(paper),
        onBackgroundVariant = onBackgroundVariant.readableOn(paper),
        onSurfaceSecondary = onSurfaceSecondary.readableOn(paper),
        onSurfaceVariantSummary = onSurfaceVariantSummary.readableOn(paper),
        onSurfaceVariantActions = onSurfaceVariantActions.readableOn(paper),
        onSurfaceContainerVariant = onSurfaceContainerVariant.readableOn(paper),
        onSurfaceContainerHigh = onSurfaceContainerHigh.readableOn(paper),
        primary = accent,
        onPrimary = onPrimary.readableOn(accent),
        onPrimaryContainer = onPrimaryContainer.readableOn(primaryContainer),
        onSecondaryVariant = onSecondaryVariant.readableOn(secondaryVariant),
        disabledOnPrimaryButton = disabledOnPrimaryButton.readableOn(disabledPrimaryButton, 3.05f),
        disabledOnSecondaryVariant = disabledOnSecondaryVariant.readableOn(disabledSecondaryVariant, 3.05f),
        error = alert,
        onError = onError.readableOn(alert),
        onErrorContainer = onErrorContainer.readableOn(errorContainer),
    )
}
