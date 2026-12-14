package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.totp_qr_content_description
import io.github.kangqiovo.rinlo.ui.resources.totp_qr_unavailable
import org.jetbrains.compose.resources.stringResource

@Composable
internal actual fun AuthenticatorQr(account: String, seed: CharArray, modifier: Modifier) {
    val grid = remember(account, seed) { encodeAuthenticatorQr(account, seed) }
    if (grid == null) {
        AppText(stringResource(Res.string.totp_qr_unavailable), style = RinloType.detail)
        return
    }
    DisposableEffect(grid) { onDispose { grid.clear() } }
    val description = stringResource(Res.string.totp_qr_content_description)
    Canvas(
        modifier.widthIn(max = 216.dp).fillMaxWidth().aspectRatio(1f).semantics {
            contentDescription = description
            role = Role.Image
        },
    ) {
        drawRect(Color.White)
        val module = minOf(size.width.toInt() / grid.width, size.height.toInt() / grid.height)
        if (module == 0) return@Canvas
        val left = (size.width.toInt() - module * grid.width) / 2
        val top = (size.height.toInt() - module * grid.height) / 2
        val moduleSize = Size(module.toFloat(), module.toFloat())
        for (y in 0 until grid.height) {
            for (x in 0 until grid.width) {
                if (grid.get(x, y)) {
                    drawRect(Color.Black, Offset((left + x * module).toFloat(), (top + y * module).toFloat()), moduleSize)
                }
            }
        }
    }
}
