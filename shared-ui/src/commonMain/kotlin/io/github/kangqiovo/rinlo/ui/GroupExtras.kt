package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.github.kangqiovo.rinlo.chat.*
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun GroupExtras(
    settings: ConversationSettings, group: GroupRoster?,
    action: ((GroupSettingsAction) -> Unit)?, moderation: GroupModeration?,
) = key(settings.ownId, settings.room.id) {
    val members = group?.takeIf { it.roomId == settings.room.id && it.joinedSelf(settings.ownId) != null }
    val owner = members?.takeIf { it.ownRole == GroupRole.OWNER && settings.room.group?.role == GroupRole.OWNER }
    val search = settings.onSearch?.takeIf { settings.historyFiltersAvailable }
    val styles = settings.styles
    val canPublish = owner != null && action != null
    if (styles != null || search != null || canPublish || owner != null && moderation != null) SettingsGroup {
        if (styles != null) LocalAliasRow(styles, settings.room.id, !settings.busy, friend = false)
        if (search != null) {
            SettingsRow(stringResource(Res.string.group_extra_bulletin), SettingsIcon.ANNOUNCEMENTS,
                onClick = { search(ChatHistoryQuery("", announcementsOnly = true)) })
        }
        if (canPublish) PublishRow(settings.busy, action)
        if (owner != null && moderation != null) GroupModerationRow(moderation, owner, settings.ownId)
        if (search != null) {
            SettingsRow(stringResource(Res.string.group_extra_documents), SettingsIcon.ROOMS,
                onClick = { search(ChatHistoryQuery("", ChatHistoryFilter.FILE)) })
        }
    }
}

@Composable
internal fun LocalAliasRow(styles: ConversationStyles, id: String, enabled: Boolean, friend: Boolean) {
    val current = if (friend) styles.friendAlias(id) else styles[id].groupAlias
    // A late Keystore read may populate the existing alias while the sheet is open.
    // Follow it until the user actually edits, then preserve the draft across refreshes.
    var editing by remember(styles, id) { mutableStateOf(false) }
    var edit by remember(styles, id) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val label = stringResource(if (friend) Res.string.contact_alias else Res.string.group_extra_alias)
    SettingsRow(label, SettingsIcon.EDIT, value = current.ifBlank { null }, enabled = enabled,
        onClick = { failed = false; edit = null; editing = true })
    if (!editing) return
    val draft = edit ?: current
    val valid = draft.length <= 100 && draft.indices.count {
        !draft[it].isLowSurrogate() || it == 0 || !draft[it - 1].isHighSurrogate()
    } <= 50 && draft.none {
        it.isISOControl() || it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR ||
            it.category == CharCategory.FORMAT && it != '\u200c' && it != '\u200d'
    }
    val cancel = { if (!saving) editing = false }
    RinloDialog(show = true, onDismiss = cancel, title = label, placement = DialogPlacement.Bottom,
        translucentGlass = true, dismissOnOutside = false, scrollContent = true) {
        AppField(draft, { value -> if (value.length <= 200) { edit = value; failed = false } }, label,
            modifier = Modifier.fillMaxWidth(), fieldModifier = Modifier.testTag(if (friend) "rinlo-contact-alias" else "rinlo-group-alias"),
            enabled = !saving, invalid = !valid || failed,
            helper = stringResource(when {
                !valid -> Res.string.group_extra_alias_invalid
                failed -> if (friend) Res.string.contact_alias_failed else Res.string.group_extra_alias_failed
                friend -> Res.string.contact_alias_hint
                else -> Res.string.group_extra_alias_hint
            }))
        RinloDialogAction(stringResource(Res.string.group_settings_save), {
            if (!saving && valid && draft == edit && enabled) {
                saving = true
                scope.launch {
                    try {
                        failed = withTimeoutOrNull(8_000) {
                            if (friend) styles.saveFriendAlias(id, draft.trim()) else styles.saveGroupAlias(id, draft.trim())
                        } != true
                        if (!failed) editing = false
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        saving = false
                    }
                }
            }
        }, primary = true, enabled = enabled && !saving && valid && draft.trim() != current, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), cancel,
            enabled = !saving, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun PublishRow(busy: Boolean, action: (GroupSettingsAction) -> Unit) {
    var edit by remember { mutableStateOf<String?>(null) }
    val label = stringResource(Res.string.group_extra_publish)
    SettingsRow(label, SettingsIcon.ADD, enabled = !busy, onClick = { edit = "" })
    val draft = edit ?: return
    val valid = draft.length <= 2_000 && draft.isNotBlank() && !busy
    RinloDialog(show = true, onDismiss = { edit = null }, title = label,
        placement = DialogPlacement.Bottom, translucentGlass = true, dismissOnOutside = false, scrollContent = true) {
        AppField(draft, { if (it.length <= 4_000) edit = it }, stringResource(Res.string.group_extra_bulletin),
            modifier = Modifier.fillMaxWidth(), fieldModifier = Modifier.testTag("rinlo-group-announcement"),
            maxLines = 6, invalid = draft.length > 2_000, enabled = !busy,
            helper = stringResource(if (draft.length > 2_000) Res.string.group_extra_too_long
                else Res.string.group_extra_bulletin_helper))
        RinloDialogAction(stringResource(Res.string.group_extra_publish_action), {
            if (valid && edit == draft) {
                edit = null
                action(GroupSettingsAction.PublishAnnouncement(draft.trim()))
            }
        }, primary = true, enabled = valid, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { edit = null }, modifier = Modifier.fillMaxWidth())
    }
}
