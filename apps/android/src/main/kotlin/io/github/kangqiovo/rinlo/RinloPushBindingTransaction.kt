package io.github.kangqiovo.rinlo

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import io.github.kangqiovo.rinlo.session.ManagedPushBinding
import io.github.kangqiovo.rinlo.session.MatrixPusherChange
import io.github.kangqiovo.rinlo.session.SessionIdentity
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * A provider callback can outlive the UI, an in-flight bind, or the entire process. Persist
 * only two random IDs, the local delivery lease and request. Never a provider token or
 * an account identifier. Only the matching bind or explicit lease retirement can clear it.
 */
internal class PushRenewal(private val store: SharedPreferences, private val lease: String? = null) {
    constructor(context: Context, lease: String) :
        this(context.getSharedPreferences("rinlo-push-renewal", Context.MODE_PRIVATE), lease)

    private companion object {
        val lock = Any()
        const val key = "pending"
        const val owner = "local-lease"
    }

    val pending: String? get() = synchronized(lock) {
        // Earlier builds stored an unscoped token-change request. The next active
        // enrollment adopts it before touching the network.
        store.getString(key, null)?.takeIf { store.getString(owner, lease) == lease }
    }

    fun request() = synchronized(lock) {
        store.edit().putString(owner, lease).putString(key, UUID.randomUUID().toString()).commit()
    }

    /** Persist before the first suspend point, even when the old binding is far from expiry. */
    fun begin(): String? = synchronized(lock) {
        if (pending != null && store.getString(owner, null) == lease) pending
        else if (request()) pending else null
    }

    fun confirmed(request: String?): Unit = synchronized(lock) {
        if (request != null && request == pending) store.edit().remove(key).remove(owner).commit()
    }

    fun due(expiry: Long?): Boolean = pending != null ||
        (expiry ?: 0L) < System.currentTimeMillis() + TimeUnit.HOURS.toMillis(12)

    /** A relay accepted by another SDK owner is not a token registration receipt. */
    fun afterWake(result: WakeResult, expiry: Long?, signalOwner: () -> Unit): WakeResult {
        if (result == WakeResult.Stale || !due(expiry)) return result
        if (result == WakeResult.UsedForeground) signalOwner()
        return WakeResult.RetryLater
    }
}

/**
 * Disabling delivery must invalidate the wake binding immediately, even offline. Keep only
 * the last user/device digest, never a provider token, generation or usable wake binding.
 * Access is serialized by the same installation-wide mutex as enrollment.
 */
internal class PushTokenOwner(private val file: AtomicFile) {
    private fun digest(identity: SessionIdentity) =
        noticeFingerprint(identity.userId, identity.deviceId).encodeToByteArray()

    fun matches(identity: SessionIdentity): Boolean = try {
        val expected = digest(identity)
        file.openRead().use { it.readNBytes(expected.size + 1).contentEquals(expected) }
    } catch (_: IOException) {
        false
    }

    fun remember(identity: SessionIdentity): Boolean {
        if (matches(identity)) return true
        val output = try { file.startWrite() } catch (_: IOException) { return false }
        return try {
            output.write(digest(identity))
            file.finishWrite(output)
            matches(identity)
        } catch (_: IOException) {
            file.failWrite(output)
            false
        }
    }
}

/** Forget the old generation only after retirement. Claim the next token before any network
 * bind so a lost response, failed pusher setup or a process exit cannot hide its owner. */
internal suspend fun preparePushOwner(
    selected: SessionIdentity,
    tokenOwner: PushTokenOwner,
    read: () -> WakeAccount?,
    isCurrent: () -> Boolean,
    retire: suspend (() -> Boolean) -> Boolean,
    clear: (String) -> Boolean,
): Boolean {
    currentCoroutineContext().ensureActive()
    if (!isCurrent()) return false
    val prior = read()
    // Migrate an existing binding without rotating a working token. With neither a binding
    // nor a marker an older version may have cleared its local state while offline.
    if (prior?.identity == selected) return tokenOwner.remember(selected)
    if (prior == null && tokenOwner.matches(selected)) return true
    val stillSwitching = { isCurrent() && read() == prior }
    // The provider Task is not cancellable. Finish the bounded delete and compare-and-clear
    // together even if a Firebase callback restarts the enrollment collector in the meantime.
    val retired = withContext(NonCancellable) {
        stillSwitching() && retire(stillSwitching) && (prior == null || clear(prior.generation)) &&
            isCurrent() && tokenOwner.remember(selected)
    }
    currentCoroutineContext().ensureActive()
    return retired && isCurrent()
}

/**
 * An identical token and category set renews the same server generation. If a revoke
 * timed out, that generation cannot be reused: its delayed request could still win.
 * Serialized by the enrollment mutex. Keep only digests outside backups, separately
 * per device, so an intervening account switch cannot consume another pending revoke.
 */
internal class PendingPushRevocation(directory: File, identity: SessionIdentity) {
    private val owner = noticeFingerprint(identity.userId, identity.deviceId)
    private val file = AtomicFile(File(directory, "rinlo-push-revoke-$owner"))

