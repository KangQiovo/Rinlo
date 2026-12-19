package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.DirectRoomOption
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.chat.GroupSettingsAction
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

enum class ChatBackdrop { DEFAULT, ACCENT, MINT, APRICOT, LILAC }

data class ConversationStyle(
    val backdrop: ChatBackdrop = ChatBackdrop.DEFAULT,
    val hidden: Boolean = false,
    val favorite: Boolean = false,
    val privatePreview: Boolean = false,
    val autoCacheFiles: Boolean = false,
    val groupAlias: String = "",
) {
    override fun toString() = "ConversationStyle(redacted)"
}

/** The host owns one observable collection per account and device. */
interface ConversationStyles {
    val contactOrder: ContactOrder get() = ContactOrder.RECENT
    fun setContactOrder(order: ContactOrder) {}
    fun pinnedPosition(roomId: String): Int = Int.MAX_VALUE
    fun setPinnedOrder(roomIds: List<String>) {}
    operator fun get(roomId: String): ConversationStyle
    fun set(roomId: String, value: ConversationStyle)
    fun setFavorites(ownerId: String, roomIds: Set<String>, favorite: Boolean)
    suspend fun saveGroupAlias(roomId: String, alias: String): Boolean = false
    fun friendAlias(peerId: String): String = ""
    suspend fun saveFriendAlias(peerId: String, alias: String): Boolean = false
}

@Composable
internal fun ChatBackdrop.surfaceColor(): Color {
    val colors = LocalRinloColors.current
    val tint = when (this) {
        ChatBackdrop.DEFAULT -> return colors.background
        ChatBackdrop.ACCENT -> colors.primary
        ChatBackdrop.MINT -> Color(0xFF39AD87)
        ChatBackdrop.APRICOT -> Color(0xFFFFA44F)
        ChatBackdrop.LILAC -> Color(0xFF9A72DB)
    }
    return tint.copy(alpha = 0.12f).compositeOver(colors.background)
}

internal class ConversationSettings(
    val room: DirectRoom,
    val ownId: String,
    val busy: Boolean,
    val updating: Boolean,
    val failed: Boolean,
    val onProfile: ((String) -> Unit)?,
    val onSearch: ((ChatHistoryQuery) -> Unit)?,
    val historyFiltersAvailable: Boolean,
    val onChange: ((DirectRoomOption, Boolean) -> Unit)?,
    val styles: ConversationStyles?,
    val hasLocalHistory: Boolean,
    val changeLocalHistory: (suspend (restore: Boolean) -> Boolean)? = null,
    val removeContact: (() -> Unit)? = null,
    val onBeforeJoin: (() -> Unit)? = null,
)

