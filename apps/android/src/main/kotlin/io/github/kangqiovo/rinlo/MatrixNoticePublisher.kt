package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind
import io.github.kangqiovo.rinlo.ui.contactUpdateNotice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString as composeString

internal val RinloNoticeKind.isMatrixCategory: Boolean
    get() = this == RinloNoticeKind.CHAT || this == RinloNoticeKind.CONTACT

private const val Prefix = "rinlo.matrix."
private const val Decision = Prefix + "decision."
private const val Fingerprint = Prefix + "event"
private const val Content = Prefix + "content"
private const val Resolved = Prefix + "resolved"
private const val ChatId = 500
private const val ContactId = 505

/** Keep the Android tray bounded; all remaining unread counts are represented by a tappable summary. */
private const val MaxIndividualRooms = 12

/** NotificationManager can return from notify() before a tagged row is visible to
 * getActiveNotifications(). Keep cancellation handles across foreground/worker handover.
 * Neither a Notification nor a display string is retained. */
internal object SubmittedMatrixNotices {
    class Handle(val owner: String, val tag: String, val id: Int, val hidden: Boolean, val elapsed: Long)
    private val submitted = linkedMapOf<String, Handle>()

    @Synchronized
    fun post(manager: NotificationManager, owner: String, tag: String, id: Int, notice: Notification) {
        manager.notify(tag, id, notice)
        submitted.remove(tag)
        submitted[tag] = Handle(owner, tag, id, notice.extras.getBoolean(NoticeCountOnly), SystemClock.elapsedRealtime())
        if (submitted.size > 64) submitted.remove(submitted.keys.first())
    }

    @Synchronized
    fun retire(manager: NotificationManager, shouldCancel: (Handle) -> Boolean) {
        val now = SystemClock.elapsedRealtime()
        submitted.values.removeAll { item ->
            when {
                now - item.elapsed > 5_000L -> true // Older rows are covered by the Android snapshot.
                shouldCancel(item) -> { manager.cancel(item.tag, item.id); true }
                else -> false
            }
        }
    }
}

/** Also retire an existing preview when the user restricts a conversation.
 * Reading and muting are independent, so leave the delivery receipt and unread count intact. */
internal suspend fun dismissChatPreview(context: Context, namespace: String, target: String) =
    withContext(Dispatchers.IO) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return@withContext
        val tag = Prefix + RinloNoticeKind.CHAT.name + "." + target
        SubmittedMatrixNotices.retire(manager) {
            it.owner == namespace && !it.hidden && (it.tag == tag || it.tag == missedTag(target))
        }
        repeat(2) { pass ->
            if (pass > 0) delay(400L)
            for (item in manager.activeNotifications) {
                val chat = item.id == ChatId && (item.tag == null || item.tag == tag)
                if (!chat && !item.isMissedCallFor(target)) continue
                if (item.notification.extras.getString(NoticeScope) != namespace ||
                    item.notification.extras.getBoolean(NoticeCountOnly)) continue
                manager.cancel(item.tag, item.id)
            }
        }
    }

private val DirectRoom.clearedWithoutNewMessage: Boolean
    get() = localHistoryCleared && preview == null

/** Store no rendered text or content hashes. An unresolved wake has only an unread-count
 * digest. When its real event ID becomes available, replace the provisional identity silently. */
private data class Receipt(val key: String, val event: String?, val total: String) {
    fun matches(other: Receipt?): Boolean = other != null && key == other.key &&
        if (event != null && other.event != null) event == other.event else total == other.total
}

private fun receipt(tag: String, event: String?, count: Int) =
    Receipt(noticeFingerprint(Prefix, tag), event, noticeFingerprint(tag, count.toString()))

/** Only SDK-proved previews may enter the decision channel. A journal record can suppress
 * a stale preview, but it cannot issue one. The same event key covers live and catch-up. */
