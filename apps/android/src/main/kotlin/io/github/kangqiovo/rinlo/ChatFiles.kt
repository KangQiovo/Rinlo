package io.github.kangqiovo.rinlo

import android.app.Application
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.LruCache
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.content.FileProvider
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.chat.DirectChatUiState
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.chat.ForwardedMediaKind
import io.github.kangqiovo.rinlo.chat.ForwardedRecordContent
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.ChatImageLimit
import io.github.kangqiovo.rinlo.session.ExternalShareDispatch
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.media.isPickedMotionPhoto
import io.github.kangqiovo.rinlo.session.inspectChatFile
import io.github.kangqiovo.rinlo.ui.ChatAttachmentQueueAction
import io.github.kangqiovo.rinlo.ui.ChatFileDraftUiState
import io.github.kangqiovo.rinlo.ui.ChatFileProgressUiState
import io.github.kangqiovo.rinlo.ui.ChatPosterCache
import io.github.kangqiovo.rinlo.ui.ChatShareTargetsUiState
import io.github.kangqiovo.rinlo.ui.ChatVoicePlayback
import io.github.kangqiovo.rinlo.ui.ChatVoiceTranscripts
import io.github.kangqiovo.rinlo.ui.VoiceTranscriptKey
import io.github.kangqiovo.rinlo.ui.InlineFileRequest
import io.github.kangqiovo.rinlo.ui.MOMENTS_ATTACHMENT_LIMIT
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun chatFileExternalIntent(uri: Uri, name: String, mime: String, view: Boolean): Intent {
    val intent = if (view) Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
    else Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
    return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
        clipData = ClipData.newRawUri(name, uri)
    }
}

internal enum class ChatFileFeedback { Unavailable, Downloaded, DownloadFailed, DownloadCancelled, NoViewer, TooManyFiles, QueueChanged, EmojiStill }

internal data class ChatFileReference(
    val roomId: String,
    val eventId: String,
    val details: ChatFileDetails,
    val receivedPhoto: Boolean = false,
    val forwardedEntry: Int? = null,
) {
    val historyCopy: Boolean get() = eventId.startsWith("history:")

    fun belongsTo(room: String?, record: String?): Boolean =
        roomId == room && record == eventId.takeIf { forwardedEntry != null }

    override fun toString() = "ChatFileReference()"
}

/** Navigation on the main thread races the verified stream opening its destination on IO. */
internal class ChatSaveGate {
    private enum class Phase { Waiting, Writing, Cancelled }
    private val phase = AtomicReference(Phase.Waiting)
    val cancelled: Boolean get() = phase.get() == Phase.Cancelled
    fun cancel(): Boolean = phase.compareAndSet(Phase.Waiting, Phase.Cancelled)
    fun beginWrite(): Boolean = phase.compareAndSet(Phase.Waiting, Phase.Writing)
}

/** Only the latest selection on this page may finish resolving an entry or launch another app. */
internal class ChatFileSelection(private val scope: CoroutineScope) {
    private var pending: Job? = null
    private var disposed = false

    fun cancel() {
        pending?.cancel()
    }

    fun dispose() {
        disposed = true
        cancel()
    }

    fun select(action: suspend () -> Unit) {
        if (disposed) return
        val previous = pending
        previous?.cancel()
        pending = scope.launch {
            previous?.join()
            action()
        }
    }
}

internal data class ChatFilePreviewState(
    val reference: ChatFileReference,
    val file: File? = null,
    val format: ChatFileFormat? = null,
    val failed: Boolean = false,
) {
    override fun toString() = "ChatFilePreviewState(ready=${format != null}, failed=$failed)"
}

/** For a private preview file only. Never replay a write to a user-selected destination.
 * Losing the network cancels the pending read and permits one local lookup. Reconnecting
 * must not start playback after the user has already seen a failure. */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun readPrivateChatMedia(
    offline: StateFlow<Boolean>,
    read: suspend (cacheOnly: Boolean) -> Boolean,
): Boolean {
    suspend fun attempt(cacheOnly: Boolean): Boolean = try {
        read(cacheOnly)
    } catch (_: CancellationException) {
        // A nested SDK timeout must not leave mapLatest waiting forever for a route change.
        currentCoroutineContext().ensureActive()
        false
    }
    if (offline.value) return attempt(true)
    return offline.transformWhile { cacheOnly ->
        emit(cacheOnly)
        !cacheOnly
    }.mapLatest { attempt(it) }.first()
}

