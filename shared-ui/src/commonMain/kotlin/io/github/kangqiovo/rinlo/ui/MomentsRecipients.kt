package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import org.jetbrains.compose.resources.stringResource

/** Scoped to one chooser. Searching never changes the selected identities. */
internal class MomentsRecipients {
    var query by mutableStateOf("")
    var chosen by mutableStateOf(emptySet<String>())
        private set
    var confirming by mutableStateOf(false)
    private var pending by mutableStateOf<String?>(null)
    internal var stopped by mutableStateOf(false)
        private set
    internal fun activeRequest() = pending
    val sending get() = pending != null
    var queued by mutableStateOf(emptySet<String>())
        private set
    var failures by mutableStateOf(emptyMap<String, MomentsIssue>())
        private set

    fun canSelect(id: String) = !sending && id !in queued && failures[id] != MomentsIssue.SHARE

    fun toggle(id: String) {
        if (canSelect(id) && !confirming) chosen = if (id in chosen) chosen - id else chosen + id
    }

    fun applyScope(ids: Set<String>, add: Boolean) {
        if (sending || confirming) return
        val selectable = ids.filterTo(linkedSetOf()) { canSelect(it) && failures[it] != MomentsIssue.ACCESS }
        chosen = chosen.withRecipientScope(selectable, add)
    }

