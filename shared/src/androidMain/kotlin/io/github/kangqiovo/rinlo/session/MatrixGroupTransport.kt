package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.store.KeySignatureTrustLevel
import de.connect2x.trixnity.client.store.KeyStore
import de.connect2x.trixnity.client.store.StoredDeviceKeys
import de.connect2x.trixnity.core.MSC3814
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.ToDeviceEvent
import de.connect2x.trixnity.core.model.events.UnknownEventContent
import de.connect2x.trixnity.core.model.events.block.EventContentBlocks
import de.connect2x.trixnity.core.model.events.m.room.EncryptedToDeviceEventContent.OlmEncryptedToDeviceEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.keys.DeviceKeys
import de.connect2x.trixnity.core.model.keys.EncryptionAlgorithm
import de.connect2x.trixnity.core.model.keys.Key.Curve25519Key
import de.connect2x.trixnity.core.model.keys.Key.Ed25519Key
import de.connect2x.trixnity.crypto.olm.DecryptedOlmEventContainer
import de.connect2x.trixnity.crypto.olm.OlmEncryptionService
import de.connect2x.trixnity.crypto.olm.OlmEventHandler
import io.github.kangqiovo.rinlo.chat.GroupRoster
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class GroupPacket(
    val roomId: String, val userId: String, val deviceId: String, val payload: String,
    /** Local elapsedRealtime origin. A pre-boot invitation can have a negative origin. */
    val sentElapsedMs: Long = 0L,
) {
    override fun toString() = "GroupPacket(redacted)"
}

private const val GroupTransportType = "io.github.kangqiovo.rinlo.group_call.v1"
private const val HistoryTransportType = "io.github.kangqiovo.rinlo.group_history.v1"
internal const val DeviceMoveType = "io.github.kangqiovo.rinlo.call_move.v1"
private const val Lifetime = 45_000L

// Never pass a Matrix broadcast selector to sendToDevice, even if a peer supplies it as a device ID.
private fun validDevice(id: String) = id.length in 1..255 && id.isNotBlank() && id != "*" && id.none(Char::isISOControl)
private fun validPayload(payload: String) = payload.length in 1..GroupSignalMaxBytes && payload.isNotBlank() &&
    payload.encodeToByteArray().size <= GroupSignalMaxBytes

internal fun groupCallContent(room: String, device: String, payload: String, sentAt: Long): UnknownEventContent? {
    if (!RoomId.isValid(room) || !validDevice(device) || !validPayload(payload) || sentAt <= 0) return null
    return UnknownEventContent(buildJsonObject {
        put("id", UUID.randomUUID().toString())
        put("room_id", room)
        put("device_id", device)
        put("sent_at", sentAt)
        put("payload", payload)
    }, EventContentBlocks(), GroupTransportType)
}

private val DeviceKeys.curve get() = keys.filterIsInstance<Curve25519Key>().singleOrNull()?.takeIf { it.id == deviceId }
private val DeviceKeys.signing get() = keys.filterIsInstance<Ed25519Key>().singleOrNull()?.takeIf { it.id == deviceId }

@OptIn(MSC3814::class)
internal fun StoredDeviceKeys.usableForGroup(user: UserId, device: String): Boolean {
    val key = value.signed
    return key.userId == user && key.deviceId == device && validDevice(device) &&
        key.dehydrated != true && EncryptionAlgorithm.Olm in key.algorithms &&
        key.curve?.value?.value?.isNotBlank() == true && key.signing?.value?.value?.isNotBlank() == true &&
        when (trustLevel) {
            is KeySignatureTrustLevel.Valid, is KeySignatureTrustLevel.CrossSigned, KeySignatureTrustLevel.NotCrossSigned -> true
            else -> false
        }
}

/** Check the SDK-verified Olm identity against the current device list again. A device
 * can be removed between the /sync decryption callback and consumption of a queued signal. */
internal class GroupDelivery(
    val packet: GroupPacket, val sentAt: Long, val nonce: String, private val keys: DeviceKeys,
) {
    fun matches(current: StoredDeviceKeys?): Boolean =
        current != null && current.usableForGroup(UserId(packet.userId), packet.deviceId) && current.value.signed == keys

    /** A delayed /sync or key lookup must not restart a call's ringing window. */
    fun timedPacket(now: CallTime): GroupPacket? {
        val deadline = now.deadline(sentAt, Lifetime) ?: return null
        return packet.copy(sentElapsedMs = deadline - Lifetime)
    }
}

