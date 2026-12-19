package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId

/**
 * A room summary can miss the same batch as an acceptance event. When both local
 * counts still agree, avoid polling real outstanding invitations on every new
 * collector. Used only inside the owning session's serialized roster read.
 */
internal class InviteReadCooldown(private val now: () -> Long = System::nanoTime) {
    private class Check(val events: Set<EventId>, val at: Long)
    private val recent = linkedMapOf<RoomId, Check>()

    fun claim(room: RoomId, events: Set<EventId>): Boolean {
        if (events.isEmpty()) return false
        val time = now()
        val iterator = recent.entries.iterator()
        while (iterator.hasNext()) {
            if (time - iterator.next().value.at < 15_000_000_000L) break
            iterator.remove()
        }
        if (recent[room]?.events == events) return false
        recent.remove(room)
        recent[room] = Check(events, time)
        return true
    }
}
