package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal enum class AuthIcon {
    SignIn, CreateAccount, SavedPassword, Reset, SwitchAccount, Back, SendCode,
    Confirm, TrustedDevice, Authenticator, Cancel,
}

@Composable
internal fun AuthForm(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        val compactHeight = maxHeight < 320.dp
        // Fill spare height, but keep the footer after the actions when the IME or large text needs more room.
        Column(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(
                    horizontal = if (maxWidth < 360.dp) 16.dp else 24.dp,
                    vertical = if (compactHeight) 12.dp else 24.dp,
                ),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
            AppText(
                text = "©KangQi 2026",
                modifier = Modifier.fillMaxWidth().padding(top = if (compactHeight) 16.dp else 28.dp),
                style = RinloType.caption.copy(textAlign = TextAlign.Center),
                color = LocalRinloColors.current.muted,
            )
        }
    }
}

@Composable
internal fun AuthFailureNotice(message: String, detail: String? = null) =
    OperationIssueDialog(message, secure = true, detail = detail)

@Composable
internal expect fun AuthButton(
    label: String,
    icon: AuthIcon,
    onClick: () -> Unit,
    enabled: Boolean = true,
    primary: Boolean = false,
    loading: Boolean = false,
)

@Composable
internal expect fun PasswordVisibilityButton(visible: Boolean, enabled: Boolean, onClick: () -> Unit)

@Composable
internal expect fun AccountAppealEntry(initial: String)
