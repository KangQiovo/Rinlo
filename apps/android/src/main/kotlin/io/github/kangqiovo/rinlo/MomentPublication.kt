package io.github.kangqiovo.rinlo

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.kangqiovo.rinlo.media.isLivePhotoPair
import io.github.kangqiovo.rinlo.media.readPickedMotionPhoto
import io.github.kangqiovo.rinlo.media.isPickedMotionPhoto
import android.os.SystemClock
import io.github.kangqiovo.rinlo.session.MOMENTS_GIF_LIMIT_BYTES
import io.github.kangqiovo.rinlo.session.MOMENTS_VIDEO_LIMIT_BYTES
import io.github.kangqiovo.rinlo.session.MomentUploadControl
import io.github.kangqiovo.rinlo.ui.*
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Keep the timer independent of the feed composition and never clear a subsequent upload. */
internal fun CoroutineScope.showMomentPublicationSuccess(state: MutableStateFlow<MomentsUiState>, count: Int) = launch {
    state.update { it.copy(publication = MomentPublishProgress(MomentPublishStage.COMPLETE, count, count, 1, 1)) }
    delay(3_000L)
    state.update { if (it.publication?.stage == MomentPublishStage.COMPLETE) it.copy(publication = null) else it }
}

/** Some document providers omit a MIME, especially for the MOV half of an Apple Live Photo.
 * This is only a picker hint. The movie track and still are validated before upload. */
internal fun momentPickerType(reported: String?, name: String): String? {
    val type = reported?.substringBefore(';')?.trim()?.lowercase()
    if (!type.isNullOrEmpty() && type != "application/octet-stream" && type != "*/*" &&
        type != "image/*" && type != "video/*") return type
    val inferred = when (name.substringAfterLast('.', "").lowercase()) {
        "heic", "heif" -> "image/heif"
        "jpg", "jpeg" -> "image/jpeg"
        "avif" -> "image/avif"
        "webp" -> "image/webp"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "mov" -> "video/quicktime"
        "mp4" -> "video/mp4"
        else -> null
    }
    return when {
        type == "image/*" && inferred?.startsWith("image/") != true -> type
        type == "video/*" && inferred?.startsWith("video/") != true -> type
        else -> inferred
    }
}

/** Read only bounded image candidates, one at a time. Keep URIs, never bytes, in the draft. */
internal suspend fun inspectMomentsSelection(app: Context, selected: List<Uri>): List<MomentsLocalMedia> =
    withContext(Dispatchers.IO) {
        require(selected.size in 1..2 * MOMENTS_ATTACHMENT_LIMIT)
        val resolver = app.contentResolver
        require(selected.all { it.scheme == "content" && !it.authority.isNullOrBlank() })
        val names = selected.associateWith { uri ->
            try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }.orEmpty()
            } catch (_: RuntimeException) { "" }
        }
        val mediaTypes = names.mapValues { (uri, name) -> momentPickerType(resolver.getType(uri), name) }
        val pairs = mutableMapOf<Uri, Uri>()
        for ((cover, name) in names) {
            val video = names.entries.singleOrNull { isLivePhotoPair(name, it.value) } ?: continue
            if (names.values.count { isLivePhotoPair(it, video.value) } != 1 ||
                mediaTypes[cover]?.startsWith("image/") != true ||
                mediaTypes[video.key]?.startsWith("video/") != true) continue
            val probe = readPickedMotionPhoto(app, cover, video.key) ?: continue
            probe.fill(0)
            pairs[cover] = video.key
        }
        selected.filterNot { it in pairs.values }.map { uri ->
            currentCoroutineContext().ensureActive()
            require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
            val type = mediaTypes[uri]
            val kind = when {
                type == "image/gif" -> MomentsMediaKind.GIF
                type == "video/mp4" -> MomentsMediaKind.VIDEO
                type?.startsWith("image/") == true -> MomentsMediaKind.IMAGE
                else -> throw MomentsRequestFailure(MomentsIssue.MEDIA)
            }
            if (kind != MomentsMediaKind.IMAGE) {
                val limit = if (kind == MomentsMediaKind.VIDEO) MOMENTS_VIDEO_LIMIT_BYTES else MOMENTS_GIF_LIMIT_BYTES
                val size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                require(size != null && size != 0L && size <= limit)
            }
            val companion = pairs[uri]
            val motion = companion != null || kind == MomentsMediaKind.IMAGE &&
                type !in setOf("image/png", "image/webp") && isPickedMotionPhoto(app, uri)
            MomentsLocalMedia(UUID.randomUUID().toString(), kind, uri.toString(),
                motion = motion, pairedVideoUri = companion?.toString())
        }
    }

