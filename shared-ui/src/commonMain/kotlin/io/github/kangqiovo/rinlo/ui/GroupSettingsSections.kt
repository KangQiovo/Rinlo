package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.GroupMember
import io.github.kangqiovo.rinlo.chat.GroupRole
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.chat.GroupSettingsAction
import io.github.kangqiovo.rinlo.chat.isValidGroupName
import io.github.kangqiovo.rinlo.chat.normalizeGroupNickname
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.groupSettingsSections(
    room: DirectRoom,
    group: GroupRoster?,
    ownId: String,
    rooms: List<DirectRoom>,
    busy: Boolean,
    onAction: ((GroupSettingsAction) -> Unit)?,
    onPickAvatar: ((String) -> Unit)?,
    onRemoveAvatar: ((String) -> Unit)?,
    onProfile: ((String) -> Unit)?,
    directory: io.github.kangqiovo.rinlo.chat.GroupDirectory?,
    onInvite: (() -> Unit)? = null,
) {
    if (room.group == null || room.membership != DirectMembership.JOINED) return
    val roster = group?.takeIf { it.roomId == room.id && it.ownRole == room.group?.role }
    item("group-settings-info") {
        val editAvatar = roster?.canChangeAvatar == true
        val canRename = roster?.canRename == true && onAction != null
        var renaming by remember(ownId, room.id, canRename) { mutableStateOf(false) }
        var removing by remember(ownId, room.id, room.peerAvatarUrl, editAvatar) { mutableStateOf(false) }
        SettingsGroup {
            SettingsRow(
                title = room.label,
                summary = if (editAvatar && onPickAvatar != null) stringResource(Res.string.group_avatar)
                    else groupRoomLabel(room),
                leading = { RoomIdentityAvatar(room, size = 52.dp) },
                enabled = !busy,
                onClick = onPickAvatar?.takeIf { editAvatar }?.let { pick -> { pick(room.id) } },
            )
            if (directory != null) GroupNumberRow(directory, room)
            if (canRename) SettingsRow(
                title = stringResource(Res.string.group_settings_rename),
                icon = SettingsIcon.EDIT,
                enabled = !busy,
                onClick = { renaming = true },
            )
            if (editAvatar && onRemoveAvatar != null && room.peerAvatarUrl != null) SettingsRow(
                title = stringResource(Res.string.group_avatar_remove),
                icon = SettingsIcon.RESET,
                enabled = !busy,
                showArrow = false,
                destructive = true,
                onClick = { removing = true },
            )
        }
        if (canRename && onAction != null) {
            var name by remember(renaming, room.id) { mutableStateOf(room.label) }
            val valid = isValidGroupName(name)
            RinloDialog(
                show = renaming, onDismiss = { renaming = false }, scrollContent = true,
                title = stringResource(Res.string.group_settings_rename),
            ) {
                AppField(
                    name, { name = it }, stringResource(Res.string.group_name),
                    modifier = Modifier.fillMaxWidth(), enabled = !busy, invalid = !valid,
                    helper = stringResource(Res.string.group_settings_name_hint),
                )
                RinloDialogAction(
                    label = stringResource(Res.string.group_settings_save),
                    primary = true,
                    enabled = !busy && valid && name.trim() != room.label,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        renaming = false
                        onAction(GroupSettingsAction.Rename(name.trim()))
                    },
                )
                CancelGroupAction { renaming = false }
            }
        }
        if (editAvatar && onRemoveAvatar != null && room.peerAvatarUrl != null) {
            ConfirmGroupAction(
                removing, stringResource(Res.string.group_avatar_remove),
                stringResource(Res.string.group_avatar_remove_confirm), busy,
                onCancel = { removing = false },
                onConfirm = {
                    removing = false
                    onRemoveAvatar(room.id)
                },
            )
        }
    }
    if (roster == null) {
        item("group-settings-loading") {
            var timedOut by remember(ownId, room.id) { mutableStateOf(false) }
            LaunchedEffect(ownId, room.id) {
                delay(10_000L)
                timedOut = true
            }
            SettingsGroup {
                SettingsRow(
                    title = stringResource(Res.string.group_settings_roster),
                    summary = if (timedOut) stringResource(Res.string.group_settings_timeout) else null,
                    trailing = if (timedOut) null else ({ AppProgress() }),
                )
            }
        }
        return
    }
    item("group-settings-members") {
        val canInvite = roster.canInvite && roster.ownRole != GroupRole.MEMBER &&
            roster.joinedSelf(ownId) != null && onAction != null
        val canRemove = roster.canRemove && onAction != null &&
            roster.members.any { roster.canRemoveMember(it.userId, ownId) }
        var picker by remember(ownId, room.id, canInvite, canRemove) { mutableStateOf<MemberPicker?>(null) }
        val joined = roster.members.count { it.membership == DirectMembership.JOINED }
        val pending = roster.members.size - joined
        SettingsGroup {
            SettingsRow(
                title = stringResource(Res.string.group_settings_roster),
                value = pluralStringResource(Res.plurals.group_member_count, joined, joined),
                summary = if (pending > 0) pluralStringResource(Res.plurals.group_settings_invited, pending, pending) else null,
                onClick = { picker = MemberPicker.All },
            )
            MemberPreview(roster.members) { id ->
                if (onProfile != null) onProfile(id) else picker = MemberPicker.All
            }
            if (canInvite) SettingsRow(
                title = stringResource(Res.string.group_settings_invite),
                icon = SettingsIcon.ADD, enabled = !busy,
                onClick = onInvite ?: { picker = MemberPicker.Invite },
            )
            if (canRemove) SettingsRow(
                title = stringResource(Res.string.group_settings_remove),
                summary = if (roster.ownRole == GroupRole.OWNER && roster.members.any {
                    it.role == GroupRole.ADMIN && it.membership == DirectMembership.JOINED
                }) stringResource(Res.string.group_revoke_before_removal) else null,
                icon = SettingsIcon.MEMBERS, enabled = !busy,
                onClick = { picker = MemberPicker.Remove },
            )
        }
        picker?.let { mode ->
            MemberPickerDialog(
                mode, room, roster, ownId, rooms, busy, onProfile, onAction,
                onDismiss = { picker = null },
            )
        }
    }
    roster.joinedSelf(ownId)?.let { self ->
        item("group-settings-own-nickname") {
            OwnGroupNickname(room.id, self, busy, onAction)
        }
    }
}

