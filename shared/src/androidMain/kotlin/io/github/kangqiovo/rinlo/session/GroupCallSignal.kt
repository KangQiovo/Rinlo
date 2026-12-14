package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.UserId
import io.github.kangqiovo.rinlo.chat.GroupCallInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

const val GroupAloneSeconds = 5 * 60
const val GroupInviteLifetimeMillis = GroupAloneSeconds * 1_000L
internal const val GroupSignalMaxBytes = 40_000

/** A new join (even on the same device) gets a fresh tag. An old answer must never attach to it. */
data class GroupSeat(val user: String, val device: String, val tag: String) {
    override fun toString() = "GroupSeat(redacted)"
}

enum class GroupSignalKind { PROBE, STATE, JOIN, LEAVE, INVITE, ALIVE, END, OFFER, ANSWER, ICE, REPAIR, PREPARE, READY, HANDOFF }

/**
 * An application payload inside a Trixnity encrypted to-device event. Sender/recipient identities
 * come only from the authenticated Olm envelope. SDP and candidates are always unicast.
 */
data class GroupSignal(
    val kind: GroupSignalKind,
    val call: String,
    val tag: String,
    val to: String = "",
    val link: String = "",
    val sdp: String = "",
    val ice: List<RinloIceCandidate> = emptyList(),
    val users: Set<String> = emptySet(),
    val seats: List<GroupSeat> = emptyList(),
    val open: Boolean = false,
    val allowInvites: Boolean = false,
    val video: Boolean = false,
    val revision: Long = 0,
    val seconds: Long = 0,
    val waiting: Int? = null,
    val started: Boolean = false,
    val participantCount: Int = seats.size,
    val invitedRecipient: Boolean = false,
    val ringSeconds: Int = 0,
    /** A host-authored STATE snapshot. Membership identity is unchanged by a mute toggle. */
    val microphoneMuted: Map<String, Boolean> = emptyMap(),
    /** JOIN and ALIVE report only the authenticated sender's own microphone. */
    val muted: Boolean? = null,
    val micRevision: Long = 0,
    /** Absent on old devices. A handoff is possible only after every admitted peer opts into this protocol. */
    val canHost: Boolean = false,
    /** Separates history records when the same user hosts more than one leg of a call. */
    val epoch: String = "",
) {
    override fun toString() = "GroupSignal($kind)"

    /** Observers need the host address, mode and a count, never other devices or the invitation list. */
    fun forAudience(invited: Boolean, ring: Int = 0): GroupSignal {
        require(kind == GroupSignalKind.STATE)
        return copy(seats = seats.take(1), users = emptySet(), microphoneMuted = emptyMap(), invitedRecipient = invited,
            ringSeconds = if (invited) ring.coerceIn(0, GroupAloneSeconds) else 0)
    }

    /** The participant list is authoritative, the invitation list on a participant's
     * snapshot is only a UI convenience. Never turn a closed call into an open one.
     * Each observer still gets its own forAudience() grant, checked again by the host. */
    fun encodeForTransport(): String {
        val raw = encode()
        if (kind != GroupSignalKind.STATE || users.isEmpty() || raw.encodeToByteArray().size <= GroupSignalMaxBytes) return raw
        return copy(users = emptySet()).encode()
    }

    fun encode(): String = buildJsonObject {
        put("v", 1)
        put("kind", kind.name)
        put("call", call)
        put("tag", tag)
        if (to.isNotEmpty()) put("to", to)
        if (link.isNotEmpty()) put("link", link)
        if (sdp.isNotEmpty()) put("sdp", sdp)
        if (kind == GroupSignalKind.JOIN || kind == GroupSignalKind.ALIVE) {
            if (canHost) put("canHost", true)
            muted?.let { put("muted", it) }
            if (micRevision != 0L) put("micRevision", micRevision)
        }
        if (ice.isNotEmpty()) put("ice", buildJsonArray {
            for (c in ice) add(buildJsonObject { put("s", c.sdp); put("n", c.line); c.mid?.let { put("m", it) } })
        })
        if (users.isNotEmpty()) put("users", buildJsonArray { users.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        if (kind == GroupSignalKind.STATE || kind == GroupSignalKind.HANDOFF) {
            if (epoch.isNotEmpty()) put("epoch", epoch)
            put("seq", revision)
            put("started", started)
            put("count", participantCount)
            if (invitedRecipient) put("invited", true)
            if (ringSeconds > 0) put("ring", ringSeconds)
            put("video", video)
            put("seconds", seconds)
            put("open", open)
            put("invite", allowInvites)
            waiting?.let { put("waiting", it) }
            put("members", buildJsonArray {
                for (seat in seats) add(buildJsonObject {
                    put("user", seat.user); put("device", seat.device); put("tag", seat.tag)
                    microphoneMuted[seat.user]?.let { put("muted", it) }
                })
            })
        }
    }.toString()

    companion object {
        private val id = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        private fun String.key() = also { require(id.matches(it)) }
        private fun JsonObject.str(name: String) = getValue(name).jsonPrimitive.let { require(it.isString); it.content }
        private fun JsonObject.mutedFlag() = getValue("muted").jsonPrimitive.let {
            require(!it.isString)
            it.content.toBooleanStrict()
        }
        private val revisionDigits = Regex("[1-9][0-9]{0,18}")
        private fun String.user() = also { require(it.length <= 255 && UserId.isValid(it)) }
        fun decode(raw: String): GroupSignal? {
            if (raw.length !in 1..GroupSignalMaxBytes || raw.encodeToByteArray().size > GroupSignalMaxBytes) return null
            return try {
                val data = Json.parseToJsonElement(raw).jsonObject
                require(data.getValue("v").jsonPrimitive.int == 1)
                val kind = GroupSignalKind.valueOf(data.str("kind"))
                val reportsMic = "muted" in data || "micRevision" in data
                if (reportsMic || "canHost" in data) require(kind == GroupSignalKind.JOIN || kind == GroupSignalKind.ALIVE)
                if ("epoch" in data) require(kind == GroupSignalKind.STATE || kind == GroupSignalKind.HANDOFF)
                val base = GroupSignal(kind, data.str("call").key(), data.str("tag").key(),
                    canHost = "canHost" in data && data.getValue("canHost").jsonPrimitive.let {
                        require(!it.isString)
                        it.content.toBooleanStrict()
                    },
                    muted = if (reportsMic) data.mutedFlag() else null,
                    micRevision = if (reportsMic) data.getValue("micRevision").jsonPrimitive.let {
                        require(!it.isString && revisionDigits.matches(it.content))
                        it.content.toLong().also { value -> require(value in 1 until Long.MAX_VALUE) }
                    } else 0L)
                val users = data["users"]?.jsonArray?.mapTo(linkedSetOf()) { it.jsonPrimitive.content.user() }.orEmpty()
                when (kind) {
                    GroupSignalKind.PROBE, GroupSignalKind.END -> base
                    GroupSignalKind.PREPARE, GroupSignalKind.READY ->
                        base.copy(to = data.str("to").key(), link = data.str("link").key())
                    GroupSignalKind.STATE, GroupSignalKind.HANDOFF -> {
                        val microphones = mutableMapOf<String, Boolean>()
                        val seats = data.getValue("members").jsonArray.map { value ->
                            val member = value.jsonObject
                            val user = member.str("user").user()
                            require("micRevision" !in member)
                            if ("muted" in member) microphones[user] = member.mutedFlag()
                            GroupSeat(user, member.str("device").also {
                                require(it.length in 1..255 && it.none(Char::isISOControl))
                            }, member.str("tag").key())
                        }
                        require(seats.first().tag == base.tag && seats.distinctBy { it.user }.size == seats.size &&
                            seats.distinctBy { it.tag }.size == seats.size)
                        val count = data.getValue("count").jsonPrimitive.int.also { require(it >= seats.size) }
                        val invited = data["invited"]?.jsonPrimitive?.boolean ?: false
                        require(microphones.isEmpty() || !invited && count == seats.size && "ring" !in data)
                        val state = base.copy(
                            epoch = if ("epoch" in data) data.str("epoch").key() else "",
                            seats = seats, users = users, microphoneMuted = microphones,
                            to = if ("to" in data) data.str("to").key() else "",
                            started = data.getValue("started").jsonPrimitive.boolean,
                            participantCount = count,
                            invitedRecipient = invited,
                            ringSeconds = data["ring"]?.jsonPrimitive?.int?.also { require(it in 1..GroupAloneSeconds) } ?: 0,
                            revision = data.getValue("seq").jsonPrimitive.long.also { require(it in 1 until Long.MAX_VALUE) },
                            seconds = data.getValue("seconds").jsonPrimitive.long.also { require(it in 0..Long.MAX_VALUE / 2000) },
                            open = data.getValue("open").jsonPrimitive.boolean,
                            allowInvites = data.getValue("invite").jsonPrimitive.boolean,
                            video = data.getValue("video").jsonPrimitive.boolean,
                            waiting = data["waiting"]?.jsonPrimitive?.int?.also { require(it in 0..GroupAloneSeconds) },
                        )
                        if (kind == GroupSignalKind.STATE) state else {
                            require(count == seats.size && seats.size > 1 && seats.drop(1).any { it.tag == state.to } &&
                                !invited && state.started && state.waiting == null && state.ringSeconds == 0 &&
                                state.revision < Long.MAX_VALUE - 1_000_000L)
                            state.copy(link = data.str("link").key().also { require(it != state.epoch) })
                        }
                    }
                    GroupSignalKind.JOIN, GroupSignalKind.LEAVE, GroupSignalKind.ALIVE, GroupSignalKind.INVITE ->
                        base.copy(to = data.str("to").key(), users = if (kind == GroupSignalKind.INVITE) users else emptySet())
                    GroupSignalKind.REPAIR, GroupSignalKind.OFFER, GroupSignalKind.ANSWER, GroupSignalKind.ICE -> {
                        val direct = base.copy(to = data.str("to").key(), link = data.str("link").key())
                        when (kind) {
                            GroupSignalKind.REPAIR -> direct
                            GroupSignalKind.ICE -> direct.copy(ice = data.getValue("ice").jsonArray.map {
                                val c = it.jsonObject
                                RinloIceCandidate(c.str("s"), c.getValue("n").jsonPrimitive.int, c["m"]?.jsonPrimitive?.content)
                                    .also { candidate -> require(candidate.valid()) }
                            }.also { require(it.size in 1..RinloIceBatchSize) })
                            else -> direct.copy(sdp = data.str("sdp").also { require(it.length in 1..30_000) })
                        }
                    }
                }
            } catch (_: Exception) { null }
        }
    }
}

/** The host is the only admission authority. Room membership is still required at every recipient. */
class GroupConference(
    val room: String, val call: String, val host: GroupSeat, val open: Boolean,
    val allowInvites: Boolean, video: Boolean, invited: Set<String>, now: Long,
    val epoch: String = "",
) {
    val seats = linkedMapOf(host.user to host)
    val invited = invited.toMutableSet().apply { remove(host.user) }
    var video = video
        private set
    private val lastActive = mutableMapOf<String, Long>()
    private val departed = mutableMapOf<GroupSeat, Long>()
    private class MicrophoneReport(val muted: Boolean, val revision: Long)
    private val microphones = mutableMapOf<GroupSeat, MicrophoneReport>()
    private var aloneSince: Long? = now
    private var started: Long? = null
    private var sequence = 0L
    private val canHost = mutableSetOf<GroupSeat>()

    fun capability(seat: GroupSeat, supported: Boolean) {
        if (seats[seat.user] == seat && supported) canHost.add(seat)
    }

    fun successor(connected: Set<String>): GroupSeat? {
        if (started == null || seats.values.any { it != host && it !in canHost }) return null
        return seats.values.firstOrNull { it != host && it.user in connected }
    }

    fun begin(now: Long) {
        if (seats.size == 1 && started == null) aloneSince = now
    }

    fun connected(now: Long) {
        if (started == null && seats.size > 1) started = now
    }

    fun switchMode() { video = !video }

    fun join(seat: GroupSeat, members: Set<String>, now: Long): Boolean {
        if (expired(now) || seat.user == host.user || seat.user !in members || seat in departed ||
            !open && seat.user !in invited || seats.values.any { it.tag == seat.tag && it != seat }
        ) return false
        if (seats[seat.user]?.let { it != seat } == true) return false
        seats[seat.user] = seat
        lastActive[seat.user] = now
        aloneSince = null
        return true
    }

    /** Replace a connected seat without vacating it or changing its invitation. */
    fun moveDevice(old: GroupSeat, next: GroupSeat, now: Long): Boolean {
        if (started == null || old == host || seats[old.user] != old || next.user != old.user ||
            next.device == old.device || next in departed || seats.values.any { it.tag == next.tag }) return false
        departed[old] = now
        canHost.remove(old)
        canHost.add(next)
        microphones.remove(old)?.let { microphones[next] = MicrophoneReport(it.muted, 0) }
        seats[old.user] = next
        lastActive[old.user] = now
        return true
    }

    fun touch(seat: GroupSeat, now: Long) {
        if (seats[seat.user] == seat && seat != host) lastActive[seat.user] = now
    }

    /** A higher revision with the same value still supersedes any older, delayed toggles. */
    fun updateMicrophone(seat: GroupSeat, muted: Boolean?, revision: Long): Boolean {
        if (muted == null || revision !in 1 until Long.MAX_VALUE || seats[seat.user] != seat) return false
        val previous = microphones[seat]
        if (previous != null && previous.revision >= revision) return false
        microphones[seat] = MicrophoneReport(muted, revision)
        return previous?.muted != muted
    }

    fun invite(sender: GroupSeat, requested: Set<String>, members: Set<String>): Boolean {
        if (seats[sender.user] != sender || sender.user !in members || sender != host && !allowInvites) return false
        val targets = requested.intersect(members) - seats.keys
        // An identical INVITE cannot restart the host's in-flight audience broadcast.
        return invited.addAll(targets)
    }

    fun leave(seat: GroupSeat, now: Long): Boolean {
        if (seat.user == host.user) return false
        // LEAVE can overtake JOIN. Its tombstone is scoped to the authenticated sender and lease.
        departed[seat] = now
        if (seats[seat.user] != seat) return false
        lastActive.remove(seat.user)
        microphones.remove(seat)
        canHost.remove(seat)
        seats.remove(seat.user)
        if (seats.size == 1) aloneSince = now
        return true
    }

    fun reap(members: Set<String>, now: Long): Boolean {
        departed.entries.removeAll { now - it.value > 45_000L }
        var dirty = invited.retainAll(members)
        for (seat in seats.values.toList()) {
            if (seat != host && (seat.user !in members || now - (lastActive[seat.user] ?: now) >= 36_000)) {
                dirty = leave(seat, now) || dirty
            }
        }
        return dirty
    }

    fun expired(now: Long) = aloneSince?.let { now - it >= GroupAloneSeconds * 1000L } == true
    fun snapshot(now: Long) = GroupSignal(
        GroupSignalKind.STATE, call, host.tag, revision = ++sequence, seats = seats.values.toList(), users = invited.toSet(),
        epoch = epoch,
        microphoneMuted = microphones.entries.associate { (seat, report) -> seat.user to report.muted },
        video = video, open = open, allowInvites = allowInvites, started = started != null,
        seconds = started?.let { (now - it).coerceAtLeast(0) / 1000L } ?: 0L,
        waiting = aloneSince?.let { (GroupAloneSeconds - (now - it) / 1000L).coerceIn(0L, GroupAloneSeconds.toLong()).toInt() },
    )

    companion object {
        /** Explicit same-account move. Retain host, call history ID, microphone states,
         * private grants and clock. No automatic admission and no new call invitation. */
        fun resumeHost(room: String, next: GroupSignal, me: GroupSeat, at: Long): GroupConference {
            require(next.kind == GroupSignalKind.STATE && next.seats.first() == me && next.started &&
                next.seats.size == next.participantCount && next.seats.size > 1 && next.waiting == null)
            return GroupConference(room, next.call, me, next.open, next.allowInvites, next.video,
                next.users, at, next.epoch).apply {
                started = at - next.seconds * 1_000L
                sequence = next.revision
                for (seat in next.seats.drop(1)) {
                    seats[seat.user] = seat
                    lastActive[seat.user] = at
                    canHost.add(seat)
                }
                aloneSince = null
                for (seat in seats.values) next.microphoneMuted[seat.user]?.let {
                    microphones[seat] = MicrophoneReport(it, 0)
                }
            }
        }

        /** Keep the established mesh endpoints. Only the departing host is removed. */
        fun takeOver(room: String, next: GroupSignal, me: GroupSeat, at: Long, previous: GroupSeat): GroupConference {
            require(next.kind == GroupSignalKind.STATE && next.seats.first() == me && next.started && next.epoch.isNotBlank())
            require(next.seats.none { it.user == previous.user || it.tag == previous.tag })
            return GroupConference(room, next.call, me, next.open, next.allowInvites, next.video,
                next.users, at, next.epoch).apply {
                started = at - next.seconds * 1_000L
                sequence = next.revision
                departed[previous] = at
                for (seat in next.seats.drop(1)) {
                    seats[seat.user] = seat
                    lastActive[seat.user] = at
                    canHost.add(seat)
                }
                if (seats.size > 1) aloneSince = null
                for (seat in seats.values) next.microphoneMuted[seat.user]?.let {
                    microphones[seat] = MicrophoneReport(it, 0)
                }
            }
        }
    }
}

internal val GroupSignal.historyId get() = if (epoch.isEmpty()) call else "$call.$epoch"

fun GroupSignal.display(room: String, ageSeconds: Long, joining: Boolean = false) = GroupCallInfo(
    room, call, seats.first().user, video, open, allowInvites, seats.map { it.user }, users,
    seconds + if (started) ageSeconds else 0L,
    waiting?.let { (it - ageSeconds).coerceAtLeast(0L).toInt() }, joining, participantCount = participantCount,
    microphoneMuted = microphoneMuted,
    recordReference = groupHistoryReference(room, seats.first().user, historyId),
)
