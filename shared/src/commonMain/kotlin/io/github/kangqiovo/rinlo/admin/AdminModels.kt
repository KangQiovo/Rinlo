package io.github.kangqiovo.rinlo.admin

import io.github.kangqiovo.rinlo.session.MaxAnnouncementBytes
import io.github.kangqiovo.rinlo.session.DefaultFireworkText
import io.github.kangqiovo.rinlo.session.validBannerSubtitle
import io.github.kangqiovo.rinlo.session.validBannerTitle
import io.github.kangqiovo.rinlo.session.validBannerUrl
import io.github.kangqiovo.rinlo.session.validFireworkText
import kotlin.time.TimeSource

enum class AdminSection { OVERVIEW, APPROVALS, SERVICES, USERS, REGISTRATIONS, REPORTS, APPEALS, ROOMS, INVITES, RECALLS, ANNOUNCEMENTS, MOMENTS, INCIDENTS, DEBUG_POLICY, DIAGNOSTICS }

enum class AdminIncidentSource(val wireName: String, val metric: Boolean = false) {
    OVERVIEW("overview"), USERS("users"), REGISTRATIONS("new-users"), ROOMS("rooms"),
    INVITES("invites"), RECALLS("message-recalls"), REPORTS("message-reports"), ANNOUNCEMENTS("announcements"),
    STORAGE("storage", true), MEMORY("memory", true), MOMENTS_MEDIA("moments-media", true), WEB_PUSH("web-push", true),
    WEB_LOGIN("login"), MEMBER_LOGIN("member"), FCM("fcm"),
}

enum class AdminIncidentReason(val wireName: String, val delivery: Boolean = false) {
    CREDENTIALS("credentials"), DENIED("denied"), ROLE("role"), ORIGIN("origin"), FACTOR("factor"),
    TRUSTED("trusted"), RESTRICTED("restricted"), LIMITED("limited"), SERVICE("service"), REQUEST("request"),
    UNREGISTERED("unregistered", true), RETRY("retry", true), CONFIGURATION("configuration-error", true),
}

enum class AdminIncidentCoverage { LEGACY, ALL, GATEWAY_UNAVAILABLE }

data class AdminIncident(
    val id: Long, val occurredAt: Long, val source: AdminIncidentSource, val status: Long?,
    val reason: AdminIncidentReason? = null,
) {
    init {
        require(id > 0 && occurredAt in 1L..8_640_000_000_000_000L)
        when (source) {
            AdminIncidentSource.WEB_LOGIN, AdminIncidentSource.MEMBER_LOGIN -> require(reason?.delivery == false)
            AdminIncidentSource.FCM -> require(reason?.delivery == true)
            else -> require(reason == null)
        }
        require(if (source.metric || source == AdminIncidentSource.FCM) status == null
                else status != null && status in 400L..599L)
    }
}

enum class AdminFailureKind {
    UNAUTHENTICATED, FORBIDDEN, INVALID, NOT_FOUND, CONFLICT, RATE_LIMITED, UNAVAILABLE, PASSWORD_REJECTED,
    NO_VERIFIED_EMAIL, RESET_EMAIL_UNCONFIRMED, APPROVAL_EXPIRED, APPROVAL_REJECTED,
}

class AdminFailure(val kind: AdminFailureKind, internal val httpStatus: Int? = null) :
    IllegalStateException("Rinlo administration: ${kind.name}")

enum class AdminApprovalMode { SELF, DELEGATED, UNAVAILABLE }

data class AdminAccess(
    val userId: String,
    val mode: AdminApprovalMode,
    val approverId: String?,
    val pendingAppeals: Long? = null,
    val pendingAppealRevision: Long? = null,
)

enum class AdminSecurityAction(val path: String) {
    ROLE("users/administrator"), FEATURES("users/features"), LOCK("users/lock"), DEACTIVATE("users/deactivate"),
    NICKNAME("users/reset-nickname"), PASSWORD_RESET("users/password-reset-email"),
    TEST("new-users/test"), CLEANUP("rooms/cleanup/apply"), INVITE("invites"),
    REVOKE_INVITE("invites/revoke"), MOMENT("moments/delete"), BACKUP("backups/start"), DEBUG_POLICY("debug-policy"),
}

