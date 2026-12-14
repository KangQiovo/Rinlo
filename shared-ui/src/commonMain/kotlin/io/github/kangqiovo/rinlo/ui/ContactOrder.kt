package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.chat.DirectRoom

enum class ContactOrder { RECENT, OLDEST, NAME_ASC, NAME_DESC }

internal expect fun contactCollator(): Comparator<String>

internal fun List<DirectRoom>.inContactOrder(
    order: ContactOrder, ownLabel: String, styles: ConversationStyles?,
): List<DirectRoom> {
    if (size < 2) return this
    val byName = order == ContactOrder.NAME_ASC || order == ContactOrder.NAME_DESC
    if (byName) {
        val titles = associate { room ->
            val alias = if (room.group == null) room.localFriendAlias(styles)
                else styles?.get(room.id)?.groupAlias.orEmpty()
            room.id to alias.ifBlank { room.contactDisplayName(ownLabel) }
        }
        val collator = contactCollator()
        val names = compareBy<DirectRoom, String>(collator) { titles.getValue(it.id) }
        return sortedWith((if (order == ContactOrder.NAME_DESC) names.reversed() else names).thenBy { it.id })
    }
    // A room without any activity should sort last in either direction.
    val chronology = compareBy<DirectRoom> { it.lastActivityAt ?: it.preview?.timestamp }
    return sortedWith(compareBy<DirectRoom> { it.lastActivityAt == null && it.preview == null }
        // Preserve the SDK order for equal/absent timestamps, including partially loaded directories.
        .then(if (order == ContactOrder.RECENT) chronology.reversed() else chronology))
}