@Composable
private fun OwnGroupNickname(
    roomId: String,
    self: GroupMember,
    busy: Boolean,
    onAction: ((GroupSettingsAction) -> Unit)?,
) {
    val title = stringResource(Res.string.group_own_nickname)
    var editing by remember(roomId, self.userId, onAction != null) { mutableStateOf<String?>(null) }
    SettingsGroup {
        SettingsRow(
            title = title, icon = SettingsIcon.PROFILE, enabled = !busy,
            value = accountDisplayName(self.displayName, self.userId),
            onClick = if (onAction != null) ({ editing = self.displayName }) else null,
        )
    }
    if (onAction == null) return
    val previous = editing
    var draft by remember(roomId, self.userId, previous) { mutableStateOf(previous.orEmpty()) }
    RinloDialog(
        show = previous != null, onDismiss = { editing = null }, title = title,
        summary = stringResource(Res.string.group_own_nickname_scope), scrollContent = true,
    ) {
        val stale = previous != null && previous != self.displayName
        val name = remember(draft) { normalizeGroupNickname(draft) }
        val invalid = name == null && draft != previous
        AppField(
            value = draft, onValueChange = { draft = it }, label = stringResource(Res.string.nickname),
            modifier = Modifier.fillMaxWidth(), enabled = !busy && !stale, invalid = invalid || stale,
            helper = stringResource(when {
                stale -> Res.string.group_own_nickname_changed
                invalid -> Res.string.auth_nickname_invalid
                else -> Res.string.nickname_hint
            }),
        )
        RinloDialogAction(
            label = stringResource(Res.string.group_settings_save), primary = true,
            enabled = !busy && !stale && previous != null && name != null && name != previous,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (!busy && previous == self.displayName && name != null && name != previous) {
                    editing = null
                    onAction(GroupSettingsAction.SetOwnNickname(name, self.displayName))
                }
            },
        )
        CancelGroupAction { editing = null }
    }
}