/** Keep the local order even after a partial retry. Never replace an editable item with a server ID. */
internal class DraftMediaUploads(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private data class Receipt(
        val item: MomentsLocalMedia, val media: MomentsMediaReference, val at: Long,
        val optimized: Boolean = false,
    ) {
        // Pending media lives for one hour on the gateway. Leave five minutes for the final POST.
        fun freshAt(time: Long) = time - at in 0 until 55 * 60_000L
    }
    private val uploaded = linkedMapOf<String, Receipt>()
    private var generation = 0L
    fun clear() { generation++; uploaded.clear() }
    fun discard(draft: MomentsDraft) = draft.localMedia.forEach { uploaded.remove(it.id) }

    suspend fun prepare(
        draft: MomentsDraft, context: Context, api: MomentsApi, update: (MomentPublishProgress) -> Unit,
    ): MomentsDraft = assemble(draft, update, { item, progress ->
        uploadPickedMoment(context, api, Uri.parse(item.uri), false, item.crop, progress, item.motion, item.pairedVideoUri?.let(Uri::parse))
    }, api::processVideo)

    suspend fun assemble(
        draft: MomentsDraft, update: (MomentPublishProgress) -> Unit,
        upload: suspend (MomentsLocalMedia, (Long, Long) -> Unit) -> MomentsMediaReference,
        optimize: suspend (MomentsMediaReference, (Int?) -> Unit) -> MomentsMediaReference,
    ): MomentsDraft {
        if (draft.localMedia.isEmpty()) return draft
        require(draft.attachmentCount <= MOMENTS_ATTACHMENT_LIMIT)
        val batch = generation
        val count = draft.localMedia.size
        val task = currentCoroutineContext()
        val control = task[MomentUploadControl]
        suspend fun active() {
            control?.checkpoint()
            task.ensureActive()
            check(generation == batch)
        }
        suspend fun prepareItem(index: Int): Receipt {
            val item = draft.localMedia[index]
            active()
            val step = MomentPublishProgress(MomentPublishStage.PREPARING, index + 1, count)
            update(step)
            active()
            val existing = uploaded[item.id]?.takeIf { it.item == item && it.freshAt(now()) }
            val receipt = existing ?: run {
                var last = -1L
                val result = upload(item) { sent, size ->
                    if (control?.running != false && size > 0 && (sent == size || last < 0 || now() - last >= 120L)) {
                        last = now()
                        update(step.copy(stage = MomentPublishStage.UPLOADING, sent = sent.coerceIn(0, size), size = size))
                    }
                }
                // A pause can outlive the uploaded file. Resuming does not renew its lifetime.
                val receivedAt = now()
                active()
                if (result.kind != item.kind) throw MomentsRequestFailure(MomentsIssue.MEDIA)
                if (item.id !in uploaded && uploaded.size >= 3 * MOMENTS_ATTACHMENT_LIMIT) {
                    uploaded.remove(uploaded.keys.first())
                }
                Receipt(item, result, receivedAt).also { uploaded[item.id] = it }
            }
            val source = receipt.media
            // Only pending video IDs may be optimized. On a lost POST response the
            // original may already be attached, so reuse the confirmed metadata.
            if (source.kind != MomentsMediaKind.VIDEO || receipt.optimized) return receipt
            val processing = step.copy(stage = MomentPublishStage.PROCESSING, size = 1, sent = 1)
            update(processing)
            active()
            if (!receipt.freshAt(now())) return receipt
            val result = try {
                optimize(source) {
                    if (control?.running != false) update(processing.copy(processedPercent = it))
                }
            } catch (failure: MomentsRequestFailure) {
                // A cached video can expire while waiting for a transcode slot. The
                // gateway rejects an expired pending ID with 400 on the next poll.
                if (failure.status == 400 && !receipt.freshAt(now())) return receipt
                throw failure
            }
            active()
            check(result.id == source.id && result.kind == source.kind)
            return receipt.copy(media = result, optimized = true).also {
                if (uploaded[item.id] === receipt) uploaded[item.id] = it
            }
        }

        val receipts = draft.localMedia.indices.map { prepareItem(it) }.toMutableList()
        // A later video may take long enough for an earlier receipt to expire. Give each
        // item at most one renewal, oldest first, without changing the user's order.
        for (index in receipts.indices.sortedBy { receipts[it].at }) {
            active()
            if (!receipts[index].freshAt(now())) receipts[index] = prepareItem(index)
        }
        active()
        val submittingAt = now()
        if (receipts.any { !it.freshAt(submittingAt) }) {
            throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
        }
        return draft.copy(localMedia = emptyList()).withAttachments(draft.attachments + receipts.map { it.media })
    }
}
