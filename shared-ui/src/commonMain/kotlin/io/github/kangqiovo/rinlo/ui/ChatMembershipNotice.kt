package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.GroupMembershipChange
import io.github.kangqiovo.rinlo.chat.GroupMembershipNotice
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_NAME
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

/** A state event has no sender bubble, timestamp, reader badge or message gestures. */
@Composable
internal fun ChatSystemLine(label: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        AppText(
            label, style = RinloType.caption.copy(textAlign = TextAlign.Center),
            color = LocalRinloColors.current.muted,
        )
    }
}

@Composable
internal fun ChatMembershipNotice(change: GroupMembershipNotice, viewerId: String, rosterName: String? = null) {
    // The affected member can differ from the sender (a moderator removing another user).
    val me = if (viewerId.isNotBlank()) change.memberId == viewerId else change.own
    if (me) {
        ChatSystemLine(stringResource(when (change.kind) {
            GroupMembershipChange.JOINED -> Res.string.chat_membership_joined_self
            GroupMembershipChange.LEFT -> Res.string.chat_membership_left_self
            GroupMembershipChange.REMOVED -> Res.string.chat_membership_removed_self
        }))
        return
    }
    val name = change.displayName.visibleMembershipName(change.memberId)
        ?: rosterName.visibleMembershipName(change.memberId)
        ?: stringResource(Res.string.group_unknown_sender)
    ChatSystemLine(stringResource(when (change.kind) {
        GroupMembershipChange.JOINED -> Res.string.chat_membership_joined
        GroupMembershipChange.LEFT -> Res.string.chat_membership_left
        GroupMembershipChange.REMOVED -> Res.string.chat_membership_removed
    }, name))
}

// A departed member often has no profile. Do not expose a Matrix ID or its technical localpart.
private fun String?.visibleMembershipName(memberId: String): String? = this?.trim()?.takeIf { name ->
    name.length in 1..160 && name != memberId &&
        name.removePrefix("@") != memberId.removePrefix("@").substringBefore(':') &&
        !name.contains(RINLO_SERVER_NAME, ignoreCase = true) &&
        !(name.any { it in "@!#$" } && ':' in name) &&
        name.none { it.isISOControl() || it == '\u2028' || it == '\u2029' || it in '\u202a'..'\u202e' }
}
