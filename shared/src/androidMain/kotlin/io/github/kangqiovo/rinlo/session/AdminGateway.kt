package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.MatrixServerException
import io.github.kangqiovo.rinlo.admin.AdminAccess
import io.github.kangqiovo.rinlo.admin.AdminAppeal
import io.github.kangqiovo.rinlo.admin.AppealStatus
import io.github.kangqiovo.rinlo.admin.AppealQueue
import io.github.kangqiovo.rinlo.admin.AdminDebugPolicy
import io.github.kangqiovo.rinlo.admin.AdminDiagnostic
import io.github.kangqiovo.rinlo.admin.AdminDiagnosticKind
import io.github.kangqiovo.rinlo.admin.AdminDiagnostics
import io.github.kangqiovo.rinlo.admin.validDebugNotice
import io.github.kangqiovo.rinlo.admin.AdminAccountFilter
import io.github.kangqiovo.rinlo.admin.AdminApprovalMode
import io.github.kangqiovo.rinlo.admin.AdminApprovalRequest
import io.github.kangqiovo.rinlo.admin.AdminSecurityAction
import io.github.kangqiovo.rinlo.admin.AdminWaiting
import io.github.kangqiovo.rinlo.admin.AdminLoginIssue
import io.github.kangqiovo.rinlo.admin.AdminLoginReview
import io.github.kangqiovo.rinlo.admin.AdminAnnouncement
import io.github.kangqiovo.rinlo.admin.AdminAnnouncementDraft
import io.github.kangqiovo.rinlo.admin.AdminAnnouncementPreview
import io.github.kangqiovo.rinlo.admin.AdminAnnouncementStatus
import io.github.kangqiovo.rinlo.admin.AdminBackupStatus
import io.github.kangqiovo.rinlo.admin.AdminBackupJob
import io.github.kangqiovo.rinlo.admin.AdminBackupState
import io.github.kangqiovo.rinlo.admin.AdminCleanupReason
import io.github.kangqiovo.rinlo.admin.AdminCleanupMessage
import io.github.kangqiovo.rinlo.admin.AdminCleanupScope
import io.github.kangqiovo.rinlo.admin.AdminStorageSample
import io.github.kangqiovo.rinlo.admin.AdminFailure
import io.github.kangqiovo.rinlo.admin.AdminFailureKind
import io.github.kangqiovo.rinlo.admin.AdminFeedback
import io.github.kangqiovo.rinlo.admin.AdminFeedbackKind
import io.github.kangqiovo.rinlo.admin.AdminIncident
import io.github.kangqiovo.rinlo.admin.AdminIncidentCoverage
import io.github.kangqiovo.rinlo.admin.AdminIncidentReason
import io.github.kangqiovo.rinlo.admin.AdminIncidentSource
import io.github.kangqiovo.rinlo.admin.AdminInvite
import io.github.kangqiovo.rinlo.admin.AdminIssuedInvite
import io.github.kangqiovo.rinlo.admin.AdminMoment
import io.github.kangqiovo.rinlo.admin.AdminMomentVisibility
import io.github.kangqiovo.rinlo.admin.AdminOverview
import io.github.kangqiovo.rinlo.admin.AdminPage
import io.github.kangqiovo.rinlo.admin.AdminProbeResult
import io.github.kangqiovo.rinlo.admin.AdminProbeStatus
import io.github.kangqiovo.rinlo.admin.AdminRecall
import io.github.kangqiovo.rinlo.admin.AdminReport
import io.github.kangqiovo.rinlo.admin.AdminReportReason
import io.github.kangqiovo.rinlo.admin.AdminReportStatus
import io.github.kangqiovo.rinlo.admin.AdminRegistration
import io.github.kangqiovo.rinlo.admin.AdminRoomCleanup
import io.github.kangqiovo.rinlo.admin.AdminRoomDetail
import io.github.kangqiovo.rinlo.admin.AdminServerClock
import io.github.kangqiovo.rinlo.admin.AdminService
import io.github.kangqiovo.rinlo.admin.AdminUser
import io.github.kangqiovo.rinlo.admin.MaxAdminDurationSeconds
import io.github.kangqiovo.rinlo.admin.MaxFeatureMinutes
import io.github.kangqiovo.rinlo.admin.validFeatureReason
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import io.github.kangqiovo.rinlo.admin.validAdminRestrictionReason
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.writeFully
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val AdminRoot = "/_rinlo/client/v1/admin/"
private const val ServiceCheckAction = "services/check"
private const val AdminRequestTimeoutMs = 20_000L
private const val AdminRoleAction = "users/administrator"
private const val DecideAction = "approvals/decide"
private const val StatusAction = "approvals/status"
private val approvalIdentifier = Regex("[0-9a-f]{32}")
private const val ResetMailAction = "users/password-reset-email"
private const val ReportDecisionAction = "message-reports/resolve"
private const val AdminResponseLimit = 1024 * 1024
private const val LargestJsonInteger = 9_007_199_254_740_991L
private val adminUser = Regex("@[^\\s:]+:[^\\s]+")
private val roomIdentifier = Regex("![!-~]{1,254}")
private val eventIdentifier = Regex("\\$[!-~]{1,254}")
private val inviteIdentifier = Regex("[a-f0-9]{32}")
private val announcementIdentifier = Regex("[1-9][0-9]{0,17}")
private val postIdentifier = Regex("[1-9][0-9]{0,17}")
private val inviteCode = Regex("[A-Za-z0-9_-]{32}")

