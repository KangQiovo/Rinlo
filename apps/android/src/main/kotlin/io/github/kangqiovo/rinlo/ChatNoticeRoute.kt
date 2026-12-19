package io.github.kangqiovo.rinlo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.chat.DirectChatUiState
import io.github.kangqiovo.rinlo.chat.RoomDirectory
import io.github.kangqiovo.rinlo.ui.HomeNotificationDestination
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import kotlinx.coroutines.delay

/** A null route is pending or rejected. A route without a room opens the inbox. */
internal class ChatNoticeRoute(val roomId: String?)

/** Resolve against the exact snapshot rendered by MessengerHome, including on a cold launch. */
@Composable
internal fun rememberChatNoticeRoute(
    target: NoticeDestination,
    owner: String,
    chat: DirectChatUiState,
    preferences: RinloNoticePreferences,
    chatEnabled: Boolean,
    coldStart: Boolean,
    diagnostics: Boolean,
    closeDiagnostics: () -> Unit,
    discard: () -> Unit,
): ChatNoticeRoute? {
    if (target.tab != HomeNotificationDestination.MESSAGES || !target.accepts(owner) ||
        !chatEnabled || !target.allowsRoom(preferences)
    ) {
        LaunchedEffect(target, owner) { discard() }
        return null
    }
    val candidates = remember(target, owner, chat.rooms) {
        if (target.roomKey == null) emptyList()
        else chat.rooms.filter { noticeRoomKey(owner, it.id) == target.roomKey }
    }
    val room = remember(target, owner, candidates) { target.roomFor(owner, candidates) }
    if (room == null && candidates.isNotEmpty()) {
        // A known muted, archived or otherwise ineligible room is not a slow lookup.
        LaunchedEffect(target, owner) { discard() }
        return null
    }
    if (target.roomKey != null && room == null) {
        var expired by remember(target, owner) { mutableStateOf(false) }
        // DirectChatController allows eight seconds for the initial directory. A
        // partial projection can already contain a different joined conversation.
        // Never restart this timer for subsequent projections of the same tap.
        LaunchedEffect(target, owner) {
            delay(if (coldStart || chat.directory == RoomDirectory.READING) 8_000L else 3_000L)
            expired = true
        }
        if (!expired) return null
    }
    if (diagnostics) {
        // Diagnostics replaces HOME, so its notification consumer isn't mounted.
        LaunchedEffect(target, owner) { closeDiagnostics() }
        return null
    }
    return ChatNoticeRoute(room)
}
