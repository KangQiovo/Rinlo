package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.chat_card_share_profile
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Contacts
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Forward
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.LikeSelected
import top.yukonga.miuix.kmp.icon.symbol.Messages
import top.yukonga.miuix.kmp.icon.symbol.Privacy
import top.yukonga.miuix.kmp.icon.symbol.Reply
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val MomentsActionIcon.symbol
    get() = when (this) {
        MomentsActionIcon.Like -> MiuixIcons.Symbol.LikeSelected
        MomentsActionIcon.Comments, MomentsActionIcon.Message -> MiuixIcons.Symbol.Messages
        MomentsActionIcon.Repost -> MiuixIcons.Symbol.Forward
        MomentsActionIcon.Share -> MiuixIcons.Symbol.Share
        MomentsActionIcon.Contact -> MiuixIcons.Symbol.Contacts
        MomentsActionIcon.Audience -> MiuixIcons.Symbol.Privacy
        MomentsActionIcon.Delete -> MiuixIcons.Symbol.Delete
        MomentsActionIcon.Reply -> MiuixIcons.Symbol.Reply
        MomentsActionIcon.Details -> MiuixIcons.Symbol.Info
    }

@Composable
internal actual fun MomentsMenuIcon(icon: MomentsActionIcon) {
    Icon(
        painter = rememberSymbolPainter(icon.symbol, defaultSize = 22.dp),
        contentDescription = null,
        modifier = Modifier.size(22.dp),
        tint = LocalRinloColors.current.muted,
    )
}

@Composable
internal actual fun MomentsProfileActionButton(
    icon: MomentsActionIcon,
    label: String,
    modifier: Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val primary = icon != MomentsActionIcon.Share
    // Profile and post share actions can both be on screen at once.
    val actionLabel = if (primary) label else stringResource(Res.string.chat_card_share_profile)
    val action = modifier.labelIconAction(actionLabel, enabled, action = onClick)
    val margin = PaddingValues(horizontal = 7.dp, vertical = 8.dp)
    val content: @Composable RowScope.() -> Unit = {
        Icon(rememberSymbolPainter(icon.symbol, defaultSize = 16.dp), contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, style = MiuixTheme.textStyles.button, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (LocalPageBackdrop.current != null) {
        GlassDialogButton(
            onClick = onClick, modifier = action, enabled = enabled, minWidth = 48.dp, minHeight = 48.dp,
            role = if (primary) GlassDialogButtonRole.Primary else GlassDialogButtonRole.Normal,
            insideMargin = margin, content = content,
        )
    } else {
        Button(
            onClick = onClick, modifier = action, enabled = enabled, minWidth = 48.dp, minHeight = 48.dp,
            colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
            insideMargin = margin, content = content,
        )
    }
}

@Composable
internal actual fun MomentsActionButton(
    icon: MomentsActionIcon,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    selectedState: Boolean?,
) {
    val colors = ButtonDefaults.buttonColors()
    val textColor = if (enabled) colors.contentColor else colors.disabledContentColor
    val background = if (enabled) colors.color else colors.disabledColor
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .clip(RoundedCornerShape(ButtonDefaults.CornerRadius))
            .background(background)
            .labelIconAction(label, enabled, selectedState, action = onClick),
        enabled = enabled,
        minWidth = 48.dp,
        minHeight = 48.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Animate a confirmed change, never an optimistic tap. Keep the Miuix
            // button's layout and hit area steady as the heart grows and settles.
            val selected = if (selectedState == true) 1f else 0f
            val progress = if (selectedState != null && pageMotionAllowed()) {
                val value by animateFloatAsState(selected, tween(185), label = "Moments like")
                value
            } else selected
            val iconSize = Modifier.size(16.dp)
            Icon(
                painter = rememberSymbolPainter(icon.symbol, defaultSize = 16.dp),
                contentDescription = null,
                modifier = if (progress == selected) iconSize else iconSize.graphicsLayer {
                    scaleX = 1f + 0.8f * progress * (1f - progress)
                    scaleY = scaleX
                },
                tint = if (enabled && selectedState != null) lerp(textColor, MiuixTheme.colorScheme.primary, progress)
                    else textColor,
            )
            Spacer(Modifier.width(5.dp))
            Text(label, style = MiuixTheme.textStyles.button, color = textColor)
        }
    }
}
