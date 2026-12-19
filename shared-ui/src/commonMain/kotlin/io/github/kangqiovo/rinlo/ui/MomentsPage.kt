package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

val LocalMomentsMediaLongPress = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal expect fun MomentsPostLayer(
    modifier: Modifier,
    bottomPadding: Dp,
    active: Boolean,
    search: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
)

@Composable
fun momentsPageTitle(route: MomentsRoute): String = stringResource(
    when (route) {
        MomentsRoute.Feed -> Res.string.moments_title
        is MomentsRoute.Compose -> if (route.repost == null) Res.string.moments_new else Res.string.moments_repost
        is MomentsRoute.Audience -> Res.string.moments_visibility
        is MomentsRoute.Post -> Res.string.moments_post
        is MomentsRoute.Comment -> Res.string.moments_comment_detail
        is MomentsRoute.Profile -> Res.string.moments_profile
        is MomentsRoute.Search -> Res.string.moments_search_title
        is MomentsRoute.Photo -> route.media?.kind?.label() ?: Res.string.moments_photo
        MomentsRoute.Activity -> Res.string.moments_activity
        is MomentsRoute.Share -> Res.string.moments_share_photo
    },
)

@Composable
fun MomentsPage(
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    loadImage: suspend (imageId: String, preview: Boolean) -> ImageBitmap?,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
    presence: RinloPresenceActions? = null,
    presenceActive: Boolean = false,
    mediaPreview: (@Composable (MomentsMediaReference) -> Unit)? = null,
    onExternalShare: (suspend (MomentsRoute.Photo) -> Boolean)? = null,
    onSharePost: MomentsPostShare? = null,
    locate: MomentsLocationLookup? = null,
    ownNickname: String? = null,
    postingActive: Boolean = true,
    onCopyAccount: ((String) -> Unit)? = null,
    loadBanner: (suspend (MomentsMediaReference) -> ByteArray?)? = null,
    onMessageContact: (() -> Unit)? = null,
    onShareContact: (() -> Unit)? = null,
    feedListState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
) {
    val features = LocalMemberFeatures.current
    if (!features.allows(state.route)) return
    state.draftExit?.let { MomentDraftExitDialog(it, onAction) }
    val searchableProfile = (state.route as? MomentsRoute.Profile)?.takeIf {
        features.moments && it.userId.isNotBlank() && state.profile?.user?.userId == it.userId
    }
    val showFloatingAction = state.ownUserId.isNotBlank() &&
        (searchableProfile != null || state.route == MomentsRoute.Feed && features.canPublish)
    // The last action must be scrollable above both the dock and the floating button.
    val listBottom = bottomPadding + if (showFloatingAction) 92.dp else 16.dp
    val padding = PaddingValues(
        start = 16.dp, end = 16.dp, top = topPadding + 12.dp, bottom = listBottom,
    )
    val publication = features.canPublish && state.publication != null
    LaunchedEffect(state.route, publication) {
        if (state.route == MomentsRoute.Feed && publication) feedListState.scrollToItem(0)
    }
    val listState = if (state.route == MomentsRoute.Feed) feedListState
    else key(state.route) { rememberLazyListState() }
    val presenceUsers = remember(state.route, state.feed.items, state.profilePosts.items, state.profile?.user?.userId,
        state.post, state.comment, state.comments.items, state.activity.items) { state.presenceUsersByRow() }
    ReportPresenceViewport(presence, presenceActive, listState, presenceUsers, topPadding, bottomPadding)
    val statuses = presence?.statuses.orEmpty()
    val mentionNames = remember(state.route, state.contacts, state.feed.items, state.profilePosts.items, state.post,
        state.comments.items, state.comment, state.activity.items, state.profile?.user, state.ownUserId, ownNickname) {
        state.loadedMentionNames(ownNickname)
    }
    val topInsetPixels = with(LocalDensity.current) { topPadding.roundToPx() }
    // Surface failures independently of the list position, including replies below a long thread.
    val currentRoute = state.route
    if (state.draftExit == null && state.profileDraft == null && !state.busy) state.issue?.let { issue ->
        val retryAudience = if (currentRoute is MomentsRoute.Audience && issue == MomentsIssue.UNAVAILABLE) {
            { onAction(MomentsAction.RetryAudience(currentRoute, state.ownUserId)) }
        } else null
        MomentsError(issue, retryAudience, selectedAudience =
            (currentRoute is MomentsRoute.Audience || currentRoute is MomentsRoute.Compose) &&
                state.postDraft.visibility == MomentsVisibility.SELECTED)
    }
    val replyTarget = state.commentDraft.replyTo?.id.takeIf { features.canPublish }
    LaunchedEffect(state.route, replyTarget) {
        if (replyTarget != null && state.post != null &&
            (state.route is MomentsRoute.Post || state.route is MomentsRoute.Comment && state.comment != null)
        ) {
            // The post section or thread header contributes two rows before the composer.
            listState.animateScrollToItem(2, -topInsetPixels)
        }
    }
    CompositionLocalProvider(
        LocalMotionLoader provides loadBanner,
        LocalMomentsMediaRefresh provides state.mediaRefreshId,
    ) {
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val profile = (state.route as? MomentsRoute.Profile)?.let { route ->
            state.profile?.takeIf { it.user.userId == route.userId }
        }
        // Let only the cover extend below the glass bar. Errors and loading stay below navigation.
        val cover = profile?.bannerImageId != null
        val viewport = (maxHeight - bottomPadding).coerceAtLeast(0.dp)
        val body = Modifier.widthIn(max = 760.dp).fillMaxWidth().fillMaxHeight()
        when (val route = state.route) {
            is MomentsRoute.Search -> key(state.ownUserId, route.userId) {
                ProfileSearchPage(route, state, onAction, loadImage, body.padding(padding), postingActive)
            }
            is MomentsRoute.Photo -> key(state.ownUserId, route.gallery, features.chat) {
                MomentsPhotoPage(route, onAction, loadImage, body, padding, mediaPreview, onExternalShare)
            }
            is MomentsRoute.Share -> MomentsSharePage(route, state, onAction, loadImage, body, padding)
            else -> {
                val arrival = state.contentArrival()
                val draftViewport = if (route is MomentsRoute.Compose) remember(listState) { DraftViewport(listState) } else null
                val trackDraft = if (draftViewport != null)
                    Modifier.onGloballyPositioned { draftViewport.viewport = it } else Modifier
                val list: @Composable () -> Unit = {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().then(arrival).then(trackDraft),
                        state = listState,
                        contentPadding = if (cover) PaddingValues(bottom = listBottom) else padding,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when (route) {
                            MomentsRoute.Feed -> momentsFeed(state, onAction, loadImage, mentionNames, statuses, onSharePost, features.canPublish)
                            is MomentsRoute.Compose -> momentsComposer(
                                route, checkNotNull(draftViewport), state, onAction, loadImage, mentionNames, locate, active = postingActive,
                            )
                            is MomentsRoute.Audience -> momentsEditAudience(route, state, onAction)
                            is MomentsRoute.Post -> momentsDiscussion(route.id, null, state, onAction, loadImage, mentionNames, statuses, onSharePost, features.canPublish)
                            is MomentsRoute.Comment -> momentsDiscussion(route.postId, route.commentId, state, onAction, loadImage, mentionNames, statuses, null, features.canPublish)
                            is MomentsRoute.Profile -> momentsProfile(route.userId, state, onAction, loadImage, mentionNames,
                                statuses, onSharePost, onCopyAccount, topPadding.takeIf { cover }, viewport, loadBanner,
                                onMessageContact.takeIf { features.chat }, onShareContact.takeIf { features.chat }, features.moments)
                            MomentsRoute.Activity -> momentsActivity(state, onAction, statuses, features.canPublish)
                            is MomentsRoute.Search, is MomentsRoute.Share, is MomentsRoute.Photo -> Unit
                        }
                    }
                }
                if (route.supportsPullToRefresh()) {
                    val refreshable: @Composable () -> Unit = {
                        AppPullToRefresh(
                            isRefreshing = state.refreshing,
                            onRefresh = { onAction(MomentsAction.Refresh(route, state.ownUserId)) },
                            modifier = Modifier.fillMaxSize(),
                            topContentPadding = topPadding,
                            canRefresh = state.ownUserId.isNotBlank() && !state.busy && !state.isPageLoading() &&
                                state.profileDraft == null,
                            content = list,
                        )
                    }
                    if (showFloatingAction) {
                        MomentsPostLayer(
                            modifier = body,
                            bottomPadding = bottomPadding,
                            active = postingActive && state.profileDraft == null && !state.busy,
                            search = searchableProfile != null,
                            onClick = {
                                val destination = searchableProfile?.let { MomentsRoute.Search(it.userId) }
                                    ?: MomentsRoute.Compose()
                                onAction(MomentsAction.Open(destination))
                            },
                            content = refreshable,
                        )
                    } else Box(body) { refreshable() }
                } else {
                    Box(body) { list() }
                }
            }
        }
    }
    }
}

