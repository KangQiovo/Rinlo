package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
internal expect fun MomentsMenuIcon(icon: MomentsActionIcon)

private enum class ShareStep { Actions, Destination, Contacts, Confirm, Location, Failed }

@Composable
internal fun MomentsShareReceipt() {
    AppText(
        stringResource(Res.string.moments_shared_contact),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = RinloType.detail,
        color = LocalRinloColors.current.primary,
    )
}

@Composable
internal fun MomentsPostShareMenu(
    post: MomentsPost,
    state: MomentsUiState,
    mentionNames: Map<String, String>,
    external: MomentsPostShare?,
    onAction: (MomentsAction) -> Unit,
) {
    // Drop the chooser, selection and any pending external job on account, post or audience changes.
    val features = LocalMemberFeatures.current
    if (!features.moments || !features.chat && !features.canPublish && external == null) return
    key(state.ownUserId, post.id, post.author.userId, post.visibility, post.selectedUsers, post.repost, post.location,
        external != null, features.chat, features.canPublish) {
        PostActions(post, state, mentionNames, external, onAction)
    }
}

@Composable
private fun PostActions(
    post: MomentsPost,
    state: MomentsUiState,
    mentionNames: Map<String, String>,
    external: MomentsPostShare?,
    onAction: (MomentsAction) -> Unit,
) {
    val features = LocalMemberFeatures.current
    var open by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf<ShareStep?>(null) }
    var recipients by remember { mutableStateOf<MomentsRecipients?>(null) }
    var preparing by remember { mutableStateOf(false) }
    val active = !state.busy && !preparing && recipients?.sending != true && state.ownUserId.isNotBlank()
    val scope = rememberCoroutineScope()
    val currentPost by rememberUpdatedState(post)
    val exportContent = post.mayRequestPostShare && post.repost == null

    fun shareExternally(linksOnly: Boolean = false) {
        if (external == null || !open || !active || preparing) return
        open = false
        preparing = true
        scope.launch {
            // A restricted post or a repost is a reference. Do not materialize a caption,
            // mention, location or original author for the Android chooser in this branch.
            val caption = if (exportContent && !linksOnly) {
                listOfNotNull(
                    post.author.mentionLabel(),
                    momentsShareText(post.text, mentionNames).takeIf(String::isNotBlank),
                    post.location?.geoUri(),
                ).joinToString("\n\n")
            } else ""
            val launched = try {
                external(post, caption, linksOnly) { scope.isActive && currentPost == post }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                preparing = false
            }
            if (!launched && isActive && currentPost == post) {
                step = ShareStep.Failed
                open = true
            }
        }
    }
    MomentsActionButton(
        MomentsActionIcon.Share,
        stringResource(if (preparing) Res.string.moments_preparing_share else Res.string.moments_share_post),
        onClick = {
            recipients = null
            step = if (features.canPublish) ShareStep.Actions else ShareStep.Destination
            open = true
        },
        enabled = active,
    )
    // Avoid creating a window overlay for every untouched card in a long feed.
    val selection = step ?: return
    val picker = recipients
    if (picker != null) picker.Observe(state) { open = false }
    val page = if (selection == ShareStep.Contacts && picker?.confirming == true) ShareStep.Confirm else selection
    val linkNotice = stringResource(Res.string.moments_link_access)
    val title = when (page) {
        ShareStep.Actions -> null
        ShareStep.Location -> stringResource(Res.string.chat_location_title)
        ShareStep.Contacts -> stringResource(Res.string.moments_select_contact)
        ShareStep.Confirm -> picker?.confirmationTitle(state.contacts)
        else -> stringResource(Res.string.moments_share_post)
    }
    val summary = when (page) {
        ShareStep.Destination -> linkNotice.takeUnless { exportContent }
        ShareStep.Confirm -> linkNotice
        ShareStep.Location -> post.location?.let {
            stringResource(Res.string.moments_share_location_confirmation, it.coordinates)
        }
        ShareStep.Failed -> stringResource(Res.string.moments_share_post_unavailable)
        else -> null
    }
    RinloDialog(
        show = open, onDismiss = {
            if (picker?.sending != true) {
                if (picker?.confirming == true) picker.confirming = false else open = false
            }
        }, title = title, summary = summary,
        placement = DialogPlacement.Bottom, scrollContent = true, dismissOnOutside = page == ShareStep.Actions,
    ) {
        when (page) {
            ShareStep.Actions -> {
                if (features.chat || external != null) SettingsRow(stringResource(Res.string.moments_share_post),
                    leading = { MomentsMenuIcon(MomentsActionIcon.Share) }, enabled = active,
                    onClick = { step = ShareStep.Destination })
                if (features.canPublish) SettingsRow(stringResource(Res.string.moments_repost),
                    leading = { MomentsMenuIcon(MomentsActionIcon.Repost) }, enabled = active,
                    onClick = {
                        if (open && active) {
                            open = false
                            onAction(MomentsAction.Open(MomentsRoute.Compose(MomentsReference(post.id, post.author))))
                        }
                    })
            }
            ShareStep.Destination -> {
                if (features.chat) SettingsRow(stringResource(Res.string.tab_contacts), icon = SettingsIcon.MEMBERS,
                    enabled = active, onClick = {
                        if (recipients == null) recipients = MomentsRecipients()
                        step = ShareStep.Contacts
                    })
                if (exportContent && external != null) SettingsRow(
                    stringResource(Res.string.moments_share_links), icon = SettingsIcon.COPY,
                    enabled = active, onClick = { shareExternally(linksOnly = true) })
                SettingsRow(stringResource(Res.string.moments_share_external),
                    leading = { MomentsMenuIcon(MomentsActionIcon.Share) }, enabled = active && external != null,
                    onClick = {
                        if (exportContent && post.location != null) step = ShareStep.Location
                        else shareExternally()
                    })
            }
            ShareStep.Contacts -> if (picker != null) {
                picker.ContactList(state, Modifier.heightIn(max = 288.dp))
                RinloDialogAction(
                    stringResource(Res.string.moments_share_next, picker.chosen.size),
                    onClick = { picker.confirming = true }, primary = true,
                    enabled = active && picker.chosen.isNotEmpty(), modifier = Modifier.fillMaxWidth(),
                )
            }
            ShareStep.Confirm -> picker?.Confirmation(state, active, stringResource(Res.string.chat_send), onAction) { ids, id ->
                onAction(MomentsAction.SendPostToContact(post.id, ids, state.ownUserId, id))
            }
            ShareStep.Location -> RinloDialogAction(stringResource(Res.string.moments_share_with_location),
                { shareExternally() }, primary = true, enabled = active, modifier = Modifier.fillMaxWidth())
            ShareStep.Failed -> Unit
        }
        val previous = when (page) {
            ShareStep.Actions, ShareStep.Failed -> null
            ShareStep.Destination -> ShareStep.Actions.takeIf { features.canPublish }
            ShareStep.Contacts, ShareStep.Location -> ShareStep.Destination
            ShareStep.Confirm -> ShareStep.Contacts
        }
        RinloDialogAction(stringResource(if (previous == null) Res.string.nickname_cancel else Res.string.back),
            onClick = {
                if (page == ShareStep.Confirm) picker?.confirming = false
                else if (previous == null) open = false else step = previous
            }, enabled = picker?.sending != true, modifier = Modifier.fillMaxWidth())
    }
}
