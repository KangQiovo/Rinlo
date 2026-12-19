package io.github.kangqiovo.rinlo.chat

import kotlinx.coroutines.flow.StateFlow

/** This device's policy for downloaded ciphertext. ALL is deliberately not an option. */
enum class ArchiveWindow(val range: ChatCacheRange?) {
    OFF(null), WEEK(ChatCacheRange.WEEK), MONTH(ChatCacheRange.MONTH),
}

interface ArchiveActions {
    val window: StateFlow<ArchiveWindow?>
    val lastRun: StateFlow<ChatStorageResult?>
    suspend fun load()
    suspend fun select(window: ArchiveWindow)
    /** Milliseconds until another foreground check is useful. */
    suspend fun checkIfDue(): Long
}
