package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiClient
import de.connect2x.trixnity.clientserverapi.model.media.Media
import de.connect2x.trixnity.core.model.ProfileField
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.utils.toByteArray
import de.connect2x.trixnity.utils.toByteArrayFlow
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.isPendingDirectInvitation
import io.github.kangqiovo.rinlo.chat.samePendingInvitation
import io.ktor.http.ContentType
import io.ktor.utils.io.ByteReadChannel
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.MultipartReader
import okio.Buffer

internal const val PROFILE_AVATAR_LIMIT = 1024 * 1024L
private const val MIME_OVERHEAD_LIMIT = 16 * 1024L
private val mediaIdShape = Regex("[A-Za-z0-9_-]{1,255}")

internal fun isLocalAvatarMedia(raw: String, domain: String): Boolean {
    val prefix = "mxc://$domain/"
    return raw.startsWith(prefix) && mediaIdShape.matches(raw.substring(prefix.length))
}

/** Profile pictures are account metadata. This API is deliberately separate from encrypted room media. */
internal class MatrixProfileAvatar(private val api: MatrixClientServerApiClient, private val ownId: UserId) {
    /** Stripped membership is a snapshot from invite time. Read both current fields in one request. */
    suspend fun invitationProfile(room: DirectRoom, current: suspend (RoomId) -> DirectRoom?): DirectRoom {
        if (!room.isPendingDirectInvitation || !RoomId.isValid(room.id) || !UserId.isValid(room.peerId)) return room
        val peer = UserId(room.peerId)
        // Newer Matrix room IDs have no server suffix. Reject foreign legacy room IDs as well.
        if (peer == ownId || peer.domain != ownId.domain ||
            room.id.substringAfter(':', ownId.domain) != ownId.domain
        ) return room

        val roomId = RoomId(room.id)
        if (current(roomId)?.samePendingInvitation(room) != true) return room
        currentCoroutineContext().ensureActive()
        val profile = api.user.getProfile(peer).getOrElse { failure ->
            if (failure is CancellationException) throw failure
            currentCoroutineContext().ensureActive()
            return room
        }
        currentCoroutineContext().ensureActive()
        if (current(roomId)?.samePendingInvitation(room) != true) return room

        val rawName = profile[ProfileField.DisplayName]?.value
        val name = rawName?.trim()?.takeIf {
            it.isNotEmpty() && it.length <= 80 && it.none { char -> char.isISOControl() } && !UserId.isValid(it)
        }
        val avatar = profile[ProfileField.AvatarUrl]?.value
        // A successful empty profile is valid after the only field (the avatar) was deleted.
        // An invalid media URL or an unrecognizable response is not a deletion.
        if (!avatar.isNullOrBlank() && !isLocalMedia(avatar)) return room
        if (name == null && avatar == null && profile.size > 0 && rawName?.isBlank() != true) return room
        return room.copy(
            label = name ?: room.label,
            peerAvatarUrl = avatar?.takeUnless(String::isBlank),
            peerProfileKnown = true,
        )
    }

    suspend fun location(rawUserId: String): String? {
        require(UserId.isValid(rawUserId))
        val user = UserId(rawUserId)
        require(user.domain == ownId.domain)
        return api.user.getProfile(user).getOrThrow()[ProfileField.AvatarUrl]?.value?.takeIf(::isLocalMedia)
    }

    suspend fun replace(jpeg: ByteArray): String {
        val mxc = upload(jpeg)
        api.user.setProfileField(ownId, ProfileField.AvatarUrl(mxc)).getOrThrow()
        return mxc
    }

    suspend fun upload(jpeg: ByteArray): String {
        require(jpeg.size in 4..PROFILE_AVATAR_LIMIT && jpeg[0] == 0xff.toByte() && jpeg[1] == 0xd8.toByte())
        val media = Media(ByteReadChannel(jpeg), jpeg.size.toLong(), ContentType.Image.JPEG, null)
        val mxc = api.media.upload(media, timeout = 20.seconds).getOrThrow().contentUri
        check(isLocalMedia(mxc))
        return mxc
    }

    suspend fun clear() {
        api.user.deleteProfileField(ownId, ProfileField.AvatarUrl).getOrThrow()
    }

    suspend fun download(mxc: String): ByteArray? {
        if (!isLocalMedia(mxc)) return null
        val requestLimit = PROFILE_AVATAR_LIMIT + MIME_OVERHEAD_LIMIT
        return api.media.download(mxc, timeout = 15.seconds, maxSize = requestLimit) { media ->
            val type = checkNotNull(media.contentType)
            when {
                type.contentType.equals("image", ignoreCase = true) ->
                    media.content.toByteArrayFlow().toByteArray(PROFILE_AVATAR_LIMIT)
                type.match(ContentType.MultiPart.Mixed) -> {
                    // Trixnity 5.10.1 exposes the envelope, including the metadata part.
                    val boundary = checkNotNull(type.parameter("boundary"))
                    require(boundary.length in 1..70)
                    val envelope = checkNotNull(media.content.toByteArrayFlow().toByteArray(requestLimit))
                    readImagePart(envelope, boundary)
                }
                else -> error("Unsupported profile media type")
            }
        }.getOrThrow()
    }

    private fun readImagePart(envelope: ByteArray, boundary: String): ByteArray =
        MultipartReader(Buffer().write(envelope), boundary).use { parts ->
            checkNotNull(parts.nextPart()).use { metadata ->
                val mime = ContentType.parse(checkNotNull(metadata.headers["Content-Type"]))
                check(mime.match(ContentType.Application.Json))
            }
            val photo = checkNotNull(parts.nextPart()).use { image ->
                val mime = ContentType.parse(checkNotNull(image.headers["Content-Type"]))
                check(mime.contentType.equals("image", ignoreCase = true))
                check(!image.body.request(PROFILE_AVATAR_LIMIT + 1))
                image.body.readByteArray()
            }
            check(parts.nextPart() == null)
            photo
        }

    internal fun isLocalMedia(raw: String): Boolean = isLocalAvatarMedia(raw, ownId.domain)
}