/** Bound to the already-authenticated SDK owner. No general network requests are exposed. */
class RinloAdminApi internal constructor(
    private val ownerId: String,
    private val waiting: ((AdminWaiting?) -> Unit)?,
    private val withClient: suspend (suspend (MatrixClientServerApiBaseClient) -> JsonObject) -> JsonObject,
) {
    internal constructor(client: MatrixClientServerApiBaseClient, ownerId: String) :
        this(ownerId, null, { operation -> operation(client) })

    private val active = AtomicBoolean(true)

    internal fun finish() {
        active.set(false)
    }

    suspend fun administrator(): String = access().userId

    suspend fun access(): AdminAccess = exchange("session").let {
        check(it.boolean("authenticated") && it.boolean("administrator") && it.string("userId", 255) == ownerId)
        val approver = it.stringOrNull("approverId", 255)
        val mode = when (if ("approvalMode" in it) it.string("approvalMode", 16) else "self") {
            "self" -> AdminApprovalMode.SELF.also { check(approver == null || approver == ownerId) }
            "delegated" -> AdminApprovalMode.DELEGATED.also { checkApprover(approver) }
            "unavailable" -> AdminApprovalMode.UNAVAILABLE
            else -> error("Invalid admin authorization")
        }
        val pending = it.numberOrNull("pendingAppeals")
        AdminAccess(ownerId, mode, approver.takeIf { mode == AdminApprovalMode.DELEGATED },
            pending, it.appealRevision(pending))
    }

    private fun checkApprover(id: String?) {
        check(id != null && isLocalUser(id) && id != ownerId && !id.startsWith("@conduit:"))
    }

    suspend fun approvals(): List<AdminApprovalRequest> {
        val rows = exchange("approvals").getValue("items") as JsonArray
        val requests = rows.map { element ->
            val row = element.obj()
            val action = row.string("action", 64)
            check(row.keys == setOf("requestId", "requesterId", "action", "summary", "expiresAt"))
            AdminApprovalRequest(
                row.string("requestId", 32).also { check(it.matches(approvalIdentifier)) },
                ownerId, row.string("requesterId", 255).also(::checkApprover),
                AdminSecurityAction.entries.single { it.path == action },
                row.string("summary", 2048).also {
                    check(it.isNotBlank() && Character.codePointCount(it, 0, it.length) <= 1024)
                    check(it.none { c -> (c.isISOControl() && c != '\n') || c.category == CharCategory.FORMAT })
                },
                row.number("expiresAt", 1),
            )
        }
        check(requests.distinctBy { it.requestId }.size == requests.size)
        return requests
    }

    suspend fun decide(request: AdminApprovalRequest, approve: Boolean, password: CharArray): AdminFeedback {
        checkInput(request.approverId == ownerId)
        checkApprover(request.requesterId)
        checkInput(request.requestId.matches(approvalIdentifier) && request.expiresAt > System.currentTimeMillis())
        checkInput(if (approve) Character.codePointCount(password, 0, password.size) in 1..1024 else password.isEmpty())
        val receipt = exchange(DecideAction, payload = buildJsonObject {
            put("requestId", request.requestId)
            put("approve", approve)
            if (approve) put("password", password.concatToString())
        })
        check(receipt.string("state", 16) == if (approve) "approved" else "rejected")
        return AdminFeedback(if (approve) AdminFeedbackKind.APPROVED else AdminFeedbackKind.REJECTED)
    }

    suspend fun overview(): AdminOverview = exchange("overview").let {
        val pending = it.numberOrNull("pendingAppeals")
        val sampledAt = it.numberOrNull("serverTime") ?: System.currentTimeMillis()
        AdminOverview(
            healthy = it.boolean("healthy"), version = it.string("version", 255), roomCount = it.number("roomCount"),
            hostMemoryTotalBytes = it.numberOrNull("hostMemoryTotalBytes"),
            hostMemoryAvailableBytes = it.numberOrNull("hostMemoryAvailableBytes"),
            dataVolumeTotalBytes = it.numberOrNull("dataVolumeTotalBytes"),
            dataVolumeFreeBytes = it.numberOrNull("dataVolumeFreeBytes"),
            momentsMediaBytes = it.numberOrNull("momentsMediaBytes"),
            matrixWebPushEnabled = it.booleanOrNull("matrixWebPushEnabled"),
            backupJob = it.objectOrNull("backupJob")?.asBackupJob(),
            pendingAppeals = pending,
            pendingAppealRevision = it.appealRevision(pending),
            hostBackupStatus = it.objectOrNull("hostBackupStatus")?.asBackup(),
            nativePushLastVerifiedAt = it.numberOrNull("nativePushLastVerifiedAt")?.takeIf { time -> time in 1..sampledAt },
            matrixMediaBytes = it.numberOrNull("matrixMediaBytes"),
            matrixMediaSampledAt = it.numberOrNull("matrixMediaSampledAt"),
            matrixMediaFiles = it.numberOrNull("matrixMediaFiles"),
            matrixDatabaseBytes = it.numberOrNull("matrixDatabaseBytes"),
            matrixMediaOlderThan30DaysBytes = it.numberOrNull("matrixMediaOlderThan30DaysBytes"),
            testAccountCount = it.numberOrNull("testAccountCount"),
            dataVolumeUsedBytes = it.numberOrNull("dataVolumeUsedBytes"),
            dataVolumeSampledAt = it.numberOrNull("dataVolumeSampledAt"),
        )
    }

    suspend fun liveStorage(): AdminStorageSample = exchange("storage/live").let {
        AdminStorageSample(it.number("dataVolumeTotalBytes", 1), it.number("dataVolumeFreeBytes"),
            it.number("dataVolumeUsedBytes"), it.number("dataVolumeSampledAt", 1))
    }

    suspend fun services(): List<AdminService> {
        val rows = exchange("services").getValue("items") as JsonArray
        val services = rows.map { entry ->
            val row = entry.obj()
            AdminService(row.string("id", 32), row.string("name", 96))
        }
        check(services.isNotEmpty() && services.distinctBy(AdminService::id).size == services.size)
        return services
    }

    suspend fun probeService(service: AdminService): AdminProbeResult {
        val result = exchange(ServiceCheckAction, payload = buildJsonObject { put("id", service.id) })
        check(result.string("id", 32) == service.id && "latencyMs" in result)
        val status = when (result.string("status", 12)) {
            "ok" -> AdminProbeStatus.OK
            "error" -> AdminProbeStatus.ERROR
            "unavailable" -> AdminProbeStatus.UNAVAILABLE
            "disabled" -> AdminProbeStatus.DISABLED
            else -> error("Unknown service status")
        }
        return AdminProbeResult(status, result.number("checkedAtMs", 1), result.numberOrNull("latencyMs"),
            result.string("detail", 240, allowEmpty = true))
    }

    suspend fun users(page: Int, search: String, filter: AdminAccountFilter = AdminAccountFilter.ALL): AdminPage<AdminUser> {
        checkInput(search.length <= 255 && search.none(Char::isISOControl))
        val parameters = pageParameters(page) + ("search" to search)
        val response = exchange("users", when (filter) {
            AdminAccountFilter.ALL -> parameters
            AdminAccountFilter.TEST -> parameters + ("testOnly" to "1")
            AdminAccountFilter.LOGIN_REVIEW -> parameters + ("loginReview" to "1")
        })
        return parseAdminAccounts(response, page, search, filter, ownerId, ::isLocalUser)
    }

    suspend fun announcementRecipients(page: Int, search: String): AdminPage<AdminUser> {
        checkInput(search.length <= 255 && search.none(Char::isISOControl))
        val response = exchange("users", pageParameters(page) + mapOf("search" to search, "recipients" to "1"))
        check(response.boolean("recipients"))
        return parseAdminAccounts(response, page, search, AdminAccountFilter.ALL, ownerId, ::isLocalUser).also { result ->
            check(result.items.none { it.deactivated || it.userId.startsWith("@conduit:") })
            check(result.items.distinctBy { it.userId }.size == result.items.size)
        }
    }

    suspend fun registrations(page: Int, oldestFirst: Boolean): AdminPage<AdminRegistration> {
        val order = if (oldestFirst) "asc" else "desc"
        return exchange("new-users", pageParameters(page) + ("order" to order)).also {
            check(it.string("order", 4) == order)
        }.page(page) { value ->
            val row = value.obj()
            val id = row.string("userId", 255).also { check(isLocalUser(it)) }
            val account = row.string("account", 255).also { check(it == id.substringBefore(':').removePrefix("@")) }
            AdminRegistration(id, account, row.stringOrNull("nickname", 255), row.number("rank", 1), row.number("createdAt", 1))
        }
    }

    suspend fun rooms(page: Int, search: String = ""): AdminPage<String> =
        exchange("rooms", metadataParameters(page, search)).page(page) {
            it.text(255).also { room -> check(room.matches(roomIdentifier) && search in room) }
        }

    suspend fun room(roomId: String): AdminRoomDetail {
        checkInput(roomId.matches(roomIdentifier))
        return exchange("rooms/details", mapOf("roomId" to roomId)).let {
            check(it.string("roomId", 255) == roomId)
            AdminRoomDetail(roomId, it.stringOrNull("name", 255), it.numberOrNull("joinedCount"),
                it.stringOrNull("encryption", 255), it.stringOrNull("roomType", 255))
        }
    }

    suspend fun previewRoomCleanup(roomId: String, days: Int, scope: AdminCleanupScope): AdminRoomCleanup.Preview {
        checkInput(roomId.matches(roomIdentifier) && days in AdminRoomCleanup.windows(scope))
        val result = exchange("rooms/cleanup/preview", payload = buildJsonObject {
            put("roomId", roomId)
            put("days", days)
            put("includeMessages", true)
            if (scope == AdminCleanupScope.ALL) put("scope", scope.wireName)
        })
        check((result.stringOrNull("scope", 8) ?: "test") == scope.wireName)
        check(result.string("roomId", 255) == roomId && result.number("days") == days.toLong())
        val reason = result.string("reason", 32)
        val status = AdminCleanupReason.entries.single { it.wireName == reason }
        check(result.boolean("eligible") == (status == AdminCleanupReason.READY))
        val messages = if (status == AdminCleanupReason.READY) {
            (result.getValue("messages") as JsonArray).map { value ->
                val row = value.obj()
                check(row.keys == setOf("userId", "eventId", "roomId", "sentAtMs", "contentBytes", "encryption"))
                check(row.string("roomId", 255) == roomId && row.string("encryption", 64) == "m.megolm.v1.aes-sha2")
                AdminCleanupMessage(
                    row.string("userId", 255).also { check(isLocalUser(it)) },
                    row.string("eventId", 255).also { check(it.matches(eventIdentifier)) },
                    row.number("sentAtMs", 1), row.number("contentBytes", 1),
                )
            }
        } else {
            check("messages" !in result)
            emptyList()
        }
        return AdminRoomCleanup.Preview(
            ownerId, roomId, days, status, result.number("count"), result.number("contentBytes"), result.boolean("hasMore"),
            result.stringOrNull("confirmation", 6), result.numberOrNull("expiresAt"), result.stringOrNull("planId", 32),
            AdminServerClock(result.number("serverTime", 1)), scope, messages,
        )
    }

    suspend fun applyRoomCleanup(preview: AdminRoomCleanup.Preview, confirmation: String): AdminRoomCleanup.Receipt {
        checkInput(preview.ownerId == ownerId && preview.roomId.matches(roomIdentifier) && preview.accepts(confirmation))
        val result = exchange("rooms/cleanup/apply", payload = buildJsonObject {
            put("roomId", preview.roomId)
            put("planId", checkNotNull(preview.planId))
            put("confirmation", confirmation)
            if (preview.scope == AdminCleanupScope.ALL) put("scope", preview.scope.wireName)
        })
        check((result.stringOrNull("scope", 8) ?: "test") == preview.scope.wireName)
        check(result.string("roomId", 255) == preview.roomId && result.number("requested") == preview.count)
        check(result.boolean("hasMore") == preview.hasMore)
        return AdminRoomCleanup.Receipt(
            preview.roomId, preview.days, preview.count, result.number("confirmed"),
            result.number("unconfirmed"), preview.hasMore, preview.scope,
        )
    }

    suspend fun invites(page: Int): AdminPage<AdminInvite> = exchange("invites", pageParameters(page)).page(page) { it.obj().asInvite() }

    suspend fun recalls(page: Int, search: String = ""): AdminPage<AdminRecall> =
        exchange("message-recalls", metadataParameters(page, search)).page(page) {
            val row = it.obj()
            AdminRecall(row.string("userId", 255).also { id -> check(isLocalUser(id)) },
                row.string("roomId", 255).also { id -> check(id.matches(roomIdentifier)) },
                row.string("eventId", 255).also { id -> check(id.matches(eventIdentifier)) },
                row.number("sentAtMs", 1), row.number("requestedAtMs", 1)).also { record ->
                check(search in record.userId || search in record.roomId || search in record.eventId)
            }
        }

    suspend fun reports(
        page: Int, status: String = "open", roomId: String? = null, eventId: String? = null, beforeId: Long? = null,
    ): AdminPage<AdminReport> {
        checkInput(status == "all" || AdminReportStatus.entries.any { it.wire == status })
        checkInput(beforeId == null || (page > 1 && beforeId in 1..LargestJsonInteger))
        checkInput(roomId == null || roomId.matches(roomIdentifier))
        checkInput(eventId == null || (roomId != null && eventId.matches(eventIdentifier)))
        val parameters = pageParameters(page) + ("status" to status) +
            (if (roomId == null) emptyMap() else mapOf("roomId" to roomId)) +
            (if (eventId == null) emptyMap() else mapOf("eventId" to eventId))
        // Earlier gateways reject unknown query keys. Only retry that read, preserving all filters.
        val (response, boundary) = if (beforeId == null) exchange("message-reports", parameters) to null else try {
            exchange("message-reports", parameters + ("beforeId" to beforeId.toString())) to beforeId
        } catch (error: AdminFailure) {
            if (error.httpStatus != 400) throw error
            exchange("message-reports", parameters) to null
        }
        return response.page(page) {
            val row = it.obj()
            val current = AdminReportStatus.entries.single { entry -> entry.wire == row.string("status", 16) }
            check(status == "all" || current.wire == status)
            val by = row.stringOrNull("handledBy", 255)
            val at = row.numberOrNull("handledAtMs")
            if (current == AdminReportStatus.OPEN) check(by == null && at == null)
            else check(by != null && isLocalUser(by) && at != null && at > 0)
            AdminReport(
                row.number("id", 1), row.string("reporterId", 255).also { id -> check(isLocalUser(id)) },
                row.string("userId", 255).also { id -> check(isLocalUser(id)) },
                row.string("roomId", 255).also { id ->
                    check(id.matches(roomIdentifier) && (roomId == null || id == roomId))
                },
                row.string("eventId", 255).also { id ->
                    check(id.matches(eventIdentifier) && (eventId == null || id == eventId))
                },
                row.number("sentAtMs", 1), row.number("reportedAtMs", 1),
                AdminReportReason.entries.single { entry -> entry.wire == row.string("reason", 16) },
                current, by, at,
            )
        }.also { result ->
            check(boundary == null || result.items.all { it.id < boundary })
            check(result.items.zipWithNext().all { (a, b) -> a.id > b.id })
        }
    }

    suspend fun resolveReport(report: AdminReport, decision: AdminReportStatus): AdminFeedback {
        checkInput(report.status == AdminReportStatus.OPEN && report.id in 1..LargestJsonInteger &&
            decision != AdminReportStatus.OPEN)
        val receipt = exchange(ReportDecisionAction, payload = buildJsonObject {
            put("id", report.id)
            put("status", decision.wire)
        })
        check(receipt.keys == setOf("id", "status") && receipt.number("id", 1) == report.id &&
            receipt.string("status", 16) == decision.wire)
        return AdminFeedback(if (decision == AdminReportStatus.RESOLVED) AdminFeedbackKind.REPORT_RESOLVED
            else AdminFeedbackKind.REPORT_DISMISSED)
    }

    suspend fun appeals(page: Int, status: AppealStatus): AppealQueue {
        val response = exchange("account-appeals", pageParameters(page) + ("status" to status.wire))
        val pending = response.number("pendingCount")
        val result = response.page(page) { entry ->
            val row = entry.obj()
            check(row.string("status", 16) == status.wire && "jpeg" !in row)
            val text = row.string("text", 1600)
            check(text.codePointCount(0, text.length) <= 800)
            AdminAppeal(
                row.string("id", 32), row.string("userId", 255).also { check(isLocalUser(it)) },
                when (row.string("kind", 16)) {
                    "locked" -> false
                    "deactivated" -> true
                    else -> error("Unknown appeal category")
                },
                text, row.number("createdAt", 1), status, row.numberOrNull("reviewedAt"),
                row.stringOrNull("reviewer", 255)?.also { check(isLocalUser(it)) }, row.boolean("hasImage"),
            )
        }
        val total = checkNotNull(result.total)
        check(result.items.size <= total && (status != AppealStatus.PENDING || pending == total))
        check(result.items.distinctBy(AdminAppeal::id).size == result.items.size)
        return AppealQueue(result, pending)
    }

    suspend fun appealEvidence(appeal: AdminAppeal): ByteArray {
        checkInput(appeal.hasImage && isLocalUser(appeal.userId))
        val result = exchange("account-appeals/evidence", mapOf("id" to appeal.id))
        check(result.keys == setOf("id", "jpeg") && result.string("id", 32) == appeal.id)
        val bytes = java.util.Base64.getDecoder().decode(result.string("jpeg", 349_528))
        if (bytes.size !in 4..(256 * 1024) || bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte() ||
            bytes[2] != 0xff.toByte() || bytes[bytes.size - 2] != 0xff.toByte() || bytes.last() != 0xd9.toByte()) {
            bytes.fill(0)
            error("Invalid evidence image")
        }
        return bytes
    }

    suspend fun resolveAppeal(appeal: AdminAppeal, decision: AppealStatus): AdminFeedback {
        checkTarget(appeal.userId)
        checkInput(appeal.status == AppealStatus.PENDING && decision != AppealStatus.PENDING)
        val receipt = exchange("account-appeals/resolve", payload = buildJsonObject {
            put("id", appeal.id)
            put("status", decision.wire)
        })
        check(receipt.keys == setOf("id", "status") && receipt.string("id", 32) == appeal.id &&
            receipt.string("status", 16) == decision.wire)
        return AdminFeedback(if (decision == AppealStatus.ACCEPTED) AdminFeedbackKind.APPEAL_ACCEPTED
            else AdminFeedbackKind.APPEAL_REJECTED)
    }

    suspend fun diagnostics(page: Int, filter: String = ""): AdminDiagnostics {
        val kind = AdminDiagnosticKind.entries.singleOrNull { it.wire == filter }
        checkInput(filter.isEmpty() || kind != null)
        val parameters = pageParameters(page) + if (kind == null) emptyMap() else mapOf("kind" to kind.wire)
        val response = exchange("diagnostics", parameters)
        val stats = response.getValue("stats").obj()
        val size = response.number("pageSize", 1).also { check(it <= 50) }
        val rows = response.page(page) { element ->
            val row = element.obj()
            val type = row.string("kind", 16)
            AdminDiagnostic(
                id = row.string("id", 19),
                userId = row.string("userId", 255).also { check(isLocalUser(it)) },
                createdAt = row.number("createdAt", 1),
                kind = AdminDiagnosticKind.entries.single { it.wire == type },
                region = row.stringOrNull("region", 128),
                carrier = row.stringOrNull("operator", 256),
                vpn = row.booleanOrNull("vpn"),
                correction = row.stringOrNull("correction", 128),
                message = row.stringOrNull("message", 1000),
            )
        }
        val report = AdminDiagnostics(rows, stats.number("correct"), stats.number("incorrect"), stats.number("feedback"))
        val total = report.count(kind)
        val start = (page - 1L) * size
        check(rows.total == total && rows.hasNext == (start + size < total))
        check(rows.items.size.toLong() == (total - start).coerceIn(0L, size))
        check(rows.items.distinctBy(AdminDiagnostic::id).size == rows.items.size)
        check(kind == null || rows.items.all { it.kind == kind })
        return report
    }

    suspend fun incidents(page: Int): AdminPage<AdminIncident> {
        val response = exchange("incidents", pageParameters(page))
        val coverage = when {
            "incidentVersion" !in response -> AdminIncidentCoverage.LEGACY
            response.number("incidentVersion") != 2L -> error("Unsupported incident version")
            response.booleanOrNull("gatewayUnavailable") == true -> AdminIncidentCoverage.GATEWAY_UNAVAILABLE
            else -> AdminIncidentCoverage.ALL
        }
        val result = response.page(page) {
            val row = it.obj()
            val name = row.string("source", 32)
            val source = AdminIncidentSource.entries.single { it.wireName == name || it.wireName == name.substringBefore('-') }
            val reason = if (source.wireName == name) null else {
                check(coverage != AdminIncidentCoverage.LEGACY)
                AdminIncidentReason.entries.single { it.wireName == name.substringAfter('-') }
            }
            if (coverage == AdminIncidentCoverage.GATEWAY_UNAVAILABLE) {
                check(source != AdminIncidentSource.FCM && source != AdminIncidentSource.MEMBER_LOGIN)
            }
            AdminIncident(row.number("id", 1), row.number("occurredAt", 1), source, row.numberOrNull("status"), reason)
        }
        check(result.items.distinctBy(AdminIncident::id).size == result.items.size)
        return result.copy(incidentCoverage = coverage)
    }

    suspend fun announcements(page: Int): AdminPage<AdminAnnouncement> {
        val response = exchange("announcements", pageParameters(page))
        val clock = AdminServerClock(response.number("serverTime", 1))
        return response.page(page) { it.obj().asAnnouncement(stored = true) }.copy(serverClock = clock)
    }

    suspend fun moments(page: Int): AdminPage<AdminMoment> = exchange("moments", pageParameters(page)).page(page) {
        val row = it.obj()
        AdminMoment(
            postId = row.string("postId", 18).also { id -> check(id.matches(postIdentifier)) },
            authorId = row.string("authorId", 255).also { id -> check(isLocalUser(id)) },
            createdAt = row.number("createdAt", 1),
            visibility = when (row.string("visibility", 8)) {
                "all" -> AdminMomentVisibility.ALL
                "contacts" -> AdminMomentVisibility.CONTACTS
                "selected" -> AdminMomentVisibility.SELECTED
                else -> error("Invalid audience")
            },
        )
    }

    suspend fun deleteMoment(postId: String, confirmation: String): AdminFeedback {
        checkInput(postId.matches(postIdentifier) && confirmation == postId)
        val result = exchange("moments/delete", payload = buildJsonObject {
            put("postId", postId)
            put("confirmation", confirmation)
        })
        check(result.string("postId", 18) == postId && result.boolean("deleted") && result.number("deletedAt", 1) > 0)
        return AdminFeedback(AdminFeedbackKind.MOMENT_DELETED, removedPostId = postId)
    }

    suspend fun lock(userId: String, locked: Boolean, reason: String = "", durationSeconds: Int? = null): AdminFeedback {
        checkTarget(userId)
        checkInput(validAdminRestrictionReason(reason) && (locked || reason.isEmpty()))
        checkInput(durationSeconds == null || (locked && durationSeconds in 1..MaxAdminDurationSeconds))
        val result = exchange("users/lock", payload = buildJsonObject {
            put("userId", userId)
            put("locked", locked)
            durationSeconds?.let { put("durationSeconds", it) }
            if (reason.isNotBlank()) put("reason", reason.trim())
        })
        check(result.string("userId", 255) == userId && result.boolean("locked") == locked)
        val until = durationSeconds?.let { seconds ->
            val expires = result.number("restrictedUntil", 1)
            check(expires - result.number("restrictedAt", 1) == seconds * 1000L)
            expires
        }
        return AdminFeedback(if (locked) AdminFeedbackKind.LOCKED else AdminFeedbackKind.UNLOCKED,
            restrictedUntil = until)
    }

    suspend fun resetNickname(user: AdminUser): AdminFeedback {
        checkTarget(user.userId)
        val replacement = user.nicknameResetTarget(ownerId) ?: throw AdminFailure(AdminFailureKind.INVALID)
        val result = exchange("users/reset-nickname", payload = buildJsonObject {
            put("userId", user.userId)
            put("confirmation", user.userId)
            put("nickname", checkNotNull(user.nickname))
        })
        check(result.string("userId", 255) == user.userId && result.string("nickname", 12) == replacement)
        return AdminFeedback(if (result.boolean("profilePending")) AdminFeedbackKind.NICKNAME_RESET_PENDING
            else AdminFeedbackKind.NICKNAME_RESET)
    }

    suspend fun sendPasswordResetEmail(user: AdminUser): AdminFeedback {
        checkTarget(user.userId)
        checkInput(user.canReceivePasswordResetEmail(ownerId))
        val receipt = exchange(ResetMailAction, payload = buildJsonObject { put("userId", user.userId) })
        if (receipt.size != 2 || receipt["userId"] != JsonPrimitive(user.userId) || receipt["sent"] != JsonPrimitive(true)) {
            throw AdminFailure(AdminFailureKind.RESET_EMAIL_UNCONFIRMED)
        }
        return AdminFeedback(AdminFeedbackKind.PASSWORD_RESET_EMAIL_SENT)
    }

    private fun JsonObject.asDebugPolicy(): AdminDebugPolicy {
        check(keys == setOf("disabled", "message", "revision"))
        return AdminDebugPolicy(boolean("disabled"), string("message", 1000, allowEmpty = true), number("revision"))
    }

    suspend fun startBackup(password: CharArray, mode: AdminApprovalMode, local: Boolean): AdminBackupJob {
        val response = exchange(AdminSecurityAction.BACKUP.path, payload = backupRequestBody(password, mode, local))
        val job = response.asBackupJob()
        check(job.state == AdminBackupState.QUEUED && job.reason == null && job.completedAt == null &&
            (job.requestedAt ?: 0L) > 0L)
        check("mode" !in response || job.local == local)
        return job.copy(local = local)
    }

    suspend fun debugPolicy(): AdminDebugPolicy = exchange(AdminSecurityAction.DEBUG_POLICY.path).asDebugPolicy()

    suspend fun setDebugPolicy(
        previous: AdminDebugPolicy, disabled: Boolean, message: String, password: CharArray, mode: AdminApprovalMode,
    ): AdminDebugPolicy {
        checkInput(validDebugNotice(message) && message == message.trim() && (disabled || message.isEmpty()))
        checkInput(previous.disabled != disabled || previous.message != message)
        checkInput(when (mode) {
            AdminApprovalMode.SELF -> Character.codePointCount(password, 0, password.size) in 1..1024
            AdminApprovalMode.DELEGATED -> password.isEmpty()
            AdminApprovalMode.UNAVAILABLE -> false
        })
        val result = exchange(AdminSecurityAction.DEBUG_POLICY.path, payload = buildJsonObject {
            put("revision", previous.revision)
            put("disabled", disabled)
            put("message", message)
            if (mode == AdminApprovalMode.SELF) put("password", password.concatToString())
        }).asDebugPolicy()
        check(result.revision == previous.revision + 1 && result.disabled == disabled && result.message == message)
        return result
    }

    suspend fun memberFeatures(user: AdminUser): MemberFeatures {
        checkTarget(user.userId)
        checkInput(user.canChangeFeatures(ownerId))
        val result = exchange(AdminSecurityAction.FEATURES.path, mapOf("userId" to user.userId))
        return parseMemberFeatures(result.toString(), user.userId)
    }

    suspend fun setMemberFeatures(
        user: AdminUser, features: MemberFeatures, password: CharArray, mode: AdminApprovalMode,
    ): AdminFeedback {
        checkTarget(user.userId)
        checkInput(user.canChangeFeatures(ownerId) && user.userId == features.userId)
        checkInput(when (mode) {
            AdminApprovalMode.SELF -> Character.codePointCount(password, 0, password.size) in 1..1024
            AdminApprovalMode.DELEGATED -> password.isEmpty()
            AdminApprovalMode.UNAVAILABLE -> false
        })
        val flags = mapOf("chat" to features.chat, "moments" to features.moments,
            "publish" to features.publish, "calls" to features.calls)
        checkInput(features.revision in 0 until 9_007_199_254_740_991L &&
            features.restrictions.keys == flags.filterValues { !it }.keys)
        val now = System.currentTimeMillis()
        val result = exchange(AdminSecurityAction.FEATURES.path, payload = buildJsonObject {
            put("userId", user.userId)
            put("revision", features.revision)
            flags.forEach { (key, enabled) -> put(key, enabled) }
            put("restrictions", buildJsonObject {
                features.restrictions.forEach { (key, rule) ->
                    val until = rule.until
                    checkInput(validFeatureReason(rule.reason) &&
                        (until == null || until in (now + 1)..(now + MaxFeatureMinutes * 60_000L)))
                    put(key, buildJsonObject {
                        put("reason", rule.reason)
                        put("until", JsonPrimitive(until))
                    })
                }
            })
            if (mode == AdminApprovalMode.SELF) put("password", password.concatToString())
        })
        val applied = parseMemberFeatures(result.toString(), user.userId)
        check(applied == features.copy(revision = features.revision + 1))
        return AdminFeedback(AdminFeedbackKind.FEATURES_SAVED)
    }

    suspend fun setAdministrator(
        user: AdminUser, administrator: Boolean, password: CharArray,
        mode: AdminApprovalMode = AdminApprovalMode.SELF,
    ): AdminFeedback {
        checkTarget(user.userId)
        checkInput(user.canChangeRole(ownerId) && user.administrator != administrator)
        checkInput(when (mode) {
            AdminApprovalMode.SELF -> Character.codePointCount(password, 0, password.size) in 1..1024
            AdminApprovalMode.DELEGATED -> password.isEmpty()
            AdminApprovalMode.UNAVAILABLE -> false
        })
        val result = exchange(AdminRoleAction, payload = buildJsonObject {
            put("userId", user.userId)
            put("administrator", administrator)
            if (mode == AdminApprovalMode.SELF) put("password", password.concatToString())
        })
        check(result.string("userId", 255) == user.userId && result.boolean("administrator") == administrator)
        return AdminFeedback(if (administrator) AdminFeedbackKind.ADMIN_GRANTED else AdminFeedbackKind.ADMIN_REVOKED,
            nicknameRepairs = result.number("nicknameRepairs"))
    }

    suspend fun deactivate(userId: String, confirmation: String, reason: String = ""): AdminFeedback {
        checkTarget(userId)
        checkInput(confirmation == userId && validAdminRestrictionReason(reason))
        val result = exchange("users/deactivate", payload = buildJsonObject {
            put("userId", userId)
            put("confirmation", confirmation)
            if (reason.isNotBlank()) put("reason", reason.trim())
        })
        check(result.string("userId", 255) == userId && result.boolean("deactivated"))
        return AdminFeedback(AdminFeedbackKind.DEACTIVATED, roomMembershipsRemaining = result.boolean("roomMembershipsRemaining"))
    }

    suspend fun markTest(userId: String, test: Boolean): AdminFeedback {
        checkTarget(userId)
        val result = exchange("new-users/test", payload = buildJsonObject {
            put("userId", userId)
            put("test", test)
        })
        check(result.string("userId", 255) == userId && result.boolean("test") == test)
        return AdminFeedback(if (test) AdminFeedbackKind.TEST_MARKED else AdminFeedbackKind.TEST_UNMARKED)
    }

    suspend fun createInvite(hours: Int): AdminIssuedInvite {
        checkInput(hours in 1..168)
        val result = exchange("invites", payload = buildJsonObject { put("hours", hours) })
        val code = result.string("code", 32).also { check(it.matches(inviteCode)) }
        val invite = result.asInvite()
        check(invite.expiresAt - invite.createdAt == hours * 3_600_000L &&
            invite.usedAt == null && invite.revokedAt == null && invite.reservedAt == null)
        return AdminIssuedInvite(invite, code)
    }

    suspend fun revokeInvite(id: String): AdminFeedback {
        checkInput(id.matches(inviteIdentifier))
        val result = exchange("invites/revoke", payload = buildJsonObject { put("id", id) })
        check(result.string("id", 32) == id && result.boolean("revoked"))
        return AdminFeedback(AdminFeedbackKind.INVITE_REVOKED)
    }

    suspend fun previewAnnouncement(draft: AdminAnnouncementDraft): AdminAnnouncementPreview {
        validateDraft(draft)
        val result = exchange("announcements/preview", payload = buildJsonObject { putDraft(draft) })
        val preview = result.asDraft(::isLocalUser)
        check(preview == draft.expectedReceipt())
        return AdminAnnouncementPreview(preview, result.announcementStatus(), result.number("serverTime", 1))
    }

    suspend fun saveAnnouncement(
        draft: AdminAnnouncementDraft, id: String?, revision: Long?, previousText: String? = null,
    ): AdminFeedback {
        validateDraft(draft)
        checkInput((id == null) == (revision == null))
        val payload = buildJsonObject {
            putDraft(draft)
            if (id != null && revision != null) {
                putAnnouncementReference(id, revision)
                if (!draft.newYear2027 && !draft.isBanner) put("newYear2027", false)
                // Legacy gateways reject the new key. Only an explicit reset of a custom label needs it.
                else if (draft.newYear2027 && previousText != null && previousText != DefaultFireworkText &&
                    draft.fireworkText == DefaultFireworkText
                ) put("newYearText", DefaultFireworkText)
                if (!draft.isBanner && draft.notifyAt == null) put("notifyAt", JsonNull)
            }
        }
        val operation = if (id == null) "announcements/create" else "announcements/update"
        val saved = exchange(operation, payload = payload).asAnnouncement()
        check(saved.updatedBy == ownerId && saved.draft == draft.expectedReceipt())
        check(if (id == null) saved.revision == 1L else saved.id == id && saved.revision == checkNotNull(revision) + 1)
        return AdminFeedback(AdminFeedbackKind.ANNOUNCEMENT_SAVED, announcementStatus = saved.status)
    }

    suspend fun withdrawAnnouncement(id: String, revision: Long): AdminFeedback {
        val result = exchange("announcements/delete", payload = buildJsonObject { putAnnouncementReference(id, revision) })
        check(result.string("id", 18) == id && result.number("revision", 1) == revision + 1 && result.boolean("deleted"))
        return AdminFeedback(AdminFeedbackKind.ANNOUNCEMENT_WITHDRAWN)
    }

    private fun isLocalUser(userId: String) = userId.matches(adminUser) && userId.encodeToByteArray().size <= 255 &&
        userId.substringAfter(':') == ownerId.substringAfter(':')

    private fun validateDraft(draft: AdminAnnouncementDraft) = checkInput(
        draft.issue() == null && draft.endAt <= LargestJsonInteger && draft.recipients.orEmpty().all(::isLocalUser),
    )

    private fun checkTarget(userId: String) = checkInput(isLocalUser(userId) && userId != ownerId)

    private fun JsonObject.asAnnouncement(stored: Boolean = false) = AdminAnnouncement(
        string("id", 18).also { check(it.matches(announcementIdentifier)) }, number("revision", 1), asDraft(::isLocalUser, stored),
        announcementStatus(), string("updatedBy", 255).also { check(isLocalUser(it)) }, number("updatedAt", 1),
    )

    private suspend fun exchange(action: String, query: Map<String, String> = emptyMap(), payload: JsonObject? = null): JsonObject {
        val first = once(action, query, payload)
        if ("approvalRequired" !in first) return first
        checkNotNull(payload)
        check(query.isEmpty() && "password" !in payload && "approvalId" !in payload &&
            AdminSecurityAction.entries.any { it.path == action })
        val notify = checkNotNull(waiting)
        val ticket = first.string("requestId", 32).also { check(it.matches(approvalIdentifier)) }
        val progress = AdminWaiting(first.string("approverId", 255).also(::checkApprover), first.number("expiresAt", 1))
        val status = buildJsonObject { put("requestId", ticket) }
        val began = TimeSource.Monotonic.markNow()
        notify(progress)
        try {
            // Every network request obtains a fresh SDK owner check. No lock is held while waiting.
            // A role change can finish just before expiry. Allow time to fetch its receipt.
            val pollSeconds = if (action == AdminRoleAction) 195 else 180
            while (began.elapsedNow().inWholeSeconds < pollSeconds) {
                delay(3_000)
                val decision = once(StatusAction, emptyMap(), status).string("state", 16)
                when (decision) {
                    "pending" -> continue
                    "rejected" -> throw AdminFailure(AdminFailureKind.APPROVAL_REJECTED)
                    "expired" -> break
                    "approved" -> {
                        currentCoroutineContext().ensureActive()
                        // Only a matching approved operation can collect its receipt, once.
                        return once(action, query, JsonObject(payload + ("approvalId" to JsonPrimitive(ticket))))
                    }
                    else -> error("Unknown approval status")
                }
            }
            throw AdminFailure(AdminFailureKind.APPROVAL_EXPIRED)
        } finally {
            notify(null)
        }
    }

    private suspend fun once(action: String, query: Map<String, String>, payload: JsonObject?): JsonObject =
        withClient { client ->
            currentCoroutineContext().ensureActive()
            if (!active.get()) throw AdminFailure(AdminFailureKind.UNAUTHENTICATED)
            // All writes are single-use, including the initial request and final approved payload.
            val secret = payload?.toString()?.encodeToByteArray(throwOnInvalidSequence = true)
            try {
                request(client, action, query, payload, secret)
            } catch (failure: MatrixServerException) {
                if (action.validatesPassword() && failure.statusCode.value == 400 &&
                    failure.loginErrorCode == "M_RINLO_CURRENT_PASSWORD_INVALID"
                ) throw AdminFailure(AdminFailureKind.PASSWORD_REJECTED)
                throw AdminFailure(adminStatusFailure(failure.statusCode.value, action), failure.statusCode.value)
            } finally {
                secret?.fill(0)
            }
        }

    private fun String.validatesPassword() = this == AdminRoleAction || this == DecideAction || this == AdminSecurityAction.FEATURES.path ||
        this == AdminSecurityAction.DEBUG_POLICY.path || this == AdminSecurityAction.BACKUP.path

    private suspend fun request(
        client: MatrixClientServerApiBaseClient, action: String, query: Map<String, String>,
        payload: JsonObject?, secret: ByteArray?,
    ): JsonObject {
        val probeStarted = if (action == ServiceCheckAction) TimeSource.Monotonic.markNow() else null
        return client.baseClient.prepareRequest(AdminRoot + action) {
            method = if (payload == null) HttpMethod.Get else HttpMethod.Post
            attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
            retry { maxRetries = 0 }
            timeout { requestTimeoutMillis = if (action == "storage/live") 4_500L else AdminRequestTimeoutMs }
            query.forEach { (key, value) -> parameter(key, value) }
            // Older panels ignore the capability header and serve their original incident page.
            if (action == "incidents" && payload == null) header("X-Rinlo-Incident-Version", "2")
            if (action == "announcements" || action.startsWith("announcements/")) {
                header("X-Rinlo-Announcement-Banners", "1")
            }
            accept(ContentType.Application.Json)
            if (secret != null) {
                setBody(object : OutgoingContent.WriteChannelContent() {
                    private val sent = AtomicBoolean()
                    override val contentType = ContentType.Application.Json
                    override val contentLength = secret.size.toLong()
                    override suspend fun writeTo(channel: ByteWriteChannel) {
                        check(sent.compareAndSet(false, true))
                        channel.writeFully(secret)
                    }
                })
            }
        }.execute { response ->
            val headersAfterMs = probeStarted?.elapsedNow()?.inWholeMilliseconds ?: 0L
            if (action.validatesPassword() && response.status.value == 400) {
                val bytes = response.bodyAsChannel().readRemaining(4097L).readByteArray()
                try {
                    if (bytes.size in 1..4096 &&
                        parseTrustedGatewayObject(bytes.decodeToString())["code"] == JsonPrimitive("current_password_invalid")
                    ) throw AdminFailure(AdminFailureKind.PASSWORD_REJECTED)
                } finally {
                    bytes.fill(0)
                }
            }
            val pending = response.status.value == 202
            if (pending) {
                check(payload != null && "approvalId" !in payload && "password" !in payload &&
                    AdminSecurityAction.entries.any { it.path == action })
            } else if (response.status.value != 200) {
                throw AdminFailure(adminStatusFailure(response.status.value, action), response.status.value)
            }
            // 202 is a pending approval, never a successful write. Both allowed
            // responses must be JSON; requireGatewayJson would reject the 202 here.
            check(response.contentType()?.withoutParameters() == ContentType.Application.Json)
            val limit = when (action) {
                "announcements", "announcements/preview", "announcements/create", "announcements/update" ->
                    AnnouncementResponseLimit
                else -> AdminResponseLimit
            }
            val bytes = response.bodyAsChannel().readRemaining(limit + 1L).readByteArray()
            try {
                check(bytes.size in 1..limit)
                val text = bytes.decodeToString(throwOnInvalidSequence = true)
                val result = if (pending || action.validatesPassword() || action == StatusAction ||
                    action == ResetMailAction || action == ReportDecisionAction || action == "account-appeals/resolve" ||
                    action == "session" || action == ServiceCheckAction) {
                    parseTrustedGatewayObject(text)
                } else Json.parseToJsonElement(text).obj()
                if (pending) check(result.boolean("approvalRequired"))
                else check("approvalRequired" !in result)
                if (probeStarted != null) {
                    result.requireFreshAdminProbe(response.headers, headersAfterMs, probeStarted.elapsedNow().inWholeMilliseconds)
                }
                result
            } finally {
                bytes.fill(0)
            }
        }
    }
}

