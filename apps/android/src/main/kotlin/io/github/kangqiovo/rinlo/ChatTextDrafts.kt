package io.github.kangqiovo.rinlo

import androidx.compose.runtime.mutableStateMapOf
import io.github.kangqiovo.rinlo.ui.ChatReadingSession

/** Retained by the ViewModel only. No draft text enters Android saved state or a notification. */
internal class ChatTextDrafts {
    private data class Owner(val namespace: String, val userId: String)
    private class RoomDrafts {
        val reading = ChatReadingSession()
        val text = mutableStateMapOf<String, String>()
        val aiGenerated = mutableStateMapOf<String, Boolean>()
    }

    private val drafts = mutableMapOf<Owner, RoomDrafts>()

    @Synchronized
    fun forAccount(namespace: String, userId: String): MutableMap<String, String> =
        drafts.getOrPut(Owner(namespace, userId)) { RoomDrafts() }.text

    @Synchronized
    fun generatedForAccount(namespace: String, userId: String): MutableMap<String, Boolean> =
        drafts.getOrPut(Owner(namespace, userId)) { RoomDrafts() }.aiGenerated

    @Synchronized
    fun readingForAccount(namespace: String, userId: String): ChatReadingSession =
        drafts.getOrPut(Owner(namespace, userId)) { RoomDrafts() }.reading

    @Synchronized
    fun retain(accounts: List<SavedRinloAccount>) {
        drafts.entries.removeAll { (owner, rooms) ->
            val retired = accounts.none {
                !it.requiresSignIn && it.namespace == owner.namespace && it.userId == owner.userId
            }
            if (retired) {
                rooms.reading.clear()
                rooms.text.clear()
                rooms.aiGenerated.clear()
            }
            retired
        }
    }
}
