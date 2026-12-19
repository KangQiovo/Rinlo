package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.MemberFeatures

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.HomeNotificationDestination
import io.github.kangqiovo.rinlo.ui.MomentsActivity
import io.github.kangqiovo.rinlo.ui.RinloNoticeCounts
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.moments_activity_moderation
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString

internal const val OPEN_CHAT_NOTICES = "io.github.kangqiovo.rinlo.action.CHAT_NOTICES"
internal const val OPEN_MOMENT_NOTICES = "io.github.kangqiovo.rinlo.action.MOMENT_NOTICES"
internal const val OPEN_PUBLICATION_NOTICE = "io.github.kangqiovo.rinlo.action.OPEN_PUBLICATION"
internal const val OPEN_CONTACT_NOTICES = "io.github.kangqiovo.rinlo.action.CONTACT_NOTICES"
internal const val OPEN_APPEAL_NOTICES = "io.github.kangqiovo.rinlo.action.APPEAL_NOTICES"
internal const val NoticeScope = "io.github.kangqiovo.rinlo.notice.SCOPE"
internal const val NoticeCountOnly = "io.github.kangqiovo.rinlo.notice.COUNT_ONLY"

internal val RinloNoticeKind.systemChannelId: String get() = "rinlo." + name.lowercase()

/** Retire existing previews, including old app versions. Preserve unread state and delivery
 * receipts, and do not cancel calls, transfers, foreground services or other channels. */
internal suspend fun dismissVisibleNoticePreviews(context: Context) = withContext(Dispatchers.IO) {
    val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
    val settings = AppearancePreferences(context)
    val channels = RinloNoticeKind.entries.mapTo(mutableSetOf()) { it.systemChannelId } +
        MissedChannel + AnnouncementReminders.CHANNEL
    if (settings.hideNoticePreviews()) SubmittedNotices.retire(manager) { !it.hidden }
    // notify() can still be queued in system_server when the user changes this preference.
    repeat(2) { pass ->
        if (pass > 0) delay(400L)
        if (!settings.hideNoticePreviews()) return@withContext
        manager.activeNotifications.forEach { item ->
            if (item.notification.channelId in channels && !item.notification.extras.getBoolean(NoticeCountOnly) &&
                settings.hideNoticePreviews()
            ) manager.cancel(item.tag, item.id)
        }
    }
}

private const val NoticeVersion = "io.github.kangqiovo.rinlo.notice.VERSION"
private const val NoticeEvent = "io.github.kangqiovo.rinlo.notice.EVENT"
private const val NoticeRoom = "io.github.kangqiovo.rinlo.notice.ROOM"
private const val NoticeActivity = "io.github.kangqiovo.rinlo.notice.ACTIVITY"

/** Never put chat text, a contact name, or a raw Matrix room ID in a navigation intent. */
internal fun noticeRoomKey(scope: String, roomId: String): String = noticeFingerprint(scope, roomId)

internal fun noticeFingerprint(namespace: String, value: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest("$namespace\u0000$value".encodeToByteArray()),
    )

private fun hashedActivityKey(scope: String, item: MomentsActivity) = noticeRoomKey(scope,
    listOf("activity", item.kind.name, item.id, item.postId, item.commentId.orEmpty()).joinToString("\u0000"))

internal fun singleActivityKey(
    scope: String, kind: RinloNoticeKind, count: Int, items: List<MomentsActivity>,
): String? {
    if (count != 1) return null
    val item = items.singleOrNull { !it.read && it.kind.noticeKind() == kind } ?: return null
    if (item.id.isBlank() || item.postId.isNullOrBlank() || item.commentId?.isBlank() == true) return null
    when (kind) {
        RinloNoticeKind.COMMENT, RinloNoticeKind.REPLY -> if (item.commentId == null) return null
        RinloNoticeKind.LIKE, RinloNoticeKind.REPOST -> if (item.commentId != null) return null
        RinloNoticeKind.MENTION -> Unit // Mentions may point to the post itself or one comment.
        RinloNoticeKind.CHAT, RinloNoticeKind.CONTACT, RinloNoticeKind.MODERATION -> return null
    }
    return hashedActivityKey(scope, item)
}

