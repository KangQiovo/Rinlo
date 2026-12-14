package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room.encrypt
import de.connect2x.trixnity.client.roomEventEncryptionServices
import de.connect2x.trixnity.client.user
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.clientserverapi.model.room.SendMessageEvent
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.MessageEventContent
import de.connect2x.trixnity.core.model.events.m.Mentions
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.FileInfo
import de.connect2x.trixnity.core.model.events.m.room.ImageInfo
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.FileBased.File
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.FileBased.Image
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.Location
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.util.AttributeKey
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first

private class ForwardAuthorizationChanged : IllegalStateException("Forward authorization is no longer available")
private class ForwardAuthorizationCheck(val allowed: suspend () -> Boolean)
private val ForwardAuthorization = AttributeKey<ForwardAuthorizationCheck>("RinloForwardAuthorization")

/** Runs inside the actual send pipeline, including an authentication-provider replay. */
internal val ForwardDispatchAuthorization = createClientPlugin("RinloForwardDispatchAuthorization") {
    on(SendingRequest) { request, _ ->
        val authorize = request.attributes.getOrNull(ForwardAuthorization) ?: return@on
        currentCoroutineContext().ensureActive()
        if (!authorize.allowed()) throw ForwardAuthorizationChanged()
        currentCoroutineContext().ensureActive()
    }
}

internal suspend fun MatrixClientServerApiBaseClient.putVerifiedForward(
    targetRoom: RoomId,
    transaction: String,
    content: MegolmEncryptedMessageEventContent,
    authorize: suspend () -> Boolean,
): MessageForwardResult {
    if (baseClient.pluginOrNull(ForwardDispatchAuthorization) == null) return MessageForwardResult.AuthorizationChanged
    return try {
        val response = request(SendMessageEvent(targetRoom, MatrixEncryptedMessage, transaction), content) {
            enforceForwardAuthorization(authorize)
            timeout { requestTimeoutMillis = 35_000L }
        }.getOrThrow()
        if (EventId.isValid(response.eventId.full)) MessageForwardResult.Accepted(response.eventId.full)
        else MessageForwardResult.Unconfirmed
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: ForwardAuthorizationChanged) {
        MessageForwardResult.AuthorizationChanged
    } catch (_: Exception) {
        MessageForwardResult.Unconfirmed
    }
}

internal fun HttpRequestBuilder.enforceForwardAuthorization(authorize: suspend () -> Boolean) {
    attributes.put(ForwardAuthorization, ForwardAuthorizationCheck(authorize))
    retry { maxRetries = 0 }
}

