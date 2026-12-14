package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.contact_incoming_badge
import org.jetbrains.compose.resources.stringResource

@Composable
internal actual fun MessageRoomBadge(count: Int, modifier: Modifier) {
    Box(modifier) { NavigationCountBadge(count) }
}

@Composable
internal actual fun ContactRequestBadge(count: Int) {
    val label = stringResource(Res.string.contact_incoming_badge, count)
    Box(Modifier.semantics { contentDescription = label }) { NavigationCountBadge(count) }
}
