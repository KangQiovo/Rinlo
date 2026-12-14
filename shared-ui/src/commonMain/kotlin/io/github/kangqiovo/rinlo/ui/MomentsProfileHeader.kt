package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** Reset gestures and feedback with the displayed identity, including same-name profiles. */
@Composable
internal fun CopyableProfileUid(
    uid: String,
    onCopyAccount: (String) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (copied: Boolean, copy: () -> Unit) -> Unit,
) {
    key(uid) {
        var copies by remember { mutableIntStateOf(0) }
        var showCode by remember { mutableStateOf(false) }
        val action = stringResource(Res.string.home_copy_account)
        val copy = {
            onCopyAccount(uid)
            copies += 1
        }
        LaunchedEffect(copies) {
            if (copies != 0) {
                delay(2_000)
                copies = 0
            }
        }
        Box(
            modifier.combinedClickable(
                role = Role.Button, onClickLabel = stringResource(Res.string.friend_qr_title), onLongClickLabel = action,
                onClick = { showCode = true }, onLongClick = copy,
            ).semantics { liveRegion = LiveRegionMode.Polite },
        ) { content(copies != 0, copy) }
        FriendQrCard(uid, showCode) { showCode = false }
    }
}

@Composable
private fun ProfileUid(uid: String, onCopyAccount: (String) -> Unit) {
    val colors = LocalRinloColors.current
    CopyableProfileUid(uid, onCopyAccount, Modifier.clip(RoundedCornerShape(12.dp))) { copied, copy ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppText(stringResource(Res.string.moments_profile_account, uid), style = RinloType.detail, color = colors.muted)
            // Keep the UID row stable while the copy confirmation is visible.
            val width = 52.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            Box(Modifier.width(width).heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                if (copied) AppText(stringResource(Res.string.totp_copied), style = RinloType.caption, color = colors.primary)
                else SettingsIconButton(SettingsIcon.COPY, stringResource(Res.string.home_copy_account), copy)
            }
        }
    }
}

@Composable
internal expect fun MomentsProfileActionButton(
    icon: MomentsActionIcon,
    label: String,
    modifier: Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
)

