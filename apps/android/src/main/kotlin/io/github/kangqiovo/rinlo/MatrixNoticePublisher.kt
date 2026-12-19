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
private const val Request = Prefix + "CONTACT."
private const val Overflow = Prefix + "other."
private const val Decision = Prefix + "decision."
private const val Changes = Prefix + "changes."
private const val Fingerprint = Prefix + "event"
private const val Content = Prefix + "content"
private const val Resolved = Prefix + "resolved"
private const val ChatId = 500
private const val ContactId = 505

/** Keep the Android tray bounded; all remaining unread counts are represented by a tappable summary. */
private const val MaxIndividualRooms = 12

/** Also retire an existing preview when the user restricts a conversation.
 * Reading and muting are independent, so leave the delivery receipt and unread count intact. */
internal suspend fun dismissChatPreview(context: Context, namespace: String, target: String) =
    withContext(Dispatchers.IO) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return@withContext
        val tag = Prefix + RinloNoticeKind.CHAT.name + "." + target
        // Only the first snapshot belongs to this dismissal. Do not blindly clear
        // the same conversation later: a newer chat or call may already be there.
        synchronized(SubmittedNotices) {
            SubmittedNotices.retire(manager) {
                it.owner == namespace && !it.hidden && (it.tag == tag || it.tag == missedTag(target))
            }
            for (item in manager.activeNotifications) {
                val chat = item.id == ChatId && (item.tag == null || item.tag == tag)
                if (!chat && !item.isMissedCallFor(target)) continue
                if (item.notification.extras.getString(NoticeScope) != namespace ||
                    item.notification.extras.getBoolean(NoticeCountOnly)) continue
                manager.cancel(item.tag, item.id)
            }
        }
    }

private val DirectRoom.missingPreviewAfterClear: Boolean
    get() = localHistoryCleared && preview == null

private val DirectRoom.clearedWithoutNewMessage: Boolean
    get() = missingPreviewAfterClear && !previewPending

/** Store no rendered text or content hashes. An unresolved wake has only an unread-count
 * digest. When its real event ID becomes available, replace the provisional identity silently. */
private data class Receipt(val key: String, val event: String?, val total: String, val foldedIn: String? = null) {
    fun matches(other: Receipt?): Boolean = other != null && key == other.key &&
        if (event != null && other.event != null) event == other.event else total == other.total
}

private fun receipt(tag: String, event: String?, count: Int) =
    Receipt(noticeFingerprint(Prefix, tag), event, noticeFingerprint(tag, count.toString()))

private fun eventReceipt(tag: String, event: String) = receipt("$tag.$event", event, 1)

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
    private fun marker(id: String) = eventReceipt(tag, event(id))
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
            if (cells.size !in 3..4 || cells[0].length != 43 || cells[2].length != 43 ||
                (cells.size == 4 && cells[3].length != 43) ||
                (cells[1].isNotEmpty() && cells[1].length != 43)) continue
            records[cells[0]] = Receipt(cells[0], cells[1].ifEmpty { null }, cells[2], cells.getOrNull(3))
        }
    }

    fun seen(item: Receipt) = item.matches(records[item.key])
    fun snapshot() = records.toMap()

    fun record(items: Collection<Receipt>, zeros: List<Receipt> = emptyList()) {
        var changed = false
        // An explicit zero ends the count-only fallback for this room. Retain an
        // established event ID so a stale SDK preview cannot resurrect it. Do not
        // allocate receipts for rooms which have never produced a notification.
        for (zero in zeros) {
            val previous = records[zero.key] ?: continue
            if (previous.total == zero.total) continue
            if (previous.event == null) records.remove(zero.key)
            else records[zero.key] = previous.copy(total = zero.total, foldedIn = null)
            changed = true
        }
        for (item in items) {
            val previous = records[item.key]
            val next = if (item.event == null && item.matches(previous)) item.copy(event = previous?.event) else item
            if (previous == next) continue
            records.remove(item.key)
            records[item.key] = next
            if (records.size > ReceiptLimit) records.remove(records.keys.first())
            changed = true
        }
        if (changed) {
            val rows = records.values.joinToString("\n") {
                "${it.key}.${it.event.orEmpty()}.${it.total}" + (it.foldedIn?.let { digest -> ".$digest" } ?: "")
            }
            store.edit().putString("v1", rows).apply()
        }
    }

    companion object {
        const val ReceiptLimit = 256
        private var instance: NoticeReceipts? = null
        fun shared(context: Context) = instance ?: NoticeReceipts(context.applicationContext).also { instance = it }
    }
}

