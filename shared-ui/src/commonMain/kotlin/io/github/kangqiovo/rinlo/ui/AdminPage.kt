package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.*
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

data class RinloAdminActions(
    val load: (AdminSection, Int, String, Boolean, AdminAccountFilter) -> Unit,
    val refresh: () -> Unit,
    val openRoom: (String) -> Unit,
    val previewRoomCleanup: (String, Int, AdminCleanupScope) -> Unit,
    val applyRoomCleanup: (AdminRoomCleanup.Preview, String) -> Unit,
    val discardRoomCleanup: (String) -> Unit,
    val lock: (String, Boolean, String, Int?) -> Unit,
    val deactivate: (String, String, String) -> Unit,
    val resetNickname: (AdminUser) -> Unit,
    val markTest: (String, Boolean) -> Unit,
    val createInvite: (Int) -> Unit,
    val revokeInvite: (String) -> Unit,
    val previewAnnouncement: (AdminAnnouncementDraft) -> Unit,
    val saveAnnouncement: (AdminAnnouncementDraft, String?, Long?) -> Unit,
    val withdrawAnnouncement: (String, Long) -> Unit,
    val deleteMoment: (AdminMoment, String) -> Unit,
    val dismissIssuedInvite: () -> Unit,
    val dismissFeedback: () -> Unit,
    val copyInvite: (String) -> Unit,
    val setAdministrator: (AdminUser, Boolean, String) -> Unit = { _, _, _ -> },
    val setDebugPolicy: (AdminDebugPolicy, Boolean, String, String) -> Unit = { _, _, _, _ -> },
    val startBackup: (String, Boolean) -> Unit = { _, _ -> },
    val probeService: (AdminService?) -> Unit = {},
    val sendPasswordResetEmail: (AdminUser) -> Unit = {},
    val decide: (AdminApprovalRequest, Boolean, String) -> Unit = { _, _, _ -> },
    val resolveReport: (AdminReport, AdminReportStatus) -> Unit = { _, _ -> },
    val resolveAppeal: (AdminAppeal, AppealStatus) -> Unit = { _, _ -> },
    val appealEvidence: suspend (AdminAppeal) -> ByteArray? = { null },
    val loadMemberFeatures: suspend (AdminUser) -> MemberFeatures? = { null },
    val setMemberFeatures: (AdminUser, MemberFeatures, String) -> Unit = { _, _, _ -> },
)

data class RinloAdmin(
    val state: AdminState,
    val actions: RinloAdminActions,
    val liveStorage: AdminStorageSample? = null,
)

internal val AdminSection.title: StringResource
    get() = when (this) {
        AdminSection.OVERVIEW -> Res.string.admin_overview
        AdminSection.APPROVALS -> Res.string.admin_approvals
        AdminSection.SERVICES -> Res.string.admin_services
        AdminSection.DEBUG_POLICY -> Res.string.admin_debug_title
        AdminSection.USERS -> Res.string.admin_users
        AdminSection.REGISTRATIONS -> Res.string.admin_registrations
        AdminSection.ROOMS -> Res.string.admin_rooms
        AdminSection.INVITES -> Res.string.admin_invites
        AdminSection.REPORTS -> Res.string.admin_reports
        AdminSection.APPEALS -> Res.string.admin_appeals
        AdminSection.RECALLS -> Res.string.admin_recalls
        AdminSection.INCIDENTS -> Res.string.admin_incidents
        AdminSection.DIAGNOSTICS -> Res.string.admin_diagnostics_title
        AdminSection.ANNOUNCEMENTS -> Res.string.admin_announcements
        AdminSection.MOMENTS -> Res.string.admin_moments
    }

private val AdminSection.icon: SettingsIcon
    get() = when (this) {
        AdminSection.OVERVIEW -> SettingsIcon.OVERVIEW
        AdminSection.APPROVALS -> SettingsIcon.PERMISSIONS
        AdminSection.SERVICES -> SettingsIcon.SERVICES
        AdminSection.DEBUG_POLICY -> SettingsIcon.APP_UPDATE
        AdminSection.USERS -> SettingsIcon.MEMBERS
        AdminSection.REGISTRATIONS -> SettingsIcon.RANK
        AdminSection.ROOMS -> SettingsIcon.ROOMS
        AdminSection.INVITES -> SettingsIcon.INVITES
        AdminSection.REPORTS -> SettingsIcon.NOTIFICATIONS
        AdminSection.APPEALS -> SettingsIcon.EMAIL
        AdminSection.RECALLS -> SettingsIcon.RECALLS
        AdminSection.INCIDENTS -> SettingsIcon.DIAGNOSTICS
        AdminSection.DIAGNOSTICS -> SettingsIcon.LANGUAGE
        AdminSection.ANNOUNCEMENTS -> SettingsIcon.ANNOUNCEMENTS
        AdminSection.MOMENTS -> SettingsIcon.MOMENTS
    }

@Composable
private fun AdminSectionRow(
    section: AdminSection, state: AdminState, enabled: Boolean = true, onSelect: (AdminSection) -> Unit,
) {
    val pending = state.pendingAppeals?.takeIf { section == AdminSection.APPEALS && it > 0 }
    SettingsRow(stringResource(section.title), icon = section.icon, enabled = enabled,
        value = pending?.let { stringResource(Res.string.admin_appeal_count, it) },
        onClick = { if (enabled) onSelect(section) })
}

@Composable
private fun AdminModerationShortcuts(state: AdminState, actions: RinloAdminActions) {
    SettingsGroup(stringResource(Res.string.admin_moderation_shortcuts)) {
        for (section in listOf(AdminSection.APPEALS, AdminSection.REPORTS, AdminSection.RECALLS,
            AdminSection.ROOMS, AdminSection.USERS)) {
            AdminSectionRow(section, state, enabled = !state.busy) {
                actions.load(it, 1, "", false, AdminAccountFilter.ALL)
            }
        }
    }
}

@Composable
internal fun AdminMenu(topPadding: Dp, state: AdminState, onSelect: (AdminSection) -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 720.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 12.dp, bottom = 24.dp),
        ) {
            if (state.approvalMode != AdminApprovalMode.SELF) item {
                Box(Modifier.padding(bottom = 12.dp)) { AdminApprovalNote(state) }
            }
            for ((title, sections) in AdminSection.entries.groupBy { it.category }) {
                item {
                    SettingsGroup(stringResource(title), cardModifier = Modifier.padding(bottom = 10.dp)) {
                        for (section in sections) AdminSectionRow(section, state, onSelect = onSelect)
                    }
                }
            }
        }
    }
}

private val AdminSection.category: StringResource
    get() = when (this) {
        AdminSection.OVERVIEW, AdminSection.SERVICES, AdminSection.INCIDENTS, AdminSection.DIAGNOSTICS, AdminSection.DEBUG_POLICY ->
            Res.string.admin_group_service
        AdminSection.APPROVALS, AdminSection.USERS, AdminSection.REGISTRATIONS, AdminSection.INVITES, AdminSection.APPEALS ->
            Res.string.admin_group_users
        AdminSection.REPORTS, AdminSection.RECALLS, AdminSection.ROOMS, AdminSection.ANNOUNCEMENTS, AdminSection.MOMENTS ->
            Res.string.admin_group_content
    }

private sealed interface AdminPrompt {
    data class Diagnostic(val item: AdminDiagnostic) : AdminPrompt
    data class Report(val report: AdminReport, val decision: AdminReportStatus) : AdminPrompt
    data class Appeal(val item: AdminAppeal, val decision: AppealStatus?) : AdminPrompt
    data class Backup(val job: AdminBackupJob, val mode: AdminApprovalMode, val approverId: String?) : AdminPrompt
    data class DebugPolicy(val previous: AdminDebugPolicy, val disabled: Boolean) : AdminPrompt
    data class Review(val request: AdminApprovalRequest) : AdminPrompt
    data class ChangeRole(val user: AdminUser) : AdminPrompt
    data class Features(val user: AdminUser) : AdminPrompt
    data class SendResetEmail(val user: AdminUser) : AdminPrompt
    data class Lock(val user: AdminUser) : AdminPrompt
    data class Deactivate(val user: AdminUser) : AdminPrompt
    data class ResetNickname(val user: AdminUser, val replacement: String) : AdminPrompt
    data class MarkTest(val user: AdminUser, val test: Boolean) : AdminPrompt
    data class Revoke(val invite: AdminInvite) : AdminPrompt
    data class Withdraw(val announcement: AdminAnnouncement) : AdminPrompt
    data object NewInvite : AdminPrompt
    data class Room(val id: String) : AdminPrompt
    data class Announcement(val existing: AdminAnnouncement?) : AdminPrompt
    data class DeleteMoment(val post: AdminMoment) : AdminPrompt
}