    fun reconcile(contacts: List<MomentsIdentity>) {
        if (sending) return
        val ids = contacts.mapTo(mutableSetOf(), MomentsIdentity::userId)
        if (!ids.containsAll(chosen)) {
            confirming = false
            chosen = chosen.intersect(ids)
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    fun send(contacts: List<MomentsIdentity>, submit: (Set<String>, String) -> Unit) {
        if (sending || !confirming || chosen.isEmpty()) return
        reconcile(contacts)
        if (!confirming) return
        val id = Uuid.random().toString()
        stopped = false
        pending = id
        submit(chosen, id)
    }

    fun receive(result: MomentsShareResult): Boolean {
        if (pending != result.requestId) return false
        stopped = result.stopped
        pending = null
        confirming = false
        queued = queued + result.sent
        failures = (failures - result.sent) + result.failed
        // Retain transient failures only. A denied recipient needs an explicit new choice.
        chosen = result.failed.keys.filterTo(linkedSetOf()) { canSelect(it) && failures[it] != MomentsIssue.ACCESS }
        query = ""
        return result.failed.isEmpty()
    }
}

@Composable
internal fun MomentsRecipients.Observe(state: MomentsUiState, onSuccess: () -> Unit) {
    LaunchedEffect(this, state.shareResult, state.contacts) {
        if (state.shareResult?.let(::receive) == true) onSuccess()
        reconcile(state.contacts)
    }
}

internal fun List<MomentsIdentity>.recipientContacts(ownId: String) =
    filterNot { it.userId.isBlank() || it.userId == ownId }.distinctBy(MomentsIdentity::userId)

internal fun List<MomentsIdentity>.matchingContacts(query: String): List<MomentsIdentity> {
    val term = query.trim()
    return if (term.isEmpty()) this else filter {
        accountDisplayName(it.nickname, it.userId).contains(term, ignoreCase = true) ||
            visibleAccountNumber(it.userId)?.contains(term) == true
    }
}

@Composable
internal fun MomentsRecipients.ContactList(
    state: MomentsUiState,
    modifier: Modifier,
    header: (LazyListScope.() -> Unit)? = null,
) {
    val contacts = remember(state.contacts, state.ownUserId) { state.contacts.recipientContacts(state.ownUserId) }
    val matches = remember(contacts, query) { contacts.matchingContacts(query) }
    val list = rememberLazyListState()
    LaunchedEffect(query, failures) { list.scrollToItem(0) }
    val colors = LocalRinloColors.current
    AppSearchField(query, { query = it }, stringResource(Res.string.home_search_contacts), Modifier.fillMaxWidth())
    if (stopped) AppText(stringResource(Res.string.share_recipients_stopped),
        style = RinloType.detail, color = colors.muted)
    if (failures.isNotEmpty()) {
        val uncertain = failures.values.count { it == MomentsIssue.SHARE }
        AppText(
            stringResource(Res.string.moments_share_results, queued.size, failures.size - uncertain, uncertain),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = RinloType.detail, color = colors.muted,
        )
    }
    LazyColumn(modifier.fillMaxWidth(), state = list) {
        if (query.isBlank()) header?.invoke(this)
        if (matches.isNotEmpty()) item("recipients-scope") {
            val ids = remember(matches, queued, failures, sending) {
                matches.asSequence().map(MomentsIdentity::userId)
                    .filter { canSelect(it) && failures[it] != MomentsIssue.ACCESS }.toSet()
            }
            RecipientSelectionRow(ids, chosen, query.isNotBlank(), !state.busy && !sending && !confirming) { add ->
                applyScope(ids, add)
            }
        }
        if (matches.isEmpty()) item {
            AppText(stringResource(if (contacts.isEmpty()) Res.string.moments_no_contacts
                else Res.string.home_no_matching_contacts), color = colors.muted)
        }
        items(matches, key = MomentsIdentity::userId) { contact ->
            val id = contact.userId
            val checked = id in chosen
            val name = accountDisplayName(contact.nickname, id)
            val status = when {
                id in queued -> Res.string.moments_share_queued
                failures[id] == MomentsIssue.ACCESS -> Res.string.moments_share_denied
                failures[id] == MomentsIssue.SHARE -> Res.string.moments_share_check_chat
                id in failures -> Res.string.moments_share_retry
                else -> null
            }
            AppListItem(
                title = name,
                summary = listOfNotNull(contact.uidLabel(), status?.let { stringResource(it) }).joinToString("\n"),
                modifier = Modifier.semantics { selected = checked },
                leading = { IdentityAvatar(name, 38.dp, contact.avatarUrl, id) },
                trailing = { if (canSelect(id)) MomentsChoiceIndicator(checked, multiple = true) },
                onClick = if (state.busy || !canSelect(id)) null else ({ toggle(id) }),
                compact = true,
            )
        }
    }
}

@Composable
internal fun MomentsRecipients.confirmationTitle(contacts: List<MomentsIdentity>, kind: MomentsMediaKind? = null): String {
    val single = chosen.singleOrNull()?.let { id -> contacts.firstOrNull { it.userId == id } }
    if (single == null) return stringResource(Res.string.moments_share_many, chosen.size)
    val title = when (kind) {
        null -> Res.string.moments_confirm_contact_share
        MomentsMediaKind.IMAGE -> Res.string.moments_share_confirm
        else -> Res.string.moments_share_media_to
    }
    return stringResource(title, accountDisplayName(single.nickname, single.userId))
}

@Composable
internal fun MomentsRecipients.Confirmation(
    state: MomentsUiState, enabled: Boolean, sendLabel: String, onAction: (MomentsAction) -> Unit,
    submit: (Set<String>, String) -> Unit,
) {
    val contacts = remember(state.contacts, state.ownUserId) { state.contacts.recipientContacts(state.ownUserId) }
    val targets = remember(contacts, chosen) { contacts.filter { it.userId in chosen } }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 216.dp)) {
        items(targets, key = MomentsIdentity::userId) { target ->
            val name = accountDisplayName(target.nickname, target.userId)
            AppListItem(
                title = name, summary = target.uidLabel().orEmpty(), compact = true,
                leading = { IdentityAvatar(name, 36.dp, target.avatarUrl, target.userId) },
            )
        }
    }
    val request = activeRequest()
    if (request != null) {
        val progress = state.shareProgress?.takeIf { it.requestId == request }
        AppText(if (progress == null) stringResource(Res.string.chat_sending) else
            stringResource(Res.string.share_recipients_progress, progress.processed, progress.total),
            style = RinloType.detail)
        AppProgress(Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.chat_share_stop), {
            if (activeRequest() == request) onAction(MomentsAction.StopShare(request))
        }, modifier = Modifier.fillMaxWidth())
        return
    }
    RinloDialogAction(
        sendLabel,
        onClick = { send(contacts, submit) },
        primary = true, enabled = enabled && !sending && targets.isNotEmpty() && targets.size == chosen.size,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun MomentsIdentity.uidLabel() =
    visibleAccountNumber(userId)?.let { stringResource(Res.string.moments_profile_account, it) }