private fun DirectRoom.noticeEvent(target: String): String? {
    if (membership == DirectMembership.INVITED) return noticeFingerprint(target, id)
    return preview?.takeIf { !it.own && it.call == null }?.eventId?.takeIf(String::isNotBlank)
        ?.let { noticeFingerprint(target, it) }
}

private fun ContactUpdate.isInboxChange(ownId: String) =
    unread && !silent && actorId != ownId &&
        kind != ContactUpdateKind.FRIEND_ACCEPTED && kind != ContactUpdateKind.FRIEND_DECLINED

private val ContactUpdate.isGroupChange get() = kind.name.startsWith("GROUP_")

private fun suppressedReceipts(
    owner: String, rooms: List<DirectRoom>, unread: Map<String, Int>, options: RinloNoticePreferences,
    activeRoomId: String?, viewingContacts: Boolean, updates: List<ContactUpdate>, ownId: String,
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
    // Journal rows outlive a room or a visit to the inbox. Remember suppressed
    // events separately in the same two namespaces used by the visible summaries.
    val disabled = viewingContacts || !options.systemAllowed || RinloNoticeKind.CONTACT !in options.enabled
    val muted = rooms.filter { it.muted }.mapTo(mutableSetOf()) { it.id }
    for (row in updates) {
        if (!row.isInboxChange(ownId) ||
            !disabled && row.roomId != activeRoomId && row.roomId !in muted) continue
        val key = noticeRoomKey(owner, "events-${row.isGroupChange}")
        add(eventReceipt(Changes + key, noticeFingerprint(key, row.id)))
    }
}

private class Entry(
    val kind: RinloNoticeKind, val tag: String, val target: String?, val count: Int,
    val title: String, val summary: String, val preview: String?, val event: String?,
    val roomId: String? = null, val eventMarkers: List<Receipt> = emptyList(),
    val call: Boolean = false,
    val quietMove: Boolean = false,
    val folded: List<Receipt> = emptyList(),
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
    val knownRooms: Set<String>,
    val deferred: Set<String>,
)

