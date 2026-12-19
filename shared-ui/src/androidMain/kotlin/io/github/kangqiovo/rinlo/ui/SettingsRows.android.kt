package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.nickname_cancel
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Phone
import top.yukonga.miuix.kmp.icon.symbol.PlaybackSpeed
import top.yukonga.miuix.kmp.icon.symbol.Read
import top.yukonga.miuix.kmp.icon.symbol.Videography
import top.yukonga.miuix.kmp.icon.symbol.AccountsSync
import top.yukonga.miuix.kmp.icon.symbol.ConnectionSpeed
import top.yukonga.miuix.kmp.icon.symbol.IdCard
import top.yukonga.miuix.kmp.icon.symbol.ControlCenter
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Contacts
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.icon.symbol.Messages
import top.yukonga.miuix.kmp.icon.symbol.NewMessage
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.ReplyAll
import top.yukonga.miuix.kmp.icon.symbol.NotificationsStatusBar
import top.yukonga.miuix.kmp.icon.symbol.Community
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.AppSettings
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Email
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.SystemUpdate
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.MyDevice
import top.yukonga.miuix.kmp.icon.symbol.Notifications
import top.yukonga.miuix.kmp.icon.symbol.Power
import top.yukonga.miuix.kmp.icon.symbol.Privacy
import top.yukonga.miuix.kmp.icon.symbol.Profile
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SecurityStatus
import top.yukonga.miuix.kmp.icon.symbol.SystemPersonalization
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val SettingsRowPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)

@Composable
internal actual fun SettingsRow(
    title: String,
    icon: SettingsIcon?,
    summary: String?,
    value: String?,
    leading: (@Composable () -> Unit)?,
    trailing: (@Composable () -> Unit)?,
    enabled: Boolean,
    showArrow: Boolean,
    destructive: Boolean,
    modifier: Modifier,
    radioSelected: Boolean?,
    onClick: (() -> Unit)?,
) {
    val colors = LocalRinloColors.current
    val showChevron = onClick != null && showArrow && radioSelected == null
    BasicComponent(
        modifier = modifier.fillMaxWidth().heightIn(min = 54.dp)
            .then(if (radioSelected == null) Modifier else Modifier.semantics {
                role = Role.RadioButton
                selected = radioSelected
            }),
        title = title,
        titleColor = if (destructive) BasicComponentDefaults.titleColor(color = colors.error) else BasicComponentDefaults.titleColor(),
        summary = summary?.takeIf(String::isNotBlank),
        startAction = leading ?: icon?.let { symbol -> { SettingsGlyph(symbol, tint = if (destructive) colors.error else colors.muted) } },
        endActions = if (value != null || trailing != null || showChevron || radioSelected != null) {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (value != null) Text(
                        text = value,
                        modifier = Modifier.widthIn(max = 132.dp),
                        color = colors.muted,
                        style = MiuixTheme.textStyles.body2,
                        maxLines = 2,
                        textAlign = TextAlign.End,
                        overflow = TextOverflow.Ellipsis,
                    )
                    trailing?.invoke()
                    if (radioSelected != null) RadioButton(
                        selected = radioSelected, enabled = enabled, onClick = null,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                    if (showChevron) Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                        contentDescription = null,
                        modifier = Modifier.size(19.dp),
                        tint = colors.muted,
                    )
                }
            }
        } else null,
        insideMargin = SettingsRowPadding,
        onClick = onClick,
        role = when {
            radioSelected != null -> Role.RadioButton
            onClick != null -> Role.Button
            else -> null
        },
        enabled = enabled,
    )
}

@Composable
internal actual fun SettingsIconButton(icon: SettingsIcon, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, minWidth = 48.dp, minHeight = 48.dp) {
        SettingsGlyph(icon, label, LocalRinloColors.current.primary)
    }
}

