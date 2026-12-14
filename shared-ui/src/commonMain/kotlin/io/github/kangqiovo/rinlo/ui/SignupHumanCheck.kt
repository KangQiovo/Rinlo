package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.SignupTurnstile
import io.github.kangqiovo.rinlo.session.SignupTurnstileResult
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

@Composable
internal expect fun SignupTurnstileWidget(
    challenge: SignupTurnstile,
    compact: Boolean,
    dark: Boolean,
    modifier: Modifier,
    onReady: () -> Unit,
    onResult: (SignupTurnstileResult) -> Unit,
)

@Composable
internal fun SignupHumanCheck(
    challenge: SignupTurnstile, active: Boolean, onResult: (SignupTurnstileResult) -> Unit,
) {
    val area = remember { BringIntoViewRequester() }
    val dark = LocalRinloColors.current.panel.luminance() < .45f
    LaunchedEffect(challenge, active) {
        if (active) {
            withFrameNanos { }
            area.bringIntoView()
        }
    }
    AppSurface(Modifier.fillMaxWidth().bringIntoViewRequester(area), shape = PanelShape) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppText(stringResource(Res.string.signup_human_title), style = RinloType.body)
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val compact = maxWidth < 306.dp
                Box(Modifier.fillMaxWidth().height(if (compact) 146.dp else 72.dp), contentAlignment = Alignment.Center) {
                    if (active) key(challenge, compact, dark) {
                        var ready by remember { mutableStateOf(false) }
                        LaunchedEffect(ready) {
                            if (!ready) {
                                delay(25_000)
                                onResult(SignupTurnstileResult.Error(SignupTurnstileResult.Error.Stage.Timeout))
                            }
                        }
                        SignupTurnstileWidget(challenge, compact, dark, Modifier.fillMaxSize(), { ready = true }, onResult)
                        if (!ready) AppProgress()
                    }
                }
            }
            AuthButton(
                stringResource(Res.string.signup_human_cancel), AuthIcon.Cancel,
                onClick = { onResult(SignupTurnstileResult.Cancelled) }, enabled = active,
            )
        }
    }
}
