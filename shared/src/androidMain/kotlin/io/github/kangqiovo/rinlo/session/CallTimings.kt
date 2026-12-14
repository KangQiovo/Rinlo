package io.github.kangqiovo.rinlo.session

import androidx.sqlite.SQLiteConnection
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.core.model.events.m.call.CallEventContent
import io.github.kangqiovo.rinlo.chat.DirectCallState
import io.github.kangqiovo.rinlo.chat.DirectCallSummary
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class MediaTime(val seconds: Long, val interrupted: Boolean)

/** Null data means the encrypted side store was unreadable. Never silently expose old rows. */
internal class LocalHistoryLimits(private val data: Map<String, Long>? = emptyMap()) {
    operator fun get(room: String): Long? = if (data == null) Long.MAX_VALUE else data[room]
    fun allows(room: String, timestamp: Long) = this[room]?.let { timestamp > it } ?: true

    fun changed(room: String, through: Long?): LocalHistoryLimits? {
        if (data == null || room.isBlank()) return null
        if (through == null) return if (room in data) LocalHistoryLimits(data - room) else null
        if (through <= (data[room] ?: 0L) || through == Long.MAX_VALUE) return null
        return LocalHistoryLimits(data + (room to through))
    }
}

/** Matrix owns the timeline. This per-device encrypted store holds only local metadata. */
internal class CallTimings(private val file: File, key: ByteArray, scope: CoroutineScope) {
    val revision = MutableStateFlow(0L)
    private var keyMaterial: ByteArray? = key.copyOf()
    // Constructed on the session IO thread, before starting any room/notice subscriptions.
    private val limits = MutableStateFlow(readHistoryLimits())
    val historyLimits = limits.asStateFlow()
    private val recent = linkedMapOf<Triple<String, String, String>, MediaTime>()
    private class Pending(val room: String, val peer: String, val id: String, val value: MediaTime)

    // Only one measurement per connected call, never raw signalling events. Serial delivery
    // also lets a graceful account switch drain the last hang-up before the key is erased.
    private val pending = Channel<Pending>(Channel.UNLIMITED)
    private val writer = scope.launch {
        for (entry in pending) persist(entry)
    }

    private fun database(action: (SQLiteConnection) -> Unit): Boolean {
        val secret = keyMaterial ?: return false
        return try {
            if (file.canonicalFile != file.absoluteFile) return false
            sessionEncryptedDriver(secret).open(file.absolutePath).use { db ->
                db.prepare("CREATE TABLE IF NOT EXISTS timings(room TEXT,peer TEXT,id TEXT,seconds INTEGER,abnormal INTEGER,PRIMARY KEY(room,peer,id))")
                    .use { it.step() }
                action(db)
            }
            true
        } catch (_: Exception) {
            // A local storage error must never break chat or cause a plaintext fallback.
            false
        }
    }

    private fun SQLiteConnection.ensureHistoryTable() {
        prepare("CREATE TABLE IF NOT EXISTS local_history(room TEXT PRIMARY KEY NOT NULL, through_ms INTEGER NOT NULL)")
            .use { it.step() }
    }

    /** Share the same encrypted account store and close barrier with contact-event receipts. */
    @Synchronized
    internal fun contactDatabase(action: (SQLiteConnection) -> Unit): Boolean = database(action)

    private fun readHistoryLimits(): LocalHistoryLimits {
        if (!file.exists()) return LocalHistoryLimits()
        val rows = mutableMapOf<String, Long>()
        val loaded = database { db ->
            db.ensureHistoryTable()
            db.prepare("SELECT room,through_ms FROM local_history").use { stmt ->
                while (stmt.step()) {
                    val time = stmt.getLong(1)
                    check(time > 0)
                    rows[stmt.getText(0)] = time
                }
            }
        }
        return LocalHistoryLimits(rows.takeIf { loaded })
    }

