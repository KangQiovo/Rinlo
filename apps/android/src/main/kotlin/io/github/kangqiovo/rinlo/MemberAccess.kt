package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.ui.MomentsAction
import io.github.kangqiovo.rinlo.ui.MomentsPickerTarget
import io.github.kangqiovo.rinlo.ui.MomentsRoute
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class MemberFeatureNotice(val namespace: String, val policy: MemberFeatures, val restored: Set<String>)

/** Only a confirmed server response can produce a prompt. Keep reasons in memory. */
internal class FeatureNotices(private val markSeen: (String, FeatureReceipt) -> Unit) {
    private val current = MutableStateFlow<MemberFeatureNotice?>(null)
    val state = current.asStateFlow()
    private var seen = FeatureReceipt()
    var inForeground = false
        private set

    fun reset(receipt: FeatureReceipt = FeatureReceipt()) {
        current.value = null
        seen = receipt
    }

    fun setForeground(value: Boolean) {
        inForeground = value
        // Recheck on resume before displaying a possibly expired or revoked rule.
        if (!value) current.value = null
    }

    fun receive(
        namespace: String, policy: MemberFeatures, confirmed: FeatureReceipt = seen, restored: Set<String> = emptySet(),
    ) {
        if (policy.revision < confirmed.revision || policy.revision < (current.value?.policy?.revision ?: -1L)) return
        val next = policy.receipt()
        seen = confirmed.retainedFor(next)
        when {
            seen.revision == next.revision || restored.isEmpty() && (next.rules.isEmpty() || seen.onlyLiftedTo(next)) -> {
                if (confirmed != next && (next.rules.isNotEmpty() || confirmed.rules.isNotEmpty()))
                    markSeen(policy.userId, next)
                seen = next
                current.value = null
            }
            inForeground && current.value?.policy != policy ->
                current.value = MemberFeatureNotice(namespace, policy, restored)
        }
    }

    fun acknowledge(notice: MemberFeatureNotice) {
        // A late event from an old dialog cannot consume a new account or newer policy.
        if (current.value !== notice) return
        seen = notice.policy.receipt()
        markSeen(notice.policy.userId, seen)
        current.value = null
    }
}

internal class MemberAccess(private val app: Context) {
    private val gate = Mutex()
    private val active = MutableStateFlow(MemberFeatures(""))
    val state = active.asStateFlow()
    val notices = FeatureNotices(app::noteFeatures)
    private var bound: LoginSessionOwner? = null
    private var confirmedRequestStart = Long.MIN_VALUE

    fun bind(owner: LoginSessionOwner) {
        bound = owner
        confirmedRequestStart = Long.MIN_VALUE
        val uid = checkNotNull(owner.identity).userId
        MemberRestrictionNotices.retainOwner(app, owner.namespace, uid)
        GroupReviewNotices.retainOwner(app, owner.namespace)
        notices.reset(app.seenFeatures(uid))
        active.value = app.cachedMemberFeatures(uid)
    }

    fun unbind() {
        bound = null
        notices.reset()
        active.value = MemberFeatures("")
    }

    suspend fun refresh(owner: LoginSessionOwner) {
        refreshOnce(owner, null, null)
    }

    /** The direct cursor advances even when the separate policy GET fails. Retry once
     * outside the mutex so a resume or another successful refresh can supersede it. */
    suspend fun refreshAfterHint(owner: LoginSessionOwner, hintNanos: Long, wake: WakeAuthorization) {
        val failure = refreshOnce(owner, hintNanos, wake)
        // The SDK maps an unavailable /features endpoint through NICKNAME_PROFILE.
        if (failure != SessionFailureReason.NICKNAME_UNAVAILABLE && failure != SessionFailureReason.OPERATION_FAILED) return
        delay(1_500L)
        refreshOnce(owner, hintNanos, wake)
    }

    private suspend fun refreshOnce(
        owner: LoginSessionOwner, hintNanos: Long?, wake: WakeAuthorization?,
    ): SessionFailureReason? = gate.withLock {
        if (bound !== owner || wake?.runIfCurrent {} == false) return@withLock null
        if (hintNanos != null && hintNanos <= confirmedRequestStart) return@withLock null
        val started = SystemClock.elapsedRealtimeNanos()
        val next = try {
            owner.session.memberFeatures()
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            return@withLock (failure as? MatrixSessionFailure)?.reason
        }
        currentCoroutineContext().ensureActive()
        if (bound !== owner || wake?.runIfCurrent {} == false ||
            next.userId != active.value.userId || active.value.revision > next.revision) return@withLock null
        val restored = app.cacheMemberFeatures(next) ?: return@withLock null
        confirmedRequestStart = started
        active.value = next
        notices.receive(owner.namespace, next, app.seenFeatures(next.userId), restored)
        val identity = owner.identity ?: return@withLock null
        val authorization = wake ?: WakeAuthorization { bound === owner && owner.ifReadyForPush(identity, it) }
        MemberRestrictionNotices.reconcile(app, owner.namespace, next, authorization) { notices.inForeground }
        null
    }
}

internal fun MemberFeatures.permits(route: MomentsRoute) = when (route) {
    is MomentsRoute.Profile -> true
    is MomentsRoute.Compose -> canPublish
    is MomentsRoute.Share -> chat && moments
    is MomentsRoute.Photo -> moments || !route.shareable
    else -> moments
}

internal fun MemberFeatures.permits(action: MomentsAction) = when (action) {
    is MomentsAction.Open -> permits(action.route)
    MomentsAction.Publish, MomentsAction.PublishComment, is MomentsAction.Reply,
    MomentsAction.ReopenPublication, is MomentsAction.ResolveDraftExit, is MomentsAction.ReviewDraft,
    is MomentsAction.ResumeRepost, is MomentsAction.DiscardRepost, is MomentsAction.DiscardDamagedDraft -> canPublish
    is MomentsAction.ShareToContacts -> chat && moments
    is MomentsAction.PickImages -> action.target == MomentsPickerTarget.BANNER || canPublish
    MomentsAction.Back, MomentsAction.CancelPublication, is MomentsAction.EditProfile,
    MomentsAction.SaveProfile, is MomentsAction.EditBanner, is MomentsAction.RemoveBanner,
    is MomentsAction.Refresh, is MomentsAction.StopShare -> true
    else -> moments
}
