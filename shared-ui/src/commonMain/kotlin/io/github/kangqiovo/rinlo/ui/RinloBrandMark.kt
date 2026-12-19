package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/** The caller controls the mask. Use the same two optical layers as the platform icon. */
@Composable
expect fun RinloAppIcon(modifier: Modifier)

enum class HomeIconShape { SQUARE, WIDE, TALL }

/** Null on platforms without a home screen widget picker. */
val LocalHomeIconPin = staticCompositionLocalOf<((HomeIconShape) -> Boolean)?> { null }
