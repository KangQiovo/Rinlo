package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.GroupInboxSnapshot
import io.github.kangqiovo.rinlo.chat.isPendingDirectInvitation
import io.github.kangqiovo.rinlo.chat.samePendingInvitation
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.jetbrains.compose.resources.stringResource

internal fun DirectRoom.contactDisplayName(ownLabel: String): String = when {
    isSelf -> ownLabel
    group == null -> accountDisplayName(label, peerId)
    else -> label
}

@Composable
internal expect fun ContactRequestBadge(count: Int)

@Composable
internal fun ContactRequestsPage(
    rooms: List<DirectRoom>,
    ownLabel: String,
    ownAvatar: String?,
    busy: Boolean,
    onAccept: (String) -> Unit,
    onDecline: (String) -> Unit,
    topPadding: Dp,
    refreshInvitation: (suspend (DirectRoom) -> DirectRoom)?,
    applications: List<DirectRoom>,
    reviewSnapshot: GroupInboxSnapshot?,
    onReviewsViewed: (GroupInboxSnapshot) -> Unit,
    initialGroups: Boolean?,
    reviewGroup: (String) -> Unit,
    refreshingGroups: Boolean,
    groupRefreshFailed: Boolean,
    refreshGroups: (() -> Unit)?,
) {
    val (friends, groups) = remember(rooms) {
        rooms.filter { it.membership == DirectMembership.INVITED || it.membership == DirectMembership.WAITING }
            .partition { it.group == null }
    }
    val incomingFriends = friends.count { it.membership == DirectMembership.INVITED }
    val incomingGroups = groups.count { it.membership == DirectMembership.INVITED } + applications.size
    val window = LocalWindowInfo.current
    val reportViewed by rememberUpdatedState(onReviewsViewed)
    ContactInboxPager(
        topPadding, initialGroups ?: (incomingFriends == 0 && (incomingGroups > 0 || friends.isEmpty() && groups.isNotEmpty())),
        friendTitle = stringResource(Res.string.contact_friend_applications),
        groupTitle = stringResource(Res.string.contact_group_applications),
        friendCount = incomingFriends, groupCount = incomingGroups,
    ) { groupPage, selected ->
        // The pager also composes the neighbour during a swipe. Seeing a badge on
        // Friends or the Contacts tab must not consume the system notification.
        if (groupPage && selected && window.isWindowFocused && reviewSnapshot != null) {
            LaunchedEffect(reviewSnapshot.rooms, reviewSnapshot.revisions) {
                withFrameNanos { }
                if (window.isWindowFocused) reportViewed(reviewSnapshot)
            }
        }
        ContactRequestList(
            if (groupPage) groups else friends, ownLabel, ownAvatar, busy || !selected, onAccept, onDecline,
            refreshInvitation.takeIf { selected && !groupPage },
            if (groupPage) applications else emptyList(), reviewGroup,
            groupPage && refreshingGroups, groupPage && groupRefreshFailed,
            refreshGroups.takeIf { groupPage && selected },
        )
    }
}

@Composable
private fun ContactRequestList(
    rooms: List<DirectRoom>,
    ownLabel: String,
    ownAvatar: String?,
    busy: Boolean,
    onAccept: (String) -> Unit,
    onDecline: (String) -> Unit,
    refreshInvitation: (suspend (DirectRoom) -> DirectRoom)?,
    applications: List<DirectRoom>,
    reviewGroup: (String) -> Unit,
    refreshingGroups: Boolean,
    groupRefreshFailed: Boolean,
    refreshGroups: (() -> Unit)?,
) {
    var declineId by rememberSaveable { mutableStateOf<String?>(null) }
    val incoming = remember(rooms) { rooms.filter { it.membership == DirectMembership.INVITED } }
    val outgoing = remember(rooms) { rooms.filter { it.membership == DirectMembership.WAITING } }
    val pending = remember(incoming, outgoing) {
        (incoming + outgoing).filter { it.isPendingDirectInvitation }.associateBy { it.id }
    }
    val list = rememberLazyListState()
    val visible by remember(list, pending) {
        derivedStateOf {
            list.layoutInfo.visibleItemsInfo.mapNotNull { item -> (item.key as? String)?.let(pending::get) }
        }
    }
    // The invite contains a snapshot. Resolve only visible direct invites, never a whole address book.
    val profiles = remember { mutableStateMapOf<DirectRoom, DirectRoom>() }
    val currentRefresh by rememberUpdatedState(refreshInvitation)
    var refresh by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    val checked = remember(refresh, refreshInvitation != null) { mutableSetOf<DirectRoom>() }
    LaunchedEffect(pending) {
        val active = pending.values.toSet()
        checked.retainAll(active)
        profiles.keys.filterNot(active::contains).forEach { profiles.remove(it) }
    }
    LaunchedEffect(visible, refresh, refreshInvitation != null) {
        try {
            val load = currentRefresh ?: return@LaunchedEffect
            for (room in visible) {
                if (room in checked) continue
                val result = try {
                    load(room)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    room
                }
                ensureActive()
                checked.add(room)
                if (result !== room && result.samePendingInvitation(room)) {
                    profiles[room] = room.copy(label = result.label, peerAvatarUrl = result.peerAvatarUrl,
                        peerProfileKnown = result.peerProfileKnown)
                }
            }
        } finally {
            if (isActive) refreshing = false
        }
    }
    if (groupRefreshFailed && !refreshingGroups && refreshGroups != null) {
        OperationIssueDialog(stringResource(Res.string.group_requests_refresh_failed), retry = refreshGroups)
    }
    AppPullToRefresh(refreshing || refreshingGroups, {
        if (refreshGroups != null) refreshGroups() else {
            refreshing = true
            refresh++
        }
    }, Modifier.fillMaxSize(), 0.dp,
        canRefresh = !busy && (refreshGroups != null || refreshInvitation != null && visible.isNotEmpty())) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (applications.isNotEmpty()) {
                item("group-reviews") { AppSectionTitle(stringResource(Res.string.group_join_inbox)) }
                items(applications, key = { "request-" + it.id }) { group ->
                    AppCard(Modifier.fillMaxWidth()) {
                        SettingsRow(title = group.label, leading = { RoomIdentityAvatar(group, size = 42.dp) },
                            enabled = !busy, onClick = { if (!busy) reviewGroup(group.id) })
                    }
                }
            }
            if (incoming.isNotEmpty()) {
                item("incoming") { AppSectionTitle(stringResource(Res.string.home_received_invitations)) }
                items(incoming, key = DirectRoom::id) { room ->
                    ContactRoomRow(profiles[room] ?: room, ownLabel, ownAvatar, showAccountNumber = true) {
                        ContactRequestActions(busy, onAccept = { onAccept(room.id) }, onDecline = { declineId = room.id })
                    }
                }
            }
            if (outgoing.isNotEmpty()) {
                item("outgoing") { AppSectionTitle(stringResource(Res.string.contact_sent_invitations)) }
                items(outgoing, key = DirectRoom::id) { room ->
                    ContactRoomRow(profiles[room] ?: room, ownLabel, ownAvatar, showAccountNumber = true)
                }
            }
            if (incoming.isEmpty() && outgoing.isEmpty() && applications.isEmpty() && !groupRefreshFailed) item("empty") {
                AppText(stringResource(Res.string.contact_requests_empty), style = RinloType.detail)
            }
        }
    }
    incoming.firstOrNull { it.id == declineId }?.let { room ->
        ConfirmContactDecline((profiles[room] ?: room).contactDisplayName(ownLabel), busy, onDismiss = { declineId = null }) {
            declineId = null
            onDecline(room.id)
        }
    }
}

