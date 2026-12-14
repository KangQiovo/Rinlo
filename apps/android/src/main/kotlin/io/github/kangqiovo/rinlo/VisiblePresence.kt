package io.github.kangqiovo.rinlo

import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.RinloPresenceStatus
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A visit has identity even if a fast exit and re-entry are conflated by StateFlow. */
internal class PresenceVisit(val userIds: Set<String>, val forceLookup: Boolean = false)

// Long enough for quick tab changes. This never extends an authorization or a device lease.
private const val PresenceReuseMs = 4_000L
private const val InactivePresenceLimit = 32

/** Owned by a single signed-in session on the main dispatcher. */
internal class VisiblePresence(
    private val ownerId: String? = null,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val observations = linkedMapOf<String, TimedPresence>()
    private var checkedRooms: WeakReference<List<DirectRoom>>? = null
    private var joined: Set<String> = emptySet()
    private val sources = IdentityHashMap<Any, Set<String>>()
    private val current = MutableStateFlow(PresenceVisit(emptySet()))
    val visits = current.asStateFlow()
    var route: PresenceRoute? = null
        private set
    // A connected call keeps only our own lease alive when no page is visible.
    var onCall = false
    fun needsNetwork(foreground: Boolean) = foreground || onCall
    fun tracksIdle(foreground: Boolean) = foreground && !onCall
    // A pending callback is not proof of a usable route.
    val reachable: Boolean get() = route?.available == true

    // vpnInChat is the existing wire field. PresencePublisher waits for sharing confirmation
    // before sending the latest route, including a VPN already active at sign-in.
    fun foregroundStatus(foreground: Boolean, idle: Boolean): ForegroundPresence {
        val network = route
        return if (needsNetwork(foreground) && network?.available == true) {
            ForegroundPresence(online = true, vpnInChat = network.vpn, idle = idle && !onCall, network = network.network)
        } else ForegroundPresence()
    }

    /** Stop old requests immediately, including an A → B handoff with no observable offline frame. */
    fun updateRoute(next: PresenceRoute, rooms: List<DirectRoom>, foreground: Boolean = true): Boolean {
        val previous = route
        route = next
        if (previous == next) return false
        // A 4G/5G display change on the same route must publish immediately without
        // cancelling an in-flight lookup or clearing authorized contacts' status.
        if (previous != null && next.available && !next.restoredAfter(previous)) return true
        observations.clear()
        if (!reconcile(foreground, rooms)) refresh()
        return true
    }

    fun report(source: Any, userIds: Set<String>, foreground: Boolean, rooms: List<DirectRoom>): Boolean {
        val previous = if (userIds.isEmpty()) sources.remove(source) else sources.put(source, userIds.toSet())
        return reconcile(foreground, rooms, entering = if (previous == null) userIds else emptySet())
    }

    fun reconcile(foreground: Boolean, rooms: List<DirectRoom>, entering: Set<String> = emptySet()): Boolean {
        if (!needsNetwork(foreground)) route = null
        if (!foreground || !reachable) {
            observations.clear()
            checkedRooms = null
            joined = emptySet()
        } else if (checkedRooms?.get() !== rooms) {
            // Room snapshots are immutable. Scrolling doesn't require another scan of all contacts.
            // The index contains IDs only and must not keep a previous list of previews alive.
            checkedRooms = WeakReference(rooms)
            joined = buildSet {
                ownerId?.let(::add)
                rooms.forEach { room ->
                    if (room.group == null && !room.isSelf && room.membership == DirectMembership.JOINED) {
                        add(room.peerId)
                    }
                }
            }
            observations.keys.retainAll(joined)
        }
        val targets = if (joined.isEmpty() || sources.isEmpty()) emptySet() else {
            sources.values.asSequence().flatten().filter(joined::contains).toSet()
        }
        // Prune against the *previous* viewport too. A delayed timer must never resurrect
        // a stale snapshot when a peer reappears after a tab change.
        val now = clock()
        prune(now)
        // The same person may still be visible in another pane when a new profile opens.
        if (targets == current.value.userIds && entering.none(targets::contains)) return false
        current.value = PresenceVisit(targets)
        prune(now)
        return true
    }

    fun refresh() {
        val targets = current.value.userIds
        if (targets.isNotEmpty()) current.value = PresenceVisit(targets, forceLookup = true)
    }

    fun clearObservations() = observations.clear()

    /** Missing IDs in a successful response are no longer authorized, even with time left. */
    fun accept(visit: PresenceVisit, batch: List<String>, statuses: Map<String, TimedPresence>) {
        if (visit !== current.value) return
        batch.forEach { id ->
            observations.remove(id)
            if (id in visit.userIds) statuses[id]?.let { observations[id] = it }
        }
        prune(clock())
    }

    fun due(visit: PresenceVisit): List<String> {
        if (visit !== current.value) return emptyList()
        val now = clock()
        return visit.userIds.filter { id ->
            val entry = observations[id]
            visit.forceLookup || entry == null || entry.reuseUntil <= now
        }
    }

    /** Keep the oldest visible lease's deadline when the user scrolls or changes tabs.
     * Coalesce requests after a slow response. Missing/withheld IDs never trigger a tight loop. */
    fun nextLookupDelay(visit: PresenceVisit): Long {
        if (visit !== current.value || visit.userIds.isEmpty()) return PresenceReuseMs
        val now = clock()
        val next = visit.userIds.minOfOrNull { id ->
            observations[id]?.reuseUntil ?: (now + PresenceReuseMs)
        } ?: return PresenceReuseMs
        return (next - now).coerceIn(1_000L, PresenceReuseMs)
    }

    fun copyVisibleTo(destination: MutableMap<String, RinloPresenceStatus>, now: Long) {
        current.value.userIds.forEach { id ->
            val entry = observations[id] ?: return@forEach
            if (entry.expiresAt > now) destination[id] = entry.at(now)
        }
    }

    fun nextExpiry(now: Long): Long? {
        prune(now)
        val targets = current.value.userIds
        return observations.minOfOrNull { (id, entry) ->
            if (id in targets) entry.nextExpiry(now) else entry.reuseUntil
        }
    }

    private val TimedPresence.reuseUntil: Long get() = minOf(expiresAt, checkedAt + PresenceReuseMs)

    private fun prune(now: Long) {
        val targets = current.value.userIds
        observations.entries.removeAll { (id, entry) ->
            entry.expiresAt <= now || id !in targets && entry.reuseUntil <= now
        }
        if (observations.size <= InactivePresenceLimit) return
        var excess = observations.keys.count { it !in targets } - InactivePresenceLimit
        if (excess <= 0) return
        val oldest = observations.keys.iterator()
        while (excess > 0 && oldest.hasNext()) {
            if (oldest.next() !in targets) {
                oldest.remove()
                excess--
            }
        }
    }
}
