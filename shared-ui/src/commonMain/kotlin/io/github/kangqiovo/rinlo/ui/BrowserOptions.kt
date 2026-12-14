package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun OtherSettingsPage(top: Dp, current: WebDestination, onChange: (WebDestination) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = top).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsGroup {
            SettingsChoice(stringResource(Res.string.web_destination), SettingsIcon.SERVICES,
                listOf(stringResource(Res.string.web_ask), stringResource(Res.string.web_internal),
                    stringResource(Res.string.web_external)), current.ordinal) {
                onChange(WebDestination.entries[it])
            }
        }
        AppText(stringResource(Res.string.web_scope), Modifier.padding(horizontal = 6.dp),
            style = RinloType.detail, color = LocalRinloColors.current.muted)
    }
}

@Composable
fun BrowserChoiceDialog(host: String, login: Boolean, onDismiss: () -> Unit, choose: (Boolean) -> Unit) {
    RinloDialog(
        show = true, onDismiss = onDismiss, secure = true,
        title = stringResource(if (login) Res.string.web_choose_login else Res.string.web_choose),
        summary = host, scrollContent = true, translucentGlass = true, dismissOnOutside = false,
        placement = DialogPlacement.Bottom, renderInRootScaffold = false,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RinloDialogAction(stringResource(Res.string.web_internal), { choose(true) },
                primary = true, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.web_external), { choose(false) }, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.web_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}
