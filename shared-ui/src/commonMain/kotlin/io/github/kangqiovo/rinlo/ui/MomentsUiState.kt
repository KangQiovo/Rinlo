package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.media.PhotoCropRegion

const val MOMENTS_ATTACHMENT_LIMIT = 9
const val MOMENTS_IMAGE_LIMIT = MOMENTS_ATTACHMENT_LIMIT
const val MOMENTS_PROFILE_BIO_LIMIT = 2000

enum class MomentsVisibility { ALL, CONTACTS, SELECTED }
enum class MomentsPickerTarget { POST, COMMENT, BANNER }
enum class MomentsActivityKind { LIKE, COMMENT, REPLY, REPOST, MENTION, MODERATION }
enum class MomentsIssue { UNAVAILABLE, APPROVAL_DENIED, APPROVAL_EXPIRED, ACCESS, INVALID, CONTENT_BLOCKED, IMAGE, BANNER, BANNER_CHANGED, MEDIA, MOTION, ATTACHMENT_LIMIT, SHARE, CONTACT_REQUEST, CONTACT_POST_UNAVAILABLE }
enum class MomentsProfileGender(val wireValue: String) { FEMALE("female"), MALE("male"), OTHER("other") }
enum class MomentsMediaKind(val wireValue: String) { IMAGE("image"), GIF("gif"), VIDEO("video") }

/** A legacy still image may only have an ID; modern attachments carry verified server metadata. */
data class MomentsMediaReference(
    val id: String,
    val kind: MomentsMediaKind,
    val contentType: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val size: Long? = null,
    val motion: Boolean = false,
)

data class MomentsIdentity(
    val userId: String,
    val nickname: String = "",
    val avatarUrl: String? = null,
    val restriction: PublicAccountRestriction? = null,
)

/** Public account notices contain no moderation reason or appeal data. */
data class PublicAccountRestriction(val deactivated: Boolean, val since: Long?, val until: Long?)

data class MomentsReference(val id: String, val author: MomentsIdentity)

data class MomentsPost(
    val id: String,
    val author: MomentsIdentity,
    val text: String,
    val createdAt: Long,
    val userAgent: String,
    val modelName: String? = null,
    val visibility: MomentsVisibility = MomentsVisibility.CONTACTS,
    val imageIds: List<String> = emptyList(),
    val liked: Boolean = false,
    val likeCount: Int = 0,
    val commentCount: Int = 0,
    val repost: MomentsReference? = null,
    val selectedUsers: Set<String> = emptySet(),
    val media: List<MomentsMediaReference> = emptyList(),
    val location: DirectLocation? = null,
    val mentionNames: Map<String, String> = emptyMap(),
    // Minimal entry on the author's profile after losing access to the original.
    val deletionOnly: Boolean = false,
    // The server's coarse region at publication, independent of the optional location attachment.
    val publishRegion: String? = null,
    val publishVpn: Boolean = false,
    val clientVersion: String? = null,
    val clientChannel: String? = null,
) {
    val attachments: List<MomentsMediaReference> get() = media.ifEmpty { imageIds.asLegacyMomentsMedia() }
    val mayRequestPostShare: Boolean get() = !deletionOnly && visibility == MomentsVisibility.ALL &&
        (text.isNotBlank() || location != null || attachments.isNotEmpty())
}

data class MomentsComment(
    val id: String,
    val author: MomentsIdentity,
    val text: String,
    val createdAt: Long,
    val imageIds: List<String> = emptyList(),
    val replyTo: MomentsReference? = null,
    val media: List<MomentsMediaReference> = emptyList(),
    val mentionNames: Map<String, String> = emptyMap(),
) {
    val attachments: List<MomentsMediaReference> get() = media.ifEmpty { imageIds.asLegacyMomentsMedia() }
}

data class MomentsProfile(
    val user: MomentsIdentity,
    val bannerImageId: String? = null,
    val bio: String? = null,
    val gender: MomentsProfileGender? = null,
    val bannerMedia: MomentsMediaReference? = null,
)

data class MomentsProfileDraft(val bio: String, val gender: MomentsProfileGender?)