internal sealed interface ContactNoticeTarget {
    data class Update(val eventId: String) : ContactNoticeTarget
    data class Invitation(val roomId: String) : ContactNoticeTarget
}

internal class NoticeDestination(
    val tab: HomeNotificationDestination, val scope: String?, val roomKey: String?, val activityKey: String? = null,
    val appealToken: String? = null, val publicationId: String? = null, val groupReviews: Boolean = false,
) {
    fun accepts(owner: String): Boolean = scope == owner && owner.isNotBlank() &&
        (tab != HomeNotificationDestination.ADMIN_APPEALS || !appealToken.isNullOrBlank()) &&
        (publicationId == null || MomentPublicationNotice.isCurrent(owner, publicationId))

    fun allowsRoom(preferences: RinloNoticePreferences): Boolean = preferences.systemAllowed && when (tab) {
        HomeNotificationDestination.MESSAGES -> RinloNoticeKind.CHAT in preferences.enabled
        HomeNotificationDestination.CONTACTS -> RinloNoticeKind.CONTACT in preferences.enabled
        HomeNotificationDestination.MOMENTS, HomeNotificationDestination.ADMIN_APPEALS -> false
    }

    fun updateFor(owner: String, events: List<ContactUpdate>): String? {
        if (scope != owner || tab != HomeNotificationDestination.CONTACTS || roomKey == null) return null
        return events.firstOrNull { it.unread && noticeRoomKey(owner, it.id) == roomKey }?.id
    }

    // Invitations and journal entries use the same opaque key. Either source can
    // be empty on cold start. Resolve the first authorized match, not the first snapshot.
    suspend fun contactTarget(
        owner: String,
        updates: Flow<List<ContactUpdate>>,
        rooms: Flow<List<DirectRoom>>,
    ): ContactNoticeTarget? {
        if (tab != HomeNotificationDestination.CONTACTS || roomKey == null || !accepts(owner)) return null
        return merge(
            updates.mapNotNull { updateFor(owner, it)?.let(ContactNoticeTarget::Update) },
            rooms.mapNotNull { roomFor(owner, it)?.let(ContactNoticeTarget::Invitation) },
        ).firstOrNull()
    }

    fun roomFor(owner: String, rooms: List<DirectRoom>): String? {
        if (scope != owner || roomKey == null) return null
        return rooms.singleOrNull {
            !it.isSelf && !it.muted && when (tab) {
                HomeNotificationDestination.MESSAGES -> it.membership == DirectMembership.JOINED
                HomeNotificationDestination.CONTACTS -> it.membership == DirectMembership.INVITED
                HomeNotificationDestination.MOMENTS, HomeNotificationDestination.ADMIN_APPEALS -> false
            } && noticeRoomKey(owner, it.id) == roomKey
        }?.id
    }

    /** Reconcile a tap against fresh, account-authorized activity, never a cached post. */
    fun activityFor(
        owner: String, items: List<MomentsActivity>, counts: RinloNoticeCounts, preferences: RinloNoticePreferences,
    ): MomentsActivity? {
        if (tab != HomeNotificationDestination.MOMENTS || scope != owner || activityKey == null ||
            !preferences.systemAllowed) return null
        val match = items.singleOrNull { !it.read && hashedActivityKey(owner, it) == activityKey } ?: return null
        val kind = match.kind.noticeKind()
        return match.takeIf {
            kind in preferences.enabled && singleActivityKey(owner, kind, counts[kind], items) == activityKey
        }
    }
}