/** Date is sampled at response headers. Count the remaining transfer, never the phone's wall clock. */
internal fun JsonObject.requireFreshAdminProbe(headers: Headers, headersAfterMs: Long, elapsedMs: Long) {
    check(elapsedMs in 0L until AdminRequestTimeoutMs && headersAfterMs in 0L..elapsedMs)
    headers.getAll(HttpHeaders.Age)?.let { check(it.singleOrNull() == "0") }
    val dates = headers.getAll(HttpHeaders.Date)
    val sampledAt = if (dates == null) {
        // Only an independent server timestamp can replace a missing Date. checkedAtMs alone proves no age.
        number("serverTime", 1)
    } else {
        val date = dates.single()
        check(date.length <= 64)
        ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME.withResolverStyle(ResolverStyle.STRICT))
            .toInstant().toEpochMilli()
    }
    check(sampledAt in 1L until 8_640_000_000_000_000L)
    val serverNow = sampledAt + (elapsedMs - headersAfterMs)
    val checkedAt = number("checkedAtMs", 1)
    check(checkedAt in (serverNow - AdminRequestTimeoutMs)..(serverNow + 5_000L))
}

internal fun adminStatusFailure(status: Int, action: String = ""): AdminFailureKind = when (status) {
    422 -> if (action == ResetMailAction) AdminFailureKind.NO_VERIFIED_EMAIL else AdminFailureKind.UNAVAILABLE
    in 500..599 -> if (action == ResetMailAction) AdminFailureKind.RESET_EMAIL_UNCONFIRMED else AdminFailureKind.UNAVAILABLE
    400, 413, 415 -> AdminFailureKind.INVALID
    401 -> AdminFailureKind.UNAUTHENTICATED
    403 -> AdminFailureKind.FORBIDDEN
    404 -> AdminFailureKind.NOT_FOUND
    409 -> AdminFailureKind.CONFLICT
    429 -> AdminFailureKind.RATE_LIMITED
    else -> AdminFailureKind.UNAVAILABLE
}

