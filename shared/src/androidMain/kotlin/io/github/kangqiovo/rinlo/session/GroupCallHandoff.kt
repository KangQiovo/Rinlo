package io.github.kangqiovo.rinlo.session

const val HandoffLifetimeMs = 22_000L

/** Only the current host may address a transfer. PREPARE and READY never change membership or grant access. */
fun GroupSignal.transferTo(successor: GroupSeat, challenge: String): GroupSignal? {
    if (kind != GroupSignalKind.STATE || !started || waiting != null ||
        successor !in seats.drop(1) || seats.size != participantCount || seats.size < 2) return null
    val grant = copy(kind = GroupSignalKind.HANDOFF, to = successor.tag, link = challenge)
    // An oversized private guest list must not be silently dropped, or sent to observers in parts.
    return GroupSignal.decode(grant.encode())?.takeIf { it == grant }
}

/**
 * Validate against the existing authenticated in-call session, never a cold invitation or probe.
 * A timed-out peer can rejoin via admission instead of reviving obsolete device authorizations.
 * No SDP, ICE, media key or microphone command is carried to the replacement host.
 */
fun GroupSignal.afterTransfer(
    previous: GroupSignal, sender: GroupSeat, me: GroupSeat, members: Set<String>,
    ageMs: Long, ready: String?,
): GroupSignal? {
    if (kind != GroupSignalKind.HANDOFF || previous.kind != GroupSignalKind.STATE ||
        ageMs !in 0..HandoffLifetimeMs || sender != previous.seats.firstOrNull() ||
        sender != seats.firstOrNull() || sender == me || sender.user !in members ||
        call != previous.call || epoch != previous.epoch || revision <= previous.revision ||
        !started || !previous.started || waiting != null || open != previous.open ||
        allowInvites != previous.allowInvites || seconds < previous.seconds ||
        seats.size != participantCount || me !in seats || me !in previous.seats ||
        link.isBlank() || link == epoch) return null
    val next = seats.drop(1).singleOrNull { it.tag == to } ?: return null
    if (next.user !in members || next == me && ready != link || me.user !in members) return null
    val remaining = listOf(next) + seats.drop(1).filter { it != next && it.user in members }
    val allowed = remaining.mapTo(linkedSetOf()) { it.user }
    return GroupSignal(
        GroupSignalKind.STATE, call, next.tag, seats = remaining, open = open, allowInvites = allowInvites,
        users = users.intersect(members) - sender.user - next.user, started = true, seconds = seconds,
        revision = revision, video = video, waiting = if (remaining.size == 1) GroupAloneSeconds else null,
        microphoneMuted = microphoneMuted.filterKeys { it in allowed }, epoch = link,
    )
}