/** The review and its password must never outlive the authorizing account's current UI. */
data class AdminApprovalRequest(
    val requestId: String,
    val approverId: String,
    val requesterId: String,
    val action: AdminSecurityAction,
    val summary: String,
    val expiresAt: Long,
) {
    override fun toString() = "AdminApprovalRequest(action=$action)"
}

class AdminWaiting(val approverId: String, val expiresAt: Long)

enum class AdminAccountFilter { ALL, TEST, LOGIN_REVIEW }
enum class AdminLoginIssue { UNBOUND, UNRECOGNIZED }

private val nonPrintableReason = Regex("""[^\p{L}\p{M}\p{N}\p{P}\p{S} ]""")
private val serviceId = Regex("[a-z0-9-]{1,32}")

/** The server supplies a fixed catalog. A probe identifies one entry and cannot carry a URL. */
data class AdminService(val id: String, val name: String) {
    init {
        require(id.matches(serviceId) && name.isNotBlank() && name.isProbeText(48))
    }
}

enum class AdminProbeStatus { OK, ERROR, UNAVAILABLE, DISABLED }

/** Latency is measured by the server only. A request failure has no server measurement. */
data class AdminProbeResult(
    val status: AdminProbeStatus,
    val checkedAt: Long,
    val elapsedMs: Long?,
    val detail: String,
    val failure: AdminFailureKind? = null,
) {
    init {
        require(checkedAt in 1L..8_640_000_000_000_000L && detail.isProbeText(120))
        require(status != AdminProbeStatus.OK || elapsedMs != null)
        require(elapsedMs == null || elapsedMs >= 0 && status != AdminProbeStatus.DISABLED)
        require(failure == null || status == AdminProbeStatus.UNAVAILABLE && elapsedMs == null && detail.isEmpty())
    }
}

private fun String.isProbeText(limit: Int) = length - count { it.isLowSurrogate() } <= limit &&
    !nonPrintableReason.containsMatchIn(this)

/** Match the optional single-line field and its UTF-16 limit on the server and web. */
fun validAdminRestrictionReason(value: String): Boolean =
    value.length <= 200 && !nonPrintableReason.containsMatchIn(value)

private val invalidFeatureReason = Regex("""[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]""")
fun validFeatureReason(value: String): Boolean =
    value.length - value.count { it.isLowSurrogate() } <= 200 && !invalidFeatureReason.containsMatchIn(value)

// The admin API uses fixed 365-day years, independent of calendar and time zone.
const val AdminYearSeconds = 365 * 24 * 60 * 60
const val MaxAdminYears = 10
const val MaxAdminDurationSeconds = MaxAdminYears * AdminYearSeconds
const val MaxFeatureMinutes = MaxAdminDurationSeconds / 60
private const val AdminWindowMillis = MaxAdminDurationSeconds * 1_000L

/** Global Android Debug availability, with compare-and-swap revision. */
data class AdminDebugPolicy(val disabled: Boolean, val message: String, val revision: Long) {
    init {
        require(revision in 0..9_007_199_254_740_991L && validDebugNotice(message))
    }
    override fun toString() = "AdminDebugPolicy(disabled=$disabled, revision=$revision)"
}

fun validDebugNotice(text: String): Boolean =
    text.length <= 1000 && text.length - text.count { it.isLowSurrogate() } <= 500 &&
        text.none { (it.isISOControl() && it != '\n') || it.category == CharCategory.FORMAT } &&
        utf8Size(text) != null

data class AdminLoginReview(val scanned: Long, val needsReview: Long, val administrators: Long) {
    init {
        require(scanned > 0 && needsReview in 0..scanned && administrators in 0..needsReview)
    }
}

data class AdminPage<T>(
    val items: List<T>, val page: Int, val hasNext: Boolean, val total: Long?,
    val serverClock: AdminServerClock? = null,
    val loginReview: AdminLoginReview? = null,
    val incidentCoverage: AdminIncidentCoverage? = null,
)

