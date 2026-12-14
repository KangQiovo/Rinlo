package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal expect fun MomentsTextField(
    value: TextFieldValue,
    change: (TextFieldValue) -> Unit,
    label: String,
    enabled: Boolean,
    maxLines: Int,
    transform: VisualTransformation,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MomentsTextEditor(
    state: MomentsUiState,
    target: MomentsPickerTarget,
    names: Map<String, String>,
    onAction: (MomentsAction) -> Unit,
    label: String,
    additionalActions: @Composable () -> Unit = {},
) {
    val text = if (target == MomentsPickerTarget.POST) state.postDraft.text else state.commentDraft.text
    var field by remember(state.ownUserId, state.route, target) {
        mutableStateOf(TextFieldValue(text, TextRange(text.length)))
    }
    // Preserve the insertion point even when opening the search field moves IME focus.
    var picking by remember(state.ownUserId, state.route, target) { mutableStateOf<TextFieldValue?>(null) }
    val value = if (field.text == text) field else TextFieldValue(text, TextRange(text.length))
    val colors = LocalRinloColors.current
    val transform = remember(names, colors.primary) {
        MomentsMentionTransformation(names, SpanStyle(color = colors.primary, fontWeight = FontWeight.Medium))
    }
    fun update(next: TextFieldValue, edit: MomentsMentionEdit.Ready? = null) {
        field = next
        if (next.text != text) onAction(MomentsAction.ChangeText(target, next.text, edit))
    }
    MomentsTextField(
        value, { edit ->
            val next = editMomentsMention(value, edit)
            update(next)
            if (!state.busy && picking == null && shouldOpenMomentsMentionPicker(value, edit)) picking = next
        }, label, !state.busy,
        if (target == MomentsPickerTarget.POST) 8 else 6, transform,
    )
    AppText(stringResource(Res.string.moments_markdown_hint),
        style = RinloType.detail, color = colors.muted, modifier = Modifier.padding(start = 4.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppButton(
            stringResource(Res.string.moments_mention), { picking = value },
            enabled = !state.busy, primary = false, compact = true,
        )
        additionalActions()
    }
    val latest by rememberUpdatedState(state)
    picking?.let { anchor ->
        key(state.ownUserId, state.route, target, anchor) {
            val choices = remember(state) { state.mentionChoices() }
            MomentsMentionPicker(
                choices, initialQuery = remember { anchor.pendingMention(choices).orEmpty() },
                enabled = !state.busy, onDismiss = { picking = null },
            ) { ids ->
                val current = latest
                val draft = if (target == MomentsPickerTarget.POST) current.postDraft else current.commentDraft
                if (current.ownUserId != state.ownUserId || current.route != state.route ||
                    draft.text != anchor.text || picking !== anchor
                ) Res.string.moments_mention_changed
                else when (val edit = current.insertMentions(anchor, ids)) {
                    MomentsMentionEdit.TooLong -> Res.string.moments_mention_too_long
                    MomentsMentionEdit.Unavailable -> Res.string.moments_mention_changed
                    is MomentsMentionEdit.Ready -> {
                        update(edit.value, edit)
                        null
                    }
                }
            }
        }
    }
}

@Composable
private fun MomentsMentionPicker(
    choices: List<MomentsIdentity>,
    initialQuery: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onPick: (Set<String>) -> StringResource?,
) {
    var search by remember { mutableStateOf(initialQuery) }
    var multiple by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    var issue by remember { mutableStateOf<StringResource?>(null) }
    var submitted by remember { mutableStateOf(false) }
    val available = remember(choices) { choices.mapTo(linkedSetOf(), MomentsIdentity::userId) }
    LaunchedEffect(available) {
        if (!submitted && !available.containsAll(chosen)) {
            chosen = chosen.intersect(available)
            issue = Res.string.moments_mention_changed
        }
    }
    val query = search.trim().trimStart('@', '＠')
    val results = remember(choices, query) {
        if (query.isBlank()) choices else choices.filter {
            it.userId == "@$query" || it.mentionLabel().contains(query, ignoreCase = true) ||
                it.userId.removePrefix("@").substringBefore(':').contains(query, ignoreCase = true)
        }
    }
    val matching = remember(results) { results.mapTo(linkedSetOf(), MomentsIdentity::userId) }
    RinloPageDialog(onDismissRequest = onDismiss) { close ->
        val focus = LocalFocusManager.current
        val list = rememberLazyListState()
        LaunchedEffect(query, issue) { list.scrollToItem(0) }
        fun pick(ids: Set<String>) {
            if (submitted || !enabled || ids.isEmpty()) return
            focus.clearFocus()
            issue = onPick(ids)
            if (issue == null) {
                submitted = true
                close()
            }
        }
        RinloFrame(
            title = stringResource(Res.string.moments_mention), onBack = close,
            actionLabel = stringResource(if (multiple) Res.string.nickname_cancel else Res.string.moments_mention_multiple),
            onAction = {
                multiple = !multiple
                chosen = emptySet()
                issue = null
            },
        ) { top ->
            Column(
                modifier = Modifier.fillMaxSize().imePadding().padding(top = top + 8.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val body = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp)
                LazyColumn(
                    modifier = body.weight(1f), state = list, contentPadding = PaddingValues(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item("search") {
                        AppSearchField(search, { search = it }, stringResource(Res.string.moments_mention_search), Modifier.fillMaxWidth())
                    }
                    item("hint") {
                        val message = issue
                        AppText(
                            stringResource(message ?: Res.string.moments_mention_visibility),
                            style = RinloType.detail,
                            color = if (message == null) LocalRinloColors.current.muted else LocalRinloColors.current.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    if (results.isEmpty()) item("empty") {
                        AppText(
                            stringResource(if (choices.isEmpty()) Res.string.moments_no_contacts else Res.string.moments_mention_empty),
                            color = LocalRinloColors.current.muted,
                        )
                    } else item("scope") {
                        AppCard(Modifier.fillMaxWidth()) {
                            RecipientSelectionRow(matching, chosen, query.isNotBlank(), enabled && !submitted) { add ->
                                multiple = true
                                chosen = chosen.withRecipientScope(matching, add)
                                issue = null
                            }
                        }
                    }
                    items(results, key = MomentsIdentity::userId) { person ->
                        val name = accountDisplayName(person.nickname, person.userId)
                        val uid = visibleAccountNumber(person.userId)
                        val checked = person.userId in chosen
                        AppCard(Modifier.fillMaxWidth()) {
                            AppListItem(
                                title = name,
                                summary = if (uid == null) person.userId.substringBefore(':')
                                    else stringResource(Res.string.moments_profile_account, uid),
                                modifier = Modifier.semantics { if (multiple) selected = checked },
                                leading = { IdentityAvatar(name, location = person.avatarUrl, lookupUserId = person.userId) },
                                trailing = { if (multiple) MomentsChoiceIndicator(checked, multiple = true) },
                                onClick = if (!enabled || submitted) null else ({
                                    if (!multiple) pick(setOf(person.userId))
                                    else {
                                        chosen = if (checked) chosen - person.userId else chosen + person.userId
                                        issue = null
                                    }
                                }),
                            )
                        }
                    }
                }
                if (multiple) AppButton(
                    stringResource(Res.string.moments_mention_insert, chosen.size), { pick(chosen) },
                    modifier = body, enabled = enabled && !submitted && chosen.isNotEmpty(),
                )
            }
        }
    }
}
