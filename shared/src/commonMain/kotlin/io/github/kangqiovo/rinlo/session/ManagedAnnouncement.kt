package io.github.kangqiovo.rinlo.session

data class ManagedAnnouncement(
    val id: String,
    val revision: Long,
    val title: String,
    val markdown: String,
    val startAt: Long,
    val endAt: Long,
    val closeAfter: Long?,
)

data class ManagedAnnouncementPage(
    val items: List<ManagedAnnouncement>,
    val nextCursor: String?,
    val serverTime: Long,
    val nextStartAt: Long? = null,
)