@Composable
internal fun AdminPage(admin: RinloAdmin, topPadding: Dp, foreground: Boolean = true) {
    val state = admin.state
    val actions = admin.actions
    val section = state.section
    var prompt by remember(state.administratorId, section, state.accountFilter) { mutableStateOf<AdminPrompt?>(null) }
    var search by remember(state.administratorId, section, state.userSearch) { mutableStateOf(defaultServerIdentifierLabel(state.userSearch)) }
    val page = when (section) {
        AdminSection.OVERVIEW, AdminSection.SERVICES, AdminSection.APPROVALS, AdminSection.DEBUG_POLICY -> null
        AdminSection.USERS -> state.users
        AdminSection.REGISTRATIONS -> state.registrations
        AdminSection.ROOMS -> state.rooms
        AdminSection.INVITES -> state.invites
        AdminSection.REPORTS -> state.reports
        AdminSection.APPEALS -> state.appeals
        AdminSection.RECALLS -> state.recalls
        AdminSection.INCIDENTS -> state.incidents
        AdminSection.DIAGNOSTICS -> state.diagnostics?.page
        AdminSection.ANNOUNCEMENTS -> state.announcements
        AdminSection.MOMENTS -> state.moments
    }
    if (state.administratorId == null) return
    val list = rememberLazyListState()
    // A failed refresh clears all actionable overview data. Retain only the
    // maintenance hint while this administrator remains on the same page.
    val backup = state.overview?.backupJob
    var localBackupPending by remember(state.administratorId, section) { mutableStateOf(false) }
    LaunchedEffect(backup) {
        if (backup != null) localBackupPending = backup.local && backup.inProgress
    }
    if (foreground && section == AdminSection.APPROVALS && !state.busy && state.failure == null && prompt == null) {
        LaunchedEffect(state.administratorId, state.approvals) {
            delay(10_000L)
            actions.refresh()
        }
    }
    LaunchedEffect(section, state.accountFilter, state.userSearch, page?.page, state.failure, state.feedback) {
        if (prompt == null && state.failure == null && (page != null || state.feedback != null)) list.scrollToItem(0)
    }
    if (foreground && !state.busy && prompt == null) state.failure?.let { failure ->
        val text = when {
            section == AdminSection.REPORTS && failure == AdminFailureKind.CONFLICT -> Res.string.admin_report_conflict
            section == AdminSection.OVERVIEW && failure == AdminFailureKind.UNAVAILABLE &&
                (localBackupPending || backup?.local == true) -> Res.string.server_backup_local_recheck
            else -> failure.message
        }
        OperationIssueDialog(stringResource(text), secure = true)
    }
    PageWithRefresh(
        loading = state.loading && prompt == null,
        showLoading = page == null && (section != AdminSection.APPROVALS || state.approvals.isEmpty()),
        onRefresh = actions.refresh,
        modifier = Modifier.fillMaxSize(),
        topContentPadding = topPadding,
        canRefresh = foreground && !state.busy && prompt == null,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
                state = list,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 12.dp, bottom = 24.dp),
            ) {
                item("tools") {
                    when (section) {
                        AdminSection.USERS -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppSearchField(search, { search = it.take(255) }, stringResource(Res.string.admin_search))
                            SettingsGroup {
                                SettingsChoice(stringResource(Res.string.admin_account_filter), SettingsIcon.MEMBERS,
                                    listOf(stringResource(Res.string.admin_account_all), stringResource(Res.string.admin_account_tests),
                                        stringResource(Res.string.admin_account_review)), state.accountFilter.ordinal) { index ->
                                    AdminAccountFilter.entries.getOrNull(index)?.let { filter ->
                                        if (filter != state.accountFilter) actions.load(section, 1, search.trim(), false, filter)
                                    }
                                }
                            }
                            if (state.accountFilter == AdminAccountFilter.LOGIN_REVIEW) {
                                state.users?.loginReview?.let { report ->
                                    AdminStatus(stringResource(Res.string.admin_review_counts,
                                        report.scanned, report.needsReview, report.administrators))
                                }
                                AdminStatus(stringResource(Res.string.admin_review_guidance))
                            }
                            AppButton(stringResource(Res.string.admin_search), {
                                actions.load(section, 1, search.trim(), false, state.accountFilter)
                            }, enabled = !state.busy, primary = false, modifier = Modifier.fillMaxWidth())
                        }
                        AdminSection.REPORTS -> AdminReportTools(state, actions)
                        AdminSection.APPEALS -> AdminAppealTools(state, actions)
                        AdminSection.ROOMS, AdminSection.RECALLS -> AdminMetadataTools(
                            state, actions, search, onSearchChange = { search = it },
                        )
                        AdminSection.INCIDENTS -> AdminStatus(stringResource(Res.string.admin_incidents_retention))
                        AdminSection.DIAGNOSTICS -> AdminDiagnosticTools(state, actions)
                        AdminSection.SERVICES -> AdminServiceControls(state, actions.probeService)
                        AdminSection.REGISTRATIONS -> SettingsGroup {
                            SettingsSwitchForOrder(state.oldestFirst, !state.busy) {
                                actions.load(section, 1, "", it, AdminAccountFilter.ALL)
                            }
                        }
                        AdminSection.INVITES -> SettingsGroup {
                            SettingsRow(stringResource(Res.string.admin_new_invite), icon = SettingsIcon.EDIT,
                                enabled = !state.busy, onClick = { prompt = AdminPrompt.NewInvite })
                        }
                        AdminSection.ANNOUNCEMENTS -> SettingsGroup {
                            SettingsRow(stringResource(Res.string.admin_new_announcement), icon = SettingsIcon.EDIT,
                                enabled = !state.busy, onClick = { prompt = AdminPrompt.Announcement(null) })
                        }
                        else -> Unit
                    }
                }
                state.waiting?.let { pending ->
                    item("waiting") { AdminStatus(approvalWaitingText(pending)) }
                }
                state.feedback?.takeUnless { it.kind == AdminFeedbackKind.BACKUP_QUEUED &&
                    (backup?.state != AdminBackupState.QUEUED || state.busy) }?.let { feedback ->
                    item("feedback") {
                        SettingsGroup {
                            val message = if (feedback.roomMembershipsRemaining) Res.string.admin_partial_rooms
                                else feedback.kind.message
                            val repairs = feedback.nicknameRepairs.takeIf { it > 0 && feedback.kind == AdminFeedbackKind.ADMIN_GRANTED }
                            val expires = feedback.restrictedUntil?.takeIf { feedback.kind == AdminFeedbackKind.LOCKED }
                            val title = if (expires != null) stringResource(Res.string.account_locked_until, formatAdminTime(expires))
                                else stringResource(message)
                            SettingsRow(title, showArrow = false,
                                summary = repairs?.let { stringResource(Res.string.admin_role_renamed, it) },
                                value = stringResource(Res.string.announcement_close), onClick = actions.dismissFeedback)
                        }
                    }
                }
                page?.total?.let { total ->
                    item("total") { AdminStatus(stringResource(Res.string.admin_total, total, page.page)) }
                }
                if (page?.items?.isEmpty() == true && !state.loading) {
                    item("empty") { AdminStatus(stringResource(Res.string.admin_empty)) }
                }
                when (section) {
                    AdminSection.OVERVIEW -> {
                        // Capacity has its own deadline. Loading the inventory must neither hide
                        // a new volume reading nor make the last inventory look current.
                        val overview = state.overview.takeUnless { state.loading || state.checking }
                        if (overview == null && !state.busy && localBackupPending &&
                            state.failure == AdminFailureKind.UNAVAILABLE) item("backup-recheck") {
                            AdminStatus(stringResource(Res.string.server_backup_local_recheck))
                        }
                        if (overview != null) item("overview") { AdminOverviewCard(overview) }
                        if (overview != null && state.failure == null) item("moderation-links") {
                            AdminModerationShortcuts(state, actions)
                        }
                        if (overview != null || admin.liveStorage != null) {
                            item("storage") { AdminStorageCard(overview, state.administratorId, admin.liveStorage) }
                        }
                        if (overview != null) item("maintenance") {
                            AdminMaintenanceCard(overview, state) {
                                overview.backupJob?.let { prompt = AdminPrompt.Backup(it, state.approvalMode, state.approverId) }
                            }
                        }
                    }
                    AdminSection.APPROVALS -> {
                        if (!state.loading && state.approvals.isEmpty() && state.failure == null) {
                            item("no-approvals") { AdminStatus(stringResource(Res.string.admin_approval_empty)) }
                        }
                        items(state.approvals, key = AdminApprovalRequest::requestId) { request ->
                            AdminApprovalCard(request, state) { prompt = AdminPrompt.Review(request) }
                        }
                    }
                    AdminSection.DEBUG_POLICY -> state.debugPolicy?.let { previous ->
                        if (state.failure == null) item("debug-policy") {
                            AdminDebugCard(previous, state) { disabled -> prompt = AdminPrompt.DebugPolicy(previous, disabled) }
                        } else item("debug-refresh") { AdminStatus(stringResource(Res.string.admin_debug_refresh)) }
                    }
                    AdminSection.SERVICES -> items(state.services, key = AdminService::id) { service ->
                        AdminServiceCard(service, state, actions.probeService)
                    }
                    AdminSection.USERS -> items(state.users?.items.orEmpty(), key = AdminUser::userId) { user ->
                        AdminAccountCard(user, state, { prompt = AdminPrompt.ChangeRole(user) },
                            { prompt = AdminPrompt.Features(user) },
                            { prompt = AdminPrompt.SendResetEmail(user) }, { prompt = AdminPrompt.Lock(user) },
                            { prompt = AdminPrompt.ResetNickname(user, it) },
                            { prompt = AdminPrompt.Deactivate(user) }) { prompt = AdminPrompt.MarkTest(user, it) }
                    }
                    AdminSection.REGISTRATIONS -> items(state.registrations?.items.orEmpty(), key = AdminRegistration::userId) { user ->
                        SettingsGroup {
                            SettingsRow(accountDisplayName(user.nickname, user.userId), showArrow = false,
                                summary = stringResource(Res.string.admin_rank_row, user.rank, user.account, formatAdminTime(user.createdAt)))
                        }
                    }
                    AdminSection.ROOMS -> items(state.rooms?.items.orEmpty(), key = { it }) { room ->
                        SettingsGroup {
                            SettingsRow(defaultServerIdentifierLabel(room), enabled = !state.busy, onClick = {
                                prompt = AdminPrompt.Room(room)
                                actions.openRoom(room)
                            })
                        }
                    }
                    AdminSection.INVITES -> items(state.invites?.items.orEmpty(), key = AdminInvite::id) { invite ->
                        SettingsGroup {
                            val inviteStatus = when {
                                invite.revokedAt != null -> Res.string.admin_invite_revoked
                                invite.usedAt != null -> Res.string.admin_invite_used
                                invite.reservedAt != null -> Res.string.admin_invite_reserved
                                invite.expiresAt <= adminNowMillis() -> Res.string.admin_invite_expired
                                else -> Res.string.admin_invite_available
                            }
                            SettingsRow(invite.id, summary = stringResource(Res.string.admin_invite_expires, formatAdminTime(invite.expiresAt)),
                                value = stringResource(inviteStatus), showArrow = false)
                            if (inviteStatus == Res.string.admin_invite_available) SettingsRow(
                                stringResource(Res.string.admin_revoke_invite), destructive = true, enabled = !state.busy,
                                onClick = { prompt = AdminPrompt.Revoke(invite) },
                            )
                        }
                    }
                    AdminSection.REPORTS -> items(state.reports?.items.orEmpty(), key = AdminReport::id) { report ->
                        AdminReportCard(report, state, actions) { decision -> prompt = AdminPrompt.Report(report, decision) }
                    }
                    AdminSection.APPEALS -> items(state.appeals?.items.orEmpty(), key = AdminAppeal::id) { appeal ->
                        AdminAppealCard(appeal, state, actions) { decision -> prompt = AdminPrompt.Appeal(appeal, decision) }
                    }
                    AdminSection.RECALLS -> items(state.recalls?.items.orEmpty(), key = { it.roomId + " " + it.eventId }) { event ->
                        AdminRecallCard(event, state, actions)
                    }
                    AdminSection.DIAGNOSTICS -> items(state.diagnostics?.page?.items.orEmpty(), key = AdminDiagnostic::id) { entry ->
                        AdminDiagnosticCard(entry, !state.busy) { prompt = AdminPrompt.Diagnostic(entry) }
                    }
                    AdminSection.INCIDENTS -> items(state.incidents?.items.orEmpty(), key = AdminIncident::id) { incident ->
                        SettingsGroup {
                            SettingsRow(stringResource(incident.source.title), summary = formatAdminTime(incident.occurredAt),
                                value = incident.status?.let { "HTTP $it" } ?: stringResource(Res.string.admin_metric_failure),
                                showArrow = false)
                        }
                    }
                    AdminSection.ANNOUNCEMENTS -> items(state.announcements?.items.orEmpty(), key = AdminAnnouncement::id) { announcement ->
                        SettingsGroup {
                            val draft = announcement.draft
                            val closeAt = draft.closeAfter?.let(::formatAdminTime) ?: stringResource(Res.string.admin_immediate)
                            SettingsRow(draft.title.ifBlank { stringResource(Res.string.admin_announcements) },
                                summary = stringResource(Res.string.admin_schedule,
                                    formatAdminTime(draft.startAt), formatAdminTime(draft.endAt), closeAt),
                                value = stringResource(announcement.status.label), enabled = !state.busy,
                                onClick = { prompt = AdminPrompt.Announcement(announcement) })
                            SettingsRow(
                                stringResource(Res.string.admin_withdraw), destructive = true, enabled = !state.busy,
                                onClick = { prompt = AdminPrompt.Withdraw(announcement) },
                            )
                        }
                    }
                    AdminSection.MOMENTS -> items(state.moments?.items.orEmpty(), key = AdminMoment::postId) { post ->
                        SettingsGroup {
                            val audience = when (post.visibility) {
                                AdminMomentVisibility.ALL -> Res.string.moments_all
                                AdminMomentVisibility.CONTACTS -> Res.string.moments_contacts
                                AdminMomentVisibility.SELECTED -> Res.string.moments_selected
                            }
                            SettingsRow(
                                title = defaultServerIdentifierLabel(post.authorId),
                                summary = stringResource(Res.string.admin_moment_reference, post.postId, formatAdminTime(post.createdAt)),
                                value = stringResource(audience),
                                showArrow = false,
                            )
                            SettingsRow(
                                stringResource(Res.string.moments_delete_post),
                                destructive = true,
                                enabled = state.canDeleteMoment(post),
                                onClick = { prompt = AdminPrompt.DeleteMoment(post) },
                            )
                        }
                    }
                }
                if (page != null && (page.page > 1 || page.hasNext)) item("pagination") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        AppButton(stringResource(Res.string.admin_previous_page), {
                            actions.load(section, page.page - 1, state.userSearch, state.oldestFirst, state.accountFilter)
                        }, Modifier.weight(1f), enabled = !state.busy && page.page > 1, primary = false)
                        AppText(page.page.toString(), style = RinloType.caption)
                        AppButton(stringResource(Res.string.admin_next_page), {
                            actions.load(section, page.page + 1, state.userSearch, state.oldestFirst, state.accountFilter)
                        }, Modifier.weight(1f), enabled = !state.busy && page.hasNext, primary = false)
                    }
                }
            }
        }
    }
    if (!foreground && (prompt is AdminPrompt.Review || prompt is AdminPrompt.Appeal || prompt is AdminPrompt.Diagnostic || prompt is AdminPrompt.ChangeRole ||
            prompt is AdminPrompt.DeleteMoment ||
            prompt is AdminPrompt.Features || prompt is AdminPrompt.Backup || prompt is AdminPrompt.DebugPolicy)) {
        LaunchedEffect(Unit) { prompt = null }
    } else {
        AdminDialogs(prompt, state, actions) { prompt = null }
    }
}

