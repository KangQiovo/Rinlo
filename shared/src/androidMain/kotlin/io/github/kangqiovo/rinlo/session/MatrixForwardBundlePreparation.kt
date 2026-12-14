package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.m.room.EncryptedFile
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class ForwardBundleLabels(val author: String, val conversation: String) {
    override fun toString(): String = "ForwardBundleLabels(redacted)"
}

internal sealed interface ForwardBundlePreparationResult {
    data object SourceUnavailable : ForwardBundlePreparationResult
    data object TargetUnavailable : ForwardBundlePreparationResult
    data object AuthorizationChanged : ForwardBundlePreparationResult
    data object TransferFailed : ForwardBundlePreparationResult
    data object EntryLimit : ForwardBundlePreparationResult
    data object ByteLimit : ForwardBundlePreparationResult

    class Ready(
        val content: RoomMessageEventContent,
        val target: MatrixForwardTarget,
        private val proofs: List<MatrixForwardProof>,
        private val staging: MatrixForwardStaging,
        private val hasDocuments: Boolean,
        private val sharedContacts: Map<String, DirectContactCard>,
    ) : ForwardBundlePreparationResult {
        /** Use in the Ktor send hook immediately before each attempt with this exact target. */
        suspend fun authorizeDispatch(): Boolean =
            (!hasDocuments || staging.permitsDocument(target)) && staging.authorizeDispatch(proofs, target, sharedContacts)
        override fun toString(): String = "ForwardBundlePreparationResult.Ready(redacted)"
    }
}

