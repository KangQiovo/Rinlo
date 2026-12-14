package io.github.kangqiovo.rinlo

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import io.github.kangqiovo.rinlo.ui.CallAudioState
import io.github.kangqiovo.rinlo.ui.CallOutput
import io.github.kangqiovo.rinlo.ui.CallOutputKind

/** One main-thread route owner per call. A request is not an acknowledgement. */
internal class CallAudioRouter(
    private val port: CallAudioPort,
    private val publish: (CallAudioState) -> Unit,
) {
    constructor(context: Context, publish: (CallAudioState) -> Unit) : this(AndroidCallAudioPort(context), publish)

    private val handler = Handler(Looper.getMainLooper())
    private var state = CallAudioState()
    private var running = false
    private var requested = false
    private var showFailure = false
    private var confirmAfterDisconnect = false
    private var target: CallOutput? = null
    private val timeout = Runnable { refresh(expired = true) }

    fun start(video: Boolean) {
        check(!running)
        running = true
        port.listen { refresh() }
        refresh()
        val headsets = state.devices.filter { it.kind in headsetKinds }
        val preferred = headsets.firstOrNull { it.id == state.activeId } ?: headsets.firstOrNull()
            ?: state.devices.firstOrNull { video && it.kind == CallOutputKind.SPEAKER &&
                state.current in setOf(CallOutputKind.EARPIECE, CallOutputKind.SPEAKER, null) }
        if (preferred != null && preferred.id != state.activeId) request(preferred, automatic = true)
    }

    fun open(displayed: CallAudioState) {
        if (!running || state.choosing) return
        refresh()
        // Compare the frame the caller actually rendered. A disconnect can also recompose the
        // button between touch-down and release, so require one explicit choice after removal.
        val quick = state.quickToggle && displayed == state && !confirmAfterDisconnect
        if (quick && state.pendingId == null && !state.failed) {
            request(state.devices.single { it.id != state.activeId })
        } else {
            emit(state.copy(choosing = true))
        }
    }

    fun select(device: CallOutput) {
        if (!running || !state.choosing || state.pendingId != null) return
        refresh()
        when {
            device !in state.devices -> {
                target = null
                emit(state.copy(failed = true))
            }
            device.id == state.activeId -> dismiss()
            else -> request(device)
        }
    }

    fun dismiss() {
        showFailure = false
        if (state.choosing) confirmAfterDisconnect = false
        if (state.pendingId == null) target = null
        if (running) emit(state.copy(choosing = false, failed = false))
    }

    private fun request(device: CallOutput, automatic: Boolean = false) {
        showFailure = !automatic
        if (!automatic) confirmAfterDisconnect = false
        val accepted = port.route(device)
        target = device
        if (!accepted) {
            refresh()
            if (target != null) emit(state.copy(failed = true, choosing = showFailure))
            else if (state.choosing) dismiss()
            return
        }
        requested = true
        emit(state.copy(pendingId = device.id, failed = false))
        handler.postDelayed(timeout, 30_000L)
        refresh()
    }

    private fun refresh(expired: Boolean = false) {
        if (!running) return
        val devices = port.devices()
        val current = port.current()
        if (state.devices.any { it.kind in headsetKinds } && devices.none { it.kind in headsetKinds }) {
            confirmAfterDisconnect = true
        }
        val pending = state.pendingId
        val destination = target
        // A device ID can be reused. Only the same endpoint may satisfy this request.
        val matched = destination != null && current == destination.id && destination in devices
        val confirmed = pending != null && matched
        val lost = pending != null && !confirmed && (expired || destination !in devices)
        if (confirmed || lost) handler.removeCallbacks(timeout)
        // A late system success also clears an error, but must not close a newly opened picker.
        if (matched) target = null
        emit(state.copy(
            devices = devices, activeId = current,
            pendingId = if (confirmed || lost) null else pending,
            choosing = !confirmed && (state.choosing || (lost && showFailure)),
            failed = !matched && (state.failed || lost),
        ))
    }

    private fun emit(next: CallAudioState) {
        if (next == state) return
        state = next
        publish(next)
    }

    fun close() {
        if (!running) return
        running = false
        handler.removeCallbacks(timeout)
        port.release(requested)
    }

    private companion object {
        val headsetKinds = setOf(CallOutputKind.BLUETOOTH, CallOutputKind.WIRED, CallOutputKind.USB)
    }
}

internal interface CallAudioPort {
    fun devices(): List<CallOutput>
    fun current(): Int?
    fun listen(changed: () -> Unit)
    fun route(target: CallOutput): Boolean
    fun release(clear: Boolean)
}

private class AndroidCallAudioPort(private val context: Context) : CallAudioPort {
    private val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
    private var changed: (() -> Unit)? = null
    private val routeListener = AudioManager.OnCommunicationDeviceChangedListener { changed?.invoke() }
    private val devicesListener = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { changed?.invoke() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { changed?.invoke() }
    }

    override fun listen(changed: () -> Unit) {
        this.changed = changed
        audio.addOnCommunicationDeviceChangedListener(context.mainExecutor, routeListener)
        audio.registerAudioDeviceCallback(devicesListener, Handler(Looper.getMainLooper()))
    }

    override fun devices() = runCatching {
        audio.availableCommunicationDevices.map { it.output() }
    }.getOrDefault(emptyList())

    override fun current() = runCatching { audio.communicationDevice?.id }.getOrNull()

    override fun route(target: CallOutput) = runCatching {
        // Resolve the exact live endpoint again. Never substitute another headset of the same type.
        val endpoint = audio.availableCommunicationDevices.firstOrNull { it.output() == target }
        endpoint != null && audio.setCommunicationDevice(endpoint)
    }.getOrDefault(false)

    override fun release(clear: Boolean) {
        changed = null
        // Unregister independently, including when only one listener finished registering.
        runCatching { audio.removeOnCommunicationDeviceChangedListener(routeListener) }.getOrNull()
        runCatching { audio.unregisterAudioDeviceCallback(devicesListener) }.getOrNull()
        if (clear) runCatching { audio.clearCommunicationDevice() }.getOrNull()
    }

    private fun AudioDeviceInfo.output(): CallOutput {
        val kind = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> CallOutputKind.SPEAKER
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> CallOutputKind.EARPIECE
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> CallOutputKind.BLUETOOTH
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> CallOutputKind.WIRED
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> CallOutputKind.USB
            else -> CallOutputKind.OTHER
        }
        val name = when (kind) {
            CallOutputKind.BLUETOOTH, CallOutputKind.USB, CallOutputKind.OTHER ->
                productName?.toString().orEmpty().filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
                    .trim().take(64).takeUnless { it == android.os.Build.MODEL }.orEmpty()
            else -> ""
        }
        return CallOutput(id, kind, name)
    }
}