/** Announcement dates are server instants. A wall clock change must not reschedule a draft. */
class AdminServerClock(private val serverTime: Long, private val sampledAt: TimeSource = TimeSource.Monotonic) {
    private val received = sampledAt.markNow()
    fun now(): Long = serverTime + received.elapsedNow().inWholeMilliseconds
}

/** Use the same binary units and one decimal of precision as the web console. */
fun formatAdminBytes(bytes: Long): String {
    require(bytes >= 0L)
    val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
    var scale = 1L
    var unit = 0
    while (unit < units.lastIndex && bytes >= scale * 1024) {
        scale *= 1024
        unit++
    }
    val tenths = (bytes / scale) * 10 + ((bytes % scale) * 10 + scale / 2) / scale
    val fraction = if (tenths % 10 == 0L) "" else ".${tenths % 10}"
    return "${tenths / 10}$fraction ${units[unit]}"
}

enum class AdminBackupState { UNAVAILABLE, IDLE, QUEUED, RUNNING, SUCCEEDED, FAILED }

data class AdminBackupJob(
    val state: AdminBackupState, val requestedAt: Long?, val completedAt: Long?, val reason: String?,
    val local: Boolean = false,
) {
    val inProgress get() = state == AdminBackupState.QUEUED || state == AdminBackupState.RUNNING
    val canRequest get() = state in setOf(AdminBackupState.IDLE, AdminBackupState.SUCCEEDED, AdminBackupState.FAILED)
}

data class AdminOverview(
    val healthy: Boolean,
    val version: String,
    val roomCount: Long,
    val hostMemoryTotalBytes: Long?,
    val hostMemoryAvailableBytes: Long?,
    val dataVolumeTotalBytes: Long?,
    val dataVolumeFreeBytes: Long?,
    val momentsMediaBytes: Long?,
    val matrixWebPushEnabled: Boolean?,
    val hostBackupStatus: AdminBackupStatus?,
    val nativePushLastVerifiedAt: Long?,
    val matrixMediaBytes: Long? = null,
    val matrixMediaSampledAt: Long? = null,
    val matrixMediaFiles: Long? = null,
    val matrixDatabaseBytes: Long? = null,
    val matrixMediaOlderThan30DaysBytes: Long? = null,
    val testAccountCount: Long? = null,
    val dataVolumeUsedBytes: Long? = null,
    val dataVolumeSampledAt: Long? = null,
    val backupJob: AdminBackupJob? = null,
    val pendingAppeals: Long? = null,
    val pendingAppealRevision: Long? = null,
) {
    fun withStorage(sample: AdminStorageSample?) = copy(
        dataVolumeTotalBytes = sample?.total,
        dataVolumeFreeBytes = sample?.free,
        dataVolumeUsedBytes = sample?.used,
        dataVolumeSampledAt = sample?.sampledAt,
    )
}

/** File system reserved blocks can make used + available strictly less than total. */
data class AdminStorageSample(val total: Long, val free: Long, val used: Long, val sampledAt: Long) {
    init {
        require(total > 0 && free in 0..total && used in 0..(total - free))
        require(sampledAt in 1L..8_640_000_000_000_000L)
    }
}

/** Do not round small files down to zero, or a nearly full disk up to 100%. */
fun storageShare(value: Long?, total: Long?): String? {
    if (total == null || total <= 0L || value == null || value !in 0..total) return null
    if (value == 0L) return "0%"
    if (value == total) return "100%"
    val percent = value.toDouble() / total * 100
    return when {
        percent < 1 -> "<1%"
        percent > 99 -> ">99%"
        else -> (percent + 0.5).toInt().toString() + "%"
    }
}

data class AdminBackupStatus(val capturedAt: Long, val verifiedAt: Long, val restoredAt: Long?)