@Composable
internal fun ConversationOptionsDialog(
    show: Boolean,
    settings: ConversationSettings,
    ownLabel: String,
    ownAvatar: String?,
    onCreateGroup: (() -> Unit)?,
    group: GroupRoster?,
    directory: io.github.kangqiovo.rinlo.chat.GroupDirectory?,
    moderation: io.github.kangqiovo.rinlo.chat.GroupModeration?,
    rooms: List<DirectRoom>,
    onAction: ((GroupSettingsAction) -> Unit)?,
    onPickAvatar: ((String) -> Unit)?,
    onRemoveAvatar: ((String) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val isGroup = settings.room.group != null
    val invitations = moderation?.invitations
    var picking by remember(show, settings.ownId, settings.room.id, invitations) { mutableStateOf(false) }
    var removing by remember(show, settings.ownId, settings.room.id, settings.room.peerId) { mutableStateOf(false) }
    var historyRequest by remember(show, settings.ownId, settings.room.id) { mutableStateOf<LocalHistoryAction?>(null) }
    RinloDialog(
        show = show,
        title = stringResource(if (isGroup) Res.string.group_settings_title else Res.string.direct_settings_title),
        placement = DialogPlacement.Bottom,
        onDismiss = { if (historyRequest == null && !removing && !picking) onDismiss() },
    ) {
        // Bound the list independently of the popup so short landscape windows can still scroll.
        val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = minOf(height * 0.65f, 680.dp)),
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isGroup) {
                groupSettingsSections(settings.room, group, settings.ownId, rooms, settings.busy,
                    onAction, onPickAvatar, onRemoveAvatar, settings.onProfile, directory,
                    onInvite = if (invitations != null) ({ picking = true }) else null)
                item("group-extras") {
                    GroupExtras(settings, group, onAction, moderation)
                }
                conversationOptions(settings) { historyRequest = it }
                groupLeaveSection(settings.room, group, settings.busy, onAction)
            } else {
                directSettings(settings, ownLabel, ownAvatar, onCreateGroup)
                conversationOptions(settings) { historyRequest = it }
                if (settings.removeContact != null) item("remove-contact") {
                    SettingsGroup {
                        SettingsRow(stringResource(Res.string.contacts_remove), destructive = true, showArrow = false,
                            enabled = !settings.busy && !settings.updating, onClick = { removing = true })
                    }
                }
            }
            item("close") {
                RinloDialogAction(stringResource(Res.string.dismiss), onDismiss, modifier = Modifier.fillMaxWidth())
            }
        }
    }
    // Keep the confirmation and its coroutine outside the scrolling list. A roster refresh can
    // otherwise dispose the row while the action is running.
    if (show && picking && isGroup && invitations != null && onAction != null) {
        key(settings.ownId, settings.room.id, invitations) {
            GroupInviteDialog(settings.room, group, settings.ownId, rooms, settings.busy, invitations) { picking = false }
        }
    }
    if (show && removing && settings.removeContact != null && !isGroup) {
        val cancel = { removing = false }
        val label = stringResource(Res.string.contacts_remove)
        RinloDialog(
            show = true, title = label, onDismiss = cancel, placement = DialogPlacement.Bottom,
            summary = stringResource(Res.string.contacts_remove_confirm, settings.room.contactDisplayName(ownLabel)),
            translucentGlass = true, dismissOnOutside = false, scrollContent = true,
        ) {
            RinloDialogAction(label, onClick = {
                if (removing && !settings.busy && !settings.updating) {
                    removing = false
                    onDismiss()
                    settings.removeContact.invoke()
                }
            }, destructive = true, enabled = !settings.busy && !settings.updating, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.nickname_cancel), cancel, modifier = Modifier.fillMaxWidth())
        }
    }
    val request = historyRequest
    val change = settings.changeLocalHistory
    if (show && request != null && change != null) key(settings.ownId, settings.room.id, request) {
        LocalHistoryConfirmation(
            request = request, enabled = !settings.busy && !settings.updating, change = change,
            cancel = { historyRequest = null },
            done = {
                historyRequest = null
                onDismiss()
            },
        )
    }
}

private fun LazyListScope.directSettings(
    settings: ConversationSettings,
    ownLabel: String,
    ownAvatar: String?,
    onCreateGroup: (() -> Unit)?,
) = with(settings) {
    item("peer") {
        SettingsGroup {
            val id = if (room.isSelf) ownId else room.peerId
            SettingsRow(
                title = room.contactDisplayName(ownLabel),
                summary = visibleAccountNumber(id)?.let { stringResource(Res.string.moments_profile_account, it) },
                leading = { ConversationAvatar(room, ownLabel, ownAvatar, size = 48.dp) },
                showArrow = onProfile != null,
                onClick = onProfile?.let { open -> { open(id) } },
            )
            if (!room.isSelf && styles != null && room.peerId != ownId) {
                androidx.compose.runtime.key(ownId, room.peerId, styles) {
                    LocalAliasRow(styles, room.peerId, !busy, friend = true)
                }
            }
            if (!room.isSelf && onCreateGroup != null) SettingsRow(
                title = stringResource(Res.string.group_create),
                icon = SettingsIcon.ADD,
                enabled = !busy,
                onClick = onCreateGroup,
            )
        }
    }
}

