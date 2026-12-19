package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource

internal typealias MomentsImageLoader = suspend (imageId: String, preview: Boolean) -> ImageBitmap?
/** Memory-only lookup, scoped to the active account and current page. */
val LocalMomentsVideoCover = staticCompositionLocalOf<(String) -> ImageBitmap?> { { null } }
internal val LocalMomentsMediaRefresh = compositionLocalOf { 0L }

typealias MomentsPostShare = suspend (post: MomentsPost, caption: String, linksOnly: Boolean, isVisible: () -> Boolean) -> Boolean

internal enum class MomentsActionIcon { Like, Comments, Repost, Share, Contact, Message, Audience, Delete, Reply, Details }

@Composable
internal expect fun MomentsActionButton(
    icon: MomentsActionIcon,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    selectedState: Boolean? = null,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MomentsPostCard(
    post: MomentsPost,
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    onComments: (() -> Unit)?,
    mentionNames: Map<String, String>,
    presence: RinloPresenceStatus? = null,
    onSharePost: MomentsPostShare? = null,
) {
    val actionsEnabled = !state.busy
    val ownUserId = state.ownUserId
    val canModeratePost = state.canModeratePosts && ownUserId.isNotBlank()
    val openProfile = { userId: String -> onAction(MomentsAction.Open(MomentsRoute.Profile(userId))) }
    val colors = LocalRinloColors.current
    val canEditAudience = ownUserId.isNotBlank() && post.author.userId == ownUserId
    if (post.deletionOnly && (!canEditAudience || state.route != MomentsRoute.Profile(ownUserId))) return
    val moderating = canModeratePost && !canEditAudience
    val canDelete = canEditAudience || moderating
    val deleteLabel = if (moderating) Res.string.moments_admin_remove_post else Res.string.moments_delete_post
    var confirmDelete by remember(ownUserId, state.route, post.id, post.author.userId, moderating, canDelete,
        post.deletionOnly, post.repost?.id) {
        mutableStateOf(false)
    }
    val details = onComments?.takeUnless { post.deletionOnly }
    PostSurface(details) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MomentsAuthor(post.author, onProfile = { openProfile(post.author.userId) }, presence = presence,
                ownUserId = ownUserId)
            if (post.deletionOnly) {
                AppText(stringResource(Res.string.moments_unavailable_repost), style = RinloType.body)
                AppText(formatTimeWithSeconds(post.createdAt), style = RinloType.detail, color = colors.muted)
                MomentsActionButton(
                    MomentsActionIcon.Delete,
                    stringResource(deleteLabel),
                    onClick = { confirmDelete = true },
                    enabled = actionsEnabled,
                )
                return@Column
            }
            MomentsBody(post.text, post.attachments, mentionNames, openProfile, loadImage, onAction, details,
                compact = post.repost != null || post.location != null)
            post.location?.let { point ->
                val uri = LocalUriHandler.current
                AppSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = colors.background) {
                    AppListItem(
                        title = stringResource(Res.string.chat_location_title),
                        summary = point.coordinates,
                        leading = { ComposerToolIcon(ComposerSymbol.Location) },
                        onClick = { runCatching { uri.openUri(point.geoUri()) } },
                    )
                }
            }
            post.repost?.let { source ->
                AppSurface(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = colors.background,
                ) {
                    HandleLine(
                        stringResource(Res.string.moments_repost_author, source.author.mentionLabel()),
                        onClick = { onAction(MomentsAction.Open(MomentsRoute.Post(source.id))) },
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val model = displayDeviceModel(post.modelName, post.userAgent)
                val visibility = if (post.visibility == MomentsVisibility.ALL) null else stringResource(post.visibility.label())
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val style = RinloType.detail
                    val header = presenceLine(formatTimeWithSeconds(post.createdAt), visibility, constraints.maxWidth, style)
                    AppText(if (model.isNullOrBlank()) header else "$header\n$model", style = style, color = colors.muted)
                }
                // Use the publication snapshot even after the author changes networks.
                VpnLabeledLine(post.publishVpn) { label ->
                    val region = post.publishRegion?.takeIf { it.isNotBlank() }
                    val publication = if (post.clientVersion != null && post.clientChannel != null) {
                        stringResource(Res.string.moments_publish_client_region,
                            androidClientName(post.clientChannel, post.clientVersion),
                            region ?: stringResource(Res.string.moments_region_unknown))
                    } else {
                        region?.let { stringResource(Res.string.moments_publish_region, it) }
                            ?: stringResource(Res.string.moments_region_unknown)
                    }
                    AppText(publication, modifier = label, style = RinloType.caption, color = colors.muted)
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MomentsActionButton(
                    MomentsActionIcon.Like,
                    stringResource(if (post.liked) Res.string.moments_unlike else Res.string.moments_like, post.likeCount),
                    onClick = { onAction(MomentsAction.SetLike(post.id, !post.liked)) },
                    enabled = actionsEnabled,
                    selectedState = post.liked,
                )
                if (onComments != null) {
                    MomentsActionButton(
                        MomentsActionIcon.Comments,
                        stringResource(Res.string.moments_comment_count, post.commentCount),
                        onClick = onComments,
                    )
                }
                MomentsPostShareMenu(post, state, mentionNames, onSharePost, onAction)
                if (canEditAudience) {
                    MomentsActionButton(
                        MomentsActionIcon.Audience,
                        stringResource(Res.string.moments_visibility),
                        onClick = { onAction(MomentsAction.Open(MomentsRoute.Audience(post.id))) },
                        enabled = actionsEnabled,
                    )
                }
                if (canDelete) {
                    MomentsActionButton(
                        MomentsActionIcon.Delete,
                        stringResource(deleteLabel),
                        onClick = { confirmDelete = true },
                        enabled = actionsEnabled,
                    )
                }
            }
            if (state.sharedPostId == post.id) MomentsShareReceipt()
        }
    }
    if (canDelete) {
        RinloDialog(
            show = confirmDelete,
            onDismiss = { confirmDelete = false },
            title = stringResource(
                if (moderating) Res.string.moments_admin_remove_confirm else Res.string.moments_delete_post_confirm,
            ),
            translucentGlass = true,
            scrollContent = true,
        ) {
            val author = accountDisplayName(post.author.nickname, post.author.userId)
            val uid = visibleAccountNumber(post.author.userId)?.takeUnless { it == author }
            val byline = if (uid != null) "$author | " + stringResource(Res.string.moments_profile_account, uid) else author
            if (moderating) {
                AppText(stringResource(Res.string.moments_admin_remove_author, byline), style = RinloType.body)
            }
            AppText(
                stringResource(Res.string.admin_moment_reference, post.id, formatTimeWithSeconds(post.createdAt)),
                style = RinloType.detail, color = colors.muted,
            )
            AppText(stringResource(when {
                moderating -> Res.string.moments_admin_delete_effect
                post.repost != null || post.deletionOnly -> Res.string.moments_delete_repost_scope
                else -> Res.string.moments_delete_post_scope
            }), style = RinloType.body)
            RinloDialogAction(
                stringResource(Res.string.moments_confirm_delete),
                onClick = {
                    if (confirmDelete && actionsEnabled) {
                        confirmDelete = false
                        onAction(
                            if (moderating) MomentsAction.ModerateDeletePost(post.id, ownUserId, post.author.userId)
                            else MomentsAction.DeletePost(post.id, ownUserId),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                destructive = true,
                enabled = actionsEnabled,
            )
            RinloDialogAction(
                stringResource(Res.string.nickname_cancel),
                onClick = { confirmDelete = false },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MomentsCommentCard(
    postId: String,
    comment: MomentsComment,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    showDetailsAction: Boolean,
    ownUserId: String,
    mentionNames: Map<String, String>,
    presence: RinloPresenceStatus? = null,
) {
    val openProfile = { userId: String -> onAction(MomentsAction.Open(MomentsRoute.Profile(userId))) }
    AppCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MomentsAuthor(comment.author, onProfile = { openProfile(comment.author.userId) }, presence = presence,
                ownUserId = ownUserId)
            comment.replyTo?.let { reply ->
                HandleLine(
                    stringResource(Res.string.moments_replying, reply.author.mentionLabel()),
                    onClick = { openProfile(reply.author.userId) },
                )
            }
            MomentsBody(comment.text, comment.attachments, mentionNames, openProfile, loadImage, onAction,
                details = if (!showDetailsAction) null else ({ onAction(MomentsAction.Open(MomentsRoute.Comment(postId, comment.id))) }),
                compact = true)
            AppText(
                formatTimeWithSeconds(comment.createdAt),
                style = RinloType.caption,
                color = LocalRinloColors.current.muted,
            )
            val canReply = LocalMemberFeatures.current.canPublish
            if (showDetailsAction || canReply) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canReply) MomentsActionButton(
                    MomentsActionIcon.Reply,
                    stringResource(Res.string.moments_reply),
                    onClick = { onAction(MomentsAction.Reply(MomentsReference(comment.id, comment.author))) },
                )
                if (showDetailsAction) {
                    MomentsActionButton(
                        MomentsActionIcon.Details,
                        stringResource(Res.string.moments_comment_detail),
                        onClick = { onAction(MomentsAction.Open(MomentsRoute.Comment(postId, comment.id))) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PostSurface(open: (() -> Unit)?, content: @Composable () -> Unit) {
    AppCard(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth()) {
            // The background handles unclaimed taps. Child links, profile, actions and media keep
            // separate hit targets and accessibility nodes instead of merging the entire article.
            if (open != null) {
                val label = stringResource(Res.string.moments_post)
                Box(Modifier.matchParentSize().clickable(role = Role.Button, onClick = open)
                    .semantics { contentDescription = label })
            }
            content()
        }
    }
}

@Composable
private fun MomentsBody(
    text: String, attachments: List<MomentsMediaReference>, mentionNames: Map<String, String>,
    openProfile: (String) -> Unit, loadImage: MomentsImageLoader, onAction: (MomentsAction) -> Unit,
    details: (() -> Unit)?, compact: Boolean,
) {
    // A teaser changes only the displayed rows. Never pass a shortened post to share, repost or authorization.
    val preview = details != null
    if (text.isNotBlank()) {
        val lines = when {
            !preview -> Int.MAX_VALUE
            compact && attachments.isNotEmpty() -> 3
            compact || attachments.isNotEmpty() -> 4
            else -> 6
        }
        MomentsMentionText(text, mentionNames, previewLines = lines,
            onMore = details, onProfile = openProfile)
    }
    if (attachments.isNotEmpty()) {
        val bounds = if (!preview) Modifier else Modifier.widthIn(max = when (attachments.size) {
            1 -> 252.dp
            2 -> 348.dp
            else -> 474.dp
        })
        Box(bounds) { MomentsAttachmentGrid(attachments, loadImage, onAction, singleRow = preview) }
    }
}

@Composable
internal fun MomentsAuthor(
    author: MomentsIdentity,
    onProfile: (() -> Unit)?,
    modifier: Modifier = Modifier,
    presence: RinloPresenceStatus? = null,
    ownUserId: String,
    avatarMotion: Any? = null,
    previewAvatar: Boolean = false,
) {
    val name = accountDisplayName(author.nickname, author.userId)
    val actionModifier = if (onProfile == null) Modifier else Modifier.clickable(
        role = Role.Button, onClick = onProfile,
    )
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).then(actionModifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val avatarModifier = if (avatarMotion == null) Modifier else Modifier.pageSharedBounds(avatarMotion)
        val label = presence?.let { presenceStatusLabel(it, compact = true) }
        PresenceAvatar(presence, avatarModifier, statusLabel = label) {
            IdentityAvatar(name, location = author.avatarUrl, lookupUserId = author.userId, previewOnClick = previewAvatar)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            InlineAccountName(name, ownUserId.isNotBlank() && author.userId == ownUserId, RinloType.section,
                restriction = author.currentRestriction(presence))
            MomentsPresenceLine(label, presence?.takeIf { it.online }?.clients?.firstOrNull()?.modelName)
        }
    }
}

@Composable
internal fun InlineAccountName(name: String, isSelf: Boolean, style: TextStyle, modifier: Modifier = Modifier,
    restriction: PublicAccountRestriction? = null) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AppText(name, style = style, modifier = Modifier.weight(1f, fill = false),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (restriction != null) AccountRestrictionBadge(restriction.deactivated)
        if (isSelf) {
            val colors = LocalRinloColors.current
            AppSurface(shape = RoundedCornerShape(5.dp), color = colors.primaryContainer) {
                AppText(
                    stringResource(Res.string.tab_profile),
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    style = RinloType.caption, color = colors.onPrimaryContainer, maxLines = 1,
                )
            }
        }
    }
}

internal fun momentsMentionLabel(nickname: String?, userId: String): String {
    val name = accountDisplayName(nickname, userId).trimStart { it == '@' || it.isWhitespace() }.ifBlank {
        accountDisplayName(null, userId)
    }
    return "@$name"
}

internal fun MomentsIdentity.mentionLabel() = momentsMentionLabel(nickname, userId)

@Composable
internal fun HandleLine(text: String, onClick: () -> Unit) {
    SettingsRow(title = text, onClick = onClick)
}

@Composable
internal fun MomentsAttachmentGrid(
    attachments: List<MomentsMediaReference>,
    loadImage: MomentsImageLoader,
    onAction: (MomentsAction) -> Unit,
    onRemove: ((String) -> Unit)? = null,
    previewEnabled: Boolean = true,
    singleRow: Boolean = false,
) {
    if (attachments.isEmpty()) return
    // Limit layout and thumbnail requests only. Opening any cell must still authorize
    // the original ordered gallery, including items hidden behind the count.
    val shown = if (singleRow) attachments.take(3) else attachments
    val strip = singleRow && shown.size == 3
    val columns = when (shown.size) {
        1 -> 1
        2, 4 -> 2
        else -> 3
    }
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        shown.chunked(columns).forEachIndexed { rowIndex, row ->
            Row(
                if (strip) Modifier.fillMaxWidth().clip(shape) else Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (strip) 2.dp else 6.dp),
            ) {
                row.forEachIndexed { index, attachment ->
                    val imageId = attachment.id
                    val photoIndex = rowIndex * columns + index + 1
                    val open = {
                        onAction(MomentsAction.Open(MomentsRoute.Photo(imageId, shareable = onRemove == null,
                            media = attachment, mayRequestExternalShare = onRemove == null, gallery = attachments)))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val tile = Modifier.fillMaxWidth().aspectRatio(if (columns == 1) 1.5f else 1f)
                        MomentsAttachmentTile(
                            attachment, photoIndex, loadImage, if (strip) tile else tile.clip(shape),
                            remaining = if (photoIndex == shown.size) attachments.size - shown.size else 0,
                            previewEnabled = previewEnabled, open = open,
                        )
                        if (onRemove != null) {
                            AppButton(
                                stringResource(Res.string.moments_remove_photo, photoIndex),
                                onClick = { onRemove(imageId) },
                                modifier = Modifier.fillMaxWidth(),
                                primary = false, compact = true,
                            )
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun MomentsAttachmentTile(
    media: MomentsMediaReference, index: Int, loadImage: MomentsImageLoader, modifier: Modifier,
    remaining: Int, previewEnabled: Boolean, open: () -> Unit,
) {
    val label = when {
        remaining > 0 -> stringResource(Res.string.moments_more_media, index + remaining)
        media.kind == MomentsMediaKind.IMAGE -> stringResource(Res.string.moments_photo_number, index)
        else -> stringResource(media.kind.label())
    }
    val tile = if (previewEnabled && media.kind == MomentsMediaKind.IMAGE) {
        modifier.pageSharedBounds(MomentsAttachmentMotion(media.id))
    } else modifier
    Box(tile.clickable(enabled = previewEnabled, role = Role.Image, onClick = open)
        .semantics { contentDescription = label }) {
        // The thumbnail loader decodes a still frame for GIFs. Never ask it for a video body.
        val video = media.kind == MomentsMediaKind.VIDEO
        MomentsImageView(
            if (video) "cover:${media.id}" else media.id, label, loadImage,
            Modifier.fillMaxSize().then(if (media.motion) Modifier else Modifier.clearAndSetSemantics {}),
            clipThumbnail = false, live = media.takeIf { it.motion && previewEnabled },
            onClick = open.takeIf { media.motion && previewEnabled },
        )
        if (remaining > 0) {
            val fade = remember {
                Brush.verticalGradient(0f to Color.Transparent, .43f to Color.Transparent, 1f to Color.Black.copy(alpha = .74f))
            }
            Box(Modifier.matchParentSize().background(fade).padding(end = 8.dp, bottom = 5.dp),
                contentAlignment = Alignment.BottomEnd) {
                AppText("+$remaining", style = RinloType.section, color = Color.White, maxLines = 1)
            }
        }
        if (video) {
            val play = if (remaining > 0) Modifier.align(Alignment.TopStart).padding(6.dp).size(28.dp)
                else Modifier.align(Alignment.Center).size(36.dp)
            Box(play.background(Color.Black.copy(alpha = .48f), CircleShape), contentAlignment = Alignment.Center) {
                AppText("▶", style = RinloType.detail, color = Color.White, maxLines = 1)
            }
        } else if (media.kind == MomentsMediaKind.GIF) {
            AppText(stringResource(Res.string.moments_media_gif),
                Modifier.align(Alignment.TopStart).padding(6.dp)
                    .background(Color.Black.copy(alpha = .5f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                style = RinloType.caption, color = Color.White, maxLines = 1)
        }
    }
}

@Composable
internal fun MomentsImageView(
    imageId: String,
    label: String,
    loadImage: MomentsImageLoader,
    modifier: Modifier = Modifier,
    preview: Boolean = false,
    clipThumbnail: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    live: MomentsMediaReference? = null,
    bottomLabel: Boolean = false,
) {
    val colors = LocalRinloColors.current
    val loader by rememberUpdatedState(loadImage)
    // A grid cell may be reused for another attachment. Reset the bitmap in the
    // same composition, before a shared transition can pick up its previous frame.
    val cachedCover = if (!preview) LocalMomentsVideoCover.current else null
    val refreshId by rememberUpdatedState(LocalMomentsMediaRefresh.current)
    val result by key(imageId, preview, cachedCover) {
        // Seed the very first frame on re-entry. A hit skips both the loader queue
        // and the brief blank background before a produceState coroutine starts.
        val initial = remember { cachedCover?.invoke(imageId.removePrefix("cover:"))?.let(::MomentsImageResult) }
        produceState<MomentsImageResult?>(initial) {
            if (initial != null) return@produceState
            // A refresh may finish during a slow read. Let that read complete, and
            // retry only if it failed. Successful tiles never restart their loader.
            while (true) {
                val attempt = refreshId
                val image = try {
                    loader(imageId, preview)
                } catch (_: Exception) {
                    // A cancelled child request can be retried on resume. Leaving
                    // this composition must still stop the producer immediately.
                    currentCoroutineContext().ensureActive()
                    null
                }
                value = MomentsImageResult(image)
                if (image != null || preview) return@produceState
                snapshotFlow { refreshId }.first { it != attempt }
            }
        }
    }
    val openActions = onLongClick?.takeIf { result?.image != null }
    val original = LocalMotionLoader.current
    val canPlay = live != null && original != null
    val gesture = if (preview || canPlay || (onClick == null && openActions == null)) Modifier else Modifier.combinedClickable(
        onClick = onClick ?: {},
        onLongClick = openActions,
        onLongClickLabel = stringResource(Res.string.media_preview_actions).takeIf { openActions != null },
        role = Role.Image,
    )
    Box(
        (if (clipThumbnail) modifier.clip(RoundedCornerShape(12.dp)) else modifier)
            .background(colors.panel).then(gesture),
        contentAlignment = Alignment.Center,
    ) {
        val image = result?.image
        when {
            result == null -> DelayedPageContent { AppProgress(Modifier.size(28.dp)) }
            preview && image != null -> ZoomableMedia(
                imageId, image.width.toFloat() / image.height, onTap = onClick, onLongPress = openActions,
                motion = if (live != null && original != null) ({ original(live) }) else null,
            ) {
                Image(image, label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            image != null -> Image(image, label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else -> AppText(
                stringResource(Res.string.moments_photo_unavailable),
                style = RinloType.caption,
                color = colors.muted,
                modifier = Modifier.padding(4.dp),
            )
        }
        if (!preview && live != null && original != null) {
            MotionPhotoOverlay(live, Modifier.matchParentSize(), { original(live) },
                onClick = onClick ?: {}, actions = openActions, bottomLabel = bottomLabel)
        }
    }
}

internal fun MomentsMediaKind.label() = when (this) {
    MomentsMediaKind.IMAGE -> Res.string.moments_photo
    MomentsMediaKind.GIF -> Res.string.moments_media_gif
    MomentsMediaKind.VIDEO -> Res.string.moments_media_video
}

private data class MomentsImageResult(val image: ImageBitmap?)

internal fun MomentsVisibility.label() = when (this) {
    MomentsVisibility.ALL -> Res.string.moments_all
    MomentsVisibility.CONTACTS -> Res.string.moments_contacts
    MomentsVisibility.SELECTED -> Res.string.moments_selected
}

@Composable
internal expect fun formatTimeWithSeconds(timestamp: Long): String

@Composable
internal expect fun MomentsMentionText(
    text: String,
    mentionNames: Map<String, String>,
    previewLines: Int = Int.MAX_VALUE,
    onMore: (() -> Unit)? = null,
    onProfile: (String) -> Unit,
)