internal fun DecryptedOlmEventContainer.groupDelivery(
    self: UserId, moving: Boolean = false, history: Boolean = false,
): GroupDelivery? {
    val content = decrypted.content as? UnknownEventContent ?: return null
    val expected = when {
        moving && history -> return null
        moving -> DeviceMoveType
        history -> HistoryTransportType
        else -> GroupTransportType
    }
    if (content.eventType != expected) return null
    val sender = decrypted.sender
    if ((encrypted as? ToDeviceEvent<*>)?.sender != sender || (!moving && sender == self) || sender.domain != self.domain ||
        !sender.isValid || decrypted.recipient != self) return null
    fun field(key: String) = (content.raw[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val room = field("room_id")?.takeIf { RoomId.isValid(it) } ?: return null
    val device = field("device_id")?.takeIf(::validDevice) ?: return null
    val timestamp = (content.raw["sent_at"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
    val nonce = field("id")?.takeIf { it.length == 36 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c == '-' } }
        ?: return null
    val keys = decrypted.senderDeviceKeys?.signed ?: return null
    val signing = decrypted.senderKeys.filterIsInstance<Ed25519Key>().singleOrNull() ?: return null
    if (keys.userId != sender || keys.deviceId != device || keys.curve?.value != encrypted.content.senderKey ||
        keys.signing?.value != signing.value) return null
    val payload = field("payload")?.takeIf(::validPayload) ?: return null
    return GroupDelivery(GroupPacket(room, sender.full, device, payload), timestamp, nonce, keys)
}

/** Olm already protects its ciphertext against replay. Also ignore duplicate application
 * envelopes encrypted in different sessions. Keep no SDP, room IDs or chat content here. */
internal class GroupDeliveryReceipts {
    private val active = linkedMapOf<Triple<String, String, String>, Long>()

    @Synchronized
    fun accept(item: GroupDelivery, now: CallTime): Boolean {
        val deadline = now.deadline(item.sentAt, Lifetime) ?: return false
        val key = Triple(item.packet.userId, item.packet.deviceId, item.nonce)
        active.entries.removeAll { it.value <= now.elapsed }
        if (key in active) return false
        if (active.size >= 2048) active.remove(active.keys.first())
        active[key] = deadline
        return true
    }

    @Synchronized
    fun clear() = active.clear()
}

internal fun GroupRoster.admitsGroupPeer(room: String, self: UserId, user: UserId): Boolean =
    roomId == room && user != self && user.isValid && user.domain == self.domain &&
        joinedSelf(self.full) != null && joinedMember(room, user.full) != null

/** One transport per SDK owner. No room messages, persisted outbox or additional sync loop.
 * Never wait for keys or membership inside the SDK's own to-device callback. */
internal class MatrixGroupTransport(
    private val client: MatrixClient,
    private val ready: () -> Boolean,
    private val directPeer: suspend (RoomId) -> UserId,
    private val roster: suspend (String) -> GroupRoster?,
) {
    private val closed = AtomicBoolean()
    private val clock = MatrixCallClock(client.di.get<MessageRecallClock>())
    private val store = client.di.get<KeyStore>()
    private val olm = client.di.get<OlmEncryptionService>()
    private val receipts = GroupDeliveryReceipts()
    private val outgoing = Mutex()
    private val wakes = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hints = GroupWakeRelay(wakes) { room, targets ->
        guarded(6_000L) {
            val group = joined(room) ?: return@guarded GroupWakeResult.Rejected
            val current = targets.filterKeys { group.admitsGroupPeer(room, client.userId, UserId(it)) }
            if (current.isEmpty() || !active()) GroupWakeResult.Rejected else client.wakeGroupPeers(room, current)
        } ?: GroupWakeResult.Retry
    }
    private val pending = Channel<GroupDelivery>(96, BufferOverflow.DROP_OLDEST)
    private val transfers = Channel<GroupDelivery>(96, BufferOverflow.DROP_OLDEST)
    private val history = Channel<GroupDelivery>(64, BufferOverflow.DROP_OLDEST)
    private val unsubscribe = client.di.get<OlmEventHandler>().subscribe { event ->
        if (!closed.get()) {
            event.groupDelivery(client.userId)?.let { pending.trySend(it) }
            event.groupDelivery(client.userId, moving = true)?.let { transfers.trySend(it) }
            event.groupDelivery(client.userId, history = true)?.let { history.trySend(it) }
        }
    }

    private fun active() = !closed.get() && ready()

    private suspend fun joined(room: String): GroupRoster? {
        if (!active() || !RoomId.isValid(room)) return null
        val state = client.room.getById(RoomId(room)).first() ?: return null
        if (state.membership != Membership.JOIN || !state.encrypted) return null
        return roster(room)?.takeIf { active() && it.roomId == room && it.joinedSelf(client.userId.full) != null }
    }

    private suspend fun keys(user: UserId): Map<String, StoredDeviceKeys> =
        store.getDeviceKeys(user).first().orEmpty().filter { (device, key) -> key.usableForGroup(user, device) }

    val incoming: Flow<GroupPacket> = pending.receiveAsFlow().mapNotNull(::verified)

    // No group timeline event, push hint or call signal. The original Olm device proof
    // stays attached to the request until the answer has been encrypted for that device.
    val historyIncoming = history.receiveAsFlow().mapNotNull { it.takeIf { item -> verified(item) != null } }

    suspend fun sendHistory(
        room: String, user: UserId, payload: String, replyTo: GroupDelivery? = null,
        authorize: suspend () -> Boolean,
    ): Boolean = guarded(12_000L) {
        if (joined(room)?.admitsGroupPeer(room, client.userId, user) != true) return@guarded false
        val current = keys(user)
        val devices = if (replyTo == null) current else {
            val request = replyTo.packet
            if (request.roomId != room || request.userId != user.full || !replyTo.matches(current[request.deviceId])) {
                return@guarded false
            }
            current.filterKeys { it == request.deviceId }
        }
        if (devices.isEmpty() || !authorize()) return@guarded false
        requireSilentSdkLogging()
        clock.awaitFirstSample()
        val now = clock.snapshot() ?: return@guarded false
        val packet = groupCallContent(room, client.deviceId, payload, now.server)
            ?.copy(eventType = HistoryTransportType) ?: return@guarded false
        val selected = devices.mapKeys { user to it.key }
        outgoing.withLock { user.full in sendPart(room, selected, packet) }
    } == true

    private suspend fun verified(item: GroupDelivery): GroupPacket? =
        guarded(6_000L) {
            clock.awaitFirstSample()
            if (clock.snapshot()?.deadline(item.sentAt, Lifetime) == null) return@guarded null
            val packet = item.packet
            val user = UserId(packet.userId)
            if (joined(packet.roomId)?.admitsGroupPeer(packet.roomId, client.userId, user) != true ||
                !item.matches(keys(user)[packet.deviceId])) return@guarded null
            if (joined(packet.roomId)?.admitsGroupPeer(packet.roomId, client.userId, user) != true ||
                user in store.getOutdatedKeys() || !active()) return@guarded null
            val now = clock.snapshot() ?: return@guarded null
            if (!receipts.accept(item, now)) return@guarded null
            item.timedPacket(now)
        }?.takeIf { active() }

    // This separate event type may address our other signed-in devices. Never relax
    // ordinary group invitation checks or accept a room message as a move request.
    private suspend fun admitted(room: String, user: UserId, move: CallDeviceMove): Boolean {
        if (!active() || user.domain != client.userId.domain || !user.isValid) return false
        val mine = user == client.userId
        if (!mine && move.step in setOf(MoveStep.REQUEST, MoveStep.ACCEPT, MoveStep.START)) return false
        if (move.group) {
            val group = joined(room) ?: return false
            return mine || group.admitsGroupPeer(room, client.userId, user)
        }
        val peer = directPeer(RoomId(room))
        return peer != client.userId && (mine || user == peer)
    }

    val moves = transfers.receiveAsFlow().mapNotNull { item ->
        guarded(6_000L) {
            val packet = item.packet
            val user = UserId(packet.userId)
            if (user == client.userId && packet.deviceId == client.deviceId) return@guarded null
            val move = CallDeviceMove.decode(packet.payload) ?: return@guarded null
            clock.awaitFirstSample()
            if (clock.snapshot()?.deadline(item.sentAt, Lifetime) == null ||
                !item.matches(keys(user)[packet.deviceId]) || user in store.getOutdatedKeys() ||
                !admitted(packet.roomId, user, move) || !active()) return@guarded null
            val now = clock.snapshot() ?: return@guarded null
            if (!receipts.accept(item, now)) return@guarded null
            item.timedPacket(now)?.let { CallDeviceDelivery(it, move) }
        }
    }

    suspend fun move(room: String, recipients: Map<String, String?>, move: CallDeviceMove): Boolean = guarded(10_000L) {
        if (!active() || !RoomId.isValid(room) || recipients.isEmpty()) return@guarded false
        val commit = move.step == MoveStep.COMMIT
        if (commit) {
            if (recipients.size < 2 || client.userId.full !in recipients ||
                recipients.values.any { it == null }) return@guarded false
        } else if (recipients.size != 1) return@guarded false
        val payload = move.encode()
        if (CallDeviceMove.decode(payload) != move) return@guarded false
        val selected = mutableMapOf<Pair<UserId, String>, StoredDeviceKeys>()
        for ((userId, device) in recipients) {
            if (!UserId.isValid(userId)) return@guarded false
            val user = UserId(userId)
            if (device == null && (user != client.userId || move.step !in setOf(MoveStep.REQUEST, MoveStep.CANCEL)))
                return@guarded false
            if (!admitted(room, user, move)) return@guarded false
            val approved = keys(user).filterKeys {
                (it == device || device == null) && !(user == client.userId && it == client.deviceId)
            }
            if (approved.isEmpty()) return@guarded false
            selected.putAll(approved.mapKeys { user to it.key })
        }
        clock.awaitFirstSample()
        val now = clock.snapshot() ?: return@guarded false
        val content = groupCallContent(room, client.deviceId, payload, now.server)
            ?.copy(eventType = DeviceMoveType) ?: return@guarded false
        requireSilentSdkLogging()
        outgoing.withLock {
            sendPart(room, selected, content, move).keys == recipients.keys
        }
    } == true

    /** Only a fast path for the exclusive reader. A later arrival gets its own sync wake. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun hasPendingInvitations(): Boolean = active() && !pending.isEmpty

    /** Only the exclusive wake/continuity owner uses this after an SDK batch. Do not
     * start another /sync or hold a one-shot worker open waiting for a future offer. */
    suspend fun drainInvitations(): List<GroupPacket> = withContext(Dispatchers.IO) {
        val batch = mutableListOf<GroupDelivery>()
        while (active() && batch.size < 96) batch += pending.tryReceive().getOrNull() ?: break
        batch.mapNotNull { item ->
            val signal = GroupSignal.decode(item.packet.payload) ?: return@mapNotNull null
            if (signal.kind != GroupSignalKind.END && signal.kind != GroupSignalKind.STATE) null
            else verified(item)
        }
    }

    suspend fun send(
        roomId: String, targets: Map<String, String?>, payload: String, wakeUsers: Set<String> = emptySet(),
    ): Boolean {
        if (!active() || targets.isEmpty() || !validPayload(payload)) return false
        val recipients = targets.toMap()
        val notify = if (wakeUsers.isEmpty()) emptySet() else eligibleWakeUsers(payload, wakeUsers)
        val results = GroupSignalReceipts(recipients.keys)
        return guarded(15_000L) outer@{
            clock.awaitFirstSample()
            val now = clock.snapshot() ?: return@outer false
            val content = groupCallContent(roomId, client.deviceId, payload, now.server) ?: return@outer false
            requireSilentSdkLogging()
            val group = joined(roomId) ?: return@outer false
            val audience = recipients.entries.filter { (user, device) ->
                (device == null || validDevice(device)) && group.admitsGroupPeer(roomId, client.userId, UserId(user))
            }
            val limit = (512_000 / (4_096 + 2 * payload.encodeToByteArray().size)).coerceIn(1, 32)
            for (page in audience.chunked(12)) {
                val devices = coroutineScope {
                    page.map { (id, choice) ->
                        async {
                            val user = UserId(id)
                            guarded(3_000L) {
                                keys(user).filterKeys { choice == null || it == choice }.mapKeys { user to it.key }
                            }.orEmpty()
                        }
                    }.awaitAll().flatMap { it.entries }
                }
                for (part in devices.chunked(limit)) {
                    if (!active()) return@outer false
                    val selected = part.associate { it.toPair() }
                    // Serialize one Olm write only. Control packets can run between parts,
                    // without waiting for unrelated devices' key lookups or HTTP wake hints.
                    val acknowledged = guarded(8_000L) {
                        outgoing.withLock {
                            if (!active()) return@withLock emptyMap<String, Set<String>>()
                            sendPart(roomId, selected, content).also { accepted ->
                                // A subsequent timeout must not erase a completed part.
                                if (active() && notify.isNotEmpty()) hints.offer(roomId, accepted.filterKeys { it in notify })
                            }
                        }
                    }
                    results.record(selected.keys.map { (user, device) -> user.full to device }, acknowledged.orEmpty())
                }
            }
            results.complete() && active()
        } == true
    }

    private suspend fun sendPart(
        room: String, selected: Map<Pair<UserId, String>, StoredDeviceKeys>, content: UnknownEventContent,
        move: CallDeviceMove? = null,
    ): Map<String, Set<String>> {
        val encrypted = if (selected.size == 1) {
            val device = selected.keys.single()
            mapOf(device to olm.encryptOlm(content, device.first, device.second))
        } else olm.encryptOlm(content, selected.keys)
        val current = selected.keys.map { it.first }.distinct().associateWith { keys(it) }
        val group = if (move == null) joined(room) ?: return emptyMap() else null
        val stale = store.getOutdatedKeys()
        val events = mutableMapOf<UserId, MutableMap<String, OlmEncryptedToDeviceEventContent>>()
        for ((pair, result) in encrypted) {
            val (user, device) = pair
            val before = selected[pair] ?: continue
            val ciphertext = result.getOrNull() ?: continue
            val allowed = if (move != null) admitted(room, user, move) else group?.admitsGroupPeer(room, client.userId, user) == true
            if (user in stale || before != current[user]?.get(device) || !allowed ||
                ciphertext.ciphertext.keys.singleOrNull() != before.value.signed.curve?.value?.value) continue
            events.getOrPut(user) { mutableMapOf() }[device] = ciphertext
        }
        currentCoroutineContext().ensureActive()
        // All participants receive the same commit in a single Matrix transaction. A
        // stale or unencryptable device must never trigger a partial cutover.
        if (move?.step == MoveStep.COMMIT && events.values.sumOf { it.size } != selected.size) return emptyMap()
        if (events.isEmpty() || !active()) return emptyMap()
        client.api.user.sendToDevice(events).getOrThrow()
        return events.entries.associate { it.key.full to it.value.keys.toSet() }
    }

    private suspend fun <T> guarded(timeout: Long, action: suspend () -> T): T? = try {
        withContext(Dispatchers.IO) { withTimeoutOrNull(timeout) { action() } }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        wakes.cancel()
        unsubscribe()
        pending.cancel()
        transfers.cancel()
        history.cancel()
        receipts.clear()
    }
}

internal fun eligibleWakeUsers(payload: String, requested: Set<String>): Set<String> {
    val packet = GroupSignal.decode(payload) ?: return emptySet()
    if (packet.kind == GroupSignalKind.END) return requested.toSet()
    if (packet.kind != GroupSignalKind.STATE || packet.to.isNotEmpty()) return emptySet()
    if (packet.invitedRecipient && packet.ringSeconds > 0 && packet.seats.size == 1 && packet.users.isEmpty()) {
        return requested.toSet()
    }
    // The first full roster after acceptance also wakes that account's sibling devices
    // to retire an invitation. It is not a reason to wake unrelated participants.
    return requested.intersect(packet.seats.drop(1).map { it.user }.toSet())
}
