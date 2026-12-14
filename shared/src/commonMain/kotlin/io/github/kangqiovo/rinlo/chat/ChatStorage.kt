package io.github.kangqiovo.rinlo.chat

enum class ChatCacheRange(val days: Int) { MONTH(30), WEEK(7), ALL(0) }

/** An in-memory, single-use confirmation. It never exposes names, URLs or storage paths to the UI. */
class ChatStoragePreview internal constructor(
    val receivedBytes: Long,
    val queuedBytes: Long,
    val eligibleBytes: Long,
    val eligibleFiles: Int,
    val range: ChatCacheRange,
    internal val confirmation: Any,
    val accountDatabaseBytes: Long? = null,
) {
    override fun toString() = "ChatStoragePreview"
}

data class ChatStorageResult(val removedBytes: Long, val removedFiles: Int, val skippedFiles: Int)

enum class BackupCommand { STATUS, SAVE, RESTORE, DELETE }

enum class ChatBackupIssue { VERIFY_DEVICE, REFRESH_REQUIRED, CONFLICT }
class ChatBackupFailure(val issue: ChatBackupIssue) : Exception("Chat backup unavailable")

class BackupStatus internal constructor(
    internal val owner: String,
    internal val version: String,
    internal val etag: String,
    internal val revision: String,
    val automatic: Int,
    val manual: Int,
    val savedAt: Long?,
    val bytes: Long,
    val compatible: Boolean,
    val remaining: Int,
) {
    val available get() = version.isNotBlank()
    override fun toString() = "BackupStatus(redacted)"
}

class PreferenceBackup(
    val save: suspend () -> Unit,
    val read: suspend () -> Long?,
    val restore: suspend (Long) -> Unit,
)

/** Personal payload sizes, never a quota or whole-server disk sample. Missing data is not zero. */
data class CloudStorageUsage(
    val momentsBytes: Long?,
    val automaticBytes: Long?,
    val manualBytes: Long?,
) {
    val totalBytes: Long

    init {
        val measured = listOfNotNull(momentsBytes, automaticBytes, manualBytes)
        require(measured.isNotEmpty() && measured.all { it in 0..9_007_199_254_740_991L })
        totalBytes = measured.sum()
    }
}

class ChatStorageActions(
    val inspect: suspend (ChatCacheRange) -> ChatStoragePreview,
    val clear: suspend (ChatStoragePreview) -> ChatStorageResult,
    val cloud: (suspend (BackupCommand, BackupStatus?) -> BackupStatus)? = null,
    val preferences: PreferenceBackup? = null,
    val archive: ArchiveActions? = null,
    val usage: (suspend () -> CloudStorageUsage)? = null,
    val migration: LocalMigrationActions? = null,
)