internal class ChatFiles(
    private val context: Application,
    private val hostScope: CoroutineScope,
    private val chat: StateFlow<DirectChatUiState>,
    private val mediaOffline: StateFlow<Boolean>,
) {
    private class Owner(val session: AndroidMatrixSession, hostScope: CoroutineScope, visible: (ChatFileReference) -> Boolean) {
        val job = SupervisorJob(hostScope.coroutineContext[Job])
        val scope = CoroutineScope(hostScope.coroutineContext + job)
        val receivedFileCache = ReceivedFileCache()
        @Volatile var autoTranscribe = false
        val drafts = mutableMapOf<String, FileDraft>()
        val pendingQueueChanges = mutableSetOf<Pair<String, String>>()
        val decodedPosters = ChatPosterCache(visible)
        // Frame data never leaves the current account. All reads, evictions and copies run on Main.
        val coverKeys = mutableStateMapOf<ChatFileReference, Any>()
        val covers = object : LruCache<ChatFileReference, ByteArray>(2 * 1024 * 1024) {
            override fun sizeOf(key: ChatFileReference, value: ByteArray) = maxOf(64 * 1024, value.size)
            override fun entryRemoved(evicted: Boolean, key: ChatFileReference, oldValue: ByteArray, newValue: ByteArray?) {
                oldValue.fill(0)
                if (newValue == null) coverKeys.remove(key)
            }
        }

        // Only draft and in-flight transaction previews live here.
        val pending = object : LruCache<InlineFileRequest, ByteArray>(InlineImageLimit) {
            override fun sizeOf(key: InlineFileRequest, value: ByteArray) = value.size
            override fun entryRemoved(evicted: Boolean, key: InlineFileRequest, oldValue: ByteArray, newValue: ByteArray?) {
                oldValue.fill(0)
            }
        }
    }

    private sealed interface ShareSource { val details: ChatFileDetails }
    private sealed interface FileDraft {
        val details: ChatFileDetails
        val revision: Long
        fun clear() {}
    }
    private inner class FileSource(
        val uri: Uri, override val details: ChatFileDetails, val queue: ChatMediaQueue? = null,
    ) : FileDraft {
        val crop = queue?.current?.crop
        val live = queue?.current?.takeIf { it.motion }
        override val revision = ++sequence
    }
    private inner class ExternalFile(uri: Uri, override val details: ChatFileDetails) : ShareSource {
        val source = ExternalShareSource(context.cacheDir, details.size) { cancellation ->
            context.contentResolver.openAssetFileDescriptor(uri, "r", cancellation)?.let { descriptor ->
                try {
                    descriptor.createInputStream()
                } catch (failure: Exception) {
                    descriptor.close()
                    throw failure
                }
            }
        }
        private var inspected = false
        private var poster: ByteArray? = null

        suspend fun cover(snapshot: ExternalShareSnapshot): ByteArray? {
            if (details.isVideo && !inspected) {
                poster = chatVideoCover(context, null, shared = snapshot)
                inspected = true
            }
            return poster
        }

        fun release() {
            source.close()
            poster?.fill(0)
            poster = null
        }
    }
    private inner class Animation(val bytes: ByteArray, override val details: ChatFileDetails) : FileDraft {
        override val revision = ++sequence
        override fun clear() = bytes.fill(0)
    }
    private class SharedText(val text: String) : ShareSource {
        override val details = ChatFileDetails(text, "text/plain", null)
    }
    private class ReceivedSource(val reference: ChatFileReference) : ShareSource {
        override val details: ChatFileDetails get() = reference.details
    }

    private class PendingShare(val id: Long, val files: List<ShareSource>) {
        val forwarding = files.singleOrNull() is ReceivedSource
        val operationId = UUID.randomUUID().toString()
        val initial = ChatShareTargetsUiState(id, files.map { it.details.name }, forwarding = forwarding,
            sharedText = files.singleOrNull() is SharedText)
        val external = if (forwarding) null else ExternalShareBatch(initial)
        var job: Job? = null
        fun release() {
            files.forEach { if (it is ExternalFile) it.release() }
        }
    }

    private class SharedCopy(val reference: ChatFileReference?, val grants: List<Pair<File, Uri>>) {
        var expiry: Job? = null
    }

    private class Download(val owner: Owner, val reference: ChatFileReference) {
        val gate = ChatSaveGate()
        var job: Job? = null
        var operation: Long? = null
    }

    private val previewDirectory = File(context.cacheDir, "rinlo-file-preview")
    private val mediaPreparation = ChatMediaPreparation(context)
    private val saveProgressNotice = ChatSaveProgressNotice(context)
    @Volatile private var owner: Owner? = null
    val inbox = ShareInbox()
    @Volatile private var stagedShare: PendingShare? = null
    private var stagingShare: Job? = null
    private var previewJob: Job? = null
    private var voiceJob: Job? = null
    private val voiceState = MutableStateFlow<Pair<ChatFileReference, ChatVoicePlayback>?>(null)
    val inlineVoice = voiceState.asStateFlow()
    private val transcriber = ChatVoiceTranscriber(context)
    private val transcriptState = MutableStateFlow<VoiceTranscriptController?>(null)
    val voiceTranscripts: StateFlow<ChatVoiceTranscripts?> = transcriptState.asStateFlow()
    private val voicePlayer = ChatVoicePrivatePlayer(context) { state ->
        voiceState.value = voiceState.value?.first?.takeUnless { state == ChatVoicePlayback.IDLE }?.let { it to state }
    }
    private var sharedCopy: SharedCopy? = null
    private var sharingCopy: Deferred<Intent?>? = null
    private var pendingDownload: Download? = null
    private var runningDownload: Download? = null
    // The same request must still own the viewer, even if a newer preview was opened and closed.
    @Volatile private var previewDownload: Download? = null
    private var transferId = 0L
    @Volatile private var activeTransfer = 0L
    private var sequence = 0L
    private val storageCleanup = hostScope.launch(Dispatchers.IO) {
        runCatching { transcriber.cleanupReceived() }
        mediaPreparation.cleanupExpiredGifFiles()
        val prefixes = listOf("rinlo-view-", "rinlo-send-", "rinlo-forward-")
        val momentsPartial = Regex("\\.rinlo-moment-[0-9]{1,24}\\.partial")
        previewDirectory.listFiles()?.filter { file ->
            file.isFile && (prefixes.any { file.name.startsWith(it) } || momentsPartial.matches(file.name))
        }
            ?.forEach { it.delete() }
    }

    private val mutableDraft = MutableStateFlow<ChatFileDraftUiState?>(null)
    private val mutableProgress = MutableStateFlow<ChatFileProgressUiState?>(null)
    private val mutableUploads = MutableStateFlow<Map<String, ChatFileProgressUiState>>(emptyMap())
    private val mutableShares = MutableStateFlow<ChatShareTargetsUiState?>(null)
    private val mutablePreview = MutableStateFlow<ChatFilePreviewState?>(null)
    private val mutableFeedback = MutableSharedFlow<ChatFileFeedback>(extraBufferCapacity = 4)
    val draft = mutableDraft.asStateFlow()
    val progress = mutableProgress.asStateFlow()
    val uploads = mutableUploads.asStateFlow()
    val shares = mutableShares.asStateFlow()
    val preview = mutablePreview.asStateFlow()
    val feedback = mutableFeedback.asSharedFlow()

    fun attach(session: AndroidMatrixSession, notices: StateFlow<RinloNoticePreferences>) {
        if (owner?.session === session) return
        check(owner == null)
        val attached = Owner(session, hostScope, ::isCurrent).also { owner = it }
        val transcripts = VoiceTranscriptController(
            attached.scope,
            eligible = { key, automatic -> owner === attached && eligibleVoice(key, automatic) },
            model = transcriber::model,
            read = { key, progress -> readVoice(attached, key, progress) },
        )
        transcriptState.value = transcripts
        attached.scope.launch {
            AppearancePreferences(context).observeAutoTranscribe().collectLatest { enabled ->
                if (owner !== attached) return@collectLatest
                attached.autoTranscribe = enabled
                transcripts.resetScan()
                if (!enabled) return@collectLatest
                transcripts.scan(chat.value)
                session.observeIncomingVoices().retryWhen { cause, attempt ->
                    if (cause !is Exception || owner !== attached) return@retryWhen false
                    delay(1_000L shl attempt.coerceAtMost(5).toInt())
                    true
                }.collect { update ->
                    if (owner !== attached) return@collect
                    transcripts.incoming(update, chat.value)
                }
            }
        }
        attached.scope.launch {
            chat.collect { current ->
                if (owner === attached) {
                    transcripts.prune()
                    if (attached.autoTranscribe) transcripts.scan(current)
                    syncDraft(current.selectedRoomId)
                    attached.decodedPosters.prune()
                    if (attached.coverKeys.isNotEmpty()) {
                        attached.coverKeys.keys.filterNot(::isCurrent).forEach { attached.covers.remove(it) }
                    }
                    val saving = pendingDownload ?: runningDownload
                    if (saving != null && !isCurrent(saving.reference)) cancelDownload(saving)
                    val playing = voiceState.value?.first
                    if (playing != null && !isCurrent(playing)) stopVoice()
                    val opening = mutablePreview.value?.reference
                    if (opening != null && !isCurrent(opening)) closePreview()
                    val shared = sharedCopy?.reference
                    if (shared != null && (!isJoined(shared.roomId) || current.lastRedactedEventId == shared.eventId ||
                            shared.historyCopy && !isCurrent(shared) ||
                            current.timeline.messages.any { it.eventId == shared.eventId && it.status == DirectMessageStatus.REDACTED })
                    ) clearExternalShare()
                }
            }
        }
        observeUploads(attached)
        attached.scope.launch {
            ChatUploadProgressNotice(context).track(session.observeAllChatAttachmentUploads(), chat, notices)
        }
    }

    suspend fun detach() {
        val previous = owner
        owner = null
        previous?.decodedPosters?.close()
        transcriptState.value?.close()
        transcriptState.value = null
        inbox.detach()
        clearShare()
        clearExternalShare()
        closePreview()
        pendingDownload?.gate?.cancel()
        runningDownload?.gate?.cancel()
        pendingDownload = null
        runningDownload = null
        mutableDraft.value = null
        mutableProgress.value = null
        mutableUploads.value = emptyMap()
        previous?.job?.cancelAndJoin()
        previous?.drafts?.values?.forEach(FileDraft::clear)
        previous?.drafts?.clear()
        previous?.pending?.evictAll()
        previous?.covers?.evictAll()
    }

    /** The screen can end before the account, or vice versa. Either lifetime cancels prefetch. */
    suspend fun autoCacheFiles(session: AndroidMatrixSession, room: String, visible: () -> Boolean) {
        val attached = owner?.takeIf { it.session === session } ?: return
        val task = attached.scope.launch(Dispatchers.Main.immediate) {
            try {
                attached.receivedFileCache.follow(context, session, room, chat) {
                    owner === attached && attached.job.isActive && !mediaOffline.value && activeTransfer == 0L &&
                        mutablePreview.value == null && visible()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Speculative caching must not interrupt the signed-in session or a user transfer.
            }
        }
        try { task.join() } finally { task.cancel() }
    }

    fun hasDraft(roomId: String): Boolean = owner?.drafts?.containsKey(roomId) == true

    // Keep animated reactions in memory until the ordinary Send action. The photo encoder
    // would otherwise keep only the first frame. Never replace a user's existing draft.
    fun stageAnimation(session: AndroidMatrixSession, roomId: String, media: AiReactionMedia): Boolean {
        val attached = owner?.takeIf { it.session === session } ?: return false
        val current = chat.value
        if (current.selectedRoomId != roomId || !isJoined(roomId) || current.busy || activeTransfer != 0L ||
            current.imageDraft != null || hasDraft(roomId) || media.bytes.isEmpty()
        ) return false
        val name = when (media.mimeType) {
            "image/gif" -> "reaction.gif"
            "image/webp" -> "reaction.webp"
            else -> return false
        }
        val held = attached.drafts.values.sumOf { (it as? Animation)?.bytes?.size?.toLong() ?: 0L }
        if (held + media.bytes.size > ChatImageWorkLimit) return false
        val details = ChatFileDetails(name, media.mimeType, media.bytes.size.toLong())
        attached.drafts[roomId] = Animation(media.bytes.copyOf(), details)
        syncDraft(roomId)
        return true
    }

    fun stagePastedGif(roomId: String, bytes: ByteArray): Boolean {
        val attached = owner ?: return false
        if (!bytes.hasGifSignature() || !isJoined(roomId) || chat.value.selectedRoomId != roomId ||
            activeTransfer != 0L || chat.value.busy
        ) return false
        val retained = attached.drafts.filterKeys { it != roomId }.values.sumOf { (it as? Animation)?.bytes?.size?.toLong() ?: 0L }
        if (retained + bytes.size > ChatImageWorkLimit) {
            report(ChatFileFeedback.Unavailable)
            return false
        }
        removeDraft(attached, roomId)
        attached.drafts[roomId] = Animation(bytes.copyOf(), ChatFileDetails("image.gif", "image/gif", bytes.size.toLong()))
        syncDraft(roomId)
        return true
    }

    fun stage(roomId: String, uri: Uri, gif: Boolean = false, onStaged: () -> Unit) {
        val attached = owner?.takeIf { isJoined(roomId) && chat.value.selectedRoomId == roomId } ?: return
        val replaced = attached.drafts[roomId]
        attached.scope.launch {
            val details = sourceDetails(uri)
            if (attached !== owner || roomId != chat.value.selectedRoomId || !isJoined(roomId) ||
                activeTransfer != 0L || attached.drafts[roomId] !== replaced
            ) return@launch
            if (details == null) {
                report(ChatFileFeedback.Unavailable)
                return@launch
            }
            onStaged()
            removeDraft(attached, roomId)
            attached.drafts[roomId] = FileSource(uri, if (gif) details.copy(mimeType = "image/gif") else details)
            syncDraft(roomId)
        }
    }

    suspend fun inspectMedia(uri: Uri): ChatPickedMedia? {
        val file = sourceDetails(uri)?.takeIf { it.visualMedia && it.size != 0L } ?: return null
        if (!file.isVideo && (file.size ?: 0L) > ChatImageWorkLimit) return null
        // Some gallery providers advertise GIFs as ordinary photos. Never flatten them.
        val details = when {
            file.isVideo -> file
            file.isGif || (probeChatGif(context, uri) ?: return null) -> file.copy(mimeType = "image/gif")
            else -> file
        }
        val motion = !details.isVideo && !details.isGif && isPickedMotionPhoto(context, uri)
        return ChatPickedMedia(uri, details, motion = motion)
    }

    fun pendingMedia(session: AndroidMatrixSession, roomId: String, revision: Long): List<ChatPickedMedia>? {
        val attached = owner?.takeIf { it.session === session && isJoined(roomId) } ?: return null
        val draft = attached.drafts[roomId] as? FileSource ?: return null
        return draft.queue?.takeIf { !it.sending && draft.revision == revision && activeTransfer == 0L }?.pending
    }

    fun stageMedia(
        session: AndroidMatrixSession, roomId: String, previousRevision: Long?, items: List<ChatPickedMedia>,
    ): Boolean {
        val attached = owner?.takeIf { it.session === session && isJoined(roomId) } ?: return false
        if (chat.value.selectedRoomId != roomId || activeTransfer != 0L ||
            attached.drafts[roomId]?.revision != previousRevision || items.isEmpty()
        ) return false
        val queue = ChatMediaQueue(items, ++sequence)
        removeDraft(attached, roomId)
        attached.drafts[roomId] = FileSource(queue.current.uri, queue.current.details, queue)
        syncDraft(roomId)
        return true
    }

    fun clearDraft(roomId: String) {
        owner?.let { removeDraft(it, roomId) }
        syncDraft(chat.value.selectedRoomId)
    }

    private fun removeDraft(attached: Owner, roomId: String) {
        val previous = attached.drafts.remove(roomId) ?: return
        attached.pending.remove(InlineFileRequest(roomId, draftRevision = previous.revision))
        previous.clear()
    }

    /** A thumbnail request never opens a viewer, changes a download or consumes the original draft. */
    fun coverKey(roomId: String, eventId: String, details: ChatFileDetails, index: Int?): Any? {
        if (!details.isVideo) return null
        val attached = owner ?: return null
        val ref = ChatFileReference(roomId, eventId, details, forwardedEntry = index)
        val revision = attached.coverKeys[ref]
        return if (index == null) attached.decodedPosters.key(ref, revision) else revision
    }

    suspend fun loadInline(request: InlineFileRequest): ByteArray? = withContext(Dispatchers.Main.immediate) {
        val room = request.roomId
        val attached = owner ?: return@withContext null
        fun current() = owner === attached && chat.value.selectedRoomId == room && isJoined(room)
        if (!current()) return@withContext null
        if (request.draftRevision != null) {
            val draft = attached.drafts[room]?.takeIf {
                it.revision == request.draftRevision && it.details.visualMedia
            } ?: return@withContext null
            if (request.playDraftMotion) {
                val photo = (draft as? FileSource)?.live ?: return@withContext null
                val data = photo.readPhoto(context) ?: return@withContext null
                if (current() && attached.drafts[room] === draft) return@withContext data
                data.fill(0)
                return@withContext null
            }
            attached.pending.get(request)?.let { return@withContext it.copyOf() }
            val bytes = when (draft) {
                is Animation -> if (draft.bytes.size <= InlineImageLimit) draft.bytes.copyOf()
                    else withContext(Dispatchers.Default) { draft.bytes.gifFramePreview() }
                is FileSource -> if (draft.details.isVideo) chatVideoCover(context, draft.uri)
                    else if (draft.crop != null || (draft.queue != null && !draft.details.isGif &&
                        (draft.details.size ?: 0) > InlineImageLimit)) {
                        encodePickedPhotoCrop(context, draft.uri, draft.crop ?: PhotoCropRegion(0f, 0f, 1f, 1f), 384, InlineImageLimit)
                    } else withContext(Dispatchers.IO) {
                        val limit = if (draft.details.isGif) ChatImageWorkLimit else InlineImageLimit.toLong()
                        if ((draft.details.size ?: 0L) > limit) return@withContext null
                        context.contentResolver.openInputStream(draft.uri)?.use { stream ->
                            val image = stream.readNBytes(InlineImageLimit + 1)
                            if (image.size in 1..InlineImageLimit) image else try {
                                if (draft.details.isGif) image.gifFramePreview() else null
                            } finally { image.fill(0) }
                        }
                    }
            } ?: return@withContext null
            if (!current() || attached.drafts[room] !== draft) {
                bytes.fill(0)
                return@withContext null
            }
            attached.pending.put(request, bytes.copyOf())
            return@withContext bytes
        }
        val event = request.eventId
        if (event == null) {
            // The SDK can expose its outbox entry immediately before sendChatFile returns the txn id.
            repeat(3) {
                if (!current() || chat.value.timeline.messages.none { message ->
                    message.id == request.messageId && message.own && message.file?.visualMedia == true &&
                        message.status != DirectMessageStatus.REDACTED
                }) return@withContext null
                attached.pending.get(request)?.let { return@withContext it.copyOf() }
                delay(100)
            }
            return@withContext null
        }
        val ref = reference(room, event)?.takeIf { isCurrent(it) && it.details.visualMedia } ?: return@withContext null
        val size = ref.details.inlineImageSize()
        if (!ref.details.isVideo && size == null) return@withContext null
        repeat(3) { attempt ->
            if (!current() || !isCurrent(ref)) return@withContext null
            val bytes = if (ref.details.isVideo) {
                // A missing poster must not trigger an automatic download of an entire movie.
                attached.covers.get(ref)?.copyOf() ?: attached.session.loadChatFilePoster(
                    room, event, cacheOnly = mediaOffline.value,
                )
            } else loadInlineImage(attached, ref, checkNotNull(size))
            if (bytes != null) {
                if (current() && isCurrent(ref)) return@withContext bytes
                bytes.fill(0)
                return@withContext null
            }
            if (mediaOffline.value || request.messageId?.startsWith("txn:") != true) return@withContext null
            delay(200L * (attempt + 1))
        }
        null
    }

    /** The card is display data. Resolve its index in the currently authorized bundle before a read. */
    suspend fun loadForwardedInline(
        roomId: String,
        eventId: String,
        entryIndex: Int,
        media: ForwardedRecordContent.Media,
    ): ByteArray? {
        val attached = owner ?: return null
        val ref = ChatFileReference(roomId, eventId, media.details, forwardedEntry = entryIndex)
        fun current() = attached === owner && attached.job.isActive && isCurrent(ref)
        // Forwarded media always needs a fresh authorisation of the parent record.
        if (mediaOffline.value || !current() || !media.details.visualMedia || media.kind == ForwardedMediaKind.AUDIO) return null
        val video = media.kind == ForwardedMediaKind.VIDEO || media.details.isVideo
        val size = media.details.inlineImageSize()
        if (!video && size == null) return null
        val entry = attached.session.readForwardedRecord(roomId, eventId)?.entries?.getOrNull(entryIndex) ?: return null
        if (mediaOffline.value || entry.index != entryIndex || entry.content != media || !current()) return null
        val bytes = if (video) {
            // Even a very small video, or one without a poster, requires an explicit tap to open.
            withContext(Dispatchers.Main.immediate) {
                if (current()) attached.covers.get(ref)?.copyOf() else null
            } ?: attached.session.loadForwardedRecordPoster(roomId, eventId, entryIndex)
        } else loadInlineImage(attached, ref, checkNotNull(size))
        if (current()) return bytes
        bytes?.fill(0)
        return null
    }

    private val ChatFileDetails.isGif: Boolean
        get() = mimeType.equals("image/gif", ignoreCase = true) ||
            (mimeType == "application/octet-stream" && name.endsWith(".gif", ignoreCase = true))

    private fun ChatFileDetails.inlineImageSize() = size?.takeIf {
        it in 1L..(if (isGif) ChatImageWorkLimit else InlineImageLimit.toLong())
    }

    private suspend fun loadInlineImage(attached: Owner, ref: ChatFileReference, size: Long): ByteArray? {
        val sink = InlineImageSink(size, gif = ref.details.isGif)
        return try {
            if (copyOriginal(attached, ref, { sink })) withContext(Dispatchers.Default) { sink.take() } else null
        } finally {
            sink.discard()
        }
    }

    suspend fun uploadGroupDocument(room: String, revision: Long): Boolean {
        val chatRoom = chat.value.rooms.firstOrNull { it.id == room } ?: return false
        if (chatRoom.group == null || chatRoom.membership != DirectMembership.JOINED) return false
        val selected = owner?.drafts?.get(room) ?: return false
        if (selected.revision != revision || !selected.details.isGroupDocument) return false
        // Never include the composer's draft, selected quote or AI state in a library upload.
        return sendDraft(room, caption = "", replyTo = null, originalQuality = true)
    }

    suspend fun sendDraft(
        roomId: String, caption: String, replyTo: String?, originalQuality: Boolean, aiGenerated: Boolean = false,
    ): Boolean {
        val attached = owner?.takeIf { isJoined(roomId) && roomId == chat.value.selectedRoomId } ?: return false
        val first = attached.drafts[roomId] ?: return false
        if (activeTransfer != 0L) return false
        // The owner can finish sending even after the composer's coroutine has left the screen.
        // Keep the manual-reply gate in that same lifetime.
        suspend fun submit(onFirstAccepted: () -> Unit): Boolean {
            var source = first
            fun current() = attached === owner && attached.drafts[roomId] === source && activeTransfer == 0L &&
                chat.value.selectedRoomId == roomId && isJoined(roomId)
            if (!current()) return false
            val queue = (first as? FileSource)?.queue
            if (queue == null) {
                val sent = enqueueDraft(attached, source, roomId, caption, replyTo, originalQuality, aiGenerated)
                if (sent && attached === owner && attached.drafts[roomId] === source) clearDraft(roomId)
                return sent
            }
            return try {
                queue.submit(::current, enqueue = { _, firstOfSubmission ->
                    enqueueDraft(attached, source, roomId, if (firstOfSubmission) caption else "",
                        replyTo.takeIf { firstOfSubmission }, originalQuality, firstOfSubmission && aiGenerated)
                        .also { sent -> if (firstOfSubmission && sent) onFirstAccepted() }
                }, committed = {
                    // A switch or replacement while the SDK is accepting a file must not resurrect a draft.
                    if (attached === owner && attached.drafts[roomId] === source) {
                        removeDraft(attached, roomId)
                        if (queue.remaining > 0) {
                            source = FileSource(queue.current.uri, queue.current.details, queue)
                            attached.drafts[roomId] = source
                        }
                        syncDraft(chat.value.selectedRoomId)
                    }
                })
            } finally {
                if (attached === owner) syncDraft(chat.value.selectedRoomId)
            }
        }
        return attached.scope.async {
            sendManualBatch(roomId, { AutoReplySession.request }, ::submit)
        }.await()
    }

    private suspend fun enqueueDraft(
        attached: Owner, source: FileDraft, roomId: String, caption: String, replyTo: String?,
        originalQuality: Boolean, aiGenerated: Boolean,
    ): Boolean {
        val queue = (source as? FileSource)?.queue
        val dispatch = if (queue == null) null else {
            val target = chat.value.rooms.firstOrNull { it.id == roomId && it.membership == DirectMembership.JOINED }
                ?: return false
            // The SDK calls this on IO. Only read the immutable projections, never the main-thread draft map.
            val owned = {
                owner === attached && attached.job.isActive && chat.value.selectedRoomId == roomId &&
                    mutableDraft.value?.revision == source.revision && isJoined(roomId)
            }
            if (target.group == null) ExternalShareDispatch(roomId, target.peerId, owned)
            else ExternalShareDispatch.forGroup(roomId, owned)
        }
        val compress = !originalQuality && source.details.canCompressForChat()
        val operation = startTransfer(roomId, null, source.details.size.takeUnless { compress })
        var variant: ChatMediaPreparation.Variant? = null
        var poster: ByteArray? = null
        // A new selection may clear the draft while the SDK is consuming this upload.
        val animation = (source as? Animation)?.bytes?.copyOf()
        return try {
            val photo = queue?.current
            // Never route a paired photo through sendChatFile. It would only send the still URI.
            // A crop or oversized cover rendered to fit the image budget is a derivative.
            if (photo != null && photo.still &&
                (photo.motion || photo.crop != null || !originalQuality || (photo.details.size ?: 0) <= ChatImageLimit)
            ) {
                val crop = photo.crop ?: if (!photo.motion && (photo.details.size ?: 0) > ChatImageLimit)
                    PhotoCropRegion(0f, 0f, 1f, 1f) else null
                val bytes = if (crop != null) encodePickedPhotoCrop(context, photo.uri, crop, 2_048, ChatImageLimit)
                    else photo.readPhoto(context)
                if (bytes == null) throw IOException()
                try {
                    if (attached !== owner || chat.value.selectedRoomId != roomId || !isJoined(roomId) ||
                        attached.drafts[roomId] !== source
                    ) return false
                    attached.session.sendDirectImage(roomId, bytes, caption, replyTo,
                        originalQuality && crop == null && (photo.details.size ?: 0) <= ChatImageLimit,
                        aiGenerated = aiGenerated, dispatch = dispatch)
                    return true
                } finally { bytes.fill(0) }
            }
            if (compress) variant = when (source) {
                is FileSource -> mediaPreparation.compress(source.uri, source.details)
                is Animation -> mediaPreparation.optimizeGif(source.details) { checkNotNull(animation).inputStream() }
            }
            val draftKey = InlineFileRequest(roomId, draftRevision = source.revision)
            if (source is FileSource && source.details.isVideo) {
                poster = if (variant == null) attached.pending.get(draftKey)?.copyOf() else null
                if (poster == null) poster = chatVideoCover(context, source.uri, variant?.file)
            }
            if (attached !== owner || chat.value.selectedRoomId != roomId || !isJoined(roomId) ||
                attached.drafts[roomId] !== source
            ) return false
            val progress: (Long, Long?) -> Unit = { done, total ->
                if (attached === owner) updateTransfer(operation, done, total)
            }
            val prepared = variant
            val original = source.details.copy(originalMedia = originalQuality && source.details.visualMedia)
            val transaction = when {
                prepared != null -> attached.session.sendLocalChatFile(roomId, prepared.file, prepared.details, caption, replyTo, poster,
                    aiGenerated = aiGenerated, dispatch = dispatch, onProgress = progress)
                source is FileSource -> attached.session.sendChatFile(roomId, context, source.uri, original,
                    caption, replyTo, poster, externalShare = dispatch, aiGenerated = aiGenerated, onProgress = progress)
                else -> attached.session.sendChatFile(roomId, checkNotNull(animation), original, caption, replyTo, aiGenerated = aiGenerated, onProgress = progress)
            }
            if (attached === owner) {
                (poster ?: attached.pending.get(draftKey))?.let {
                    val key = InlineFileRequest(roomId, messageId = "txn:$transaction")
                    attached.pending.put(key, it.copyOf())
                }
            }
            true
        } catch (failure: Exception) {
            if (failure is CancellationException) currentCoroutineContext().ensureActive()
            when (dispatch?.state) {
                ExternalShareDispatch.State.QUEUED -> true
                ExternalShareDispatch.State.UNCONFIRMED -> {
                    queue?.requireReview()
                    false
                }
                else -> {
                    if (attached === owner) report(ChatFileFeedback.Unavailable)
                    false
                }
            }
        } finally {
            poster?.fill(0)
            animation?.fill(0)
            variant?.close()
            stopTransfer(operation)
        }
    }

    /** An emoji is its own encrypted message. Never consume a pending photo, caption or text draft. */
    suspend fun sendNotoEmoji(
        session: AndroidMatrixSession, roomId: String, code: String, replyTo: String?, animated: Boolean, permitted: () -> Boolean,
    ): Boolean {
        val attached = owner?.takeIf { it.session === session } ?: return false
        val target = chat.value.rooms.firstOrNull { it.id == roomId && it.membership == DirectMembership.JOINED }
            ?: return false
        fun current() = owner === attached && attached.job.isActive && permitted() &&
            chat.value.selectedRoomId == roomId && isJoined(roomId)
        if (!current() || activeTransfer != 0L || chat.value.busy) return false
        val operation = startTransfer(roomId, null, null)
        val owned = { activeTransfer == operation && current() }
        val dispatch = if (target.group == null) ExternalShareDispatch(roomId, target.peerId, owned)
            else ExternalShareDispatch.forGroup(roomId, owned)
        var source: ByteArray? = null
        return try {
            val media = notoEmojiForSend(context, code, animated) ?: run {
                if (owned()) report(ChatFileFeedback.Unavailable)
                return false
            }
            val bytes = media.bytes
            source = bytes
            currentCoroutineContext().ensureActive()
            if (!owned()) return false
            val details = ChatFileDetails.notoEmoji(bytes.size.toLong(), media.animated)
            val transaction = session.sendChatFile(roomId, bytes, details, "", replyTo, dispatch = dispatch) { done, total ->
                if (owner === attached) updateTransfer(operation, done, total)
            }
            if (owned()) {
                attached.pending.put(InlineFileRequest(roomId, messageId = "txn:$transaction"), bytes.copyOf())
                if (animated && !media.animated) report(ChatFileFeedback.EmojiStill)
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val queued = dispatch.state == ExternalShareDispatch.State.QUEUED
            if (!queued && owned()) report(if (dispatch.state == ExternalShareDispatch.State.UNCONFIRMED)
                ChatFileFeedback.QueueChanged else ChatFileFeedback.Unavailable)
            queued
        } finally {
            source?.fill(0)
            stopTransfer(operation)
        }
    }

    suspend fun sendVoice(session: AndroidMatrixSession, roomId: String, clip: ChatVoiceClip): Boolean {
        val attached = owner?.takeIf { it.session === session && chat.value.selectedRoomId == roomId && isJoined(roomId) }
            ?: return false
        if (activeTransfer != 0L) return false
        val operation = startTransfer(roomId, null, clip.details.size)
        return try {
            attached.session.sendLocalChatFile(roomId, clip.file, clip.details, "", null) { done, total ->
                if (attached === owner) updateTransfer(operation, done, total)
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            stopTransfer(operation)
        }
    }

    fun modifyQueuedAttachment(roomId: String, messageId: String, action: ChatAttachmentQueueAction) {
        val attached = owner ?: return
        val snapshot = chat.value
        if (snapshot.selectedRoomId != roomId || !isJoined(roomId)) return
        val message = snapshot.timeline.messages.firstOrNull { it.id == messageId } ?: return
        val retry = action == ChatAttachmentQueueAction.Retry
        if (!message.own || message.eventId != null || !message.id.startsWith("txn:")) return
        if (!retry && message.file == null && !message.image) return
        if (message.status != DirectMessageStatus.FAILED &&
            (retry || message.status != DirectMessageStatus.SENDING)
        ) return
        val key = roomId to messageId
        if (!attached.pendingQueueChanges.add(key)) return
        attached.scope.launch {
            val updated = try {
                if (owner !== attached || chat.value.selectedRoomId != roomId) return@launch
                if (retry) attached.session.retryQueuedChatMessage(roomId, messageId)
                else attached.session.modifyQueuedChatAttachment(roomId, messageId, false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                attached.pendingQueueChanges.remove(key)
            }
            if (!updated && attached === owner && chat.value.selectedRoomId == roomId &&
                chat.value.timeline.messages.any { it.id == messageId && it.eventId == null && it.status == message.status }
            ) report(ChatFileFeedback.QueueChanged)
        }
    }

    fun stageExternal(request: ShareInbox.Request) {
        val attached = owner ?: return
        val uris = inbox.consume(request) ?: return
        // A second Intent must never silently replace a confirmation or partial receipts.
        if (stagedShare != null || stagingShare?.isActive == true) {
            report(ChatFileFeedback.Unavailable)
            return
        }
        clearShare()
        if (uris.size > 32) {
            report(ChatFileFeedback.TooManyFiles)
            return
        }
        if (request.text != null) {
            stageShare(listOf(SharedText(request.text)))
            return
        }
        if (uris.isEmpty()) {
            report(ChatFileFeedback.Unavailable)
            return
        }
        val id = ++sequence
        mutableShares.value = ChatShareTargetsUiState(id, emptyList(), preparingTotal = uris.size)
        stagingShare = attached.scope.launch {
            val sources = withTimeoutOrNull(16_000L) {
                uris.map { uri ->
                    async {
                        val details = sourceDetails(uri)
                        ensureActive()
                        mutableShares.update { state ->
                            if (state?.requestId == id) state.copy(inspected = state.inspected + 1) else state
                        }
                        details?.let { ExternalFile(uri, it) }
                    }
                }.awaitAll()
            }
            ensureActive()
            if (attached !== owner || mutableShares.value?.requestId != id) return@launch
            if (sources == null || sources.any { it == null }) {
                mutableShares.value = null
                report(ChatFileFeedback.Unavailable)
                return@launch
            }
            stageShare(sources.filterNotNull(), id)
        }
    }

    fun stageForward(reference: ChatFileReference): Boolean {
        // Read-only transcripts have no Matrix event ID usable by the forwarding API.
        if (reference.historyCopy || owner == null || !isCurrent(reference) ||
            stagedShare != null || stagingShare?.isActive == true
        ) {
            report(ChatFileFeedback.Unavailable)
            return false
        }
        clearShare()
        stageShare(listOf(ReceivedSource(reference)))
        return true
    }

    private fun stageShare(sources: List<ShareSource>, id: Long = ++sequence) {
        val pending = PendingShare(id, sources).also { stagedShare = it }
        mutableShares.value = pending.initial
    }

    fun confirmShare(requestId: Long?, roomIds: Set<String>, visibleRooms: List<DirectRoom>) {
        val attached = owner ?: return
        val pending = stagedShare?.takeIf { it.id == requestId } ?: return
        val initial = mutableShares.value?.takeIf { it.requestId == pending.id } ?: return
        if (pending.job?.isCompleted == false || !initial.canSubmit(roomIds)) return
        val current = { owner === attached && stagedShare === pending }
        fun publish(next: ChatShareTargetsUiState) {
            // Account switch or a different share can win while the worker is preparing a snapshot.
            mutableShares.update { shown ->
                if (current() && shown?.requestId == pending.id) next else shown
            }
        }
        val job = attached.scope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            if (!current()) return@launch
            val targets = visibleRooms.filter { it.id in roomIds }
            if (targets.size != roomIds.size || targets.any { it.membership != DirectMembership.JOINED } ||
                targets.mapTo(hashSetOf()) { it.id }.size != roomIds.size || !current()
            ) return@launch
            val batch = pending.external
            if (batch != null) {
                batch.send(pending.id, targets, { chat.value.rooms }, current, { state ->
                    publish(state)
                    if (state.settled && !state.sending) pending.release()
                }) { room, index, dispatch ->
                    val source = pending.files[index]
                    if (source is SharedText) {
                        attached.session.shareDirectText(room, source.text, dispatch)
                        return@send
                    }
                    check(source is ExternalFile)
                    val snapshot = source.source.snapshot()
                    val cover = source.cover(snapshot)
                    ensureActive()
                    check(current())
                    attached.session.shareDirectFile(
                        room, snapshot::openStream, source.details.copy(size = snapshot.size), cover, dispatch,
                    )
                }
                return@launch
            }
            val ref = (pending.files.single() as ReceivedSource).reference
            val completed = initial.completedRoomIds.toMutableSet()
            val failed = initial.failedRoomIds.toMutableSet()
            val unconfirmed = initial.unconfirmedRoomIds.toMutableSet()
            var stopped = false
            val directory = ShareRoomIndex()
            val requested = targets.mapTo(linkedSetOf()) { it.id }
            val attempted = mutableSetOf<String>()
            var lastPublished = 0L
            fun receipts(running: Boolean) {
                val now = System.nanoTime()
                if (running && lastPublished != 0L && now - lastPublished < 80_000_000L) return
                lastPublished = now
                fun visible(ids: Set<String>) = if (running) {
                    ids.filterTo(mutableSetOf()) { it !in requested || it in attempted }
                } else ids.toSet()
                publish(initial.copy(
                    sending = running, stopped = stopped, requestedRoomIds = requested,
                    completedRoomIds = completed.toSet(), failedRoomIds = visible(failed),
                    unconfirmedRoomIds = visible(unconfirmed),
                ))
            }
            try {
                for (room in targets) {
                    ensureActive()
                    if (!current()) return@launch
                    val roomId = room.id
                    attempted.add(roomId)
                    failed.remove(roomId)
                    val snapshot = chat.value
                    val actual = directory.resolve(snapshot.rooms, roomId)
                    if (!isCurrent(ref, snapshot, directory) || actual == null || actual.peerId != room.peerId ||
                        actual.membership != DirectMembership.JOINED || (actual.group != null) != (room.group != null)
                    ) {
                        failed.add(roomId)
                        receipts(running = true)
                        continue
                    }
                    try {
                        val entry = ref.forwardedEntry
                        val result = if (entry != null) {
                            attached.session.forwardRecordMedia(pending.operationId, ref.roomId, ref.eventId, entry, roomId)
                        } else attached.session.forwardMessage(pending.operationId, ref.roomId, ref.eventId, roomId)
                        when (result) {
                            MessageForwardResult.Unconfirmed -> unconfirmed.add(roomId)
                            is MessageForwardResult.Accepted -> completed.add(roomId)
                            else -> failed.add(roomId)
                        }
                    } catch (cancelled: CancellationException) {
                        // The SDK may already have queued this attachment when cancellation reached us.
                        unconfirmed.add(roomId)
                        throw cancelled
                    } catch (_: Exception) {
                        unconfirmed.add(roomId)
                    }
                    receipts(running = true)
                }
            } catch (cancelled: CancellationException) {
                stopped = true
                throw cancelled
            } finally {
                receipts(running = false)
            }
        }
        pending.job = job
        publish(initial.copy(sending = true, requestedRoomIds = roomIds, stopped = false,
            failedRoomIds = initial.failedRoomIds - roomIds))
        // Also handles cancellation before dispatch and a selection which became unavailable.
        job.invokeOnCompletion { failure ->
            mutableShares.update { shown ->
                if (current() && pending.job === job && shown?.requestId == pending.id && shown.sending)
                    initial.copy(sending = false, stopped = failure is CancellationException) else shown
            }
        }
        job.start()
    }

    /** Stop an active external batch first, leaving the receipts visible for a safe retry. */
    fun dismissShare(requestId: Long?): Boolean {
        val pending = stagedShare
        if (pending == null) {
            if (mutableShares.value?.requestId != requestId) return false
            clearShare()
            return true
        }
        if (requestId != pending.id) return false
        val job = pending.job
        if (job != null && !job.isCompleted) {
            // Both share kinds retain the receipt page and the selected transaction IDs.
            job.cancel()
            return false
        }
        clearShare()
        return true
    }

    fun clearShare() {
        stagingShare?.cancel()
        stagingShare = null
        val old = stagedShare
        stagedShare = null
        if (old != null) {
            val job = old.job
            if (job == null) old.release()
            else {
                job.invokeOnCompletion { old.release() }
                job.cancel()
            }
        }
        mutableShares.value = null
    }

    fun reference(roomId: String, eventId: String): ChatFileReference? {
        val current = chat.value
        val details = if (eventId.startsWith("history:")) historyDetails(current, roomId, eventId, null)
            else currentMessage(roomId, eventId, current)?.file
        if (details == null) return null
        return ChatFileReference(roomId, eventId, details)
    }

    /** The card is a display hint. Resolve the exact copy or forwarded entry from the live SDK. */
    private fun historyDetails(
        snapshot: DirectChatUiState, roomId: String, eventId: String, forwardedEntry: Int?,
        retainForPicker: Boolean = false,
    ): ChatFileDetails? {
        if (snapshot.selectedRoomId != roomId || snapshot.lastRedactedEventId == eventId ||
            snapshot.lastRedactedEventId == eventId.removePrefix("history:") ||
            snapshot.rooms.none { it.id == roomId && it.group != null && it.membership == DirectMembership.JOINED }
        ) return null
        val attached = owner ?: return null
        return attached.session.historyFileDetails(roomId, eventId, forwardedEntry, retainForPicker = retainForPicker)
            ?.takeIf { owner === attached && attached.job.isActive }
    }

    fun ownsPhoto(session: AndroidMatrixSession, roomId: String, eventId: String): Boolean =
        owner?.session === session && currentMessage(roomId, eventId)?.image == true

    fun ownsFilePreview(session: AndroidMatrixSession, preview: ChatFilePreviewState): Boolean =
        owner?.session === session && mutablePreview.value === preview && preview.file != null &&
            isCurrent(preview.reference)

    /** The authorized Moments download moves its partial file into a previously unused path. */
    suspend fun newMomentExportPath(): File {
        storageCleanup.join()
        check(previewDirectory.isDirectory || previewDirectory.mkdirs())
        return File(previewDirectory, "rinlo-view-${UUID.randomUUID()}.bin")
    }

    suspend fun imageReference(roomId: String, eventId: String): ChatFileReference? {
        val attached = owner?.takeIf { currentMessage(roomId, eventId)?.image == true } ?: return null
        val image = attached.session.loadDirectImage(roomId, eventId, preview = true, cacheOnly = mediaOffline.value)
            ?: return null
        return try {
            val details = withContext(Dispatchers.IO) { inspectReceivedPhoto(image) } ?: return null
            ChatFileReference(roomId, eventId, details, receivedPhoto = true).takeIf { owner === attached && isCurrent(it) }
        } finally {
            image.fill(0)
        }
    }

    private fun eligibleVoice(key: VoiceTranscriptKey, automatic: Boolean): Boolean =
        (!automatic || owner?.autoTranscribe == true) && chat.value.voiceEligibility(key, automatic) == true

    private suspend fun readVoice(
        attached: Owner,
        key: VoiceTranscriptKey,
        progress: suspend (String) -> Unit,
    ): String? {
        storageCleanup.join()
        val ref = reference(key.roomId, key.eventId)
        fun current() = owner === attached &&
            (eligibleVoice(key, automatic = false) || eligibleVoice(key, automatic = true))
        if (!current() || (ref?.details?.size ?: 1L) !in 1L..MaxVoiceBytes) return null
        return transcriber.received(
            copyVerified = { file ->
                readPrivateChatMedia(mediaOffline) { cacheOnly ->
                    // The SDK rechecks the original ciphertext, audience and history cutoff before
                    // opening this private destination. It does not require the UI's current room.
                    attached.session.copyChatFile(key.roomId, key.eventId,
                        { if (current()) file.outputStream() else null }, { bytes, total ->
                        if (bytes > MaxVoiceBytes || (total ?: 0L) > MaxVoiceBytes) throw IOException()
                    }, cacheOnly)
                } && current()
            },
            progress = { text ->
                withContext(Dispatchers.Main.immediate) { if (current()) progress(text) }
            },
        )?.takeIf { current() }
    }

    fun stopVoice() {
        voiceJob?.cancel()
        voiceJob = null
        voicePlayer.stop()
    }

    /** Only one voice bubble owns focus. The verified stream is unlinked once MediaPlayer has its FD. */
    fun toggleVoice(reference: ChatFileReference, visible: () -> Boolean) {
        val attached = owner ?: return
        fun eligible() = owner === attached && visible() && isCurrent(reference)
        if (!reference.details.isRinloVoiceClip || !eligible()) return
        when (voiceState.value?.takeIf { it.first == reference }?.second) {
            ChatVoicePlayback.LOADING -> return stopVoice()
            ChatVoicePlayback.PLAYING -> return voicePlayer.pauseOrResume(false, ::eligible)
            ChatVoicePlayback.PAUSED -> return voicePlayer.pauseOrResume(true, ::eligible)
            else -> Unit
        }
        closePreview()
        val loading = reference to ChatVoicePlayback.LOADING
        voiceState.value = loading
        voiceJob = attached.scope.launch {
            var temp: File? = null
            try {
                val file = temporaryCopy("rinlo-view-", reference).also { temp = it }
                val verified = copyForPreview(attached, reference, file)
                if (voiceState.value !== loading) return@launch
                if (!eligible()) voiceState.value = null
                else if (verified) {
                    val speed = AppearancePreferences(context).read().chat.voiceSpeed.multiplier
                    voicePlayer.toggle(file, speed, ::eligible)
                }
                else voiceState.value = reference to ChatVoicePlayback.FAILED
            } catch (_: Exception) {
                ensureActive() // A nested timeout is a failed tap. Closing the room cancels this job.
                if (voiceState.value === loading) voiceState.value = reference to ChatVoicePlayback.FAILED
            } finally {
                temp?.delete()
            }
        }
    }

    fun openPreview(reference: ChatFileReference) {
        val attached = owner?.takeIf { isCurrent(reference) } ?: return
        beginPreview(attached, reference, savedCopy = null)
    }

    private fun beginPreview(attached: Owner, reference: ChatFileReference, savedCopy: File?) {
        closePreview()
        val opening = ChatFilePreviewState(reference)
        mutablePreview.value = opening
        // Take ownership of a saved copy before the first suspension, including on cancellation.
        previewJob = attached.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var temp: File? = savedCopy
            try {
                val file = savedCopy ?: temporaryCopy("rinlo-view-", reference).also { temp = it }
                if (savedCopy == null && !copyForPreview(attached, reference, file)) {
                    if (mutablePreview.value === opening) mutablePreview.value = opening.copy(failed = true)
                    return@launch
                }
                val previewFormat = inspectFileFormat(file, reference.details.name, reference.details.mimeType)
                if (attached === owner && isCurrent(reference) && mutablePreview.value === opening) {
                    val ready = opening.copy(file = file, format = previewFormat)
                    mutablePreview.value = ready
                    temp = null
                    // A legacy message may have no encrypted thumbnail. Only extract after an explicit,
                    // authenticated open. The player is already visible and there is no extra download.
                    if (reference.details.isVideo && previewFormat.kind == ChatFileFormat.Kind.Media &&
                        attached.covers.get(reference) == null
                    ) {
                        val frame = chatVideoCover(context, null, file) ?: return@launch
                        if (attached === owner && mutablePreview.value === ready && isCurrent(reference)) {
                            attached.covers.put(reference, frame)
                            attached.coverKeys[reference] = Any()
                        } else frame.fill(0)
                    }
                }
            } catch (_: Exception) {
                ensureActive()
                if (mutablePreview.value === opening) mutablePreview.value = opening.copy(failed = true)
            } finally {
                temp?.delete()
            }
        }
    }

    // A committed SAF write may finish, but its preview must never reopen on another page.
    fun retainPreviewFor(roomId: String?, record: String?) {
        if (voiceState.value?.first?.belongsTo(roomId, record) == false) stopVoice()
        val saving = pendingDownload ?: runningDownload
        if (saving != null && !saving.reference.belongsTo(roomId, record)) cancelDownload(saving)
        val reference = previewDownload?.reference ?: mutablePreview.value?.reference ?: return
        if (!reference.belongsTo(roomId, record)) closePreview()
    }

    private fun cancelDownload(request: Download) {
        if (previewDownload === request) previewDownload = null
        if (!request.gate.cancel()) return
        // Keep a cancelled picker request until its own result arrives. Never apply it to a later file.
        if (runningDownload === request) runningDownload = null
        request.job?.cancel()
        request.operation?.let(::stopTransfer)
        if (request.owner === owner) report(ChatFileFeedback.DownloadCancelled)
    }

    fun closePreview() {
        stopVoice()
        previewDownload = null
        previewJob?.cancel()
        previewJob = null
        val previous = mutablePreview.value
        mutablePreview.value = null
        previous?.file?.delete()
    }

    fun prepareDownload(reference: ChatFileReference, previewAfterSave: Boolean = false): Intent? {
        val attached = owner ?: return null
        if (pendingDownload != null) return null
        if (activeTransfer != 0L) {
            report(ChatFileFeedback.DownloadFailed)
            return null
        }
        if (!isCurrent(reference, chat.value, null, retainForPicker = true) || attached !== owner) return null
        val request = Download(attached, reference)
        pendingDownload = request
        previewDownload = request.takeIf { previewAfterSave && mutablePreview.value == null }
        return Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
            type = reference.details.mimeType
            putExtra(Intent.EXTRA_TITLE, reference.details.name)
        }
    }

    fun saveSelected(destination: Uri?) {
        val selected = pendingDownload ?: return
        pendingDownload = null
        val attached = selected.owner
        val reference = selected.reference
        if (destination == null || selected.gate.cancelled) {
            previewDownload = null
            return
        }
        if (attached !== owner || !isCurrent(reference) || activeTransfer != 0L ||
            !isChatSaveDocument(context, destination)
        ) {
            previewDownload = null
            report(ChatFileFeedback.DownloadFailed)
            return
        }
        val operation = startTransfer(reference.roomId, reference.eventId, reference.details.size, reference.forwardedEntry)
        runningDownload = selected
        selected.operation = operation
        selected.job = attached.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Only volatile identity checks run for every chunk on the IO thread.
            fun ownsPreview() = previewDownload === selected && attached === owner && activeTransfer == operation
            fun canPreview() = ownsPreview() && mutablePreview.value == null && isCurrent(reference)
            var temp: File? = null
            try {
                val capture = if (canPreview()) {
                    try {
                        DownloadPreview(temporaryCopy("rinlo-view-", reference).also { temp = it }, reference.details.size)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // An unavailable cache must not prevent saving the user's document.
                        null
                    }
                } else null
                suspend fun copy(noticeProgress: (Long, Long?) -> Unit, beforeWrite: () -> Boolean): Boolean =
                    copyOriginal(attached, reference, openDestination = {
                        if (!beforeWrite() || !selected.gate.beginWrite()) null
                        else context.contentResolver.openOutputStream(destination, "wt")?.let {
                            if (capture != null && canPreview()) capture.alongside(it, ::ownsPreview) else it
                        }
                    }) { done, total ->
                        if (attached === owner && !selected.gate.cancelled) {
                            updateTransfer(operation, done, total)
                            noticeProgress(done, total)
                        }
                    }
                val result = if (reference.receivedPhoto) copy({ _, _ -> }, { true })
                else saveProgressNotice.track(::copy)
                if (attached === owner && !selected.gate.cancelled) {
                    report(if (result) ChatFileFeedback.Downloaded else ChatFileFeedback.DownloadFailed)
                }
                if (result && canPreview()) {
                    if (capture?.complete == true && capture.file.isFile) {
                        beginPreview(attached, reference, capture.file)
                        temp = null
                    } else {
                        mutablePreview.value = ChatFilePreviewState(reference, failed = true)
                    }
                }
            } catch (cancelled: CancellationException) {
                if (attached === owner && selected.gate.cancel()) report(ChatFileFeedback.DownloadCancelled)
                throw cancelled
            } catch (_: Exception) {
                if (attached === owner && !selected.gate.cancelled) report(ChatFileFeedback.DownloadFailed)
            } finally {
                if (runningDownload === selected) runningDownload = null
                if (previewDownload === selected) previewDownload = null
                stopTransfer(operation)
                temp?.delete()
            }
        }
    }

    /** Mirror the SDK's single verified stream into a fresh scratch file. Never reopen a write-only SAF URI. */
    internal class DownloadPreview(
        val file: File,
        private val expectedSize: Long?,
        private val freeBytes: () -> Long = { file.usableSpace },
    ) {
        @Volatile var complete = false
            private set

        fun alongside(destination: OutputStream, stillOwned: () -> Boolean = { true }): OutputStream = object : OutputStream() {
            private var cache: OutputStream? = null
            private var abandoned = false
            private var written = 0L
            private var nextCheck = 0L

            private fun abandon() {
                if (abandoned) return
                abandoned = true
                try { cache?.close() } catch (_: IOException) { } catch (_: SecurityException) { }
                // Release even a large partial mirror before the next destination write.
                // The outer download owner retries unlink in its finally block.
                try { file.delete() } catch (_: SecurityException) { }
            }

            private fun keepMirror(): Boolean {
                if (!abandoned && !stillOwned()) abandon()
                return !abandoned
            }

            override fun write(value: Int) = write(byteArrayOf(value.toByte()))

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                // SAF may share the cache volume. Budget both copies after the SDK has
                // staged the ciphertext, and keep its 64 MiB storage reserve intact.
                if (keepMirror() && written + length > nextCheck) {
                    val remaining = maxOf(expectedSize?.minus(written) ?: CheckStep, length.toLong())
                    val free = try { freeBytes() } catch (_: SecurityException) { 0L }
                    if (remaining > (free - Reserve) / 2) abandon()
                    nextCheck = written + CheckStep
                }
                try {
                    destination.write(bytes, offset, length)
                } catch (failure: Exception) {
                    abandon()
                    throw failure
                }
                // The user may have navigated away during a slow provider write.
                if (keepMirror()) try {
                    val sink = cache ?: file.outputStream().also { cache = it }
                    sink.write(bytes, offset, length)
                    written += length
                } catch (_: IOException) {
                    abandon()
                } catch (_: SecurityException) {
                    abandon()
                }
            }

            override fun close() {
                try {
                    keepMirror()
                    destination.close()
                    if (keepMirror() && (expectedSize == null || written == expectedSize)) {
                        try {
                            cache?.close()
                            complete = file.isFile && file.length() == written
                        } catch (_: IOException) { }
                        catch (_: SecurityException) { }
                    }
                } finally {
                    if (!complete) abandon()
                }
            }
        }

        private companion object {
            const val CheckStep = 1024L * 1024
            const val Reserve = 64L * 1024 * 1024
        }
    }

    fun externalViewer(preview: ChatFilePreviewState): Intent? {
        val file = preview.file?.takeIf { it.isFile && mutablePreview.value === preview && isCurrent(preview.reference) }
            ?: return null
        val details = preview.reference.details
        val uri = fileUri(file, details)
        return chatFileExternalIntent(uri, details.name, details.mimeType, view = true)
    }

    suspend fun prepareExternalFile(reference: ChatFileReference, view: Boolean): Intent? {
        val attached = owner?.takeIf { isCurrent(reference) }
        if (attached == null || sharingCopy?.isCompleted == false) {
            report(ChatFileFeedback.Unavailable)
            return null
        }
        var lease: SharedCopy? = null
        val copying = attached.scope.async(start = CoroutineStart.LAZY) {
            var temp: File? = null
            try {
                val file = temporaryCopy("rinlo-send-", reference).also { temp = it }
                check(copyOriginal(attached, reference, openDestination = { file.outputStream() }))
                coroutineContext.ensureActive()
                check(attached === owner && isCurrent(reference))
                val uri = fileUri(file, reference.details)
                val intent = chatFileExternalIntent(uri, reference.details.name, reference.details.mimeType, view)
                lease = retainExternalShare(attached, SharedCopy(reference, listOf(file to uri)))
                temp = null
                intent
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (attached === owner) report(ChatFileFeedback.Unavailable)
                null
            } finally {
                temp?.delete()
            }
        }
        sharingCopy = copying
        var delivered = false
        return try {
            copying.await()?.takeIf { attached === owner && sharedCopy === lease && isCurrent(reference) }
                ?.also { delivered = true }
        } finally {
            if (!copying.isCompleted) copying.cancel()
            if (sharingCopy === copying) sharingCopy = null
            if (!delivered && lease != null && sharedCopy === lease) clearExternalShare()
        }
    }

    suspend fun prepareMomentsExternalShare(
        session: AndroidMatrixSession,
        isCurrent: () -> Boolean,
        count: Int = 1,
        caption: String? = null,
        confirm: suspend () -> Unit = {},
        download: suspend (Int, File) -> String,
    ): Intent? {
        val attached = owner?.takeIf { it.session === session } ?: return null
        if (count !in 1..MOMENTS_ATTACHMENT_LIMIT || !isCurrent() || sharingCopy?.isCompleted == false) return null
        var lease: SharedCopy? = null
        val copying = attached.scope.async(start = CoroutineStart.LAZY) {
            storageCleanup.join()
            if (owner !== attached || !isCurrent()) return@async null
            if (!previewDirectory.isDirectory && !previewDirectory.mkdirs()) return@async null
            val pending = mutableListOf<File>()
            val streams = mutableListOf<Pair<Uri, String>>()
            try {
                repeat(count) { index ->
                    val prefix = "rinlo-send-${UUID.randomUUID()}"
                    val partial = File(previewDirectory, "$prefix.part")
                    try {
                        val mime = download(index, partial)
                        if (owner !== attached || !isCurrent()) return@async null
                        val extension = when (mime) {
                            "image/jpeg" -> "jpg"
                            "image/png" -> "png"
                            "image/webp" -> "webp"
                            "image/gif" -> "gif"
                            "video/mp4" -> "mp4"
                            else -> return@async null
                        }
                        val file = File(previewDirectory, "$prefix.$extension")
                        if (!partial.renameTo(file)) return@async null
                        pending.add(file)
                        val name = if (count == 1) "Rinlo.$extension" else "Rinlo-${index + 1}.$extension"
                        streams.add(FileProvider.getUriForFile(context, "${context.packageName}.chat-files", file, name) to mime)
                    } finally {
                        partial.delete()
                    }
                }
                confirm()
                if (owner !== attached || !isCurrent()) return@async null
                momentsShareIntent(caption, streams).also {
                    lease = retainExternalShare(attached, SharedCopy(null, pending.zip(streams) { file, stream ->
                        file to stream.first
                    }))
                    pending.clear()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally {
                pending.forEach { it.delete() }
            }
        }
        sharingCopy = copying
        var delivered = false
        return try {
            copying.await()?.takeIf { owner === attached && sharedCopy === lease && isCurrent() }
                ?.also { delivered = true }
        } finally {
            if (!copying.isCompleted) copying.cancel()
            if (sharingCopy === copying) sharingCopy = null
            if (!delivered && lease != null && sharedCopy === lease) clearExternalShare()
        }
    }

    private fun retainExternalShare(attached: Owner, shared: SharedCopy): SharedCopy {
        clearExternalShare()
        sharedCopy = shared
        shared.expiry = attached.scope.launch {
            delay(10 * 60 * 1000L)
            if (sharedCopy === shared) clearExternalShare()
        }
        return shared
    }

    fun clearExternalShare() {
        val previous = sharedCopy ?: return
        sharedCopy = null
        previous.expiry?.cancel()
        previous.grants.forEach { (file, uri) ->
            runCatching { context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            file.delete()
        }
    }

    private suspend fun temporaryCopy(prefix: String, reference: ChatFileReference): File {
        storageCleanup.join()
        // Called on the owning scope. No suspend between creation and the caller tracking the file.
        check(previewDirectory.isDirectory || previewDirectory.mkdirs())
        return File.createTempFile(prefix, safeSuffix(reference.details.name), previewDirectory)
    }

    private fun fileUri(file: File, details: ChatFileDetails): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.chat-files", file, details.name)

    private suspend fun copyForPreview(attached: Owner, reference: ChatFileReference, file: File): Boolean =
        readPrivateChatMedia(mediaOffline) { cacheOnly ->
            copyOriginal(attached, reference, { file.outputStream() }, cacheOnly = cacheOnly)
        }

    private suspend fun copyOriginal(
        attached: Owner,
        reference: ChatFileReference,
        openDestination: () -> OutputStream?,
        cacheOnly: Boolean = mediaOffline.value,
        progress: (Long, Long?) -> Unit = { _, _ -> },
    ): Boolean {
        if (owner !== attached || !isCurrent(reference)) return false
        val openCurrent: () -> OutputStream? = { if (owner === attached && isCurrent(reference)) openDestination() else null }
        reference.forwardedEntry?.let { index ->
            if (cacheOnly) return false
            return attached.session.copyForwardedRecordMedia(reference.roomId, reference.eventId, index, openCurrent, progress)
        }
        if (!reference.receivedPhoto) {
            return attached.session.copyChatFile(reference.roomId, reference.eventId, openCurrent, progress, cacheOnly = cacheOnly)
        }
        val bytes = attached.session.loadDirectImage(reference.roomId, reference.eventId, preview = true, cacheOnly = cacheOnly)
            ?: return false
        return try {
            withContext(Dispatchers.IO) {
                if (bytes.size.toLong() != reference.details.size) return@withContext false
                val sink = openCurrent() ?: return@withContext false
                sink.use { it.write(bytes) }
                progress(bytes.size.toLong(), bytes.size.toLong())
                true
            }
        } finally {
            bytes.fill(0)
        }
    }

    private fun isCurrent(reference: ChatFileReference) = isCurrent(reference, chat.value, null)

    private fun isCurrent(
        reference: ChatFileReference, snapshot: DirectChatUiState, directory: ShareRoomIndex?,
        retainForPicker: Boolean = false,
    ): Boolean {
        if (reference.historyCopy) return !reference.receivedPhoto &&
            historyDetails(snapshot, reference.roomId, reference.eventId, reference.forwardedEntry, retainForPicker) == reference.details
        val message = currentMessage(reference.roomId, reference.eventId, snapshot, directory) ?: return false
        reference.forwardedEntry?.let { index -> return index >= 0 && index < (message.forwardedRecordCount ?: 0) }
        return if (reference.receivedPhoto) message.image else message.file == reference.details
    }

    private fun currentMessage(
        room: String,
        event: String,
        snapshot: DirectChatUiState = chat.value,
        directory: ShareRoomIndex? = null,
    ): DirectMessage? {
        if (snapshot.selectedRoomId != room || snapshot.lastRedactedEventId == event) return null
        val joined = if (directory == null) snapshot.rooms.any { it.id == room && it.membership == DirectMembership.JOINED }
            else directory.resolve(snapshot.rooms, room)?.membership == DirectMembership.JOINED
        return if (!joined) null else snapshot.timeline.messages.firstOrNull {
            it.eventId == event && it.status != DirectMessageStatus.REDACTED
        }
    }

    fun report(issue: ChatFileFeedback) {
        mutableFeedback.tryEmit(issue)
    }

    private suspend fun sourceDetails(uri: Uri): ChatFileDetails? {
        if (uri.authority?.substringAfterLast('@')?.startsWith(context.packageName + ".") == true) return null
        return try {
            inspectChatFile(context, uri)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun isJoined(roomId: String): Boolean =
        chat.value.rooms.any { it.id == roomId && it.membership == DirectMembership.JOINED }

    private fun syncDraft(roomId: String?) {
        mutableDraft.value = roomId?.let { room ->
            val draft = owner?.drafts?.get(room) ?: return@let null
            val queue = (draft as? FileSource)?.queue
            ChatFileDraftUiState(room, draft.details, draft.revision, selectionId = queue?.id,
                remaining = queue?.remaining ?: 1, total = queue?.total ?: 1,
                interrupted = queue?.interrupted == true, unconfirmed = queue?.unconfirmed == true,
                motion = (draft as? FileSource)?.live != null)
        }
    }

    private fun startTransfer(roomId: String, eventId: String?, size: Long?, forwardedEntry: Int? = null): Long =
        (++transferId).also {
            activeTransfer = it
            mutableProgress.value = ChatFileProgressUiState(roomId, 0L, size, eventId, forwardedEntry)
        }

    private fun updateTransfer(operation: Long, done: Long, total: Long?) {
        mutableProgress.update { current ->
            if (operation != activeTransfer) current else current?.copy(doneBytes = done, totalBytes = total)
        }
    }

    private fun stopTransfer(operation: Long) {
        if (operation == activeTransfer) {
            activeTransfer = 0
            mutableProgress.value = null
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeUploads(attached: Owner) {
        attached.scope.launch {
            chat.map { it.selectedRoomId }.distinctUntilChanged().flatMapLatest { room ->
                if (room == null) flowOf(emptyMap())
                else attached.session.observeChatAttachmentUploads(room)
                    .map { uploads -> uploads.mapValues { (_, bytes) -> ChatFileProgressUiState(room, bytes.first, bytes.second) } }
                    .onStart { emit(emptyMap()) }
                    .catch { failure ->
                        if (failure is CancellationException) throw failure
                        if (failure !is Exception && failure !is LinkageError) throw failure
                        emit(emptyMap())
                    }
            }.collect { uploads ->
                if (attached === owner) mutableUploads.value = uploads
            }
        }
    }

    private fun safeSuffix(fileName: String): String =
        fileName.substringAfterLast('.', "").takeIf { it.matches(Regex("[a-zA-Z0-9]{1,12}")) }
            ?.let { ".$it" } ?: ".bin"
}

internal fun inspectReceivedPhoto(bytes: ByteArray): ChatFileDetails? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return inspectReceivedPhoto(bounds, bytes.size.toLong())
}

internal fun inspectReceivedPhoto(bounds: BitmapFactory.Options, size: Long): ChatFileDetails? {
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val mime = bounds.outMimeType ?: return null
    val extension = when (mime) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/heif", "image/heic" -> "heic"
        "image/avif" -> "avif"
        "image/gif" -> "gif"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        else -> return null
    }
    return ChatFileDetails("photo.$extension", mime, size)
}

internal fun isChatSaveDocument(context: Context, uri: Uri): Boolean =
    uri.scheme == ContentResolver.SCHEME_CONTENT && DocumentsContract.isDocumentUri(context, uri)

internal fun externalSharedFiles(intent: Intent?): List<Uri>? {
    if (intent?.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return null
    return try {
        checkNotNull(intent)
        val candidates = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        if (intent.hasExtra(Intent.EXTRA_STREAM) && candidates.isEmpty()) return emptyList()
        val clip = intent.clipData
        buildList {
            addAll(candidates)
            if (clip != null) for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let(::add)
        }.distinct().takeIf { all -> all.all { it.scheme == "content" && !it.authority.isNullOrBlank() } }
            ?: emptyList()
    } catch (_: RuntimeException) {
        emptyList()
    }
}
