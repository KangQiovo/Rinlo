package io.github.kangqiovo.rinlo

import android.content.Context
import android.util.AtomicFile
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_NAME
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import io.github.kangqiovo.rinlo.session.SessionIdentity
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal data class WakeEnvelope(val kind: WakeKind, val generation: String, val sentAtMillis: Long) {
    fun isTimely(nowMillis: Long): Boolean =
        sentAtMillis > 0 && sentAtMillis in (nowMillis - LifetimeMillis)..(nowMillis + ClockSkewMillis)

    override fun toString() = "WakeEnvelope(${kind.name})"

    companion object {
        private const val LifetimeMillis = 120_000L
        private const val ClockSkewMillis = 30_000L
        private val fields = setOf("v", "kind", "binding")

        fun read(data: Map<String, String>, sentAtMillis: Long, nowMillis: Long): WakeEnvelope? {
            if (data.keys != fields || data["v"] != "1") return null
            val kind = when (data["kind"]) {
                "matrix" -> WakeKind.Matrix
                "moments" -> WakeKind.Moments
                else -> return null
            }
            val generation = data["binding"]?.takeIf(WakeGeneration::matches) ?: return null
            return WakeEnvelope(kind, generation, sentAtMillis).takeIf { it.isTimely(nowMillis) }
        }
    }
}

private val WakeGeneration = Regex("[A-Za-z0-9_-]{32}")
private val MatrixDevice = Regex("[^\\s\\p{Cntrl}]{1,255}")
private val ManagedUser = Regex("@[^\\s:\\p{Cntrl}]{1,255}:" + Regex.escape(RINLO_SERVER_NAME))

internal data class RinloWakeBinding(
    val account: WakeAccount,
    val expiresAtMillis: Long,
    val matrix: Boolean,
    val moments: Boolean,
) {
    init {
        require(account.endpoint == RINLO_SERVER_URL && LoginMetadata.validNamespace(account.namespace))
        require(WakeGeneration.matches(account.generation) && MatrixDevice.matches(account.identity.deviceId))
        require(ManagedUser.matches(account.identity.userId) && expiresAtMillis > 0 && (matrix || moments))
    }

    fun allows(kind: WakeKind): Boolean = when (kind) {
        WakeKind.Matrix -> matrix
        WakeKind.Moments -> moments
    }

    override fun toString() = "RinloWakeBinding(redacted)"
}

/** Local assignment of a server-issued generation, protected from backup and scoped to one login. */
internal class RinloWakeBindings(private val file: AtomicFile) {
    constructor(context: Context) : this(AtomicFile(File(context.applicationContext.noBackupFilesDir, "rinlo-wake-binding.json")))

    fun matches(envelope: WakeEnvelope, nowMillis: Long = System.currentTimeMillis()): WakeAccount? =
        read()?.takeIf {
            envelope.isTimely(nowMillis) && it.expiresAtMillis > nowMillis && it.allows(envelope.kind) &&
                it.account.generation == envelope.generation
        }?.account

    fun write(expectedGeneration: String?, binding: RinloWakeBinding): Boolean =
        LoginSessionOwner.updateWakeBinding {
            synchronized(fileLock) {
                if (read()?.account?.generation != expectedGeneration) return@synchronized false
                val identity = binding.account.identity
                val record = JSONObject()
                    .put("namespace", binding.account.namespace)
                    .put("user", identity.userId)
                    .put("device", identity.deviceId)
                    .put("generation", binding.account.generation)
                    .put("until", binding.expiresAtMillis)
                    .put("matrix", binding.matrix)
                    .put("moments", binding.moments)
                val output = try { file.startWrite() } catch (_: IOException) { return@synchronized false }
                try {
                    output.write(record.toString().toByteArray(Charsets.UTF_8))
                    file.finishWrite(output)
                    read() == binding
                } catch (_: IOException) {
                    file.failWrite(output)
                    false
                }
            }
        }

    fun clear(expectedGeneration: String): Boolean = LoginSessionOwner.updateWakeBinding {
        synchronized(fileLock) {
            if (read()?.account?.generation != expectedGeneration) return@synchronized false
            file.delete()
            read() == null
        }
    }

    fun read(): RinloWakeBinding? = synchronized(fileLock) {
        try {
            val bytes = file.openRead().use { it.readNBytes(MaxRecordSize + 1) }
            if (bytes.size !in 1..MaxRecordSize) return@synchronized null
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            if (json.keys().asSequence().toSet() != fields) return@synchronized null
            val account = WakeAccount(
                RINLO_SERVER_URL, json.get("namespace") as? String ?: return@synchronized null,
                SessionIdentity(
                    json.get("user") as? String ?: return@synchronized null,
                    json.get("device") as? String ?: return@synchronized null,
                ), json.get("generation") as? String ?: return@synchronized null,
            )
            RinloWakeBinding(
                account, json.get("until") as? Long ?: return@synchronized null,
                json.get("matrix") as? Boolean ?: return@synchronized null,
                json.get("moments") as? Boolean ?: return@synchronized null,
            )
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        const val MaxRecordSize = 4096
        val fileLock = Any()
        val fields = setOf("namespace", "user", "device", "generation", "until", "matrix", "moments")
    }
}