@Composable
private fun SettingsSwitchForOrder(oldestFirst: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    AppSwitchItem(stringResource(Res.string.admin_oldest_first), "", oldestFirst, enabled, onChange)
}

@Composable
private fun AdminStatus(text: String, error: Boolean = false) {
    AppText(text, color = if (error) LocalRinloColors.current.error else LocalRinloColors.current.muted,
        modifier = Modifier.padding(horizontal = 12.dp).semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun AdminAccountCard(user: AdminUser, state: AdminState, onChangeRole: () -> Unit, onFeatures: () -> Unit,
                             onSendResetEmail: () -> Unit, onLock: () -> Unit,
                             onResetNickname: (String) -> Unit, onDeactivate: () -> Unit, onMarkTest: (Boolean) -> Unit) {
    val busy = state.busy
    val status = when {
        user.deactivated -> Res.string.admin_deactivated
        user.administrator -> Res.string.admin_role
        user.locked == true -> Res.string.admin_locked
        user.locked == false -> Res.string.admin_active
        else -> Res.string.admin_unknown
    }
    SettingsGroup {
        val issue = when (user.loginIssue) {
            AdminLoginIssue.UNBOUND -> stringResource(Res.string.admin_review_unbound)
            AdminLoginIssue.UNRECOGNIZED -> stringResource(Res.string.admin_review_unrecognized)
            null -> null
        }
        val note = if (user.testAccount == true && issue != null) {
            stringResource(Res.string.admin_test_account) + " | " + issue
        } else issue
        SettingsRow(defaultServerIdentifierLabel(user.userId), summary = note ?: user.nickname,
            value = stringResource(status), showArrow = false)
        if (state.accountFilter == AdminAccountFilter.LOGIN_REVIEW) return@SettingsGroup
        if (user.canChangeFeatures(state.administratorId) && user.userId != state.approverId) {
            SettingsRow(stringResource(Res.string.af_title), icon = SettingsIcon.PERMISSIONS,
                enabled = state.canSetMemberFeatures(user), onClick = onFeatures)
        }
        // Revoking an administrator is separate from edits meant only for ordinary accounts.
        if (user.canChangeRole(state.administratorId)) {
            SettingsRow(
                stringResource(if (user.administrator) Res.string.admin_role_revoke else Res.string.admin_role_grant),
                icon = SettingsIcon.ADMIN, enabled = !busy, destructive = user.administrator, onClick = onChangeRole,
            )
        }
        if (!user.canManage(state.administratorId)) return@SettingsGroup
        if (user.canReceivePasswordResetEmail(state.administratorId)) {
            SettingsRow(stringResource(Res.string.admin_reset_email_action), icon = SettingsIcon.EMAIL,
                enabled = !busy, onClick = onSendResetEmail)
        }
        user.nicknameResetTarget(state.administratorId)?.let { replacement ->
            SettingsRow(stringResource(Res.string.admin_reset_nickname), icon = SettingsIcon.EDIT,
                enabled = !busy, onClick = { onResetNickname(replacement) })
        }
        if (user.locked != null) {
            SettingsRow(stringResource(if (user.locked == true) Res.string.admin_unlock else Res.string.admin_lock),
                enabled = !busy, destructive = user.locked == false, onClick = onLock)
        }
        user.testAccount?.let {
            AppSwitchItem(stringResource(Res.string.admin_test_account), "", it, !busy, onMarkTest)
        }
        if (user.deactivationAllowed) SettingsRow(stringResource(Res.string.admin_deactivate),
            enabled = !busy, destructive = true, onClick = onDeactivate)
    }
}

@Composable
private fun AdminOverviewCard(overview: AdminOverview) {
    val available = overview.hostMemoryAvailableBytes
    val total = overview.hostMemoryTotalBytes
    SettingsGroup {
        SettingsRow(overview.version,
            value = stringResource(if (overview.healthy) Res.string.admin_healthy else Res.string.admin_unknown), showArrow = false)
        SettingsRow(stringResource(Res.string.admin_rooms), value = overview.roomCount.toString(), showArrow = false)
        SettingsRow(stringResource(Res.string.admin_memory),
            summary = if (available != null && total != null && available in 0..total)
                stringResource(Res.string.admin_used_bytes, formatAdminBytes(total - available), formatAdminBytes(total))
            else stringResource(Res.string.admin_unknown), showArrow = false)
    }
}

@Composable
private fun AdminStorageCard(overview: AdminOverview?, administratorId: String?, liveStorage: AdminStorageSample?) {
    var expanded by rememberSaveable(administratorId) { mutableStateOf(false) }
    val unknown = stringResource(Res.string.admin_unknown)
    SettingsGroup(stringResource(Res.string.storage_admin_title)) {
        AdminStorageChart(overview, liveStorage)
        if (overview == null) return@SettingsGroup
        SettingsRow(stringResource(Res.string.admin_moments_media),
            value = overview.momentsMediaBytes?.let(::formatAdminBytes) ?: unknown, showArrow = false)
        SettingsRow(stringResource(Res.string.storage_admin_test_accounts),
            value = overview.testAccountCount?.toString() ?: unknown, showArrow = false)
        StorageNote(stringResource(Res.string.storage_admin_scope))
        AppSwitchItem(stringResource(Res.string.storage_admin_details), "", expanded) { expanded = it }
        if (expanded) {
            val files = overview.matrixMediaFiles?.takeIf { overview.validInventoryStamp != null }
            SettingsRow(stringResource(Res.string.storage_admin_files),
                value = files?.toString() ?: unknown, showArrow = false)
            AdminMediaAgeChart(overview)
            StorageNote(stringResource(Res.string.storage_admin_older_hint))
            StorageNote(stringResource(Res.string.storage_admin_database_hint))
        }
    }
}

@Composable
private fun StorageNote(text: String) {
    AppText(text, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        style = RinloType.detail, color = LocalRinloColors.current.muted)
}

@Composable
private fun AdminMaintenanceCard(overview: AdminOverview, state: AdminState, requestBackup: () -> Unit) {
    SettingsGroup(stringResource(Res.string.admin_backup)) {
        ManualBackupRow(overview.backupJob, state, requestBackup)
        val backup = overview.hostBackupStatus
        if (backup == null) {
            SettingsRow(stringResource(Res.string.admin_no_backup), showArrow = false)
        } else {
            SettingsRow(stringResource(Res.string.admin_backup_captured), summary = formatAdminTime(backup.capturedAt), showArrow = false)
            SettingsRow(stringResource(Res.string.admin_backup_verified), summary = formatAdminTime(backup.verifiedAt), showArrow = false)
            SettingsRow(stringResource(Res.string.admin_backup_restored), summary = backup.restoredAt?.let(::formatAdminTime)
                ?: stringResource(Res.string.admin_no_restore), showArrow = false)
        }
    }
    SettingsGroup(stringResource(Res.string.admin_delivery)) {
        val status = when (overview.matrixWebPushEnabled) {
            true -> Res.string.admin_enabled
            false -> Res.string.admin_disabled
            null -> Res.string.admin_unknown
        }
        SettingsRow(stringResource(Res.string.admin_web_push), value = stringResource(status), showArrow = false)
        SettingsRow(stringResource(Res.string.admin_last_delivery),
            summary = overview.nativePushLastVerifiedAt?.let(::formatAdminTime) ?: stringResource(Res.string.admin_no_delivery), showArrow = false)
    }
}

@Composable
private fun AdminDialogs(prompt: AdminPrompt?, state: AdminState, actions: RinloAdminActions, onDismiss: () -> Unit) {
    val issued = state.issuedInvite
    if (issued != null) RinloDialog(
        show = true,
        secure = true,
        scrollContent = true,
        title = stringResource(Res.string.admin_invite_created),
        onDismiss = actions.dismissIssuedInvite,
    ) {
        AppText(issued.code, style = RinloType.section)
        AppText(stringResource(Res.string.admin_invite_expires, formatAdminTime(issued.invite.expiresAt)), style = RinloType.detail)
        RinloDialogAction(stringResource(Res.string.admin_copy_invite), {
            actions.copyInvite(issued.code)
            actions.dismissIssuedInvite()
        }, primary = true, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.announcement_close), actions.dismissIssuedInvite, modifier = Modifier.fillMaxWidth())
    }
    when (prompt) {
        null -> Unit
        is AdminPrompt.Backup -> if (state.approvalMode != prompt.mode || state.approverId != prompt.approverId ||
            state.overview?.backupJob != prompt.job) {
            LaunchedEffect(prompt) { onDismiss() }
        } else ManualBackupDialog(state, actions.startBackup, onDismiss)
        is AdminPrompt.DebugPolicy -> AdminDebugDialog(prompt.previous, prompt.disabled, state, actions.setDebugPolicy, onDismiss)
        is AdminPrompt.Review -> AdminApprovalDialog(prompt.request, state, actions.decide, onDismiss)
        is AdminPrompt.ChangeRole -> AdminRoleDialog(prompt.user, state, actions.setAdministrator, onDismiss)
        is AdminPrompt.Features -> AdminFeaturesDialog(prompt.user, state, actions, onDismiss)
        is AdminPrompt.SendResetEmail -> AdminConfirm(
            stringResource(Res.string.admin_reset_email_action),
            stringResource(Res.string.admin_reset_email_detail, defaultServerIdentifierLabel(prompt.user.userId)),
            destructive = false,
            enabled = state.canSendPasswordResetEmail(prompt.user),
            onDismiss = onDismiss,
            confirmLabel = stringResource(Res.string.admin_reset_email_confirm),
        ) {
            actions.sendPasswordResetEmail(prompt.user)
            onDismiss()
        }
        is AdminPrompt.Lock -> {
            val locked = prompt.user.locked != true
            var reason by remember(prompt.user.userId, locked) { mutableStateOf("") }
            var seconds by remember(prompt.user.userId, locked) { mutableStateOf<Int?>(null) }
            val label = stringResource(if (locked) Res.string.admin_lock else Res.string.admin_unlock)
            AdminConfirm(
                label, defaultServerIdentifierLabel(prompt.user.userId), locked,
                enabled = !state.busy && state.users?.items?.contains(prompt.user) == true && validAdminRestrictionReason(reason),
                onDismiss = onDismiss,
                field = {
                    if (locked) {
                        AdminLockDuration(seconds) { seconds = it }
                        AdminReasonField(reason) { reason = it }
                    }
                },
            ) {
                actions.lock(prompt.user.userId, locked, reason, seconds)
                onDismiss()
            }
        }
        is AdminPrompt.MarkTest -> AdminConfirm(
            stringResource(if (prompt.test) Res.string.admin_mark_test else Res.string.admin_restore_account),
            stringResource(if (prompt.test) Res.string.admin_exclude_rank else Res.string.admin_include_rank,
                defaultServerIdentifierLabel(prompt.user.userId)),
            false,
            !state.busy,
            onDismiss,
        ) {
            actions.markTest(prompt.user.userId, prompt.test)
            onDismiss()
        }
        is AdminPrompt.ResetNickname -> AdminConfirm(
            stringResource(Res.string.admin_reset_nickname),
            stringResource(Res.string.admin_reset_nickname_confirm, defaultServerIdentifierLabel(prompt.user.userId),
                prompt.user.nickname.orEmpty(), prompt.replacement),
            destructive = true,
            enabled = !state.busy && state.users?.items?.contains(prompt.user) == true,
            onDismiss = onDismiss,
        ) {
            actions.resetNickname(prompt.user)
            onDismiss()
        }
        is AdminPrompt.Deactivate -> {
            var confirmation by remember(prompt.user.userId) { mutableStateOf("") }
            var reason by remember(prompt.user.userId) { mutableStateOf("") }
            val visibleId = defaultServerIdentifierLabel(prompt.user.userId)
            val ready = !state.busy && confirmation == visibleId && state.users?.items?.contains(prompt.user) == true &&
                validAdminRestrictionReason(reason)
            RinloDialog(true, onDismiss, title = stringResource(Res.string.admin_deactivate), scrollContent = true) {
                AppText(stringResource(Res.string.admin_confirm_identifier, visibleId), style = RinloType.detail)
                AppField(confirmation, { confirmation = it.take(255) }, stringResource(Res.string.admin_account_id))
                AdminReasonField(reason) { reason = it }
                RinloDialogAction(stringResource(Res.string.admin_deactivate), {
                    if (ready) actions.deactivate(prompt.user.userId, prompt.user.userId, reason)
                    onDismiss()
                }, destructive = true, enabled = ready, modifier = Modifier.fillMaxWidth())
                RinloDialogAction(stringResource(Res.string.nickname_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
            }
        }
        is AdminPrompt.Revoke -> AdminConfirm(stringResource(Res.string.admin_revoke_invite), prompt.invite.id, true, !state.busy, onDismiss) {
            actions.revokeInvite(prompt.invite.id)
            onDismiss()
        }
        is AdminPrompt.Withdraw -> AdminConfirm(
            stringResource(Res.string.admin_withdraw),
            prompt.announcement.draft.title.ifBlank { stringResource(Res.string.admin_announcements) },
            true,
            !state.busy,
            onDismiss,
        ) {
            actions.withdrawAnnouncement(prompt.announcement.id, prompt.announcement.revision)
            onDismiss()
        }
        AdminPrompt.NewInvite -> {
            var hours by remember { mutableStateOf("24") }
            val duration = hours.toIntOrNull()?.takeIf { it in 1..168 }
            RinloDialog(true, onDismiss, title = stringResource(Res.string.admin_new_invite), scrollContent = true) {
                AppField(hours, { if (it.length <= 3 && it.all { digit -> digit in '0'..'9' }) hours = it },
                    stringResource(Res.string.admin_invite_hours), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                RinloDialogAction(stringResource(Res.string.admin_new_invite), {
                    duration?.let(actions.createInvite)
                    onDismiss()
                }, primary = true, enabled = !state.busy && duration != null, modifier = Modifier.fillMaxWidth())
                RinloDialogAction(stringResource(Res.string.nickname_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
            }
        }
        is AdminPrompt.Appeal -> if (state.hasCurrentAppeal(prompt.item)) {
            AdminAppealDialog(prompt.item, prompt.decision, actions, onDismiss)
        } else LaunchedEffect(prompt) { onDismiss() }
        is AdminPrompt.Diagnostic -> if (state.section == AdminSection.DIAGNOSTICS && state.failure == null &&
            !state.busy && state.diagnostics?.page?.items?.contains(prompt.item) == true) {
            AdminDiagnosticDialog(prompt.item, actions, onDismiss)
        } else LaunchedEffect(prompt) { onDismiss() }
        is AdminPrompt.Report -> AdminConfirm(
            stringResource(prompt.decision.actionLabel),
            stringResource(Res.string.admin_report_confirm, prompt.report.id, defaultServerIdentifierLabel(prompt.report.userId)),
            false, state.canResolveReport(prompt.report, prompt.decision), onDismiss,
        ) {
            actions.resolveReport(prompt.report, prompt.decision)
            onDismiss()
        }
        is AdminPrompt.Room -> AdminRoomDialog(prompt.id, state, actions, onDismiss)
        is AdminPrompt.Announcement -> AdminAnnouncementEditor(prompt.existing, state, actions, onDismiss)
        is AdminPrompt.DeleteMoment -> if (state.canDeleteMoment(prompt.post)) {
            var submitted by remember(prompt) { mutableStateOf(false) }
            AdminConfirm(
                stringResource(Res.string.moments_admin_remove_post),
                stringResource(Res.string.admin_confirm_moment, prompt.post.postId,
                    defaultServerIdentifierLabel(prompt.post.authorId)),
                destructive = true,
                enabled = !submitted,
                onDismiss = onDismiss,
                confirmLabel = stringResource(Res.string.moments_confirm_delete),
                field = { AppText(stringResource(Res.string.moments_admin_delete_effect), style = RinloType.body) },
            ) {
                if (!submitted) {
                    submitted = true
                    actions.deleteMoment(prompt.post, prompt.post.postId)
                    onDismiss()
                }
            }
        } else LaunchedEffect(prompt) { onDismiss() }
    }
}

@Composable
private fun AdminRoomDialog(id: String, state: AdminState, actions: RinloAdminActions, onDismiss: () -> Unit) {
    val room = state.roomDetail?.takeIf { it.roomId == id }
    val cleanup = state.roomCleanup?.takeIf { it.roomId == id && room != null }
    var scope by remember(state.administratorId, id, state.checking) { mutableStateOf(AdminCleanupScope.TEST) }
    var days by remember(state.administratorId, id, state.checking, scope) { mutableStateOf(30) }
    val all = (cleanup?.scope ?: scope) == AdminCleanupScope.ALL
    val close: () -> Unit = {
        if (!state.mutating) {
            actions.discardRoomCleanup(id)
            onDismiss()
        }
    }
    val title = if (cleanup == null) Res.string.admin_room_details else Res.string.cleanup_room_title
    RinloDialog(true, close, secure = true, title = stringResource(title), translucentGlass = true) {
        val scroll = rememberScrollState()
        LaunchedEffect(id, cleanup) {
            if (cleanup == null) {
                scope = AdminCleanupScope.TEST
                days = 30
            }
            scroll.scrollTo(0)
        }
        Column(Modifier.fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppText(if (all) id else defaultServerIdentifierLabel(id), style = RinloType.detail)
            if (room == null) {
                if (!state.busy) {
                    val reason = when (state.failure) {
                        AdminFailureKind.FORBIDDEN -> Res.string.admin_room_denied
                        AdminFailureKind.NOT_FOUND -> Res.string.admin_review_missing
                        else -> state.failure?.message ?: Res.string.admin_failure_unavailable
                    }
                    AdminStatus(stringResource(reason))
                    RinloDialogAction(stringResource(Res.string.admin_review_retry), { actions.openRoom(id) },
                        modifier = Modifier.fillMaxWidth())
                }
            } else {
                AppText(room.name?.takeIf(String::isNotBlank)?.let(::defaultServerIdentifierLabel)
                    ?: stringResource(Res.string.admin_unnamed_room), style = RinloType.section)
                when (cleanup) {
                    null -> {
                        val unknown = stringResource(Res.string.admin_unknown)
                        SettingsRow(stringResource(Res.string.admin_members), value = room.joinedCount?.toString() ?: unknown, showArrow = false)
                        SettingsRow(stringResource(Res.string.admin_encryption),
                            summary = if (room.encryption == "m.megolm.v1.aes-sha2")
                                stringResource(Res.string.admin_review_megolm) else room.encryption ?: unknown, showArrow = false)
                        SettingsRow(stringResource(Res.string.admin_room_type),
                            summary = room.roomType ?: stringResource(Res.string.admin_regular_room), showArrow = false)
                        AppText(stringResource(Res.string.cleanup_room_title), style = RinloType.section)
                        val windows = AdminRoomCleanup.windows(scope)
                        if (!state.busy) {
                            Column(Modifier.selectableGroup()) {
                                AdminCleanupChoice(stringResource(Res.string.cleanup_room_test), !all) {
                                    scope = AdminCleanupScope.TEST
                                }
                                AdminCleanupChoice(stringResource(Res.string.cleanup_room_all), all) {
                                    scope = AdminCleanupScope.ALL
                                }
                            }
                            // Keep selection in the secure room dialog, including when glass is off.
                            var expanded by remember(state.administratorId, id, scope) { mutableStateOf(false) }
                            val labels = windows.map { if (it == 0) stringResource(Res.string.cleanup_room_history)
                                else stringResource(Res.string.cleanup_room_days, it) }
                            SettingsRow(stringResource(Res.string.cleanup_room_age), SettingsIcon.RECALLS,
                                value = if (expanded) null else labels.getOrNull(windows.indexOf(days)), showArrow = false,
                                trailing = { PresenceChevron(expanded) }, onClick = { expanded = !expanded })
                            AnimatedVisibility(expanded) {
                                Column(Modifier.selectableGroup()) {
                                    windows.forEachIndexed { index, value ->
                                        AdminCleanupChoice(labels[index], value == days, enabled = expanded) {
                                            days = value
                                            expanded = false
                                        }
                                    }
                                }
                            }
                        }
                        AdminCleanupScopeNote(scope, days)
                        state.failure?.let { AdminStatus(stringResource(it.message), error = true) }
                        RinloDialogAction(stringResource(Res.string.cleanup_room_preview), {
                            if (days in AdminRoomCleanup.windows(scope)) actions.previewRoomCleanup(id, days, scope)
                        }, primary = true, enabled = !state.busy && days in windows, modifier = Modifier.fillMaxWidth())
                    }
                    is AdminRoomCleanup.Preview -> {
                        if (scope == cleanup.scope && days == cleanup.days) {
                            AdminRoomPreview(cleanup, state, actions, close)
                        } else AdminStatus(stringResource(Res.string.cleanup_room_changed), error = true)
                    }
                    is AdminRoomCleanup.Submitted -> if (!state.mutating) {
                        val notice = when (state.failure) {
                            AdminFailureKind.CONFLICT -> Res.string.cleanup_room_changed
                            AdminFailureKind.APPROVAL_REJECTED -> Res.string.admin_approval_denied
                            AdminFailureKind.APPROVAL_EXPIRED -> Res.string.admin_approval_expired
                            AdminFailureKind.FORBIDDEN -> Res.string.cleanup_room_denied
                            AdminFailureKind.UNAUTHENTICATED -> Res.string.admin_review_expired
                            else -> Res.string.cleanup_room_unknown
                        }
                        AdminStatus(stringResource(notice), error = true)
                    }
                    is AdminRoomCleanup.Receipt -> {
                        AdminCleanupScopeNote(cleanup.scope, cleanup.days)
                        AdminStatus(stringResource(Res.string.cleanup_room_receipt, cleanup.requested, cleanup.confirmed,
                            cleanup.unconfirmed), error = cleanup.unconfirmed > 0)
                        if (cleanup.unconfirmed > 0) AppText(stringResource(Res.string.cleanup_room_unknown), style = RinloType.detail)
                        if (cleanup.hasMore) AppText(stringResource(Res.string.cleanup_room_more), style = RinloType.detail)
                    }
                }
                if (cleanup != null && !state.busy) {
                    RinloDialogAction(stringResource(Res.string.cleanup_room_reset), {
                        actions.discardRoomCleanup(id)
                    }, modifier = Modifier.fillMaxWidth())
                }
            }
            if (!state.busy && cleanup == null) {
                AdminStatus(stringResource(Res.string.admin_review_help))
                RinloDialogAction(stringResource(Res.string.admin_review_reports), {
                    close()
                    actions.load(AdminSection.REPORTS, 1, AdminReportFilter("all", id).searchKey(), false, AdminAccountFilter.ALL)
                }, modifier = Modifier.fillMaxWidth())
                RinloDialogAction(stringResource(Res.string.admin_report_recall), {
                    close()
                    actions.load(AdminSection.RECALLS, 1, id, false, AdminAccountFilter.ALL)
                }, modifier = Modifier.fillMaxWidth())
            }
            if (state.busy) AppProgress(Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.announcement_close), close,
                enabled = !state.mutating, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun AdminCleanupChoice(
    label: String, selected: Boolean, checkbox: Boolean = false, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    val selectable = if (checkbox) Modifier.toggleable(selected, enabled, Role.Checkbox, onValueChange = onChange)
        else Modifier.selectable(selected, enabled, Role.RadioButton) { onChange(true) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).then(selectable).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.clearAndSetSemantics {}) { MomentsChoiceIndicator(selected, multiple = checkbox) }
        AppText(label, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun AdminCleanupScopeNote(scope: AdminCleanupScope, days: Int) {
    val message = when {
        scope == AdminCleanupScope.TEST -> stringResource(Res.string.cleanup_room_scope, days)
        days == 0 -> stringResource(Res.string.cleanup_room_all_history)
        else -> stringResource(Res.string.cleanup_room_all_days, days)
    }
    AppText(message, style = RinloType.detail)
}

@Composable
private fun AdminRoomPreview(
    preview: AdminRoomCleanup.Preview, state: AdminState, actions: RinloAdminActions, close: () -> Unit,
) {
    AdminCleanupScopeNote(preview.scope, preview.days)
    val unavailable = when (preview.reason) {
        AdminCleanupReason.READY -> null
        AdminCleanupReason.EMPTY -> Res.string.cleanup_room_empty
        AdminCleanupReason.NOT_JOINED -> Res.string.cleanup_room_not_joined
        AdminCleanupReason.MIXED -> if (preview.scope == AdminCleanupScope.ALL) Res.string.cleanup_room_unsupported
            else Res.string.cleanup_room_mixed
        AdminCleanupReason.NO_PERMISSION -> Res.string.cleanup_room_denied
        AdminCleanupReason.UNVERIFIED -> Res.string.cleanup_room_unverified
        AdminCleanupReason.UNSUPPORTED -> Res.string.cleanup_room_unsupported
    }
    if (unavailable != null) {
        AdminStatus(stringResource(unavailable), error = preview.reason != AdminCleanupReason.EMPTY)
        return
    }
    var expired by remember(preview) { mutableStateOf(preview.remainingMillis() == 0L) }
    LaunchedEffect(preview) {
        delay(preview.remainingMillis())
        expired = true
    }
    if (expired) {
        AdminStatus(stringResource(Res.string.cleanup_room_expired), error = true)
        return
    }
    AppText(stringResource(Res.string.cleanup_room_batch, preview.count, formatAdminBytes(preview.contentBytes)),
        style = RinloType.section)
    if (preview.hasMore) AppText(stringResource(Res.string.cleanup_room_more), style = RinloType.detail)
    AdminCleanupMessages(preview, state, actions, close)
    AdminStatus(stringResource(Res.string.cleanup_room_warning), error = true)
    AppText(stringResource(Res.string.cleanup_room_code, checkNotNull(preview.confirmation)), style = RinloType.section)
    AppText(stringResource(Res.string.cleanup_room_expires, formatAdminTime(checkNotNull(preview.expiresAt))), style = RinloType.detail)
    val all = preview.scope == AdminCleanupScope.ALL
    var input by remember(preview) { mutableStateOf("") }
    var acknowledged by remember(preview) { mutableStateOf(false) }
    var submitted by remember(preview) { mutableStateOf(false) }
    val editable = !state.busy && !submitted
    val mismatch = input.length == 6 && input != preview.confirmation
    AppField(input, { value -> if (value.length <= 6 && value.all { it in '0'..'9' }) input = value },
        stringResource(Res.string.cleanup_room_input), enabled = editable,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        invalid = mismatch, helper = if (mismatch) stringResource(Res.string.cleanup_room_mismatch) else null)
    if (all) {
        AdminCleanupChoice(stringResource(Res.string.cleanup_room_acknowledge), acknowledged, checkbox = true,
            enabled = editable) { acknowledged = it }
    }
    fun ready() = !submitted && (!all || acknowledged) && state.canApplyRoomCleanup(preview, input)
    RinloDialogAction(stringResource(if (all) Res.string.cleanup_room_apply_all else Res.string.cleanup_room_apply), {
        if (ready()) {
            submitted = true
            val typed = input
            input = ""
            acknowledged = false
            actions.applyRoomCleanup(preview, typed)
        } else expired = preview.remainingMillis() == 0L
    }, destructive = true, enabled = ready(), modifier = Modifier.fillMaxWidth())
}

@Composable
private fun AdminLockDuration(seconds: Int?, onSelect: (Int?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val choices = listOf(
        null to stringResource(Res.string.lock_duration_permanent),
        3600 to stringResource(Res.string.lock_duration_hour),
        86400 to stringResource(Res.string.lock_duration_day),
        604800 to stringResource(Res.string.lock_duration_days, 7),
        2592000 to stringResource(Res.string.lock_duration_days, 30),
        31536000 to stringResource(Res.string.lock_duration_days, 365),
    )
    SettingsRow(stringResource(Res.string.lock_duration_title), SettingsIcon.RECALLS,
        value = if (expanded) null else choices.firstOrNull { it.first == seconds }?.second,
        showArrow = false, trailing = { PresenceChevron(expanded) }, onClick = { expanded = !expanded })
    AnimatedVisibility(expanded) {
        Column(Modifier.selectableGroup()) {
            choices.forEach { (duration, label) ->
                AdminCleanupChoice(label, seconds == duration, enabled = expanded) {
                    onSelect(duration)
                    expanded = false
                }
            }
        }
    }
}

@Composable
private fun AdminReasonField(value: String, onChange: (String) -> Unit) {
    AppField(value, onChange, stringResource(Res.string.admin_restriction_reason),
        helper = stringResource(Res.string.admin_restriction_hint), invalid = !validAdminRestrictionReason(value))
}

@Composable
private fun AdminConfirm(
    label: String, target: String, destructive: Boolean, enabled: Boolean, onDismiss: () -> Unit,
    confirmLabel: String = label, field: @Composable () -> Unit = {}, onConfirm: () -> Unit,
) {
    RinloDialog(true, onDismiss, title = label, scrollContent = true, translucentGlass = true) {
        AppText(target, style = RinloType.detail)
        field()
        RinloDialogAction(confirmLabel, onConfirm, primary = !destructive, destructive = destructive,
            enabled = enabled, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
    }
}

private fun displayAdminDateDigits(digits: String) = buildString {
    digits.forEachIndexed { index, digit ->
        when (index) {
            4, 6 -> append('-')
            8 -> append(' ')
            10, 12 -> append(':')
        }
        append(digit)
    }
}

private val adminDateMask = VisualTransformation { text ->
    val formatted = displayAdminDateDigits(text.text)
    TransformedText(AnnotatedString(formatted), object : OffsetMapping {
        override fun originalToTransformed(offset: Int) = displayAdminDateDigits(text.text.take(offset)).length
        override fun transformedToOriginal(offset: Int) = formatted.take(offset).count(Char::isDigit)
    })
}

private fun parseAdminDigits(digits: String): Long? {
    if (digits.length != 12 && digits.length != 14) return null
    return parseAdminTime(displayAdminDateDigits(digits.padEnd(14, '0')))
}

@Composable
private fun AdminDateField(
    digits: String, label: StringResource, enabled: Boolean, error: StringResource?, hint: StringResource? = null,
    onChange: (String) -> Unit,
) {
    AppField(
        digits,
        { input ->
            // Keep digits in the field so backspace can cross every separator. Also accept pasted date-times.
            if (input.all { it.isDigit() || it in "- :T" }) {
                val next = input.filter(Char::isDigit).map { it.digitToInt().digitToChar() }.joinToString("")
                if (next.length <= 14) onChange(next)
            }
        },
        stringResource(label),
        helper = (error ?: hint)?.let { stringResource(it) },
        invalid = error != null,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        visualTransformation = adminDateMask,
    )
}

@Composable
private fun AdminAnnouncementEditor(existing: AdminAnnouncement?, state: AdminState, actions: RinloAdminActions, onDismiss: () -> Unit) {
    val clock = state.announcements?.serverClock
    fun now() = clock?.now() ?: adminNowMillis()
    fun digits(time: Long) = formatAdminTime(time).filter(Char::isDigit)
    val initial = existing?.draft
    var title by remember(existing?.id) { mutableStateOf(initial?.title.orEmpty()) }
    var markdown by remember(existing?.id) { mutableStateOf(initial?.markdown.orEmpty()) }
    var start by remember(existing?.id) { mutableStateOf(initial?.let { digits(it.startAt) }.orEmpty()) }
    var end by remember(existing?.id) { mutableStateOf(digits(initial?.endAt ?: (now() + 86_400_000L))) }
    var close by remember(existing?.id) { mutableStateOf(initial?.closeAfter?.let(::digits).orEmpty()) }
    var saving by remember(existing?.id) { mutableStateOf(false) }
    var previewRequested by remember(title, markdown, start, end, close) { mutableStateOf(false) }
    var submitIssue by remember(title, markdown, start, end, close) { mutableStateOf<AdminDraftIssue?>(null) }

    fun readDraft(at: Long) = AdminAnnouncementDraft(
        title.trim(), markdown,
        startAt = if (start.isEmpty()) at else parseAdminDigits(start) ?: -1L,
        endAt = parseAdminDigits(end) ?: -1L,
        closeAfter = if (close.isEmpty()) null else parseAdminDigits(close) ?: -1L,
    )

    fun currentDraft(): AdminAnnouncementDraft? {
        val at = now()
        val draft = readDraft(at)
        submitIssue = draft.issue(at)
        return draft.takeIf { submitIssue == null }
    }

    val at = now()
    val draft = readDraft(at)
    val issue = submitIssue ?: draft.issue(at)
    val preview = state.announcementPreview?.takeIf { result ->
        val expected = if (start.isEmpty()) draft.copy(startAt = result.draft.startAt) else draft
        previewRequested && !state.busy && issue == null && state.failure == null && result.draft == expected
    }
    LaunchedEffect(state.feedback, state.busy, saving) {
        if (saving && !state.busy) {
            saving = false
            if (state.feedback?.kind == AdminFeedbackKind.ANNOUNCEMENT_SAVED) onDismiss()
        }
    }
    RinloDialog(
        true, { if (!state.mutating) onDismiss() },
        title = stringResource(if (existing == null) Res.string.admin_new_announcement else Res.string.admin_edit_announcement),
        scrollContent = true,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppField(title, { if (it.length <= 512) title = it }, stringResource(Res.string.admin_announcement_title), enabled = !state.busy,
                invalid = issue == AdminDraftIssue.TITLE,
                helper = if (issue == AdminDraftIssue.TITLE) stringResource(Res.string.admin_invalid_title) else null)
            AppField(markdown, { if (it.length <= 12_000) markdown = it }, stringResource(Res.string.admin_markdown), maxLines = 8,
                enabled = !state.busy, invalid = issue == AdminDraftIssue.MARKDOWN && markdown.isNotEmpty(),
                helper = stringResource(Res.string.admin_markdown_size, markdown.encodeToByteArray().size))
            AppText(stringResource(Res.string.admin_time_format), color = LocalRinloColors.current.muted, style = RinloType.caption)
            AdminDateField(start, Res.string.admin_starts, !state.busy,
                Res.string.admin_invalid_start.takeIf { issue == AdminDraftIssue.START }, Res.string.admin_start_now) { start = it }
            AdminDateField(end, Res.string.admin_ends, !state.busy,
                Res.string.admin_invalid_end.takeIf { issue == AdminDraftIssue.END }) { end = it }
            AdminDateField(close, Res.string.admin_close_after, !state.busy,
                Res.string.admin_invalid_close.takeIf { issue == AdminDraftIssue.CLOSE }, Res.string.admin_close_now) { close = it }
            state.failure?.let { AdminStatus(stringResource(it.message), error = true) }
            if (preview != null) {
                AppText(stringResource(preview.status.label), style = RinloType.section)
                if (preview.draft.title.isNotEmpty()) AppText(preview.draft.title, style = RinloType.section)
                AnnouncementMarkdown(preview.draft.markdown)
            }
            if (state.busy) AppProgress(Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.admin_preview), {
                currentDraft()?.let {
                    previewRequested = true
                    actions.previewAnnouncement(it)
                }
            }, enabled = issue == null && !state.busy, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.admin_publish), {
                currentDraft()?.let {
                    saving = true
                    actions.saveAnnouncement(it, existing?.id, existing?.revision)
                }
            }, enabled = issue == null && !state.busy, primary = true, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.nickname_cancel), onDismiss,
                enabled = !state.mutating, modifier = Modifier.fillMaxWidth())
        }
    }
}

private val AdminIncidentSource.title: StringResource
    get() = when (this) {
        AdminIncidentSource.OVERVIEW -> Res.string.admin_overview
        AdminIncidentSource.USERS -> Res.string.admin_users
        AdminIncidentSource.REGISTRATIONS -> Res.string.admin_registrations
        AdminIncidentSource.ROOMS -> Res.string.admin_rooms
        AdminIncidentSource.INVITES -> Res.string.admin_invites
        AdminIncidentSource.REPORTS -> Res.string.admin_reports
        AdminIncidentSource.RECALLS -> Res.string.admin_recalls
        AdminIncidentSource.ANNOUNCEMENTS -> Res.string.admin_announcements
        AdminIncidentSource.STORAGE -> Res.string.admin_storage
        AdminIncidentSource.MEMORY -> Res.string.admin_memory
        AdminIncidentSource.MOMENTS_MEDIA -> Res.string.admin_moments_media
        AdminIncidentSource.WEB_PUSH -> Res.string.admin_web_push
    }

internal val AdminFailureKind.message: StringResource
    get() = when (this) {
        AdminFailureKind.UNAUTHENTICATED -> Res.string.admin_review_expired
        AdminFailureKind.FORBIDDEN -> Res.string.admin_failure_access
        AdminFailureKind.PASSWORD_REJECTED -> Res.string.admin_role_wrong_password
        AdminFailureKind.APPROVAL_REJECTED -> Res.string.admin_approval_denied
        AdminFailureKind.APPROVAL_EXPIRED -> Res.string.admin_approval_expired
        AdminFailureKind.NO_VERIFIED_EMAIL -> Res.string.admin_reset_email_unbound
        AdminFailureKind.RESET_EMAIL_UNCONFIRMED -> Res.string.admin_reset_email_unconfirmed
        AdminFailureKind.INVALID -> Res.string.admin_failure_invalid
        AdminFailureKind.NOT_FOUND, AdminFailureKind.CONFLICT -> Res.string.admin_failure_changed
        AdminFailureKind.RATE_LIMITED -> Res.string.admin_failure_rate
        AdminFailureKind.UNAVAILABLE -> Res.string.admin_failure_unavailable
    }

private val AdminFeedbackKind.message: StringResource
    get() = when (this) {
        AdminFeedbackKind.REPORT_RESOLVED -> Res.string.admin_report_resolved
        AdminFeedbackKind.APPEAL_ACCEPTED -> Res.string.admin_appeal_recorded_accept
        AdminFeedbackKind.APPEAL_REJECTED -> Res.string.admin_appeal_recorded_reject
        AdminFeedbackKind.REPORT_DISMISSED -> Res.string.admin_report_dismissed
        AdminFeedbackKind.BACKUP_QUEUED -> Res.string.server_backup_queued
        AdminFeedbackKind.DEBUG_POLICY_SAVED, AdminFeedbackKind.FEATURES_SAVED -> Res.string.admin_saved
        AdminFeedbackKind.APPROVED -> Res.string.admin_approval_accepted
        AdminFeedbackKind.REJECTED -> Res.string.admin_approval_declined
        AdminFeedbackKind.LOCKED -> Res.string.admin_locked
        AdminFeedbackKind.ADMIN_GRANTED -> Res.string.admin_role_granted
        AdminFeedbackKind.ADMIN_REVOKED -> Res.string.admin_role_revoked
        AdminFeedbackKind.PASSWORD_RESET_EMAIL_SENT -> Res.string.admin_reset_email_sent
        AdminFeedbackKind.UNLOCKED -> Res.string.admin_active
        AdminFeedbackKind.DEACTIVATED -> Res.string.admin_deactivated
        AdminFeedbackKind.NICKNAME_RESET -> Res.string.admin_nickname_reset
        AdminFeedbackKind.NICKNAME_RESET_PENDING -> Res.string.admin_nickname_reset_pending
        AdminFeedbackKind.TEST_MARKED, AdminFeedbackKind.TEST_UNMARKED -> Res.string.admin_saved
        AdminFeedbackKind.INVITE_CREATED -> Res.string.admin_invite_created
        AdminFeedbackKind.INVITE_REVOKED -> Res.string.admin_invite_revoked
        AdminFeedbackKind.ANNOUNCEMENT_SAVED -> Res.string.admin_saved
        AdminFeedbackKind.ANNOUNCEMENT_WITHDRAWN -> Res.string.admin_withdrawn
        AdminFeedbackKind.MOMENT_DELETED -> Res.string.admin_moment_deleted
    }

private val AdminAnnouncementStatus.label: StringResource
    get() = when (this) {
        AdminAnnouncementStatus.SCHEDULED -> Res.string.admin_scheduled
        AdminAnnouncementStatus.ACTIVE -> Res.string.admin_displaying
        AdminAnnouncementStatus.EXPIRED -> Res.string.admin_expired
    }

internal expect fun adminNowMillis(): Long
internal expect fun formatAdminTime(timestamp: Long): String
internal expect fun parseAdminTime(input: String): Long?
