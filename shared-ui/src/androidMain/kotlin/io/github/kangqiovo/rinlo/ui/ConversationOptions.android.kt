package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.FavoritesFill
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.NotificationMuted
import top.yukonga.miuix.kmp.icon.symbol.Pin
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal actual fun ConversationOptionsButton(onClick: () -> Unit) {
    val symbol: @Composable () -> Unit = {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
            contentDescription = stringResource(Res.string.room_options_title),
            tint = LocalRinloColors.current.content,
        )
    }
    if (LocalPageBackdrop.current != null) {
        GlassIconButton(onClick = onClick) { symbol() }
    } else {
        IconButton(onClick = onClick, minWidth = 48.dp, minHeight = 48.dp) { symbol() }
    }
}

@Composable
internal actual fun ConversationOptionBadges(pinned: Boolean, muted: Boolean, favorite: Boolean) {
    val tint = LocalRinloColors.current.muted
    if (favorite) Icon(
        painter = rememberSymbolPainter(MiuixIcons.Symbol.FavoritesFill, defaultSize = 16.dp),
        contentDescription = stringResource(Res.string.room_favorite),
        modifier = Modifier.size(16.dp),
        tint = LocalRinloColors.current.primary,
    )
    if (pinned) Icon(
        painter = rememberSymbolPainter(MiuixIcons.Symbol.Pin, defaultSize = 16.dp),
        contentDescription = stringResource(Res.string.room_options_pinned),
        modifier = Modifier.size(16.dp),
        tint = tint,
    )
    if (muted) Icon(
        painter = rememberSymbolPainter(MiuixIcons.Symbol.NotificationMuted, defaultSize = 16.dp),
        contentDescription = stringResource(Res.string.room_options_mute),
        modifier = Modifier.size(16.dp),
        tint = tint,
    )
}