    @Synchronized
    fun changeHistory(room: String, through: Long?, current: () -> Boolean): Boolean {
        val next = limits.value.changed(room, through) ?: return false
        if (!current()) return false
        val committed = database { db ->
            db.ensureHistoryTable()
            val sql = if (through == null) "DELETE FROM local_history WHERE room=?"
                else "INSERT OR REPLACE INTO local_history(room,through_ms) VALUES(?,?)"
            db.prepare(sql).use {
                it.bindText(1, room)
                if (through != null) it.bindLong(2, through)
                check(current())
                it.step()
            }
        }
        if (committed) limits.value = next
        return committed
    }

    fun record(room: String, peer: String, id: String, seconds: Long, interrupted: Boolean) {
        if (seconds < 0 || id.length !in 1..255 || room.isBlank() || peer.isBlank()) return
        pending.trySend(Pending(room, peer, id, MediaTime(seconds, interrupted)))
    }

    @Synchronized
    private fun persist(entry: Pending) {
        if (keyMaterial == null) return
        recent[Triple(entry.room, entry.peer, entry.id)] = entry.value
        if (recent.size > 128) recent.remove(recent.keys.first())
        database { db ->
            db.prepare("INSERT OR REPLACE INTO timings VALUES(?,?,?,?,?)").use {
                it.bindText(1, entry.room)
                it.bindText(2, entry.peer)
                it.bindText(3, entry.id)
                it.bindLong(4, entry.value.seconds)
                it.bindLong(5, if (entry.value.interrupted) 1L else 0L)
                it.step()
            }
        }
        revision.value++
    }

    suspend fun read(room: String, peer: String, ids: Set<String>): Map<String, MediaTime> = withContext(Dispatchers.IO) {
        synchronized(this@CallTimings) {
            val result = mutableMapOf<String, MediaTime>()
            val missing = ids.filter { id ->
                recent[Triple(room, peer, id)]?.let { result[id] = it } == null
            }
            if (missing.isNotEmpty() && file.isFile) database { db ->
                db.prepare("SELECT seconds,abnormal FROM timings WHERE room=? AND peer=? AND id=?").use { stmt ->
                    for (id in missing) {
                        stmt.bindText(1, room)
                        stmt.bindText(2, peer)
                        stmt.bindText(3, id)
                        if (stmt.step()) result[id] = MediaTime(stmt.getLong(0), stmt.getLong(1) == 1L)
                        stmt.reset()
                    }
                }
            }
            result
        }
    }

    suspend fun close() = withContext(NonCancellable) {
        pending.close()
        writer.join()
        pending.cancel()
        synchronized(this@CallTimings) {
            keyMaterial?.fill(0)
            keyMaterial = null
            recent.clear()
        }
    }
}

