package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import io.github.kangqiovo.rinlo.chat.ChatHistoryRow

/**
 * Owned by one signed-in account. Only the active room survives Activity recreation.
 * No message bodies, Compose layout objects or room identifiers enter saved instance state.
 */
class ChatReadingSession {
    internal var selected: ReadingRoom? = null

    fun clear() {
        selected = null
    }
}

internal class ReadingRoom(val id: String, val archivedThrough: String?) {
    val reply = mutableStateOf<String?>(null)
    private class Anchor(val key: String, val offset: Int)
    private var anchors = emptyList<Anchor>()
    private var jump = 0L

    fun capture(list: LazyListState, latestJump: Long) {
        val visible = list.layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) return
        val first = list.firstVisibleItemIndex
        jump = latestJump
        // A reader pinned to the live edge should see subsequent arrivals.
        anchors = if (first == 0 && list.firstVisibleItemScrollOffset == 0) emptyList()
        else visible.mapNotNull { item ->
            val key = item.key as? String
            if (item.index >= first && key?.startsWith("message:") == true) Anchor(key, -item.offset)
            else null
        }
    }

    fun restore(list: LazyListState, rows: List<ChatHistoryRow>, latestJump: Long): Boolean {
        if (anchors.isEmpty() || latestJump > jump) return true
        if (rows.isEmpty()) return false
        for (anchor in anchors) {
            val index = rows.indexOfFirst { it.key == anchor.key }
            if (index >= 0) {
                list.requestScrollToItem(index, anchor.offset)
                break
            }
        }
        return true
    }
}
