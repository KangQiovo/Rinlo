package io.github.kangqiovo.rinlo

import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.AutoReplyPrefix
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.AgentDraft
import io.github.kangqiovo.rinlo.ui.AgentMessaging
import io.github.kangqiovo.rinlo.ui.AgentRecipient
import io.github.kangqiovo.rinlo.ui.HomeRoute
import io.github.kangqiovo.rinlo.ui.RinloAction
import io.github.kangqiovo.rinlo.ui.RinloAction.*
import io.github.kangqiovo.rinlo.ui.RinloAgent
import io.github.kangqiovo.rinlo.ui.RinloAppearance
import io.github.kangqiovo.rinlo.ui.RinloNavigationStyle
import io.github.kangqiovo.rinlo.ui.RinloTextSize
import io.github.kangqiovo.rinlo.ui.RinloThemeMode
import java.util.Collections
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The only effects available to a reviewed command. No string destinations or system intents. */
internal data class RinloChange(val appearance: RinloAppearance, val page: HomeRoute?)

internal fun reviewedChange(actions: List<RinloAction>, current: RinloAppearance): RinloChange? {
    if (!validAgentPlan(actions)) return null
    var next = current
    for (action in actions) when (action) {
        THEME_DARK -> next = next.copy(theme = RinloThemeMode.DARK)
        THEME_LIGHT -> next = next.copy(theme = RinloThemeMode.LIGHT)
        THEME_SYSTEM -> next = next.copy(theme = RinloThemeMode.SYSTEM)
        GLASS_ON -> next = next.copy(navigationStyle = RinloNavigationStyle.GLASS)
        GLASS_OFF -> next = next.copy(navigationStyle = RinloNavigationStyle.STANDARD)
        TEXT_SYSTEM -> next = next.copy(textSize = RinloTextSize.SYSTEM)
        TEXT_LARGE -> next = next.copy(textSize = RinloTextSize.LARGE)
        TEXT_EXTRA_LARGE -> next = next.copy(textSize = RinloTextSize.EXTRA_LARGE)
        COMPACT_ON -> next = next.copy(compact = true)
        COMPACT_OFF -> next = next.copy(compact = false)
        SEAMLESS_ON -> next = next.copy(seamlessNavigation = true)
        SEAMLESS_OFF -> next = next.copy(seamlessNavigation = false)
        else -> if (action.page == null) return null
    }
    return RinloChange(next, actions.last().page)
}

