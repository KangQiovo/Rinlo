package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.GroupMember
import io.github.kangqiovo.rinlo.chat.GroupRole
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.chat.RoomDirectory
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

data class ChatShareTargetsUiState(
    val requestId: Long,
    val fileNames: List<String>,
    val sending: Boolean = false,
    val completedRoomIds: Set<String> = emptySet(),
    val failedRoomIds: Set<String> = emptySet(),
    val forwarding: Boolean = false,
    val unconfirmedRoomIds: Set<String> = emptySet(),
    val queuedCounts: Map<String, Int> = emptyMap(),
    val stopped: Boolean = false,
    val preparingTotal: Int = 0,
    val inspected: Int = 0,
    val sharedText: Boolean = false,
    val boundRoomPeers: Map<String, String> = emptyMap(),
    val requestedRoomIds: Set<String> = emptySet(),
) {
    /** In-memory receipts only. Never put peer IDs or pending files into saved instance state. */
    val pendingSelection: Map<String, String> get() = boundRoomPeers.filterKeys {
        it in requestedRoomIds && it !in completedRoomIds && it !in unconfirmedRoomIds
    }
    val settled: Boolean get() = boundRoomPeers.isNotEmpty() &&
        boundRoomPeers.keys.all { it in completedRoomIds || it in unconfirmedRoomIds }

    /** Reject an entire stale confirmation. Never silently change the list the user reviewed. */
    fun canSubmit(roomIds: Set<String>): Boolean =
        !sending && preparingTotal == 0 && !settled && roomIds.isNotEmpty() &&
            roomIds.none { it in completedRoomIds || it in unconfirmedRoomIds }

    /** File shares target people. Keep the latest eligible conversation and its matching identity together. */
    fun destinations(rooms: List<DirectRoom>, selected: Set<String> = emptySet()): List<DirectRoom> {
        if (forwarding) return rooms.filter { it.membership == DirectMembership.JOINED }
        val retained = buildSet {
            addAll(selected)
            addAll(boundRoomPeers.keys)
            addAll(queuedCounts.keys)
            addAll(failedRoomIds)
            addAll(unconfirmedRoomIds)
        }
        val pinned = boundRoomPeers.entries.associate { it.value to it.key }
        // Deduplicate before sorting. An explicit selection or receipt must keep its
        // original room even when another conversation with that peer becomes newer.
        val byPeer = linkedMapOf<String, DirectRoom>()
        for (room in rooms) {
            if (room.membership != DirectMembership.JOINED || room.group != null || room.peerId.isBlank() ||
                boundRoomPeers[room.id]?.let { it != room.peerId } == true ||
                pinned[room.peerId]?.let { it != room.id } == true
            ) continue
            val prior = byPeer[room.peerId]
            val preferred = when {
                prior == null -> true
                (room.id in retained) != (prior.id in retained) -> room.id in retained
                else -> (room.lastActivityAt ?: Long.MIN_VALUE) > (prior.lastActivityAt ?: Long.MIN_VALUE)
            }
            if (preferred) byPeer[room.peerId] = room
        }
        return byPeer.values.sortedWith(compareByDescending<DirectRoom> { it.lastActivityAt ?: Long.MIN_VALUE }
            .thenByDescending { it.id in retained })
    }

    override fun toString(): String = "ChatShareTargetsUiState(sending=$sending)"
}

internal fun List<DirectRoom>.availableDestinations(): List<DirectRoom> =
    filter { it.membership == DirectMembership.JOINED }
        .sortedByDescending { it.lastActivityAt ?: Long.MIN_VALUE }