private fun metadataParameters(page: Int, search: String): Map<String, String> {
    checkInput(search.length <= 255 && search.none(Char::isISOControl) && search.trim() == search)
    return if (search.isEmpty()) pageParameters(page) else pageParameters(page) + ("search" to search)
}

private fun pageParameters(page: Int): Map<String, String> {
    checkInput(page in 1..100_000_000)
    return mapOf("page" to page.toString())
}

private fun JsonObject.asInvite(): AdminInvite = AdminInvite(
    string("id", 32).also { check(it.matches(inviteIdentifier)) }, number("createdAt", 1), number("expiresAt", 1),
    numberOrNull("usedAt"), numberOrNull("revokedAt"), numberOrNull("reservedAt"),
).also { check(it.expiresAt > it.createdAt) }

internal fun backupRequestBody(password: CharArray, mode: AdminApprovalMode, local: Boolean): JsonObject {
    checkInput(when (mode) {
        AdminApprovalMode.SELF -> Character.codePointCount(password, 0, password.size) in 1..1024
        AdminApprovalMode.DELEGATED -> password.isEmpty()
        AdminApprovalMode.UNAVAILABLE -> false
    })
    return buildJsonObject {
        put("confirm", true)
        if (local) put("local", true)
        if (mode == AdminApprovalMode.SELF) put("password", password.concatToString())
    }
}

