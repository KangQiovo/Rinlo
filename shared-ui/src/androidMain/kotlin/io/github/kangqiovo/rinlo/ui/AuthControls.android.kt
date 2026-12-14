package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.auth_hide_password
import io.github.kangqiovo.rinlo.ui.resources.auth_show_password
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Email
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Key
import top.yukonga.miuix.kmp.icon.symbol.MyDevice
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Profile
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.icon.symbol.SecurityStatus
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.icon.symbol.Unlock
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal actual fun AuthButton(
    label: String,
    icon: AuthIcon,
    onClick: () -> Unit,
    enabled: Boolean,
    primary: Boolean,
    loading: Boolean,
) {
    val colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors()
    val active = enabled && !loading
    val tint = if (active) colors.contentColor else colors.disabledContentColor
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { if (loading) liveRegion = LiveRegionMode.Polite },
        enabled = active,
        colors = colors,
        minHeight = 48.dp,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (loading) {
            InfiniteProgressIndicator(modifier = Modifier.progressSemantics(), size = 20.dp, color = tint)
        } else {
            val symbol = when (icon) {
                AuthIcon.SignIn -> MiuixIcons.Symbol.Unlock
                AuthIcon.CreateAccount -> MiuixIcons.Symbol.AddCircle
                AuthIcon.SavedPassword -> MiuixIcons.Symbol.Key
                AuthIcon.Reset -> MiuixIcons.Symbol.Reset
                AuthIcon.SwitchAccount -> MiuixIcons.Symbol.Profile
                AuthIcon.Back -> MiuixIcons.Symbol.Back
                AuthIcon.SendCode -> MiuixIcons.Symbol.Email
                AuthIcon.Confirm -> MiuixIcons.Symbol.Ok
                AuthIcon.TrustedDevice -> MiuixIcons.Symbol.MyDevice
                AuthIcon.Authenticator -> MiuixIcons.Symbol.SecurityStatus
                AuthIcon.Cancel -> MiuixIcons.Symbol.Close1
            }
            Icon(rememberSymbolPainter(symbol), null, Modifier.size(20.dp), tint)
        }
        Spacer(Modifier.width(8.dp))
        Text(label, color = tint, style = MiuixTheme.textStyles.button, textAlign = TextAlign.Center)
    }
}

@Composable
internal actual fun PasswordVisibilityButton(visible: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(if (visible) Res.string.auth_hide_password else Res.string.auth_show_password)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.labelIconAction(label, enabled, action = onClick),
        minWidth = 48.dp, minHeight = 48.dp,
    ) {
        Icon(
            painter = rememberSymbolPainter(if (visible) MiuixIcons.Symbol.Hide else MiuixIcons.Symbol.Show),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = LocalRinloColors.current.muted,
        )
    }
}
