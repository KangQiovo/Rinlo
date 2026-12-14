package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.GroupFileAccess
import io.github.kangqiovo.rinlo.chat.GroupFilePolicy
import io.github.kangqiovo.rinlo.chat.GroupRole
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

internal class GroupDocumentTools(
    val roomId: String,
    val policy: GroupFilePolicy,
    val role: GroupRole?,
    val draft: ChatFileDraftUiState?,
    val progress: ChatFileProgressUiState?,
    val choose: (() -> Unit)?,
    val clear: (() -> Unit)?,
    val upload: (suspend (String, Long) -> Boolean)?,
    val enabled: Boolean,
)

@Composable
internal fun GroupDocumentPanel(tools: GroupDocumentTools, close: () -> Unit) = key(tools.roomId, tools.policy) {
    val draft = tools.draft?.takeIf { it.roomId == tools.roomId }
    val scope = rememberCoroutineScope()
    var retry by remember { mutableStateOf(0) }
    var reading by remember { mutableStateOf(true) }
    var access by remember(tools.role) { mutableStateOf<GroupFileAccess?>(null) }
    var saving by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    var failure by remember(draft?.revision) { mutableStateOf(false) }
    // A picked document may return to a different role. The SDK also checks the
    // active account and current power event before starting and committing a file.
    LaunchedEffect(tools.role, draft?.revision, retry) {
        reading = true
        access = try {
            withTimeoutOrNull(9_000) { tools.policy.read(tools.roomId) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            reading = false
        }
    }
    val rule = access
    val enabled = tools.enabled && !reading && !saving && !uploading && tools.progress == null
    val full = Modifier.fillMaxWidth()
    when {
        reading || saving -> AppProgress(Modifier.size(24.dp))
        rule == null -> {
            AppText(stringResource(Res.string.group_file_policy_failed), style = RinloType.detail)
            RinloDialogAction(stringResource(Res.string.host_retry), { retry++ }, modifier = full)
        }
        else -> {
            if (rule.mayEdit && tools.role == GroupRole.OWNER) SettingsGroup {
                AppSwitchItem(
                    title = stringResource(Res.string.group_file_members),
                    summary = stringResource(Res.string.group_file_managers),
                    checked = rule.membersAllowed, enabled = enabled,
                ) { value ->
                    if (saving || !enabled || value == rule.membersAllowed) return@AppSwitchItem
                    saving = true
                    scope.launch {
                        try {
                            val saved = withTimeoutOrNull(18_000) {
                                tools.policy.setMemberUploads(tools.roomId, value)
                                true
                            }
                            access = if (saved == true) rule.copy(membersAllowed = value) else null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            access = null
                        } finally {
                            saving = false
                        }
                    }
                }
            }
            AppText(stringResource(when {
                !rule.mayUpload -> Res.string.group_file_read_only
                draft != null && !draft.details.isGroupDocument -> Res.string.group_file_media
                tools.choose == null && draft == null -> Res.string.group_file_existing_photo
                else -> Res.string.group_file_scope
            }), style = RinloType.detail, color = LocalRinloColors.current.muted)
            if (draft != null) ChatFileDraftRow(draft, !enabled, tools.clear) { null }
            if (rule.mayUpload && tools.upload != null) {
                if (draft == null && tools.choose != null) {
                    RinloDialogAction(stringResource(Res.string.group_file_choose), tools.choose, primary = true,
                        enabled = enabled, modifier = full.testTag("rinlo-group-file-choose"))
                } else if (draft?.details?.isGroupDocument == true) {
                    RinloDialogAction(stringResource(Res.string.group_file_send), {
                        if (!enabled || uploading) return@RinloDialogAction
                        failure = false
                        uploading = true
                        scope.launch {
                            try {
                                if (tools.upload.invoke(tools.roomId, draft.revision)) close()
                                else failure = true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failure = true
                            } finally {
                                uploading = false
                            }
                        }
                    }, primary = true, enabled = enabled, modifier = full.testTag("rinlo-group-file-upload"))
                }
            }
            if (failure) AppText(stringResource(Res.string.group_file_failed), style = RinloType.detail)
        }
    }
    tools.progress?.takeIf { it.roomId == tools.roomId && it.eventId == null }?.let {
        ChatFileProgress(it, uploading = true)
    }
}
