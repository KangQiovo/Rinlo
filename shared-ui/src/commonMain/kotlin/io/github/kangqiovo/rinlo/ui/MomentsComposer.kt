package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

sealed interface MomentsLocationFix {
    data object PermissionDenied : MomentsLocationFix
    data object Unavailable : MomentsLocationFix
    data class Found(val point: DirectLocation) : MomentsLocationFix
}

typealias MomentsLocationLookup = suspend () -> MomentsLocationFix

internal fun LazyListScope.momentsComposer(
    route: MomentsRoute.Compose,
    viewport: DraftViewport,
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    mentionNames: Map<String, String>,
    locate: MomentsLocationLookup?,
    active: Boolean,
) {
    val draft = state.postDraft
    if (state.draftBlocked || state.interruptedDraft) {
        item(key = "review-draft") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AppText(stringResource(when {
                    state.damagedDraft != null -> Res.string.mp_damaged
                    state.draftBlocked -> Res.string.mp_storage_error
                    state.manualReview -> Res.string.mp_check_feed
                    else -> Res.string.mp_retry_warning
                }))
                if (state.manualReview && !state.draftBlocked) {
                    AppButton(stringResource(Res.string.mp_confirm_checked),
                        { onAction(MomentsAction.ReviewDraft(state.ownUserId, route, manual = true)) },
                        enabled = !state.busy, modifier = Modifier.fillMaxWidth(), primary = false)
                }
                AppButton(stringResource(if (state.draftBlocked) Res.string.host_retry else Res.string.mp_review),
                    { onAction(MomentsAction.ReviewDraft(state.ownUserId, route)) },
                    enabled = !state.busy, modifier = Modifier.fillMaxWidth())
                state.damagedDraft?.let { entry ->
                    DiscardLocalDraft(entry, !state.busy) { onAction(MomentsAction.DiscardDamagedDraft(entry)) }
                }
                if (!state.draftBlocked) AppButton(stringResource(Res.string.back), { onAction(MomentsAction.Back) },
                    enabled = !state.busy, modifier = Modifier.fillMaxWidth(), primary = false)
            }
        }
        return
    }
    item(key = "write-post") {
        var previewMarkdown by remember { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.draftStorageFailed) AppText(stringResource(Res.string.mp_storage_error), style = RinloType.detail)
            route.repost?.let { source ->
                AppCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HandleLine(stringResource(Res.string.moments_repost_author, source.author.mentionLabel())) {
                            onAction(MomentsAction.Open(MomentsRoute.Profile(source.author.userId)))
                        }
                        AppText(
                            stringResource(Res.string.moments_repost_privacy),
                            style = RinloType.detail, color = LocalRinloColors.current.muted,
                        )
                    }
                }
            }
            MomentsTextEditor(
                state, MomentsPickerTarget.POST, mentionNames, onAction,
                label = stringResource(
                    if (route.repost == null) Res.string.moments_post_hint else Res.string.moments_repost_hint,
                ),
            ) {
                if (draft.text.isNotBlank()) {
                    AppButton(stringResource(if (previewMarkdown) Res.string.moments_markdown_hide
                        else Res.string.moments_markdown_preview), { previewMarkdown = !previewMarkdown },
                        enabled = !state.busy, primary = false, compact = true)
                }
            }
            if (previewMarkdown && draft.text.isNotBlank()) {
                AppCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        MomentsMentionText(draft.text, mentionNames) {
                            onAction(MomentsAction.Open(MomentsRoute.Profile(it)))
                        }
                    }
                }
            }
            DraftAttachments(draft, MomentsPickerTarget.POST, state, onAction, loadImage, viewport)
            androidx.compose.runtime.key(state.ownUserId, route) {
                MomentsDraftLocation(draft.location, state.busy, locate) { onAction(MomentsAction.SetLocation(it)) }
                DraftPublishOrigin(
                    origin = state.publishOrigin?.takeIf { it.ownerId.isNotBlank() && it.ownerId == state.ownUserId },
                    enabled = active && !state.busy,
                )
            }
        }
    }
    audienceSelection(state, onAction)
    item(key = "publish-post") {
        val canPublish = !state.busy && !state.inspectingMedia && draft.localMedia.none { it.unavailable } &&
            (route.repost != null || draft.text.isNotBlank() || draft.attachmentCount > 0 || draft.location != null) &&
            state.audienceReady()
        if (state.busy) AppProgress(Modifier.fillMaxWidth())
        AppButton(
            stringResource(Res.string.moments_publish),
            onClick = { onAction(MomentsAction.Publish) },
            modifier = Modifier.fillMaxWidth(),
            enabled = canPublish,
        )
    }
}

