package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.clientserverapi.client.RoomApiClient
import de.connect2x.trixnity.clientserverapi.client.getStateEvent
import de.connect2x.trixnity.clientserverapi.client.getStateEventContent
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent
import de.connect2x.trixnity.core.model.events.m.RelatesTo
import de.connect2x.trixnity.core.model.events.m.room.EncryptedFile
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptionEventContent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.FileBased
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.Location
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.TextBased.Text
import de.connect2x.trixnity.core.model.keys.EncryptionAlgorithm
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import io.github.kangqiovo.rinlo.chat.MomentsMediaLink
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal sealed interface MatrixForwardAudience {
    data class Direct(val peer: UserId) : MatrixForwardAudience {
        override fun toString(): String = "MatrixForwardAudience.Direct(redacted)"
    }
    data object Group : MatrixForwardAudience
}

internal class MatrixForwardTarget(val roomId: RoomId, val audience: MatrixForwardAudience) {
    override fun toString(): String = "MatrixForwardTarget(redacted)"
}

internal class MatrixForwardProof(
    val roomId: RoomId,
    val eventId: EventId,
    val sender: UserId,
    val sentAt: Long,
    val audience: MatrixForwardAudience,
    private val ciphertext: MegolmEncryptedMessageEventContent,
) {
    fun matches(event: RoomEvent<*>?): Boolean = event is RoomEvent.MessageEvent<*> && event.roomId == roomId &&
        event.id == eventId && event.sender == sender && event.originTimestamp == sentAt &&
        event.unsigned?.redactedBecause == null && event.content == ciphertext

    override fun toString(): String = "MatrixForwardProof(redacted)"
}

internal class MatrixForwardSnapshot(val proof: MatrixForwardProof, val payload: MatrixForwardPayload) {
    override fun toString(): String = "MatrixForwardSnapshot(redacted)"
}

internal sealed class MatrixForwardBundleSource(val proof: MatrixForwardProof) {
    class Original(val snapshot: MatrixForwardSnapshot) : MatrixForwardBundleSource(snapshot.proof)
    class Forwarded(proof: MatrixForwardProof, val records: List<ForwardBundleEntry>) : MatrixForwardBundleSource(proof)

    final override fun toString(): String = "MatrixForwardBundleSource(redacted)"
}

internal enum class ForwardMediaKind { Photo, Gif, Video, Audio, File }

/** The source descriptor is for verified reading. It never becomes a target-room attachment. */
internal class MatrixForwardInputMedia(
    val encryptedFile: EncryptedFile,
    val details: ChatFileDetails,
    val byteLimit: Long,
    val poster: VideoPoster? = null,
) {
    override fun toString(): String = "MatrixForwardInputMedia(redacted)"
}

internal sealed class MatrixForwardPayload {
    class PlainText(
        val body: String, val aiGenerated: Boolean = false, val contactCard: DirectContactCard? = null,
    ) : MatrixForwardPayload()
    class Position(val label: String, val location: DirectLocation) : MatrixForwardPayload()
    class Media(
        val kind: ForwardMediaKind,
        val caption: String,
        val input: MatrixForwardInputMedia,
        val pixelsWide: Int? = null,
        val pixelsHigh: Int? = null,
        val durationMillis: Long? = null,
        val aiGenerated: Boolean = false,
    ) : MatrixForwardPayload()

    final override fun toString(): String = "MatrixForwardPayload(redacted)"
}

/**
 * One instance per authenticated Matrix SDK owner. It reads authorized sources and makes a final
 * online check before the existing Megolm-only transport can dispatch a guarded transaction.
 * It does not store selections, keys or plaintext on disk and does not queue or send events.
 */