// Navigation can finish before the server authorizes the requested detail. Animate
// the newly available content only, without retaining a second copy of the old list.
@Composable
private fun MomentsUiState.contentArrival(): Modifier {
    val waiting = when (val page = route) {
        is MomentsRoute.Post -> post?.id != page.id
        is MomentsRoute.Comment -> post?.id != page.postId || comment?.id != page.commentId
        is MomentsRoute.Profile -> profile?.user?.userId != page.userId
        is MomentsRoute.Audience -> post?.id != page.postId
        else -> return Modifier
    } && issue == null
    val allowed = pageMotionAllowed()
    val entry = remember(ownUserId, route) { Animatable(if (waiting) 0f else 1f) }
    LaunchedEffect(entry, waiting, allowed, issue) {
        when {
            waiting -> entry.snapTo(0f)
            !allowed || issue != null -> entry.snapTo(1f)
            entry.value < 1f -> entry.animateTo(1f, tween(190))
        }
    }
    val entering by remember(entry) { derivedStateOf { entry.value < 1f } }
    if (waiting || !allowed || issue != null || !entering) return Modifier
    return Modifier.graphicsLayer {
        alpha = 0.35f + 0.65f * entry.value
        translationY = 14.dp.toPx() * (1f - entry.value)
    }
}