data class AdminUser(
    val userId: String,
    val locked: Boolean?,
    val administrator: Boolean,
    val deactivated: Boolean,
    val deactivationAllowed: Boolean,
    val testAccount: Boolean?,
    val loginIssue: AdminLoginIssue? = null,
    val nickname: String? = null,
    val nicknameResetAllowed: Boolean = false,
    val roleChangeAllowed: Boolean = false,
    val featureChangeAllowed: Boolean = false,
) {
    fun canManage(viewer: String?) = loginIssue == null && viewer != null && viewer != userId && !administrator && !deactivated

    // The verified delivery address stays on the server.
    fun canReceivePasswordResetEmail(viewer: String?): Boolean = viewer != null && canManage(viewer) &&
        locked == false && !userId.startsWith("@conduit:") && userId.substringAfter(':') == viewer.substringAfter(':')

    fun canChangeRole(viewer: String?): Boolean = roleChangeAllowed && loginIssue == null && !deactivated &&
        viewer != null && viewer != userId && !userId.startsWith("@conduit:") &&
        userId.substringAfter(':') == viewer.substringAfter(':')

    fun canChangeFeatures(viewer: String?): Boolean = featureChangeAllowed && loginIssue == null && !deactivated &&
        viewer != null && viewer != userId && !userId.startsWith("@conduit:") &&
        userId.substringAfter(':') == viewer.substringAfter(':')

    /** Never infer permission from an account number alone, including on older panels. */
    fun nicknameResetTarget(viewer: String?): String? {
        if (!nicknameResetAllowed || !canManage(viewer) || nickname.isNullOrBlank() || nickname.length > 80 ||
            nickname.any(Char::isISOControl)) return null
        val uid = userId.substringBefore(':').removePrefix("@")
        if (uid.length != 8 || uid.any { it !in '0'..'9' }) return null
        return "UID_$uid".takeUnless { it == nickname }
    }
}

data class AdminRegistration(
    val userId: String,
    val account: String,
    val nickname: String?,
    val rank: Long,
    val createdAt: Long,
)

data class AdminRoomDetail(
    val roomId: String,
    val name: String?,
    val joinedCount: Long?,
    val encryption: String?,
    val roomType: String?,
)

enum class AdminCleanupScope(val wireName: String) { TEST("test"), ALL("all") }

enum class AdminCleanupReason(val wireName: String) {
    READY("ready"), EMPTY("empty"), NOT_JOINED("not_joined"), MIXED("mixed"),
    NO_PERMISSION("no_permission"), UNVERIFIED("unverified"), UNSUPPORTED("unsupported"),
}

/** Metadata from a verified Megolm event. This never contains an event body or a ciphertext. */
class AdminCleanupMessage(val userId: String, val eventId: String, val sentAtMs: Long, val contentBytes: Long)

/** Short-lived state of the open room only. Never save the challenge or the plan to disk. */
sealed interface AdminRoomCleanup {
    val roomId: String
    val days: Int
    val scope: AdminCleanupScope

    class Preview internal constructor(
        internal val ownerId: String,
        override val roomId: String,
        override val days: Int,
        val reason: AdminCleanupReason,
        val count: Long,
        val contentBytes: Long,
        val hasMore: Boolean,
        val confirmation: String?,
        val expiresAt: Long?,
        internal val planId: String?,
        private val clock: AdminServerClock,
        override val scope: AdminCleanupScope,
        val messages: List<AdminCleanupMessage>,
    ) : AdminRoomCleanup {
        init {
            require(days in AdminRoomCleanup.windows(scope) && count >= 0 && contentBytes >= 0)
            require(count == messages.size.toLong() && messages.distinctBy { it.eventId }.size == messages.size)
            var remaining = contentBytes
            for (message in messages) {
                require(message.contentBytes in 1..remaining && message.sentAtMs in 1L until 8_640_000_000_000_000L)
                require(scope != AdminCleanupScope.TEST || message.userId != ownerId)
                remaining -= message.contentBytes
            }
            require(remaining == 0L)
            if (reason == AdminCleanupReason.READY) {
                require(count > 0 && expiresAt != null && expiresAt > 0)
                require(confirmation?.matches(Regex("[0-9]{6}")) == true)
                require(planId?.matches(Regex("[0-9a-f]{32}")) == true)
            } else {
                require(count == 0L && contentBytes == 0L && !hasMore)
                require(confirmation == null && expiresAt == null && planId == null)
            }
        }

        fun remainingMillis(): Long = expiresAt?.let { (it - clock.now()).coerceAtLeast(0L) } ?: 0L
        fun accepts(input: String): Boolean = reason == AdminCleanupReason.READY &&
            input == confirmation && remainingMillis() > 0
    }