internal class MatrixForwardStaging(
    private val api: RoomApiClient,
    private val ownId: UserId,
    private val currentOwner: () -> Boolean,
    private val loadAudience: suspend (RoomId) -> MatrixForwardAudience?,
    private val readDecrypted: suspend (RoomId, EventId) -> TimelineEvent?,
    private val visible: (MatrixForwardProof) -> Boolean = { true },
    private val mayUploadDocument: suspend (RoomId) -> Boolean = { false },
    private val resolveCards: suspend (Set<String>) -> Map<String, DirectContactCard>? = { null },
) {
    suspend fun permitsDocument(target: MatrixForwardTarget): Boolean =
        target.audience != MatrixForwardAudience.Group || withOwner { mayUploadDocument(target.roomId) } == true

    suspend fun currentContactCards(ids: Set<String>): Map<String, DirectContactCard>? = withOwner {
        if (ids.isEmpty()) return@withOwner emptyMap()
        resolveCards(ids)?.takeIf { cards ->
            cards.keys == ids && cards.all { (id, card) -> card.userId == id && card.isValidCard(ownId.domain) }
        }
    }

    /** A fresh card has no source event. Check the destination and exact confirmed profile at dispatch. */
    suspend fun authorizeContactDispatch(target: MatrixForwardTarget, card: DirectContactCard): Boolean =
        withOwner {
            RoomId.isValid(target.roomId.full) && loadAudience(target.roomId) == target.audience &&
                canUseOnline(target.roomId, target.audience) &&
                currentContactCards(setOf(card.userId))?.get(card.userId) == card
        } == true

    suspend fun source(roomId: RoomId, eventId: EventId): MatrixForwardSnapshot? = withOwner {
        val source = validatedSource(roomId, eventId) ?: return@withOwner null
        val payload = source.content.forwardPayload(ownId.domain) ?: return@withOwner null
        MatrixForwardSnapshot(source.proof, payload)
    }

    suspend fun bundleSource(roomId: RoomId, eventId: EventId): MatrixForwardBundleSource? = withOwner {
        val source = validatedSource(roomId, eventId) ?: return@withOwner null
        val records = MatrixForwardBundleCodec.decode(source.content, ownId.domain)
        if (records != null) return@withOwner MatrixForwardBundleSource.Forwarded(source.proof, records)
        val payload = source.content.forwardPayload(ownId.domain) ?: return@withOwner null
        MatrixForwardBundleSource.Original(MatrixForwardSnapshot(source.proof, payload))
    }

    suspend fun target(roomId: RoomId): MatrixForwardTarget? = withOwner {
        if (!RoomId.isValid(roomId.full)) return@withOwner null
        loadAudience(roomId)?.let { MatrixForwardTarget(roomId, it) }
    }

    private suspend fun validatedSource(roomId: RoomId, eventId: EventId): ValidatedMatrixForwardSource? {
        if (!RoomId.isValid(roomId.full) || !EventId.isValid(eventId.full)) return null
        val audience = loadAudience(roomId) ?: return null
        val item = readDecrypted(roomId, eventId) ?: return null
        return validateMatrixForwardSource(roomId, eventId, item, ownId, audience)?.takeIf { visible(it.proof) }
    }

    /** Invoke afresh for each transmission attempt, after attachments are staged. */
    suspend fun authorizeDispatch(
        sources: List<MatrixForwardProof>, target: MatrixForwardTarget,
        sharedContacts: Map<String, DirectContactCard> = emptyMap(),
    ): Boolean =
        withOwner {
            if (sources.isEmpty() || !RoomId.isValid(target.roomId.full)) return@withOwner false
            val expectedRooms = mutableMapOf(target.roomId to target.audience)
            for (source in sources) {
                if (!RoomId.isValid(source.roomId.full) || !EventId.isValid(source.eventId.full) ||
                    !source.audience.includes(ownId, source.sender) || !visible(source)
                ) return@withOwner false
                val previous = expectedRooms.putIfAbsent(source.roomId, source.audience)
                if (previous != null && previous != source.audience) return@withOwner false
            }
            val allowed = verifyAll(expectedRooms.entries) { (room, audience) ->
                loadAudience(room) == audience && canUseOnline(room, audience)
            }
            allowed && verifyAll(sources) { source ->
                source.matches(api.getEvent(source.roomId, source.eventId).getOrThrow())
            } && (sharedContacts.isEmpty() || currentContactCards(sharedContacts.keys) == sharedContacts) && sources.all(visible)
        } == true

    // Only independent read-only checks may overlap. No proof is reused between attempts.
    private suspend fun <T> verifyAll(items: Collection<T>, verify: suspend (T) -> Boolean): Boolean {
        if (items.size == 1) return currentOwner() && verify(items.first())
        for (group in items.chunked(4)) {
            val valid = coroutineScope {
                group.map { item -> async { currentOwner() && verify(item) } }.awaitAll().all { it }
            }
            if (!valid || !currentOwner()) return false
        }
        return true
    }

    private suspend fun canUseOnline(roomId: RoomId, audience: MatrixForwardAudience): Boolean {
        val membership = api.getStateEvent<MemberEventContent>(roomId, ownId.full).getOrThrow()
        if (membership !is RoomEvent.StateEvent<*> || membership.roomId != roomId || membership.stateKey != ownId.full ||
            membership.content.membership != Membership.JOIN
        ) return false
        if (api.getStateEventContent<EncryptionEventContent>(roomId).getOrThrow().algorithm != EncryptionAlgorithm.Megolm) {
            return false
        }
        if (audience is MatrixForwardAudience.Direct) {
            if (audience.peer.domain != ownId.domain) return false
            val members = api.getMembers(roomId, notMembership = Membership.LEAVE).getOrThrow()
            val expected = setOf(ownId.full, audience.peer.full)
            val joined = members.filter { it.content.membership == Membership.JOIN }.mapTo(mutableSetOf()) { it.stateKey }
            if (joined != expected || members.any { it.roomId != roomId ||
                    it.content.membership == Membership.INVITE && it.stateKey !in expected
                }
            ) return false
        }
        return true
    }

    private suspend inline fun <T> withOwner(action: () -> T?): T? = try {
        if (currentOwner()) action().takeIf { currentOwner() } else null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal fun normalizeMatrixForwardSource(
    roomId: RoomId,
    eventId: EventId,
    item: TimelineEvent,
    ownId: UserId,
    audience: MatrixForwardAudience,
): MatrixForwardSnapshot? {
    val source = validateMatrixForwardSource(roomId, eventId, item, ownId, audience) ?: return null
    val payload = source.content.forwardPayload(ownId.domain) ?: return null
    return MatrixForwardSnapshot(source.proof, payload)
}

private class ValidatedMatrixForwardSource(val proof: MatrixForwardProof, val content: RoomMessageEventContent) {
    override fun toString(): String = "ValidatedMatrixForwardSource(redacted)"
}

private fun validateMatrixForwardSource(
    roomId: RoomId,
    eventId: EventId,
    item: TimelineEvent,
    ownId: UserId,
    audience: MatrixForwardAudience,
): ValidatedMatrixForwardSource? {
    val event = item.event as? RoomEvent.MessageEvent<*> ?: return null
    val ciphertext = event.content as? MegolmEncryptedMessageEventContent ?: return null
    if (event.roomId != roomId || event.id != eventId || event.originTimestamp <= 0 ||
        event.unsigned?.redactedBecause != null || !audience.includes(ownId, event.sender)
    ) return null
    val content = item.content?.getOrNull() as? RoomMessageEventContent ?: return null
    return ValidatedMatrixForwardSource(MatrixForwardProof(roomId, eventId, event.sender, event.originTimestamp, audience, ciphertext), content)
}

private fun MatrixForwardAudience.includes(own: UserId, sender: UserId): Boolean = when (this) {
    is MatrixForwardAudience.Direct -> peer.domain == own.domain && (sender == own || sender == peer)
    MatrixForwardAudience.Group -> sender.domain == own.domain
}

private fun RoomMessageEventContent.forwardPayload(serverName: String): MatrixForwardPayload? {
    if (externalUrl != null) return null
    if (this is Text && isForwardBundle) return null
    if (this is Text && format == ContactCardFormat) {
        val card = contactCard(serverName) ?: return null
        return MatrixForwardPayload.PlainText(card.nickname, contactCard = card)
    }
    val cleanBody = if (this is Text) visibleBody() else body.withoutForwardReplyFallback(relatesTo)
    if (cleanBody.encodeToByteArray().size > ForwardTextLimit || MomentsMediaLink.parse(cleanBody) != null) return null
    return when (this) {
        is Text -> cleanBody.takeIf(String::isNotBlank)?.let { MatrixForwardPayload.PlainText(it, aiAttributed) }
        is Location -> DirectLocation.fromGeoUri(geoUri)?.let { MatrixForwardPayload.Position(cleanBody, it) }
        is FileBased.Image, is FileBased.File, is FileBased.Audio, is FileBased.Video ->
            forwardMedia(serverName, cleanBody)
        else -> null
    }
}

private fun FileBased.forwardMedia(serverName: String, cleanBody: String): MatrixForwardPayload.Media? {
    val plaintextThumbnail = when (this) {
        is FileBased.Image -> info?.thumbnailUrl
        is FileBased.File -> info?.thumbnailUrl
        is FileBased.Video -> info?.thumbnailUrl
        else -> null
    }
    if (url != null || plaintextThumbnail != null) return null
    val descriptor = file?.takeIf { it.isForwardMediaFrom(serverName) } ?: return null
    val name = safeChatFileName(fileName ?: cleanBody)
    val mime = safeChatMimeType(info?.mimeType)
    val kind = when {
        mime.equals("image/gif", ignoreCase = true) -> ForwardMediaKind.Gif
        this is FileBased.Image -> ForwardMediaKind.Photo
        this is FileBased.Audio || mime.startsWith("audio/", ignoreCase = true) -> ForwardMediaKind.Audio
        this is FileBased.Video || mime.startsWith("video/", ignoreCase = true) -> ForwardMediaKind.Video
        else -> ForwardMediaKind.File
    }
    val maximum = if (this is FileBased.Image) ChatImageLimit.toLong() else ChatFileLimit
    val size = info?.size
    if (size != null && (size !in 0L..maximum || size == 0L && kind != ForwardMediaKind.File)) return null
    val poster = (this as? FileBased.File)?.videoPoster(serverName)
    val details = ChatFileDetails(name, mime, size,
        isEmojiMessage = this is FileBased.File && chatFileDetails()?.isEmojiMessage == true)
    val original = sentAsOriginal && (kind == ForwardMediaKind.Photo || kind == ForwardMediaKind.Video || details.visualMedia)
    val input = MatrixForwardInputMedia(descriptor, details.copy(originalMedia = original), maximum, poster)
    val caption = cleanBody.takeIf { fileName != null && it != fileName }.orEmpty()
    val aiCaption = aiAttributed && caption.isNotBlank()
    return when (this) {
        is FileBased.Image -> MatrixForwardPayload.Media(kind, caption, input,
            info?.width?.takeIf { it > 0 }, info?.height?.takeIf { it > 0 }, aiGenerated = aiCaption)
        is FileBased.Video -> MatrixForwardPayload.Media(kind, caption, input,
            info?.width?.takeIf { it > 0 }, info?.height?.takeIf { it > 0 }, info?.duration?.takeIf { it >= 0 }, aiGenerated = aiCaption)
        is FileBased.Audio -> MatrixForwardPayload.Media(kind, caption, input, durationMillis = info?.duration?.takeIf { it >= 0 }, aiGenerated = aiCaption)
        else -> MatrixForwardPayload.Media(kind, caption, input, aiGenerated = aiCaption)
    }
}

internal fun EncryptedFile.isForwardMediaFrom(serverName: String): Boolean {
    val prefix = "mxc://$serverName/"
    if (!url.startsWith(prefix) || !MediaId.matches(url.removePrefix(prefix)) || version != "v2" ||
        key.algorithm != "A256CTR" || key.keyType != "oct" || "decrypt" !in key.keyOperations
    ) return false
    return key.key.hasBase64Bytes(Base64.getUrlDecoder(), 32) &&
        initialisationVector.hasBase64Bytes(Base64.getDecoder(), 16) &&
        hashes["sha256"]?.hasBase64Bytes(Base64.getDecoder(), 32) == true
}

private fun String.hasBase64Bytes(decoder: Base64.Decoder, length: Int): Boolean {
    if (this.length > (length + 2) / 3 * 4) return false
    val decoded = try { decoder.decode(this) } catch (_: IllegalArgumentException) { return false }
    return (decoded.size == length).also { decoded.fill(0) }
}

/** Preserve the authored body while leaving source-room reply fallback and relation IDs behind. */
internal fun String.withoutForwardReplyFallback(relatesTo: RelatesTo?): String {
    // Rinlo stores just a relation. A user-authored Markdown quote must survive direct
    // rendering and re-forwarding. Legacy Matrix reply fallbacks begin with an MXID.
    if (relatesTo?.replyTo == null || !startsWith("> <@") && !startsWith("> * <@")) return this
    var offset = 0
    while (startsWith("> ", offset) || startsWith(">\n", offset) || startsWith(">\r\n", offset)) {
        val newline = indexOf('\n', startIndex = offset)
        if (newline < 0) return ""
        offset = newline + 1
    }
    if (startsWith("\r\n", offset)) offset += 2 else if (startsWith("\n", offset)) offset++
    return substring(offset)
}

internal const val ForwardTextLimit = 16_384
private val MediaId = Regex("[A-Za-z0-9_-]{1,255}")