/** Online-only, one attempt for a single message and target. No deferred outbox write. */
internal class MatrixForwardSubmit(
    private val sdk: MatrixClient,
    private val staging: MatrixForwardStaging,
    private val files: EncryptedChatFiles,
    private val bundles: MatrixForwardBundleDelivery,
    private val stillOwned: () -> Boolean,
) {
    suspend fun send(
        operationId: String,
        sourceRoomId: RoomId,
        sourceEventId: EventId,
        targetRoomId: RoomId,
        onProgress: (Long, Long?) -> Unit,
    ): MessageForwardResult {
        val transaction = forwardTransaction(operationId, sdk.userId, sourceRoomId, sourceEventId, targetRoomId)
            ?: return MessageForwardResult.SourceUnavailable
        val source = when (val selected = staging.bundleSource(sourceRoomId, sourceEventId)) {
            is MatrixForwardBundleSource.Original -> selected.snapshot
            is MatrixForwardBundleSource.Forwarded -> return bundles.sendPreviouslyForwarded(transaction, selected, targetRoomId, onProgress)
            null -> return MessageForwardResult.SourceUnavailable
        }
        val target = staging.target(targetRoomId) ?: return MessageForwardResult.DestinationUnavailable
        val document = (source.payload as? MatrixForwardPayload.Media)?.input?.details?.isGroupDocument == true
        val profileId = (source.payload as? MatrixForwardPayload.PlainText)?.contactCard?.userId
        val contacts = staging.currentContactCards(setOfNotNull(profileId))
            ?: return MessageForwardResult.AuthorizationChanged
        val authorize = suspend {
            (!document || staging.permitsDocument(target)) && staging.authorizeDispatch(listOf(source.proof), target, contacts)
        }
        val plain = try {
            when (val payload = source.payload) {
                is MatrixForwardPayload.PlainText -> if (profileId == null) matrixChatText(payload.body, payload.aiGenerated)
                    else contacts.getValue(profileId).matrixContent(sdk.userId.domain)
                        ?: return MessageForwardResult.SourceUnavailable
                is MatrixForwardPayload.Position -> Location(body = payload.label.ifBlank { "Location" },
                    geoUri = payload.location.geoUri(), mentions = Mentions())
                is MatrixForwardPayload.Media -> {
                    if (!authorize()) return MessageForwardResult.AuthorizationChanged
                    val uploaded = files.reencryptForForward(payload.input, onProgress, authorize)
                        ?: return MessageForwardResult.TransferFailed
                    payload.newMediaContent(uploaded)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return MessageForwardResult.TransferFailed
        }
        return putForward(targetRoomId, transaction, plain, authorize)
    }

    suspend fun sendRecordMedia(
        operationId: String,
        sourceRoomId: RoomId,
        recordEventId: EventId,
        entryIndex: Int,
        targetRoomId: RoomId,
        onProgress: (Long, Long?) -> Unit,
    ): MessageForwardResult {
        val transaction = recordMediaForwardTransaction(operationId, sdk.userId, sourceRoomId, recordEventId, entryIndex, targetRoomId)
            ?: return MessageForwardResult.SourceUnavailable
        val source = staging.bundleSource(sourceRoomId, recordEventId) as? MatrixForwardBundleSource.Forwarded
            ?: return MessageForwardResult.SourceUnavailable
        val media = source.recordMediaAt(entryIndex) ?: return MessageForwardResult.SourceUnavailable
        val target = staging.target(targetRoomId) ?: return MessageForwardResult.DestinationUnavailable
        val authorize = suspend {
            (!media.details.isGroupDocument || staging.permitsDocument(target)) &&
                staging.authorizeDispatch(listOf(source.proof), target)
        }
        if (!authorize()) return MessageForwardResult.AuthorizationChanged
        var authorizationLost = false
        val input = media.asForwardInput()
        val uploaded = try {
            files.reencryptForForward(input, onProgress) {
                if (authorizationLost) false else authorize().also { authorizationLost = !it }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (authorizationLost || !stillOwned()) return MessageForwardResult.AuthorizationChanged
        if (uploaded == null || !uploaded.isFreshCopyOf(input) || !uploaded.encryptedFile.isForwardMediaFrom(sdk.userId.domain)) {
            return MessageForwardResult.TransferFailed
        }
        val payload = MatrixForwardPayload.Media(media.kind, media.caption, input, media.width, media.height, media.durationMillis, media.aiGenerated)
        return putForward(targetRoomId, transaction, payload.newMediaContent(uploaded), authorize)
    }

    private suspend fun putForward(
        targetRoomId: RoomId,
        transaction: String,
        plain: MessageEventContent,
        authorize: suspend () -> Boolean,
    ): MessageForwardResult {
        currentCoroutineContext().ensureActive()
        val encrypted = sdk.encryptForForward(targetRoomId, plain, stillOwned)
            ?: return if (stillOwned()) MessageForwardResult.DestinationUnavailable else MessageForwardResult.AuthorizationChanged
        currentCoroutineContext().ensureActive()
        return sdk.api.baseClient.putVerifiedForward(targetRoomId, transaction, encrypted, authorize)
    }
}

internal suspend fun MatrixClient.encryptForForward(
    targetRoomId: RoomId, plain: MessageEventContent, stillOwned: () -> Boolean,
): MegolmEncryptedMessageEventContent? {
    if (!stillOwned()) return null
    return try {
        if (!user.canSendEvent(targetRoomId, plain).first() || !stillOwned()) return null
        roomEventEncryptionServices.encrypt(plain, targetRoomId)?.getOrThrow() as? MegolmEncryptedMessageEventContent
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal fun MatrixForwardPayload.Media.newMediaContent(uploaded: UploadedForwardMedia): MessageEventContent {
    val details = input.details
    val body = caption.ifBlank { details.name }
    val format = mediaFormat(details.originalMedia, aiGenerated, details.isEmojiMessage && caption.isEmpty())
    return if (kind == ForwardMediaKind.Photo) {
        Image(body = body, fileName = details.name, file = uploaded.encryptedFile, mentions = Mentions(),
            format = format, formattedBody = body.takeIf { format != null },
            info = ImageInfo(width = pixelsWide, height = pixelsHigh, mimeType = details.mimeType, size = uploaded.size))
    } else {
        // The current Rinlo timeline plays GIFs, video, and voice via the encrypted m.file representation.
        File(body = body, fileName = details.name, file = uploaded.encryptedFile, mentions = Mentions(),
            format = format, formattedBody = body.takeIf { format != null },
            info = FileInfo(mimeType = details.mimeType, size = uploaded.size,
                thumbnailFile = uploaded.poster?.file, thumbnailInfo = uploaded.poster?.info))
    }
}

internal fun forwardTransaction(operationId: String, owner: UserId, sourceRoom: RoomId, sourceEvent: EventId, targetRoom: RoomId): String? {
    if (!ForwardOperationId.matches(operationId)) return null
    return forwardTransactionDigest(listOf("rinlo-forward-v1", operationId, owner.full, sourceRoom.full, sourceEvent.full, targetRoom.full))
}

internal fun mergedForwardTransaction(
    operationId: String, owner: UserId, sourceRoom: RoomId, sourceEvents: List<EventId>, targetRoom: RoomId,
): String? {
    if (!ForwardOperationId.matches(operationId) || sourceEvents.size !in 1..MatrixForwardBundleItemLimit ||
        sourceEvents.toSet().size != sourceEvents.size
    ) return null
    val roots = sourceEvents.map { it.full }.sorted()
    return forwardTransactionDigest(listOf("rinlo-forward-merged-v1", operationId, owner.full, sourceRoom.full, targetRoom.full) + roots)
}

internal fun recordMediaForwardTransaction(
    operationId: String, owner: UserId, sourceRoom: RoomId, recordEvent: EventId, entryIndex: Int, targetRoom: RoomId,
): String? {
    if (!ForwardOperationId.matches(operationId) || entryIndex !in 0 until MatrixForwardBundleItemLimit ||
        !RoomId.isValid(sourceRoom.full) || !EventId.isValid(recordEvent.full) || !RoomId.isValid(targetRoom.full)
    ) return null
    return forwardTransactionDigest(listOf(
        "rinlo-forward-record-media-v1", operationId, owner.full, sourceRoom.full, recordEvent.full,
        entryIndex.toString(), targetRoom.full,
    ))
}

private fun forwardTransactionDigest(parts: List<String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        val encoded = part.encodeToByteArray()
        // Each field uses its length followed by its length-delimited UTF-8 bytes.
        digest.update(encoded.size.toString().encodeToByteArray())
        digest.update(0)
        digest.update(encoded)
    }
    return "rinlo-forward-${digest.digest().toHexString()}"
}

private val ForwardOperationId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