private suspend fun Context.matrixEntries(
    owner: String, rooms: List<DirectRoom>, unread: Map<String, Int>, decisions: DecisionProjection,
    options: RinloNoticePreferences, activeRoomId: String?,
    updates: List<ContactUpdate>, ownId: String,
    prior: Map<String, Receipt>, tray: Map<String?, StatusBarNotification>,
    chatsReady: Boolean, deferred: MutableSet<String>,
): List<Entry> = buildList {
    if (!options.systemAllowed) return@buildList
    val callsAllowed = cachedMemberFeatures(ownId).canCall
    val visible = rooms.filter {
        !it.isSelf && !it.muted && it.id != activeRoomId && !it.missingPreviewAfterClear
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
        val key = noticeRoomKey(owner, "other-" + kind.name)
        val summaryTag = Overflow + key
        val previousSummary = tray[summaryTag]?.notification?.extras?.getString(Fingerprint)
        // Changing the live digest on a partial projection would make the missing
        // members indistinguishable from notifications dismissed by the user.
        val deferOverflow = previousSummary != null && (!chatsReady || chat && deferred.any { tag ->
            prior[noticeFingerprint(Prefix, tag)]?.foldedIn == previousSummary
        })
        fun fromSummary(marker: Receipt): Boolean {
            val old = prior[marker.key] ?: return false
            return previousSummary != null && old.foldedIn == previousSummary && marker.matches(old)
        }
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
            val tag = Prefix + kind.name + "." + target
            val event = room.noticeEvent(target)
            val promoted = tag !in tray && previousSummary != null && fromSummary(receipt(tag, event, count(room)))
            if (promoted && deferOverflow) continue
            add(Entry(kind, tag, target, count(room),
                groupName?.let { "$title ｜ $it" } ?: title, summary, preview?.text, event, room.id,
                call = chat && room.preview?.call != null, quietMove = promoted))
        }
        if (deferOverflow) {
            deferred.add(summaryTag)
            // Keep still-eligible individual rows that temporarily fell out of
            // the first page. A read, mute, open or logout still retires them.
            for (i in MaxIndividualRooms until entries.size) {
                val tag = Prefix + kind.name + "." + noticeRoomKey(owner, entries[i].id)
                if (tag in tray) deferred.add(tag)
            }
            continue
        }
        if (entries.size > MaxIndividualRooms) {
            // A missing individual row can mean either user dismissal or a move to
            // the summary. Only the live, matching summary proves the latter.
            var total = 0L
            var fresh = false
            val members = entries.drop(MaxIndividualRooms).mapNotNull { room ->
                val target = noticeRoomKey(owner, room.id)
                val tag = Prefix + kind.name + "." + target
                val marker = receipt(tag, room.noticeEvent(target), count(room))
                val seen = marker.matches(prior[marker.key])
                if (seen && tag !in tray && !fromSummary(marker)) return@mapNotNull null
                if (!seen) fresh = true
                total += count(room)
                marker
            }
            if (members.isEmpty()) continue
            val n = total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val digest = noticeFingerprint(key, members.joinToString("|") { it.key + (it.event ?: it.total) })
            // Count the entire tail. Reserve receipt space for visible rows and other channels.
            val folded = members.take(NoticeReceipts.ReceiptLimit / 2).map { it.copy(foldedIn = digest) }
            add(Entry(kind, summaryTag, null, n, composeString(kind.label), composeString(kind.countLabel, n),
                null, digest, quietMove = !fresh, folded = folded))
        }
    }
    if (RinloNoticeKind.CONTACT in options.enabled && updates.isNotEmpty()) {
        // Friend decisions already have their own publisher. Summarise each other inbox separately.
        val muted = rooms.filter { it.muted }.mapTo(mutableSetOf()) { it.id }
        val batches = updates.filter {
            it.isInboxChange(ownId) && it.roomId !in muted && it.roomId != activeRoomId
        }.groupBy { it.isGroupChange }
        for ((group, events) in batches) {
            val event = events.maxBy { it.timestamp }
            val key = noticeRoomKey(owner, "events-$group")
            val target = noticeRoomKey(owner, event.id)
            val title = getString(if (group) R.string.push_group_change else R.string.push_contact_change)
            val groupLabel = event.groupName?.let { noticeName(it, "", event.roomId) }?.takeIf { it.isNotBlank() }
            val preview = listOfNotNull(groupLabel, contactUpdateNotice(event, ownId)).joinToString(" | ")
            // A later change replaces the summary receipt. Reading that change must not
            // bring back an earlier dismissed alert still unread in the same inbox.
            val fingerprint = noticeFingerprint(key, event.id)
            val markers = listOf(eventReceipt(Changes + key, fingerprint))
            add(Entry(RinloNoticeKind.CONTACT, Changes + key, target, events.size, title,
                composeString(RinloNoticeKind.CONTACT.countLabel, events.size), preview,
                fingerprint, event.roomId.takeIf { it.isNotBlank() }, markers))
        }
    }
    if (RinloNoticeKind.CONTACT in options.enabled && decisions.visible.isNotEmpty() && decisions.count > 0) {
        val kind = RinloNoticeKind.CONTACT
        val first = decisions.visible.first()
        // The SDK's decision can arrive before the journal row. Route by the preview's
        // event ID and resolve it against the current account's unread journal on tap.
        add(Entry(kind, decisions.tag, noticeRoomKey(owner, first.id), decisions.count, getString(R.string.push_decision),
            composeString(kind.countLabel, decisions.count), first.text, decisions.event(first.id),
            decisions.roomId, decisions.markers))
    }
}

/** One account-scoped notification per conversation. FCM carries no routing or preview data.
 * The same reconciliation runs after a cold SDK sync and while the UI owns that SDK. */