@Composable
internal fun ChatShareTargetsPage(
    state: ChatShareTargetsUiState,
    rooms: List<DirectRoom>,
    onConfirm: (Set<String>) -> Unit,
    onDone: () -> Unit,
    topPadding: Dp,
    fromPreview: Boolean = false,
    contactCard: DirectContactCard? = null,
) {
    var query by rememberSaveable(state.requestId) { mutableStateOf("") }
    var selection by remember(state.requestId) { mutableStateOf(state.pendingSelection) }
    var confirming by remember(state.requestId) { mutableStateOf<Set<String>?>(null) }
    val destinations = if (fromPreview) {
        remember(rooms) { rooms.availableDestinations() }
    } else {
        // Active batches pin all recipients. Per-file progress must not re-sort the entire address book.
        val unboundReceipts = if (state.forwarding || state.boundRoomPeers.isNotEmpty()) emptySet()
            else state.queuedCounts.keys + state.failedRoomIds + state.unconfirmedRoomIds
        // Selecting visible rows cannot change which conversation is the latest one.
        // Re-resolve only if a directory update displaced an explicitly selected DM.
        val recent = remember(rooms, state.forwarding, state.boundRoomPeers, unboundReceipts) {
            state.destinations(rooms)
        }
        val visibleIds = remember(recent) { recent.mapTo(hashSetOf(), DirectRoom::id) }
        remember(rooms, selection, recent, state.forwarding, state.boundRoomPeers, unboundReceipts) {
            if (state.forwarding || visibleIds.containsAll(selection.keys)) recent
            else state.destinations(rooms, selection.keys)
        }
    }
    val unavailable = remember(state.completedRoomIds, state.unconfirmedRoomIds) {
        state.completedRoomIds + state.unconfirmedRoomIds
    }
    val selected = remember(destinations, selection, unavailable) {
        destinations.asSequence().filter { selection[it.id] == it.peerId && it.id !in unavailable }
            .mapTo(linkedSetOf(), DirectRoom::id)
    }
    val done = selected.isEmpty() && unavailable.isNotEmpty()
    val retry = selected.isNotEmpty() && selected.all { it in state.boundRoomPeers }
    val mayStop = state.sending
    val matching = remember(destinations, query) { destinations.matchingDestinations(query) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item("attachment-heading") {
            AppSectionTitle(stringResource(when {
                contactCard != null -> Res.string.chat_contact_card
                state.sharedText -> Res.string.chat_share_text
                else -> Res.string.chat_shared_files
            }))
        }
        if (state.preparingTotal > 0) item("inspecting") {
            AppText(stringResource(Res.string.chat_share_inspecting, state.inspected, state.preparingTotal))
            AppProgress(Modifier.fillMaxWidth())
        }
        items(state.fileNames.size, key = { "file:$it" }) { index ->
            AppCard(Modifier.fillMaxWidth()) {
                if (contactCard != null) ContactCardBubble(contactCard, onOpen = null)
                else if (state.sharedText) AppText(state.fileNames[index], modifier = Modifier.padding(16.dp))
                else AppListItem(state.fileNames[index], summary = "", compact = true)
            }
        }
        item("selection") {
            AppButton(
                label = when {
                    mayStop -> stringResource(Res.string.chat_share_stop)
                    done -> stringResource(Res.string.chat_forward_done)
                    selected.isEmpty() -> stringResource(Res.string.chat_send)
                    retry -> stringResource(Res.string.chat_share_retry_pending)
                    else -> shareCount(selected.size)
                },
                onClick = { if (mayStop || done) onDone() else confirming = selected },
                modifier = Modifier.fillMaxWidth(),
                enabled = mayStop || (!state.sending && state.preparingTotal == 0 && (done || selected.isNotEmpty())),
            )
            if (state.sending) {
                if (state.requestedRoomIds.isNotEmpty()) {
                    val processed = state.requestedRoomIds.count {
                        it in state.completedRoomIds || it in state.failedRoomIds || it in state.unconfirmedRoomIds
                    }
                    AppText(stringResource(Res.string.share_recipients_progress, processed, state.requestedRoomIds.size),
                        style = RinloType.detail, color = LocalRinloColors.current.muted)
                }
                AppProgress(Modifier.fillMaxWidth())
            }
        }
        if (state.stopped) item("stopped") {
            AppText(stringResource(Res.string.chat_share_stopped), style = RinloType.detail)
        }
        if (state.unconfirmedRoomIds.isNotEmpty()) item("check-chat") {
            AppText(stringResource(Res.string.chat_share_check_chat), style = RinloType.detail)
        }
        chatDestinationOptions(
            destinations, matching, query, { query = it }, selected, !state.sending && !state.settled,
            completed = state.completedRoomIds, failed = state.failedRoomIds,
            confirmedForwards = state.forwarding, unconfirmed = state.unconfirmedRoomIds,
            queuedCounts = state.queuedCounts, fileCount = state.fileNames.size,
            onScope = { ids, add ->
                selection = if (add) buildMap {
                    putAll(selection)
                    for (room in matching) if (room.id in ids) put(room.id, room.peerId)
                } else selection - ids
            },
        ) { id ->
            val peer = destinations.first { it.id == id }.peerId
            selection = if (selection[id] == peer) selection - id else selection + (id to peer)
        }
    }
    RinloDialog(
        show = confirming == selected && selected.isNotEmpty() && !state.sending,
        placement = if (fromPreview || state.forwarding) DialogPlacement.Bottom else null,
        dismissOnOutside = false,
        onDismiss = { confirming = null },
        title = stringResource(Res.string.chat_share_confirm),
        summary = shareCount(selected.size),
        scrollContent = true,
        renderInRootScaffold = !fromPreview,
    ) {
        if (selected.isNotEmpty()) {
            if (contactCard != null) ContactCardBubble(contactCard, onOpen = null)
            val reviewed = remember(destinations, selected) { destinations.filter { it.id in selected } }
            LazyColumn(Modifier.heightIn(max = 180.dp)) {
                items(reviewed, key = DirectRoom::id) { room ->
                    ChatDestinationRow(room, selected = true, enabled = false,
                        queued = state.queuedCounts[room.id] ?: 0, fileCount = state.fileNames.size, onClick = {})
                }
            }
        }
        RinloDialogAction(stringResource(Res.string.chat_send), {
            val approved = confirming
            confirming = null
            if (approved == selected && state.canSubmit(selected)) onConfirm(selected)
        }, primary = true, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { confirming = null }, modifier = Modifier.fillMaxWidth())
    }
}