internal fun Intent.noticeDestination(): NoticeDestination? {
    if (action == OPEN_PUBLICATION_NOTICE) return MomentPublicationNotice.destination(identifier)
    if (action == OPEN_APPEAL_NOTICES) {
        val scope = getStringExtra(NoticeScope)?.takeIf { it.isNotBlank() } ?: return null
        val key = identifier?.takeIf { it.length == 36 } ?: return null
        return NoticeDestination(HomeNotificationDestination.ADMIN_APPEALS, scope, null, appealToken = key)
    }
    val tab = when (action) {
        OPEN_CHAT_NOTICES -> HomeNotificationDestination.MESSAGES
        OPEN_CONTACT_NOTICES -> HomeNotificationDestination.CONTACTS
        OPEN_MOMENT_NOTICES -> HomeNotificationDestination.MOMENTS
        else -> return null
    }
    val scope = getStringExtra(NoticeScope)?.takeIf { it.isNotBlank() } ?: return null
    val key = if (tab != HomeNotificationDestination.MOMENTS) getStringExtra(NoticeRoom) else null
    if (tab == HomeNotificationDestination.CONTACTS && key == GroupReviewNotices.TARGET) {
        return NoticeDestination(tab, scope, null, groupReviews = true)
    }
    val activity = if (tab == HomeNotificationDestination.MOMENTS) getStringExtra(NoticeActivity) else null
    return NoticeDestination(tab, scope, key, activity)
}

/** Ignore stale deliveries before changing the current Activity's pending navigation.
 * During cold restore the owner is still unknown and is checked once ready. */
internal fun Intent.isStaleAccountNotice(readyOwner: String?): Boolean {
    when (action) {
        OPEN_CHAT_NOTICES, OPEN_CONTACT_NOTICES, OPEN_MOMENT_NOTICES, OPEN_APPEAL_NOTICES, OPEN_PUBLICATION_NOTICE -> Unit
        else -> return false
    }
    val target = noticeDestination() ?: return true
    return readyOwner != null && !target.accepts(readyOwner)
}

internal fun noticeIntent(context: Context, kind: RinloNoticeKind, scope: String?, targetKey: String?): Intent {
    val action = when (kind) {
        RinloNoticeKind.CHAT -> OPEN_CHAT_NOTICES
        RinloNoticeKind.CONTACT -> OPEN_CONTACT_NOTICES
        else -> OPEN_MOMENT_NOTICES
    }
    val detailKey = targetKey.takeUnless { kind == RinloNoticeKind.MODERATION }
    return Intent(context, MainActivity::class.java)
        .setAction(action)
        // A replacement event in this channel must not repoint an older pending tap.
        .setIdentifier(if (scope != null && detailKey != null) "$scope:$detailKey" else scope)
        .putExtra(NoticeScope, scope)
        .putExtra(if (action == OPEN_MOMENT_NOTICES) NoticeActivity else NoticeRoom, detailKey)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}

internal data class RinloNoticePreview(val id: String, val text: String) {
    override fun toString(): String = "RinloNoticePreview(redacted)"
}

// Android can silently drop an update during a burst, even if notify() returns normally.
// Share the pacing across foreground and wake deliveries. No jobs or private text are queued
// here: collectLatest cancels obsolete deliveries and revoked owners are checked after waiting.
internal object NotificationPacing {
    private const val GapMillis = 300L
    private val mutex = Mutex()
    private var next = 0L