/** The provider never sees the directory, room IDs or selection. No fuzzy matching or new rooms. */
internal class AgentOutbox(
    private val rooms: () -> List<DirectRoom>,
    private val contactAction: (RinloAction, DirectRoom) -> Boolean = { _, _ -> false },
    private val enqueue: suspend (String, String, String, () -> Boolean) -> Boolean,
) {
    private class Target(val room: String, val peer: String, val person: AgentRecipient)
    private fun personName(row: DirectRoom, uid: String) =
        row.label.trim().takeIf { !it.startsWith("@") && safeMessageText(it) } ?: uid

    private fun joinedContacts() = rooms().asSequence()
        .filter { it.membership == DirectMembership.JOINED && it.group == null && !it.isSelf }

    private fun targets(target: String, uidOnly: Boolean = false): List<Target> = joinedContacts()
        .mapNotNull { row ->
            val uid = row.peerId.removePrefix("@").substringBefore(':')
            if (uid.isBlank() || !safeMessageText(uid)) return@mapNotNull null
            val name = personName(row, uid)
            if (!uid.equals(target, true) && (uidOnly || !name.equals(target, true))) return@mapNotNull null
            Target(row.id, row.peerId, AgentRecipient(name, uid))
        }.distinctBy { it.peer }.toList()

    fun match(request: AgentContactRequest): Review {
        require(request.action.requiresContact && request.action != DRAFT_MESSAGE)
        val choices = targets(request.target, request.uidOnly)
        return Review(AgentDraft(choices.map { it.person }, "")) submit@ { selected, body, current ->
            if (body.isNotEmpty() || !current()) return@submit false
            val match = choices.singleOrNull { it.person === selected } ?: return@submit false
            // Resolve again at the boundary, never retarget after a rename, removal or room change.
            val room = rooms().singleOrNull {
                it.id == match.room && it.peerId == match.peer && it.membership == DirectMembership.JOINED &&
                    it.group == null && !it.isSelf && personName(it, selected.uid) == selected.name
            } ?: return@submit false
            current() && contactAction(request.action, room)
        }
    }

    fun match(command: String, request: MessageRequest): Review {
        val address = reviewedMessageTarget(command, request.target, joinedContacts().map { it.label.trim() })
        val choices = address?.let { targets(it.target, it.uidOnly) }.orEmpty()
        val draft = AgentDraft(choices.map { it.person }, request.body.removePrefix(AutoReplyPrefix).trim())
        return Review(draft) submit@ { selected, body, current ->
            val match = choices.singleOrNull { it.person === selected } ?: return@submit false
            fun stillJoined() = current() && address != null && targets(address.target, address.uidOnly).any {
                it.room == match.room && it.peer == match.peer && it.person.name == selected.name
            }
            val clean = body.trim().removePrefix(AutoReplyPrefix).trim()
            if (!safeMessageText(clean) || clean.encodeToByteArray().size > 16_384 || !stillJoined()) return@submit false
            enqueue(match.room, match.peer, clean, ::stillJoined)
        }
    }

    class Review(val draft: AgentDraft, val submit: suspend (AgentRecipient, String, () -> Boolean) -> Boolean)
}

/** Main-thread only. A plan belongs to one foreground visit, account and provider generation. */
internal class RinloAgentSession(
    private val current: () -> Boolean,
    private val propose: suspend (String) -> AgentPlan,
    private val commit: (List<RinloAction>) -> Boolean,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val outbox: AgentOutbox? = null,
) {
    private var active = true
    private var revision = 0L
    private var pending: List<RinloAction>? = null
    private var presentedAt = 0L
    private var contactReview: AgentOutbox.Review? = null
    val ui = RinloAgent(::plan, ::execute, ::discard, outbox?.let {
        AgentMessaging({ if (pending === it) contactReview?.draft else null }, ::send)
    })

    fun close() {
        active = false
        discard()
    }

    private fun discard() {
        revision++
        pending = null
        contactReview = null
    }

    private suspend fun plan(command: String): List<RinloAction> {
        discard()
        val ticket = revision
        if (!active || !current() || command.isBlank() || command.length > 500) return emptyList()
        currentCoroutineContext().ensureActive()
        val contact = parseAgentContact(command)
        val proposal = if (contact == null) propose(command) else AgentPlan(listOf(contact.action))
        val actions = Collections.unmodifiableList(ArrayList(proposal.actions))
        currentCoroutineContext().ensureActive()
        if (!active || ticket != revision || !current()) return emptyList()
        val request = proposal.message
        if (contact != null) {
            contactReview = outbox?.match(contact) ?: return emptyList()
        } else if (request != null) {
            if (actions != listOf(DRAFT_MESSAGE)) return emptyList()
            contactReview = outbox?.match(command, request) ?: return emptyList()
        } else if (!validAgentPlan(actions)) return emptyList()
        presentedAt = now()
        pending = actions
        return actions
    }

    private suspend fun send(actions: List<RinloAction>, selected: AgentRecipient, body: String): Boolean {
        if (pending !== actions) return false
        val review = contactReview ?: return false
        pending = null
        contactReview = null
        val ticket = revision
        currentCoroutineContext().ensureActive()
        return review.submit(selected, body) {
            active && ticket == revision && current() && now() - presentedAt in 0L..120_000L
        }
    }

    private fun execute(actions: List<RinloAction>): Boolean {
        if (pending !== actions || contactReview != null) return false
        pending = null
        return active && current() && now() - presentedAt in 0L..120_000L &&
            validAgentPlan(actions) && commit(actions)
    }
}