// A stable key lets the lazy list distinguish a new row from scrolling an old one
// back into the viewport. Never fade out content after a deletion or loss of access.
@Composable
private fun LazyItemScope.rowMotion(fadeIn: Boolean = true): Modifier {
    if (!pageMotionAllowed()) return Modifier
    return Modifier.animateItem(
        fadeInSpec = if (fadeIn) tween(175) else null,
        placementSpec = tween(190),
        fadeOutSpec = null,
    )
}

private fun MomentsUiState.presenceUsersByRow(): Map<String, String> = buildMap {
    when (val current = route) {
        MomentsRoute.Feed -> feed.items.forEach { put("post:${it.id}", it.author.userId) }
        is MomentsRoute.Profile -> {
            profile?.user?.takeIf { it.userId == current.userId }?.let { put("profile-header", it.userId) }
            profilePosts.items.forEach { put("post:${it.id}", it.author.userId) }
        }
        is MomentsRoute.Post -> {
            post?.takeIf { it.id == current.id }?.let { put("discussion-post", it.author.userId) }
            comments.items.forEach { put("comment:${it.id}", it.author.userId) }
        }
        is MomentsRoute.Comment -> {
            comment?.takeIf { it.id == current.commentId }?.let { put("discussion-comment", it.author.userId) }
            comments.items.forEach { put("comment:${it.id}", it.author.userId) }
        }
        MomentsRoute.Activity -> activity.items.forEach { item ->
            item.actor?.let { put("activity:${item.id}", it.userId) }
        }
        else -> Unit
    }
}

private fun MomentsUiState.isPageLoading(): Boolean = when (route) {
    MomentsRoute.Feed -> feed.loading
    MomentsRoute.Activity -> activity.loading
    is MomentsRoute.Profile -> profilePosts.loading
    is MomentsRoute.Post, is MomentsRoute.Comment -> comments.loading
    else -> false
}

