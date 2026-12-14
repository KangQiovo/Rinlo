package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.GroupMember
import io.github.kangqiovo.rinlo.chat.GroupModeration
import io.github.kangqiovo.rinlo.chat.GroupRole
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private enum class MemberPermission(val label: StringResource) {
    STANDARD(Res.string.group_member),
    ADMIN(Res.string.group_admin),
    MUTED(Res.string.group_member_muted),
}

private enum class PermissionStep(
    val title: StringResource, val hint: StringResource? = null,
    val before: MemberPermission? = null, val after: MemberPermission? = null,
) {
    CHOOSE(Res.string.group_member_permissions, before = MemberPermission.STANDARD),
    GRANT(Res.string.group_admin_grant, Res.string.group_admin_grant_hint, MemberPermission.STANDARD, MemberPermission.ADMIN),
    REVOKE(Res.string.group_admin_revoke, Res.string.group_admin_revoke_hint, MemberPermission.ADMIN, MemberPermission.STANDARD),
    MUTE(Res.string.group_member_mute, Res.string.group_member_mute_hint, MemberPermission.STANDARD, MemberPermission.MUTED),
    UNMUTE(Res.string.group_member_unmute, Res.string.group_member_unmute_hint, MemberPermission.MUTED, MemberPermission.STANDARD),
    MUTE_ALL(Res.string.group_mute_on, Res.string.group_mute_hint),
    UNMUTE_ALL(Res.string.group_mute_off, Res.string.group_mute_off_hint),
}

/** Do not downgrade an unknown or custom power level to a regular group member. */
private val GroupMember.permission: MemberPermission?
    get() = when {
        role == GroupRole.ADMIN && powerLevel == 50L -> MemberPermission.ADMIN
        role == GroupRole.MEMBER && powerLevel == -1L -> MemberPermission.MUTED
        role == GroupRole.MEMBER && powerLevel == 0L -> MemberPermission.STANDARD
        else -> null
    }

private data class RoleChange(val step: PermissionStep, val target: GroupMember? = null) {
    fun reflectedIn(roster: GroupRoster): Boolean = when (step) {
        PermissionStep.MUTE_ALL -> roster.membersMuted
        PermissionStep.UNMUTE_ALL -> !roster.membersMuted
        else -> target != null && step.after != null &&
            roster.joinedMember(roster.roomId, target.userId)?.permission == step.after
    }

    fun stillEligible(roster: GroupRoster): Boolean {
        if (target == null) return step.before == null && !reflectedIn(roster)
        val current = roster.joinedMember(roster.roomId, target.userId) ?: return false
        return step.before != null && current.permission == step.before && current.displayName == target.displayName
    }

    suspend fun submit(moderation: GroupModeration, roomId: String) {
        when (step) {
            PermissionStep.MUTE_ALL, PermissionStep.UNMUTE_ALL ->
                moderation.muteMembers(roomId, step == PermissionStep.MUTE_ALL)
            PermissionStep.GRANT, PermissionStep.REVOKE ->
                moderation.setAdmin(roomId, checkNotNull(target).userId, step == PermissionStep.GRANT)
            PermissionStep.MUTE, PermissionStep.UNMUTE ->
                moderation.muteMember(roomId, checkNotNull(target).userId, step == PermissionStep.MUTE)
            PermissionStep.CHOOSE -> error("Select a group permission first")
        }
    }
}

@Composable
internal fun GroupModerationRow(moderation: GroupModeration, roster: GroupRoster, ownId: String) {
    if (roster.joinedSelf(ownId)?.role != GroupRole.OWNER) return
    key(ownId, roster.roomId) {
        var open by remember { mutableStateOf(false) }
        SettingsRow(
            title = stringResource(Res.string.group_manage_permissions),
            icon = SettingsIcon.ADMIN,
            summary = stringResource(if (roster.membersMuted) Res.string.group_mute_active else Res.string.group_manage_hint),
            onClick = { open = true },
        )
        moderation.lifecycle?.let { GroupLifecycleRows(it, roster, ownId) }
        if (open) ModerationSheet(moderation, roster, ownId) { open = false }
    }
}