/** Retained for one visit. Neither a large recipient set nor the draft enters saved instance state. */
internal class GroupCreationDraft(initialPeerId: String?) {
    var name by mutableStateOf("")
    var query by mutableStateOf("")
    var peers by mutableStateOf(setOfNotNull(initialPeerId))
    var changed by mutableStateOf(false)
}

@Composable
internal fun GroupCreationPage(
    rooms: List<DirectRoom>,
    busy: Boolean,
    onCreate: (String, Set<String>) -> Unit,
    topPadding: Dp,
    ownId: String,
    directory: RoomDirectory,
    draft: GroupCreationDraft,
) {
    val focus = LocalFocusManager.current
    val contacts = remember(rooms, ownId) { rooms.groupContacts(ownId) }
    val eligible = remember(contacts) { contacts.mapTo(hashSetOf(), DirectRoom::peerId) }
    val query = draft.query
    val matching = remember(contacts, query) { contacts.matchingDestinations(query) }
    val selected = draft.peers
    val ready = directory == RoomDirectory.READY
    // Only a complete directory can revoke a selection. A different joined DM with the
    // same peer is still eligible, but a departed peer must be explicitly selected again.
    val peers = remember(selected, eligible, ready) {
        if (!ready || eligible.containsAll(selected)) selected else selected.intersect(eligible)
    }
    if (peers.size != selected.size) SideEffect {
        if (draft.peers == selected) {
            draft.peers = peers
            draft.changed = true
        }
    }
    val editable = ready && !busy && peers.size == selected.size && !draft.changed
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item("group-name") {
            AppField(draft.name, { value ->
                val points = value.indices.count { position ->
                    !value[position].isLowSurrogate() || position == 0 || !value[position - 1].isHighSurrogate()
                }
                if (points <= 80) draft.name = value
            }, stringResource(Res.string.group_name),
                modifier = Modifier.fillMaxWidth(), enabled = !busy)
        }
        item("create") {
            AppButton(
                stringResource(Res.string.group_create),
                onClick = {
                    if (editable && !draft.changed && draft.peers == peers && peers.isNotEmpty() && draft.name.isNotBlank()) {
                        focus.clearFocus()
                        onCreate(draft.name.trim(), peers)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = editable && draft.name.isNotBlank() && peers.isNotEmpty(),
            )
            if (busy) {
                AppText(stringResource(Res.string.group_creating_for_contacts, peers.size), style = RinloType.detail)
                AppProgress(Modifier.fillMaxWidth())
            }
        }
        if (!ready) item("loading") { DirectoryStatus(directory) }
        else chatDestinationOptions(contacts, matching, query, { draft.query = it }, peers, editable,
            selectionKey = DirectRoom::peerId,
            onScope = { ids, add -> draft.peers = draft.peers.withRecipientScope(ids, add) },
        ) { peer ->
            draft.peers = if (peer in draft.peers) draft.peers - peer else draft.peers + peer
        }
    }
    if (draft.changed && !busy) {
        val dismiss = { draft.changed = false }
        RinloDialog(show = true, onDismiss = dismiss, title = stringResource(Res.string.group_create),
            summary = stringResource(Res.string.group_invite_batch_changed), translucentGlass = true) {
            RinloDialogAction(stringResource(Res.string.dismiss), dismiss, primary = true, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun GroupMembersPage(
    group: GroupRoster?,
    room: DirectRoom?,
    busy: Boolean,
    onPickAvatar: ((String) -> Unit)?,
    onRemoveAvatar: ((String) -> Unit)?,
    topPadding: Dp,
) {
    var confirming by rememberSaveable(room?.id) { mutableStateOf(false) }
    val canChange = group?.canChangeAvatar == true && room != null && group.roomId == room.id
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (room != null) item("group-avatar") {
            SettingsGroup {
                SettingsRow(
                    title = stringResource(Res.string.group_avatar),
                    leading = { RoomIdentityAvatar(room) },
                    enabled = !busy,
                    showArrow = canChange && onPickAvatar != null,
                    value = if (canChange && onPickAvatar != null) stringResource(Res.string.avatar_choose) else null,
                    onClick = onPickAvatar?.takeIf { canChange }?.let { pick -> { pick(room.id) } },
                )
                if (canChange && onRemoveAvatar != null && room.peerAvatarUrl != null) {
                    SettingsRow(
                        title = stringResource(Res.string.group_avatar_remove),
                        icon = SettingsIcon.RESET,
                        destructive = true,
                        enabled = !busy,
                        showArrow = false,
                        onClick = { confirming = true },
                    )
                }
            }
        }
        if (group == null) {
            item("members-loading") { AppProgress(Modifier.fillMaxWidth()) }
        } else if (group.members.isEmpty()) {
            item("members-empty") { AppText(stringResource(Res.string.group_no_members), style = RinloType.detail) }
        } else {
            items(group.members, key = GroupMember::userId) { member ->
                val label = accountDisplayName(member.displayName, member.userId)
                val role = stringResource(when (member.role) {
                    GroupRole.OWNER -> Res.string.group_owner
                    GroupRole.ADMIN -> Res.string.group_admin
                    GroupRole.MEMBER -> Res.string.group_member
                })
                val membership = if (member.membership == DirectMembership.INVITED) stringResource(Res.string.group_pending) else null
                AppCard(Modifier.fillMaxWidth()) {
                    AppListItem(label, listOfNotNull(role, membership).joinToString(" | "),
                        leading = { IdentityAvatar(label, location = member.avatarUrl, lookupUserId = member.userId) })
                }
            }
        }
    }
    RinloDialog(
        show = confirming && canChange && !busy && room?.peerAvatarUrl != null,
        onDismiss = { confirming = false },
        title = stringResource(Res.string.group_avatar_remove),
        summary = stringResource(Res.string.group_avatar_remove_confirm),
    ) {
        RinloDialogAction(stringResource(Res.string.group_avatar_remove), {
            confirming = false
            room?.let { onRemoveAvatar?.invoke(it.id) }
        }, destructive = true, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { confirming = false }, modifier = Modifier.fillMaxWidth())
    }
}

internal fun List<DirectRoom>.matchingDestinations(query: String): List<DirectRoom> {
    val needle = query.trim()
    if (needle.isEmpty()) return this
    return filter { room ->
        room.destinationDisplayName().contains(needle, ignoreCase = true) ||
            visibleAccountNumber(room.peerId)?.contains(needle) == true
    }
}

private fun LazyListScope.chatDestinationOptions(
    rooms: List<DirectRoom>,
    matching: List<DirectRoom>,
    query: String,
    onQuery: (String) -> Unit,
    selected: Set<String>,
    enabled: Boolean,
    completed: Set<String> = emptySet(),
    failed: Set<String> = emptySet(),
    confirmedForwards: Boolean = false,
    unconfirmed: Set<String> = emptySet(),
    queuedCounts: Map<String, Int> = emptyMap(),
    fileCount: Int = 0,
    selectionKey: (DirectRoom) -> String = DirectRoom::id,
    onScope: (Set<String>, Boolean) -> Unit,
    onToggle: (String) -> Unit,
) {
    item("destination-heading") { AppSectionTitle(stringResource(Res.string.chat_recent_contacts)) }
    if (rooms.isEmpty()) {
        item("destination-empty") { AppText(stringResource(Res.string.chat_no_available_contacts), style = RinloType.detail) }
        return
    }
    item("destination-search") {
        AppSearchField(query, onQuery, stringResource(Res.string.chat_find_recipients), modifier = Modifier.fillMaxWidth())
    }
    if (matching.isNotEmpty() && enabled) item("destination-all") {
        // An uncertain delivery may need explicit verification. Never retry it via select all.
        val scope = remember(matching, completed, unconfirmed, selectionKey) {
            matching.asSequence().filterNot { it.id in completed || it.id in unconfirmed }.map(selectionKey).toSet()
        }
        if (scope.isNotEmpty()) AppCard(Modifier.fillMaxWidth()) {
            RecipientSelectionRow(scope, selected, query.isNotBlank(), enabled) { add -> onScope(scope, add) }
        }
    }
    if (matching.isEmpty()) item("destination-no-results") {
        AppText(stringResource(Res.string.home_no_matching_contacts), style = RinloType.detail)
    }
    items(matching, key = { "destination:${selectionKey(it)}" }) { room ->
        val key = selectionKey(room)
        AppCard(Modifier.fillMaxWidth()) {
            ChatDestinationRow(
                room, key in selected, enabled && room.id !in completed && room.id !in unconfirmed,
                completed = room.id in completed, failed = room.id in failed,
                confirmedForward = confirmedForwards, unconfirmed = room.id in unconfirmed,
                queued = queuedCounts[room.id] ?: 0, fileCount = fileCount,
                onClick = { onToggle(key) },
            )
        }
    }
}

@Composable
internal fun ChatDestinationRow(
    room: DirectRoom,
    selected: Boolean,
    enabled: Boolean,
    completed: Boolean = false,
    failed: Boolean = false,
    confirmedForward: Boolean = false,
    unconfirmed: Boolean = false,
    queued: Int = 0,
    fileCount: Int = 0,
    onClick: () -> Unit,
) {
    val label = room.destinationDisplayName()
    val identity = when {
        room.group != null -> groupRoomLabel(room)
        room.isSelf -> null
        else -> visibleAccountNumber(room.peerId)?.takeUnless { it == label }
    }
    val outcome = when {
        completed -> stringResource(if (confirmedForward) Res.string.chat_forward_confirmed else Res.string.chat_share_delivered)
        unconfirmed -> stringResource(Res.string.chat_forward_unconfirmed)
        failed -> stringResource(Res.string.chat_send_failed)
        else -> null
    }
    val progress = if (queued in 1 until fileCount) stringResource(Res.string.chat_share_queued_count, queued, fileCount) else null
    AppListItem(
        title = label,
        summary = listOfNotNull(identity, progress, outcome).joinToString(" | "),
        leading = { RoomIdentityAvatar(room) },
        trailing = if (completed || unconfirmed) null else ({ MomentsChoiceIndicator(selected, multiple = true) }),
        onClick = onClick.takeIf { enabled },
        compact = true,
    )
}

private fun DirectRoom.destinationDisplayName(): String =
    if (group == null) accountDisplayName(label, peerId) else label

@Composable
internal fun RoomIdentityAvatar(room: DirectRoom, size: Dp = 40.dp) {
    IdentityAvatar(room.destinationDisplayName(), size = size, location = room.peerAvatarUrl,
        lookupUserId = room.peerId.takeIf { it.isNotBlank() && !room.peerProfileKnown })
}

@Composable
internal fun groupRoomLabel(room: DirectRoom): String {
    val size = room.group?.memberCount
    return if (size == null) stringResource(Res.string.group_chat)
    else pluralStringResource(Res.plurals.group_member_count, size, size)
}

@Composable
internal fun shareCount(count: Int): String = pluralStringResource(Res.plurals.chat_share_selection, count, count)
