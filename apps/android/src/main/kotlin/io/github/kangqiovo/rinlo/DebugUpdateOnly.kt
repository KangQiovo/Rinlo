package io.github.kangqiovo.rinlo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.kangqiovo.rinlo.ui.RinloBuildNotice
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.update_admin_login
import org.jetbrains.compose.resources.stringResource as sharedString

@Composable
internal fun DebugUpdateOnly(preferences: AppearancePreferences) {
    val policy by DebugServices.current.collectAsStateWithLifecycle()
    if (!policy.disabled) return
    val appearance = remember(preferences) { preferences.read() }
    var updating by rememberSaveable { mutableStateOf(false) }
    val reason = policy.message.ifBlank { stringResource(R.string.debug_paused_default) }
    RestrictedUpdateScreen(appearance, buildNotice = { onAdminLogin ->
        if (updating) null else RinloBuildNotice(
            title = stringResource(R.string.debug_paused_title),
            message = reason + "\n\n" + stringResource(R.string.debug_paused_guide),
            action = stringResource(R.string.debug_paused_update),
            enabled = true, scrollMessage = true,
            secondary = RinloBuildNotice.SecondaryAction(sharedString(Res.string.update_admin_login)) {
                if (!updating) onAdminLogin()
            },
            onConfirm = { updating = true; DebugServices.refresh() },
        )
    }) {
        updating = false
        DebugServices.refresh()
    }
}
