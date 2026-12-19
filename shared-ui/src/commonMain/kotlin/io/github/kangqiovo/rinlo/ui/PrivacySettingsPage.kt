package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PrivacySettingsPage(
    settings: RinloPrivacySettings,
    topPadding: Dp,
    ownId: String,
    rooms: List<DirectRoom>,
    styles: ConversationStyles?,
    discovery: (@Composable () -> Unit)? = null,
    onChange: (RinloPrivacySettings) -> Unit,
) {
    val edit = rememberSettingsEditor(settings, onChange)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (discovery != null) item("discovery") { discovery() }
        if (styles != null && ownId.isNotBlank()) item("favorites") {
            key(ownId, styles) { FavoriteContacts(ownId, rooms, styles) }
        }
        item("previews") {
            SettingsGroup(stringResource(Res.string.privacy_previews)) {
                if (LocalMemberFeatures.current.chat) AppSwitchItem(
                    stringResource(Res.string.privacy_hide_list),
                    stringResource(Res.string.privacy_hide_list_summary),
                    settings.hideListPreviews,
                ) { edit { copy(hideListPreviews = it) } }
                AppSwitchItem(
                    stringResource(Res.string.privacy_hide_notices),
                    stringResource(Res.string.privacy_hide_notices_summary),
                    settings.hideNoticePreviews,
                ) { edit { copy(hideNoticePreviews = it) } }
            }
        }
        item("screen") {
            SettingsGroup(stringResource(Res.string.privacy_screen)) {
                AppSwitchItem(
                    stringResource(Res.string.privacy_block_capture),
                    stringResource(Res.string.privacy_block_capture_summary),
                    settings.blockCapture,
                ) { edit { copy(blockCapture = it) } }
                AppSwitchItem(
                    stringResource(Res.string.privacy_hide_recents),
                    stringResource(if (settings.blockCapture) Res.string.privacy_recents_protected else Res.string.privacy_hide_recents_summary),
                    checked = settings.hideRecents || settings.blockCapture,
                    enabled = !settings.blockCapture,
                ) { edit { copy(hideRecents = it) } }
            }
        }
    }
}

@Composable
private fun FavoriteContacts(ownId: String, rooms: List<DirectRoom>, styles: ConversationStyles) {
    // A contact may have several direct rooms after a re-invitation. Count people, not rooms.
    val contacts = remember(ownId, rooms) {
        val occurrences = rooms.groupingBy(DirectRoom::id).eachCount()
        rooms.asSequence().filter {
            it.membership == DirectMembership.JOINED && it.group == null && !it.isSelf &&
                it.peerId.isNotBlank() && it.peerId != ownId && it.id.isNotBlank() && occurrences[it.id] == 1
        }.groupBy { it.peerId }
    }
    val favorites by remember(contacts, styles) {
        derivedStateOf { contacts.filterValues { chats -> chats.any { styles[it.id].favorite } }.keys }
    }
    val count = favorites.size
    var open by remember { mutableStateOf(false) }
    val title = stringResource(Res.string.room_favorite)
    SettingsGroup(stringResource(Res.string.tab_contacts)) {
        SettingsRow(title, SettingsIcon.MEMBERS, value = pluralStringResource(Res.plurals.privacy_favorites_count, count, count),
            onClick = { open = true })
    }
    val activeContacts by rememberUpdatedState(contacts)
    RinloDialog(
        show = open, onDismiss = { open = false }, title = title,
        summary = stringResource(Res.string.privacy_favorites_hint),
        placement = DialogPlacement.Bottom, translucentGlass = true, scrollContent = true,
    ) {
        var search by remember(open) { mutableStateOf("") }
        // Start with favorites, then keep the switches under the user's fingers while editing.
        val ordered = remember(open, contacts) {
            val (selected, rest) = contacts.values.partition { chats -> chats.any { styles[it.id].favorite } }
            (selected + rest).map { it.first() }
        }
        val query = search.trim()
        val shown = remember(ordered, query) {
            if (query.isEmpty()) ordered else ordered.filter {
                accountDisplayName(it.label, it.peerId).contains(query, ignoreCase = true) ||
                    accountDisplayName(null, it.peerId).contains(query, ignoreCase = true)
            }
        }
        if (ordered.isNotEmpty()) AppSearchField(
            search, { if (it.length <= 128) search = it }, stringResource(Res.string.privacy_favorites_search),
            Modifier.fillMaxWidth().testTag("rinlo-favorites-search"),
        )
        if (shown.isEmpty()) {
            AppText(stringResource(if (ordered.isEmpty()) Res.string.home_no_contacts else Res.string.home_no_matching_contacts),
                modifier = Modifier.padding(16.dp), style = RinloType.detail, color = LocalRinloColors.current.muted)
        } else key(query) {
            val peers = remember(shown) { shown.mapTo(linkedSetOf(), DirectRoom::peerId) }
            fun update(scope: Set<String>, checked: Boolean) {
                // Ignore queued taps if a search or live membership update changed the scope.
                if (!open || search.trim() != query || activeContacts != contacts) return
                val ids = buildSet {
                    for (peer in scope) for (chat in contacts[peer].orEmpty()) add(chat.id)
                }
                styles.setFavorites(ownId, ids, checked)
            }
            RecipientSelectionRow(peers, favorites, query.isNotEmpty(), true) { update(peers, it) }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 336.dp), state = rememberLazyListState()) {
                items(shown, key = { it.peerId }) { friend ->
                    val peer = friend.peerId
                    val name = accountDisplayName(friend.label, peer)
                    val detail = visibleAccountNumber(peer)?.let { stringResource(Res.string.moments_profile_account, it) }
                        ?: accountDisplayName(null, peer).takeUnless { it == name }.orEmpty()
                    AppSwitchItem(name, detail, checked = peer in favorites) { checked -> update(setOf(peer), checked) }
                }
            }
        }
        RinloDialogAction(stringResource(Res.string.dismiss), { open = false }, modifier = Modifier.fillMaxWidth())
    }
}