private fun JsonObject.asBackupJob(): AdminBackupJob {
    check(keys - "mode" == setOf("state", "requestedAt", "completedAt", "reason"))
    val phase = AdminBackupState.valueOf(string("state", 16).uppercase())
    val start = numberOrNull("requestedAt")
    val end = numberOrNull("completedAt")
    val reason = stringOrNull("reason", 40)
    check(start == null || start > 0)
    check(end == null || start != null && end >= start)
    if (phase == AdminBackupState.SUCCEEDED) check(end != null && reason == null)
    return AdminBackupJob(phase, start, end, reason, local = this["mode"] == JsonPrimitive("local"))
}

private fun JsonObject.asBackup(): AdminBackupStatus {
    val capture = checkNotNull(objectOrNull("capture"))
    val captured = capture.number("completedAt", 1)
    val verified = capture.number("verifiedAt", captured)
    val restored = objectOrNull("restore")?.let { restore ->
        check(restore.string("status", 8) == "verified")
        restore.number("completedAt", verified)
    }
    return AdminBackupStatus(captured, verified, restored)
}

// Older web editors accepted C1 controls. Only recover stored titles and Markdown.
// Preview and save receipts must still match the submitted draft exactly.
private fun String.legacyAnnouncementText(title: Boolean): String {
    if (none { it in '\u0080'..'\u009f' }) return this
    if (!title) check(encodeToByteArray(throwOnInvalidSequence = true).size <= MaxAnnouncementBytes)
    val clean = buildString(length) {
        for (char in this@legacyAnnouncementText) append(when {
            char == '\u0085' && !title -> '\n'
            char in '\u0080'..'\u009f' -> ' '
            else -> char
        })
    }
    return if (title) clean.trim() else clean.ifBlank { "\ufffd" }
}