private fun MomentsUiState.loadedMentionNames(ownNickname: String?): Map<String, String> = buildMap {
    fun addIdentity(identity: MomentsIdentity) {
        if (identity.nickname.isNotBlank()) put(identity.userId, identity.nickname)
    }
    fun addPost(entry: MomentsPost) {
        putAll(entry.mentionNames)
        addIdentity(entry.author)
        entry.repost?.author?.let(::addIdentity)
    }
    fun addComment(entry: MomentsComment) {
        putAll(entry.mentionNames)
        addIdentity(entry.author)
        entry.replyTo?.author?.let(::addIdentity)
    }
    feed.items.forEach(::addPost)
    profilePosts.items.forEach(::addPost)
    post?.let(::addPost)
    activity.items.forEach { it.actor?.let(::addIdentity) }
    comments.items.forEach(::addComment)
    comment?.let(::addComment)
    (route as? MomentsRoute.Compose)?.repost?.author?.let(::addIdentity)
    contacts.forEach(::addIdentity)
    profile?.user?.let(::addIdentity)
    if (ownUserId.isNotBlank() && !ownNickname.isNullOrBlank()) put(ownUserId, ownNickname)
}

@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.momentsFeed(
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    mentionNames: Map<String, String>,
    statuses: Map<String, RinloPresenceStatus>,
    onSharePost: MomentsPostShare?,
    canPublish: Boolean,
) {
    item(key = "feed-actions") {
        SettingsGroup(cardModifier = rowMotion(fadeIn = false)) {
            SettingsRow(
                title = if (state.unreadCount > 0) stringResource(Res.string.moments_activity_count, state.unreadCount)
                    else stringResource(Res.string.moments_activity),
                icon = SettingsIcon.NOTIFICATIONS,
                onClick = { onAction(MomentsAction.Open(MomentsRoute.Activity)) },
            )
        }
    }
    if (canPublish) publicationRow(state, onAction)
    momentsPosts(state.feed, state, onAction, loadImage, mentionNames, statuses, onSharePost)
}

private fun LazyListScope.momentsPosts(
    page: MomentsPageItems<MomentsPost>,
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    mentionNames: Map<String, String>,
    statuses: Map<String, RinloPresenceStatus>,
    onSharePost: MomentsPostShare?,
    inset: Dp = 0.dp,
) {
    // A tab can appear one frame before the controller receives its first refresh.
    // Only a successful server response establishes an empty feed.
    val firstRead = state.route == MomentsRoute.Feed && !state.feedInitialized
    if (page.items.isEmpty() && !page.loading && state.issue == null && !firstRead) item(key = "empty-posts") {
        Box(rowMotion(state.route == MomentsRoute.Feed).padding(horizontal = inset)) {
            EmptyCollection(Res.string.moments_empty_feed)
        }
    }
    items(page.items, key = { "post:${it.id}" }) { post ->
        Box(rowMotion(state.route == MomentsRoute.Feed).padding(horizontal = inset)) {
            MomentsPostCard(
                post, state, onAction, loadImage,
                onComments = { onAction(MomentsAction.Open(MomentsRoute.Post(post.id))) },
                mentionNames = mentionNames,
                presence = statuses[post.author.userId],
                onSharePost = onSharePost,
            )
        }
    }
    pagination(page, onAction, state.refreshing, inset)
}

private fun LazyListScope.momentsDiscussion(
    postId: String,
    commentId: String?,
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    mentionNames: Map<String, String>,
    statuses: Map<String, RinloPresenceStatus>,
    onSharePost: MomentsPostShare?,
    canPublish: Boolean,
) {
    val post = state.post?.takeIf { it.id == postId }
    val thread = state.comment?.takeIf { it.id == commentId }
    if (post == null || (commentId != null && thread == null)) {
        if (state.issue == null && !state.refreshing) item(key = "discussion-loading") { AppProgress(Modifier.fillMaxWidth()) }
        return
    }
    if (thread == null) {
        item(key = "discussion-post") {
            MomentsPostCard(post, state, onAction, loadImage, null,
                mentionNames = mentionNames, presence = statuses[post.author.userId], onSharePost = onSharePost)
        }
        item(key = "discussion-heading") { AppSectionTitle(stringResource(Res.string.moments_comments)) }
    } else {
        item(key = "open-original") {
            AppButton(
                stringResource(Res.string.moments_post),
                onClick = { onAction(MomentsAction.Open(MomentsRoute.Post(postId))) },
                primary = false, compact = true,
            )
        }
        item(key = "discussion-comment") {
            MomentsCommentCard(postId, thread, onAction, loadImage, showDetailsAction = false, mentionNames = mentionNames,
                ownUserId = state.ownUserId, presence = statuses[thread.author.userId])
        }
    }
    if (canPublish) item(key = "discussion-input") { MomentsCommentInput(state, thread, onAction, loadImage, mentionNames) }
    if (state.comments.items.isEmpty() && !state.comments.loading && state.issue == null) item(key = "empty-discussion") {
        AppText(
            stringResource(if (thread == null) Res.string.moments_empty_comments else Res.string.moments_empty_replies),
            style = RinloType.detail, color = LocalRinloColors.current.muted,
        )
    }
    items(state.comments.items.filterNot { it.id == commentId }, key = { "comment:${it.id}" }) { comment ->
        Box(rowMotion(fadeIn = false)) {
            MomentsCommentCard(postId, comment, onAction, loadImage, showDetailsAction = true, mentionNames = mentionNames,
                ownUserId = state.ownUserId, presence = statuses[comment.author.userId])
        }
    }
    pagination(state.comments, onAction, state.refreshing)
}