private class DecisionProjection(
    owner: String, private val ownId: String, previews: List<RinloNoticePreview>, total: Int,
    updates: List<ContactUpdate>, rooms: List<DirectRoom>, private val activeRoomId: String?,
    enabled: Boolean, previous: String?,
) {
    val key = noticeRoomKey(owner, "decisions")
    val tag = Decision + key
    private val muted = rooms.filter { it.muted }.mapTo(mutableSetOf()) { it.id }
    private val unique = previews.distinctBy { it.id }
    private val rows = if (unique.isEmpty()) emptyMap() else {
        val ids = unique.mapTo(mutableSetOf()) { it.id }
        updates.filter { it.id in ids }.associateBy { it.id }
    }
    private fun suppressed(row: ContactUpdate) =
        !row.unread || row.silent || row.actorId == ownId || row.roomId in muted || row.roomId == activeRoomId ||
            row.groupName != null || row.memberId != row.actorId ||
            row.kind != ContactUpdateKind.FRIEND_ACCEPTED && row.kind != ContactUpdateKind.FRIEND_DECLINED

    val visible = unique.filter { enabled && rows[it.id]?.let(::suppressed) != true }
    val count = (total - (previews.size - visible.size)).coerceAtLeast(0)
    val roomId = visible.firstOrNull()?.let { rows[it.id]?.roomId }
    val retire = previous != null && updates.any {
        (it.kind == ContactUpdateKind.FRIEND_ACCEPTED || it.kind == ContactUpdateKind.FRIEND_DECLINED) &&
            suppressed(it) && noticeFingerprint(key, it.id) == previous
    }
    fun event(id: String) = noticeFingerprint(key, id)
    private fun marker(id: String) = event(id).let { receipt("$tag.$it", it, 1) }
    val withheld = unique.filter { !enabled || rows[it.id]?.let(::suppressed) == true }.map { marker(it.id) }
    val markers = visible.map { marker(it.id) }
}

/** Main-thread writes. Workers and the foreground publisher share the same store. Keep only
 * the most recent identity per account/category/room, across dismissals and account changes. */
private class NoticeReceipts(context: Context) {
    private val store = context.getSharedPreferences("rinlo-matrix-receipts", Context.MODE_PRIVATE)
    private val records = linkedMapOf<String, Receipt>()

    init {
        for (line in store.getString("v1", null).orEmpty().lineSequence().take(ReceiptLimit)) {
            val cells = line.split('.')
            if (cells.size != 3 || cells[0].length != 43 || cells[2].length != 43 ||
                (cells[1].isNotEmpty() && cells[1].length != 43)) continue
            records[cells[0]] = Receipt(cells[0], cells[1].ifEmpty { null }, cells[2])
        }
    }

    fun seen(item: Receipt) = item.matches(records[item.key])

    fun record(items: Collection<Receipt>, zeros: List<Receipt> = emptyList()) {
        var changed = false
        // An explicit zero ends the count-only fallback for this room. Retain an
        // established event ID so a stale SDK preview cannot resurrect it. Do not
        // allocate receipts for rooms which have never produced a notification.
        for (zero in zeros) {
            val previous = records[zero.key] ?: continue
            if (previous.total == zero.total) continue
            if (previous.event == null) records.remove(zero.key)
            else records[zero.key] = previous.copy(total = zero.total)
            changed = true
        }
        for (item in items) {
            val previous = records[item.key]
            if (previous == item || item.event == null && item.matches(previous)) continue
            records.remove(item.key)
            records[item.key] = item
            if (records.size > ReceiptLimit) records.remove(records.keys.first())
            changed = true
        }
        if (changed) {
            val rows = records.values.joinToString("\n") { "${it.key}.${it.event.orEmpty()}.${it.total}" }
            store.edit().putString("v1", rows).apply()
        }
    }

    companion object {
        private const val ReceiptLimit = 256
        private var instance: NoticeReceipts? = null
        fun shared(context: Context) = instance ?: NoticeReceipts(context.applicationContext).also { instance = it }
    }
}