private fun JsonObject.asDraft(local: (String) -> Boolean, stored: Boolean = false): AdminAnnouncementDraft {
    val display = announcementDisplay()
    // Only a complete legacy record with neither field can omit its audience.
    val targets = if (display.mode != "banner" && "audience" !in this && "recipients" !in this) null else {
        val ids = (getValue("recipients") as JsonArray).map { it.text(255).also { id -> check(local(id)) } }
        when (string("audience", 8)) {
            "all" -> { check(ids.isEmpty()); null }
            "selected" -> ids.toSet().also { check(it.isNotEmpty() && it.size == ids.size) }
            else -> error("Unexpected announcement audience")
        }
    }
    val html = stringOrNull("html", MaxAnnouncementBytes)
    val title = string("title", 240, allowEmpty = true)
    val text = html ?: string("markdown", MaxAnnouncementBytes)
    val action = if (display.mode == "banner") {
        check("pageSeconds" !in this && "pageOpacity" !in this && "newYearSeconds" !in this && "newYearText" !in this)
        string("bannerAction", 8).also { check(("bannerUrl" in this) == (it == "url")) }
    } else {
        check("bannerAction" !in this && "bannerSubtitle" !in this && "bannerUrl" !in this)
        "none"
    }
    return AdminAnnouncementDraft(
        if (stored) title.legacyAnnouncementText(title = true) else title,
        if (stored && html == null) text.legacyAnnouncementText(title = false) else text,
        number("startAt"), number("endAt", 1), numberOrNull("closeAfter"),
        isHtml = html != null, newYear2027 = booleanOrNull("newYear2027") ?: false,
        notifyAt = numberOrNull("notifyAt"), recipients = targets,
        newYearSeconds = numberOrNull("newYearSeconds")?.takeIf { it in 1L..300L }?.toInt() ?: 20,
        newYearText = stringOrNull("newYearText", 48)?.fireworkCaption() ?: DefaultFireworkText,
        displayMode = display.mode, pageSeconds = display.seconds, pageOpacity = display.opacity,
        bannerSubtitle = if ("bannerSubtitle" in this) string("bannerSubtitle", 200, allowEmpty = true) else "",
        bannerAction = action,
        bannerUrl = stringOrNull("bannerUrl", 2048).orEmpty(),
    ).also { check(it.issue() == null && (it.hasArticle || it.markdown == it.title)) }
}

