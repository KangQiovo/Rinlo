package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

private fun GroupMember.canReceiveGroup(ownId: String): Boolean =
    membership == DirectMembership.JOINED && role != GroupRole.OWNER &&
        userId != ownId && userId.substringAfter(':') == ownId.substringAfter(':') &&
        userId.substringBefore(':') != "@conduit" && (powerLevel == 0L || powerLevel == 50L)

@Composable
internal fun GroupLifecycleRows(lifecycle: GroupLifecycle, roster: GroupRoster, ownId: String) {
    val current by rememberUpdatedState(roster)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var choosing by remember { mutableStateOf(false) }
    var disband by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<GroupMember?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val transfer = stringResource(Res.string.group_lifecycle_transfer)
    val dissolve = stringResource(Res.string.group_lifecycle_disband)
    SettingsRow(transfer, SettingsIcon.SWITCH_ACCOUNT, onClick = { choosing = true })
    SettingsRow(dissolve, SettingsIcon.SIGN_OUT, destructive = true, onClick = { disband = true })
    if (!choosing && !disband) return

    val candidate = selected
    val picking = !disband && candidate == null
    val back: () -> Unit = {
        if (!busy) {
            focus.clearFocus()
            if (selected != null) selected = null else choosing = false
            failed = false
            disband = false
        }
    }
    fun valid(active: GroupRoster): Boolean =
        active.roomId == roster.roomId && active.joinedSelf(ownId)?.role == GroupRole.OWNER &&
            if (disband) candidate == null && !choosing else candidate != null &&
                candidate.canReceiveGroup(ownId) && active.joinedMember(active.roomId, candidate.userId) == candidate
    RinloDialog(
        show = true, onDismiss = back, placement = DialogPlacement.Bottom, translucentGlass = true,
        dismissOnOutside = false, scrollContent = true,
        title = if (disband) dissolve else if (picking) stringResource(Res.string.group_lifecycle_choose) else transfer,
    ) {
        if (picking) {
            var query by remember { mutableStateOf("") }
            val targets = remember(roster.members, ownId) { roster.members.filter { it.canReceiveGroup(ownId) } }
            val results = remember(targets, query) {
                val term = query.trim()
                targets.filter { accountDisplayName(it.displayName, it.userId).contains(term, true) ||
                    visibleAccountNumber(it.userId)?.contains(term) == true }
            }
            if (targets.isNotEmpty()) AppSearchField(
                query, { query = it }, stringResource(Res.string.group_settings_search),
                Modifier.fillMaxWidth().testTag("rinlo-owner-search"),
            )
            if (results.isEmpty()) AppText(
                stringResource(if (targets.isEmpty()) Res.string.group_manage_no_members else Res.string.home_no_matching_contacts),
                style = RinloType.detail, color = LocalRinloColors.current.muted,
            )
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 304.dp)) {
                items(results, key = { it.userId }) { member ->
                    ModerationPerson(member) {
                        focus.clearFocus()
                        selected = member
                    }
                }
            }
        } else {
            candidate?.let { ModerationPerson(it, null) }
            AppText(stringResource(if (disband) Res.string.group_lifecycle_close else Res.string.group_lifecycle_handoff),
                style = RinloType.detail)
            val eligible = valid(roster)
            if (busy) AppProgress(Modifier.fillMaxWidth())
            else if (failed || !eligible) AppText(
                stringResource(if (eligible) Res.string.group_lifecycle_failed else Res.string.group_manage_changed),
                style = RinloType.detail, color = LocalRinloColors.current.error,
            )
            RinloDialogAction(
                stringResource(if (disband) Res.string.group_lifecycle_final else Res.string.group_lifecycle_confirm),
                onClick = {
                    if (!busy && valid(current) && selected == candidate) {
                        val change = if (disband) GroupOwnerChange.Disband
                            else GroupOwnerChange.Transfer(checkNotNull(candidate).userId)
                        busy = true
                        failed = false
                        scope.launch {
                            try {
                                failed = withTimeoutOrNull(27_000) {
                                    check(valid(current))
                                    lifecycle.apply(ownId, roster.roomId, change)
                                    true
                                } != true
                                if (!failed) {
                                    disband = false
                                    choosing = false
                                    selected = null
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
                primary = !disband, destructive = disband, enabled = eligible && !busy, modifier = Modifier.fillMaxWidth(),
            )
        }
        RinloDialogAction(stringResource(Res.string.nickname_cancel), back, enabled = !busy, modifier = Modifier.fillMaxWidth())
    }
}