    suspend fun <T> deliver(action: suspend () -> T): T = mutex.withLock {
        delay((next - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        currentCoroutineContext().ensureActive()
        action().also { next = SystemClock.elapsedRealtime() + GapMillis }
    }
}

/** Reuses one Android notification per category and keeps lock-screen summaries separate. */
internal class RinloSystemNotices(context: Context) {
    // An event can have a new display name or edited preview without its ID or count changing.
    // Keep only a digest of the rendered text while the account is active.
    private data class Published(
        val scope: String?,
        val count: Int,
        val previewIds: List<String>,
        val previewDigests: List<String>,
        val targetKey: String?,
        val latestActivityId: String?,
        val restricted: Boolean,
    )

    private fun restricted(kind: RinloNoticeKind, scope: String?, targetKey: String?) =
        AppearancePreferences(context).hideNoticePreviews() ||
            kind == RinloNoticeKind.CHAT && context.isPrivateChatTarget(scope, targetKey)

    private fun publication(
        scope: String?, kind: RinloNoticeKind, counts: RinloNoticeCounts, previews: List<RinloNoticePreview>,
        targetKey: String?, activities: ActivityPreviews,
    ): Published {
        val latest = if (kind.isMatrixCategory) null else {
            activities[kind]?.firstOrNull { !it.read && it.kind.noticeKind() == kind && it.id.isNotBlank() }?.id
                ?: previews.firstOrNull()?.id?.takeIf(String::isNotBlank)
                ?: counts.oldestUnreadActivityId?.takeIf { counts.activity == 1 }?.toString()
        }
        return Published(scope, counts[kind], previews.map { it.id }, previews.map { noticeFingerprint(it.id, it.text) },
            targetKey, latest, restricted(kind, scope, targetKey))
    }

    private suspend fun notificationLines(
        kind: RinloNoticeKind, count: Int, previews: List<RinloNoticePreview>,
    ): List<RinloNoticePreview> {
        // A count-only wake can arrive before the page. Never reuse post text as a removal preview.
        if (kind == RinloNoticeKind.MODERATION && count > 0) {
            return listOf(RinloNoticePreview(previews.firstOrNull()?.id.orEmpty(), getString(Res.string.moments_activity_moderation)))
        }
        return previews.take(minOf(count, NoticePreviewLimit))
    }

    private val context = context.applicationContext
    private val manager = checkNotNull(this.context.getSystemService(NotificationManager::class.java))
    private val preferences = this.context.getSharedPreferences("rinlo-notifications", Context.MODE_PRIVATE)
    private val published = mutableMapOf<RinloNoticeKind, Published>()
    private var generation = 0L
    private val matrix = MatrixNoticePublisher(this.context, manager)
    private val interactions by lazy { InteractionNoticeReceipts(this.context) }

    /** Called under the owner's lease. Keep decisions, administrator alerts and read receipts intact. */
    fun applyRestrictions(owner: String, access: MemberFeatures) {
        if (access.canCall && access.moments) return
        val hidden = RinloNoticeKind.entries.filterNot(access::allowsNotice)
        val ids = hidden.mapTo(mutableSetOf(), ::notificationId)
        if (!access.canCall) {
            ids.add(MissedCallId)
            clearColdCallsForOwner(context, owner)
        }
        hidden.forEach { if (published[it]?.scope == owner) published.remove(it) }
        SubmittedNotices.retire(manager) {
            it.owner == owner && (it.id in ids || !access.canCall && it.call)
        }
        manager.activeNotifications.forEach { row ->
            val extras = row.notification.extras
            if (extras.getString(NoticeScope) == owner &&
                (row.id in ids || !access.canCall && extras.getBoolean(NoticeCallSummary))
            ) {
                manager.cancel(row.tag, row.id)
            }
        }
    }

    suspend fun updateMatrix(
        owner: String, rooms: List<DirectRoom>, unread: Map<String, Int>, decisions: List<RinloNoticePreview>,
        decisionCount: Int, options: RinloNoticePreferences, authorization: WakeAuthorization,
        clearDecisions: Boolean = false, activeRoomId: String? = null, ownId: String = owner,
        updates: List<ContactUpdate> = emptyList(), chatsReady: Boolean = true,
    ): Boolean {
        val version = ++generation
        val effective = options.forMember(context.cachedMemberFeatures(ownId))
        return matrix.deliver(owner, rooms, unread, decisions, decisionCount, effective,
            WakeAuthorization { commit -> generation == version && authorization.runIfCurrent(commit) },
            clearDecisions, activeRoomId, ownId, updates, chatsReady)
    }

    fun read(): RinloNoticePreferences = RinloNoticePreferences(
        enabled = RinloNoticeKind.entries.filterTo(mutableSetOf()) { preferences.getBoolean(it.name, true) },
        systemAllowed = manager.areNotificationsEnabled() &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
    )

    fun allowsWake(kind: WakeKind): Boolean {
        if (DebugServices.blocked) return false
        val preferences = read()
        if (!preferences.systemAllowed) return false
        return preferences.enabled.any { category ->
            val matrix = category == RinloNoticeKind.CHAT || category == RinloNoticeKind.CONTACT
            matrix == (kind == WakeKind.Matrix)
        }
    }

    fun setEnabled(kind: RinloNoticeKind, enabled: Boolean): RinloNoticePreferences {
        preferences.edit().putBoolean(kind.name, enabled).apply()
        if (!enabled) {
            generation++
            clear(kind)
            matrix.clear(kind)
            if (kind == RinloNoticeKind.CONTACT) {
                AnnouncementReminders.clear(context)
                AdminAppealNotices.clear(context)
                MemberRestrictionNotices.clear(context)
                GroupReviewNotices.clear(context)
            }
        }
        return read()
    }

    suspend fun update(
        counts: RinloNoticeCounts?,
        preferences: RinloNoticePreferences,
        viewingActivity: Boolean,
        previews: Map<RinloNoticeKind, List<RinloNoticePreview>> = emptyMap(),
        scope: String? = null,
        singleChatRoom: String? = null,
        singleInvitation: String? = null,
        activities: ActivityPreviews = emptyMap(),
        interactionsOnly: Boolean = false,
        ownId: String? = null,
    ) {
        require(counts != null || interactionsOnly)
        val version = ++generation
        // Clear all invalid categories before any suspension, including a previous owner's preview.
        val categories = RinloNoticeKind.entries.filterNot { interactionsOnly && it.isMatrixCategory }
        val wanted = mutableListOf<RinloNoticeKind>()
        val access = ownId?.let(context::cachedMemberFeatures)
        for (kind in categories) {
            if (access?.allowsNotice(kind) == false) {
                if (published[kind]?.scope == scope && scope != null) dismiss(kind)
                continue
            }
            if (!preferences.systemAllowed || kind !in preferences.enabled || counts?.get(kind) == 0) {
                clear(kind)
                continue
            }
            if (published[kind]?.let { it.scope != scope } == true) clear(kind)
            // Viewing the inbox dismisses the alert. Retain the scoped fingerprint until
            // confirmation so leaving before the network response cannot ring it again.
            if (viewingActivity && !kind.isMatrixCategory) dismiss(kind) else wanted.add(kind)
        }
        // While the first count is in flight, keep reminders posted by the cold worker.
        if (counts == null) return
        for (kind in wanted) {
            if (version != generation) return
            val count = counts[kind]
            val visiblePreviews = notificationLines(kind, count, previews[kind].orEmpty())
            val targetKey = if (scope != null) when (kind) {
                RinloNoticeKind.CHAT -> singleChatRoom?.let { noticeRoomKey(scope, it) }
                RinloNoticeKind.CONTACT -> singleInvitation?.takeIf { count == 1 }?.let { noticeRoomKey(scope, it) }
                else -> singleActivityKey(scope, kind, count, activities[kind].orEmpty())
            } else null
            val current = publication(scope, kind, counts, visiblePreviews, targetKey, activities)
            if (published[kind] == current) continue
            val title = getString(kind.label)
            val summary = getString(kind.countLabel, count)
            NotificationPacing.deliver {
                if (version == generation && (ownId == null || context.cachedMemberFeatures(ownId).allowsNotice(kind))) {
                    publish(kind, current, title, summary, visiblePreviews)
                }
            }
        }
    }

    /** The cold worker updates only the categories it refreshed for this verified account. */
    suspend fun updateAfterWake(
        request: WakeRequest, counts: RinloNoticeCounts, authority: WakeAuthorization,
        activities: ActivityPreviews = emptyMap(),
    ): Boolean {
        if (!authority.runIfCurrent {}) return false
        val scope = request.account.namespace
        val ownId = request.account.identity.userId
        val categories = if (request.kind == WakeKind.Matrix) listOf(RinloNoticeKind.CHAT)
            else RinloNoticeKind.entries.filter { it != RinloNoticeKind.CHAT && it != RinloNoticeKind.CONTACT }
        val previews = if (request.kind == WakeKind.Moments && activities.isNotEmpty()) {
            buildNoticePreviews(emptyList(), emptyMap(), null, activities)
        } else emptyMap()
        val labels = categories.associateWith {
            getString(it.label) to getString(it.countLabel, counts[it])
        }
        return withContext(Dispatchers.Main.immediate) {
            val pending = mutableListOf<RinloNoticeKind>()
            if (!authority.runIfCurrent {}) return@withContext false
            val snapshot = withContext(Dispatchers.IO) { manager.activeNotifications }
            val valid = authority.runIfCurrent {
                val preferences = read().forMember(context.cachedMemberFeatures(ownId))
                matrix.retireOtherOwners(scope, snapshot)
                val active = snapshot.filter { it.tag == null }.associateBy { it.id }
                // A restarted worker has no in-memory publication history. On owner changes
                // retire the previous account's other categories and their private previews too.
                for (kind in RinloNoticeKind.entries) {
                    val previous = active[notificationId(kind)]?.notification ?: continue
                    if (previous.extras.getString(NoticeScope) != scope) clear(kind)
                }
                for (category in categories) {
                    val count = counts[category]
                    if (count <= 0 || !preferences.systemAllowed || category !in preferences.enabled) {
                        clear(category)
                    } else {
                        val existing = active[notificationId(category)]?.notification
                        if (existing != null) {
                            val sameOwner = existing.extras.getString(NoticeScope) == scope
                            // Matrix wakes have only counts. Moments can replace an event at the same count.
                            if (request.kind == WakeKind.Matrix && sameOwner && existing.number == count &&
                                (existing.extras.getBoolean(NoticeCountOnly) || !restricted(category, scope, null))) continue
                        }
                        pending.add(category)
                    }
                }
            }
            if (!valid) return@withContext false
            val version = generation
            for (category in pending) {
                val visible = notificationLines(category, counts[category], previews[category].orEmpty())
                val delivered = NotificationPacing.deliver {
                    version == generation && authority.runIfCurrent {
                        val allowed = read().forMember(context.cachedMemberFeatures(ownId))
                        if (!allowed.systemAllowed || category !in allowed.enabled) {
                            clear(category)
                            return@runIfCurrent
                        }
                        val count = counts[category]
                        val (title, summary) = labels.getValue(category)
                        val target = singleActivityKey(scope, category, count, activities[category].orEmpty())
                        publish(category, publication(scope, category, counts, visible, target, activities), title, summary, visible)
                    }
                }
                if (!delivered) return@withContext false
            }
            true
        }
    }

    private fun publish(
        kind: RinloNoticeKind, current: Published, title: String, summary: String, visiblePreviews: List<RinloNoticePreview>,
    ) {
        if (DebugServices.blocked) return
        val count = current.count
        val scope = current.scope
        val previous = published[kind]?.takeIf { it.scope == scope }
        val notificationId = notificationId(kind)
        val delivered = manager.activeNotifications.firstOrNull { it.tag == null && it.id == notificationId }
            ?.notification?.takeIf { it.extras.getString(NoticeScope) == scope }
        val receipt = interactions.prepare(kind, scope, count, current.latestActivityId)
        if (delivered == null && receipt?.alreadyShown == true) {
            // Swiping away a reminder doesn't mark the interaction read. Don't resurrect it
            // on each periodic catch-up, service tick, FCM wake or app re-entry.
            receipt.record()
            published[kind] = current
            return
        }
        val fingerprint = noticeFingerprint(scope.orEmpty(), current.latestActivityId ?: current.previewIds.joinToString("\u0000"))
        // The user can change the privacy setting while the publisher waits for its turn.
        val hidden = current.restricted || restricted(kind, scope, current.targetKey)
        val lines = if (hidden) emptyList() else visiblePreviews
        val version = noticeFingerprint(fingerprint, listOf(title, summary, current.previewDigests.takeUnless { hidden },
            current.targetKey, count).joinToString("\u0000"))
        if (delivered?.extras?.getString(NoticeVersion) == version) {
            receipt?.record()
            published[kind] = current
            return
        }
        val refreshed = receipt?.alreadyShown == true ||
            previous != null && previous.latestActivityId == current.latestActivityId &&
                previous.previewIds == current.previewIds && previous.count == count ||
            delivered != null && (delivered.extras.getString(NoticeEvent) == fingerprint ||
                delivered.number > count || delivered.number == count && current.latestActivityId == null &&
                    current.previewIds.none(String::isNotBlank))
        val channelId = kind.systemChannelId
        val channel = NotificationChannel(channelId, title, NotificationManager.IMPORTANCE_DEFAULT)
        channel.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        manager.createNotificationChannel(channel)
        val intent = noticeIntent(context, kind, scope, current.targetKey)
        val destination = PendingIntent.getActivity(
            context, notificationId, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val publicNotice = Notification.Builder(context, channelId)
            .setGroup(channelId)
            .setContentTitle(title)
            .setContentText(summary)
            .setSmallIcon(R.drawable.ic_rinlo_notice)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setNumber(count)
            .setContentIntent(destination)
            .build()
        val privateNotice = Notification.Builder(context, channelId)
            .setGroup(channelId)
            .setContentTitle(title)
            .setContentText(lines.firstOrNull()?.text ?: summary)
            .setSmallIcon(R.drawable.ic_rinlo_notice)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotice)
            .addExtras(Bundle().apply {
                putString(NoticeScope, scope)
                putBoolean(NoticeCountOnly, lines.isEmpty())
                putString(NoticeVersion, version)
                putString(NoticeEvent, fingerprint)
            })
            .setCategory(if (kind == RinloNoticeKind.CHAT) Notification.CATEGORY_MESSAGE else Notification.CATEGORY_SOCIAL)
            .setNumber(count)
            .setContentIntent(destination)
            .setOnlyAlertOnce(refreshed)
            .setAutoCancel(true)
        when (lines.size) {
            0 -> Unit
            1 -> privateNotice.setStyle(Notification.BigTextStyle().bigText(lines.single().text))
            else -> privateNotice.setStyle(Notification.InboxStyle().setSummaryText(summary).apply {
                lines.forEach { addLine(it.text) }
            })
        }
        try {
            SubmittedNotices.post(manager, null, notificationId, privateNotice.build())
            receipt?.record()
            published[kind] = current
        } catch (_: SecurityException) {
            // Permission can change between reading the preference and posting.
            clear(kind)
        }
    }

    fun clear() {
        generation++
        RinloNoticeKind.entries.forEach(::clear)
        matrix.clear()
        AnnouncementReminders.clear(context)
        AdminAppealNotices.clear(context)
        MemberRestrictionNotices.clear(context)
        GroupReviewNotices.clear(context)
    }

    private fun clear(kind: RinloNoticeKind) {
        dismiss(kind)
        interactions.clear(kind)
    }

    private fun dismiss(kind: RinloNoticeKind) {
        SubmittedNotices.cancel(manager, notificationId(kind))
        published.remove(kind)
    }

    private fun notificationId(kind: RinloNoticeKind) = 500 + kind.ordinal
}
