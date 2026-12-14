package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** Both inboxes use the same Miuix glass tabs and support either a tap or a horizontal swipe. */
@Composable
internal fun ContactInboxPager(
    topPadding: Dp,
    initialGroups: Boolean,
    friendTitle: String,
    groupTitle: String,
    friendCount: Int,
    groupCount: Int,
    page: @Composable (groups: Boolean, selected: Boolean) -> Unit,
) {
    val pager = rememberPagerState(initialPage = if (initialGroups) 1 else 0, pageCount = { 2 })
    val scope = rememberCoroutineScope()
    val animate = LocalRinloAppearance.current.pageMotion == RinloPageMotion.SEAMLESS && pageMotionAllowed()
    fun counted(label: String, count: Int) = if (count > 0) "$label ($count)" else label
    Column(Modifier.fillMaxSize().padding(top = topPadding + 4.dp)) {
        AiSegmentedTabs(
            listOf(counted(friendTitle, friendCount), counted(groupTitle, groupCount)),
            secondSelected = pager.currentPage == 1,
        ) { groups ->
            val index = if (groups) 1 else 0
            scope.launch {
                if (animate) pager.animateScrollToPage(index) else pager.scrollToPage(index)
            }
        }
        HorizontalPager(pager, modifier = Modifier.fillMaxWidth().weight(1f)) { index ->
            page(index == 1, pager.settledPage == index && !pager.isScrollInProgress)
        }
    }
}

@Composable
internal fun ContactUpdateBadge(count: Int) {
    val label = stringResource(Res.string.contact_updates_unread, count)
    MessageRoomBadge(count, Modifier.padding(end = 8.dp).clearAndSetSemantics { contentDescription = label })
}

@Composable
internal fun ContactUpdatesPage(
    events: List<ContactUpdate>,
    rooms: List<DirectRoom>,
    ownId: String,
    topPadding: Dp,
    initialUpdate: String?,
    active: Boolean,
    onRead: (Set<String>) -> Unit,
    openRoom: (String) -> Unit,
    openProfile: ((String) -> Unit)?,
) {
    val (friends, groups) = remember(events) {
        events.sortedByDescending { it.timestamp }.partition { it.groupName == null }
    }
    val joined = remember(rooms) { rooms.filter { it.membership == DirectMembership.JOINED }.associateBy { it.id } }
    val friendCount = friends.count { it.unread }
    val groupCount = groups.count { it.unread }
    val focusGroup = remember(initialUpdate, events) {
        initialUpdate?.let { id -> events.firstOrNull { it.id == id }?.let { it.groupName != null } }
    }
    val focused = LocalWindowInfo.current.isWindowFocused
    ContactInboxPager(
        topPadding, focusGroup ?: (friendCount == 0 && (groupCount > 0 || friends.isEmpty() && groups.isNotEmpty())),
        friendTitle = stringResource(Res.string.contact_friend_updates),
        groupTitle = stringResource(Res.string.contact_group_updates),
        friendCount = friendCount, groupCount = groupCount,
    ) { groupPage, selected ->
        val rows = if (groupPage) groups else friends
        val initialIndex = remember(initialUpdate, groupPage) {
            if (initialUpdate == null) 0 else rows.indexOfFirst { it.id == initialUpdate }.coerceAtLeast(0)
        }
        // A neighbouring page can be composed during an incomplete swipe. Only acknowledge a settled visit.
        if (active && focused && selected) {
            val unread = remember(rows) { rows.filter { it.unread }.mapTo(mutableSetOf()) { it.id } }
            LaunchedEffect(unread) { if (unread.isNotEmpty()) onRead(unread) }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (rows.isEmpty()) item("empty") {
                AppText(stringResource(Res.string.contact_updates_empty), style = RinloType.detail,
                    color = LocalRinloColors.current.muted)
            }
            items(rows, key = ContactUpdate::id) { event ->
                val siteRole = event.kind == ContactUpdateKind.APP_ADMIN_GRANTED || event.kind == ContactUpdateKind.APP_ADMIN_REVOKED
                val room = if (siteRole) null else joined[event.roomId]
                val member = accountDisplayName(event.memberName, event.memberId)
                val group = room?.takeIf { groupPage }?.label ?: event.groupName
                val time = formatTimeWithSeconds(event.timestamp)
                val action: (() -> Unit)? = when {
                    !active || !selected || siteRole -> null
                    room != null -> ({ openRoom(room.id) })
                    !groupPage && openProfile != null && event.memberId != ownId -> ({ openProfile(event.memberId) })
                    else -> null
                }
                AppCard(Modifier.fillMaxWidth()) {
                    AppListItem(
                        title = updateTitle(event, ownId),
                        summary = if (group.isNullOrBlank()) time else "$group | $time",
                        leading = {
                            if (room != null) RoomIdentityAvatar(room, size = 42.dp)
                            else IdentityAvatar(if (siteRole) "Rinlo" else group?.takeIf { it.isNotBlank() } ?: member, size = 42.dp)
                        },
                        onClick = action,
                    )
                }
            }
        }
    }
}