private fun LazyListScope.momentsProfile(
    userId: String,
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    mentionNames: Map<String, String>,
    statuses: Map<String, RinloPresenceStatus>,
    onSharePost: MomentsPostShare?,
    onCopyAccount: ((String) -> Unit)?,
    coverTop: Dp?,
    viewport: Dp,
    loadBanner: (suspend (MomentsMediaReference) -> ByteArray?)?,
    onMessageContact: (() -> Unit)?,
    onShareContact: (() -> Unit)?,
    showPosts: Boolean,
) {
    val profile = state.profile?.takeIf { it.user.userId == userId }
    if (profile == null) {
        if (state.issue == null && !state.refreshing) item(key = "profile-loading") { AppProgress(Modifier.fillMaxWidth()) }
        return
    }
    // This shortcut requires an accessible public post. The normal UID/email flow
    // in Contacts remains usable with no feed access.
    val contactRequest = if (showPosts) state.profileContactRequest(userId) else null
    val requestPending = state.ownUserId.isNotBlank() && userId != state.ownUserId &&
        (userId in state.sentContactRequests || state.directContactStates[userId] == DirectMembership.WAITING)
    val inset = if (coverTop == null) 0.dp else 16.dp
    item(key = "profile-header") {
        MomentsProfileHeader(profile, userId == state.ownUserId, state.busy, onAction, loadImage, statuses[userId],
            contactRequest, requestPending, onMessageContact, onShareContact,
            onCopyAccount ?: rememberCopyDirectText(), coverTop, viewport, loadBanner)
        if (userId == state.ownUserId) {
            MomentsProfileEditor(profile, state.profileDraft, state.busy, state.issue, onAction)
        }
    }
    if (!showPosts) return
    item(key = "profile-posts-heading") {
        Box(Modifier.padding(horizontal = inset)) { AppSectionTitle(stringResource(Res.string.moments_profile_posts)) }
    }
    momentsPosts(state.profilePosts, state, onAction, loadImage, mentionNames, statuses, onSharePost, inset)
}