/** Prepares a single, bounded envelope. Sending and acknowledging it are separate SDK operations. */
internal class MatrixForwardBundlePreparation(
    private val staging: MatrixForwardStaging,
    private val serverName: String,
    private val stillOwned: () -> Boolean,
    private val readLabels: suspend (MatrixForwardProof) -> ForwardBundleLabels?,
    private val reencrypt: suspend (MatrixForwardInputMedia, (Long, Long?) -> Unit, suspend () -> Boolean) -> UploadedForwardMedia?,
) {
    suspend fun prepare(
        sourceRoomId: RoomId,
        sourceIds: List<EventId>,
        targetRoomId: RoomId,
        onProgress: (Long, Long?) -> Unit,
    ): ForwardBundlePreparationResult = prepare(
        sourceIds, targetRoomId, onProgress,
    ) { eventId -> staging.bundleSource(sourceRoomId, eventId) }

    suspend fun preparePreviouslyForwarded(
        source: MatrixForwardBundleSource.Forwarded,
        targetRoomId: RoomId,
        onProgress: (Long, Long?) -> Unit,
    ): ForwardBundlePreparationResult = prepare(listOf(source.proof.eventId), targetRoomId, onProgress) { source }

    private suspend fun prepare(
        sourceIds: List<EventId>,
        targetRoomId: RoomId,
        onProgress: (Long, Long?) -> Unit,
        loadSource: suspend (EventId) -> MatrixForwardBundleSource?,
    ): ForwardBundlePreparationResult {
        if (!stillOwned()) return ForwardBundlePreparationResult.AuthorizationChanged
        if (sourceIds.isEmpty()) return ForwardBundlePreparationResult.SourceUnavailable
        if (sourceIds.size > MatrixForwardBundleItemLimit) return ForwardBundlePreparationResult.EntryLimit
        if (sourceIds.toSet().size != sourceIds.size) return ForwardBundlePreparationResult.SourceUnavailable
        val target = staging.target(targetRoomId) ?: return ForwardBundlePreparationResult.TargetUnavailable
        val proofs = mutableListOf<MatrixForwardProof>()
        val planned = mutableListOf<PlannedBundleEntry>()
        // Resolve the same sender's display labels once per bundle, never cache authorization.
        val labels = mutableMapOf<Pair<RoomId, UserId>, ForwardBundleLabels>()
        for (eventId in sourceIds) {
            currentCoroutineContext().ensureActive()
            if (!stillOwned()) return ForwardBundlePreparationResult.AuthorizationChanged
            val source = loadSource(eventId) ?: return ForwardBundlePreparationResult.SourceUnavailable
            val entries = when (source) {
                is MatrixForwardBundleSource.Original -> planSingle(source.snapshot, labels)?.let(::listOf)
                    ?: return ForwardBundlePreparationResult.SourceUnavailable
                is MatrixForwardBundleSource.Forwarded -> source.records.map { entry ->
                    val limit = (entry.content as? ForwardBundleContent.Media)?.let(::bundleMediaLimit)
                    PlannedBundleEntry(source.proof, entry, limit)
                }
            }
            if (planned.size + entries.size > MatrixForwardBundleItemLimit) return ForwardBundlePreparationResult.EntryLimit
            planned += entries
            proofs += source.proof
        }
        // For both original and embedded cards, only the UID is a lookup key. Never
        // propagate a source author's claim about someone else's nickname or avatar.
        val profileIds = planned.mapNotNullTo(mutableSetOf()) {
            (it.entry.content as? ForwardBundleContent.Text)?.contactCard?.userId
        }
        val sharedContacts = staging.currentContactCards(profileIds)
            ?: return ForwardBundlePreparationResult.AuthorizationChanged
        val ordered = planned.sortedBy { it.entry.sentAt }.map { it.withCurrentProfile(sharedContacts) }
        val hasDocuments = ordered.any { (it.entry.content as? ForwardBundleContent.Media)?.details?.isGroupDocument == true }
        if (hasDocuments && !staging.permitsDocument(target)) return ForwardBundlePreparationResult.AuthorizationChanged
        fun fits(includePosters: Boolean) = MatrixForwardBundleCodec.encode(
            ordered.map { it.reserveMediaDescriptor(serverName, includePosters) }, serverName,
        ) != null
        // Optional frames must not consume space needed by the selected originals or their captions.
        val includePosters = fits(true)
        if (!includePosters) {
            val hasPosters = ordered.any { (it.entry.content as? ForwardBundleContent.Media)?.poster != null }
            if (!hasPosters || !fits(false)) return ForwardBundlePreparationResult.ByteLimit
        }
        if (!staging.authorizeDispatch(proofs, target)) return ForwardBundlePreparationResult.AuthorizationChanged

        val result = mutableListOf<ForwardBundleEntry>()
        var transferredBytes = 0L
        for (item in ordered) {
            currentCoroutineContext().ensureActive()
            if (!stillOwned()) return ForwardBundlePreparationResult.AuthorizationChanged
            val media = item.entry.content as? ForwardBundleContent.Media
            if (media == null) {
                result += item.entry
                continue
            }
            if (!staging.authorizeDispatch(listOf(item.proof), target)) return ForwardBundlePreparationResult.AuthorizationChanged
            val source = media.asForwardInput(checkNotNull(item.attachmentLimit))
            val input = if (includePosters || source.poster == null) source
                else MatrixForwardInputMedia(source.encryptedFile, source.details, source.byteLimit)
            var authorizationLost = false
            val uploaded = try {
                reencrypt(input, { bytes, _ -> onProgress(transferredBytes + bytes, null) }) {
                    if (authorizationLost) false else (stillOwned() && staging.authorizeDispatch(listOf(item.proof), target))
                        .also { authorizationLost = !it }
                }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            currentCoroutineContext().ensureActive()
            if (authorizationLost || !stillOwned()) return ForwardBundlePreparationResult.AuthorizationChanged
            if (uploaded == null || !uploaded.isFreshCopyOf(source) || (!includePosters && uploaded.poster != null)) {
                return ForwardBundlePreparationResult.TransferFailed
            }
            transferredBytes += uploaded.size
            result += item.entry.withMedia(media, uploaded.encryptedFile, uploaded.size, uploaded.poster)
        }
        val content = MatrixForwardBundleCodec.encode(result, serverName) ?: return ForwardBundlePreparationResult.ByteLimit
        if (!stillOwned()) return ForwardBundlePreparationResult.AuthorizationChanged
        return ForwardBundlePreparationResult.Ready(content, target, proofs.toList(), staging, hasDocuments, sharedContacts)
    }

    private suspend fun planSingle(
        snapshot: MatrixForwardSnapshot,
        labelsBySender: MutableMap<Pair<RoomId, UserId>, ForwardBundleLabels>,
    ): PlannedBundleEntry? {
        val proof = snapshot.proof
        val labels = labelsBySender.getOrPut(proof.roomId to proof.sender) { readLabels(proof) ?: return null }
        val author = forwardBundleLabel(labels.author) ?: return null
        val conversation = forwardBundleLabel(labels.conversation) ?: return null
        val content = when (val source = snapshot.payload) {
            is MatrixForwardPayload.PlainText -> ForwardBundleContent.Text(source.body, source.aiGenerated, source.contactCard)
            is MatrixForwardPayload.Position -> ForwardBundleContent.Position(source.label, source.location)
            is MatrixForwardPayload.Media -> ForwardBundleContent.Media(
                source.kind, source.caption, source.input.details, source.input.encryptedFile,
                source.pixelsWide, source.pixelsHigh, source.durationMillis, source.input.poster, source.aiGenerated,
            )
        }
        val byteLimit = (snapshot.payload as? MatrixForwardPayload.Media)?.input?.byteLimit
        return PlannedBundleEntry(proof, ForwardBundleEntry(author, conversation, proof.sentAt, content), byteLimit)
    }
}

private class PlannedBundleEntry(val proof: MatrixForwardProof, val entry: ForwardBundleEntry, val attachmentLimit: Long?) {
    fun withCurrentProfile(cards: Map<String, DirectContactCard>): PlannedBundleEntry {
        val id = (entry.content as? ForwardBundleContent.Text)?.contactCard?.userId ?: return this
        val card = cards.getValue(id)
        val current = ForwardBundleContent.Text(card.nickname, contactCard = card)
        return PlannedBundleEntry(proof, ForwardBundleEntry(entry.author, entry.conversation, entry.sentAt, current), null)
    }

    fun reserveMediaDescriptor(serverName: String, includePosters: Boolean): ForwardBundleEntry {
        val media = entry.content as? ForwardBundleContent.Media ?: return entry
        val maximumUrl = "mxc://$serverName/" + "x".repeat(255)
        val poster = media.poster?.takeIf { includePosters }?.let {
            VideoPoster(it.file.copy(url = "mxc://$serverName/" + "y".repeat(255)), it.info, it.size)
        }
        return entry.withMedia(media, media.encryptedFile.copy(url = maximumUrl),
            media.details.size ?: checkNotNull(attachmentLimit), poster)
    }
}

private fun bundleMediaLimit(media: ForwardBundleContent.Media): Long =
    if (media.kind == ForwardMediaKind.Photo) ChatImageLimit.toLong() else ChatFileLimit

internal fun MatrixForwardBundleSource.Forwarded.recordMediaAt(entryIndex: Int): ForwardBundleContent.Media? =
    records.getOrNull(entryIndex)?.content as? ForwardBundleContent.Media

internal fun ForwardBundleContent.Media.asForwardInput(byteLimit: Long = bundleMediaLimit(this)): MatrixForwardInputMedia =
    MatrixForwardInputMedia(encryptedFile, details, byteLimit, poster)

private fun ForwardBundleEntry.withMedia(
    media: ForwardBundleContent.Media,
    file: EncryptedFile,
    size: Long,
    poster: VideoPoster?,
): ForwardBundleEntry = ForwardBundleEntry(author, conversation, sentAt, ForwardBundleContent.Media(
    media.kind, media.caption, media.details.copy(size = size), file, media.width, media.height, media.durationMillis, poster, media.aiGenerated,
))

internal fun UploadedForwardMedia.isFreshCopyOf(source: MatrixForwardInputMedia): Boolean {
    if (size !in 0..source.byteLimit || source.details.size?.let { it != size } == true ||
        !encryptedFile.independentOf(source.encryptedFile)
    ) return false
    val previous = source.poster ?: return poster == null
    if (!encryptedFile.independentOf(previous.file)) return false
    val frame = poster ?: return true
    return frame.info == previous.info && frame.size == previous.size &&
        frame.file.independentOf(previous.file) && frame.file.independentOf(source.encryptedFile) &&
        frame.file.independentOf(encryptedFile)
}

private fun EncryptedFile.independentOf(other: EncryptedFile): Boolean =
    url != other.url && key.key != other.key.key && initialisationVector != other.initialisationVector
