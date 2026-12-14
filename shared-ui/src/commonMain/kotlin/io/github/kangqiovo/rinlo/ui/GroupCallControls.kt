package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.GroupCallInfo
import io.github.kangqiovo.rinlo.chat.GroupMember
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun groupCallDuration(info: GroupCallInfo): String {
    val total = info.elapsedSeconds.coerceAtLeast(0L)
    val seconds = (total % 60).toString().padStart(2, '0')
    val minutes = (total / 60 % 60).toString().padStart(2, '0')
    val clock = if (total < 3600L) "$minutes:$seconds" else "${total / 3600}:$minutes:$seconds"
    val count = info.participantCount
    return stringResource(Res.string.group_call_status, clock,
        pluralStringResource(Res.plurals.group_member_count, count, count))
}

@Composable
private fun groupCallTitle(video: Boolean) =
    stringResource(if (video) Res.string.group_call_video else Res.string.group_call_voice)

@Composable
fun GroupCallBanner(info: GroupCallInfo, ownId: String, onJoin: () -> Unit) {
    val colors = LocalRinloColors.current
    val participating = ownId in info.participants
    val allowed = !info.participatingElsewhere && (participating || info.open || ownId in info.invited)
    AppSurface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        RoundedCornerShape(24.dp), colors.primaryContainer, colors.onPrimaryContainer,
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ComposerToolIcon(if (info.video) ComposerSymbol.Video else ComposerSymbol.Call, colors.onPrimaryContainer)
            Column(Modifier.weight(1f)) {
                AppText(groupCallTitle(info.video), style = RinloType.body, color = colors.onPrimaryContainer,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                AppText(groupCallDuration(info), style = RinloType.caption.copy(fontFeatureSettings = "tnum"),
                    color = colors.onPrimaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!allowed) {
                    AppText(stringResource(if (info.participatingElsewhere) Res.string.group_call_elsewhere
                        else Res.string.group_call_private), style = RinloType.caption, color = colors.onPrimaryContainer,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (allowed) {
                val action = stringResource(when {
                    info.joining -> Res.string.group_call_joining
                    participating -> Res.string.group_call_back
                    else -> Res.string.group_call_join
                })
                AppButton(action, onJoin, enabled = !info.joining, compact = true)
            }
        }
    }
}

@Composable
fun GroupCallSetup(
    show: Boolean,
    roomId: String,
    roster: GroupRoster?,
    ownId: String,
    video: Boolean,
    onDismiss: () -> Unit,
    onStart: (open: Boolean, allowInvites: Boolean, invited: Set<String>) -> Unit,
) {
    // A missing projection must never turn a private call back into an open one.
    var open by remember(show, roomId, ownId, video) { mutableStateOf(true) }
    var allowInvites by remember(show, roomId, ownId, video) { mutableStateOf(true) }
    var choosing by remember(show, roomId, ownId, video) { mutableStateOf(false) }
    var selected by remember(show, roomId, ownId, video) { mutableStateOf(emptySet<String>()) }
    val eligible = remember(roomId, roster, ownId) {
        roster?.takeIf { it.roomId == roomId && it.joinedSelf(ownId) != null }?.invitable(ownId)
    }
    val valid = remember(selected, eligible) { selected.intersect(eligible?.keys.orEmpty()) }
    LaunchedEffect(eligible) { if (eligible != null) selected = selected.intersect(eligible.keys) }
    val close: () -> Unit = { if (choosing) choosing = false else onDismiss() }
    RinloDialog(
        show = show, onDismiss = close, scrollContent = true, translucentGlass = true,
        placement = DialogPlacement.Bottom, dismissOnOutside = false,
        title = if (choosing) stringResource(Res.string.group_call_choose) else groupCallTitle(video),
    ) {
        when {
            choosing -> GroupCallPicker(eligible, valid, confirm = stringResource(Res.string.chat_forward_done),
                requireChoice = !open) { ids ->
                selected = ids
                choosing = false
            }
            eligible == null -> GroupCallRosterLoading()
            else -> {
                AppSwitchItem(stringResource(Res.string.group_call_open),
                    stringResource(Res.string.group_call_open_explain), open) { open = it }
                AppSwitchItem(stringResource(Res.string.group_call_allow_invites),
                    stringResource(Res.string.group_call_invite_explain), allowInvites) { allowInvites = it }
                SettingsRow(
                    title = stringResource(Res.string.group_call_choose),
                    icon = SettingsIcon.MEMBERS,
                    summary = when {
                        eligible.isEmpty() -> stringResource(Res.string.group_call_invite_empty)
                        !open && valid.isEmpty() -> stringResource(Res.string.group_call_choose_hint)
                        else -> null
                    },
                    value = if (valid.isEmpty() && open) stringResource(Res.string.group_call_optional)
                        else pluralStringResource(Res.plurals.group_member_count, valid.size, valid.size),
                    enabled = eligible.isNotEmpty(),
                    onClick = { choosing = true },
                )
                AppText(stringResource(Res.string.group_call_rules), Modifier.padding(horizontal = 12.dp),
                    style = RinloType.detail, color = LocalRinloColors.current.muted)
                val canStart = eligible.isNotEmpty() && (open || valid.isNotEmpty())
                RinloDialogAction(stringResource(Res.string.group_call_start), {
                    if (canStart) onStart(open, allowInvites, valid)
                }, primary = true, enabled = canStart, modifier = Modifier.fillMaxWidth())
            }
        }
        RinloDialogAction(stringResource(Res.string.nickname_cancel), close, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun GroupCallRosterLoading() {
    var timedOut by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(10_000)
        timedOut = true
    }
    if (timedOut) AppText(stringResource(Res.string.group_settings_timeout))
    else AppProgress(Modifier.fillMaxWidth())
}

internal fun GroupRoster?.invitable(ownId: String): Map<String, GroupMember> =
    if (this == null || joinedSelf(ownId) == null) emptyMap() else members.asSequence()
        .filter { it.userId != ownId && it.membership == DirectMembership.JOINED }
        .associateBy { it.userId }

/** Always confirm the current eligible Matrix IDs, even if a name or the group changed mid-dialog. */
@Composable
internal fun GroupCallPicker(
    eligible: Map<String, GroupMember>?,
    initial: Set<String>,
    confirm: String,
    requireChoice: Boolean,
    onConfirm: (Set<String>) -> Unit,
) {
    var selection by remember { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    // Keep the draft and search during a sync gap. Only a live roster may prune the selection.
    if (eligible == null) {
        GroupCallRosterLoading()
        return
    }
    val focus = LocalFocusManager.current
    val valid = remember(selection, eligible) { selection.intersect(eligible.keys) }
    LaunchedEffect(eligible) { selection = selection.intersect(eligible.keys) }
    val members = remember(eligible, query) {
        val needle = query.trim()
        eligible.values.filter {
            it.displayName.contains(needle, ignoreCase = true) ||
                defaultServerIdentifierLabel(it.userId).contains(needle, ignoreCase = true)
        }
    }
    if (eligible.isNotEmpty()) {
        AppSearchField(query, { query = it }, stringResource(Res.string.group_settings_search), Modifier.fillMaxWidth())
        val ids = remember(members) { members.mapTo(linkedSetOf(), GroupMember::userId) }
        RecipientSelectionRow(ids, valid, query.isNotBlank(), enabled = true) { add ->
            selection = valid.withRecipientScope(ids, add)
        }
    }
    if (members.isEmpty()) {
        AppText(stringResource(if (eligible.isEmpty()) Res.string.group_call_invite_empty
            else Res.string.home_no_matching_contacts), style = RinloType.detail, color = LocalRinloColors.current.muted)
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
        items(members, key = GroupMember::userId) { member ->
            val id = member.userId
            val checked = id in valid
            val label = accountDisplayName(member.displayName, id)
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).toggleable(checked, role = Role.Checkbox) { add ->
                selection = if (add) selection + id else selection - id
            }.padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IdentityAvatar(label, size = 36.dp, location = member.avatarUrl)
                Column(Modifier.weight(1f)) {
                    AppText(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val uid = visibleAccountNumber(id)
                    val identity = if (uid == null) id.removePrefix("@").substringBefore(':')
                        else stringResource(Res.string.moments_profile_account, uid)
                    AppText(identity, style = RinloType.caption, color = LocalRinloColors.current.muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(Modifier.clearAndSetSemantics { }) { MomentsChoiceIndicator(checked, multiple = true) }
            }
        }
    }
    val submit = !requireChoice || valid.isNotEmpty()
    RinloDialogAction(if (valid.isEmpty()) confirm else "$confirm (${valid.size})", {
        if (submit) {
            focus.clearFocus()
            onConfirm(valid)
        }
    }, primary = true, enabled = submit, modifier = Modifier.fillMaxWidth())
}
