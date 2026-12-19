package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The profile entry point is bound to the active account and its current role. */
class ProfileCardSharing(
    val ownerId: String,
    val administrator: Boolean,
    val isCurrent: () -> Boolean,
    val send: suspend (DirectRoom, DirectContactCard) -> Boolean,
)

/** The directory belongs to this picker. Only the stable identity goes back to the host for authorization. */
data class ChatContactCards(
    val isAdmin: Boolean,
    val load: suspend () -> List<ChatCardCandidate>,
    val send: suspend (roomId: String, userId: String) -> Boolean,
)

data class ChatCardCandidate(
    val card: DirectContactCard,
    val contact: Boolean,
    val test: Boolean = false,
    val banned: Boolean = false,
) {
    override fun toString() = "ChatCardCandidate(redacted)"
}

private enum class CardSection(val label: StringResource) {
    CONTACTS(Res.string.tab_contacts),
    OTHER(Res.string.chat_card_other),
    TEST(Res.string.admin_account_tests),
    BANNED(Res.string.chat_card_banned),
}

private val ChatCardCandidate.section get() = when {
    contact -> CardSection.CONTACTS
    banned -> CardSection.BANNED
    test -> CardSection.TEST
    else -> CardSection.OTHER
}

private val DirectContactCard.label get() = accountDisplayName(nickname, userId)

@Composable
internal fun DirectContactCard.previewLabel() = stringResource(Res.string.chat_card_preview, label)

/** Do not expose directory labels, private aliases or account status in a shared message. */
@Composable
internal fun ContactCardBubble(
    card: DirectContactCard,
    onOpen: ((String) -> Unit)?,
    onActions: (() -> Unit)? = null,
    own: Boolean = false,
    query: String? = null,
) {
    val gestures = if (onOpen == null && onActions == null) Modifier else Modifier.combinedClickable(
        role = Role.Button, onClickLabel = stringResource(Res.string.moments_profile),
        onClick = { onOpen?.invoke(card.userId) },
        onLongClickLabel = stringResource(Res.string.chat_message_actions), onLongClick = onActions,
    )
    Row(gestures.padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        IdentityAvatar(card.label, size = 40.dp, location = card.avatarUrl, lookupUserId = card.userId)
        AppText(highlightedHistoryText(card.label, query.orEmpty(), onAccent = own),
            modifier = Modifier.weight(1f, fill = false), style = LocalRinloAppearance.current.chat.textSize.message,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CardCandidateRow(person: ChatCardCandidate, admin: Boolean, onClick: (() -> Unit)? = null) {
    val card = person.card
    val uid = visibleAccountNumber(card.userId)
    val secondary = listOfNotNull(
        uid?.let { stringResource(Res.string.moments_profile_account, it) },
        if (admin && person.test) stringResource(Res.string.admin_account_tests) else null,
        if (admin && person.banned) stringResource(Res.string.chat_card_banned) else null,
    )
    AppListItem(card.label, secondary.joinToString(" | "),
        leading = { IdentityAvatar(card.label, size = 40.dp, location = card.avatarUrl, lookupUserId = card.userId) },
        onClick = onClick)
}

@Composable
internal fun ChatContactCardPicker(
    room: DirectRoom,
    actions: ChatContactCards,
    enabled: Boolean,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember(retry) { mutableStateOf(false) }
    var directory by remember(retry) { mutableStateOf<List<ChatCardCandidate>?>(null) }
    var query by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<ChatCardCandidate?>(null) }
    var running by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var sendFailed by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(retry) {
        try {
            directory = withTimeoutOrNull(30_000L) {
                val people = actions.load()
                withContext(Dispatchers.Default) {
                    people.asSequence().filter { (actions.isAdmin || it.contact) && it.card.userId.isNotBlank() }
                        .distinctBy { it.card.userId }
                        .sortedBy { it.card.label.lowercase() }.toList()
                }
            }
            failed = directory == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    LaunchedEffect(query) { list.scrollToItem(0) }
    val back = {
        if (!running) {
            if (chosen == null) onClose()
            else { chosen = null; sendFailed = false }
        }
    }
    val entry = chosen
    val recipient = if (room.group == null) accountDisplayName(room.label, room.peerId) else room.label
    RinloDialog(
        show = true, onDismiss = back, placement = DialogPlacement.Bottom, scrollContent = true,
        secure = true, translucentGlass = true, dismissOnOutside = false,
        title = stringResource(if (entry == null) Res.string.chat_card_select else Res.string.chat_card_send),
        summary = if (entry == null) null else stringResource(Res.string.chat_card_destination, recipient),
    ) {
        when {
            entry != null -> {
                CardCandidateRow(entry, actions.isAdmin)
                if (sendFailed) AppText(stringResource(Res.string.chat_card_unconfirmed),
                    style = RinloType.detail, color = LocalRinloColors.current.error)
                if (!sendFailed) RinloDialogAction(
                    stringResource(if (running) Res.string.chat_sending else Res.string.chat_send),
                    onClick = {
                        if (enabled && !running && !sent && !sendFailed && entry == chosen && (actions.isAdmin || entry.contact)) {
                            running = true
                            scope.launch {
                                try {
                                    sent = withTimeoutOrNull(25_000L) { actions.send(room.id, entry.card.userId) } == true
                                    if (sent) onClose() else sendFailed = true
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    sendFailed = true
                                } finally {
                                    running = false
                                }
                            }
                        }
                    }, primary = true, enabled = enabled && !running, modifier = Modifier.fillMaxWidth(),
                )
            }
            failed -> {
                AppText(stringResource(Res.string.chat_card_failed), style = RinloType.detail)
                RinloDialogAction(stringResource(Res.string.avatar_retry), { retry++ }, primary = true,
                    modifier = Modifier.fillMaxWidth())
            }
            directory == null -> AppProgress(Modifier.fillMaxWidth())
            directory.isNullOrEmpty() -> AppText(stringResource(Res.string.chat_card_empty), style = RinloType.detail)
            else -> {
                ComposerSearchField(query, { query = it }, stringResource(Res.string.chat_card_search), Modifier.fillMaxWidth())
                val groups = remember(directory, query) {
                    val term = query.trim()
                    directory.orEmpty().asSequence().filter {
                        term.isEmpty() || it.card.label.contains(term, ignoreCase = true) ||
                            visibleAccountNumber(it.card.userId)?.contains(term) == true
                    }.groupBy { it.section }
                }
                if (groups.isEmpty()) AppText(stringResource(Res.string.chat_card_no_match), style = RinloType.detail)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), state = list) {
                    for (section in CardSection.entries) {
                        val rows = groups[section] ?: continue
                        if (actions.isAdmin) item(key = section.name) {
                            AppSectionTitle(stringResource(section.label))
                        }
                        items(rows, key = { it.card.userId }) { candidate ->
                            CardCandidateRow(candidate, actions.isAdmin) {
                                if (chosen == null) {
                                    focus.clearFocus(force = true)
                                    keyboard?.hide()
                                    chosen = candidate
                                }
                            }
                        }
                    }
                }
            }
        }
        RinloDialogAction(
            stringResource(if (entry == null) Res.string.nickname_cancel else Res.string.back),
            onClick = back, enabled = !running, modifier = Modifier.fillMaxWidth(),
        )
    }
}