@Composable
private fun MomentsProfileEditor(
    profile: MomentsProfile,
    draft: MomentsProfileDraft?,
    busy: Boolean,
    issue: MomentsIssue?,
    onAction: (MomentsAction) -> Unit,
) {
    val edit = draft ?: MomentsProfileDraft(profile.bio.orEmpty(), profile.gender)
    val bioValid = remember(edit.bio) { normalizeMomentsProfileBio(edit.bio) != null }
    var previewBio by remember(profile.user.userId, draft != null) { mutableStateOf(false) }
    val dismiss = { if (!busy) onAction(MomentsAction.EditProfile(null)) }
    RinloDialog(
        show = draft != null,
        onDismiss = dismiss,
        title = stringResource(Res.string.moments_profile_edit),
        summary = stringResource(Res.string.moments_profile_public_fields),
        scrollContent = true, translucentGlass = true,
    ) {
        if (profile.bannerImageId == null) {
            RinloDialogAction(stringResource(Res.string.moments_banner_choose),
                onClick = { onAction(MomentsAction.PickImages(MomentsPickerTarget.BANNER, 1)) },
                modifier = Modifier.fillMaxWidth(), enabled = !busy)
        }
        AppField(
            value = edit.bio,
            onValueChange = { value ->
                if (value.length <= MOMENTS_PROFILE_BIO_LIMIT * 4) {
                    onAction(MomentsAction.EditProfile(edit.copy(bio = value)))
                }
            },
            label = stringResource(Res.string.moments_profile_bio),
            enabled = !busy,
            maxLines = 7,
            helper = stringResource(Res.string.moments_profile_bio_limit, MOMENTS_PROFILE_BIO_LIMIT),
            invalid = !bioValid,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
        if (edit.bio.isNotBlank() && bioValid) {
            RinloDialogAction(stringResource(if (previewBio) Res.string.moments_markdown_hide else Res.string.moments_markdown_preview),
                { previewBio = !previewBio }, modifier = Modifier.fillMaxWidth(), enabled = !busy)
            if (previewBio) MomentsMentionText(edit.bio, emptyMap()) {}
        }
        AppSectionTitle(stringResource(Res.string.moments_profile_gender))
        (listOf(null) + MomentsProfileGender.entries).forEach { option ->
            val selected = edit.gender == option
            AppListItem(
                title = stringResource(option.profileLabel()),
                summary = "",
                modifier = Modifier.semantics { this.selected = selected },
                trailing = { MomentsChoiceIndicator(selected, multiple = false) },
                onClick = if (busy) null else ({ onAction(MomentsAction.EditProfile(edit.copy(gender = option))) }),
            )
        }
        if (busy) AppProgress(Modifier.fillMaxWidth())
        if (issue == MomentsIssue.CONTENT_BLOCKED) {
            MomentsError(issue)
        } else if (issue != null) {
            OperationIssueDialog(stringResource(Res.string.moments_profile_save_error))
        }
        RinloDialogAction(
            stringResource(Res.string.moments_profile_save),
            onClick = { onAction(MomentsAction.SaveProfile) },
            modifier = Modifier.fillMaxWidth(), primary = true, enabled = bioValid && !busy,
        )
        RinloDialogAction(stringResource(Res.string.nickname_cancel), onClick = dismiss,
            modifier = Modifier.fillMaxWidth(), enabled = !busy)
    }
}

internal fun MomentsProfileGender?.profileLabel(): StringResource = when (this) {
    null -> Res.string.moments_profile_gender_unspecified
    MomentsProfileGender.FEMALE -> Res.string.moments_profile_gender_female
    MomentsProfileGender.MALE -> Res.string.moments_profile_gender_male
    MomentsProfileGender.OTHER -> Res.string.moments_profile_gender_other
}

private fun LazyListScope.momentsActivity(
    state: MomentsUiState,
    onAction: (MomentsAction) -> Unit,
    statuses: Map<String, RinloPresenceStatus>,
    canPublish: Boolean,
) {
    if (canPublish) publicationRow(state, onAction)
    if (canPublish) savedRepostRows(state, onAction)
    if (state.activity.items.isEmpty() && !state.activity.loading && state.issue == null &&
        (!canPublish || (state.publication == null && state.savedReposts.isEmpty()))) item(key = "empty-activity") {
        Box(rowMotion()) { EmptyCollection(Res.string.moments_empty_activity) }
    }
    items(state.activity.items, key = { "activity:${it.id}" }) { interaction ->
        AppCard(rowMotion().fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val actionText = stringResource(
                    when (interaction.kind) {
                        MomentsActivityKind.LIKE -> Res.string.moments_activity_like
                        MomentsActivityKind.COMMENT -> Res.string.moments_activity_comment
                        MomentsActivityKind.REPLY -> Res.string.moments_activity_reply
                        MomentsActivityKind.REPOST -> Res.string.moments_activity_repost
                        MomentsActivityKind.MENTION -> if (interaction.commentId == null) {
                            Res.string.moments_activity_mention_post
                        } else Res.string.moments_activity_mention_comment
                        MomentsActivityKind.MODERATION -> Res.string.moments_activity_moderation
                    },
                )
                val actor = interaction.actor
                if (actor == null) {
                    AppText(actionText)
                } else {
                    MomentsAuthor(
                        actor,
                        onProfile = { onAction(MomentsAction.Open(MomentsRoute.Profile(actor.userId))) },
                        ownUserId = state.ownUserId, presence = statuses[actor.userId],
                    )
                    AppButton(
                        actionText,
                        onClick = {
                            onAction(MomentsAction.Open(interaction.destination, interaction.id.takeUnless { interaction.read }))
                        },
                        primary = false, compact = true,
                    )
                }
                val createdAt = formatTimeWithSeconds(interaction.createdAt)
                AppText(
                    if (interaction.read) createdAt else "$createdAt | ${stringResource(Res.string.moments_unread)}",
                    style = RinloType.caption,
                    color = if (interaction.read) LocalRinloColors.current.muted else LocalRinloColors.current.error,
                )
            }
        }
    }
    pagination(state.activity, onAction, state.refreshing)
}