fun normalizeMomentsProfileBio(value: String): String? {
    if (value.length > MOMENTS_PROFILE_BIO_LIMIT * 4) return null
    val bio = value.replace("\r\n", "\n").replace('\r', '\n')
    for (index in bio.indices) {
        val character = bio[index]
        if (character.isISOControl() && character != '\n') return null
        if (character.isHighSurrogate() && bio.getOrNull(index + 1)?.isLowSurrogate() != true) return null
        if (character.isLowSurrogate() && bio.getOrNull(index - 1)?.isHighSurrogate() != true) return null
    }
    val trimmed = bio.trim()
    return trimmed.takeIf { it.count { character -> !character.isLowSurrogate() } <= MOMENTS_PROFILE_BIO_LIMIT }
}

data class MomentsActivity(
    val id: String,
    val kind: MomentsActivityKind,
    val actor: MomentsIdentity?,
    val postId: String?,
    val commentId: String? = null,
    val createdAt: Long,
    val read: Boolean = false,
) {
    init {
        if (kind == MomentsActivityKind.MODERATION) require(actor == null && postId == null && commentId == null)
        else require(actor != null && postId != null)
    }

    val destination: MomentsRoute
        get() {
            // A removal notice stops at the inbox. It carries neither an author nor a deleted post target.
            val post = postId ?: return MomentsRoute.Activity
            return commentId?.let { MomentsRoute.Comment(post, it) } ?: MomentsRoute.Post(post)
        }
}

sealed interface MomentsRoute {
    data object Feed : MomentsRoute
    data class Compose(val repost: MomentsReference? = null) : MomentsRoute
    data class Audience(val postId: String) : MomentsRoute
    data class Post(val id: String) : MomentsRoute
    data class Comment(val postId: String, val commentId: String) : MomentsRoute
    data class Profile(val userId: String) : MomentsRoute
    data class Search(val userId: String, val query: String = "") : MomentsRoute {
        override fun toString() = "Search(redacted)"
    }
    data class Photo(
        val imageId: String,
        val shareable: Boolean = true,
        val media: MomentsMediaReference? = null,
        val mayRequestExternalShare: Boolean = true,
        val gallery: List<MomentsMediaReference> = emptyList(),
    ) : MomentsRoute
    data object Activity : MomentsRoute
    data class Share(val imageId: String, val media: MomentsMediaReference? = null) : MomentsRoute
}

fun MomentsRoute.supportsPullToRefresh(): Boolean = when (this) {
    MomentsRoute.Feed, is MomentsRoute.Profile, is MomentsRoute.Post,
    is MomentsRoute.Comment, MomentsRoute.Activity -> true
    is MomentsRoute.Search, is MomentsRoute.Compose, is MomentsRoute.Audience, is MomentsRoute.Photo, is MomentsRoute.Share -> false
}

data class MomentsPageItems<T>(
    val items: List<T> = emptyList(),
    val hasMore: Boolean = false,
    val loading: Boolean = false,
)

/** Content grants and edit instructions are local to the signed-in process. */
data class MomentsLocalMedia(
    val id: String, val kind: MomentsMediaKind, val uri: String, val crop: PhotoCropRegion? = null,
    val motion: Boolean = false, val pairedVideoUri: String? = null,
    val unavailable: Boolean = false,
    val readUntil: Long? = null,
) {
    override fun toString() = "MomentsLocalMedia(redacted)"
}

enum class MomentPublishStage { PREPARING, UPLOADING, PROCESSING, PUBLISHING, FAILED, COMPLETE }

/** Identity ties a decision to one prompt even when the next post uses the same draft key. */
class MomentDraftExit(val uploading: Boolean)
/** A local edit only. Never cache an original author's identity or the original post here. */
class SavedRepost(val sourceId: String, val note: String, val interrupted: Boolean)

/** Identity of this recovery prompt. The unreadable payload stays out of UI state. */
class DamagedDraft
enum class MomentDraftDecision { KEEP, DISCARD, RESUME }