internal class CallTrace(
    val video: Boolean, val own: Boolean, val start: Long, val lifetime: Long, val invite: String,
    private var callerParty: String? = null,
) {
    private var answered: Long? = null
    private var answeringParty: String? = null
    private var selectedParty: String? = null
    private var mediaStart: Long? = null
    private var terminal: DirectCallState? = null
    private var end: Long? = null

    fun accept(type: String, senderIsCaller: Boolean, time: Long, party: String? = null, selected: String? = null) {
        if (terminal != null || time < start) return
        if (senderIsCaller && callerParty != null && callerParty != party) return
        when (type) {
            "answer" -> if (!senderIsCaller && answered == null && time - start <= lifetime) {
                answered = time
                answeringParty = party
            }
            "select" -> if (senderIsCaller && selectedParty == null && !selected.isNullOrBlank()) {
                selectedParty = selected
            }
            "media_start" -> {
                val answer = answered ?: return
                if (senderIsCaller && !callerParty.isNullOrBlank() && mediaStart == null && time >= answer) {
                    mediaStart = time
                }
            }
            "media_move" -> {
                val answer = answered ?: return
                if (time < (mediaStart ?: answer) || selected.isNullOrBlank() || party.isNullOrBlank()) return
                if (senderIsCaller && party == callerParty) callerParty = selected
                else if (!senderIsCaller && party == (selectedParty ?: answeringParty)) selectedParty = selected
            }
            "reject" -> if (!senderIsCaller && answered == null) terminal = DirectCallState.DECLINED
            "busy" -> if (!senderIsCaller && answered == null) terminal = DirectCallState.BUSY
            "hangup" -> {
                val recipient = selectedParty ?: answeringParty
                if (!senderIsCaller && recipient != null && party != recipient) return
                if (time < (mediaStart ?: answered ?: start)) return
                end = time
                terminal = when {
                    answered != null -> DirectCallState.COMPLETED
                    !senderIsCaller -> DirectCallState.DECLINED
                    time - start >= lifetime - 1000 -> DirectCallState.MISSED
                    own -> DirectCallState.CANCELLED
                    else -> DirectCallState.MISSED
                }
            }
        }
    }

    fun summary(measured: MediaTime?, now: Long): DirectCallSummary {
        val state = when {
            measured != null -> if (measured.interrupted) DirectCallState.INTERRUPTED else DirectCallState.COMPLETED
            terminal != null -> checkNotNull(terminal)
            answered != null -> DirectCallState.ANSWERED
            now >= start + lifetime -> DirectCallState.MISSED
            else -> DirectCallState.RINGING
        }
        // Prefer the same two server timestamps on every device, including a newly restored one.
        // On legacy calls the media measurement still beats an estimate that includes ICE setup.
        val finished = end
        val connected = mediaStart
        val answer = answered
        val seconds = when {
            finished != null && connected != null -> (finished - connected) / 1000L
            measured != null -> measured.seconds
            finished != null && answer != null -> (finished - answer) / 1000L
            else -> null
        }
        return DirectCallSummary(video, state, seconds, (start + lifetime).takeIf { state == DirectCallState.RINGING })
    }
}

/** Input is already checked for Megolm, room membership, sender, redaction and the current peer. */
internal suspend fun callHistory(
    room: String, peer: String, me: String, events: List<TimelineEvent>, timings: CallTimings?,
): Map<String, DirectMessage> {
    val calls = mutableMapOf<String, CallTrace>()
    val now = System.currentTimeMillis()
    for (item in events) {
        val content = item.content?.getOrNull() as? CallEventContent ?: continue
        if (content.version != "1" || content.relatesTo != null || content.callId.length !in 1..255) continue
        val own = item.event.sender.full == me
        val time = item.event.originTimestamp
        if (time !in 1L..(Long.MAX_VALUE - RinloInviteLifetimeMillis)) continue
        if (content is CallEventContent.Invite) {
            if (content.invitee != null && content.invitee != (if (own) peer else me) || content.lifetime <= 0) continue
            calls.putIfAbsent(content.callId, CallTrace(content.offer.sdp.isVideoCallInvite(),
                own, time, minOf(content.lifetime, RinloInviteLifetimeMillis), item.event.id.full, content.partyId))
        } else {
            val trace = calls[content.callId] ?: continue
            val type = when (content) {
                is CallEventContent.Answer -> "answer"
                is CallEventContent.SelectAnswer -> "select"
                is CallEventContent.SdpStreamMetadataChanged -> when {
                    content.isRinloMediaStart() -> "media_start"
                    content.movedTo() != null -> "media_move"
                    else -> continue
                }
                is CallEventContent.Reject -> "reject"
                is CallEventContent.Hangup -> if (content.reason == CallEventContent.Hangup.Reason.USER_BUSY) "busy" else "hangup"
                else -> continue
            }
            trace.accept(type, own == trace.own, time, content.partyId,
                (content as? CallEventContent.SelectAnswer)?.selectedPartyId ?: content.movedTo())
        }
    }
    if (calls.isEmpty()) return emptyMap()
    val measured = timings?.read(room, peer, calls.keys).orEmpty()
    return calls.entries.associate { (id, trace) ->
        trace.invite to DirectMessage(id = "call:" + trace.invite, own = trace.own, text = "", timestamp = trace.start,
            status = DirectMessageStatus.SENT, eventId = trace.invite, senderId = if (trace.own) me else peer,
            call = trace.summary(measured[id], now))
    }
}