@Composable
private fun ModerationSheet(moderation: GroupModeration, roster: GroupRoster, ownId: String, close: () -> Unit) {
    val latest by rememberUpdatedState(roster)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var decision by remember { mutableStateOf<RoleChange?>(null) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val selected = decision
    val back: () -> Unit = {
        if (!busy) {
            if (decision == null) close() else decision = null
            failed = false
        }
    }
    RinloDialog(
        show = true, placement = DialogPlacement.Bottom, translucentGlass = true, dismissOnOutside = false,
        title = stringResource(selected?.step?.title ?: Res.string.group_manage_permissions),
        onDismiss = back, scrollContent = true,
    ) {
        if (selected == null) {
            AppSwitchItem(
                stringResource(Res.string.group_mute_all), stringResource(Res.string.group_mute_hint),
                roster.membersMuted,
            ) {
                focus.clearFocus()
                decision = RoleChange(if (it) PermissionStep.MUTE_ALL else PermissionStep.UNMUTE_ALL)
            }
            AppSectionTitle(stringResource(Res.string.group_manage_admins))
            val members = remember(roster.members, ownId) {
                roster.members.filter {
                    !it.immutableCreator && it.membership == DirectMembership.JOINED && it.role != GroupRole.OWNER &&
                        it.userId != ownId && it.userId.substringAfter(':') == ownId.substringAfter(':') &&
                        it.userId.substringBefore(':') != "@conduit" && it.permission != null
                }
            }
            if (members.isNotEmpty()) AppSearchField(
                query, { query = it }, stringResource(Res.string.group_settings_search),
                Modifier.fillMaxWidth().testTag("rinlo-group-permissions-search"),
            )
            val visible = remember(members, query) {
                val term = query.trim()
                members.filter { accountDisplayName(it.displayName, it.userId).contains(term, true) ||
                    visibleAccountNumber(it.userId)?.contains(term) == true }
            }
            if (visible.isEmpty()) AppText(
                stringResource(if (members.isEmpty()) Res.string.group_manage_no_members else Res.string.home_no_matching_contacts),
                style = RinloType.detail, color = LocalRinloColors.current.muted,
            )
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 304.dp)) {
                items(visible, key = { it.userId }) { member ->
                    ModerationPerson(member) {
                        focus.clearFocus()
                        decision = when (member.permission) {
                            MemberPermission.STANDARD -> RoleChange(PermissionStep.CHOOSE, member)
                            MemberPermission.MUTED -> RoleChange(PermissionStep.UNMUTE, member)
                            MemberPermission.ADMIN -> RoleChange(PermissionStep.REVOKE, member)
                            null -> null
                        }
                    }
                }
            }
            RinloDialogAction(stringResource(Res.string.dismiss), back, modifier = Modifier.fillMaxWidth())
        } else {
            selected.target?.let { ModerationPerson(it, null) }
            selected.step.hint?.let {
                val hint = if (selected.step == PermissionStep.UNMUTE && roster.membersMuted)
                    Res.string.group_member_unmute_all_active else it
                AppText(stringResource(hint), style = RinloType.detail)
            }
            val eligible = selected.stillEligible(roster)
            if (busy) AppProgress(Modifier.fillMaxWidth())
            else if (failed || !eligible) AppText(
                stringResource(if (eligible) Res.string.group_manage_failed else Res.string.group_manage_changed),
                style = RinloType.detail, color = LocalRinloColors.current.error,
            )
            if (selected.step == PermissionStep.CHOOSE) {
                SettingsGroup {
                    SettingsRow(stringResource(Res.string.group_admin_grant), icon = SettingsIcon.ADMIN,
                        enabled = eligible, onClick = { decision = selected.copy(step = PermissionStep.GRANT) })
                    SettingsRow(stringResource(Res.string.group_member_mute), icon = SettingsIcon.ROOMS,
                        enabled = eligible, onClick = { decision = selected.copy(step = PermissionStep.MUTE) })
                }
            } else RinloDialogAction(
                stringResource(selected.step.title),
                onClick = {
                    if (!busy && decision == selected && selected.stillEligible(latest)) {
                        busy = true
                        failed = false
                        scope.launch {
                            try {
                                val observed = withTimeoutOrNull(25_000L) {
                                    if (latest.joinedSelf(ownId)?.role != GroupRole.OWNER ||
                                        !selected.stillEligible(latest)
                                    ) return@withTimeoutOrNull false
                                    selected.submit(moderation, roster.roomId)
                                    snapshotFlow { selected.reflectedIn(latest) }.first { it }
                                }
                                if (observed == true) decision = null else failed = true
                            } catch (_: Exception) {
                                currentCoroutineContext().ensureActive()
                                failed = true
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
                enabled = !busy && eligible,
                primary = selected.step == PermissionStep.GRANT || selected.step == PermissionStep.MUTE_ALL ||
                    selected.step == PermissionStep.UNMUTE,
                destructive = selected.step == PermissionStep.REVOKE || selected.step == PermissionStep.MUTE,
                modifier = Modifier.fillMaxWidth(),
            )
            RinloDialogAction(stringResource(Res.string.nickname_cancel), back, enabled = !busy,
                modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun ModerationPerson(member: GroupMember, onClick: (() -> Unit)?) {
    val name = accountDisplayName(member.displayName, member.userId)
    val role = stringResource(member.permission?.label ?: return)
    val account = visibleAccountNumber(member.userId)?.let { stringResource(Res.string.moments_profile_account, it) }
        ?: member.userId.removePrefix("@").substringBefore(':').takeUnless { it == name }
    AppListItem(
        title = name, summary = listOfNotNull(account, role).joinToString(" | "),
        leading = { IdentityAvatar(name, 36.dp, member.avatarUrl, member.userId) }, compact = true, onClick = onClick,
    )
}