private val AdminAnnouncementDraft.fireworkText: String
    get() = if (newYear2027) newYearText.fireworkCaption() else DefaultFireworkText

// The server resets controls that no longer apply when an effect or full-page display is disabled.
private fun AdminAnnouncementDraft.expectedReceipt() = copy(
    title = normalizedTitle, markdown = if (hasArticle) markdown else normalizedTitle,
    bannerSubtitle = bannerSubtitle.trim { it.isWhitespace() || it == '\uFEFF' },
    newYearText = fireworkText, newYearSeconds = if (newYear2027) newYearSeconds else 20,
    pageSeconds = if (displayMode == "page") pageSeconds else 15,
    pageOpacity = if (displayMode == "page") pageOpacity else 100,
)

private val AdminAnnouncementDraft.normalizedTitle: String
    get() = if (isBanner) title.trim { it.isWhitespace() || it == '\uFEFF' } else title.trim()

private fun JsonObject.announcementStatus(): AdminAnnouncementStatus = when (string("state", 9)) {
    "scheduled" -> AdminAnnouncementStatus.SCHEDULED
    "active" -> AdminAnnouncementStatus.ACTIVE
    "expired" -> AdminAnnouncementStatus.EXPIRED
    else -> error("Unexpected announcement status")
}

private fun JsonObjectBuilder.putDraft(draft: AdminAnnouncementDraft) {
    put("displayMode", draft.displayMode)
    if (draft.displayMode == "page") {
        put("pageSeconds", draft.pageSeconds)
        put("pageOpacity", draft.pageOpacity)
    } else if (draft.isBanner) {
        put("bannerSubtitle", draft.bannerSubtitle)
        put("bannerAction", draft.bannerAction)
        if (draft.bannerAction == "url") put("bannerUrl", draft.bannerUrl)
    }
    put("audience", if (draft.recipients == null) "all" else "selected")
    put("recipients", JsonArray(draft.recipients.orEmpty().sorted().map { JsonPrimitive(it) }))
    put("title", draft.title)
    put(if (draft.isHtml) "html" else "markdown", if (draft.hasArticle) draft.markdown else draft.normalizedTitle)
    if (draft.newYear2027) {
        put("newYear2027", true)
        put("newYearSeconds", draft.newYearSeconds)
        if (draft.fireworkText != DefaultFireworkText) put("newYearText", draft.fireworkText)
    }
    draft.notifyAt?.let { put("notifyAt", it) }
    put("startAt", draft.startAt)
    put("endAt", draft.endAt)
    draft.closeAfter?.let { put("closeAfter", it) }
}