internal data class ProfileBannerMotion(val imageId: String)
internal data class MomentsAttachmentMotion(val imageId: String)

@Composable
private fun MomentsPhotoPage(
    route: MomentsRoute.Photo,
    onAction: (MomentsAction) -> Unit,
    loadImage: MomentsImageLoader,
    modifier: Modifier,
    padding: PaddingValues,
    mediaPreview: (@Composable (MomentsMediaReference) -> Unit)?,
    onExternalShare: (suspend (MomentsRoute.Photo) -> Boolean)?,
) {
    val scope = rememberCoroutineScope()
    val externalShare = onExternalShare.takeIf { route.mayRequestExternalShare }
    val canSendToChat = route.shareable && LocalMemberFeatures.current.chat
    var showActions by remember(route) { mutableStateOf(false) }
    var sharing by remember(route) { mutableStateOf(false) }
    var shareFailed by remember(route) { mutableStateOf(false) }
    val gallery = route.gallery
    val current = gallery.indexOfFirst { it.id == route.imageId && it == route.media }
    val grouped = gallery.size > 1 && current >= 0 && gallery.distinctBy { it.id }.size == gallery.size
    // The route owns the active image. The navigation key covers the whole gallery
    // so a saved pager position would otherwise override a later tap on another row.
    val pager = if (grouped) remember(gallery) { PagerState(current, pageCount = { gallery.size }) } else null
    val settled = pager == null || (!pager.isScrollInProgress && pager.settledPage == current && pager.currentPage == current)
    val copies = if (route.mayRequestExternalShare && settled) key(route) {
        LocalPreviewCopies.current?.invoke(PreviewSource.Moment(route))
    } else null
    // The editor owns its own window and decoder. Keep the pager state, not the player.
    if (copies?.editing == true) return
    val hasActions = canSendToChat || externalShare != null || copies != null
    val working = sharing || copies.working
    val menuVisible = hasActions && showActions && !working && settled
    val select = rememberPreviewSelection(menuVisible) { showActions = false }
    val longPress = {
        if (pager == null || (!pager.isScrollInProgress && pager.settledPage == current)) showActions = true
    }.takeIf { hasActions && !working }
    if (pager != null) {
        LaunchedEffect(pager.settledPage, route.imageId) {
            val selected = gallery[pager.settledPage]
            if (selected.id != route.imageId) onAction(MomentsAction.SwipePhoto(route.imageId, selected.id))
        }
    }
    Box(modifier.padding(padding), contentAlignment = Alignment.Center) {
        val preview: @Composable () -> Unit = {
            val media = route.media
            if (media != null && media.kind != MomentsMediaKind.IMAGE) {
                if (mediaPreview == null) AppText(stringResource(Res.string.file_preview_failed))
                else CompositionLocalProvider(LocalMomentsMediaLongPress provides longPress) { mediaPreview(media) }
            } else {
                MomentsImageView(
                    route.imageId,
                    stringResource(Res.string.moments_photo),
                    loadImage,
                    Modifier.fillMaxSize().pageSharedBounds(
                        if (media == null) ProfileBannerMotion(route.imageId) else MomentsAttachmentMotion(route.imageId),
                    ),
                    preview = true, clipThumbnail = false, onLongClick = longPress,
                    live = media?.takeIf { it.motion },
                )
            }
        }
        if (pager == null) preview() else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                HorizontalPager(
                    pager, Modifier.weight(1f).fillMaxWidth(), key = { gallery[it].id },
                    userScrollEnabled = !working && !showActions && !shareFailed,
                ) { index ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        // A pager may precompose an adjacent item. Only the authorized, settled
                        // destination can start a download or own a player and share actions.
                        if (index == current && pager.settledPage == index && pager.currentPage == index) {
                            preview()
                        } else if (gallery[index].kind == MomentsMediaKind.VIDEO) {
                            MomentsImageView(
                                "cover:" + gallery[index].id, stringResource(Res.string.moments_media_video),
                                loadImage, Modifier.fillMaxSize(), clipThumbnail = false,
                            )
                        } else {
                            AppText(stringResource(gallery[index].kind.label()), color = LocalRinloColors.current.muted)
                        }
                    }
                }
                AppText(stringResource(Res.string.chat_media_index, pager.currentPage + 1, gallery.size),
                    style = RinloType.caption, color = LocalRinloColors.current.muted)
            }
        }
        RinloDialog(
            placement = DialogPlacement.Bottom,
            show = menuVisible, onDismiss = { select {} }, scrollContent = true,
            title = stringResource(Res.string.media_preview_actions)) {
            if (copies != null) PreviewCopyMenu(copies, select)
            if (canSendToChat) RinloDialogAction(stringResource(Res.string.moments_share_photo), {
                select { onAction(MomentsAction.Open(MomentsRoute.Share(route.imageId, route.media))) }
            }, primary = true, modifier = Modifier.fillMaxWidth())
            if (externalShare != null) RinloDialogAction(stringResource(Res.string.media_preview_system_share), {
                select {
                    sharing = true
                    scope.launch {
                        try { shareFailed = !externalShare(route) } finally { sharing = false }
                    }
                }
            }, primary = !canSendToChat, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.nickname_cancel), { select {} }, modifier = Modifier.fillMaxWidth())
        }
        if (working) AppProgress(Modifier.size(32.dp))
        RinloDialog(
            placement = DialogPlacement.Bottom,
            show = shareFailed, onDismiss = { shareFailed = false },
            title = stringResource(Res.string.media_preview_system_share),
            summary = stringResource(Res.string.moments_external_share_error)) {
            RinloDialogAction(stringResource(Res.string.announcement_close), { shareFailed = false }, modifier = Modifier.fillMaxWidth())
        }
    }
}

