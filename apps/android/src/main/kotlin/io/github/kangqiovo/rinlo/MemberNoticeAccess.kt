package io.github.kangqiovo.rinlo

import android.content.Context
import android.content.SharedPreferences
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

// A new revision can remove just one of several restrictions. Only a strict subset of
// unchanged rules is a removal. Re-applying a rule, changing its reason or extending
// its deadline still requires an alert. Keep reasons and raw identifiers off disk.
internal data class FeatureReceipt(
    val revision: Long = -1L,
    val rules: Set<String> = emptySet(),
    val originalCount: Int = rules.size,
) {
    fun onlyLiftedTo(next: FeatureReceipt): Boolean =
        revision < next.revision && next.rules.size < originalCount && rules.containsAll(next.rules)

    // If A+B were acknowledged, then B was lifted and later reinstated, B needs a
    // fresh acknowledgement. Retire its fingerprint without advancing the seen revision.
    fun retainedFor(next: FeatureReceipt): FeatureReceipt {
        if (revision >= next.revision || next.rules.containsAll(rules)) return this
        val kept = rules.intersect(next.rules)
        return if (kept.isEmpty()) FeatureReceipt(revision) else copy(rules = kept)
    }
}

internal fun MemberFeatures.receipt() = FeatureReceipt(revision, restrictions.mapTo(mutableSetOf()) { (name, rule) ->
    noticeFingerprint(userId, "$name\u0000${rule.until}\u0000${rule.reason}")
})

private val RuleDigest = Regex("[A-Za-z0-9_-]{43}")

internal fun SharedPreferences.featureReceipt(key: String): FeatureReceipt {
    val entries = all
    val revision = (entries[key] as? Long)?.takeIf { it in 0L until 9_007_199_254_740_991L }
        ?: return FeatureReceipt()
    val legacy = FeatureReceipt(revision)
    // Older installs have a revision only. Invalid or stale metadata cannot suppress a
    // later change. Four supported features, one base64url SHA-256 digest per feature.
    val saved = entries["rules-$key"] as? String ?: return legacy
    if (saved.length > 194 || !saved.startsWith("$revision:")) return legacy
    val payload = saved.substringAfter(':')
    val count = payload.substringBefore(':').toIntOrNull()?.takeIf { it in 1..4 } ?: return legacy
    val digests = payload.substringAfter(':').split(',')
    if (digests.size !in 1..count || digests.any { !RuleDigest.matches(it) }) return legacy
    val rules = digests.toSet()
    return if (rules.size == digests.size) FeatureReceipt(revision, rules, count) else legacy
}

internal fun SharedPreferences.Editor.putFeatureReceipt(key: String, receipt: FeatureReceipt) = apply {
    putLong(key, receipt.revision)
    if (receipt.rules.isEmpty()) remove("rules-$key")
    else putString("rules-$key", "${receipt.revision}:${receipt.originalCount}:" + receipt.rules.joinToString(","))
}

// The tray's delivery receipt is separate. A cold wake never acknowledges a dialog.
internal fun seenFeatureKey(uid: String) = "seen-" + memberKey(uid)

internal fun Context.seenFeatures(uid: String): FeatureReceipt =
    getSharedPreferences(AccessPrefs, Context.MODE_PRIVATE).featureReceipt(seenFeatureKey(uid))

internal fun Context.seenFeatureRevision(uid: String): Long = seenFeatures(uid).revision

@Synchronized
internal fun Context.noteFeatures(uid: String, receipt: FeatureReceipt) {
    val prefs = getSharedPreferences(AccessPrefs, Context.MODE_PRIVATE)
    val key = memberKey(uid)
    val edit = prefs.edit().putFeatureReceipt(seenFeatureKey(uid), receipt)
    // A delayed confirmation must not consume a newer lift.
    if (prefs.getLong("revision-$key", 0L) == receipt.revision) edit.remove("restored-$key")
    edit.apply()
}

@Synchronized
internal fun Context.retainedFeatures(uid: String, next: FeatureReceipt): FeatureReceipt {
    val previous = seenFeatures(uid)
    return previous.retainedFor(next).also { if (it != previous) noteFeatures(uid, it) }
}