internal fun LazyListScope.groupLeaveSection(
    room: DirectRoom,
    group: GroupRoster?,
    busy: Boolean,
    onAction: ((GroupSettingsAction) -> Unit)?,
) {
    if (room.group == null || room.membership != DirectMembership.JOINED ||
        group == null || group.roomId != room.id || group.ownRole != room.group?.role ||
        group.ownRole == GroupRole.OWNER || onAction == null
    ) return
    item("group-settings-leave") {
        var confirming by remember(room.id, group.ownRole) { mutableStateOf(false) }
        val leave = stringResource(Res.string.group_settings_leave)
        SettingsGroup {
            SettingsRow(
                title = leave, icon = SettingsIcon.SIGN_OUT, enabled = !busy,
                showArrow = false, destructive = true, onClick = { confirming = true },
            )
        }
        ConfirmGroupAction(
            confirming, leave, stringResource(Res.string.group_settings_leave_hint, room.label), busy,
            onCancel = { confirming = false },
            onConfirm = {
                confirming = false
                onAction(GroupSettingsAction.Leave)
            },
            actionLabel = stringResource(Res.string.group_settings_confirm_leave),
        )
    }
}

@Composable
internal fun GroupRoleBadge(role: GroupRole) {
    if (role == GroupRole.MEMBER) return
    val owner = role == GroupRole.OWNER
    val colors = LocalRinloColors.current
    AppSurface(
        shape = RoundedCornerShape(6.dp),
        color = if (owner) colors.primary else colors.primaryContainer,
    ) {
        AppText(
            stringResource(if (owner) Res.string.group_owner else Res.string.group_admin),
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            style = RinloType.caption.copy(fontSize = 11.sp, lineHeight = 14.sp),
            color = if (owner) colors.onPrimary else colors.onPrimaryContainer,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MemberPreview(members: List<GroupMember>, onClick: (String) -> Unit) {
    // The header opens the complete, searchable roster. Keep only two rows of avatars in the preview.
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
        val columns = (maxWidth / 64.dp).toInt().coerceIn(1, 8)
        Column {
            members.take(columns * 2).chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { member ->
                        val label = accountDisplayName(member.displayName, member.userId)
                        Column(
                            modifier = Modifier.weight(1f)
                                .clickable(role = Role.Button) { onClick(member.userId) }
                                .padding(horizontal = 3.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            IdentityAvatar(label, 40.dp, member.avatarUrl, member.userId)
                            AppText(
                                label, style = RinloType.caption.copy(textAlign = TextAlign.Center),
                                color = LocalRinloColors.current.muted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (member.membership == DirectMembership.JOINED) GroupRoleBadge(member.role)
                        }
                    }
                    if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
                }
            }
        }
    }
}

private enum class MemberPicker { All, Invite, Remove }

private class GroupPerson(val id: String, name: String, val avatar: String?, val member: GroupMember? = null) {
    val label = accountDisplayName(name, id)
    val uid = visibleAccountNumber(id)
}

@Composable
private fun MemberPickerDialog(
    mode: MemberPicker,
    room: DirectRoom,
    roster: GroupRoster,
    ownId: String,
    rooms: List<DirectRoom>,
    busy: Boolean,
    onProfile: ((String) -> Unit)?,
    onAction: ((GroupSettingsAction) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val people = remember(mode, roster, rooms, ownId) {
        if (mode == MemberPicker.Invite) {
            val existing = roster.members.mapTo(hashSetOf(), GroupMember::userId)
            rooms.asSequence().filter {
                it.group == null && it.membership == DirectMembership.JOINED && !it.isSelf &&
                    it.peerId.isNotBlank() && it.peerId != ownId && it.peerId !in existing
            }.distinctBy { it.peerId }.map { GroupPerson(it.peerId, it.label, it.peerAvatarUrl) }.toList()
        } else {
            roster.members.filter { mode == MemberPicker.All || roster.canRemoveMember(it.userId, ownId) }
                .map { GroupPerson(it.userId, it.displayName, it.avatarUrl, it) }
        }
    }
    val focus = LocalFocusManager.current
    var query by remember(mode) { mutableStateOf("") }
    var selected by remember(mode) { mutableStateOf<GroupPerson?>(null) }
    // Re-resolve the exact user after every membership or permission change.
    val target = selected?.let { snapshot ->
        people.firstOrNull { it.id == snapshot.id && it.member?.membership == snapshot.member?.membership }
    }
    LaunchedEffect(target) {
        if (target == null) selected = null
    }
    val label = stringResource(when (mode) {
        MemberPicker.All -> Res.string.group_members
        MemberPicker.Invite -> Res.string.group_settings_invite
        MemberPicker.Remove -> Res.string.group_settings_remove
    })
    val back: () -> Unit = { if (selected != null) selected = null else onDismiss() }
    RinloDialog(show = true, onDismiss = back, title = label, scrollContent = true) {
        if (target != null && mode != MemberPicker.All && onAction != null) {
            GroupPersonRow(target, onClick = null)
            val invite = mode == MemberPicker.Invite
            val reason = if (invite) Res.string.group_settings_invite_confirm else Res.string.group_settings_remove_confirm
            AppText(stringResource(reason, room.label), style = RinloType.detail)
            RinloDialogAction(
                label = stringResource(
                    if (invite) Res.string.group_settings_confirm_invite else Res.string.group_settings_confirm_remove,
                ),
                primary = invite, destructive = !invite, enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    onDismiss()
                    onAction(if (invite) GroupSettingsAction.Invite(target.id) else GroupSettingsAction.Remove(target.id))
                },
            )
            CancelGroupAction(back)
        } else {
            val matching = remember(people, query) {
                val needle = query.trim()
                people.filter { it.label.contains(needle, true) || it.uid?.contains(needle, true) == true }
            }
            if (people.isNotEmpty()) AppSearchField(
                query, { query = it }, stringResource(Res.string.group_settings_search), Modifier.fillMaxWidth(),
            )
            if (matching.isEmpty()) AppText(
                stringResource(when {
                    people.isNotEmpty() -> Res.string.home_no_matching_contacts
                    mode == MemberPicker.Invite -> Res.string.group_settings_no_invites
                    else -> Res.string.group_no_members
                }),
                style = RinloType.detail, color = LocalRinloColors.current.muted,
            )
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                items(matching, key = { it.id }) { person ->
                    val action: (() -> Unit)? = when {
                        mode == MemberPicker.All -> onProfile?.let { open ->
                            {
                                onDismiss()
                                open(person.id)
                            }
                        }
                        busy -> null
                        else -> ({
                            focus.clearFocus()
                            selected = person
                        })
                    }
                    GroupPersonRow(person, action)
                }
            }
            RinloDialogAction(stringResource(Res.string.dismiss), onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun GroupPersonRow(person: GroupPerson, onClick: (() -> Unit)?) {
    val role = person.member?.let {
        stringResource(when (it.role) {
            GroupRole.OWNER -> Res.string.group_owner
            GroupRole.ADMIN -> Res.string.group_admin
            GroupRole.MEMBER -> Res.string.group_member
        })
    }
    val pending = if (person.member?.membership == DirectMembership.INVITED) stringResource(Res.string.group_pending) else null
    val account = person.uid?.let { stringResource(Res.string.moments_profile_account, it) }
    AppListItem(
        person.label, listOfNotNull(account, role, pending).joinToString(" | "),
        leading = { IdentityAvatar(person.label, 36.dp, person.avatar, person.id) },
        compact = true, onClick = onClick,
    )
}

@Composable
private fun ConfirmGroupAction(
    show: Boolean,
    label: String,
    summary: String,
    busy: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    actionLabel: String = label,
) {
    RinloDialog(show, onCancel, title = label, summary = summary, scrollContent = true) {
        RinloDialogAction(actionLabel, onConfirm, enabled = !busy, destructive = true, modifier = Modifier.fillMaxWidth())
        CancelGroupAction(onCancel)
    }
}

@Composable
private fun CancelGroupAction(onCancel: () -> Unit) {
    RinloDialogAction(stringResource(Res.string.nickname_cancel), onCancel, modifier = Modifier.fillMaxWidth())
}