    /** Replace the challenge before dispatch, even when the server's response is lost. */
    class Submitted(override val roomId: String, override val days: Int, override val scope: AdminCleanupScope) : AdminRoomCleanup

    class Receipt internal constructor(
        override val roomId: String,
        override val days: Int,
        val requested: Long,
        val confirmed: Long,
        val unconfirmed: Long,
        val hasMore: Boolean,
        override val scope: AdminCleanupScope,
    ) : AdminRoomCleanup {
        init {
            require(days in AdminRoomCleanup.windows(scope))
            require(requested > 0 && confirmed in 0L..requested && unconfirmed == requested - confirmed)
        }
    }

    companion object {
        val windows = listOf(1, 7, 30, 90)
        private val allWindows = windows + 0
        fun windows(scope: AdminCleanupScope) = if (scope == AdminCleanupScope.ALL) allWindows else windows
    }
}

data class AdminInvite(
    val id: String,
    val createdAt: Long,
    val expiresAt: Long,
    val usedAt: Long?,
    val revokedAt: Long?,
    val reservedAt: Long?,
)

class AdminIssuedInvite(val invite: AdminInvite, val code: String)

enum class AdminReportStatus(val wire: String) {
    OPEN("open"), RESOLVED("resolved"), DISMISSED("dismissed")
}

/** The existing section pager passes one transient search key through refresh, paging and writes.
 * Only the first delimiter separates status from the exact opaque room identifier. */
class AdminReportFilter(val status: String, val roomId: String? = null, val eventId: String? = null) {
    init {
        require(status == "all" || AdminReportStatus.entries.any { it.wire == status })
        require(roomId == null || (roomId.length in 2..255 && roomId.startsWith('!') &&
            roomId.all { it in '!'..'~' }))
        require(eventId == null || (roomId != null && eventId.length in 2..255 && eventId.startsWith('$') &&
            eventId.all { it in '!'..'~' }))
    }

    fun searchKey(): String = if (roomId == null) status else "$status|$roomId" + (eventId?.let { " $it" } ?: "")

    fun includes(report: AdminReport): Boolean =
        (status == "all" || status == report.status.wire) && (roomId == null || roomId == report.roomId) &&
            (eventId == null || eventId == report.eventId)

    companion object {
        fun parse(key: String): AdminReportFilter {
            if (key.isEmpty()) return AdminReportFilter(AdminReportStatus.OPEN.wire)
            if ('|' !in key) return AdminReportFilter(key)
            // Matrix identifiers may contain pipes, but never spaces.
            val scope = key.substringAfter('|')
            return AdminReportFilter(key.substringBefore('|'), scope.substringBefore(' '),
                if (' ' in scope) scope.substringAfter(' ') else null)
        }
    }
}

typealias AdminReportReason = io.github.kangqiovo.rinlo.chat.ReportCategory

/** The values are the bottom IDs actually seen on the pages preceding this one. */
fun AdminState.reportPageBoundaries(previous: List<Long>, page: Int, search: String): List<Long> {
    if (page <= 1 || section != AdminSection.REPORTS || userSearch != search || administratorId == null) {
        return emptyList()
    }
    // Retain the same starting point on retry even if a failed read cleared the cards.
    if (page - 1 <= previous.size) return previous.take(page - 1)
    val shown = reports ?: return emptyList()
    if (shown.page != page - 1 || shown.page != previous.size + 1 || !shown.hasNext) return emptyList()
    return previous + (shown.items.lastOrNull()?.id ?: return emptyList())
}

// Metadata only. Do not log this object or serialize it into saved navigation state.
class AdminReport(
    val id: Long,
    val reporterId: String,
    val userId: String,
    val roomId: String,
    val eventId: String,
    val sentAtMs: Long,
    val reportedAtMs: Long,
    val reason: AdminReportReason,
    val status: AdminReportStatus,
    val handledBy: String?,
    val handledAtMs: Long?,
)