private fun DirectRoom.noticeEvent(target: String): String? {
    if (membership == DirectMembership.INVITED) return noticeFingerprint(target, id)
    return preview?.takeIf { !it.own && it.call == null }?.eventId?.takeIf(String::isNotBlank)
        ?.let { noticeFingerprint(target, it) }
}

private fun suppressedReceipts(
    owner: String, rooms: List<DirectRoom>, unread: Map<String, Int>, options: RinloNoticePreferences,
    activeRoomId: String?, viewingContacts: Boolean,
): List<Receipt> = buildList {
    for (room in rooms) {
        if (room.isSelf || room.clearedWithoutNewMessage) continue
        val chat = room.membership == DirectMembership.JOINED
        if (!chat && room.membership != DirectMembership.INVITED) continue
        val kind = if (chat) RinloNoticeKind.CHAT else RinloNoticeKind.CONTACT
        val viewed = if (chat) room.id == activeRoomId else viewingContacts
        if (!viewed && !room.muted && options.systemAllowed && kind in options.enabled) continue
        val count = if (chat) unread.getOrDefault(room.id, 0) else 1
        if (count <= 0 && !viewed) continue
        val target = noticeRoomKey(owner, room.id)
        val event = room.noticeEvent(target)
        if (event == null && count <= 0) continue
        add(receipt(Prefix + kind.name + "." + target, event, count))
    }
}

private class Entry(
    val kind: RinloNoticeKind, val tag: String, val target: String?, val count: Int,
    val title: String, val summary: String, val preview: String?, val event: String?,
    val roomId: String? = null, val decisionMarkers: List<Receipt> = emptyList(),
    val call: Boolean = false,
) {
    val marker = receipt(tag, event, count)
    val id = if (kind == RinloNoticeKind.CHAT) ChatId else ContactId
    // Do not even expose a content-dependent hash in count-only notification extras.
    val visibleDigest = noticeFingerprint(tag, listOf(title, summary, preview, event).joinToString("\u0000"))
    val hiddenDigest = noticeFingerprint(tag, listOf(summary, event).joinToString("\u0000"))
    fun restricted(context: Context, owner: String, ownId: String): Boolean =
        if (roomId != null) context.hideChatDetails(owner, ownId, roomId)
        else AppearancePreferences(context).hideNoticePreviews()
}

private data class MatrixDelivery(
    val entries: List<Entry>,
    val suppressed: List<Receipt>,
    val decisions: DecisionProjection,
    val zeros: List<Receipt>,
)

