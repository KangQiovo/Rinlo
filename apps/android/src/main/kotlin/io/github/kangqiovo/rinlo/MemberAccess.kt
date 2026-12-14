package io.github.kangqiovo.rinlo

import android.content.Context
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import io.github.kangqiovo.rinlo.ui.MomentsAction
import io.github.kangqiovo.rinlo.ui.MomentsPickerTarget
import io.github.kangqiovo.rinlo.ui.MomentsRoute
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class MemberFeatureNotice(val namespace: String, val policy: MemberFeatures)

/** Only a confirmed server response can produce a prompt. Keep reasons in memory. */
internal class FeatureNotices(private val markSeen: (String, Long) -> Unit) {
    private val current = MutableStateFlow<MemberFeatureNotice?>(null)
    val state = current.asStateFlow()
    private var seen: MemberFeatures? = null
    private var seenRevision = -1L
    private var foreground = false

    fun reset(revision: Long = -1L) {
        current.value = null
        seen = null
        seenRevision = revision
    }

    fun setForeground(value: Boolean) {
        foreground = value
        // Recheck on resume before displaying a possibly expired or revoked rule.
        if (!value) current.value = null
    }

    fun receive(namespace: String, policy: MemberFeatures) {
        val acknowledged = seen?.restrictions
        val rules = policy.restrictions
        val onlyLifted = acknowledged != null && rules.size < acknowledged.size &&
            rules.all { (key, rule) -> acknowledged[key] == rule }
        when {
            rules.isEmpty() || seenRevision == policy.revision || onlyLifted -> {
                if (onlyLifted && rules.isNotEmpty() && seenRevision != policy.revision)
                    markSeen(policy.userId, policy.revision)
                seen = policy
                seenRevision = policy.revision
                current.value = null
            }
            foreground && current.value?.policy != policy -> current.value = MemberFeatureNotice(namespace, policy)
        }
    }

    fun acknowledge(notice: MemberFeatureNotice) {
        // A late event from an old dialog cannot consume a new account or newer policy.
        if (current.value !== notice) return
        seen = notice.policy
        seenRevision = notice.policy.revision
        markSeen(notice.policy.userId, seenRevision)
        current.value = null
    }
}

internal class MemberAccess(private val app: Context) {
    private val gate = Mutex()
    private val active = MutableStateFlow(MemberFeatures(""))
    val state = active.asStateFlow()
    val notices = FeatureNotices(app::noteFeatureRevision)
    private var bound: LoginSessionOwner? = null

    fun bind(owner: LoginSessionOwner) {
        bound = owner
        val uid = checkNotNull(owner.identity).userId
        notices.reset(app.seenFeatureRevision(uid))
        active.value = app.cachedMemberFeatures(uid)
    }

    fun unbind() {
        bound = null
        notices.reset()
        active.value = MemberFeatures("")
    }

    suspend fun refresh(owner: LoginSessionOwner) = gate.withLock {
        if (bound !== owner) return@withLock
        val next = try {
            owner.session.memberFeatures()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            return@withLock
        }
        currentCoroutineContext().ensureActive()
        if (bound !== owner || next.userId != active.value.userId || active.value.revision > next.revision) return@withLock
        if (next != active.value) {
            app.cacheMemberFeatures(next)
            active.value = next
        }
        notices.receive(owner.namespace, next)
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
    MomentsAction.ReopenPublication, is MomentsAction.ResolveDraftExit -> canPublish
    is MomentsAction.ShareToContacts -> chat && moments
    is MomentsAction.PickImages -> action.target == MomentsPickerTarget.BANNER || canPublish
    MomentsAction.Back, MomentsAction.CancelPublication, is MomentsAction.EditProfile,
    MomentsAction.SaveProfile, is MomentsAction.EditBanner, is MomentsAction.RemoveBanner,
    is MomentsAction.Refresh, is MomentsAction.StopShare -> true
    else -> moments
}