@Composable
internal fun ContactRoomRow(
    room: DirectRoom,
    ownLabel: String,
    ownAvatar: String?,
    showAccountNumber: Boolean = false,
    friendAlias: String = "",
    presence: RinloPresenceStatus? = null,
    onClick: (() -> Unit)? = null,
    requestActions: (@Composable () -> Unit)? = null,
) {
    val title = room.contactDisplayName(ownLabel)
    val status = when (room.membership) {
        DirectMembership.INVITED -> stringResource(if (room.group == null) Res.string.home_invited_to_chat else Res.string.group_invite_title)
        DirectMembership.WAITING -> stringResource(Res.string.home_awaiting_invite_acceptance)
        DirectMembership.JOINED -> when {
            room.group != null -> groupRoomLabel(room)
            presence != null -> presenceStatusLabel(presence)
            else -> ""
        }
        DirectMembership.ARCHIVED -> stringResource(Res.string.chat_archived_title)
    }
    val account = if (showAccountNumber && room.group == null) {
        (visibleAccountNumber(room.peerId) ?: defaultServerIdentifierLabel(room.peerId)).takeUnless { it == title }.orEmpty()
    } else ""
    val model = presence?.clients?.firstOrNull()?.modelName?.takeIf {
        presence.online && room.group == null && room.membership == DirectMembership.JOINED
    }
    val header = listOf(status, account).filter(String::isNotBlank).joinToString(" | ")
    AppCard(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Two 16 dp insets, the 40 dp avatar and the leading action gap.
            val roomWidth = constraints.maxWidth - with(LocalDensity.current) { 88.dp.roundToPx() }
            val detail = presenceLine(header, model, roomWidth, RinloType.detail)
            val compact = LocalRinloAppearance.current.compact
            if (friendAlias.isNotBlank() && onClick != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().conversationRowAction(onClick)
                        .heightIn(min = if (compact) 56.dp else 64.dp)
                        .padding(horizontal = 16.dp, vertical = if (compact) 8.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PresenceAvatar(presence) { ConversationAvatar(room, ownLabel, ownAvatar) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        FriendNameWithAlias(title, friendAlias)
                        if (detail.isNotBlank()) AppText(detail, style = RinloType.detail,
                            color = LocalRinloColors.current.muted)
                    }
                }
            } else AppListItem(
                title = title,
                summary = detail,
                modifier = Modifier.fillMaxWidth(),
                leading = {
                    PresenceAvatar(presence) {
                        // The visible invitation loader already resolves the avatar with its display name.
                        if (room.isPendingDirectInvitation) IdentityAvatar(title, size = 40.dp, location = room.peerAvatarUrl)
                        else ConversationAvatar(room, ownLabel, ownAvatar)
                    }
                },
                onClick = onClick,
                compact = LocalRinloAppearance.current.compact,
            )
        }
        requestActions?.invoke()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContactRequestActions(busy: Boolean, onAccept: () -> Unit, onDecline: () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AppButton(stringResource(Res.string.chat_ignore_invitation), onDecline, enabled = !busy, primary = false, compact = true)
        AppButton(stringResource(Res.string.chat_accept_invitation), onAccept, enabled = !busy, compact = true)
    }
}

@Composable
internal fun ConfirmContactDecline(name: String, busy: Boolean, onDismiss: () -> Unit, onDecline: () -> Unit) {
    RinloDialog(show = true, onDismiss = onDismiss, title = stringResource(Res.string.chat_ignore_confirm), summary = name,
        translucentGlass = true, dismissOnOutside = false) {
        RinloDialogAction(stringResource(Res.string.chat_ignore_invitation), onDecline,
            modifier = Modifier.fillMaxWidth(), enabled = !busy, destructive = true)
        RinloDialogAction(stringResource(Res.string.nickname_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
    }
}
