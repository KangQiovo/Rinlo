package io.github.kangqiovo.rinlo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Exact foreground paths from assets/brand/icon-foreground.svg.
 * Keep the 108-unit viewport: platform masks and the in-app mark share one source shape.
 */
internal val RinloBrandMark: ImageVector = ImageVector.Builder(
    name = "Rinlo",
    defaultWidth = 108.dp,
    defaultHeight = 108.dp,
    viewportWidth = 108f,
    viewportHeight = 108f,
).apply {
    addPath(
        pathData = addPathNodes(
            "M49 28 H46 C35 28 27 36 27 47 V53 C27 64 35 72 46 72 " +
                "H48 V80 L61 64 H46 C39 64 35 60 35 53 V47 " +
                "C35 40 39 36 46 36 H49 C51.21 36 53 34.21 53 32 " +
                "C53 29.79 51.21 28 49 28 Z",
        ),
        fill = SolidColor(Color.White),
    )
    addPath(
        pathData = addPathNodes(
            "M59 80 H62 C73 80 81 72 81 61 V55 C81 44 73 36 62 36 " +
                "H60 V28 L47 44 H62 C69 44 73 48 73 55 V61 " +
                "C73 68 69 72 62 72 H59 C56.79 72 55 73.79 55 76 " +
                "C55 78.21 56.79 80 59 80 Z",
        ),
        fill = SolidColor(Color.White),
    )
}.build()
