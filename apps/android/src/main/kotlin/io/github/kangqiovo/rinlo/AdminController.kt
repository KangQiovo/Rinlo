package io.github.kangqiovo.rinlo

import android.content.Context
import io.github.kangqiovo.rinlo.admin.AdminAccountFilter
import io.github.kangqiovo.rinlo.admin.AdminApprovalMode
import io.github.kangqiovo.rinlo.admin.AdminApprovalRequest
import io.github.kangqiovo.rinlo.admin.AdminAnnouncementDraft
import io.github.kangqiovo.rinlo.admin.AdminFailure
import io.github.kangqiovo.rinlo.admin.AdminDebugPolicy
import io.github.kangqiovo.rinlo.admin.AdminFailureKind
import io.github.kangqiovo.rinlo.admin.AdminFeedback
import io.github.kangqiovo.rinlo.admin.AdminFeedbackKind
import io.github.kangqiovo.rinlo.admin.AdminInvite
import io.github.kangqiovo.rinlo.admin.AdminCleanupScope
import io.github.kangqiovo.rinlo.admin.AdminMoment
import io.github.kangqiovo.rinlo.admin.AdminProbeResult
import io.github.kangqiovo.rinlo.admin.AdminProbeStatus
import io.github.kangqiovo.rinlo.admin.AdminReport
import io.github.kangqiovo.rinlo.admin.AdminAppeal
import io.github.kangqiovo.rinlo.admin.AppealStatus
import io.github.kangqiovo.rinlo.admin.canReviewAppeal
import io.github.kangqiovo.rinlo.admin.hasCurrentAppeal
import io.github.kangqiovo.rinlo.admin.AdminReportFilter
import io.github.kangqiovo.rinlo.admin.reportPageBoundaries
import io.github.kangqiovo.rinlo.admin.AdminReportStatus
import io.github.kangqiovo.rinlo.admin.AdminRoomCleanup
import io.github.kangqiovo.rinlo.admin.AdminSection
import io.github.kangqiovo.rinlo.admin.AdminService
import io.github.kangqiovo.rinlo.admin.AdminState
import io.github.kangqiovo.rinlo.admin.AdminUser
import io.github.kangqiovo.rinlo.admin.AdminPage
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.RinloAdminApi
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.session.SessionIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** In-memory administrator UI state scoped to exactly one live account/device owner. */
internal class AdminController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onMomentDeleted: (LoginSessionOwner, String) -> Unit = { _, _ -> },
) {
    private data class PageRequest(
        val section: AdminSection = AdminSection.OVERVIEW,
        val page: Int = 1,
        val search: String = "",
        val oldestFirst: Boolean = false,
        val accountFilter: AdminAccountFilter = AdminAccountFilter.ALL,
        val reportBoundaries: List<Long> = emptyList(),
    )

    private val mutableState = MutableStateFlow(AdminState())
    val state = mutableState.asStateFlow()
    private val storage = AdminStorageMonitor(scope)
    private var backupMonitor: Job? = null
    val liveStorage get() = storage.sample
    private val badges = context.getSharedPreferences("rinlo-admin-badges", Context.MODE_PRIVATE)
    private var owner: LoginSessionOwner? = null
    private var ownerIdentity: SessionIdentity? = null
    private var query = PageRequest()
    private var detailRequest: String? = null
    private var checkJob: Job? = null
    private var readJob: Job? = null
    private var writeJob: Job? = null
    private var securityOperation: Any? = null
    private var readRevision = 0L
    private var sectionRevision = 0L
    private var accessRevision = 0L

    // An inactive account's last verified badge is display-only; it never supplies access.
    fun wasAdministrator(userId: String): Boolean = badges.getBoolean(adminBadgeKey(userId), false)

    fun clearBadge(userId: String) {
        badges.edit().remove(adminBadgeKey(userId)).apply()
        if (ownerIdentity?.userId == userId) AdminAppealNotices.clear(context)
    }

    fun setOwner(next: LoginSessionOwner?) {
        val identity = next?.identity
        if (owner === next && ownerIdentity == identity) return
        if (next != null && identity != null) AdminAppealNotices.retainOwner(context, next.namespace, identity)
        else AdminAppealNotices.clear(context)
        stopOverview()
        owner = next
        ownerIdentity = identity
        checkJob?.cancel()
        readJob?.cancel()
        writeJob?.cancel()
        readRevision++
        sectionRevision++
        accessRevision++
        writeJob = null
        securityOperation = null
        query = PageRequest()
        detailRequest = null
        mutableState.update { AdminState(confirmationRevision = it.confirmationRevision + 1) }
        checkAccess()
    }

    /** A previous 403 describes one visit. A promotion can happen without a new login. */
    fun revisitAccount(active: LoginSessionOwner?) {
        val identity = ownerIdentity ?: return
        if (active == null || !isCurrent(active, identity)) return
        val current = mutableState.value
        // Owner changes already start a check. Resume and profile entry may coincide.
        if (current.checking || current.failure == AdminFailureKind.UNAUTHENTICATED) return
        if (current.administratorId != null || current.failure == AdminFailureKind.FORBIDDEN ||
            current.failure == AdminFailureKind.UNAVAILABLE
        ) checkAccess()
    }

    /** Only the visible, already authenticated administrator polls the small session response.
     * Do not replace an open review, clear transient errors or fetch anyone's evidence here. */
    suspend fun refreshAppealCount(active: LoginSessionOwner) {
        val identity = ownerIdentity ?: return
        val revision = accessRevision
        val section = sectionRevision
        val page = readRevision
        fun current() = isCurrent(active, identity) && revision == accessRevision && section == sectionRevision &&
            page == readRevision &&
            mutableState.value.let { it.administratorId == identity.userId && !it.busy }
        if (!current()) return
        try {
            val access = withTimeoutOrNull(8_000L) {
                active.session.readAdminAppealAccess(identity)
            } ?: return
            currentCoroutineContext().ensureActive()
            if (current() && access.userId == identity.userId) {
                if (access.pendingAppeals == 0L) AdminAppealNotices.empty(context, active.namespace, identity)
                mutableState.update { it.withAppealSnapshot(access.pendingAppeals, access.pendingAppealRevision) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            val kind = failure.adminFailureKind()
            if (current() && (kind == AdminFailureKind.UNAUTHENTICATED || kind == AdminFailureKind.FORBIDDEN)) {
                clearBadge(identity.userId)
                clearAccess(kind)
            }
        }
    }

    /** A system tap is only a request to visit the queue. Join an in-flight
     * login/resume check or revalidate now, including for cached administrators.
     * A switch, a new request or manual navigation invalidates the result. */
    suspend fun openAppealNotice(active: LoginSessionOwner, stillRequested: () -> Boolean): Boolean {
        val identity = ownerIdentity ?: return false
        if (!isCurrent(active, identity) || !active.ifReadyForPush(identity) {} ||
            !mutableState.value.canLeaveForAppeals() || writeJob?.isActive == true || securityOperation != null
        ) return false
        if (checkJob?.isActive != true) checkAccess()
        val check = checkJob ?: return false
        val revision = accessRevision
        val section = sectionRevision
        val page = readRevision
        val authorized = awaitAppealAccess(check, identity.userId) {
            mutableState.value.takeIf {
                isCurrent(active, identity) && revision == accessRevision && section == sectionRevision &&
                    page == readRevision && writeJob?.isActive != true && securityOperation == null
            }
        }
        if (!authorized || !stillRequested()) return false
        return active.ifReadyForPush(identity) {
            // A tap while viewing an older pending page must not revive its evidence or decisions.
            leaveSection()
            load(AdminSection.APPEALS)
        }
    }

    /** Recheck on explicit retry and when returning to the management screen. */
    fun checkAccess() {
        val active = owner ?: return
        val identity = ownerIdentity ?: return
        checkJob?.cancel()
        val revision = ++accessRevision
        mutableState.update { it.copy(checking = true, failure = null) }
        checkJob = scope.launch {
            try {
                // The small session probe has its own lane. A suspended page read must not
                // delay a role revocation until its entire response has downloaded.
                val access = withTimeoutOrNull(8_000L) {
                    active.session.readAdminAppealAccess(identity)
                } ?: throw AdminFailure(AdminFailureKind.UNAVAILABLE)
                val id = access.userId
                if (revision == accessRevision && isCurrent(active, identity)) {
                    if (!wasAdministrator(id)) badges.edit().putBoolean(adminBadgeKey(id), true).apply()
                    if (access.pendingAppeals == 0L) AdminAppealNotices.empty(context, active.namespace, identity)
                    mutableState.update {
                        it.withAppealSnapshot(access.pendingAppeals, access.pendingAppealRevision)
                            .copy(administratorId = id, checking = false, approvalMode = access.mode, approverId = access.approverId)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (revision == accessRevision && isCurrent(active, identity)) {
                    val kind = failure.adminFailureKind()
                    if (kind == AdminFailureKind.UNAUTHENTICATED || kind == AdminFailureKind.FORBIDDEN) {
                        clearBadge(identity.userId)
                    }
                    clearAccess(kind)
                }
            }
        }
    }

    fun load(section: AdminSection, page: Int = 1, search: String = "", oldestFirst: Boolean = false,
             accountFilter: AdminAccountFilter = AdminAccountFilter.ALL) {
        if (mutableState.value.administratorId == null) return
        val request = PageRequest(section, page, search, oldestFirst,
            if (section == AdminSection.USERS) accountFilter else AdminAccountFilter.ALL,
            if (section == AdminSection.REPORTS)
                mutableState.value.reportPageBoundaries(query.reportBoundaries, page, search) else emptyList())
        if (request != query || mutableState.value.roomDetail != null) sectionRevision++
        detailRequest = null
        mutableState.update { current ->
            // Never leave results from a different filter, sort order or page actionable on failure.
            val state = if (request == query) current else current.withoutResults()
            state.copy(section = section, userSearch = search, oldestFirst = oldestFirst, accountFilter = request.accountFilter,
                roomDetail = null, roomCleanup = null, probing = null, debugPolicy = null)
        }
        query = request
        runRead(pageRequest = true) {
            when (section) {
                // Never put a delayed overview's volume counters into the live channel.
                AdminSection.OVERVIEW -> change(overview().withStorage(null)) { state, data ->
                    state.withAppealSnapshot(data.pendingAppeals, data.pendingAppealRevision)
                        .copy(overview = if (data.inventoryLifetime() > 0) data else data.withoutInventory(),
                            backupStatusDelayed = false)
                }
                AdminSection.DEBUG_POLICY -> change(debugPolicy()) { state, data -> state.copy(debugPolicy = data) }
                AdminSection.APPROVALS -> change(approvals()) { state, data -> state.copy(approvals = data) }
                AdminSection.SERVICES -> change(services()) { state, catalog ->
                    state.copy(services = catalog, serviceResults = state.serviceResults.filterKeys { it in catalog })
                }
                AdminSection.USERS -> change(adminPage(page) { users(it, search, request.accountFilter) }) { state, data ->
                    state.copy(users = data)
                }
                AdminSection.REGISTRATIONS -> change(adminPage(page) { registrations(it, oldestFirst) }) { state, data ->
                    state.copy(registrations = data)
                }
                AdminSection.ROOMS -> change(adminPage(page) { rooms(it, search) }) { state, data -> state.copy(rooms = data) }
                AdminSection.INVITES -> change(adminPage(page) { invites(it) }) { state, data ->
                    state.withInvites(data, System.currentTimeMillis())
                }
                AdminSection.REPORTS -> {
                    val filter = AdminReportFilter.parse(search)
                    val current = adminPage(page) { target ->
                        val before = if (target == 1) null else request.reportBoundaries.lastOrNull()
                        reports(target, filter.status, filter.roomId, filter.eventId, before)
                    }
                    change(current) { state, data -> state.copy(reports = data) }
                }
                AdminSection.APPEALS -> {
                    val status = AppealStatus.fromSearch(search)
                    val current = adminPageResult(page, { it.page }) { appeals(it, status) }
                    change(current) { state, data -> state.withAppealSnapshot(data.pendingCount).copy(appeals = data.page) }
                }
                AdminSection.RECALLS -> change(adminPage(page) { recalls(it, search) }) { state, data -> state.copy(recalls = data) }
                AdminSection.INCIDENTS -> change(adminPage(page) { incidents(it) }) { state, data -> state.copy(incidents = data) }
                AdminSection.DIAGNOSTICS -> change(adminPageResult(page, { it.page }) { diagnostics(it, search) }) { state, data ->
                    state.copy(diagnostics = data)
                }
                AdminSection.ANNOUNCEMENTS -> change(adminPage(page) { announcements(it) }) { state, data ->
                    state.copy(announcements = data)
                }
                AdminSection.MOMENTS -> change(adminPage(page) { moments(it) }) { state, data -> state.copy(moments = data) }
            }
        }
    }

    fun refresh() = with(query) { load(section, page, search, oldestFirst, accountFilter) }

    private fun AdminState.withoutResults() = AdminState(
        confirmationRevision = confirmationRevision,
        administratorId = administratorId, checking = checking, mutating = mutating,
        approvalMode = approvalMode, approverId = approverId, waiting = waiting,
        pendingAppeals = pendingAppeals,
        pendingAppealRevision = pendingAppealRevision,
        serviceResults = serviceResults,
    )

    /** Opening this page only loads the catalog. A null selection is the explicit "test all" action. */
    fun probeService(selected: AdminService?) {
        val active = owner ?: return
        val identity = ownerIdentity ?: return
        val state = mutableState.value
        if (state.section != AdminSection.SERVICES || state.busy || state.administratorId != identity.userId) return
        val targets = state.services.filter { selected == null || it === selected }
        if (targets.isEmpty()) return
        readJob?.cancel()
        val revision = ++readRevision
        fun current() = revision == readRevision && isCurrent(active, identity) && mutableState.value.let {
            it.section == AdminSection.SERVICES && it.administratorId == identity.userId
        }
        mutableState.update { it.copy(probing = targets.first(), failure = null,
            serviceResults = it.serviceResults - targets.toSet()) }
        readJob = scope.launch {
            try {
                val failure = probeAdminServices(targets, ::current, { service ->
                    mutableState.update { it.copy(probing = service) }
                    active.session.probeAdminService(identity, service)
                }) { service, result ->
                    mutableState.update { it.copy(serviceResults = it.serviceResults + (service to result)) }
                }
                if (failure != null && current()) {
                    if (failure == AdminFailureKind.FORBIDDEN || failure == AdminFailureKind.UNAUTHENTICATED) {
                        clearBadge(identity.userId)
                        clearAccess(failure)
                    } else mutableState.update { it.copy(failure = failure) }
                }
            } finally {
                if (current()) mutableState.update { it.copy(probing = null) }
            }
        }
    }

    fun leaveSection() {
        stopOverview()
        sectionRevision++
        readRevision++
        readJob?.cancel()
        query = PageRequest()
        detailRequest = null
        mutableState.update { if (it.administratorId == null) it else it.withoutResults() }
    }

    fun resumeOverview() {
        val active = owner ?: return
        val identity = ownerIdentity ?: return
        fun current() = isCurrent(active, identity) && mutableState.value.let {
            it.section == AdminSection.OVERVIEW && it.administratorId == identity.userId
        }
        if (!current()) return
        fun revoked(failure: AdminFailureKind) {
            if (!current()) return
            clearBadge(identity.userId)
            clearAccess(failure)
        }
        storage.start(::current, { active.session.readAdminStorage(identity) }, ::revoked)
        backupMonitor?.cancel()
        backupMonitor = scope.launch {
            watchAdminBackup(mutableState, identity.userId, { active.session.administer(identity) { it.overview() } }, ::revoked)
        }
        // A resume needs fresh inventory and health as well. Avoid duplicating the initial menu load.
        val state = mutableState.value
        if (current() && !state.loading && state.overview == null) refresh()
    }

    private fun stopOverview() {
        backupMonitor?.cancel()
        backupMonitor = null
        storage.stop()
    }

    fun pauseOverview() {
        stopOverview()
        val current = mutableState.value
        if (current.section != AdminSection.OVERVIEW || current.administratorId == null) return
        readRevision++
        readJob?.cancel()
        mutableState.update { it.copy(overview = null, loading = false) }
    }

    fun resolveReport(report: AdminReport, decision: AdminReportStatus) {
        if (!mutableState.value.canResolveReport(report, decision)) return
        mutate(AdminSection.REPORTS) { this.resolveReport(report, decision) }
    }

    fun resolveAppeal(appeal: AdminAppeal, decision: AppealStatus) {
        if (!mutableState.value.canReviewAppeal(appeal, decision)) return
        mutate(AdminSection.APPEALS) { this.resolveAppeal(appeal, decision) }
    }

    suspend fun appealEvidence(appeal: AdminAppeal): ByteArray? {
        val active = owner ?: return null
        val identity = ownerIdentity ?: return null
        val revision = sectionRevision
        fun current() = revision == sectionRevision && isCurrent(active, identity) &&
            mutableState.value.let { it.administratorId == identity.userId && it.hasCurrentAppeal(appeal) }
        if (!appeal.hasImage || !current()) return null
        return try {
            val bytes = active.session.administer(identity) { it.appealEvidence(appeal) }
            if (current()) bytes else { bytes.fill(0); null }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val kind = failure.adminFailureKind()
            if (current() && (kind == AdminFailureKind.UNAUTHENTICATED || kind == AdminFailureKind.FORBIDDEN)) {
                showFailure(active, identity, kind, revision)
            }
            null
        }
    }

    fun openRoom(roomId: String) {
        val current = mutableState.value
        if (current.section != AdminSection.ROOMS || current.busy || current.rooms?.items?.contains(roomId) != true) return
        sectionRevision++
        detailRequest = roomId
        mutableState.update { it.copy(roomDetail = null, roomCleanup = null) }
        runRead { change(room(roomId)) { state, data -> state.copy(roomDetail = data) } }
    }

    fun discardRoomCleanup(roomId: String) {
        val state = mutableState.value
        if (state.section != AdminSection.ROOMS || state.mutating ||
            (state.roomDetail?.roomId ?: detailRequest) != roomId) return
        // Summary-level failures belong to the requesting dialog, not the room listing.
        // A dismiss during the read must also prevent the response reopening the issue.
        detailRequest = null
        readRevision++
        readJob?.cancel()
        mutableState.update { it.copy(roomCleanup = null, loading = false, failure = null) }
    }

    fun discardCleanupPreview() {
        val state = mutableState.value
        if (state.loading || state.roomCleanup is AdminRoomCleanup.Preview) {
            state.roomDetail?.roomId?.let(::discardRoomCleanup)
        }
    }

    fun previewRoomCleanup(roomId: String, days: Int, scope: AdminCleanupScope) {
        val state = mutableState.value
        if (state.section != AdminSection.ROOMS || state.busy || days !in AdminRoomCleanup.windows(scope) ||
            state.roomDetail?.roomId != roomId || state.rooms?.items?.contains(roomId) != true
        ) return
        mutableState.update { it.copy(roomCleanup = null) }
        runRead {
            change(this.previewRoomCleanup(roomId, days, scope)) { current, preview ->
                if (current.roomDetail?.roomId == roomId) current.copy(roomCleanup = preview) else current
            }
        }
    }

    fun applyRoomCleanup(preview: AdminRoomCleanup.Preview, confirmation: String) {
        val state = mutableState.value
        if (!state.canApplyRoomCleanup(preview, confirmation) ||
            state.administratorId != ownerIdentity?.userId || writeJob?.isActive == true
        ) return
        // Single use even on timeout. A receipt must never follow the user to another room.
        val submitted = AdminRoomCleanup.Submitted(preview.roomId, preview.days, preview.scope)
        mutableState.update { it.copy(roomCleanup = submitted) }
        runWrite(AdminSection.ROOMS, reload = false) {
            // The authenticated request lane may have been busy while this screen was closed.
            if (mutableState.value.roomCleanup !== submitted) throw AdminFailure(AdminFailureKind.CONFLICT)
            change(this.applyRoomCleanup(preview, confirmation)) { current, receipt ->
                if (current.roomCleanup === submitted) current.copy(roomCleanup = receipt) else current
            }
        }
    }

    private fun manageableUser(userId: String) = with(mutableState.value) {
        users?.items?.firstOrNull { it.userId == userId && it.canManage(administratorId) }
    }

    fun lock(userId: String, locked: Boolean, reason: String, durationSeconds: Int? = null) {
        val current = manageableUser(userId)?.locked ?: return
        if (current == locked) return
        mutate(AdminSection.USERS) { this.lock(userId, locked, reason, durationSeconds) }
    }

    fun resetNickname(user: AdminUser) {
        if (manageableUser(user.userId) != user || user.nicknameResetTarget(mutableState.value.administratorId) == null) return
        mutate(AdminSection.USERS) { this.resetNickname(user) }
    }

    fun sendPasswordResetEmail(user: AdminUser) {
        val current = mutableState.value
        if (!current.canSendPasswordResetEmail(user) || current.administratorId != ownerIdentity?.userId) return
        runWrite(AdminSection.USERS, reload = false) {
            val latest = mutableState.value
            if (latest.users !== current.users || latest.section != AdminSection.USERS ||
                latest.administratorId != current.administratorId) throw AdminFailure(AdminFailureKind.CONFLICT)
            change(this.sendPasswordResetEmail(user)) { state, receipt -> state.copy(feedback = receipt) }
        }
    }

    fun startBackup(password: String, local: Boolean) {
        val current = mutableState.value
        if (ownerIdentity == null || current.administratorId != ownerIdentity?.userId || current.busy ||
            current.section != AdminSection.OVERVIEW || current.overview?.backupJob?.canRequest != true ||
            current.overview?.backupJob?.local != local ||
            current.approvalMode == AdminApprovalMode.UNAVAILABLE ||
            (current.approvalMode == AdminApprovalMode.SELF) != password.isNotEmpty() || writeJob?.isActive == true) return
        val secret = password.toCharArray()
        runWrite(AdminSection.OVERVIEW, reload = false) {
            val latest = mutableState.value
            if (latest.overview?.backupJob != current.overview?.backupJob ||
                latest.administratorId != current.administratorId || latest.approvalMode != current.approvalMode ||
                latest.approverId != current.approverId) throw AdminFailure(AdminFailureKind.CONFLICT)
            val receipt = try {
                this.startBackup(secret, current.approvalMode, local)
            } finally {
                secret.fill('\u0000')
            }
            change(receipt) { state, data ->
                state.copy(overview = state.overview?.copy(backupJob = data),
                    backupStatusDelayed = false, feedback = AdminFeedback(AdminFeedbackKind.BACKUP_QUEUED))
            }
        }
        writeJob?.invokeOnCompletion { secret.fill('\u0000') } ?: secret.fill('\u0000')
    }

    fun setDebugPolicy(previous: AdminDebugPolicy, disabled: Boolean, message: String, password: String) {
        val active = owner ?: return
        val current = mutableState.value
        if (!current.canChangeDebugPolicy(previous) || current.administratorId != ownerIdentity?.userId ||
            (current.approvalMode == AdminApprovalMode.SELF) != password.isNotEmpty() || writeJob?.isActive == true) return
        val secret = password.toCharArray()
        runWrite(AdminSection.DEBUG_POLICY, reload = false) {
            val latest = mutableState.value
            if (latest.debugPolicy !== previous || latest.administratorId != current.administratorId ||
                latest.approvalMode != current.approvalMode || latest.approverId != current.approverId
            ) throw AdminFailure(AdminFailureKind.CONFLICT)
            val receipt = try {
                this.setDebugPolicy(previous, disabled, message, secret, current.approvalMode)
            } finally {
                secret.fill('\u0000')
            }
            DebugServices.adminReceipt(receipt, active)
            change(receipt) { state, data ->
                state.copy(debugPolicy = data, feedback = AdminFeedback(AdminFeedbackKind.DEBUG_POLICY_SAVED))
            }
        }
        writeJob?.invokeOnCompletion { secret.fill('\u0000') } ?: secret.fill('\u0000')
    }

    suspend fun loadMemberFeatures(user: AdminUser): MemberFeatures? {
        val active = owner ?: return null
        val identity = ownerIdentity ?: return null
        val revision = sectionRevision
        fun current() = revision == sectionRevision && isCurrent(active, identity) &&
            mutableState.value.let { it.administratorId == identity.userId && it.canSetMemberFeatures(user) }
        if (!current()) return null
        return try {
            active.session.administer(identity) { it.memberFeatures(user) }.takeIf { current() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val kind = failure.adminFailureKind()
            if (current() && (kind == AdminFailureKind.UNAUTHENTICATED || kind == AdminFailureKind.FORBIDDEN)) {
                showFailure(active, identity, kind, revision)
            }
            null
        }
    }

    fun setMemberFeatures(user: AdminUser, features: MemberFeatures, password: String) {
        val current = mutableState.value
        if (!current.canSetMemberFeatures(user) || user.userId != features.userId ||
            current.administratorId != ownerIdentity?.userId || writeJob?.isActive == true ||
            (current.approvalMode == AdminApprovalMode.SELF) != password.isNotEmpty()) return
        val secret = password.toCharArray()
        runWrite(AdminSection.USERS, reload = false) {
            val latest = mutableState.value
            if (latest.users !== current.users || latest.approvalMode != current.approvalMode ||
                latest.approverId != current.approverId) throw AdminFailure(AdminFailureKind.CONFLICT)
            val receipt = try {
                this.setMemberFeatures(user, features, secret, current.approvalMode)
            } finally {
                secret.fill('\u0000')
            }
            change(receipt) { state, result -> state.copy(feedback = result) }
        }
        writeJob?.invokeOnCompletion { secret.fill('\u0000') } ?: secret.fill('\u0000')
    }

    fun setAdministrator(user: AdminUser, administrator: Boolean, password: String) {
        val current = mutableState.value
        if (!current.canSetAdministrator(user, administrator) || current.administratorId != ownerIdentity?.userId ||
            (current.approvalMode == AdminApprovalMode.SELF) != password.isNotEmpty() || writeJob?.isActive == true) return
        val secret = password.toCharArray()
        runWrite(AdminSection.USERS, afterConfirmed = {
            if (administrator) badges.edit().putBoolean(adminBadgeKey(user.userId), true).apply()
            else clearBadge(user.userId)
        }) {
            // A queued write cannot take a previously viewed row into a different list or account.
            val latest = mutableState.value
            if (latest.users !== current.users || latest.approvalMode != current.approvalMode ||
                latest.approverId != current.approverId) throw AdminFailure(AdminFailureKind.CONFLICT)
            val receipt = try {
                this.setAdministrator(user, administrator, secret, current.approvalMode)
            } finally {
                secret.fill('\u0000')
            }
            change(receipt) { state, result -> state.copy(feedback = result, users = null) }
        }
        // The SDK may cancel the request before entering the write block.
        writeJob?.invokeOnCompletion { secret.fill('\u0000') } ?: secret.fill('\u0000')
    }

    fun decide(request: AdminApprovalRequest, approve: Boolean, password: String) {
        val current = mutableState.value
        if (!current.canDecide(request, System.currentTimeMillis()) || current.administratorId != ownerIdentity?.userId ||
            approve != password.isNotEmpty() || writeJob?.isActive == true) return
        val secret = password.toCharArray()
        runWrite(AdminSection.APPROVALS) {
            if (mutableState.value.approvals.none { it === request }) throw AdminFailure(AdminFailureKind.CONFLICT)
            val receipt = try {
                this.decide(request, approve, secret)
            } finally {
                secret.fill('\u0000')
            }
            change(receipt) { state, result ->
                state.copy(feedback = result, approvals = state.approvals.filterNot { it.requestId == request.requestId })
            }
        }
        writeJob?.invokeOnCompletion { secret.fill('\u0000') } ?: secret.fill('\u0000')
    }

    fun deactivate(userId: String, confirmation: String, reason: String) {
        if (manageableUser(userId)?.deactivationAllowed != true || confirmation != userId) return
        mutate(AdminSection.USERS) { this.deactivate(userId, confirmation, reason) }
    }

    fun markTest(userId: String, test: Boolean) {
        val current = manageableUser(userId)?.testAccount ?: return
        if (current == test) return
        mutate(AdminSection.USERS) { this.markTest(userId, test) }
    }

    fun pauseConfirmations() {
        // A pause and resume can be delivered before Compose sees a background frame.
        discardCleanupPreview()
        mutableState.update {
            if (it.administratorId == null) it
            else it.copy(confirmationRevision = it.confirmationRevision + 1, issuedInvite = null)
        }
    }

    fun createInvite(hours: Int) {
        val revision = mutableState.value.confirmationRevision
        runWrite(AdminSection.INVITES) {
            change(this.createInvite(hours)) { state, data ->
                state.copy(invites = null, issuedInvite = data.takeIf {
                    state.section == AdminSection.INVITES && state.confirmationRevision == revision
                }, feedback = AdminFeedback(AdminFeedbackKind.INVITE_CREATED))
            }
        }
    }

    fun revokeInvite(id: String) = runWrite(AdminSection.INVITES) {
        change(this.revokeInvite(id)) { state, receipt ->
            state.copy(feedback = receipt, issuedInvite = state.issuedInvite?.takeUnless { it.invite.id == id })
        }
    }

    // A separate, cancellable read keeps the draft, page and preview in the announcements section.
    suspend fun announcementRecipients(page: Int, search: String): AdminPage<AdminUser>? {
        val active = owner ?: return null
        val identity = ownerIdentity ?: return null
        val revision = sectionRevision
        fun current() = revision == sectionRevision && isCurrent(active, identity) &&
            mutableState.value.let { it.administratorId == identity.userId && it.section == AdminSection.ANNOUNCEMENTS }
        if (!current()) return null
        return try {
            active.session.administer(identity) { it.announcementRecipients(page, search) }.takeIf { current() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val kind = failure.adminFailureKind()
            if (current() && (kind == AdminFailureKind.UNAUTHENTICATED || kind == AdminFailureKind.FORBIDDEN)) {
                showFailure(active, identity, kind, revision)
            }
            null
        }
    }

    fun previewAnnouncement(draft: AdminAnnouncementDraft) = runWrite(null) {
        change(this.previewAnnouncement(draft)) { state, data ->
            state.copy(announcementPreview = data.takeIf { state.section == AdminSection.ANNOUNCEMENTS })
        }
    }

    fun saveAnnouncement(draft: AdminAnnouncementDraft, id: String? = null, revision: Long? = null) =
        mutate(AdminSection.ANNOUNCEMENTS) {
            val current = mutableState.value
            // A changed destination or audience needs its own confirmed server preview.
            if (draft.isBanner && current.announcementPreview?.draft != draft) {
                throw AdminFailure(AdminFailureKind.CONFLICT)
            }
            val previousText = id?.let { editedId ->
                current.announcements?.items?.singleOrNull {
                    it.id == editedId && it.revision == revision
                }?.draft?.newYearText ?: throw AdminFailure(AdminFailureKind.CONFLICT)
            }
            this.saveAnnouncement(draft, id, revision, previousText)
        }

    fun withdrawAnnouncement(id: String, revision: Long) =
        mutate(AdminSection.ANNOUNCEMENTS) {
            if (mutableState.value.announcements?.items?.any { it.id == id && it.revision == revision } != true) {
                throw AdminFailure(AdminFailureKind.CONFLICT)
            }
            this.withdrawAnnouncement(id, revision)
        }

    fun deleteMoment(post: AdminMoment, confirmation: String) {
        if (!state.value.canDeleteMoment(post) || confirmation != post.postId) return
        runWrite(AdminSection.MOMENTS, afterConfirmed = { owner -> onMomentDeleted(owner, post.postId) }) {
            change(this.deleteMoment(post.postId, confirmation)) { state, receipt ->
                val page = state.moments
                val remaining = page?.items?.filterNot { it.postId == receipt.removedPostId }
                state.copy(
                    feedback = receipt,
                    moments = if (page != null && remaining != null && remaining.size < page.items.size) {
                        page.copy(items = remaining, total = page.total?.minus(1))
                    } else page,
                )
            }
        }
    }

    fun dismissIssuedInvite() = mutableState.update { it.copy(issuedInvite = null) }
    fun dismissFeedback() = mutableState.update { it.copy(feedback = null, failure = null) }

    private fun mutate(refresh: AdminSection, call: suspend RinloAdminApi.() -> AdminFeedback) = runWrite(refresh) {
        change(call()) { state, data -> state.copy(feedback = data, announcementPreview = null) }
    }

    private fun runRead(pageRequest: Boolean = false, call: suspend RinloAdminApi.() -> AdminChange) {
        val active = owner ?: return
        val identity = ownerIdentity ?: return
        if (mutableState.value.administratorId != identity.userId) return
        readJob?.cancel()
        val revision = ++readRevision
        mutableState.update { it.copy(loading = true, failure = null) }
        readJob = scope.launch {
            try {
                val result = active.session.administer(identity) { api -> api.call() }
                if (isCurrent(active, identity) && revision == readRevision) {
                    applyResult(identity, result)
                    val shown = mutableState.value
                    // A concurrent decision may have emptied the last page. Future refreshes
                    // must use the page we actually showed, including after a successful write.
                    if (pageRequest && shown.section == query.section && shown.displayedPage?.page == 1 && query.page > 1) {
                        query = query.copy(page = 1, reportBoundaries = emptyList())
                    }
                    if (pageRequest && shown.administratorId == identity.userId && shown.section == AdminSection.APPEALS &&
                        shown.appeals?.page == 1 && AppealStatus.fromSearch(shown.userSearch) == AppealStatus.PENDING
                    ) shown.pendingAppeals?.let {
                        AdminAppealNotices.seen(context, active.namespace, identity, it, shown.pendingAppealRevision)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (revision == readRevision && isCurrent(active, identity)) {
                    val kind = failure.adminFailureKind()
                    // Either dashboard endpoint can be first to report a revoked administrator.
                    // Don't keep a successful disk sample visible during a second permission probe.
                    if (pageRequest && mutableState.value.section == AdminSection.OVERVIEW &&
                        (kind == AdminFailureKind.FORBIDDEN || kind == AdminFailureKind.UNAUTHENTICATED)) {
                        clearBadge(identity.userId)
                        clearAccess(kind)
                        return@launch
                    }
                    // A failed refresh after a confirmed write must not offer actions on stale records.
                    if (pageRequest) mutableState.update { current ->
                        current.withoutResults().copy(
                            section = current.section, userSearch = current.userSearch, oldestFirst = current.oldestFirst,
                            accountFilter = current.accountFilter,
                            feedback = current.feedback, issuedInvite = current.issuedInvite, loading = true,
                        )
                    }
                    showFailure(active, identity, kind)
                }
            } finally {
                if (isCurrent(active, identity) && revision == readRevision) mutableState.update { it.copy(loading = false) }
            }
            // This read job is cancelled on pause, refresh, role loss or account switch.
            // Do not hold an SDK request or mark the page busy while waiting for expiry.
            if (!pageRequest || revision != readRevision || !isCurrent(active, identity)) return@launch
            val inventory = mutableState.value.overview ?: return@launch
            val sampledAt = inventory.matrixMediaSampledAt ?: return@launch
            delay(inventory.inventoryLifetime())
            if (revision == readRevision && isCurrent(active, identity)) mutableState.update {
                it.expireAdminInventory(sampledAt)
            }
        }
    }

    /** Both the admin panel and direct moderation from a profile go through this single owner-bound lane. */
    suspend fun <T> authorizedWrite(
        active: LoginSessionOwner,
        identity: SessionIdentity,
        operation: suspend (RinloAdminApi) -> T,
    ): T {
        if (!isCurrent(active, identity) || mutableState.value.administratorId != identity.userId) {
            throw AdminFailure(AdminFailureKind.FORBIDDEN)
        }
        if (securityOperation != null) throw AdminFailure(AdminFailureKind.CONFLICT)
        val token = Any()
        securityOperation = token
        return try {
            active.session.administerWithApproval(identity, { pending ->
                if (securityOperation === token && isCurrent(active, identity)) mutableState.update {
                    if (it.administratorId == identity.userId) it.copy(waiting = pending) else it
                }
            }, operation)
        } finally {
            if (securityOperation === token) securityOperation = null
        }
    }

    private fun runWrite(
        refreshSection: AdminSection?,
        afterConfirmed: (LoginSessionOwner) -> Unit = {},
        reload: Boolean = true,
        call: suspend RinloAdminApi.() -> AdminChange,
    ) {
        val active = owner ?: return
        val identity = ownerIdentity ?: return
        val section = refreshSection ?: AdminSection.ANNOUNCEMENTS
        val state = mutableState.value
        if (state.administratorId != identity.userId || state.section != section || state.busy || writeJob?.isActive == true) return
        val revision = sectionRevision
        mutableState.update { it.copy(mutating = true, failure = null, feedback = null) }
        writeJob = scope.launch {
            try {
                val result = authorizedWrite(active, identity) { api -> api.call() }
                if (isCurrent(active, identity) && mutableState.value.administratorId == identity.userId) {
                    afterConfirmed(active)
                    if (revision == sectionRevision) {
                        applyResult(identity, result)
                        if (refreshSection != null && reload) {
                            // The new code is only returned once. Refresh the newest page
                            // without clearing the receipt as a normal page change would.
                            if (refreshSection == AdminSection.INVITES &&
                                mutableState.value.feedback?.kind == AdminFeedbackKind.INVITE_CREATED) {
                                query = query.copy(page = 1)
                            }
                            refresh()
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val kind = failure.adminFailureKind()
                if (revision == sectionRevision || kind == AdminFailureKind.UNAUTHENTICATED || kind == AdminFailureKind.FORBIDDEN) {
                    showFailure(active, identity, kind, revision)
                }
            } finally {
                if (isCurrent(active, identity)) mutableState.update { it.copy(mutating = false) }
            }
        }
    }

    private fun applyResult(identity: SessionIdentity, change: AdminChange) {
        if (mutableState.value.administratorId == identity.userId) mutableState.update(change)
    }

    private suspend fun showFailure(
        active: LoginSessionOwner, identity: SessionIdentity, failure: AdminFailureKind,
        revision: Long = sectionRevision,
    ) {
        if (!isCurrent(active, identity)) return
        var invalidateBadge = failure == AdminFailureKind.UNAUTHENTICATED
        var accessFailure = failure
        val loseAccess = when (failure) {
            AdminFailureKind.UNAUTHENTICATED -> true
            AdminFailureKind.FORBIDDEN -> try {
                active.session.administer(identity) { it.administrator() } != identity.userId
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val kind = error.adminFailureKind()
                accessFailure = kind
                invalidateBadge = kind == AdminFailureKind.UNAUTHENTICATED || kind == AdminFailureKind.FORBIDDEN
                true
            }
            else -> false
        }
        if (!isCurrent(active, identity)) return
        if (invalidateBadge) clearBadge(identity.userId)
        if (loseAccess) clearAccess(accessFailure)
        else if (revision == sectionRevision) mutableState.update { it.copy(failure = failure) }
    }

    private fun clearAccess(failure: AdminFailureKind) {
        stopOverview()
        accessRevision++
        readRevision++
        sectionRevision++
        readJob?.cancel()
        checkJob?.cancel()
        writeJob?.cancel()
        query = PageRequest()
        detailRequest = null
        mutableState.update { AdminState(failure = failure, confirmationRevision = it.confirmationRevision + 1) }
    }

    private fun isCurrent(active: LoginSessionOwner, identity: SessionIdentity) =
        owner === active && ownerIdentity == identity && active.identity == identity
}

// Backup receipts can replace the overview object, but never renew the inventory.
internal fun AdminState.expireAdminInventory(sampledAt: Long): AdminState {
    val latest = overview?.takeIf { it.matrixMediaSampledAt == sampledAt } ?: return this
    return copy(overview = latest.withoutInventory())
}

internal fun AdminState.withAppealSnapshot(count: Long?, revision: Long? = null): AdminState = copy(
    pendingAppeals = count,
    // A page response may have a count only. Do not synthesize a new arrival on every page load.
    pendingAppealRevision = when {
        count == null -> null
        count == 0L -> 0L
        else -> revision ?: pendingAppealRevision?.takeIf { it > 0 }
    },
)

private fun AdminState.canLeaveForAppeals() =
    !loading && !mutating && probing == null && waiting == null &&
        issuedInvite == null && roomCleanup == null && announcementPreview == null

internal suspend fun awaitAppealAccess(
    check: Job,
    account: String,
    current: () -> AdminState?,
): Boolean = withTimeoutOrNull(10_000L) {
    check.join()
    currentCoroutineContext().ensureActive()
    !check.isCancelled && current()?.let {
        it.administratorId == account && !it.checking && it.failure == null && it.canLeaveForAppeals()
    } == true
} == true

/** Serialize checks. An individual unavailable service does not prevent checking the remaining ones. */
internal suspend fun probeAdminServices(
    services: List<AdminService>,
    current: () -> Boolean,
    probe: suspend (AdminService) -> AdminProbeResult,
    record: (AdminService, AdminProbeResult) -> Unit,
): AdminFailureKind? {
    for (service in services) {
        currentCoroutineContext().ensureActive()
        if (!current()) return null
        val result = try {
            probe(service)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val kind = failure.adminFailureKind()
            if (kind == AdminFailureKind.UNAUTHENTICATED || kind == AdminFailureKind.FORBIDDEN) return kind
            AdminProbeResult(AdminProbeStatus.UNAVAILABLE, System.currentTimeMillis(), null, "", kind)
        }
        currentCoroutineContext().ensureActive()
        if (!current()) return null
        record(service, result)
        if (result.failure == AdminFailureKind.RATE_LIMITED) return result.failure
    }
    return null
}

// A server may return an empty page after another admin changes the filtered set.
// Go directly to the first page once. Transport failures must stay failures.
internal suspend fun <T> adminPageResult(
    requested: Int, pageOf: (T) -> AdminPage<*>, fetch: suspend (Int) -> T,
): T {
    val result = fetch(requested)
    if (requested <= 1 || pageOf(result).items.isNotEmpty()) return result
    currentCoroutineContext().ensureActive()
    return fetch(1)
}

private suspend fun <T> adminPage(page: Int, fetch: suspend (Int) -> AdminPage<T>) =
    adminPageResult(page, { it }, fetch)

internal fun AdminState.withInvites(
    page: AdminPage<AdminInvite>, now: Long,
): AdminState = copy(
    invites = page,
    issuedInvite = issuedInvite?.takeIf { issued ->
        issued.invite.expiresAt > now && page.items.none { it.id == issued.invite.id && it != issued.invite }
    },
)

private typealias AdminChange = (AdminState) -> AdminState

private fun <T> change(value: T, apply: (AdminState, T) -> AdminState): AdminChange = { state -> apply(state, value) }

internal fun Exception.adminFailureKind(): AdminFailureKind = when (this) {
    is AdminFailure -> kind
    is MatrixSessionFailure -> when (reason) {
        SessionFailureReason.NOT_OPEN, SessionFailureReason.CLOSED, SessionFailureReason.SESSION_INVALIDATED ->
            AdminFailureKind.UNAUTHENTICATED
        SessionFailureReason.CREDENTIALS_REJECTED, SessionFailureReason.ORIGIN_MISMATCH -> AdminFailureKind.FORBIDDEN
        SessionFailureReason.RATE_LIMITED -> AdminFailureKind.RATE_LIMITED
        else -> AdminFailureKind.UNAVAILABLE
    }
    else -> AdminFailureKind.UNAVAILABLE
}
