package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.UserId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

/** A delegated INVITE remains a set union on the host. Each page is an independent v1
 * packet addressed to the same host tag, never a fragment or a replacement roster. */
internal suspend fun GroupSignal.invitationPages(): List<GroupSignal> {
    require(kind == GroupSignalKind.INVITE)
    val envelope = copy(users = emptySet()).encode().encodeToByteArray().size + ",\"users\":[]".length
    val pages = mutableListOf<GroupSignal>()
    var chunk = linkedSetOf<String>()
    var size = envelope
    val context = currentCoroutineContext()
    for (user in users) {
        context.ensureActive()
        if (user.length !in 1..255 || !UserId.isValid(user)) continue
        // Count the same JSON escaping and UTF-8 bytes as GroupSignal.encode(), including quotes.
        val bytes = JsonPrimitive(user).toString().encodeToByteArray().size
        if (envelope + bytes > GroupSignalMaxBytes) continue
        if (chunk.isNotEmpty() && size + 1 + bytes > GroupSignalMaxBytes) {
            pages.add(copy(users = chunk))
            chunk = linkedSetOf()
            size = envelope
        }
        if (chunk.isNotEmpty()) size++
        chunk.add(user)
        size += bytes
    }
    if (chunk.isNotEmpty()) pages.add(copy(users = chunk))
    return pages
}

/** Per-call, caller-confined. Reserve before the first suspension so double taps cannot
 * duplicate a request. Failed and cancelled pages become selectable again. */
class GroupInviteRequests {
    private val sending = Mutex()
    var addressed: Set<String> = emptySet()
        private set

    fun retainMembers(members: Set<String>) {
        addressed = addressed.intersect(members)
    }

    /** null denotes an already pending or completed selection, not a fresh success. */
    suspend fun submit(
        request: GroupSignal,
        eligible: (String) -> Boolean,
        send: suspend (GroupSignal) -> Boolean,
    ): Boolean? {
        require(request.kind == GroupSignalKind.INVITE)
        val remaining = request.users.filterTo(linkedSetOf()) { it !in addressed && eligible(it) }
        if (remaining.isEmpty()) return null
        addressed = addressed + remaining
        try {
            return sending.withLock {
                val pages = withContext(Dispatchers.Default) { request.copy(users = remaining).invitationPages() }
                for (page in pages) {
                    currentCoroutineContext().ensureActive()
                    val targets = page.users.filterTo(linkedSetOf()) { it in addressed && eligible(it) }
                    if (targets.isEmpty()) continue
                    val accepted = try {
                        send(page.copy(users = targets))
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        false
                    }
                    if (accepted) remaining.removeAll(targets)
                }
                remaining.isEmpty()
            }
        } finally {
            if (remaining.isNotEmpty()) addressed = addressed - remaining
        }
    }
}
