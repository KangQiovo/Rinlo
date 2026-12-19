package io.github.kangqiovo.rinlo

import android.util.AtomicFile
import java.io.IOException

/** Access under the wake binding lock. Neither a credential nor a reusable wake request. */
internal class ContinuityPreference(private val file: AtomicFile, private val scope: String? = null) {
    private fun digest(account: WakeAccount): ByteArray {
        val binding = noticeFingerprint(
            noticeFingerprint(account.endpoint, account.namespace),
            noticeFingerprint(account.generation, noticeFingerprint(account.identity.userId, account.identity.deviceId)),
        )
        return (if (scope == null) binding else noticeFingerprint(binding, scope)).encodeToByteArray()
    }

    fun matches(account: WakeAccount): Boolean = try {
        val expected = digest(account)
        file.openRead().use { it.readNBytes(expected.size + 1).contentEquals(expected) }
    } catch (_: IOException) {
        false
    }

    fun remember(account: WakeAccount): Boolean {
        val out = try { file.startWrite() } catch (_: IOException) { return false }
        return try {
            out.write(digest(account))
            file.finishWrite(out)
            matches(account)
        } catch (_: IOException) {
            file.failWrite(out)
            false
        }
    }

    fun clear() = file.delete()
}