    private fun matches(generation: String): Boolean {
        val expected = noticeFingerprint(owner, generation).encodeToByteArray()
        return file.openRead().use { it.readNBytes(expected.size + 1).contentEquals(expected) }
    }

    suspend fun retire(
        generation: String,
        isCurrent: () -> Boolean,
        read: suspend () -> ManagedPushBinding?,
        revoke: suspend (String) -> Boolean,
    ): Boolean {
        if (!isCurrent()) return false
        val output = file.startWrite()
        try {
            output.write(noticeFingerprint(owner, generation).encodeToByteArray())
            file.finishWrite(output)
        } catch (failure: IOException) {
            file.failWrite(output)
            throw failure
        }
        if (!matches(generation)) throw IOException("Could not record push retirement")
        if (!revokeConfirmed(generation, isCurrent, read, revoke)) return false
        file.delete()
        return true
    }

    suspend fun beforeBind(
        isCurrent: () -> Boolean,
        read: suspend () -> ManagedPushBinding?,
        revoke: suspend (String) -> Boolean,
    ): ManagedPushBinding? {
        val current = read()
        if (!isCurrent() || !file.baseFile.exists()) return current
        if (current == null || !matches(current.generation)) {
            file.delete()
            return current
        }
        if (!revokeConfirmed(current.generation, isCurrent, read, revoke)) {
            throw IOException("Still waiting for push retirement")
        }
        file.delete()
        return null
    }
}

/** A fresh server read is authoritative only for the still-current enrollment attempt. */
internal suspend fun verifyPushReceipt(
    expected: ManagedPushBinding,
    isCurrent: () -> Boolean,
    read: suspend () -> ManagedPushBinding?,
): Boolean {
    if (!isCurrent()) return false
    val remote = read() ?: return false
    val now = System.currentTimeMillis()
    return remote.generation == expected.generation && remote.pushKey == expected.pushKey &&
        remote.expiresAtMillis > now && expected.expiresAtMillis > now && isCurrent()
}

/** The bind closure must capture one unchanged token, device identity and category set. */
internal suspend fun bindConfirmed(
    previous: ManagedPushBinding?,
    isCurrent: () -> Boolean,
    read: suspend () -> ManagedPushBinding?,
    bind: suspend (expectedGeneration: String?) -> ManagedPushBinding,
): ManagedPushBinding? {
    if (!isCurrent()) return null
    val originalGeneration = previous?.generation
    val first = pushAttempt { bind(originalGeneration) }
    if (!isCurrent()) return null
    first.getOrNull()?.let { return it }

    val lookup = pushAttempt(read)
    if (lookup.isFailure || !isCurrent()) return null
    val observed = lookup.getOrNull()
    if (previous != null && observed?.pushKey != previous.pushKey) return null

    // Read omits token and category values. Reuse the original CAS, even if read reveals a new generation.
    // The gateway returns the same receipt for exact matches and rejects conflicting replacements.
    return pushAttempt { bind(originalGeneration) }.getOrNull()?.takeIf { isCurrent() }
}

internal suspend fun revokeConfirmed(
    generation: String,
    isCurrent: () -> Boolean,
    read: suspend () -> ManagedPushBinding?,
    revoke: suspend (expectedGeneration: String) -> Boolean,
): Boolean {
    if (!isCurrent()) return false
    val result = pushAttempt { revoke(generation) }
    if (!isCurrent()) return false
    if (result.getOrNull() == true) return true
    val observed = pushAttempt(read)
    return observed.isSuccess && observed.getOrNull() == null && isCurrent()
}

private suspend fun <T> pushAttempt(action: suspend () -> T): Result<T> = try {
    Result.success(action())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
} catch (failure: LinkageError) {
    Result.failure(failure)
}

/**
 * The server may already be sending on the new route while the local SDK is
 * installing the pusher. Do not trust such an early packet. Instead, reconcile
 * from the SDK cursor once both the pusher and local binding have committed.
 */
internal suspend fun finishPushEnrollment(
    before: RinloWakeBinding?,
    confirmed: RinloWakeBinding,
    install: suspend () -> MatrixPusherChange,
    publish: () -> Boolean,
    catchUp: () -> Unit,
    verify: (suspend () -> Boolean)? = null,
) {
    val changed = when (install()) {
        MatrixPusherChange.Changed -> true
        MatrixPusherChange.Unchanged -> false
        else -> return
    }
    // A manual probe must not advertise FCM or clear its pending renewal until
    // the same installation's read-back completes. Leave the last receipt intact
    // on timeout or mismatch so legitimate wakes can still be authenticated.
    if (verify != null && !verify()) return
    val now = System.currentTimeMillis()
    if (confirmed.expiresAtMillis <= now || !publish()) return
    if (before == null || before.expiresAtMillis <= now || before.account != confirmed.account ||
        (confirmed.matrix && (!before.matrix || changed)) || (confirmed.moments && !before.moments)
    ) catchUp()
}
