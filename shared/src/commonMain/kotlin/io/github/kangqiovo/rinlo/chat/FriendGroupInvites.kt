package io.github.kangqiovo.rinlo.chat

/** An optimization only. The receiver must verify both rooms in the live SDK before joining. */
internal fun List<DirectRoom>.friendGroupInvites(): Map<String, String> {
    if (none { it.membership == DirectMembership.INVITED && it.group?.inviterId != null }) return emptyMap()
    val friends = asSequence().filter {
        it.membership == DirectMembership.JOINED && it.group == null && !it.isSelf && it.peerId.isNotBlank()
    }.map { it.peerId }.toHashSet()
    return buildMap {
        for (room in this@friendGroupInvites) {
            val sender = room.group?.inviterId ?: continue
            if (room.membership == DirectMembership.INVITED && sender in friends) put(room.id, sender)
        }
    }
}