@Composable
internal fun MomentsProfileHeader(
    profile: MomentsProfile,
    editable: Boolean,
    busy: Boolean,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    presence: RinloPresenceStatus?,
    contactRequest: MomentsAction.RequestPostContact?,
    requestPending: Boolean,
    onMessageContact: (() -> Unit)?,
    onShareContact: (() -> Unit)?,
    onCopyAccount: (String) -> Unit,
    coverTop: Dp?,
    viewport: Dp,
    loadBanner: (suspend (MomentsMediaReference) -> ByteArray?)? = null,
) {
    val banner = profile.bannerImageId
    var confirmContact by remember(profile.user.userId, contactRequest?.postId) { mutableStateOf(false) }
    val colors = LocalRinloColors.current
    val name = accountDisplayName(profile.user.nickname, profile.user.userId)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val inset = coverTop ?: 0.dp
        val imageInset = if (coverTop == null) 0.dp else 16.dp
        val coverHeight = if (banner == null) 0.dp else {
            // A short landscape pane still leaves a tappable area below the app bar.
            val maxVisible = ((viewport - inset) * 0.44f).coerceIn(96.dp, 312.dp)
            inset + (maxWidth * (7f / 16f) - inset * 0.4f).coerceIn(96.dp, maxVisible)
        }
        if (banner != null) {
            key(profile.user.userId, banner) {
                val shape = RoundedCornerShape(26.dp)
                Box(Modifier.fillMaxWidth().height(coverHeight).pageSharedBounds(ProfileBannerMotion(banner)).clip(shape)) {
                    val animation = profile.bannerMedia?.takeIf { it.id == banner && it.kind == MomentsMediaKind.GIF }
                    val live = profile.bannerMedia?.takeIf { it.id == banner && it.motion }
                    val label = stringResource(Res.string.moments_banner)
                    val cover = Modifier.fillMaxWidth().height(coverHeight)
                    val sharing = LocalMemberFeatures.current.moments
                    val open = {
                        onAction(MomentsAction.Open(MomentsRoute.Photo(banner, media = animation ?: live,
                            shareable = sharing, mayRequestExternalShare = sharing)))
                    }
                    if (animation != null && loadBanner != null) {
                        val clickable = cover.background(colors.panel).clickable(onClick = open)
                        AnimatedCoverImage(profile.user.userId to banner, label, { loadBanner(animation) }, clickable) {
                            Box(clickable, contentAlignment = Alignment.Center) {
                                AppText(stringResource(Res.string.moments_photo_unavailable), color = colors.muted)
                            }
                        }
                    } else {
                        MomentsImageView(
                            banner, label, loadImage, cover,
                            clipThumbnail = false, // The shared layer clips the image and scrim together.
                            onClick = open, live = live, bottomLabel = true,
                        )
                    }
                    if (inset > 0.dp) Box(
                        Modifier.fillMaxWidth().height(inset + 28.dp).background(Brush.verticalGradient(listOf(
                            colors.background.copy(alpha = 0.82f), colors.background.copy(alpha = 0.55f),
                            colors.background.copy(alpha = 0f),
                        ))),
                    )
                }
            }
        }
        val avatarSize = if (maxWidth < 330.dp) 54.dp else 68.dp
        // Narrow panes need the whole row for a complete product name, channel and version.
        val stacked = presence?.online == true && presence.clients.isNotEmpty() &&
            maxWidth < 410.dp * LocalDensity.current.fontScale
        // Keep the profile card clear of the lower corners, including in narrow panes.
        val cardTop = if (banner == null) 0.dp else coverHeight + 12.dp
        AppCard(Modifier.fillMaxWidth().padding(start = imageInset, end = imageInset, top = cardTop)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = if (!stacked && presence?.online == true &&
                    presence.clients.size > 1) Alignment.Top else Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val avatar = if (editable) Modifier.pageSharedBounds(SettingsMotion.PROFILE_PHOTO) else Modifier
                    val devices = presence?.clients?.size ?: 0
                    val statusLabel = if (presence?.online == true && devices > 1)
                        stringResource(Res.string.profile_device_count, devices) else null
                    PresenceAvatar(presence, avatar, statusLabel = statusLabel) {
                        IdentityAvatar(name, size = avatarSize, location = profile.user.avatarUrl,
                            lookupUserId = profile.user.userId, previewOnClick = true)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        AppText(name, style = RinloType.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!stacked) ProfilePresence(presence)
                    }
                }
                if (stacked) ProfilePresence(presence)
                profile.user.currentRestriction(presence)?.let { AccountRestrictionNotice(it) }
                if (editable) OwnAccountAppeal(profile.user.userId, presence?.restriction)
                visibleAccountNumber(profile.user.userId)?.let { ProfileUid(it, onCopyAccount) }
                profile.gender?.let { gender ->
                    AppText(stringResource(Res.string.moments_profile_gender_value, stringResource(gender.profileLabel())),
                        style = RinloType.detail, color = colors.muted)
                }
                profile.bio?.let { bio ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AppText(stringResource(Res.string.moments_profile_bio), style = RinloType.caption, color = colors.muted)
                        var expanded by remember(profile.user.userId, bio) { mutableStateOf(false) }
                        MomentsMentionText(
                            bio, emptyMap(), previewLines = if (expanded) Int.MAX_VALUE else 6,
                            onMore = { expanded = true },
                        ) { onAction(MomentsAction.Open(MomentsRoute.Profile(it))) }
                        if (expanded) {
                            AppButton(stringResource(Res.string.moments_bio_collapse), { expanded = false },
                                primary = false, compact = true)
                        }
                    }
                }
                if (onShareContact != null || onMessageContact != null || contactRequest != null) {
                    // Let a longer translated label determine the height of both targets.
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val button = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
                        if (onShareContact != null) MomentsProfileActionButton(
                            MomentsActionIcon.Share, stringResource(Res.string.moments_share_post), button, !busy, onShareContact,
                        )
                        if (onMessageContact != null) MomentsProfileActionButton(
                            MomentsActionIcon.Message, stringResource(Res.string.friend_scan_chat), button, !busy, onMessageContact,
                        ) else if (contactRequest != null) MomentsProfileActionButton(
                            MomentsActionIcon.Contact, stringResource(Res.string.home_add_contact), button, !busy,
                        ) { confirmContact = true }
                    }
                }
                if (requestPending && onMessageContact == null && contactRequest == null) {
                    AppText(stringResource(Res.string.home_awaiting_invite_acceptance),
                        style = RinloType.detail, color = colors.muted)
                }
                if (editable) {
                    AppButton(
                        stringResource(Res.string.moments_profile_edit),
                        onClick = { onAction(MomentsAction.EditProfile(MomentsProfileDraft(profile.bio.orEmpty(), profile.gender))) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, primary = false,
                    )
                }
            }
        }
    }
    if (contactRequest != null) {
        val author = profile.user
        val account = visibleAccountNumber(author.userId) ?: author.userId.removePrefix("@").substringBefore(':')
        RinloDialog(
            show = confirmContact,
            onDismiss = { confirmContact = false },
            title = stringResource(Res.string.moments_contact_confirm),
            summary = stringResource(Res.string.moments_contact_target, accountDisplayName(author.nickname, author.userId), account),
        ) {
            RinloDialogAction(stringResource(Res.string.moments_contact_send), onClick = {
                confirmContact = false
                onAction(contactRequest)
            }, modifier = Modifier.fillMaxWidth(), primary = true, enabled = !busy)
            RinloDialogAction(stringResource(Res.string.nickname_cancel), onClick = { confirmContact = false },
                modifier = Modifier.fillMaxWidth())
        }
    }
}