private suspend fun Context.matrixEntries(
    owner: String, rooms: List<DirectRoom>, unread: Map<String, Int>, decisions: DecisionProjection,
    options: RinloNoticePreferences, activeRoomId: String?,
    updates: List<ContactUpdate>, ownId: String,
): List<Entry> = buildList {
    if (!options.systemAllowed) return@buildList
    val callsAllowed = cachedMemberFeatures(ownId).canCall
    val visible = rooms.filter {
        !it.isSelf && !it.muted && it.id != activeRoomId && !it.clearedWithoutNewMessage
    }.distinctBy { it.id }
    for (kind in listOf(RinloNoticeKind.CHAT, RinloNoticeKind.CONTACT)) {
        if (kind !in options.enabled) continue
        val chat = kind == RinloNoticeKind.CHAT
        val entries = visible.filter {
            if (chat) it.membership == DirectMembership.JOINED && unread.getOrDefault(it.id, 0) > 0 &&
                (callsAllowed || it.preview?.call == null)
            else it.membership == DirectMembership.INVITED
        }.sortedByDescending { it.preview?.timestamp ?: it.lastActivityAt ?: 0L }
        fun count(room: DirectRoom) = if (chat) unread.getValue(room.id) else 1
        for (room in entries.take(MaxIndividualRooms)) {
            val target = noticeRoomKey(owner, room.id)
            val group = room.group != null
            val route = when {
                chat && group -> R.string.push_group
                chat -> R.string.push_dm
                group -> R.string.push_group_invite
                else -> R.string.push_invite
            }
            val title = getString(route)
            val groupName = if (group) noticeName(room.label, "", room.id) else null
            val preview = if (chat) room.systemPreview() else incomingRequestPreviews(listOf(room)).firstOrNull()
            val summary = composeString(kind.countLabel, count(room))
            add(Entry(kind, Prefix + kind.name + "." + target, target, count(room),
                groupName?.let { "$title ｜ $it" } ?: title, summary, preview?.text, room.noticeEvent(target), room.id,
                call = chat && room.preview?.call != null))
        }
        if (entries.size > MaxIndividualRooms) {
            val rest = entries.drop(MaxIndividualRooms)
            val n = rest.sumOf { count(it).toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val key = noticeRoomKey(owner, "other-" + kind.name)
            add(Entry(kind, Prefix + "other." + key, null, n, composeString(kind.label), composeString(kind.countLabel, n),
                null, noticeFingerprint(key, rest.first().id)))
        }
    }
    if (RinloNoticeKind.CONTACT in options.enabled && updates.isNotEmpty()) {
        // Friend decisions already have their own publisher. Summarise each other inbox separately.
        val muted = rooms.filter { it.muted }.mapTo(mutableSetOf()) { it.id }
        val batches = updates.filter {
            it.unread && !it.silent && it.actorId != ownId && it.roomId !in muted && it.roomId != activeRoomId &&
                it.kind != ContactUpdateKind.FRIEND_ACCEPTED && it.kind != ContactUpdateKind.FRIEND_DECLINED
        }.groupBy { it.kind.name.startsWith("GROUP_") }
        for ((group, events) in batches) {
            val event = events.maxBy { it.timestamp }
            val key = noticeRoomKey(owner, "events-$group")
            val target = noticeRoomKey(owner, event.id)
            val title = getString(if (group) R.string.push_group_change else R.string.push_contact_change)
            val groupLabel = event.groupName?.let { noticeName(it, "", event.roomId) }?.takeIf { it.isNotBlank() }
            val preview = listOfNotNull(groupLabel, contactUpdateNotice(event, ownId)).joinToString(" | ")
            add(Entry(RinloNoticeKind.CONTACT, Prefix + "changes." + key, target, events.size, title,
                composeString(RinloNoticeKind.CONTACT.countLabel, events.size), preview,
                noticeFingerprint(key, event.id), event.roomId.takeIf { it.isNotBlank() }))
        }
    }
    if (RinloNoticeKind.CONTACT in options.enabled && decisions.visible.isNotEmpty() && decisions.count > 0) {
        val kind = RinloNoticeKind.CONTACT
        val first = decisions.visible.first()
        add(Entry(kind, decisions.tag, null, decisions.count, getString(R.string.push_decision),
            composeString(kind.countLabel, decisions.count), first.text, decisions.event(first.id),
            decisions.roomId, decisions.markers))
    }
}

/** One account-scoped notification per conversation. FCM carries no routing or preview data.
 * The same reconciliation runs after a cold SDK sync and while the UI owns that SDK. */
internal class MatrixNoticePublisher(private val context: Context, private val manager: NotificationManager) {

    fun retireOtherOwners(
        owner: String, snapshot: Array<out StatusBarNotification>, activeRoomId: String? = null,
        suppressedRooms: Set<String> = emptySet(),
    ) {
        SubmittedMatrixNotices.retire(manager) { it.owner != owner }
        snapshot.forEach {
            if ((it.tag?.startsWith(Prefix) == true || it.tag == null && it.id in 500..507) &&
                it.notification.extras.getString(NoticeScope) != owner
            ) {
                manager.cancel(it.tag, it.id)
            }
        }
        clearMissedCalls(context, owner, activeRoomId, snapshot, suppressedRooms)
    }

    fun clear(kind: RinloNoticeKind? = null) {
        if (kind != null && !kind.isMatrixCategory) return
        val id = when (kind) {
            RinloNoticeKind.CHAT -> ChatId
            RinloNoticeKind.CONTACT -> ContactId
            else -> null
        }
        SubmittedMatrixNotices.retire(manager) {
            id == null || it.id == id || id == ChatId && it.id == MissedCallId
        }
        val snapshot = manager.activeNotifications
        snapshot.filter { it.tag?.startsWith(Prefix) == true && (id == null || it.id == id) }
            .forEach { manager.cancel(it.tag, it.id) }
        if (id == null || id == ChatId) {
            clearColdCall(context)
            clearMissedCalls(context, snapshot = snapshot)
        }
    }

    suspend fun deliver(
        owner: String, rooms: List<DirectRoom>, unread: Map<String, Int>, decisions: List<RinloNoticePreview>,
        decisionCount: Int, options: RinloNoticePreferences, authorization: WakeAuthorization,
        clearDecisions: Boolean, activeRoomId: String?, ownId: String, updates: List<ContactUpdate> = emptyList(),
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        if (DebugServices.blocked || !authorization.runIfCurrent {}) return@withContext false
        val receipts = NoticeReceipts.shared(context)
        val allowed = if (clearDecisions) options.copy(enabled = options.enabled - RinloNoticeKind.CONTACT) else options
        // One binder snapshot for messages, legacy counters and missed calls. Build the
        // projection off the UI thread. Re-check ownership on Main before any mutation.
        val snapshot = withContext(Dispatchers.IO) { manager.activeNotifications }
        val priorDecision = snapshot.firstOrNull { it.tag?.startsWith(Decision) == true &&
            it.notification.extras.getString(NoticeScope) == owner }?.notification?.extras?.getString(Fingerprint)
        val (entries, suppressed, projected, zeros) = withContext(Dispatchers.IO) {
            val selection = DecisionProjection(owner, ownId, decisions, decisionCount, updates, rooms, activeRoomId,
                allowed.systemAllowed && RinloNoticeKind.CONTACT in allowed.enabled, priorDecision)
            // A missing room or count is common during startup and is never proof of a read.
            val cleared = unread.mapNotNull { (room, count) ->
                if (count != 0) null
                else receipt(Prefix + RinloNoticeKind.CHAT.name + "." + noticeRoomKey(owner, room), null, 0)
            }
            MatrixDelivery(context.matrixEntries(owner, rooms, unread, selection, allowed, activeRoomId, updates, ownId),
                suppressedReceipts(owner, rooms, unread, options, activeRoomId, clearDecisions) + selection.withheld,
                selection, cleared)
        }
        val tags = entries.mapTo(mutableSetOf()) { it.tag }
        val active = snapshot.associateBy { it.tag }
        if (!authorization.runIfCurrent {
                val suppressedRooms = rooms.asSequence().filter { it.muted || it.clearedWithoutNewMessage }.map { it.id }.toSet()
                retireOtherOwners(owner, snapshot, activeRoomId, suppressedRooms)
                SubmittedMatrixNotices.retire(manager) {
                    it.owner == owner && it.tag.startsWith(Prefix) && it.tag !in tags &&
                        (!it.tag.startsWith(Decision) || projected.retire || clearDecisions || !options.systemAllowed ||
                            RinloNoticeKind.CONTACT !in options.enabled)
                }
                // Untagged counters belong to the old publisher. Do not cancel a
                // tagged conversation just because it shares the same numeric ID.
                for (item in snapshot) {
                    if (item.tag == null && (item.id == ChatId || item.id == ContactId) &&
                        item.notification.extras.getString(NoticeScope) == owner
                    ) manager.cancel(item.id)
                }
                receipts.record(suppressed, zeros)
                for ((tag, item) in active) {
                    if (tag == null || !tag.startsWith(Prefix) || tag in tags ||
                        item.notification.extras.getString(NoticeScope) != owner) continue
                    // A decision is an event, not an invitation snapshot. A subsequent
                    // unrelated wake must not erase it before the user visits Contacts.
                    if (tag.startsWith(Decision) && !projected.retire && !clearDecisions && options.systemAllowed &&
                        RinloNoticeKind.CONTACT in options.enabled &&
                        (item.notification.extras.getBoolean(NoticeCountOnly) ||
                            !AppearancePreferences(context).hideNoticePreviews())) continue
                    manager.cancel(tag, item.id)
                }
            }) return@withContext false
        for (entry in entries) {
            val before = active[entry.tag]?.notification?.takeIf { it.extras.getString(NoticeScope) == owner }
            val seen = receipts.seen(entry.marker) || entry.decisionMarkers.firstOrNull()?.let(receipts::seen) == true
            val markers = listOf(entry.marker) + entry.decisionMarkers
            val wasHidden = before?.extras?.getBoolean(NoticeCountOnly) == true
            val restricted = entry.restricted(context, owner, ownId)
            val digest = if (restricted || wasHidden && seen) entry.hiddenDigest else entry.visibleDigest
            if (before?.extras?.getString(Content) == digest || before == null && seen) {
                if (!authorization.runIfCurrent { receipts.record(markers) }) return@withContext false
                continue
            }
            val refresh = before != null && (seen || entry.event != null && before.extras.getString(Fingerprint) == entry.event ||
                before.number > entry.count || entry.count == before.number &&
                    (entry.preview == null || !before.extras.getBoolean(Resolved)))
            val channel = composeString(entry.kind.label)
            val delivered = NotificationPacing.deliver {
                authorization.runIfCurrent {
                    val access = context.cachedMemberFeatures(ownId)
                    val current = RinloSystemNotices(context).read().forMember(access)
                    if (current.systemAllowed && entry.kind in current.enabled && (!entry.call || access.canCall)) {
                        // Recheck after pacing. A privacy change never reveals details of the same old event.
                        post(owner, entry, channel, refresh,
                            restricted || wasHidden && seen || entry.restricted(context, owner, ownId))
                    } else manager.cancel(entry.tag, entry.id)
                    receipts.record(markers)
                }
            }
            if (!delivered) return@withContext false
        }
        true
    }

    private fun post(owner: String, entry: Entry, channelTitle: String, refresh: Boolean, hidden: Boolean) {
        val chat = entry.kind == RinloNoticeKind.CHAT
        val channel = if (chat) "rinlo.chat" else "rinlo.contact"
        manager.createNotificationChannel(NotificationChannel(channel, channelTitle, NotificationManager.IMPORTANCE_DEFAULT)
            .apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE })
        val open = PendingIntent.getActivity(context, entry.id, noticeIntent(context, entry.kind, owner, entry.target),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun base() = Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_rinlo_notice)
            .setContentIntent(open).setNumber(entry.count).setAutoCancel(true)
            .setCategory(if (chat) Notification.CATEGORY_MESSAGE else Notification.CATEGORY_SOCIAL)
        val publicVersion = base().setContentTitle(channelTitle).setContentText(entry.summary)
            .setVisibility(Notification.VISIBILITY_PUBLIC).build()
        // The normal title can include a group name. Keep the count-only policy on both
        // collapsed and expanded surfaces without changing receipt or navigation identities.
        val preview = if (hidden) null else entry.preview
        val notification = base().setContentTitle(if (hidden) channelTitle else entry.title)
            .setContentText(preview ?: entry.summary)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(publicVersion)
            .setOnlyAlertOnce(refresh).setSubText(entry.summary.takeUnless { hidden })
            .addExtras(Bundle().apply {
                putString(NoticeScope, owner)
                putString(Fingerprint, entry.event)
                putString(Content, if (hidden) entry.hiddenDigest else entry.visibleDigest)
                putBoolean(NoticeCountOnly, hidden)
                putBoolean(Resolved, entry.event != null && preview != null)
            })
        if (preview != null) notification.setStyle(Notification.BigTextStyle().bigText(preview))
        try {
            if (!DebugServices.blocked) SubmittedMatrixNotices.post(manager, owner, entry.tag, entry.id, notification.build())
        } catch (_: SecurityException) {
            manager.cancel(entry.tag, entry.id)
        }
    }
}
