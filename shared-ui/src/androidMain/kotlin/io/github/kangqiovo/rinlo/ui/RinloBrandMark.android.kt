package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource

@Composable
actual fun RinloAppIcon(modifier: Modifier) {
    // The in-app mode can differ from the launcher. Do not tint the brand with wallpaper colors.
    val dark = rinloPageBackground().luminance() < 0.5f
    val background = painterResource(if (dark) R.drawable.rinlo_icon_background_dark else R.drawable.rinlo_icon_background)
    val foreground = painterResource(if (dark) R.drawable.rinlo_icon_foreground_dark else R.drawable.rinlo_icon_foreground)
    Canvas(modifier) {
        // Draw the vectors at their final resolution before clipping the movement margin.
        // Scaling a cached 72-unit bitmap to 108 units blurs the small gaps and highlights.
        val plate = Size(size.maxDimension, size.maxDimension)
        val layer = Size(size.minDimension, size.minDimension) * (108f / 72f)
        clipRect {
            val backdrop = if (size.width == size.height) layer else plate
            translate((size.width - backdrop.width) / 2, (size.height - backdrop.height) / 2) {
                with(background) { draw(backdrop) }
            }
            translate((size.width - layer.width) / 2, (size.height - layer.height) / 2) {
                with(foreground) { draw(layer) }
            }
        }
    }
}
