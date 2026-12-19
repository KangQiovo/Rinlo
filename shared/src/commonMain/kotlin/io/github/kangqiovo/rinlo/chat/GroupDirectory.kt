package io.github.kangqiovo.rinlo.chat

/** Discovery never grants room access. Only the SDK can accept a real invitation. */
interface GroupDirectory {
    suspend fun info(roomId: String): GroupNumberInfo
    suspend fun review(roomId: String): GroupNumberInfo = info(roomId)
    suspend fun setBanner(roomId: String, banner: String?): GroupNumberInfo =
        throw GroupDirectoryException(GroupDirectoryError.FAILED)
    suspend fun setSearchable(roomId: String, searchable: Boolean): GroupNumberInfo
    suspend fun setDescription(roomId: String, description: String): GroupNumberInfo
    suspend fun lookup(number: String): GroupSearchResult
    suspend fun apply(number: String): GroupSearchResult
    suspend fun decide(roomId: String, id: String, approve: Boolean): GroupNumberInfo
    suspend fun inbox(): Set<String>

    /** Only the gateway can confirm delegated access to an inbox. */
    suspend fun inbox(adminRooms: Set<String>): Set<String> = inbox()

    suspend fun inboxSnapshot(adminRooms: Set<String>): GroupInboxSnapshot =
        GroupInboxSnapshot(inbox(adminRooms))
}

/** Opaque per-room versions. Older gateways only report the pending room set. */
class GroupInboxSnapshot(val rooms: Set<String>, val revisions: Map<String, String> = emptyMap())

enum class GroupDirectoryError { NOT_FOUND, LIMITED, FORBIDDEN, FAILED }

class GroupDirectoryException(val reason: GroupDirectoryError) : Exception(reason.name)

data class GroupNumberInfo(
    val number: String,
    val searchable: Boolean,
    val requests: List<GroupJoinRequest>,
    val description: String = "",
    val createdAt: Long = 0L,
    val banner: String? = null,
) {
    override fun toString() = "GroupNumberInfo(redacted)"
}

data class GroupJoinRequest(val id: String, val userId: String, val name: String) {
    override fun toString() = "GroupJoinRequest(redacted)"
}

enum class GroupSearchStatus { AVAILABLE, PENDING, INVITED, JOINED }

data class GroupSearchResult(
    val number: String,
    val name: String,
    val status: GroupSearchStatus,
    val roomId: String?,
    val description: String = "",
    val banner: String? = null,
) {
    override fun toString() = "GroupSearchResult($status)"
}