@Composable
private fun DraftPublishOrigin(origin: MomentsPublishOrigin?, enabled: Boolean) {
    val region = origin?.region.asMomentsRegion()
    val loading = origin?.loading == true
    val value = region ?: stringResource(
        if (loading) Res.string.moments_region_loading else Res.string.moments_region_unknown,
    )
    // Keep a single line and a full touch target while the network changes. This indicator
    // does not read location permissions or modify the optional coordinates above it.
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VpnLabeledLine(origin?.vpn == true, Modifier.weight(1f)) { label ->
            AppText(
                stringResource(Res.string.moments_draft_region, value),
                modifier = label.semantics { liveRegion = LiveRegionMode.Polite },
                style = RinloType.detail, color = LocalRinloColors.current.muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (loading) AppProgress()
        else if (region == null) origin?.retry?.let { retry ->
            AppButton(stringResource(Res.string.host_retry), onClick = retry, enabled = enabled, primary = false, compact = true)
        }
    }
}

@Composable
private fun MomentsDraftLocation(
    location: DirectLocation?,
    busy: Boolean,
    locate: MomentsLocationLookup?,
    onChange: (DirectLocation?) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    AppCard(Modifier.fillMaxWidth()) {
        SettingsRow(
            title = stringResource(Res.string.moments_location_optional),
            summary = location?.coordinates.orEmpty(),
            enabled = !busy,
            onClick = { editing = true },
        )
        if (location != null) AppButton(stringResource(Res.string.moments_location_remove), { onChange(null) },
            modifier = Modifier.padding(start = 12.dp, bottom = 8.dp), enabled = !busy, primary = false, compact = true)
    }
    if (editing) MomentsLocationPicker(location, busy, locate, { editing = false }, onChange)
}

@Composable
private fun MomentsLocationPicker(
    initial: DirectLocation?,
    busy: Boolean,
    locate: MomentsLocationLookup?,
    onDismiss: () -> Unit,
    onSelect: (DirectLocation) -> Unit,
) {
    var latitude by remember { mutableStateOf(initial?.latitude.orEmpty()) }
    var longitude by remember { mutableStateOf(initial?.longitude.orEmpty()) }
    var showMap by remember { mutableStateOf(false) }
    var mapStart by remember { mutableStateOf<DirectLocation?>(null) }
    var locating by remember { mutableStateOf(false) }
    var fix by remember { mutableStateOf<MomentsLocationFix?>(null) }
    val ready = !busy && !locating
    // The post payload accepts only the two displayed coordinates. Accuracy stays in this picker.
    val manual = DirectLocation.manual(latitude, longitude)
    LaunchedEffect(locating, locate != null, busy) {
        if (!locating) return@LaunchedEffect
        try {
            if (locate == null || busy) return@LaunchedEffect
            val result = locate()
            fix = result
            if (result is MomentsLocationFix.Found) {
                latitude = result.point.latitude
                longitude = result.point.longitude
            }
        } finally {
            locating = false
        }
    }
    val colors = LocalRinloColors.current
    RinloPageDialog(onDismissRequest = onDismiss) { close ->
        RinloFrame(title = stringResource(Res.string.moments_location_optional), onBack = close) { top ->
            Column(
                Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, top = top + 12.dp, end = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val applyPoint: @Composable () -> Unit = {
                    AppButton(stringResource(Res.string.chat_location_map_pick), {
                        manual?.let { point ->
                            onSelect(point)
                            close()
                        }
                    }, modifier = Modifier.fillMaxWidth(), enabled = manual != null && ready && !showMap)
                }
                AppText(stringResource(Res.string.moments_location_audience), style = RinloType.caption, color = colors.muted)
                if (locate != null) {
                    AppButton(stringResource(Res.string.chat_location_find), {
                        showMap = false
                        fix = null
                        locating = true
                    }, modifier = Modifier.fillMaxWidth(), enabled = ready, primary = false)
                    if (locating) AppProgress(Modifier.fillMaxWidth())
                    when (val result = fix) {
                        is MomentsLocationFix.Found -> if (!showMap) {
                            LocationCoordinates(result.point)
                            applyPoint()
                        }
                        MomentsLocationFix.PermissionDenied -> AppText(
                            stringResource(Res.string.chat_location_permission), color = colors.error)
                        MomentsLocationFix.Unavailable -> AppText(
                            stringResource(Res.string.chat_location_unavailable), color = colors.error)
                        null -> Unit
                    }
                }
                AppButton(stringResource(if (showMap) Res.string.chat_location_map_hide else Res.string.chat_location_map_show), {
                    if (!showMap) mapStart = manual
                    showMap = !showMap
                }, modifier = Modifier.fillMaxWidth(), enabled = ready, primary = false)
                if (showMap) {
                    ChatLocationMap(mapStart, ready, { point ->
                        onSelect(point)
                        close()
                    }, Modifier.fillMaxWidth())
                } else {
                    AppText(mapPrivacyNotice(), style = RinloType.caption, color = colors.muted)
                }
                AppText(stringResource(Res.string.chat_location_manual), style = RinloType.caption, color = colors.muted)
                AppField(latitude, { latitude = it.take(18); fix = null }, stringResource(Res.string.chat_location_latitude),
                    modifier = Modifier.fillMaxWidth(), enabled = ready)
                AppField(longitude, { longitude = it.take(18); fix = null }, stringResource(Res.string.chat_location_longitude),
                    modifier = Modifier.fillMaxWidth(), enabled = ready)
                if (fix !is MomentsLocationFix.Found && !showMap) applyPoint()
            }
        }
    }
}

internal fun LazyListScope.momentsEditAudience(
    route: MomentsRoute.Audience,
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
) {
    val post = state.post?.takeIf { it.id == route.postId && it.author.userId == state.ownUserId }
    if (post == null) {
        if (state.issue == null) item(key = "loading-audience") { AppProgress(Modifier.fillMaxWidth()) }
        return
    }
    if (post.repost != null) item(key = "audience-repost") {
        AppText(
            stringResource(Res.string.moments_repost_privacy),
            style = RinloType.detail, color = LocalRinloColors.current.muted,
        )
    }
    audienceSelection(state, onAction)
    item(key = "save-audience") {
        if (state.busy) AppProgress(Modifier.fillMaxWidth())
        val draft = state.postDraft
        val ready = !state.busy && state.ownUserId.isNotBlank() && state.audienceReady()
        val change = remember(state.ownUserId, post.id, post.visibility, post.selectedUsers, draft.visibility, draft.selectedUsers) {
            MomentsAction.SaveAudience(post, draft)
        }
        var confirming by remember(change, ready) { mutableStateOf(false) }
        AppButton(
            stringResource(Res.string.moments_save_audience),
            onClick = { if (change.expandsAudience) confirming = true else onAction(change) },
            modifier = Modifier.fillMaxWidth(),
            enabled = ready,
        )
        if (change.expandsAudience) RinloDialog(
            show = confirming, onDismiss = { confirming = false },
            title = stringResource(Res.string.moments_confirm_audience_title),
            scrollContent = true, translucentGlass = true,
        ) {
            AppText(when (draft.visibility) {
                MomentsVisibility.ALL -> stringResource(Res.string.moments_confirm_audience_public)
                MomentsVisibility.CONTACTS -> stringResource(Res.string.moments_confirm_audience_contacts)
                MomentsVisibility.SELECTED -> stringResource(Res.string.moments_confirm_audience_added, change.added)
            }, style = RinloType.body)
            if (post.repost != null) AppText(stringResource(Res.string.moments_repost_privacy), style = RinloType.detail)
            RinloDialogAction(stringResource(Res.string.moments_confirm_audience_apply), {
                if (confirming && ready) {
                    confirming = false
                    onAction(change)
                }
            }, primary = true, enabled = ready, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.nickname_cancel), { confirming = false }, modifier = Modifier.fillMaxWidth())
        }
    }
}

