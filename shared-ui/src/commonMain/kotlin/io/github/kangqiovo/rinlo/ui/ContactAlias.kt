package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom

/** Presentation only. Never put notes into a DirectRoom, notification, forwarded message or AI prompt. */
internal fun DirectRoom.localFriendAlias(styles: ConversationStyles?): String =
    if (group == null && !isSelf && membership == DirectMembership.JOINED)
        styles?.friendAlias(peerId).orEmpty() else ""

@Composable
internal fun readableAliasColor(): Color {
    val colors = LocalRinloColors.current
    return remember(colors.primary, colors.panel, colors.background) {
        colors.primary.readableOn(colors.panel.compositeOver(colors.background))
    }
}

@Composable
internal fun FriendNameWithAlias(name: String, alias: String) {
    val accent = readableAliasColor()
    val title = remember(name, alias, accent) {
        buildAnnotatedString {
            append(name)
            append("(")
            withStyle(SpanStyle(color = accent)) { append(alias) }
            append(")")
        }
    }
    AppText(title, style = RinloType.body.copy(color = LocalRinloColors.current.content),
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

// Measure the displayed tint (several miuix captions are translucent). Keep
// compliant colors unchanged, otherwise blend just enough toward black or white.
internal fun Color.readableOn(background: Color, minimum: Float = 4.55f): Color {
    val base = background.compositeOver(Color.White)
    val paper = base.luminance()
    fun meets(target: Color): Boolean {
        val ink = target.compositeOver(base).luminance()
        return (maxOf(ink, paper) + 0.05f) >= minimum * (minOf(ink, paper) + 0.05f)
    }
    if (meets(this)) return this
    val endpoint = if (paper >= 0.18f) Color.Black else Color.White
    var low = 0
    var high = 255
    while (high - low > 1) {
        val mid = (low + high) / 2
        val candidate = endpoint.copy(alpha = mid / 255f).compositeOver(this)
        if (meets(candidate)) high = mid else low = mid
    }
    return endpoint.copy(alpha = high / 255f).compositeOver(this)
}
