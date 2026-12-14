package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Displays enrollment material only inside the existing protected setup dialog. */
@Composable
internal expect fun AuthenticatorQr(account: String, seed: CharArray, modifier: Modifier = Modifier)
