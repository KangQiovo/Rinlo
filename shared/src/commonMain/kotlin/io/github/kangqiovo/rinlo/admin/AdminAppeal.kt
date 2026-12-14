package io.github.kangqiovo.rinlo.admin

enum class AppealStatus(val wire: String) {
    PENDING("pending"), ACCEPTED("accepted"), REJECTED("rejected");

    companion object {
        fun fromSearch(search: String) = if (search.isEmpty()) PENDING else entries.single { it.wire == search }
    }
}

/** Evidence is fetched separately and is never retained in this model or a saved UI state. */
class AdminAppeal(
    val id: String,
    val userId: String,
    val deactivated: Boolean,
    val text: String,
    val createdAt: Long,
    val status: AppealStatus,
    val reviewedAt: Long?,
    val reviewer: String?,
    val hasImage: Boolean,
) {
    init {
        require(id.length == 32 && id.all { it in 'a'..'f' || it in '0'..'9' })
        require(createdAt in 1L until 8_640_000_000_000_000L && text.isNotBlank())
        require(if (status == AppealStatus.PENDING) reviewedAt == null && reviewer == null
            else reviewedAt != null && reviewedAt in 1L until 8_640_000_000_000_000L && !reviewer.isNullOrBlank())
    }
}

class AppealQueue(val page: AdminPage<AdminAppeal>, val pendingCount: Long)

fun AdminState.hasCurrentAppeal(appeal: AdminAppeal): Boolean =
    section == AdminSection.APPEALS && administratorId != null && !busy && failure == null &&
        appeal.status == AppealStatus.fromSearch(userSearch) && appeals?.items?.any { it === appeal } == true

fun AdminState.canReviewAppeal(appeal: AdminAppeal, decision: AppealStatus): Boolean =
    hasCurrentAppeal(appeal) && administratorId != appeal.userId &&
        appeal.status == AppealStatus.PENDING && decision != AppealStatus.PENDING
