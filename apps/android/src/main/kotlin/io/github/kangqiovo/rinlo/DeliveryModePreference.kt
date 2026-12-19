package io.github.kangqiovo.rinlo

import android.content.Context
import android.util.AtomicFile
import io.github.kangqiovo.rinlo.session.SessionIdentity
import io.github.kangqiovo.rinlo.ui.DeliveryMode
import java.io.File
import java.io.IOException

/** Local to a login on this installation. Separate from portable notice categories and
 * from the short-lived, explicit consents to resume a running service. */
internal class DeliveryModePreference(private val directory: File, namespace: String, identity: SessionIdentity) {
    constructor(app: Context, namespace: String, identity: SessionIdentity) :
        this(app.noBackupFilesDir, namespace, identity)
    constructor(app: Context, account: WakeAccount) : this(app, account.namespace, account.identity)

    private val scope = noticeFingerprint(namespace, noticeFingerprint(identity.userId, identity.deviceId))
    private val file = AtomicFile(File(directory, "rinlo-delivery-mode-$scope"))

    enum class Resume { OPEN, BOOT }

    // Opt-outs survive a pause or a change of mode. Absence is a default only
    // upon explicit direct selection, never a credential for starting a service.
    private fun optOut(event: Resume) = File(directory, "rinlo-delivery-disabled-${event.name}-$scope")

    fun defaultResume(event: Resume): Boolean = synchronized(lock) { !optOut(event).exists() }

    fun setResume(event: Resume, enabled: Boolean): Boolean = synchronized(lock) {
        val marker = optOut(event)
        if (enabled) !marker.exists() || marker.delete()
        else try {
            marker.createNewFile() || marker.isFile
        } catch (_: IOException) {
            false
        }
    }

    // Missing means the pre-selector policy. A corrupt preference may not enable either
    // a provider binding or a service. Retry outstanding server removal after reopening.
    private fun read(): String? = try {
        file.openRead().use { it.readNBytes(32).decodeToString() }
    } catch (_: IOException) {
        if (file.baseFile.exists()) "" else null
    }

    val mode: DeliveryMode? get() = synchronized(lock) {
        val value = read() ?: return@synchronized null
        when {
            value == DeliveryMode.FCM.name -> DeliveryMode.FCM
            value.removeSuffix(pending) in setOf(DeliveryMode.DIRECT.name, pausedDirect) -> DeliveryMode.DIRECT
            else -> DeliveryMode.PERIODIC
        }
    }

    val needsRetirement: Boolean get() = synchronized(lock) { read()?.endsWith(pending) == true }
    val paused: Boolean get() = synchronized(lock) { read()?.removeSuffix(pending) == pausedDirect }

    fun pause(): Boolean = synchronized(lock) {
        mode == DeliveryMode.DIRECT && write(pausedDirect + if (needsRetirement) pending else "")
    }

    fun select(choice: DeliveryMode): Boolean = synchronized(lock) {
        val retire = choice != DeliveryMode.FCM && (mode.permitsFcm || needsRetirement)
        write(choice.name + if (retire) pending else "")
    }

    fun retired() = synchronized(lock) {
        if (needsRetirement) write(if (paused) pausedDirect else checkNotNull(mode).name)
    }

    private fun write(value: String): Boolean {
        val stream = try { file.startWrite() } catch (_: IOException) { return false }
        return try {
            stream.write(value.encodeToByteArray())
            file.finishWrite(stream)
            read() == value
        } catch (_: IOException) {
            file.failWrite(stream)
            false
        }
    }

    private companion object {
        val lock = Any()
        const val pending = "-retire"
        val pausedDirect = DeliveryMode.DIRECT.name + "-paused"
    }
}

internal val DeliveryMode?.permitsFcm get() = this == null || this == DeliveryMode.FCM
internal val DeliveryMode?.permitsDirect get() = this == null || this == DeliveryMode.DIRECT
