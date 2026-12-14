package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

private const val AccessPrefs = "rinlo-member-access-v1"
private const val AllFeatures = 15

private fun memberKey(uid: String): String =
    MessageDigest.getInstance("SHA-256").digest(uid.encodeToByteArray()).toHexString()

// Notification acknowledgement is separate from the effective flags. A cold
// wake can cache enforcement but must never acknowledge a member's dialog.
internal fun Context.seenFeatureRevision(uid: String): Long =
    getSharedPreferences(AccessPrefs, Context.MODE_PRIVATE).getLong("seen-" + memberKey(uid), -1L)

internal fun Context.noteFeatureRevision(uid: String, revision: Long) {
    getSharedPreferences(AccessPrefs, Context.MODE_PRIVATE).edit()
        .putLong("seen-" + memberKey(uid), revision).apply()
}

/** Share only effective flags between the UI and the cold SDK. No identifiers, reasons or message content. */
internal fun Context.cachedMemberFeatures(uid: String): MemberFeatures {
    val flags = getSharedPreferences(AccessPrefs, Context.MODE_PRIVATE).getInt(memberKey(uid), AllFeatures)
    return MemberFeatures(uid, flags and 1 != 0, flags and 2 != 0, flags and 4 != 0, flags and 8 != 0)
}

internal fun Context.cacheMemberFeatures(value: MemberFeatures) {
    val key = memberKey(value.userId)
    val flags = (if (value.chat) 1 else 0) + (if (value.moments) 2 else 0) +
        (if (value.publish) 4 else 0) + (if (value.calls) 8 else 0)
    val prefs = getSharedPreferences(AccessPrefs, Context.MODE_PRIVATE)
    if (prefs.getInt(key, AllFeatures) == flags) return
    if (flags == AllFeatures) prefs.edit().remove(key).apply() else prefs.edit().putInt(key, flags).apply()
}

internal fun MemberFeatures.allowsNotice(kind: RinloNoticeKind): Boolean = when (kind) {
    RinloNoticeKind.CONTACT -> true
    RinloNoticeKind.CHAT -> chat
    else -> moments
}

/** Never write effective permissions back over the user's own notification choices. */
internal fun RinloNoticePreferences.forMember(access: MemberFeatures): RinloNoticePreferences =
    if (access.chat && access.moments) this else copy(enabled = enabled.filterTo(mutableSetOf(), access::allowsNotice))

/** The continuous receiver can receive several batches per second, including concurrent
 * Matrix and Moments wakes. Share a bounded lookup within one account generation only. */
internal class WakeMemberAccess {
    private val gate = Mutex()
    private var lastAccount: WakeAccount? = null
    private var nextCheck = 0L

    suspend fun refresh(
        context: Context, account: WakeAccount, authorization: WakeAuthorization, notices: RinloSystemNotices,
        fetch: suspend () -> MemberFeatures,
    ): MemberFeatures? = gate.withLock {
        val uid = account.identity.userId
        if (!authorization.runIfCurrent {}) return@withLock null
        if (lastAccount == account && SystemClock.elapsedRealtime() < nextCheck) {
            return@withLock context.cachedMemberFeatures(uid)
        }
        val received = try {
            withTimeoutOrNull(2_000L) { fetch() }?.takeIf { it.userId == uid }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is MatrixSessionFailure && failure.reason in setOf(
                SessionFailureReason.SESSION_INVALIDATED, SessionFailureReason.MISSING_STORE,
                SessionFailureReason.NOT_OPEN, SessionFailureReason.CLOSED,
            )) throw failure
            null // Preserve last restrictions through offline, timeout or an older gateway.
        }
        val access = received ?: context.cachedMemberFeatures(uid)
        if (!authorization.runIfCurrent {
            if (received != null) context.cacheMemberFeatures(received)
            notices.applyRestrictions(account.namespace, access)
            lastAccount = account
            nextCheck = SystemClock.elapsedRealtime() + if (received != null) 25_000L else 5_000L
        }) return@withLock null
        access
    }
}