private fun LazyListScope.audienceSelection(state: MomentsUiState, onAction: (MomentsAction) -> Unit) {
    val draft = state.postDraft
    item(key = "audience") {
        AppSectionTitle(stringResource(Res.string.moments_visibility))
        AppCard(Modifier.fillMaxWidth()) {
            Column {
                MomentsVisibility.entries.forEach { option ->
                    val selected = draft.visibility == option
                    AppListItem(
                        title = stringResource(option.label()),
                        summary = if (option == MomentsVisibility.ALL) stringResource(Res.string.moments_all_scope_detail) else "",
                        modifier = Modifier.semantics { this.selected = selected },
                        trailing = { MomentsChoiceIndicator(selected, multiple = false) },
                        onClick = if (state.busy) null else ({ onAction(MomentsAction.SetVisibility(option)) }),
                    )
                }
            }
        }
    }
    if (draft.visibility == MomentsVisibility.SELECTED) {
        item(key = "select-contacts") {
            AppSectionTitle(stringResource(Res.string.moments_select_contact))
            AudienceContacts(state, onAction)
        }
    }
}

@Composable
private fun MomentsUiState.audienceReady() =
    remember(ownUserId, contacts, postDraft.visibility, postDraft.selectedUsers) { canSubmitAudience() }

/** Bound the selector so Publish and Save remain reachable immediately after a bulk choice. */
@Composable
private fun AudienceContacts(state: MomentsUiState, onAction: (MomentsAction) -> Unit) {
    val contacts = remember(state.contacts, state.ownUserId) { state.contacts.recipientContacts(state.ownUserId) }
    val chosen = state.postDraft.selectedUsers
    val missing = remember(state.ownUserId, state.contacts, chosen) { state.unavailableAudience() }
    if (missing.isNotEmpty()) {
        AppCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AppText(stringResource(Res.string.moments_unavailable_audience, missing.size), style = RinloType.detail)
                AppButton(
                    stringResource(Res.string.moments_remove_unavailable),
                    onClick = { onAction(MomentsAction.RemoveUnavailable(state.ownUserId, state.route, missing)) },
                    enabled = !state.busy, primary = false, compact = true,
                )
            }
        }
    }
    if (contacts.isEmpty()) {
        AppText(stringResource(Res.string.moments_no_contacts), color = LocalRinloColors.current.muted)
        return
    }
    var query by remember(state.ownUserId, state.route) { mutableStateOf("") }
    val names = remember(contacts) { contacts.displayNameCounts() }
    val matches = remember(contacts, query) { contacts.matchingContacts(query) }
    val ids = remember(matches) { matches.mapTo(linkedSetOf(), MomentsIdentity::userId) }
    AppSearchField(query, { query = it }, stringResource(Res.string.home_search_contacts), Modifier.fillMaxWidth())
    AppCard(Modifier.fillMaxWidth()) {
        Column {
            RecipientSelectionRow(ids, chosen, query.isNotBlank(), !state.busy) { add ->
                onAction(MomentsAction.ChangeAudience(state.ownUserId, state.route, ids, add))
            }
            if (matches.isEmpty()) AppText(stringResource(Res.string.home_no_matching_contacts),
                Modifier.padding(16.dp), color = LocalRinloColors.current.muted)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 288.dp)) {
                items(matches, key = MomentsIdentity::userId) { contact ->
                    val checked = contact.userId in chosen
                    val name = accountDisplayName(contact.nickname, contact.userId)
                    AppListItem(
                        title = name,
                        summary = duplicateAccountNumber(name, contact.userId, names).orEmpty(),
                        modifier = Modifier.semantics { selected = checked },
                        leading = { IdentityAvatar(name, location = contact.avatarUrl, lookupUserId = contact.userId) },
                        trailing = { MomentsChoiceIndicator(checked, multiple = true) },
                        onClick = if (state.busy) null else ({ onAction(MomentsAction.ToggleAudience(contact.userId)) }),
                        compact = true,
                    )
                }
            }
        }
    }
}