data class AdminRecall(
    val userId: String,
    val roomId: String,
    val eventId: String,
    val sentAtMs: Long,
    val requestedAtMs: Long,
)

enum class AdminMomentVisibility { ALL, CONTACTS, SELECTED }

data class AdminMoment(
    val postId: String,
    val authorId: String,
    val createdAt: Long,
    val visibility: AdminMomentVisibility,
)

enum class AdminAnnouncementStatus { SCHEDULED, ACTIVE, EXPIRED }

data class AdminAnnouncementDraft(
    val title: String,
    val markdown: String,
    val startAt: Long,
    val endAt: Long,
    val closeAfter: Long? = null,
    val isHtml: Boolean = false,
    val newYear2027: Boolean = false,
    val notifyAt: Long? = null,
    // Null is a deliberate broadcast. An empty selection must never become a broadcast.
    val recipients: Set<String>? = null,
    val newYearSeconds: Int = 20,
    val displayMode: String = "dialog",
    val pageSeconds: Int = 15,
    val pageOpacity: Int = 100,
    val newYearText: String = DefaultFireworkText,
    val bannerSubtitle: String = "",
    val bannerAction: String = "none",
    val bannerUrl: String = "",
) {
    val isBanner get() = displayMode == "banner"
    val hasArticle get() = !isBanner || bannerAction == "activity"

    /** The lead time and duration each have their own window, matching announcements._editable. */
    fun issue(now: Long? = null): AdminDraftIssue? =
        if (hasArticle && !validAnnouncementBody(markdown)) AdminDraftIssue.MARKDOWN else settingsIssue(now)

    /** The editor can reuse a validated body when only times or recipients change. */
    fun settingsIssue(now: Long? = null): AdminDraftIssue? = when {
        isBanner && !validBannerTitle(title) -> AdminDraftIssue.TITLE
        !isBanner && (title.length > 240 || title.length - title.count { it.isLowSurrogate() } > 120 ||
            title.any(Char::isISOControl) || utf8Size(title) == null) -> AdminDraftIssue.TITLE
        isBanner && !validBannerSubtitle(bannerSubtitle) -> AdminDraftIssue.BANNER_SUBTITLE
        isBanner && bannerAction != "none" && bannerAction != "activity" && bannerAction != "url" -> AdminDraftIssue.DISPLAY
        isBanner && (if (bannerAction == "url") !validBannerUrl(bannerUrl) else bannerUrl.isNotEmpty()) ->
            AdminDraftIssue.BANNER_URL
        isBanner && (closeAfter != null || notifyAt != null || newYear2027 || pageSeconds != 15 ||
            pageOpacity != 100 || newYearSeconds != 20 || newYearText != DefaultFireworkText || !hasArticle && isHtml) ->
            AdminDraftIssue.DISPLAY
        !isBanner && (bannerSubtitle.isNotEmpty() || bannerAction != "none" || bannerUrl.isNotEmpty()) -> AdminDraftIssue.DISPLAY
        startAt < 0 || (now != null && startAt > now + AdminWindowMillis) -> AdminDraftIssue.START
        endAt <= startAt || endAt - startAt > AdminWindowMillis || (now != null && endAt <= now) -> AdminDraftIssue.END
        !isBanner && displayMode != "dialog" && displayMode != "page" -> AdminDraftIssue.DISPLAY
        displayMode == "page" && pageSeconds !in 1..300 -> AdminDraftIssue.PAGE_SECONDS
        displayMode == "page" && pageOpacity !in 10..100 -> AdminDraftIssue.PAGE_OPACITY
        closeAfter != null && closeAfter !in startAt..endAt -> AdminDraftIssue.CLOSE
        displayMode == "page" && closeAfter != null && closeAfter - startAt > pageSeconds * 1_000L -> AdminDraftIssue.CLOSE
        newYear2027 && (newYearSeconds !in 1..300 || !validFireworkText(newYearText)) -> AdminDraftIssue.EFFECT
        notifyAt != null && notifyAt !in startAt until endAt -> AdminDraftIssue.NOTIFY
        recipients != null && (recipients.isEmpty() || recipients.any { it.isBlank() }) -> AdminDraftIssue.RECIPIENTS
        else -> null
    }
}