/** Share only effective flags between the UI and the cold SDK. No identifiers, reasons or message content. */
internal fun Context.cachedMemberFeatures(uid: String): MemberFeatures {
    val flags = getSharedPreferences(AccessPrefs, Context.MODE_PRIVATE).getInt(memberKey(uid), AllFeatures)
    return MemberFeatures(uid, flags and 1 != 0, flags and 2 != 0, flags and 4 != 0, flags and 8 != 0)
}

private val featureBits = mapOf("chat" to 1, "moments" to 2, "publish" to 4, "calls" to 8)

/** Persist just which flags were restored, in the same edit as the new flags. The
 * foreground may first see a lift after a cold receiver (or a process restart).
 * Null rejects an old response, including one racing a handover between receivers. */
@Synchronized
internal fun Context.cacheMemberFeatures(value: MemberFeatures): Set<String>? {
    val key = memberKey(value.userId)
    val flags = (if (value.chat) 1 else 0) + (if (value.moments) 2 else 0) +
        (if (value.publish) 4 else 0) + (if (value.calls) 8 else 0)
    val prefs = getSharedPreferences(AccessPrefs, Context.MODE_PRIVATE)
    val revision = prefs.getLong("revision-$key", 0L)
    if (value.revision < revision) return null
    val previous = prefs.getInt(key, AllFeatures)
    val pending = prefs.getInt("restored-$key", 0)
    if (value.revision == revision && flags == previous) {
        return if (pending == 0) emptySet() else featureBits.filterValues { pending and it != 0 }.keys
    }
    // Consecutive lifts coalesce until acknowledgement. Reinstating a rule removes
    // it from the pending list even if its duration or reason is unchanged.
    val restored = if (value.revision > revision) (previous.inv() or pending) and flags else 0
    val edit = prefs.edit()
    if (value.revision > 0L) edit.putLong("revision-$key", value.revision)
    if (flags == AllFeatures) edit.remove(key) else edit.putInt(key, flags)
    if (restored == 0) edit.remove("restored-$key") else edit.putInt("restored-$key", restored)
    edit.apply()
    return featureBits.filterValues { restored and it != 0 }.keys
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
    private var confirmedRequestStart = Long.MIN_VALUE

    // A notification can arrive while the request is still in flight. Its response may be
    // older than the change even if it completed after the hint. A successful newer lookup
    // already covers the hint, so no extra request is needed in that case.
    suspend fun invalidateBefore(hintNanos: Long) = gate.withLock {
        val stale = confirmedRequestStart < hintNanos
        if (stale) nextCheck = 0L
        stale
    }

    suspend fun refresh(
        context: Context, account: WakeAccount, authorization: WakeAuthorization, notices: RinloSystemNotices,
        fetch: suspend () -> MemberFeatures,
    ): MemberFeatures? = gate.withLock {
        val uid = account.identity.userId
        if (!authorization.runIfCurrent {}) return@withLock null
        if (lastAccount == account && SystemClock.elapsedRealtime() < nextCheck) {
            return@withLock context.cachedMemberFeatures(uid)
        }
        val started = SystemClock.elapsedRealtimeNanos()
        val received = try {
            withTimeoutOrNull(2_000L) { fetch() }?.takeIf { it.userId == uid }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is MatrixSessionFailure && (failure.reason.endsContinuity() ||
                    failure.reason == SessionFailureReason.NOT_OPEN || failure.reason == SessionFailureReason.CLOSED)
            ) throw failure
            null // Preserve last restrictions through offline, timeout or an older gateway.
        }
        var access: MemberFeatures? = null
        var confirmed = false
        if (!authorization.runIfCurrent {
            val restored = received?.let { context.cacheMemberFeatures(it) }
            val effective = if (received != null && restored != null) received else context.cachedMemberFeatures(uid)
            notices.applyRestrictions(account.namespace, effective)
            confirmed = restored != null
            access = effective
        }) return@withLock null
        if (confirmed && !MemberRestrictionNotices.reconcile(context, account.namespace, checkNotNull(received), authorization))
            return@withLock null
        lastAccount = account
        confirmedRequestStart = if (confirmed) started else Long.MIN_VALUE
        nextCheck = SystemClock.elapsedRealtime() + if (confirmed) 25_000L else 5_000L
        access
    }
}