private fun <T> LazyListScope.pagination(
    page: MomentsPageItems<T>,
    onAction: (MomentsAction) -> Unit,
    refreshing: Boolean,
    inset: Dp = 0.dp,
) {
    if (page.loading && !refreshing) item(key = "loading-page") { AppProgress(Modifier.fillMaxWidth()) }
    if (page.hasMore && !page.loading) item(key = "more-page") {
        AppButton(
            stringResource(Res.string.moments_load_more),
            onClick = { onAction(MomentsAction.LoadMore) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = inset), primary = false,
        )
    }
}

@Composable
private fun EmptyCollection(message: StringResource) {
    AppCard(Modifier.fillMaxWidth()) {
        AppText(stringResource(message), modifier = Modifier.padding(16.dp), color = LocalRinloColors.current.muted)
    }
}

@Composable
internal fun MomentsError(issue: MomentsIssue, onRetry: (() -> Unit)? = null, selectedAudience: Boolean = false) {
    val message = stringResource(
        when (issue) {
            MomentsIssue.UNAVAILABLE -> Res.string.moments_unavailable
            MomentsIssue.APPROVAL_DENIED -> Res.string.admin_approval_denied
            MomentsIssue.APPROVAL_EXPIRED -> Res.string.admin_approval_expired
            MomentsIssue.ACCESS -> Res.string.moments_access
            MomentsIssue.INVALID -> if (selectedAudience) Res.string.moments_check_audience else Res.string.moments_invalid
            MomentsIssue.CONTENT_BLOCKED -> Res.string.moments_content_blocked
            MomentsIssue.IMAGE -> Res.string.moments_image_error
            MomentsIssue.BANNER -> Res.string.moments_banner_error
            MomentsIssue.BANNER_CHANGED -> Res.string.moments_banner_changed
            MomentsIssue.MEDIA -> Res.string.moments_media_upload_error
            MomentsIssue.MOTION -> Res.string.motion_photo_upload_error
            MomentsIssue.ATTACHMENT_LIMIT -> Res.string.moments_attachment_limit
            MomentsIssue.SHARE -> Res.string.moments_share_error
            MomentsIssue.CONTACT_REQUEST -> Res.string.moments_contact_error
            MomentsIssue.CONTACT_POST_UNAVAILABLE -> Res.string.moments_contact_unavailable
        },
    )
    OperationIssueDialog(message, retry = onRetry)
}
