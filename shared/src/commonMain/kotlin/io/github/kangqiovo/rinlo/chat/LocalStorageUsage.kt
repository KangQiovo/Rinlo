package io.github.kangqiovo.rinlo.chat

/** A whole-volume snapshot. Android dataBytes includes cacheBytes, so never add cacheBytes again. */
class LocalStorageUsage(
    val total: Long,
    val available: Long,
    private val ownCode: Long,
    private val ownData: Long,
    profileCode: Long,
    profileData: Long,
    private val ownCache: Long? = null,
) {
    val rinlo: Long
    val otherApps: Long
    val systemAndFiles: Long

    init {
        require(total > 0 && available in 0..total)
        val used = total - available
        // Counters can come from different moments, particularly during an install.
        // Reject contradictory samples instead of assigning negative bytes to another category.
        require(profileCode in 0..used && profileData in 0..(used - profileCode))
        val profile = profileCode + profileData
        require(ownCode in 0..profile && ownData in 0..(profile - ownCode))
        rinlo = ownCode + ownData
        otherApps = profile - rinlo
        systemAndFiles = used - profile
    }

    /** Use only the visible account's existing preview. No cross-account file listing or new cleanup ticket. */
    fun rinloUsage(preview: ChatStoragePreview?, downloads: RinloDownloadUsage?): RinloStorageUsage {
        // Update staging and installer handoff live inside cacheDir. Agent and encrypted
        // account files live in noBackupFilesDir, outside that cache but inside dataBytes.
        // A transfer, cleanup, or system scan may have changed these counters between reads.
        // Leave unconfirmed portions in their parent, never inflate the total or invent a zero.
        val cache = ownCache?.takeIf { it in 0..ownData }
        val updates = downloads?.updates?.takeIf { cache != null && it in 0..cache }
        var remaining = ownData - (cache ?: 0L)
        fun attribute(bytes: Long?): Long? {
            if (bytes == null || bytes !in 0..remaining) return null
            remaining -= bytes
            return bytes
        }
        val agent = attribute(downloads?.agent)
        val chats = attribute(preview?.accountDatabaseBytes?.let { database ->
            if (database in 0..remaining && preview.queuedBytes in 0..(remaining - database))
                database + preview.queuedBytes else null
        })
        val attachments = attribute(preview?.receivedBytes)
        return RinloStorageUsage(ownCode, agent, chats, attachments, updates, cache?.minus(updates ?: 0L), remaining)
    }
}

data class RinloDownloadUsage(val agent: Long?, val updates: Long?)

/** Disjoint portions of [LocalStorageUsage.rinlo]. A null size means not measured. */
data class RinloStorageUsage(
    val installation: Long,
    val agent: Long?,
    val chats: Long?,
    val attachments: Long?,
    val updates: Long?,
    val temporary: Long?,
    val other: Long,
)
