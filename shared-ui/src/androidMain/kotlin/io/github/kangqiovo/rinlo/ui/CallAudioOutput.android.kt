package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.rtc_audio_empty
import io.github.kangqiovo.rinlo.ui.resources.rtc_audio_failed
import io.github.kangqiovo.rinlo.ui.resources.rtc_audio_output
import io.github.kangqiovo.rinlo.ui.resources.rtc_audio_switching
import io.github.kangqiovo.rinlo.ui.resources.rtc_bluetooth
import io.github.kangqiovo.rinlo.ui.resources.rtc_close
import io.github.kangqiovo.rinlo.ui.resources.rtc_earpiece
import io.github.kangqiovo.rinlo.ui.resources.rtc_speaker
import io.github.kangqiovo.rinlo.ui.resources.rtc_usb
import io.github.kangqiovo.rinlo.ui.resources.rtc_wired
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Audio
import top.yukonga.miuix.kmp.icon.symbol.BluetoothHeadphones
import top.yukonga.miuix.kmp.icon.symbol.Earphones
import top.yukonga.miuix.kmp.icon.symbol.Phone
import top.yukonga.miuix.kmp.icon.symbol.Usb
import top.yukonga.miuix.kmp.icon.symbol.VolumeUp
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

enum class CallOutputKind { SPEAKER, EARPIECE, BLUETOOTH, WIRED, USB, OTHER }

data class CallOutput(val id: Int, val kind: CallOutputKind, val name: String = "")

data class CallAudioState(
    val devices: List<CallOutput> = emptyList(),
    val activeId: Int? = null,
    val pendingId: Int? = null,
    val failed: Boolean = false,
    val choosing: Boolean = false,
) {
    val current get() = devices.firstOrNull { it.id == activeId }?.kind
    val quickToggle get() = devices.size == 2 && current != null &&
        devices.any { it.kind == CallOutputKind.SPEAKER } && devices.any { it.kind == CallOutputKind.EARPIECE }
}

internal val CallOutputKind.label get() = when (this) {
    CallOutputKind.SPEAKER -> Res.string.rtc_speaker
    CallOutputKind.EARPIECE -> Res.string.rtc_earpiece
    CallOutputKind.BLUETOOTH -> Res.string.rtc_bluetooth
    CallOutputKind.WIRED -> Res.string.rtc_wired
    CallOutputKind.USB -> Res.string.rtc_usb
    CallOutputKind.OTHER -> Res.string.rtc_audio_output
}

internal val CallOutputKind.icon get() = when (this) {
    CallOutputKind.SPEAKER -> MiuixIcons.Symbol.VolumeUp
    CallOutputKind.EARPIECE -> MiuixIcons.Symbol.Phone
    CallOutputKind.BLUETOOTH -> MiuixIcons.Symbol.BluetoothHeadphones
    CallOutputKind.WIRED -> MiuixIcons.Symbol.Earphones
    CallOutputKind.USB -> MiuixIcons.Symbol.Usb
    CallOutputKind.OTHER -> MiuixIcons.Symbol.Audio
}

@Composable
internal fun CallOutputPicker(state: CallAudioState, select: (CallOutput) -> Unit, dismiss: () -> Unit) {
    // Host the overlay in the secure call window, above the video and its touch targets.
    Scaffold(containerColor = Color.Transparent) {
        RinloDialog(show = true, onDismiss = dismiss, title = stringResource(Res.string.rtc_audio_output),
            placement = DialogPlacement.Bottom, dismissOnOutside = false,
            scrollContent = true, translucentGlass = true) {
            val colors = LocalRinloColors.current
            if (state.devices.isEmpty()) AppText(stringResource(Res.string.rtc_audio_empty))
            else if (state.failed) AppText(stringResource(Res.string.rtc_audio_failed), color = colors.error)
            state.devices.forEach { device ->
                key(device.id) {
                    val active = device.id == state.activeId
                    val kind = stringResource(device.kind.label)
                    val pending = state.pendingId == device.id
                    val label = device.name.ifBlank { kind }
                    val same = state.devices.filter { it.name == device.name && it.kind == device.kind }
                    val description = if (same.size > 1) "$kind #${same.indexOf(device) + 1}" else kind
                    BasicComponent(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics { selected = active },
                        title = label,
                        summary = when {
                            pending -> stringResource(Res.string.rtc_audio_switching)
                            label != description -> description
                            else -> null
                        },
                        startAction = {
                            Icon(rememberSymbolPainter(device.kind.icon), null,
                                Modifier.padding(end = 12.dp).size(24.dp),
                                tint = if (active) colors.primary else colors.content)
                        },
                        insideMargin = PaddingValues(horizontal = 4.dp, vertical = 9.dp),
                        endActions = { RadioButton(active, onClick = null, modifier = Modifier.clearAndSetSemantics {}) },
                        role = Role.RadioButton, enabled = state.pendingId == null,
                        onClick = { if (state.pendingId == null) select(device) },
                    )
                }
            }
            RinloDialogAction(stringResource(Res.string.rtc_close), dismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}
