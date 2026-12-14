package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

/** Mount at the page, outside scrolling items. Only the acknowledgement bit survives recreation. */
@Composable
internal fun OperationIssueDialog(
    message: String,
    onDismiss: () -> Unit = {},
    retry: (() -> Unit)? = null,
    secure: Boolean = false,
    detail: String? = null,
) {
    var acknowledged by rememberSaveable(message, detail) { mutableStateOf(false) }
    val close = {
        if (!acknowledged) {
            acknowledged = true
            onDismiss()
        }
    }
    RinloDialog(
        show = !acknowledged, title = stringResource(Res.string.operation_issue_title),
        summary = message, onDismiss = close, translucentGlass = true,
        dismissOnOutside = false, secure = secure, scrollContent = true,
    ) {
        if (detail != null) AppText(detail, style = RinloType.detail)
        if (retry != null) {
            RinloDialogAction(stringResource(Res.string.host_retry), onClick = {
                if (!acknowledged) {
                    close()
                    retry()
                }
            }, primary = true, modifier = Modifier.fillMaxWidth())
        }
        RinloDialogAction(stringResource(Res.string.dismiss), close, primary = retry == null,
            modifier = Modifier.fillMaxWidth())
    }
}