fun validAnnouncementBody(text: String): Boolean = text.length in 1..MaxAnnouncementBytes &&
    text.isNotBlank() && text.none { it.isISOControl() && it !in "\t\r\n" } &&
    utf8Size(text) in 1..MaxAnnouncementBytes

enum class AdminDraftIssue {
    TITLE, MARKDOWN, START, END, CLOSE, NOTIFY, RECIPIENTS, EFFECT, DISPLAY, PAGE_SECONDS, PAGE_OPACITY,
    BANNER_SUBTITLE, BANNER_URL,
}

private fun utf8Size(text: String): Int? = try {
    text.encodeToByteArray(throwOnInvalidSequence = true).size
} catch (_: kotlin.text.CharacterCodingException) {
    null
}

data class AdminAnnouncement(
    val id: String,
    val revision: Long,
    val draft: AdminAnnouncementDraft,
    val status: AdminAnnouncementStatus,
    val updatedBy: String,
    val updatedAt: Long,
)

data class AdminAnnouncementPreview(val draft: AdminAnnouncementDraft, val status: AdminAnnouncementStatus, val serverTime: Long)

enum class AdminFeedbackKind {
    APPEAL_ACCEPTED, APPEAL_REJECTED, FEATURES_SAVED,
    LOCKED, UNLOCKED, DEACTIVATED, TEST_MARKED, TEST_UNMARKED, INVITE_CREATED, INVITE_REVOKED,
    ANNOUNCEMENT_SAVED, ANNOUNCEMENT_WITHDRAWN, MOMENT_DELETED, NICKNAME_RESET, NICKNAME_RESET_PENDING,
    ADMIN_GRANTED, ADMIN_REVOKED, PASSWORD_RESET_EMAIL_SENT, APPROVED, REJECTED, BACKUP_QUEUED, DEBUG_POLICY_SAVED, REPORT_RESOLVED, REPORT_DISMISSED,
}

data class AdminFeedback(
    val kind: AdminFeedbackKind,
    val roomMembershipsRemaining: Boolean = false,
    val announcementStatus: AdminAnnouncementStatus? = null,
    val removedPostId: String? = null,
    val nicknameRepairs: Long = 0,
    val restrictedUntil: Long? = null,
)

