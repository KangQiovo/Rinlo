package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.events.m.room.FileInfo
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.FileBased.File as MatrixFile
import io.github.kangqiovo.rinlo.chat.ForwardedMediaKind
import io.github.kangqiovo.rinlo.chat.ForwardedRecord
import io.github.kangqiovo.rinlo.chat.ForwardedRecordContent
import io.github.kangqiovo.rinlo.chat.ForwardedRecordEntry
import io.github.kangqiovo.rinlo.chat.MergedForwardFailure
import io.github.kangqiovo.rinlo.chat.MergedForwardResult
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class MatrixForwardBundleDelivery(
    private val sdk: MatrixClient,
    private val preparation: MatrixForwardBundlePreparation,
    private val stillOwned: () -> Boolean,
) {
    suspend fun send(
        operationId: String,
        sourceRoomId: RoomId,
        sourceEventIds: List<EventId>,
        targetRoomId: RoomId,
        onProgress: (Long, Long?) -> Unit,
    ): MergedForwardResult {
        if (sourceEventIds.size > MatrixForwardBundleItemLimit) return reject(MergedForwardFailure.ENTRY_LIMIT)
        val transaction = mergedForwardTransaction(operationId, sdk.userId, sourceRoomId, sourceEventIds, targetRoomId)
            ?: return reject(MergedForwardFailure.SOURCE_UNAVAILABLE)
        return sendPrepared(transaction, preparation.prepare(sourceRoomId, sourceEventIds.sortedBy { it.full }, targetRoomId, onProgress))
    }

    suspend fun sendPreviouslyForwarded(
        individualTransaction: String,
        source: MatrixForwardBundleSource.Forwarded,
        targetRoomId: RoomId,
        onProgress: (Long, Long?) -> Unit,
    ): MessageForwardResult {
        val prepared = preparation.preparePreviouslyForwarded(source, targetRoomId, onProgress)
        return when (val response = sendPrepared(individualTransaction, prepared)) {
            is MergedForwardResult.Accepted -> MessageForwardResult.Accepted(response.eventId)
            is MergedForwardResult.Rejected -> when (response.reason) {
                MergedForwardFailure.SOURCE_UNAVAILABLE -> MessageForwardResult.SourceUnavailable
                MergedForwardFailure.DESTINATION_UNAVAILABLE -> MessageForwardResult.DestinationUnavailable
                MergedForwardFailure.AUTHORIZATION_CHANGED -> MessageForwardResult.AuthorizationChanged
                MergedForwardFailure.TRANSFER_FAILED, MergedForwardFailure.ENTRY_LIMIT,
                MergedForwardFailure.BYTE_LIMIT -> MessageForwardResult.TransferFailed
                MergedForwardFailure.UNCONFIRMED -> MessageForwardResult.Unconfirmed
            }
        }
    }

    private suspend fun sendPrepared(transaction: String, prepared: ForwardBundlePreparationResult): MergedForwardResult {
        val ready = when (prepared) {
            is ForwardBundlePreparationResult.Ready -> prepared
            ForwardBundlePreparationResult.SourceUnavailable -> return reject(MergedForwardFailure.SOURCE_UNAVAILABLE)
            ForwardBundlePreparationResult.TargetUnavailable -> return reject(MergedForwardFailure.DESTINATION_UNAVAILABLE)
            ForwardBundlePreparationResult.AuthorizationChanged -> return reject(MergedForwardFailure.AUTHORIZATION_CHANGED)
            ForwardBundlePreparationResult.TransferFailed -> return reject(MergedForwardFailure.TRANSFER_FAILED)
            ForwardBundlePreparationResult.EntryLimit -> return reject(MergedForwardFailure.ENTRY_LIMIT)
            ForwardBundlePreparationResult.ByteLimit -> return reject(MergedForwardFailure.BYTE_LIMIT)
        }
        currentCoroutineContext().ensureActive()
        if (!stillOwned()) return reject(MergedForwardFailure.AUTHORIZATION_CHANGED)
        val cipher = sdk.encryptForForward(ready.target.roomId, ready.content, stillOwned)
            ?: return reject(if (stillOwned()) MergedForwardFailure.DESTINATION_UNAVAILABLE else MergedForwardFailure.AUTHORIZATION_CHANGED)
        currentCoroutineContext().ensureActive()
        return when (val response = sdk.api.baseClient.putVerifiedForward(ready.target.roomId, transaction, cipher, ready::authorizeDispatch)) {
            is MessageForwardResult.Accepted -> MergedForwardResult.Accepted(response.eventId)
            MessageForwardResult.SourceUnavailable -> reject(MergedForwardFailure.SOURCE_UNAVAILABLE)
            MessageForwardResult.DestinationUnavailable -> reject(MergedForwardFailure.DESTINATION_UNAVAILABLE)
            MessageForwardResult.AuthorizationChanged -> reject(MergedForwardFailure.AUTHORIZATION_CHANGED)
            MessageForwardResult.TransferFailed -> reject(MergedForwardFailure.TRANSFER_FAILED)
            MessageForwardResult.Unconfirmed -> reject(MergedForwardFailure.UNCONFIRMED)
        }
    }

    private fun reject(reason: MergedForwardFailure): MergedForwardResult = MergedForwardResult.Rejected(reason)
}

/** Project only exact records that have already passed the current room's checks. */
internal fun List<ForwardBundleEntry>.toForwardedRecord(): ForwardedRecord = ForwardedRecord(mapIndexed { index, entry ->
    val content = when (val source = entry.content) {
        is ForwardBundleContent.Text -> ForwardedRecordContent.Text(source.body, source.aiGenerated, source.contactCard)
        is ForwardBundleContent.Position -> ForwardedRecordContent.Position(source.label, source.location)
        is ForwardBundleContent.Media -> ForwardedRecordContent.Media(
            when (source.kind) {
                ForwardMediaKind.Photo -> ForwardedMediaKind.PHOTO
                ForwardMediaKind.Gif -> ForwardedMediaKind.GIF
                ForwardMediaKind.Video -> ForwardedMediaKind.VIDEO
                ForwardMediaKind.Audio -> ForwardedMediaKind.AUDIO
                ForwardMediaKind.File -> ForwardedMediaKind.FILE
            }, source.caption, source.details, source.width, source.height, source.durationMillis, source.aiGenerated,
        )
    }
    ForwardedRecordEntry(index, entry.author, entry.conversation, entry.sentAt, content)
})

internal fun ForwardBundleContent.Media.toDownloadFile() = MatrixFile(
    body = caption.ifBlank { details.name }, fileName = details.name, file = encryptedFile,
    info = FileInfo(mimeType = details.mimeType, size = details.size,
        thumbnailFile = poster?.file, thumbnailInfo = poster?.info),
)