/** The profile owns the replacement menu. Only its single-photo preview owns the editor. */
internal fun MomentsUiState.editableCover(): String? {
    val banner = profile?.bannerImageId ?: return null
    if (ownUserId.isBlank() || profile.user.userId != ownUserId) return null
    return when (val page = route) {
        is MomentsRoute.Profile -> banner.takeIf { page.userId == ownUserId }
        is MomentsRoute.Photo -> banner.takeIf { page.imageId == it && page.gallery.isEmpty() }
        else -> null
    }
}

@Composable
internal expect fun CoverMenuButton(enabled: Boolean, onReplace: () -> Unit, onRemove: () -> Unit)

@Composable
internal expect fun CoverEditButton(enabled: Boolean, onClick: () -> Unit)

@Composable
internal fun CoverActions(home: MomentsHome, banner: String) {
    val state = home.state
    val viewer = state.ownUserId
    val enabled = !state.busy && !state.inspectingMedia && state.profileDraft == null
    key(viewer, banner, state.route) {
        if (state.route is MomentsRoute.Photo) {
            var editing by remember { mutableStateOf(false) }
            CoverEditButton(enabled && !editing) { editing = true }
            if (editing) ProfileCoverEditor(home, banner) { editing = false }
        } else {
            var confirmRemove by remember { mutableStateOf(false) }
            CoverMenuButton(
                enabled = enabled,
                onReplace = { home.action(MomentsAction.PickImages(MomentsPickerTarget.BANNER, 1)) },
                onRemove = { confirmRemove = true },
            )
            RinloDialog(
                show = confirmRemove, onDismiss = { confirmRemove = false },
                title = stringResource(Res.string.moments_banner_remove_confirm),
                translucentGlass = true, scrollContent = true, dismissOnOutside = false,
            ) {
                RinloDialogAction(
                    stringResource(Res.string.group_settings_confirm_remove),
                    onClick = {
                        if (confirmRemove && enabled) {
                            confirmRemove = false
                            home.action(MomentsAction.RemoveBanner(viewer, banner))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(), enabled = enabled, destructive = true,
                )
                RinloDialogAction(
                    stringResource(Res.string.nickname_cancel), onClick = { confirmRemove = false },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