private fun LazyListScope.conversationOptions(
    settings: ConversationSettings, requestHistory: (LocalHistoryAction) -> Unit,
) = with(settings) {
    if (onSearch != null) item("history") {
        SettingsGroup {
            SettingsRow(
                title = stringResource(Res.string.history_search_title),
                icon = SettingsIcon.SEARCH,
                summary = if (historyFiltersAvailable) stringResource(Res.string.history_filter_summary) else null,
                onClick = { onSearch(ChatHistoryQuery("")) },
            )
            if (onBeforeJoin != null) SettingsRow(
                title = stringResource(Res.string.before_join_title), icon = SettingsIcon.SEARCH, onClick = onBeforeJoin,
            )
        }
    }
    if (onChange != null) item("notifications") {
        SettingsGroup {
            AppSwitchItem(
                title = stringResource(Res.string.room_options_pin),
                summary = "",
                checked = room.pinned,
                enabled = !updating,
                onCheckedChange = { onChange(DirectRoomOption.PINNED, it) },
            )
            AppSwitchItem(
                title = stringResource(Res.string.room_options_mute),
                summary = stringResource(Res.string.room_options_mute_summary),
                checked = room.muted,
                enabled = !updating,
                onCheckedChange = { onChange(DirectRoomOption.MUTED, it) },
            )
            if (updating) AppProgress(Modifier.fillMaxWidth().padding(vertical = 8.dp))
            if (failed) {
                AppText(
                    text = stringResource(Res.string.room_options_failure),
                    modifier = Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = LocalRinloColors.current.error,
                    style = RinloType.detail,
                )
            }
        }
    }
    if (styles != null) item("local") {
        val style = styles[room.id]
        SettingsGroup(stringResource(Res.string.room_local_options)) {
            AppSwitchItem(
                title = stringResource(Res.string.room_hide),
                summary = stringResource(Res.string.room_hide_summary),
                checked = style.hidden,
                onCheckedChange = { styles.set(room.id, styles[room.id].copy(hidden = it)) },
            )
            if (room.group == null && !room.isSelf) {
                AppSwitchItem(
                    title = stringResource(Res.string.room_favorite),
                    summary = stringResource(Res.string.room_favorite_detail),
                    checked = style.favorite,
                    onCheckedChange = { styles.set(room.id, styles[room.id].copy(favorite = it)) },
                )
            }
            AppSwitchItem(
                title = stringResource(Res.string.room_private_preview),
                summary = stringResource(Res.string.room_private_preview_detail),
                checked = style.privatePreview,
                onCheckedChange = { styles.set(room.id, styles[room.id].copy(privatePreview = it)) },
            )
            if (!room.isSelf) AppSwitchItem(
                title = stringResource(Res.string.room_cache_files),
                summary = stringResource(Res.string.room_cache_files_detail),
                checked = style.autoCacheFiles,
                onCheckedChange = { styles.set(room.id, styles[room.id].copy(autoCacheFiles = it)) },
            )
        }
    }
    if (changeLocalHistory != null) item("local-history") {
        SettingsGroup {
            if (room.localHistoryCleared) SettingsRow(
                title = stringResource(Res.string.room_history_restore),
                icon = SettingsIcon.ROOMS,
                summary = stringResource(Res.string.room_history_hidden),
                enabled = !busy && !updating,
                onClick = { requestHistory(LocalHistoryAction.Restore) },
            )
            // A new arrival after a clear must not require a restore before clearing again.
            if (!room.localHistoryCleared || hasLocalHistory) SettingsRow(
                title = stringResource(Res.string.room_history_clear),
                icon = SettingsIcon.RESET,
                summary = stringResource(if (hasLocalHistory) Res.string.room_history_scope else Res.string.room_history_empty),
                destructive = hasLocalHistory, enabled = hasLocalHistory && !busy && !updating,
                onClick = { requestHistory(LocalHistoryAction.Clear) },
            )
        }
    }
}

private enum class LocalHistoryAction { Clear, Restore }

@Composable
private fun LocalHistoryConfirmation(
    request: LocalHistoryAction, enabled: Boolean, change: suspend (Boolean) -> Boolean,
    cancel: () -> Unit, done: () -> Unit,
) {
    val restore = request == LocalHistoryAction.Restore
    val label = stringResource(if (restore) Res.string.room_history_restore else Res.string.room_history_clear)
    var submitting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val back = { if (!submitting) cancel() }
    RinloDialog(
        show = true, title = label, onDismiss = back, translucentGlass = true, scrollContent = true,
        placement = DialogPlacement.Bottom, dismissOnOutside = false,
        summary = stringResource(if (restore) Res.string.room_history_restore_confirm else Res.string.room_history_clear_confirm),
    ) {
        if (submitting) AppProgress(Modifier.fillMaxWidth().padding(vertical = 8.dp))
        if (failed) AppText(
            stringResource(Res.string.room_history_failed),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = RinloType.detail, color = LocalRinloColors.current.error,
        )
        RinloDialogAction(
            label = when {
                submitting -> stringResource(Res.string.room_history_updating)
                failed -> stringResource(Res.string.room_history_retry)
                else -> label
            },
            enabled = enabled && !submitting, primary = restore, destructive = !restore,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (enabled && !submitting) {
                    submitting = true
                    failed = false
                    scope.launch {
                        val changed = try {
                            withTimeoutOrNull(15_000L) { change(restore) } == true
                        } catch (_: Exception) {
                            // Propagate cancellation when the account, room or dialog has gone away.
                            currentCoroutineContext().ensureActive()
                            false
                        }
                        currentCoroutineContext().ensureActive()
                        if (changed) done() else {
                            failed = true
                            submitting = false
                        }
                    }
                }
            },
        )
        RinloDialogAction(stringResource(Res.string.nickname_cancel), back,
            enabled = !submitting, modifier = Modifier.fillMaxWidth())
    }
}