data class AdminState(
    val administratorId: String? = null,
    val checking: Boolean = false,
    val loading: Boolean = false,
    val mutating: Boolean = false,
    val failure: AdminFailureKind? = null,
    val section: AdminSection = AdminSection.OVERVIEW,
    val userSearch: String = "",
    val accountFilter: AdminAccountFilter = AdminAccountFilter.ALL,
    val oldestFirst: Boolean = false,
    val overview: AdminOverview? = null,
    val users: AdminPage<AdminUser>? = null,
    val registrations: AdminPage<AdminRegistration>? = null,
    val rooms: AdminPage<String>? = null,
    val roomDetail: AdminRoomDetail? = null,
    val roomCleanup: AdminRoomCleanup? = null,
    val invites: AdminPage<AdminInvite>? = null,
    val recalls: AdminPage<AdminRecall>? = null,
    val reports: AdminPage<AdminReport>? = null,
    val appeals: AdminPage<AdminAppeal>? = null,
    val pendingAppeals: Long? = null,
    val incidents: AdminPage<AdminIncident>? = null,
    val announcements: AdminPage<AdminAnnouncement>? = null,
    val moments: AdminPage<AdminMoment>? = null,
    val announcementPreview: AdminAnnouncementPreview? = null,
    val issuedInvite: AdminIssuedInvite? = null,
    val feedback: AdminFeedback? = null,
    val services: List<AdminService> = emptyList(),
    val probing: AdminService? = null,
    val serviceResults: Map<AdminService, AdminProbeResult> = emptyMap(),
    val approvalMode: AdminApprovalMode = AdminApprovalMode.SELF,
    val approverId: String? = null,
    val approvals: List<AdminApprovalRequest> = emptyList(),
    val waiting: AdminWaiting? = null,
    val debugPolicy: AdminDebugPolicy? = null,
    val pendingAppealRevision: Long? = null,
    val backupStatusDelayed: Boolean = false,
    val diagnostics: AdminDiagnostics? = null,
    // Compose may coalesce pause and resume. Never reuse a confirmation across those events.
    val confirmationRevision: Long = 0L,
) {
    val busy: Boolean get() = checking || loading || mutating || probing != null || waiting != null

    /** The pager and subsequent refreshes must agree even if the last row just disappeared. */
    val displayedPage: AdminPage<*>?
        get() = when (section) {
            AdminSection.OVERVIEW, AdminSection.SERVICES, AdminSection.APPROVALS, AdminSection.DEBUG_POLICY -> null
            AdminSection.USERS -> users
            AdminSection.REGISTRATIONS -> registrations
            AdminSection.ROOMS -> rooms
            AdminSection.INVITES -> invites
            AdminSection.REPORTS -> reports
            AdminSection.APPEALS -> appeals
            AdminSection.RECALLS -> recalls
            AdminSection.INCIDENTS -> incidents
            AdminSection.DIAGNOSTICS -> diagnostics?.page
            AdminSection.ANNOUNCEMENTS -> announcements
            AdminSection.MOMENTS -> moments
        }

    fun canResolveReport(report: AdminReport, decision: AdminReportStatus): Boolean =
        section == AdminSection.REPORTS && administratorId != null && !busy && failure == null &&
            decision != AdminReportStatus.OPEN && report.status == AdminReportStatus.OPEN &&
            AdminReportFilter.parse(userSearch).includes(report) &&
            reports?.items?.any { it === report } == true

    fun canDeleteMoment(post: AdminMoment): Boolean =
        section == AdminSection.MOMENTS && administratorId != null && !busy && failure == null &&
            moments?.items?.any { it === post } == true

    fun canDecide(request: AdminApprovalRequest, now: Long): Boolean =
        section == AdminSection.APPROVALS && !busy && administratorId == request.approverId &&
            administratorId != request.requesterId && request.expiresAt > now && approvals.any { it === request }

    fun canSendPasswordResetEmail(user: AdminUser): Boolean =
        section == AdminSection.USERS && !busy && accountFilter != AdminAccountFilter.LOGIN_REVIEW &&
            user.canReceivePasswordResetEmail(administratorId) && users?.items?.any { it === user } == true

    fun canChangeDebugPolicy(previous: AdminDebugPolicy): Boolean =
        administratorId != null && section == AdminSection.DEBUG_POLICY && !busy &&
            debugPolicy === previous && failure == null && approvalMode != AdminApprovalMode.UNAVAILABLE &&
            (approvalMode != AdminApprovalMode.DELEGATED || approverId != null && approverId != administratorId)

    fun canSetAdministrator(user: AdminUser, administrator: Boolean): Boolean =
        section == AdminSection.USERS && !busy && accountFilter != AdminAccountFilter.LOGIN_REVIEW &&
            approvalMode != AdminApprovalMode.UNAVAILABLE &&
            (approvalMode != AdminApprovalMode.DELEGATED || approverId != null && approverId != administratorId) &&
            user.canChangeRole(administratorId) && user.administrator != administrator &&
            users?.items?.any { it === user } == true

    fun canSetMemberFeatures(user: AdminUser): Boolean =
        section == AdminSection.USERS && !busy && accountFilter != AdminAccountFilter.LOGIN_REVIEW &&
            approvalMode != AdminApprovalMode.UNAVAILABLE &&
            (approvalMode != AdminApprovalMode.DELEGATED ||
                approverId != null && approverId != administratorId && approverId != user.userId) &&
            user.canChangeFeatures(administratorId) && users?.items?.any { it === user } == true

    fun canApplyRoomCleanup(preview: AdminRoomCleanup.Preview, input: String): Boolean =
        section == AdminSection.ROOMS && !busy && administratorId == preview.ownerId &&
            roomCleanup === preview && roomDetail?.roomId == preview.roomId &&
            rooms?.items?.contains(preview.roomId) == true && preview.accepts(input)
}