@Composable
private fun SettingsGlyph(icon: SettingsIcon, label: String? = null, tint: Color = LocalRinloColors.current.muted) {
    val symbol = when (icon) {
        SettingsIcon.ADMIN -> MiuixIcons.Symbol.ControlCenter
        SettingsIcon.OVERVIEW -> MiuixIcons.Symbol.DigitalStatistics
        SettingsIcon.MEMBERS -> MiuixIcons.Symbol.Contacts
        SettingsIcon.RANK -> MiuixIcons.Symbol.Sort1
        SettingsIcon.ROOMS -> MiuixIcons.Symbol.Messages
        SettingsIcon.INVITES -> MiuixIcons.Symbol.AddCircle
        SettingsIcon.RECALLS -> MiuixIcons.Symbol.ReplyAll
        SettingsIcon.ANNOUNCEMENTS -> MiuixIcons.Symbol.NotificationsStatusBar
        SettingsIcon.MOMENTS -> MiuixIcons.Symbol.Community
        SettingsIcon.ADD -> MiuixIcons.Symbol.Add
        SettingsIcon.PROFILE -> MiuixIcons.Symbol.Profile
        SettingsIcon.ACCOUNT_ID -> MiuixIcons.Symbol.IdCard
        SettingsIcon.SWITCH_ACCOUNT -> MiuixIcons.Symbol.AccountsSync
        SettingsIcon.SERVICES -> MiuixIcons.Symbol.ConnectionSpeed
        SettingsIcon.COLOR -> MiuixIcons.Symbol.Image
        SettingsIcon.EDIT -> MiuixIcons.Symbol.Edit
        SettingsIcon.FONT -> MiuixIcons.Symbol.Read
        SettingsIcon.PLAYBACK_SPEED -> MiuixIcons.Symbol.PlaybackSpeed
        SettingsIcon.COPY -> MiuixIcons.Symbol.Copy
        SettingsIcon.EMAIL -> MiuixIcons.Symbol.Email
        SettingsIcon.DEVICES -> MiuixIcons.Symbol.MyDevice
        SettingsIcon.APPEARANCE, SettingsIcon.THEME -> MiuixIcons.Symbol.SystemPersonalization
        SettingsIcon.AI -> MiuixIcons.Symbol.Ai
        SettingsIcon.CHAT_SETTINGS -> MiuixIcons.Symbol.NewMessage
        SettingsIcon.PRIVACY_SETTINGS -> MiuixIcons.Symbol.Lock
        SettingsIcon.PERMISSIONS -> MiuixIcons.Symbol.Privacy
        SettingsIcon.NOTIFICATIONS -> MiuixIcons.Symbol.Notifications
        SettingsIcon.DIAGNOSTICS -> MiuixIcons.Symbol.SecurityStatus
        SettingsIcon.APP_UPDATE -> MiuixIcons.Symbol.SystemUpdate
        SettingsIcon.ABOUT -> MiuixIcons.Symbol.Info
        SettingsIcon.SIGN_OUT -> MiuixIcons.Symbol.Power
        SettingsIcon.EXTERNAL_BROWSER -> MiuixIcons.Symbol.Share
        SettingsIcon.RESET -> MiuixIcons.Symbol.Reset
        SettingsIcon.DELETE -> MiuixIcons.Symbol.Delete
        SettingsIcon.CALL_VOICE -> MiuixIcons.Symbol.Phone
        SettingsIcon.CALL_VIDEO -> MiuixIcons.Symbol.Videography
        SettingsIcon.SEARCH -> MiuixIcons.Symbol.Search
        SettingsIcon.LANGUAGE, SettingsIcon.NAVIGATION -> MiuixIcons.Symbol.AppSettings
    }
    Icon(painter = rememberSymbolPainter(symbol), contentDescription = label, modifier = Modifier.size(24.dp), tint = tint)
}

@Composable
internal actual fun SettingsChoice(title: String, icon: SettingsIcon, options: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    val backdrop = LocalPageBackdrop.current
    if (backdrop != null) {
        GlassDropdownPreference(
            onSelectedIndexChange = onSelect,
            items = options,
            selectedIndex = selectedIndex,
            title = title,
            backdrop = backdrop,
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            insideMargin = SettingsRowPadding,
            startAction = { SettingsGlyph(icon) },
        )
    } else {
        var open by remember { mutableStateOf(false) }
        SettingsRow(title, icon = icon, value = options.getOrNull(selectedIndex), enabled = options.isNotEmpty(), onClick = { open = true })
        RinloDialog(
            placement = LocalDialogPlacement.current ?: DialogPlacement.Bottom,
            show = open, onDismiss = { open = false }, title = title) {
            Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                options.forEachIndexed { index, option ->
                    BasicComponent(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { selected = selectedIndex == index },
                        title = option,
                        insideMargin = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                        endActions = {
                            RadioButton(selectedIndex == index, onClick = null, modifier = Modifier.clearAndSetSemantics {})
                        },
                        role = Role.RadioButton,
                        onClick = {
                            open = false
                            onSelect(index)
                        },
                    )
                }
                RinloDialogAction(stringResource(Res.string.nickname_cancel), onClick = { open = false }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal actual fun PresenceChevron(expanded: Boolean) {
    val angle by animateFloatAsState(if (expanded) -90f else 90f, label = "PresenceChevron")
    Icon(
        painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
        contentDescription = null,
        modifier = Modifier.size(16.dp).rotate(angle),
        tint = LocalRinloColors.current.muted,
    )
}
