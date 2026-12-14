package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Composable
expect fun RinloTheme(
    appearance: RinloAppearance = RinloAppearance(),
    content: @Composable () -> Unit,
)

@Immutable
internal data class RinloColors(
    val background: Color,
    val panel: Color,
    val content: Color,
    val muted: Color,
    val divider: Color,
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val error: Color,
    val errorContainer: Color,
    val onErrorContainer: Color,
)

internal val LocalRinloColors = staticCompositionLocalOf<RinloColors> {
    error("RinloTheme is required")
}

/** Opaque page surface after resolving the current miuix theme, including dynamic palettes. */
@Composable
fun rinloPageBackground(): Color = LocalRinloColors.current.background

internal object RinloType {
    val display = TextStyle(fontSize = 32.sp, lineHeight = 39.sp, fontWeight = FontWeight.Bold)
    val title = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
    val section = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 16.sp, lineHeight = 23.sp)
    val detail = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
    val caption = TextStyle(fontSize = 12.sp, lineHeight = 17.sp)
}
