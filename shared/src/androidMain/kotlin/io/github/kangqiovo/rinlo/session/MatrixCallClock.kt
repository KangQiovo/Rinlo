package io.github.kangqiovo.rinlo.session

import android.os.SystemClock
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** An HTTP Date is rounded down. For calls without an event age, use its conservative upper bound. */
internal data class AuthenticatedCallDate(val server: Long, val received: Long, val uncertainty: Long)

internal data class CallTime(val server: Long, val elapsed: Long) {
    fun deadline(sentAt: Long, lifetime: Long): Long? {
        if (lifetime !in 1L..90_000L || sentAt !in 1L..(Long.MAX_VALUE - lifetime)) return null
        val remaining = sentAt + lifetime - server
        if (remaining <= 0L || sentAt > server + 15_000L) return null
        // A slightly future-dated event must never buy extra ringing time.
        return elapsed + minOf(remaining, lifetime)
    }
}

/**
 * Per-client projection from authenticated Matrix time to elapsedRealtime. Neither the phone wall
 * clock, FCM delivery time nor an old persisted unsigned.age can start a fresh invitation timer.
 */
internal class MatrixCallClock(
    private val authenticated: MessageRecallClock,
    val elapsed: () -> Long = SystemClock::elapsedRealtime,
) {
    private val syncTime = MutableStateFlow<CallTime?>(null)

    /** Only invoked for a joined timeline in the SDK's current authenticated /sync callback. */
    fun observeJoinedEvent(owner: UserId, room: RoomId, event: RoomEvent<*>) {
        val received = authenticated.syncHeadersAt ?: return
        if (event !is RoomEvent.MessageEvent<*> || event.roomId != room || event.sender.domain != owner.domain ||
            event.content !is MegolmEncryptedMessageEventContent || event.unsigned?.redactedBecause != null
        ) return
        val age = event.unsigned?.age ?: return
        if (age !in 0L..120_000L || event.originTimestamp !in 1L..(Long.MAX_VALUE - 240_000L)) return
        val server = event.originTimestamp + age
        val date = authenticated.callDate.value
        if (date != null && abs(server - date.server - (received - date.received)) > 3_000L) return
        val prior = syncTime.value
        if (prior != null && server - prior.server <= received - prior.elapsed) return
        syncTime.value = CallTime(server, received)
    }

    fun snapshot(): CallTime? {
        val sync = syncTime.value
        val now = elapsed()
        val fromAge = sync?.takeIf { now >= it.elapsed }?.let { it.server + (now - it.elapsed) }
        val date = authenticated.callDate.value?.takeIf { now >= it.received }
            ?: return fromAge?.let { CallTime(it, now) }
        val fromDate = date.server + (now - date.received)
        val server = if (fromAge == null || abs(fromDate - fromAge) > 3_000L) {
            fromDate + date.uncertainty
        } else maxOf(fromDate, fromAge)
        return CallTime(server, now)
    }

    // Without a sample, keep only an opaque ID for the existing bounded retries.
    // decode() must still compute the actual lifetime from a trusted server timestamp.
    fun queueDeadline(sentAt: Long): Long? {
        if (sentAt !in 1L..(Long.MAX_VALUE - 90_000L)) return null
        val time = snapshot() ?: return elapsed() + 90_000L
        return time.deadline(sentAt, 90_000L)
    }

    suspend fun awaitFirstSample() {
        if (snapshot() != null) return
        withTimeoutOrNull(3_000L) {
            combine(syncTime, authenticated.callDate) { age, date -> age != null || date != null }.first { it }
        }
    }
}
