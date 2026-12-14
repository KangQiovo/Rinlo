package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.devices_manage
import io.github.kangqiovo.rinlo.ui.resources.history_recovery_detail
import io.github.kangqiovo.rinlo.ui.resources.history_recovery_later
import io.github.kangqiovo.rinlo.ui.resources.history_recovery_title
import io.github.kangqiovo.rinlo.ui.resources.history_transfer_action
import io.github.kangqiovo.rinlo.ui.resources.history_phrase_restore
import io.github.kangqiovo.rinlo.ui.resources.history_recovery_choice
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun HistoryRecoveryCard(openDevices: () -> Unit, transfer: (() -> Unit)? = null, phrase: (() -> Unit)? = null) {
    var compact by rememberSaveable { mutableStateOf(false) }
    AppCard(Modifier.fillMaxWidth()) {
        if (compact) {
            SettingsRow(title = stringResource(Res.string.history_recovery_title),
                icon = SettingsIcon.DEVICES, onClick = { if (transfer == null) openDevices() else compact = false })
            return@AppCard
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AppText(stringResource(Res.string.history_recovery_title), style = RinloType.section)
            AppText(
                stringResource(if (phrase != null) Res.string.history_recovery_choice else Res.string.history_recovery_detail),
                style = RinloType.detail, color = LocalRinloColors.current.muted,
            )
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (transfer != null) AppButton(stringResource(Res.string.history_transfer_action), transfer, compact = true)
                if (phrase != null) AppButton(stringResource(Res.string.history_phrase_restore), phrase,
                    compact = true, primary = false)
                AppButton(stringResource(Res.string.devices_manage), { compact = true; openDevices() },
                    compact = true, primary = transfer == null)
                AppButton(stringResource(Res.string.history_recovery_later), { compact = true }, compact = true, primary = false)
            }
        }
    }
}