@Composable
internal fun MomentsCommentInput(
    state: MomentsUiState,
    thread: MomentsComment?,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    mentionNames: Map<String, String>,
) {
    val draft = state.commentDraft
    val reply = draft.replyTo ?: thread?.let { MomentsReference(it.id, it.author) }
    AppCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            reply?.let { target ->
                HandleLine(stringResource(Res.string.moments_replying, target.author.mentionLabel())) {
                    onAction(MomentsAction.Open(MomentsRoute.Profile(target.author.userId)))
                }
                if (draft.replyTo != null) {
                    AppButton(
                        stringResource(Res.string.nickname_cancel),
                        onClick = { onAction(MomentsAction.CancelReply) },
                        primary = false, compact = true,
                    )
                }
            }
            MomentsTextEditor(
                state, MomentsPickerTarget.COMMENT, mentionNames, onAction,
                label = stringResource(Res.string.moments_comment_hint),
            )
            DraftAttachments(draft, MomentsPickerTarget.COMMENT, state, onAction, loadImage)
            AppButton(
                stringResource(Res.string.moments_send_comment),
                onClick = { onAction(MomentsAction.PublishComment) },
                enabled = !state.busy && !state.inspectingMedia && (draft.text.isNotBlank() || draft.attachmentCount > 0),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun DraftAttachments(
    draft: MomentsDraft,
    target: MomentsPickerTarget,
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    viewport: DraftViewport? = null,
) {
    val slots = MOMENTS_ATTACHMENT_LIMIT - draft.attachmentCount
    val enabled = !state.busy && !state.inspectingMedia
    MomentsAttachmentGrid(
        draft.attachments, loadImage, onAction,
        onRemove = { imageId -> if (enabled) onAction(MomentsAction.RemoveImage(target, imageId)) },
        previewEnabled = enabled,
    )
    if (draft.localMedia.any { it.unavailable }) {
        AppText(stringResource(Res.string.mp_missing_media), style = RinloType.detail)
        draft.localMedia.forEachIndexed { index, item ->
            if (item.unavailable) AppButton(stringResource(Res.string.moments_draft_remove, index + 1),
                { onAction(MomentsAction.RemoveImage(target, item.id)) }, enabled = enabled, primary = false, compact = true)
        }
    } else androidx.compose.runtime.key(state.ownUserId, state.route, target) {
        MomentsDraftGrid(draft.localMedia, target, enabled, onAction, viewport)
    }
    if (target == MomentsPickerTarget.POST && draft.localMedia.isNotEmpty()) {
        AppText(stringResource(if (state.temporaryDraftMedia) Res.string.mp_temporary else Res.string.mp_grant_limit),
            style = RinloType.caption, color = LocalRinloColors.current.muted)
    }
    AppButton(
        if (state.inspectingMedia) stringResource(Res.string.moments_draft_reading)
        else stringResource(Res.string.moments_add_photo, draft.attachmentCount, MOMENTS_ATTACHMENT_LIMIT),
        onClick = { onAction(MomentsAction.PickImages(target, slots)) },
        enabled = slots > 0 && enabled,
        modifier = Modifier.fillMaxWidth(),
        primary = false, compact = true,
    )
}

@Composable
internal fun MomentsSharePage(
    route: MomentsRoute.Share,
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    modifier: Modifier,
    padding: PaddingValues,
) {
    val imageId = route.imageId
    val kind = route.media?.kind ?: MomentsMediaKind.IMAGE
    val picker = remember(state.ownUserId, route) { MomentsRecipients() }
    picker.Observe(state) { /* The controller returns to the preview after queueing the whole batch. */ }
    val ready = !state.busy && !picker.sending && state.ownUserId.isNotBlank()
    Column(modifier.imePadding().padding(padding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        picker.ContactList(state, Modifier.weight(1f)) {
            item(key = "share-preview") {
                if (kind == MomentsMediaKind.IMAGE) {
                    MomentsImageView(imageId, stringResource(kind.label()), loadImage,
                        modifier = Modifier.fillMaxWidth().aspectRatio(2f))
                } else {
                    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        ComposerToolIcon(if (kind == MomentsMediaKind.VIDEO) ComposerSymbol.Video else ComposerSymbol.Photo)
                        AppText(stringResource(kind.label()), style = RinloType.section)
                    }
                }
                AppText(stringResource(Res.string.moments_share_restricted),
                    style = RinloType.detail, color = LocalRinloColors.current.muted)
            }
        }
        AppButton(
            stringResource(Res.string.moments_share_next, picker.chosen.size),
            onClick = { picker.confirming = true }, modifier = Modifier.fillMaxWidth(),
            enabled = ready && picker.chosen.isNotEmpty(),
        )
    }
    RinloDialog(
        show = picker.confirming, onDismiss = { if (!picker.sending) picker.confirming = false },
        // The media actions sheet is already gone after navigating to recipient selection.
        placement = DialogPlacement.Bottom, dismissOnOutside = false,
        title = picker.confirmationTitle(state.contacts, kind),
        summary = stringResource(Res.string.moments_share_restricted), scrollContent = true,
    ) {
        val label = stringResource(if (kind == MomentsMediaKind.IMAGE) Res.string.moments_send_photo else Res.string.moments_send_media)
        picker.Confirmation(state, ready, label, onAction) { ids, id ->
            onAction(MomentsAction.SendMediaToContact(imageId, ids, state.ownUserId, id))
        }
        RinloDialogAction(
            stringResource(Res.string.back), onClick = { picker.confirming = false },
            enabled = !picker.sending, modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun List<MomentsIdentity>.displayNameCounts(): Map<String, Int> =
    groupingBy { accountDisplayName(it.nickname, it.userId) }.eachCount()

private fun duplicateAccountNumber(name: String, userId: String, counts: Map<String, Int>): String? {
    if ((counts[name] ?: 0) <= 1) return null
    return visibleAccountNumber(userId)?.takeUnless { it == name }
}

@Composable
internal expect fun MomentsChoiceIndicator(selected: Boolean, multiple: Boolean)