data class MomentPublishProgress(
    val stage: MomentPublishStage, val index: Int, val count: Int,
    val sent: Long = 0, val size: Long = 0, val issue: MomentsIssue? = null,
    val processedPercent: Int? = null,
    val interrupted: Boolean = false,
) {
    val fraction: Float get() = when (stage) {
        MomentPublishStage.COMPLETE -> 1f
        else -> {
            val portion = if (size > 0) (sent.toDouble() / size).coerceIn(0.0, 1.0) else 0.0
            ((index - 1 + portion) / count.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
        }
    }
}

data class MomentsDraft(
    val text: String = "",
    val imageIds: List<String> = emptyList(),
    val visibility: MomentsVisibility = MomentsVisibility.CONTACTS,
    val selectedUsers: Set<String> = emptySet(),
    val replyTo: MomentsReference? = null,
    val media: List<MomentsMediaReference> = emptyList(),
    val location: DirectLocation? = null,
    val localMedia: List<MomentsLocalMedia> = emptyList(),
) {
    val attachments: List<MomentsMediaReference> get() = media.ifEmpty { imageIds.asLegacyMomentsMedia() }
    val attachmentCount: Int get() = localMedia.size + (if (media.isNotEmpty()) media.size else imageIds.size)

    fun reordered(ids: List<String>): MomentsDraft {
        if (ids.size != localMedia.size || ids.size > MOMENTS_ATTACHMENT_LIMIT ||
            ids.toSet() != localMedia.map { it.id }.toSet()) return this
        val items = localMedia.associateBy { it.id }
        return copy(localMedia = ids.map(items::getValue))
    }
    fun edited(id: String, crop: PhotoCropRegion?): MomentsDraft = copy(localMedia = localMedia.map {
        if (it.id == id && !it.motion && it.kind == MomentsMediaKind.IMAGE) it.copy(crop = crop) else it
    })

    fun withAttachments(ordered: List<MomentsMediaReference>): MomentsDraft {
        require(ordered.size <= MOMENTS_ATTACHMENT_LIMIT && ordered.map { it.id }.distinct().size == ordered.size)
        return copy(imageIds = ordered.filter { it.kind == MomentsMediaKind.IMAGE }.map { it.id }, media = ordered.toList())
    }
}

private fun List<String>.asLegacyMomentsMedia() = map { MomentsMediaReference(it, MomentsMediaKind.IMAGE) }

/** The SDK has queued the successful references. This is not a delivery or read receipt. */
data class MomentsShareResult(
    val requestId: String,
    val sent: Set<String>,
    val failed: Map<String, MomentsIssue>,
    val stopped: Boolean = false,
)

data class MomentsShareProgress(val requestId: String, val processed: Int, val total: Int)

/** Server preview for this editor only. Never include it in a draft or the submitted post. */
data class MomentsPublishOrigin(
    val ownerId: String,
    val region: String? = null,
    val vpn: Boolean = false,
    val loading: Boolean = false,
    val retry: (() -> Unit)? = null,
)

/** Only a coarse place name is displayable. Never accept a raw IP, URL or UA as a fallback. */
fun String?.asMomentsRegion(): String? = this?.trim()?.takeIf { name ->
    name.length in 1..80 && name.any(Char::isLetter) &&
        name.all { it.isLetter() || it.category == CharCategory.NON_SPACING_MARK || it in " -·’'" }
}

data class MomentsUiState(
    val route: MomentsRoute = MomentsRoute.Feed,
    val ownUserId: String = "",
    val feed: MomentsPageItems<MomentsPost> = MomentsPageItems(),
    val profilePosts: MomentsPageItems<MomentsPost> = MomentsPageItems(),
    val comments: MomentsPageItems<MomentsComment> = MomentsPageItems(),
    val activity: MomentsPageItems<MomentsActivity> = MomentsPageItems(),
    val post: MomentsPost? = null,
    val comment: MomentsComment? = null,
    val profile: MomentsProfile? = null,
    val profileDraft: MomentsProfileDraft? = null,
    val contacts: List<MomentsIdentity> = emptyList(),
    val directContactStates: Map<String, DirectMembership> = emptyMap(),
    val sentContactRequests: Set<String> = emptySet(),
    val postDraft: MomentsDraft = MomentsDraft(),
    val commentDraft: MomentsDraft = MomentsDraft(),
    val inspectingMedia: Boolean = false,
    val unreadCount: Int = 0,
    val busy: Boolean = false,
    val refreshing: Boolean = false,
    val issue: MomentsIssue? = null,
    val navigationDepth: Int = 0,
    val canModeratePosts: Boolean = false,
    val sharedPostId: String? = null,
    val shareResult: MomentsShareResult? = null,
    val shareProgress: MomentsShareProgress? = null,
    val publishOrigin: MomentsPublishOrigin? = null,
    val publication: MomentPublishProgress? = null,
    val savedReposts: List<SavedRepost> = emptyList(),
    val draftExit: MomentDraftExit? = null,
    val feedInitialized: Boolean = true,
    val interruptedDraft: Boolean = false,
    val manualReview: Boolean = false,
    val draftStorageFailed: Boolean = false,
    val draftBlocked: Boolean = false,
    val damagedDraft: DamagedDraft? = null,
    val temporaryDraftMedia: Boolean = false,
    /** Advances only on an accepted refresh, even when the rows are unchanged. */
    val mediaRefreshId: Long = 0L,
)

/** A draft can outlive a contact, or the directory may still be syncing.
 * Keep the saved choice intact until its owner explicitly narrows it. */
fun MomentsUiState.unavailableAudience(): Set<String> {
    if (postDraft.visibility != MomentsVisibility.SELECTED || postDraft.selectedUsers.isEmpty()) return emptySet()
    val missing = postDraft.selectedUsers.toMutableSet()
    for (contact in contacts) {
        if (contact.userId != ownUserId && contact.userId.isNotBlank()) missing.remove(contact.userId)
        if (missing.isEmpty()) break
    }
    return missing
}

fun MomentsUiState.canSubmitAudience(): Boolean =
    postDraft.visibility != MomentsVisibility.SELECTED ||
        (postDraft.selectedUsers.isNotEmpty() && unavailableAudience().isEmpty())

fun MomentsUiState.canRequestPostContact(post: MomentsPost): Boolean {
    val author = post.author.userId
    return post.visibility == MomentsVisibility.ALL && ownUserId.isNotBlank() && author != ownUserId &&
        author.startsWith('@') && ':' in author && author.substringAfter(':') == ownUserId.substringAfter(':') &&
        author !in directContactStates && author !in sentContactRequests
}

internal fun MomentsUiState.profileContactRequest(userId: String): MomentsAction.RequestPostContact? {
    if ((route as? MomentsRoute.Profile)?.userId != userId || profile?.user?.userId != userId) return null
    val source = profilePosts.items.firstOrNull { it.author.userId == userId && canRequestPostContact(it) } ?: return null
    return MomentsAction.RequestPostContact(source.id, userId, ownUserId)
}

sealed interface MomentsAction {
    data class Open(
        val route: MomentsRoute,
        val activityId: String? = null,
        val fromNotification: Boolean = false,
    ) : MomentsAction
    data object Back : MomentsAction
    data class Refresh(
        val route: MomentsRoute,
        val ownUserId: String,
        /** Returning to a tab is not a pull gesture and must not move the list. */
        val tabVisit: Boolean = false,
    ) : MomentsAction
    data class RetryAudience(val route: MomentsRoute.Audience, val ownUserId: String) : MomentsAction
    class Search(val viewer: String, val from: MomentsRoute.Search, val query: String) : MomentsAction
    data object LoadMore : MomentsAction
    data class ChangeText(
        val target: MomentsPickerTarget,
        val text: String,
        val mention: MomentsMentionEdit.Ready? = null,
    ) : MomentsAction {
        fun validFor(state: MomentsUiState): Boolean =
            mention == null || (mention.value.text == text && mention.validFor(state, target))
    }
    data class PickImages(val target: MomentsPickerTarget, val limit: Int) : MomentsAction
    data class SwipePhoto(val fromId: String, val toId: String) : MomentsAction
    data class ReorderMedia(val target: MomentsPickerTarget, val ids: List<String>) : MomentsAction
    data class EditMedia(val target: MomentsPickerTarget, val id: String, val crop: PhotoCropRegion?) : MomentsAction
    data object ReopenPublication : MomentsAction
    class ResumeRepost(val entry: SavedRepost) : MomentsAction
    class DiscardRepost(val entry: SavedRepost) : MomentsAction
    class DiscardDamagedDraft(val entry: DamagedDraft) : MomentsAction
    class ReviewDraft(val owner: String, val route: MomentsRoute.Compose, val manual: Boolean = false) : MomentsAction
    data object CancelPublication : MomentsAction
    data class ResolveDraftExit(val request: MomentDraftExit, val decision: MomentDraftDecision) : MomentsAction
    data class RemoveImage(val target: MomentsPickerTarget, val imageId: String) : MomentsAction
    data class SetVisibility(val visibility: MomentsVisibility) : MomentsAction
    data class SetLocation(val location: DirectLocation?) : MomentsAction
    data class ToggleAudience(val userId: String) : MomentsAction
    class ChangeAudience(val viewerId: String, val route: MomentsRoute, val userIds: Set<String>, val add: Boolean) : MomentsAction
    class RemoveUnavailable(val viewerId: String, val route: MomentsRoute, val userIds: Set<String>) : MomentsAction
    data object Publish : MomentsAction
    /** A changed source audience can turn a narrowing edit into a disclosure. Bind both ends. */
    class SaveAudience(post: MomentsPost, draft: MomentsDraft) : MomentsAction {
        val postId = post.id
        val viewerId = post.author.userId
        private val original = post.visibility
        private val originalUsers = post.selectedUsers
        val visibility = draft.visibility
        private val selected = draft.selectedUsers
        val added = if (visibility == MomentsVisibility.SELECTED) selected.count { it !in originalUsers } else 0
        val expandsAudience = when (visibility) {
            MomentsVisibility.ALL -> original != MomentsVisibility.ALL
            MomentsVisibility.CONTACTS -> original == MomentsVisibility.SELECTED
            MomentsVisibility.SELECTED -> original == MomentsVisibility.SELECTED && added > 0
        }

        fun matches(state: MomentsUiState): Boolean {
            val source = state.post ?: return false
            return !state.busy && viewerId.isNotBlank() && viewerId == state.ownUserId && viewerId == source.author.userId &&
                postId == (state.route as? MomentsRoute.Audience)?.postId && postId == source.id &&
                source.visibility == original && source.selectedUsers == originalUsers &&
                state.postDraft.visibility == visibility && state.postDraft.selectedUsers == selected && state.canSubmitAudience()
        }
    }
    data class DeletePost(val postId: String, val viewerId: String) : MomentsAction
    data class ModerateDeletePost(val postId: String, val viewerId: String, val authorId: String) : MomentsAction
    data class Reply(val reference: MomentsReference) : MomentsAction
    data object CancelReply : MomentsAction
    data object PublishComment : MomentsAction
    data class SetLike(val postId: String, val liked: Boolean) : MomentsAction
    data class RequestPostContact(val postId: String, val authorId: String, val viewerId: String) : MomentsAction
    class RemoveBanner(val viewerId: String, val imageId: String) : MomentsAction
    class EditBanner(val viewerId: String, val imageId: String, val crop: PhotoCropRegion) : MomentsAction
    data class EditProfile(val draft: MomentsProfileDraft?) : MomentsAction
    data object SaveProfile : MomentsAction
    data class StopShare(val requestId: String) : MomentsAction
    sealed interface ShareToContacts : MomentsAction {
        val userIds: Set<String>
        val viewerId: String
        val requestId: String
    }
    data class SendMediaToContact(
        val imageId: String,
        override val userIds: Set<String>,
        override val viewerId: String,
        override val requestId: String,
    ) : ShareToContacts
    /** Send only the authenticated post link, without copying its body, attachments or location. */
    data class SendPostToContact(
        val postId: String,
        override val userIds: Set<String>,
        override val viewerId: String,
        override val requestId: String,
    ) : ShareToContacts
}
