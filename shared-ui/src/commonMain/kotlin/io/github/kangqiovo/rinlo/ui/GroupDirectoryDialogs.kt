package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private const val GroupNumberDigits = 8
private const val ReviewRefreshMillis = 6_000L

private fun String.isGroupNumber() =
    length == GroupNumberDigits && first() in '1'..'9' && all { it in '0'..'9' }

/** One operation at a time. On an ambiguous failure, retry reads the server state before any new write. */
private class DirectoryTask<T : Any>(private val scope: CoroutineScope) {
    var value by mutableStateOf<T?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    var error by mutableStateOf<StringResource?>(null)
        private set
    var notice by mutableStateOf<StringResource?>(null)
        private set
    // Even a fast foreground operation returning the same data supersedes an older read.
    var revision by mutableStateOf(0)
        private set

    fun clear() {
        value = null
        error = null
        notice = null
    }

    /** An acknowledgement belongs to the previous action, never to the next applicant. */
    fun dismissNotice() {
        notice = null
    }

    fun update(next: T, message: StringResource? = notice) {
        value = next
        notice = message
    }

    fun fail(failure: Exception) {
        error = when (failure) {
            is TimeoutCancellationException -> Res.string.group_directory_timeout
            is CancellationException -> throw failure
            is GroupDirectoryException -> when (failure.reason) {
                GroupDirectoryError.NOT_FOUND -> Res.string.group_directory_not_found
                GroupDirectoryError.LIMITED -> Res.string.group_directory_limited
                GroupDirectoryError.FORBIDDEN -> Res.string.group_directory_forbidden
                GroupDirectoryError.FAILED -> Res.string.group_directory_failed
            }
            else -> Res.string.group_directory_failed
        }
        value = null
        notice = null
    }

    fun start(success: StringResource? = null, onDone: (T) -> Unit = {}, action: suspend () -> T) {
        if (running || !scope.isActive) return
        revision++
        running = true
        error = null
        notice = null
        scope.launch {
            try {
                val response = withTimeout(30_000L) { action() }
                ensureActive()
                update(response, success)
                onDone(response)
            } catch (failure: Exception) {
                ensureActive()
                fail(failure)
            } finally {
                running = false
            }
        }
    }
}

@Composable
private fun DirectoryFeedback(task: DirectoryTask<*>) {
    if (task.running) AppProgress(Modifier.fillMaxWidth())
    val text = task.error ?: task.notice ?: return
    AppText(
        stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = RinloType.detail,
        color = if (task.error == null) LocalRinloColors.current.muted else LocalRinloColors.current.error,
    )
}

