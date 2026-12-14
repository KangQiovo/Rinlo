package io.github.kangqiovo.rinlo.session

import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

/** Budget only for reading SDK state, before submitting the single room mutation. */
internal fun groupContactCheckBudget(count: Int): Long = (count * 600L).coerceIn(30_000L, 90_000L)

/**
 * Resolve each selected contact once, with at most three active SDK membership checks.
 * A second DM can prove friendship if an older one was archived while the picker was open.
 * Never let a changed room mapping prove another user's membership in the selection.
 */
internal suspend fun verifiedGroupContacts(
    requested: Set<String>,
    rooms: List<DirectRoom>,
    verify: suspend (roomId: String) -> String,
): Set<String> = coroutineScope {
    val candidates = rooms.asSequence().filter {
        it.group == null && !it.isSelf && it.membership == DirectMembership.JOINED && it.peerId in requested
    }.groupBy(DirectRoom::peerId, DirectRoom::id).entries.toList()
    val next = AtomicInteger()
    List(minOf(3, candidates.size)) {
        async {
            val confirmed = mutableSetOf<String>()
            while (true) {
                ensureActive()
                val (expected, ids) = candidates.getOrNull(next.getAndIncrement()) ?: break
                for (room in ids.distinct()) {
                    ensureActive()
                    try {
                        if (verify(room) == expected) {
                            confirmed.add(expected)
                            break
                        }
                    } catch (_: DirectChatFailure) {
                        // An unverified room is never a basis for inviting this contact.
                    }
                }
            }
            confirmed
        }
    }.awaitAll().flatten().toSet()
}
