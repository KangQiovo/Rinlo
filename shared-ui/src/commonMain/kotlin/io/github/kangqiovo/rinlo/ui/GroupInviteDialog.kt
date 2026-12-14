package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.jetbrains.compose.resources.stringResource

private enum class InviteResult { SENT, UNKNOWN, SKIPPED }

/** Bind each selected user to the original accepted DM. A renamed contact stays selectable,
 * but a different relationship, conflicting room ID or stale roster cannot inherit consent. */
private fun invitees(
    room: DirectRoom, roster: GroupRoster?, ownId: String, rooms: List<DirectRoom>,
    preferred: Map<String, String>,
): List<DirectRoom>? {
    if (room.membership != DirectMembership.JOINED || roster == null || roster.roomId != room.id ||
        !roster.canInvite || room.group?.role != roster.ownRole || roster.ownRole == GroupRole.MEMBER ||
        roster.joinedSelf(ownId) == null || ownId.isBlank()) return null
    val existing = roster.members.mapTo(hashSetOf(), GroupMember::userId)
    if (existing.size != roster.members.size) return null
    return rooms.groupContacts(ownId, existing, room.id, preferred)
}

@Composable
internal fun GroupInviteDialog(
    room: DirectRoom, roster: GroupRoster?, ownId: String, rooms: List<DirectRoom>,
    busy: Boolean, sender: GroupInviteSender, dismiss: () -> Unit,
) {
    var selected by remember { mutableStateOf(emptyMap<String, String>()) }
    val candidates = remember(room, roster, ownId, rooms, selected) {
        invitees(room, roster, ownId, rooms, selected)
    }
    val eligible = remember(candidates) { candidates.orEmpty().associate { it.peerId to it.id } }
    val latest by rememberUpdatedState(eligible)
    val blocked by rememberUpdatedState(busy)
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var review by remember { mutableStateOf<List<DirectRoom>?>(null) }
    var changed by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    val results = remember { mutableStateMapOf<String, InviteResult>() }
    val current = remember(eligible, selected) { selected.filter { (user, id) -> eligible[user] == id } }
    LaunchedEffect(current, selected, submitted) {
        if (!submitted && current.size != selected.size) {
            changed = true
            review = null
            selected = current
        }
    }
    val back: () -> Unit = {
        if (!running) {
            if (!submitted && review != null) review = null else dismiss()
        }
    }
    RinloDialog(show = true, onDismiss = back, title = stringResource(Res.string.group_settings_invite),
        placement = DialogPlacement.Bottom, dismissOnOutside = false, translucentGlass = true, scrollContent = true) {
        val pending = review
        if (pending == null) {
            val matching = remember(candidates, query) { candidates.orEmpty().matchingDestinations(query) }
            val ids = remember(matching) { matching.mapTo(linkedSetOf(), DirectRoom::peerId) }
            if (changed || candidates == null) AppText(stringResource(Res.string.group_invite_batch_changed),
                style = RinloType.detail, color = LocalRinloColors.current.error)
            if (!candidates.isNullOrEmpty()) {
                AppSearchField(query, { query = it }, stringResource(Res.string.group_settings_search), Modifier.fillMaxWidth())
                RecipientSelectionRow(ids, current.keys, query.isNotBlank(), !busy) { add ->
                    selected = if (!add) current - ids else buildMap {
                        putAll(current)
                        for (person in matching) put(person.peerId, person.id)
                    }
                }
            }
            if (matching.isEmpty() && candidates != null) AppText(stringResource(
                if (candidates.isEmpty()) Res.string.group_settings_no_invites else Res.string.home_no_matching_contacts))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                items(matching, key = DirectRoom::peerId) { person ->
                    ChatDestinationRow(person, person.peerId in current, !busy) {
                        selected = if (person.peerId in current) current - person.peerId else current + (person.peerId to person.id)
                    }
                }
            }
            RinloDialogAction(stringResource(Res.string.group_invite_batch_review, current.size), {
                if (!blocked && current.isNotEmpty() && current == selected) {
                    focus.clearFocus()
                    changed = false
                    review = candidates.orEmpty().filter { selected[it.peerId] == it.id }
                }
            }, enabled = !busy && current.isNotEmpty() && current == selected, primary = true, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.dismiss), back, modifier = Modifier.fillMaxWidth())
        } else {
            if (!submitted) AppText(stringResource(Res.string.group_invite_batch_confirm, pending.size, room.label))
            else if (running) {
                AppText(stringResource(Res.string.share_recipients_progress, results.size, pending.size))
                AppProgress(Modifier.fillMaxWidth())
            } else AppText(stringResource(Res.string.group_invite_batch_result,
                results.values.count { it == InviteResult.SENT }, results.values.count { it == InviteResult.UNKNOWN },
                pending.size - results.size + results.values.count { it == InviteResult.SKIPPED }))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 248.dp)) {
                items(pending, key = DirectRoom::peerId) { person ->
                    val name = accountDisplayName(person.label, person.peerId)
                    val status = if (!submitted) null else when (results[person.peerId]) {
                        InviteResult.SENT -> Res.string.group_invite_batch_sent
                        InviteResult.UNKNOWN -> Res.string.group_invite_batch_unknown
                        InviteResult.SKIPPED -> Res.string.group_invite_batch_skipped
                        null -> if (running) Res.string.group_invite_batch_pending else Res.string.group_invite_batch_skipped
                    }
                    AppListItem(name, listOfNotNull(accountDisplayName(null, person.peerId),
                        status?.let { stringResource(it) }).joinToString(" | "),
                        leading = { RoomIdentityAvatar(person, 36.dp) }, compact = true)
                }
            }
            if (!submitted) {
                RinloDialogAction(stringResource(Res.string.group_settings_confirm_invite), send@{
                    if (submitted || blocked || review !== pending ||
                        pending.any { latest[it.peerId] != it.id }) return@send
                    submitted = true
                    running = true
                    scope.launch {
                        try {
                            coroutineScope {
                                // Two in-flight requests at most. Never retry an ambiguous server response.
                                repeat(minOf(2, pending.size)) { offset ->
                                    launch {
                                        for (index in offset until pending.size step 2) {
                                            yield()
                                            // Leave unstarted rows implicit instead of posting a UI write for every skipped contact.
                                            if (stopping) break
                                            val person = pending[index]
                                            val user = person.peerId
                                            results[user] = if (blocked || latest[user] != person.id) {
                                                InviteResult.SKIPPED
                                            } else try {
                                                when (withTimeoutOrNull(20_000) { sender.send(ownId, room.id, person.id, user) }) {
                                                    true -> InviteResult.SENT
                                                    false -> InviteResult.SKIPPED
                                                    null -> InviteResult.UNKNOWN
                                                }
                                            } catch (_: Exception) {
                                                currentCoroutineContext().ensureActive()
                                                InviteResult.UNKNOWN
                                            }
                                        }
                                    }
                                }
                            }
                        } finally {
                            running = false
                        }
                    }
                }, enabled = !busy && current == selected, primary = true, modifier = Modifier.fillMaxWidth())
                RinloDialogAction(stringResource(Res.string.nickname_cancel), back, modifier = Modifier.fillMaxWidth())
            } else if (running) {
                RinloDialogAction(stringResource(Res.string.group_invite_batch_stop), { stopping = true },
                    enabled = !stopping, modifier = Modifier.fillMaxWidth())
            } else RinloDialogAction(stringResource(Res.string.chat_forward_done), back, primary = true, modifier = Modifier.fillMaxWidth())
        }
    }
}
