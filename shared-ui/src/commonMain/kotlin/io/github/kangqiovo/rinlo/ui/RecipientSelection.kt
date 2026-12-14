package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

/** One immutable update for the visible eligible identities. A filter must never clear other choices. */
internal fun Set<String>.withRecipientScope(scope: Set<String>, add: Boolean): Set<String> =
    if (add) this + scope else this - scope

@Composable
internal fun RecipientSelectionRow(
    scope: Set<String>,
    chosen: Set<String>,
    filtered: Boolean,
    enabled: Boolean,
    change: (Boolean) -> Unit,
) {
    if (scope.isEmpty()) return
    val count = remember(scope, chosen) { scope.count(chosen::contains) }
    val all = count == scope.size
    val title = when {
        filtered && all -> Res.string.recipient_select_clear_matches
        filtered -> Res.string.recipient_select_matches
        all -> Res.string.recipient_select_none
        else -> Res.string.recipient_select_all
    }
    AppListItem(
        title = stringResource(title),
        summary = stringResource(Res.string.recipient_select_count, count, scope.size),
        modifier = Modifier.semantics { selected = all },
        trailing = { MomentsChoiceIndicator(all, multiple = true) },
        onClick = if (enabled) ({ change(!all) }) else null,
        compact = true,
    )
}
