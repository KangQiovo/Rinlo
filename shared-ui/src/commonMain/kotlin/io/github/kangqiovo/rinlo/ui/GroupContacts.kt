package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom

/** One local contact per person. Existing groups can pin a selected DM until its proof is lost. */
internal fun List<DirectRoom>.groupContacts(
    ownId: String,
    existing: Set<String> = emptySet(),
    groupId: String? = null,
    preferred: Map<String, String> = emptyMap(),
): List<DirectRoom> {
    val domain = ownId.substringAfter(':', "")
    if (domain.isBlank()) return emptyList()
    // A duplicate room ID is ambiguous even when only one of the entries appears eligible.
    val unique = linkedMapOf<String, DirectRoom?>()
    for (room in this) unique[room.id] = if (room.id in unique) null else room
    val contacts = linkedMapOf<String, DirectRoom>()
    for (room in unique.values) {
        if (room == null || room.membership != DirectMembership.JOINED || room.isSelf || room.group != null ||
            room.id == groupId || room.id.isBlank()) continue
        val peer = room.peerId
        if (peer == ownId || peer in existing || !peer.startsWith('@') || peer.indexOf(':') <= 1 ||
            peer.substringAfter(':') != domain || peer.any { it.isWhitespace() || it.isISOControl() }) continue
        if (peer !in contacts || preferred[peer] == room.id) contacts[peer] = room
    }
    return contacts.values.toList()
}
