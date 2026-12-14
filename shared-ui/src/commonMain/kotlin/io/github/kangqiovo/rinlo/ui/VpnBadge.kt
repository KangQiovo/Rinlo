package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Keep the network marker adjacent to its own label and reserve space for it before wrapping. */
@Composable
internal fun VpnLabeledLine(
    vpn: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    if (!vpn) {
        content(modifier)
        return
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        content(Modifier.weight(1f, fill = false))
        AppSurface(shape = RoundedCornerShape(5.dp), color = Color(0xFF155CCD)) {
            AppText(
                "VPN", Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                style = RinloType.caption.copy(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold),
                color = Color.White, maxLines = 1,
            )
        }
    }
}