internal class MatrixNoticePublisher(
    private val context: Context,
    private val manager: NotificationManager,
    private val readTray: () -> Array<out StatusBarNotification> = { manager.activeNotifications },
) {

    fun retireOtherOwners(
        owner: String, snapshot: Array<out StatusBarNotification>, activeRoomId: String? = null,
        suppressedRooms: Set<String> = emptySet(),
    ) {
        SubmittedNotices.retire(manager) { (it.tag != null || it.id in 500..507) && it.owner != owner }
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
        SubmittedNotices.retire(manager) {
            it.tag != null && (id == null || it.id == id || id == ChatId && it.id == MissedCallId)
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
        chatsReady: Boolean = true,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        if (DebugServices.blocked || !authorization.runIfCurrent {}) return@withContext false
        val receipts = NoticeReceipts.shared(context)
        val allowed = if (clearDecisions) options.copy(enabled = options.enabled - RinloNoticeKind.CONTACT) else options
        // One binder snapshot for messages, legacy counters and missed calls. Build the
        // projection off the UI thread. Re-check ownership on Main before any mutation.
        val snapshot = withContext(Dispatchers.IO) { readTray() }
        val prior = receipts.snapshot()
        val active = snapshot.filter { it.notification.extras.getString(NoticeScope) == owner }.associateBy { it.tag }
        val priorDecision = snapshot.firstOrNull { it.tag?.startsWith(Decision) == true &&
            it.notification.extras.getString(NoticeScope) == owner }?.notification?.extras?.getString(Fingerprint)
        val (entries, suppressed, projected, zeros, knownRooms, deferred) = withContext(Dispatchers.IO) {
            val selection = DecisionProjection(owner, ownId, decisions, decisionCount, updates, rooms, activeRoomId,
                allowed.systemAllowed && RinloNoticeKind.CONTACT in allowed.enabled, priorDecision)
            // A missing room or count is common during startup and is never proof of a read.
            val cleared = unread.mapNotNull { (room, count) ->
                if (count != 0) null
                else receipt(Prefix + RinloNoticeKind.CHAT.name + "." + noticeRoomKey(owner, room), null, 0)
            }
            // An initial foreground projection can know about individual rooms before it
            // knows the whole directory. A zero, mute, clear or open is already conclusive.
            fun chatTag(id: String) = Prefix + RinloNoticeKind.CHAT.name + "." + noticeRoomKey(owner, id)
            // A prior cutoff persists after new messages arrive. Until their local lookup
            // finishes, neither replace the cold notification with a count nor retire it.
            val waiting = rooms.asSequence().filter {
                it.previewPending && it.missingPreviewAfterClear && it.membership == DirectMembership.JOINED &&
                    !it.isSelf && !it.muted && it.id != activeRoomId && (unread[it.id] ?: 0) > 0
            }.map { chatTag(it.id) }.toMutableSet()
            val known: Set<String> = if (chatsReady) emptySet() else buildSet {
                activeRoomId?.let {
                    add(chatTag(it))
                    add(Request + noticeRoomKey(owner, it))
                }
                unread.keys.forEach { add(chatTag(it)) }
                for (room in rooms) {
                    if (room.muted || room.clearedWithoutNewMessage || room.membership != DirectMembership.JOINED)
                        add(chatTag(room.id))
                    if (room.muted || room.membership != DirectMembership.INVITED)
                        add(Request + noticeRoomKey(owner, room.id))
                }
            }
            MatrixDelivery(context.matrixEntries(owner, rooms, unread, selection, allowed, activeRoomId, updates, ownId,
                prior, active, chatsReady, waiting),
                suppressedReceipts(owner, rooms, unread, options, activeRoomId, clearDecisions, updates, ownId) +
                    selection.withheld,
                selection, cleared, known, waiting)
        }
        val tags = entries.mapTo(mutableSetOf()) { it.tag }
        // Keep the source of a move until the replacement has been submitted. A new
        // foreground projection can cancel a paced delivery at any suspension point.
        val foldedKeys = entries.flatMap { it.folded }.mapTo(mutableSetOf()) { it.key }
        val promoting = entries.filter { it.quietMove && it.roomId != null }.mapTo(mutableSetOf()) { it.id }
        val moving = active.values.filter { item ->
            val tag = item.tag
            tag != null && tag !in tags && tag.startsWith(Prefix) &&
                (item.id in promoting && tag.startsWith(Overflow) ||
                    foldedKeys.isNotEmpty() && noticeFingerprint(Prefix, tag) in foldedKeys)
        }.associate { it.tag to it.id }
        if (!authorization.runIfCurrent {
                val suppressedRooms = rooms.asSequence().filter { it.muted || it.clearedWithoutNewMessage }.map { it.id }.toSet()
                retireOtherOwners(owner, snapshot, activeRoomId, suppressedRooms)
                // A cold relationship event can reach the tray before the next owner
                // loads its journal. An empty observation cannot confirm a read. Once
                // cancelled, the receipt would otherwise suppress that event forever.
                val keepContacts = allowed.systemAllowed && RinloNoticeKind.CONTACT in allowed.enabled
                val keepChanges = updates.isEmpty() && activeRoomId == null && suppressedRooms.isEmpty()
                val hidden = AppearancePreferences(context).hideNoticePreviews()
                val keepChats = allowed.systemAllowed && RinloNoticeKind.CHAT in allowed.enabled
                fun keepEvent(tag: String, id: Int, countOnly: Boolean): Boolean {
                    if (!countOnly && hidden) return false
                    if (tag in moving) return true
                    if (id == ChatId) return keepChats && (tag in deferred || !chatsReady && tag !in knownRooms)
                    val request = tag.startsWith(Request) || id == ContactId && tag.startsWith(Overflow)
                    return keepContacts && (tag in deferred || request && !chatsReady && tag !in knownRooms ||
                        tag.startsWith(Decision) && !projected.retire ||
                        tag.startsWith(Changes) && keepChanges)
                }
                SubmittedNotices.retire(manager) {
                    it.owner == owner && it.tag != null && it.tag.startsWith(Prefix) && it.tag !in tags &&
                        !keepEvent(it.tag, it.id, it.hidden)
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
                    if (keepEvent(tag, item.id, item.notification.extras.getBoolean(NoticeCountOnly))) continue
                    manager.cancel(tag, item.id)
                }
            }) return@withContext false
        // A count and its preview arrive independently. If the second projection
        // beats the first binder post, an absent row is not yet proof of dismissal.
        // Deliver new alerts first. Share a bounded second look across all late rows.
        val pending = entries.mapNotNull { entry ->
            if (entry.id != ChatId || entry.roomId == null || entry.quietMove ||
                entry.tag in active || !receipts.seen(entry.marker)) return@mapNotNull null
            SubmittedNotices.recent(owner, entry.tag, entry.id)?.let { entry.tag to it }
        }.toMap()
        var settled: Map<String?, StatusBarNotification>? = null
        for (entry in if (pending.isEmpty()) entries else entries.sortedBy { it.tag in pending }) {
            val waiting = pending[entry.tag]
            if (waiting != null && settled == null) {
                for (wait in listOf(120L, 220L)) {
                    delay(wait)
                    if (!authorization.runIfCurrent {}) return@withContext false
                    val rows = withContext(Dispatchers.IO) { readTray() }
                    if (!authorization.runIfCurrent {}) return@withContext false
                    settled = rows.filter { it.id == ChatId && it.notification.extras.getString(NoticeScope) == owner }
                        .associateBy { it.tag }
                    if (settled.keys.containsAll(pending.keys)) break
                }
            }
            if (waiting != null && !SubmittedNotices.current(waiting)) continue
            val before = (active[entry.tag] ?: settled?.get(entry.tag))?.notification
            val seen = receipts.seen(entry.marker) || entry.eventMarkers.firstOrNull()?.let(receipts::seen) == true
            if (waiting != null && !seen) continue
            val markers = entry.folded + entry.marker + entry.eventMarkers
            // The newer alert may still be in the shade when it is marked read
            // elsewhere. Retire it instead of replacing it with a handled event.
            if (seen && entry.tag.startsWith(Changes) && before != null &&
                before.extras.getString(Fingerprint) != entry.event) {
                if (!authorization.runIfCurrent {
                        SubmittedNotices.retire(manager) { it.owner == owner && it.tag == entry.tag && it.id == entry.id }
                        manager.cancel(entry.tag, entry.id)
                    }) return@withContext false
                continue
            }
            val wasHidden = before?.extras?.getBoolean(NoticeCountOnly) == true
            val restricted = entry.quietMove || entry.folded.isNotEmpty() || entry.restricted(context, owner, ownId)
            val digest = if (restricted || wasHidden && seen) entry.hiddenDigest else entry.visibleDigest
            if (before?.extras?.getString(Content) == digest || before == null && seen && !entry.quietMove) {
                if (!authorization.runIfCurrent { receipts.record(markers) }) return@withContext false
                continue
            }
            val refresh = entry.quietMove || before != null && (seen || entry.event != null && before.extras.getString(Fingerprint) == entry.event ||
                before.number > entry.count || entry.count == before.number &&
                    entry.folded.isEmpty() && (entry.preview == null || !before.extras.getBoolean(Resolved)))
            // A swipe can race either the initial tray snapshot or the late-row retry.
            // Only a refresh of a known conversation event needs the existing row.
            // A new event at the same count or an unfolding summary must still post.
            val needsExistingRow = before != null && seen && entry.id == ChatId && entry.roomId != null
            val channel = composeString(entry.kind.label)
            val delivered = NotificationPacing.deliver dispatch@{
                if (needsExistingRow) {
                    val stillVisible = withContext(Dispatchers.IO) {
                        readTray().any { it.tag == entry.tag && it.id == entry.id &&
                            it.notification.extras.getString(NoticeScope) == owner }
                    }
                    // A newer event can take the same slot while this refresh waits.
                    if (!receipts.seen(entry.marker)) return@dispatch authorization.runIfCurrent {}
                    if (!stillVisible) return@dispatch authorization.runIfCurrent {
                        // Resolve the count-only receipt without reviving the dismissed row.
                        if (waiting == null || SubmittedNotices.current(waiting)) receipts.record(markers)
                    }
                }
                var posted = false
                authorization.runIfCurrent {
                    if (waiting != null && !SubmittedNotices.current(waiting)) return@runIfCurrent
                    val access = context.cachedMemberFeatures(ownId)
                    val current = RinloSystemNotices(context).read().forMember(access)
                    if (current.systemAllowed && entry.kind in current.enabled && (!entry.call || access.canCall)) {
                        // Recheck after pacing. A privacy change never reveals details of the same old event.
                        posted = post(owner, entry, channel, refresh,
                            restricted || wasHidden && seen || entry.restricted(context, owner, ownId))
                    } else manager.cancel(entry.tag, entry.id)
                    if (posted) receipts.record(markers)
                } && posted
            }
            if (!delivered) return@withContext false
        }
        moving.isEmpty() || authorization.runIfCurrent {
            SubmittedNotices.retire(manager) { it.owner == owner && it.tag in moving }
            moving.forEach { (tag, id) -> manager.cancel(tag, id) }
        }
    }

    private fun post(owner: String, entry: Entry, channelTitle: String, refresh: Boolean, hidden: Boolean): Boolean {
        val chat = entry.kind == RinloNoticeKind.CHAT
        val channel = if (chat) "rinlo.chat" else "rinlo.contact"
        manager.createNotificationChannel(NotificationChannel(channel, channelTitle, NotificationManager.IMPORTANCE_DEFAULT)
            .apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE })
        val open = PendingIntent.getActivity(context, entry.id, noticeIntent(context, entry.kind, owner, entry.target),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun base() = Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_rinlo_notice)
            // An Android-generated bundle can show this preview but launch MAIN on tap.
            // Keep the room's opaque route independent of other channels and other rooms.
            .setGroup(entry.tag)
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
                if (entry.call) putBoolean(NoticeCallSummary, true)
                putBoolean(Resolved, entry.event != null && preview != null)
            })
        if (preview != null) notification.setStyle(Notification.BigTextStyle().bigText(preview))
        // ONLY_ALERT_ONCE does not silence the first post under a different tag.
        if (entry.quietMove) notification.setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        if (DebugServices.blocked) return false
        return try {
            SubmittedNotices.post(manager, entry.tag, entry.id, notification.build())
            true
        } catch (_: SecurityException) {
            manager.cancel(entry.tag, entry.id)
            false
        }
    }
}
