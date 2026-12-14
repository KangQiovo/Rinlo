package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.GroupMessageReader
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun GroupReadAvatars(readers: List<GroupMessageReader>, onOpen: () -> Unit) {
    if (readers.isEmpty()) return
    val count = groupReadCount(readers.size)
    val title = stringResource(Res.string.group_read_by)
    val visible = readers.take(4)
    Row(
        // Keep the single 16 dp avatar right-aligned inside a full touch target.
        // Expose one labelled button instead of separate avatar and count nodes.
        Modifier.clickable(onClickLabel = title, role = Role.Button, onClick = onOpen)
            .clearAndSetSemantics { contentDescription = count }
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
        // The message column already provides a 4 dp gap. Keep the rest
        // of the touch target below the readers, away from the bubble.
        verticalAlignment = Alignment.Top,
    ) {
        visible.forEach { reader ->
            GroupReaderAvatar(reader, small = true)
        }
        val overflow = readers.size - visible.size
        if (overflow > 0) {
            AppText(
                text = "+$overflow", style = RinloType.caption, color = LocalRinloColors.current.muted,
            )
        }
    }
}

@Composable
internal fun GroupReadDetails(readers: List<GroupMessageReader>, onDismiss: () -> Unit) {
    RinloDialog(
        placement = DialogPlacement.Bottom, scrollContent = true,
        show = true, onDismiss = onDismiss, title = stringResource(Res.string.group_read_by),
        summary = groupReadCount(readers.size)) {
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 300.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(readers, key = GroupMessageReader::userId) { reader ->
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    GroupReaderAvatar(reader, small = false)
                    AppText(accountDisplayName(reader.displayName, reader.userId), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        RinloDialogAction(stringResource(Res.string.dismiss), onDismiss, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun GroupReaderAvatar(reader: GroupMessageReader, small: Boolean) {
    Box(Modifier.clearAndSetSemantics { }) {
        IdentityAvatar(accountDisplayName(reader.displayName, reader.userId),
            size = if (small) 16.dp else 32.dp, location = reader.avatarUrl, lookupUserId = reader.userId)
    }
}

@Composable
private fun groupReadCount(count: Int) = pluralStringResource(Res.plurals.group_read_count, count, count)