@Composable
private fun updateTitle(event: ContactUpdate, ownId: String): String {
    val text = contactUpdateText(event, ownId)
    val args = text.args.map { if (it is StringResource) stringResource(it) else it }
    return stringResource(text.template, *args.toTypedArray())
}

/** The OS notice and the in-app history must describe the same actor and target. */
public suspend fun contactUpdateNotice(event: ContactUpdate, ownId: String): String {
    val text = contactUpdateText(event, ownId)
    val args = text.args.map { if (it is StringResource) getString(it) else it }
    return getString(text.template, *args.toTypedArray())
}

private class NoticeText(val template: StringResource, vararg val args: Any)

private fun contactUpdateText(event: ContactUpdate, ownId: String): NoticeText {
    val self = event.actorId == ownId
    val member = accountDisplayName(event.memberName, event.memberId)
    val actor = accountDisplayName(event.actorName, event.actorId)
    val subject = if (self) Res.string.contact_event_you else actor
    val target = if (event.memberId == ownId) Res.string.contact_event_target_you else member
    return when (event.kind) {
        ContactUpdateKind.FRIEND_ACCEPTED -> NoticeText(
            if (self) Res.string.contact_update_you_accepted else Res.string.contact_update_accepted, member)
        ContactUpdateKind.FRIEND_DECLINED -> NoticeText(
            if (self) Res.string.contact_update_you_declined else Res.string.contact_update_declined, member)
        ContactUpdateKind.FRIEND_REMOVED -> NoticeText(
            if (self) Res.string.contact_update_you_removed else Res.string.contact_update_removed, member)
        ContactUpdateKind.GROUP_LEFT -> if (event.memberId == ownId) NoticeText(Res.string.contact_update_you_left)
            else NoticeText(Res.string.contact_update_left, member)
        ContactUpdateKind.GROUP_REMOVED -> when {
            event.memberId == ownId -> NoticeText(Res.string.contact_update_kicked_you, actor)
            self -> NoticeText(Res.string.contact_update_you_kicked, member)
            else -> NoticeText(Res.string.contact_update_kicked, actor, member)
        }
        ContactUpdateKind.GROUP_JOINED -> NoticeText(Res.string.contact_event_joined,
            if (event.memberId == ownId) Res.string.contact_event_you else member)
        ContactUpdateKind.GROUP_INVITED -> NoticeText(Res.string.contact_event_invited, subject, target)
        ContactUpdateKind.GROUP_ADMIN_GRANTED -> NoticeText(Res.string.contact_event_promoted, subject, target)
        ContactUpdateKind.GROUP_ADMIN_REVOKED -> NoticeText(Res.string.contact_event_demoted, subject, target)
        ContactUpdateKind.GROUP_MEMBER_MUTED -> NoticeText(Res.string.contact_event_muted, subject, target)
        ContactUpdateKind.GROUP_MEMBER_UNMUTED -> NoticeText(Res.string.contact_event_unmuted, subject, target)
        ContactUpdateKind.GROUP_MUTED -> NoticeText(Res.string.contact_event_group_muted, subject)
        ContactUpdateKind.GROUP_UNMUTED -> NoticeText(Res.string.contact_event_group_unmuted, subject)
        ContactUpdateKind.GROUP_RENAMED -> NoticeText(Res.string.contact_event_renamed, subject)
        ContactUpdateKind.GROUP_AVATAR_CHANGED -> NoticeText(Res.string.contact_event_avatar, subject)
        ContactUpdateKind.GROUP_TOPIC_CHANGED -> NoticeText(Res.string.contact_event_topic, subject)
        ContactUpdateKind.APP_ADMIN_GRANTED, ContactUpdateKind.APP_ADMIN_REVOKED -> {
            val admin = if (event.actorName.isBlank()) Res.string.contact_event_admin else actor
            NoticeText(if (event.kind == ContactUpdateKind.APP_ADMIN_GRANTED) Res.string.contact_event_site_granted
                else Res.string.contact_event_site_revoked, admin)
        }
    }
}
