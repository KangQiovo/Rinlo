package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun WebAgentDialog(
    show: Boolean,
    selected: BrowserAgent,
    custom: String,
    onDismiss: () -> Unit,
    onChoose: (BrowserAgent, String) -> Unit,
) {
    var editing by remember(show) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun back() {
        if (editing) {
            focus.clearFocus()
            editing = false
        } else onDismiss()
    }
    RinloDialog(
        show = show, onDismiss = ::back, title = stringResource(Res.string.chat_web_agent),
        placement = DialogPlacement.Center, translucentGlass = true,
    ) {
        key(editing) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (editing) {
                    CustomAgentField(custom) { value ->
                        if (show) {
                            focus.clearFocus()
                            onChoose(BrowserAgent.CUSTOM, value)
                        }
                    }
                    RinloDialogAction(stringResource(Res.string.back), ::back, modifier = Modifier.fillMaxWidth())
                } else {
                    for (agent in BrowserAgent.entries) {
                        WebAgentChoice(stringResource(agent.label()), selected == agent) {
                            if (show) {
                                if (agent == BrowserAgent.CUSTOM) editing = true else onChoose(agent, custom)
                            }
                        }
                    }
                    RinloDialogAction(stringResource(Res.string.nickname_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun CustomAgentField(custom: String, apply: (String) -> Unit) {
    var value by remember(custom) { mutableStateOf(custom) }
    var touched by remember { mutableStateOf(false) }
    val valid = validCustomAgent(value)
    fun submit() {
        touched = true
        if (valid) apply(value.trim())
    }
    AppField(
        value = value,
        onValueChange = { touched = true; value = it },
        label = stringResource(Res.string.chat_web_agent_custom),
        fieldModifier = Modifier.testTag("rinlo-web-custom-agent"), cornerRadius = 24.dp,
        helper = stringResource(Res.string.chat_web_agent_hint), invalid = touched && !valid,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false, imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { submit() }),
    )
    RinloDialogAction(
        stringResource(Res.string.chat_web_agent_apply), ::submit, primary = true, enabled = valid,
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun BrowserAgent.label() = when (this) {
    BrowserAgent.SYSTEM -> Res.string.chat_web_agent_system
    BrowserAgent.ANDROID_PHONE -> Res.string.chat_web_agent_android_phone
    BrowserAgent.ANDROID_TABLET -> Res.string.chat_web_agent_android_tablet
    BrowserAgent.WINDOWS_CHROME -> Res.string.chat_web_agent_windows_chrome
    BrowserAgent.WINDOWS_IE -> Res.string.chat_web_agent_windows_ie
    BrowserAgent.MACOS -> Res.string.chat_web_agent_macos
    BrowserAgent.IPHONE -> Res.string.chat_web_agent_iphone
    BrowserAgent.IPAD -> Res.string.chat_web_agent_ipad
    BrowserAgent.SYMBIAN -> Res.string.chat_web_agent_symbian
    BrowserAgent.CUSTOM -> Res.string.chat_web_agent_custom
}

@Composable
internal expect fun WebAgentChoice(label: String, checked: Boolean, onClick: () -> Unit)
