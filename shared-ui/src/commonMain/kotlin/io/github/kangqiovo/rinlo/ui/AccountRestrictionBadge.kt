package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.time.Clock
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

// A fresh live observation can also remove a stale badge from a cached post.
internal fun MomentsIdentity.currentRestriction(observed: RinloPresenceStatus?) =
    if (observed != null) observed.restriction else restriction

/** A profile can stay open past the end of a temporary ban or across an account switch. */
@OptIn(kotlin.time.ExperimentalTime::class)
@Composable
internal fun OwnAccountAppeal(owner: String, restriction: PublicAccountRestriction?) {
    if (owner.isBlank() || restriction == null || restriction.deactivated) return
    key(owner, restriction) {
        val until = restriction.until
        val eligible = until == null || produceState(until > Clock.System.now().toEpochMilliseconds()) {
            delay((until - Clock.System.now().toEpochMilliseconds()).coerceAtLeast(0))
            value = false
        }.value
        if (eligible) AccountAppealEntry("")
    }
}

@Composable
internal fun AccountRestrictionBadge(deactivated: Boolean) {
    val color = LocalRinloColors.current.error
    AppSurface(shape = RoundedCornerShape(6.dp), color = color.copy(alpha = .11f)) {
        AppText(
            stringResource(if (deactivated) Res.string.account_badge_deactivated else Res.string.account_badge_locked),
            style = RinloType.caption, color = color, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
internal fun AccountRestrictionNotice(restriction: PublicAccountRestriction) {
    val description = when {
        restriction.deactivated -> Res.string.account_deactivated_forever
        restriction.until != null -> Res.string.account_locked_until
        else -> Res.string.account_locked_indefinitely
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AccountRestrictionBadge(restriction.deactivated)
        restriction.since?.let {
            AppText(stringResource(Res.string.account_restricted_since, formatAdminTime(it)), style = RinloType.detail)
        }
        val until = restriction.until
        val status = if (!restriction.deactivated && until != null) {
            stringResource(description, formatAdminTime(until))
        } else stringResource(description)
        AppText(status, style = RinloType.detail)
    }
}