private fun JsonObjectBuilder.putAnnouncementReference(id: String, revision: Long) {
    checkInput(id.matches(announcementIdentifier) && revision in 1..1_000_000_000_000_000L)
    put("id", id)
    put("revision", revision)
}

internal fun parseAdminAccounts(
    response: JsonObject,
    page: Int,
    search: String,
    filter: AdminAccountFilter,
    ownerId: String,
    local: (String) -> Boolean,
): AdminPage<AdminUser> {
    val reviewing = filter == AdminAccountFilter.LOGIN_REVIEW
    val tests = filter == AdminAccountFilter.TEST
    check((response.booleanOrNull("loginReview") == true) == reviewing)
    check((response.booleanOrNull("testOnly") == true) == tests)
    if (!reviewing) check(listOf("needsIdentityReview", "scannedTotal", "administratorReview").none(response::containsKey))
    val legacy = Regex("[A-Za-z0-9._=/+-]{1,255}")
    val uid = Regex("[0-9]{8}")
    val result = response.page(page) { value ->
        val row = value.obj()
        val test = row.booleanOrNull("testAccount")
        check(!tests || test == true)
        val id = row.string("userId", 255).also { check(local(it)) }
        val administrator = row.boolean("administrator")
        val deactivated = row.booleanOrNull("deactivated") == true
        val locked = row.booleanOrNull("locked")
        val allowed = row.booleanOrNull("deactivationAllowed") == true
        check(!allowed || (!administrator && !deactivated && locked != null && id != ownerId))
        val issue = if (reviewing) {
            check(!row.boolean("deactivated") && !row.boolean("deactivationAllowed"))
            check("locked" in row && "testAccount" in row && (locked == null) == administrator)
            val name = id.substringBefore(':').removePrefix("@")
            check(name != "conduit" && !uid.matches(name) && name.none(Char::isISOControl))
            check(id != ownerId || administrator)
            // Match the inventory's login namespace, without accepting a service account or UID as a legacy user.
            when (row.string("loginIssue", 32)) {
                "unbound" -> AdminLoginIssue.UNBOUND.also { check(legacy.matches(name)) }
                "unrecognized" -> AdminLoginIssue.UNRECOGNIZED.also { check(!legacy.matches(name)) }
                else -> error("Unknown login review status")
            }
        } else {
            check("loginIssue" !in row)
            null
        }
        val resetAllowed = row.booleanOrNull("nicknameResetAllowed") == true
        val roleAllowed = row.booleanOrNull("administratorChangeAllowed") == true
        val featuresAllowed = row.booleanOrNull("featureChangeAllowed") == true
        val nickname = row.stringOrNull("nickname", 80)?.takeUnless(String::isBlank)
        AdminUser(id, locked, administrator, deactivated, allowed, test, issue, nickname, resetAllowed, roleAllowed, featuresAllowed).also {
            if (resetAllowed) check(!row.boolean("deactivated") && it.nicknameResetTarget(ownerId) != null)
            if (roleAllowed) check(!row.boolean("deactivated") && it.canChangeRole(ownerId))
            if (featuresAllowed) check(!reviewing && it.canChangeFeatures(ownerId))
        }
    }
    if (!reviewing) return result
    val report = AdminLoginReview(response.number("scannedTotal", 1), response.number("needsIdentityReview"),
        response.number("administratorReview"))
    val size = response.number("pageSize", 1).also { check(it <= 50) }
    val total = response.number("total")
    val start = (page - 1L) * size
    check(!response.boolean("accountDeactivationEnabled"))
    check(total <= report.needsReview && (search.isNotBlank() || total == report.needsReview))
    check(result.items.size.toLong() == (total - start).coerceIn(0L, size) && result.hasNext == (start + size < total))
    check(result.items.map { it.userId }.distinct().size == result.items.size)
    val admins = result.items.count { it.administrator }
    val members = report.needsReview - report.administrators
    check(admins <= report.administrators && result.items.size - admins <= members)
    check(members < report.scanned) // An authenticated inventory must include at least one administrator.
    return result.copy(loginReview = report)
}

private inline fun <T> JsonObject.page(expected: Int, map: (JsonElement) -> T): AdminPage<T> {
    check(number("page", 1) == expected.toLong())
    val items = getValue("items") as? JsonArray ?: error("Expected admin page items")
    val total = numberOrNull("total")
    val hasNext = boolean("hasNext")
    check(items.size <= 50 && (!hasNext || items.isNotEmpty()))
    return AdminPage(items.map(map), expected, hasNext, total)
}

private fun checkInput(valid: Boolean) {
    if (!valid) throw AdminFailure(AdminFailureKind.INVALID)
}

private fun JsonElement.obj(): JsonObject = this as? JsonObject ?: error("Expected admin JSON object")

private fun JsonElement.text(maximum: Int, allowEmpty: Boolean = false): String =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.length <= maximum && (allowEmpty || it.isNotEmpty()) }
        ?: error("Invalid admin text")

private fun JsonObject.nonNull(key: String) = get(key)?.takeUnless { it is JsonNull }
private fun JsonObject.objectOrNull(key: String) = nonNull(key)?.obj()
private fun JsonObject.string(key: String, maximum: Int, allowEmpty: Boolean = false) = getValue(key).text(maximum, allowEmpty)
private fun JsonObject.stringOrNull(key: String, maximum: Int) = nonNull(key)?.text(maximum, allowEmpty = true)
private fun JsonObject.numberOrNull(key: String): Long? = nonNull(key)?.let {
    (it as? JsonPrimitive)?.takeUnless { field -> field.isString }?.content?.toLongOrNull()
        ?.takeIf { value -> value in 0..LargestJsonInteger } ?: error("Invalid admin number")
}
private fun JsonObject.number(key: String, minimum: Long = 0): Long = checkNotNull(numberOrNull(key)).also { check(it >= minimum) }

/** Older servers publish only a count. A revision is the highest positive sequence still
 * pending, so resolving the newest item may lower it. Both fields belong to the same reply. */
private fun JsonObject.appealRevision(count: Long?): Long? {
    if ("pendingAppealRevision" !in this) return null
    val revision = number("pendingAppealRevision")
    check(count != null && if (count == 0L) revision == 0L else revision >= count)
    return revision
}

private fun JsonObject.booleanOrNull(key: String): Boolean? = nonNull(key)?.let {
    when ((it as? JsonPrimitive)?.takeUnless { field -> field.isString }?.content) {
        "true" -> true
        "false" -> false
        else -> error("Invalid admin boolean")
    }
}
private fun JsonObject.boolean(key: String): Boolean = checkNotNull(booleanOrNull(key))