@Composable
internal fun AddGroupDialog(
    directory: GroupDirectory,
    rooms: List<DirectRoom>,
    canOpen: Boolean,
    onDismiss: () -> Unit,
    onOpen: (DirectRoom) -> Unit,
) = key(directory) {
    val scope = rememberCoroutineScope()
    val task = remember { DirectoryTask<GroupSearchResult>(scope) }
    var input by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val search: () -> Unit = {
        val number = input
        if (number.isGroupNumber() && !task.running) {
            focus.clearFocus(force = true)
            task.start { directory.lookup(number).also { check(it.number == number) } }
        }
    }
    val result = task.value?.takeIf { it.number == input }
    val invalid = input.length > GroupNumberDigits || input.startsWith('0') || input.any { it !in '0'..'9' }
    RinloDialog(
        show = true, onDismiss = onDismiss, title = stringResource(Res.string.group_add_by_number),
        placement = DialogPlacement.Bottom, dismissOnOutside = false,
        translucentGlass = true, scrollContent = true,
    ) {
        AppField(
            value = input,
            onValueChange = { next ->
                if (!task.running && input != next) {
                    // Preserve the whole paste. A longer identifier may have a valid group's prefix.
                    input = next
                    task.clear()
                }
            },
            label = stringResource(Res.string.group_number_hint),
            modifier = Modifier.fillMaxWidth(), fieldModifier = Modifier.testTag("rinlo-group-number"),
            enabled = !task.running, invalid = invalid,
            helper = if (invalid) stringResource(Res.string.group_number_invalid) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }, onDone = { search() }),
        )
        DirectoryFeedback(task)
        if (result != null) {
            var preview by remember(result) { mutableStateOf(false) }
            result.banner?.let { GroupCover(it) }
            val name = result.name.ifBlank { result.number }
            SettingsRow(name, summary = stringResource(Res.string.group_preview_open),
                leading = { IdentityAvatar(name, size = 44.dp) }, enabled = !task.running,
                onClick = { if (!task.running) preview = true })
            if (result.description.isNotBlank()) AppText(result.description, style = RinloType.detail)
            if (preview) GroupPreviewSheet(onDismiss = { preview = false }) {
                // Discovery supplies public fields only. Never fetch the private room or request list.
                ProfileSummary(name, result.number, result.description, result.banner)
            }
            when (result.status) {
                GroupSearchStatus.AVAILABLE -> RinloDialogAction(
                    stringResource(Res.string.group_join_apply),
                    onClick = {
                        if (!task.running && result.number == input && task.value == result) {
                            focus.clearFocus(force = true)
                            task.start {
                                directory.apply(result.number).also { check(it.number == result.number) }
                                    .copy(banner = result.banner)
                            }
                        }
                    },
                    enabled = !task.running, primary = true, modifier = Modifier.fillMaxWidth(),
                )
                GroupSearchStatus.PENDING -> AppText(stringResource(Res.string.group_join_pending), style = RinloType.detail)
                GroupSearchStatus.INVITED, GroupSearchStatus.JOINED -> {
                    // Directory lookup cannot accept an invite. Route through the current synced room.
                    val room = rooms.firstOrNull {
                        it.id == result.roomId && it.group != null &&
                            (it.membership == DirectMembership.INVITED || it.membership == DirectMembership.JOINED)
                    }
                    if (room == null) AppText(stringResource(Res.string.group_join_syncing), style = RinloType.detail)
                    else RinloDialogAction(
                        stringResource(when {
                            room.membership == DirectMembership.INVITED -> Res.string.group_join_invitation
                            LocalMemberFeatures.current.chat -> Res.string.group_join_open
                            else -> Res.string.group_preview_open
                        }),
                        onClick = {
                            if (canOpen && !task.running && result.number == input && task.value == result) {
                                onDismiss()
                                onOpen(room)
                            }
                        },
                        enabled = canOpen && !task.running, primary = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        RinloDialogAction(
            stringResource(when {
                task.error != null -> Res.string.host_retry
                result != null -> Res.string.group_join_check
                else -> Res.string.group_number_search
            }),
            search, primary = result == null, enabled = input.isGroupNumber() && !task.running,
            modifier = Modifier.fillMaxWidth(),
        )
        RinloDialogAction(stringResource(Res.string.nickname_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun GroupNumberRow(directory: GroupDirectory, room: DirectRoom) =
    GroupProfileEntry(directory, room, onDismiss = null)

@Composable
internal fun GroupProfileDialog(directory: GroupDirectory, room: DirectRoom, onDismiss: () -> Unit) =
    GroupProfileEntry(directory, room, onDismiss)

@Composable
internal fun GroupProfilePreview(
    directory: GroupDirectory, room: DirectRoom, onMembers: (() -> Unit)?, onDismiss: () -> Unit,
) = key(directory, room.id, room.group?.role) {
    val scope = rememberCoroutineScope()
    val task = remember { DirectoryTask<GroupNumberInfo>(scope) }
    fun read() = task.start {
        directory.info(room.id).also { check(it.number.isGroupNumber()) }.copy(requests = emptyList())
    }
    LaunchedEffect(Unit) { read() }
    GroupPreviewSheet(onDismiss) {
        DirectoryFeedback(task)
        val info = task.value
        if (info != null) ProfileSummary(room, info)
        else if (task.error != null) RinloDialogAction(stringResource(Res.string.host_retry), ::read,
            primary = true, modifier = Modifier.fillMaxWidth())
        if (onMembers != null) SettingsRow(stringResource(Res.string.group_members), SettingsIcon.MEMBERS,
            onClick = onMembers)
    }
}

@Composable
private fun GroupPreviewSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    RinloDialog(show = true, title = stringResource(Res.string.group_profile), onDismiss = onDismiss,
        placement = LocalDialogPlacement.current ?: DialogPlacement.Bottom,
        scrollContent = true, translucentGlass = true, dismissOnOutside = false) {
        content()
        RinloDialogAction(stringResource(Res.string.dismiss), onDismiss, modifier = Modifier.fillMaxWidth())
    }
}

private fun GroupNumberInfo.currentRequest(selected: GroupJoinRequest) =
    requests.firstOrNull { it.id == selected.id && it.userId == selected.userId }

// The review endpoint omits the banner and does not renew the owner's publication.
private suspend fun GroupDirectory.pending(roomId: String, profile: GroupNumberInfo): GroupNumberInfo {
    val latest = review(roomId)
    check(latest.number == profile.number)
    return profile.copy(searchable = latest.searchable, requests = latest.requests)
}

@Composable
private fun GroupProfileEntry(directory: GroupDirectory, room: DirectRoom, onDismiss: (() -> Unit)?) {
    val role = room.group?.role
    val owner = role == GroupRole.OWNER
    val manager = owner || role == GroupRole.ADMIN
    // The inbox is a privileged entry point. A regular member can only open the public profile via settings.
    if (role == null || room.membership != DirectMembership.JOINED || (onDismiss != null && !manager)) {
        if (onDismiss != null) LaunchedEffect(room.id) { onDismiss() }
        return
    }
    // A role change disposes the coroutine scope, drafts, selection and confirmation together.
    key(directory, room.id, role, onDismiss != null) {
        val scope = rememberCoroutineScope()
        val task = remember { DirectoryTask<GroupNumberInfo>(scope) }
        var open by remember { mutableStateOf(onDismiss != null) }
        fun read() {
            if (task.running) return
            // Never redisplay a cached list while the server rechecks membership on reopen.
            task.clear()
            task.start {
                val profile = directory.info(room.id)
                check(profile.number.isGroupNumber())
                if (manager) profile else profile.copy(requests = emptyList())
            }
        }
        LaunchedEffect(Unit) { read() }
        val count = if (manager) task.value?.requests?.size ?: 0 else 0
        val label = stringResource(Res.string.group_profile)
        if (onDismiss == null) SettingsRow(
            title = label, icon = SettingsIcon.ACCOUNT_ID,
            value = if (task.error != null) stringResource(Res.string.host_retry) else task.value?.number,
            trailing = when {
                task.running && task.value == null -> ({ AppProgress() })
                count > 0 -> ({ ContactRequestBadge(count) })
                else -> null
            },
            onClick = {
                if (!open) {
                    open = true
                    read()
                }
            },
        )
        if (open) {
            val info = task.value
            // A server denial can arrive before the updated Matrix role. Retrying must start from the profile.
            val forbidden = task.error == Res.string.group_directory_forbidden
            var selection by remember(forbidden) { mutableStateOf<GroupJoinRequest?>(null) }
            var unpublish by remember(forbidden) { mutableStateOf(false) }
            var draft by remember(forbidden) { mutableStateOf<String?>(null) }
            val editing = draft
            val target = if (manager) selection?.let { info?.currentRequest(it) } else null
            var approve by remember(target) { mutableStateOf<Boolean?>(null) }
            val window = LocalWindowInfo.current
            if (manager && info != null && info.searchable && window.isWindowFocused &&
                !task.running && editing == null && !unpublish
            ) LaunchedEffect(info, task.revision) {
                val revision = task.revision
                fun stillReviewing() = task.revision == revision && task.value == info && !task.running &&
                    draft == null && !unpublish && window.isWindowFocused
                while (isActive) {
                    delay(ReviewRefreshMillis)
                    if (!stillReviewing()) break
                    val next = try {
                        withTimeout(15_000L) { directory.pending(room.id, info) }
                    } catch (failure: Exception) {
                        ensureActive()
                        if (stillReviewing()) {
                            selection = null
                            task.fail(failure)
                        }
                        break
                    }
                    ensureActive()
                    if (!stillReviewing()) break
                    val selected = selection
                    selection = selected?.let(next::currentRequest)
                    if (selected != null && selection == null) {
                        task.update(next, Res.string.group_review_no_longer_pending)
                    } else {
                        task.update(next)
                    }
                    if (next != info) break
                }
            }
            val back: () -> Unit = {
                when {
                    approve != null -> approve = null
                    selection != null -> selection = null
                    unpublish -> unpublish = false
                    editing != null && !task.running -> draft = null
                    editing != null -> Unit
                    onDismiss != null -> onDismiss()
                    else -> open = false
                }
            }
            RinloDialog(
                show = true, onDismiss = back,
                title = when {
                    target != null -> stringResource(Res.string.group_join_requests)
                    editing != null -> stringResource(Res.string.group_description_edit)
                    unpublish -> stringResource(Res.string.group_number_disable)
                    else -> label
                },
                summary = room.label.takeIf { target != null || editing != null || unpublish },
                placement = LocalDialogPlacement.current ?: DialogPlacement.Bottom,
                scrollContent = true, translucentGlass = true, dismissOnOutside = false,
            ) {
                DirectoryFeedback(task)
                if (info == null) {
                    if (!task.running) RinloDialogAction(
                        stringResource(Res.string.host_retry), ::read, primary = true, modifier = Modifier.fillMaxWidth(),
                    )
                } else if (owner && unpublish) {
                    AppText(stringResource(Res.string.group_number_disable_hint), style = RinloType.detail)
                    RinloDialogAction(stringResource(Res.string.group_number_disable_confirm), {
                        if (!task.running && task.value == info && unpublish) {
                            unpublish = false
                            task.start {
                                directory.setSearchable(room.id, false).also { check(it.number == info.number && !it.searchable) }
                            }
                        }
                    }, destructive = true, modifier = Modifier.fillMaxWidth())
                } else if (manager && editing != null) {
                    EditGroupDescription(editing, info.description, task.running, change = { draft = it }) { text ->
                        if (!task.running && task.value == info && draft == editing) {
                            task.start(Res.string.group_description_saved, onDone = { draft = null }) {
                                directory.setDescription(room.id, text).also { check(it.number == info.number) }
                            }
                        }
                    }
                } else if (target == null) {
                    ProfileSummary(room, info)
                    if (owner && onDismiss == null) {
                        GroupCoverControls(info.banner != null, task.running) { banner ->
                            if (!task.running && task.value?.number == info.number && task.value?.banner == info.banner) {
                                task.start {
                                    directory.setBanner(room.id, banner).also {
                                        check(it.number == info.number && it.banner == banner)
                                    }
                                }
                            }
                        }
                    }
                    if (manager) GroupManagerControls(info, task.running,
                        edit = {
                            if (!task.running && task.value == info) {
                                task.dismissNotice()
                                draft = info.description
                            }
                        },
                        select = {
                            if (!task.running && task.value == info) {
                                task.dismissNotice()
                                selection = it
                            }
                        },
                        toggle = if (!owner) null else { enabled ->
                            if (!task.running && task.value == info && enabled != info.searchable) {
                                task.dismissNotice()
                                if (!enabled) unpublish = true
                                else task.start {
                                    directory.setSearchable(room.id, true).also { check(it.number == info.number && it.searchable) }
                                }
                            }
                        },
                    )
                } else {
                    Applicant(target, null)
                    val decision = approve
                    if (decision == null) {
                        RinloDialogAction(stringResource(Res.string.group_join_approve), { approve = true },
                            primary = true, modifier = Modifier.fillMaxWidth())
                        RinloDialogAction(stringResource(Res.string.group_join_decline), { approve = false },
                            destructive = true, modifier = Modifier.fillMaxWidth())
                    } else {
                        AppText(stringResource(if (decision) Res.string.group_join_confirm_invite
                            else Res.string.group_join_confirm_decline), style = RinloType.detail)
                        RinloDialogAction(
                            stringResource(if (decision) Res.string.group_settings_confirm_invite else Res.string.group_join_decline_action),
                            onClick = {
                                if (!task.running && task.value == info && selection == target && approve == decision) {
                                    selection = null
                                    var stale = false
                                    task.start(
                                        if (decision) Res.string.chat_invite_sent else Res.string.group_join_declined,
                                        onDone = { next ->
                                            if (stale) task.update(next, Res.string.group_review_no_longer_pending)
                                        },
                                    ) {
                                        val next = try {
                                            directory.decide(room.id, target.id, decision)
                                        } catch (failure: GroupDirectoryException) {
                                            if (failure.reason != GroupDirectoryError.NOT_FOUND) throw failure
                                            // A second reviewer may have won the race. Re-read, never replay.
                                            stale = true
                                            directory.pending(room.id, info)
                                        }
                                        check(next.number == info.number && next.requests.none { it.id == target.id })
                                        next
                                    }
                                }
                            },
                            primary = decision, destructive = !decision, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                RinloDialogAction(stringResource(if (target == null && editing == null && !unpublish)
                    Res.string.dismiss else Res.string.nickname_cancel),
                    back, enabled = editing == null || !task.running, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ProfileSummary(room: DirectRoom, info: GroupNumberInfo) =
    ProfileSummary(room.label, info.number, info.description, info.banner, room, info.createdAt)

@Composable
private fun ProfileSummary(
    name: String, number: String, description: String, banner: String?, room: DirectRoom? = null, createdAt: Long = 0,
) {
    banner?.let { GroupCover(it) }
    val count = room?.group?.memberCount
    val members = count?.let { pluralStringResource(Res.plurals.group_member_count, it, it) }
    val created = createdAt.takeIf { it > 0 }?.let {
        stringResource(Res.string.group_profile_created, formatTimeWithSeconds(it))
    }
    AppListItem(name, listOfNotNull(members, created).joinToString(" | "),
        leading = { if (room != null) RoomIdentityAvatar(room, size = 52.dp) else IdentityAvatar(name, size = 52.dp) })
    val copy = rememberCopyDirectText()
    var copyFailed by remember(number) { mutableStateOf(false) }
    SettingsRow(
        title = stringResource(Res.string.group_number_copy), icon = SettingsIcon.COPY,
        value = number, showArrow = false,
        onClick = { copyFailed = runCatching { copy(number) }.isFailure },
    )
    if (copyFailed) AppText(stringResource(Res.string.group_number_copy_failed), color = LocalRinloColors.current.error)
    AppSectionTitle(stringResource(Res.string.group_description))
    if (description.isBlank()) AppText(stringResource(Res.string.group_description_empty),
        style = RinloType.detail, color = LocalRinloColors.current.muted)
    else AppText(description, style = RinloType.detail)
}

@Composable
private fun EditGroupDescription(
    draft: String, original: String, busy: Boolean, change: (String) -> Unit, save: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    // Count Unicode code points just like the directory, including newlines and astral characters.
    val length = draft.indices.count { i -> i == 0 || !draft[i].isLowSurrogate() || !draft[i - 1].isHighSurrogate() }
    val valid = length <= 300 && draft.none {
        (it.isISOControl() && it != '\n') ||
            (it.category == CharCategory.FORMAT && it != '\u200C' && it != '\u200D')
    }
    val canSave = !busy && valid && draft.trim() != original
    AppField(
        value = draft, onValueChange = { change(it.replace("\r\n", "\n").replace('\r', '\n').take(602)) },
        label = stringResource(Res.string.group_description),
        fieldModifier = Modifier.testTag("rinlo-group-description"), modifier = Modifier.fillMaxWidth(),
        maxLines = 6, enabled = !busy, invalid = !valid,
        helper = stringResource(Res.string.group_description_hint, length),
    )
    RinloDialogAction(stringResource(Res.string.group_settings_save), {
        if (canSave) {
            focus.clearFocus(force = true)
            save(draft.trim())
        }
    }, primary = true, enabled = canSave, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun GroupManagerControls(
    info: GroupNumberInfo, busy: Boolean, edit: () -> Unit, select: (GroupJoinRequest) -> Unit, toggle: ((Boolean) -> Unit)?,
) {
    SettingsRow(title = stringResource(Res.string.group_description_edit), icon = SettingsIcon.EDIT,
        enabled = !busy, onClick = edit)
    if (toggle == null) {
        SettingsRow(
            title = stringResource(if (info.searchable) Res.string.group_search_on else Res.string.group_search_off),
            icon = SettingsIcon.SEARCH,
            summary = stringResource(Res.string.group_search_owner_only),
            showArrow = false,
        )
    } else Box(Modifier.fillMaxWidth().testTag("rinlo-group-searchable")) {
        AppSwitchItem(
            stringResource(Res.string.group_number_searchable), stringResource(Res.string.group_number_searchable_hint),
            checked = info.searchable, enabled = !busy, onCheckedChange = toggle,
        )
    }
    AppSectionTitle(stringResource(Res.string.group_join_requests))
    if (info.requests.isEmpty()) AppText(
        stringResource(Res.string.group_join_empty), style = RinloType.detail, color = LocalRinloColors.current.muted,
    ) else {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
            items(info.requests, key = GroupJoinRequest::id) { request ->
                Applicant(request, if (busy) null else ({ select(request) }))
            }
        }
    }
}

@Composable
private fun Applicant(request: GroupJoinRequest, onClick: (() -> Unit)?) {
    val name = accountDisplayName(request.name, request.userId)
    val identity = visibleAccountNumber(request.userId)?.let { stringResource(Res.string.moments_profile_account, it) }
        ?: accountDisplayName(null, request.userId)
    AppListItem(
        title = name, summary = identity,
        leading = { IdentityAvatar(name, size = 36.dp) }, compact = true, onClick = onClick,
    )
}
