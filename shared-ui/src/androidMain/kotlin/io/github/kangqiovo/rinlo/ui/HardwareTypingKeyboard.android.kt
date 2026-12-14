package io.github.kangqiovo.rinlo.ui

import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

/** A phone button pad, remote or game controller can advertise SOURCE_KEYBOARD too. */
fun isPhysicalTypingKeyboard(
    sources: Int,
    keyboardType: Int,
    virtual: Boolean,
    enabled: Boolean,
    hasTypingKeys: Boolean,
): Boolean {
    fun supports(source: Int) = (sources and source) == source
    return enabled && !virtual && hasTypingKeys && keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
        supports(InputDevice.SOURCE_KEYBOARD) && !supports(InputDevice.SOURCE_GAMEPAD) &&
        !supports(InputDevice.SOURCE_JOYSTICK) && !supports(InputDevice.SOURCE_HDMI)
}

private fun InputManager.hasTypingDevice(internalHidden: Boolean): Boolean = try {
    inputDeviceIds.any { id ->
        val device = getInputDevice(id) ?: return@any false
        if (internalHidden && !device.isExternal) return@any false
        if (device.isVirtual || device.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC) return@any false
        val typingKeys = device.hasKeys(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER)
        isPhysicalTypingKeyboard(
            device.sources, device.keyboardType, device.isVirtual, device.isEnabled,
            hasTypingKeys = typingKeys.size == 4 && typingKeys.all { it },
        )
    }
} catch (_: RuntimeException) {
    // A device can disappear mid-query. Leave touch users a visible Send action.
    false
}

@Composable
internal actual fun platformTypingKeyboardConnected(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(InputManager::class.java) } ?: return false
    val internalHidden = LocalConfiguration.current.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_YES
    var connected by remember(manager, internalHidden) { mutableStateOf(manager.hasTypingDevice(internalHidden)) }
    DisposableEffect(manager, internalHidden) {
        fun refresh() { connected = manager.hasTypingDevice(internalHidden) }
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = refresh()
            override fun onInputDeviceChanged(deviceId: Int) = refresh()
            override fun onInputDeviceRemoved(deviceId: Int) = refresh()
        }
        manager.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        refresh() // Close the gap between the initial snapshot and registration.
        onDispose { manager.unregisterInputDeviceListener(listener) }
    }
    return connected
}
