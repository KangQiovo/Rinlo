package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.chat.ReportCategory
import io.github.kangqiovo.rinlo.chat.ReportOutcome
import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.github.kangqiovo.rinlo.chat.DirectChatUiState
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import io.github.kangqiovo.rinlo.chat.DirectImageDraft
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.DirectRoomOption
import io.github.kangqiovo.rinlo.chat.DirectTimeline
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.chat.GroupSettingsAction
import io.github.kangqiovo.rinlo.chat.canChangeGroup
import io.github.kangqiovo.rinlo.chat.isSynced
import io.github.kangqiovo.rinlo.chat.MessageRecallEntry
import io.github.kangqiovo.rinlo.chat.MessageRecallStatus
import io.github.kangqiovo.rinlo.chat.RoomDirectory
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.ChatImageLimit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// A sync cursor and the UI projection arrive independently. Never use a new cursor
// to certify a buffered pre-sync empty snapshot. A restored account subscribes once.
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun indexedRoomSnapshots(
    index: Flow<Boolean>,
    rooms: Flow<List<DirectRoom>>,
): Flow<Pair<List<DirectRoom>, Boolean>> = index.flatMapLatest { committed ->
    rooms.conflate().map { snapshot ->
        snapshot to (committed || snapshot.any {
            it.membership == DirectMembership.JOINED || it.membership == DirectMembership.ARCHIVED
        })
    }
}

/** Reuse only a position for repeated typing/read checks. Every decision is made
 * from the current snapshot, including after a reorder, account switch or removal. */
internal class JoinedRoomSelection {
    private var position = -1

    fun contains(current: DirectChatUiState, roomId: String): Boolean {
        if (current.selectedRoomId != roomId) return false
        fun matches(room: DirectRoom) = room.id == roomId && room.membership == DirectMembership.JOINED
        if (current.rooms.getOrNull(position)?.let(::matches) == true) return true
        val found = current.rooms.indexOfFirst(::matches)
        position = found
        return found >= 0
    }
}

/** Lifecycle-bound projection of the SDK's direct rooms, one selected timeline, and UI actions. */
internal class DirectChatController(
    private val hostScope: CoroutineScope,
    private val mediaOffline: StateFlow<Boolean>,
) {
    private val mutableState = MutableStateFlow(DirectChatUiState(directory = RoomDirectory.READING))
    val state = mutableState.asStateFlow()
    private val mutableGroupRoster = MutableStateFlow<GroupRoster?>(null)
    val groupRoster = mutableGroupRoster.asStateFlow()

    private class Active(val session: AndroidMatrixSession, hostScope: CoroutineScope) {
        val job = SupervisorJob(hostScope.coroutineContext[Job])
        val scope = CoroutineScope(hostScope.coroutineContext + job)
        val visiblePreviews = MutableStateFlow<Set<String>>(emptySet())
        var previewSource: Any? = null
        val typingChanged = Channel<Unit>(Channel.CONFLATED)
        var typingActivity: TypingActivity? = null
        var pendingRead: ReadRequest? = null
        var lastRead: ReadRequest? = null
        var readJob: Job? = null
        var recallBatch: Job? = null
        val imageDrafts = mutableMapOf<String, ImageDraft>()
        var lastImageDraftId = 0L
    }

    private class ImageDraft(val reference: DirectImageDraft, val bytes: ByteArray)

    private data class TypingActivity(val roomId: String, val lastInputAt: Long)

    private data class ReadRequest(val roomId: String, val eventId: String)

    private var active: Active? = null
    private var timelineWatcher: Job? = null
    private var peerTypingWatcher: Job? = null
    private var groupRosterWatcher: Job? = null
    private var redactionWatcher: Job? = null
    private var history: DirectHistorySelection? = null

    fun attach(session: AndroidMatrixSession, canReadPreviews: Flow<Boolean>) {
        if (active?.session === session) return
        check(active == null)
        val host = Active(session, hostScope).also { active = it }
        host.scope.launch {
            // A paused Activity may stop producing frames before Compose can dispose its viewport.
            val previews = combine(host.visiblePreviews, canReadPreviews) { visible, allowed ->
                if (allowed) visible else emptySet()
            }.distinctUntilChanged()
            indexedRoomSnapshots(session.observeLocalRoomIndex(), session.observeDirectRooms(previews)).retryWhen { cause, attempt ->
                if (cause !is Exception || cause is CancellationException || active !== host) return@retryWhen false
                mutableState.update { it.copy(directory = RoomDirectory.UNAVAILABLE) }
                if (attempt == 0L) publishError(host, cause)
                delay(1_000L shl attempt.coerceAtMost(4L).toInt())
                active === host
            }.catch { publishError(host, it) }.collect { (rooms, ready) ->
                if (active !== host) return@collect
                val current = state.value
                val selected = current.selectedRoomId
                if (selected != null && current.rooms.any { it.id == selected && it.membership == DirectMembership.WAITING } &&
                    rooms.none { it.id == selected }
                ) closeRoom()
                mutableState.update {
                    val directory = if (ready) RoomDirectory.READY else it.directory
                    it.copy(rooms = rooms, directory = directory)
                }
            }
        }
        host.scope.launch {
            try {
                session.followFriendGroupInvites(state.map { it.rooms }.distinctUntilChanged()) {
                    if (active === host) publishError(host, DirectChatFailure(DirectChatFailureReason.UNSUPPORTED_ENCRYPTION))
                }
            } catch (_: DirectChatFailure) {
                // Sync owns session failures. Manual actions remain available in the requests list.
            }
        }
        host.scope.launch {
            delay(8_000L)
            if (active === host) mutableState.update {
                if (it.directory == RoomDirectory.READING) it.copy(directory = RoomDirectory.UNAVAILABLE) else it
            }
        }
        host.scope.launch { publishTyping(host) }
    }

    fun setVisiblePreviews(session: AndroidMatrixSession, source: Any, roomIds: Set<String>) {
        val host = active?.takeIf { it.session === session } ?: return
        // A departing pane or Activity may dispose after its replacement has reported.
        if (roomIds.isEmpty() && host.previewSource !== source) return
        host.previewSource = source.takeIf { roomIds.isNotEmpty() }
        host.visiblePreviews.value = roomIds
    }

    suspend fun detach() = withContext(Dispatchers.Main.immediate) {
        val host = active
        active = null
        host?.visiblePreviews?.value = emptySet()
        history = null
        timelineWatcher = null
        peerTypingWatcher = null
        groupRosterWatcher = null
        redactionWatcher = null
        mutableGroupRoster.value = null
        mutableState.value = DirectChatUiState(directory = RoomDirectory.READING)
        host?.job?.cancelAndJoin()
        host?.imageDrafts?.values?.forEach { it.bytes.fill(0) }
        host?.imageDrafts?.clear()
    }

    fun openRoom(roomId: String) {
        val host = active ?: return
        if (state.value.selectedRoomId == roomId) return
        resetRoomMetadata(host)
        val selection = DirectHistorySelection(roomId).also { history = it }
        mutableState.update { it.copy(selectedRoomId = roomId, timeline = DirectTimeline(loadingHistory = true), peerTyping = false,
            error = null, imageDraft = host.imageDrafts[roomId]?.reference, roomOptionsUpdating = false, roomOptionsFailed = false,
            redactionRevision = 0, lastRedactedEventId = null, historyReconnect = 0) }
        watchTimeline(host, selection)
        redactionWatcher?.cancel()
        redactionWatcher = host.scope.launch {
            host.session.observeMessageRedactions(roomId).catch { if (it is CancellationException) throw it }.collect { target ->
                if (active === host && history === selection) mutableState.update {
                    it.copy(redactionRevision = it.redactionRevision + 1, lastRedactedEventId = target)
                }
            }
        }
        groupRosterWatcher?.cancel()
        mutableGroupRoster.value = null
        groupRosterWatcher = host.scope.launch {
            host.session.observeGroupMembers(roomId).catch { emit(null) }.collect { roster ->
                if (active === host && history === selection) mutableGroupRoster.value = roster
            }
        }
        peerTypingWatcher = host.scope.launch {
            host.session.observeDirectTyping(roomId)
                .catch { emit(false) }
                .collect { typing ->
                    if (active === host && history === selection) {
                        mutableState.update { it.copy(peerTyping = typing) }
                    }
                }
        }
    }

    fun closeRoom() {
        active?.let(::resetRoomMetadata)
        history = null
        timelineWatcher?.cancel()
        timelineWatcher = null
        redactionWatcher?.cancel()
        redactionWatcher = null
        groupRosterWatcher?.cancel()
        groupRosterWatcher = null
        mutableGroupRoster.value = null
        mutableState.update { it.copy(selectedRoomId = null, timeline = DirectTimeline(), peerTyping = false, error = null,
            imageDraft = null, roomOptionsUpdating = false, roomOptionsFailed = false, redactionRevision = 0,
            lastRedactedEventId = null, historyReconnect = 0) }
    }

    fun setRoomOption(roomId: String, option: DirectRoomOption, enabled: Boolean) {
        val host = active ?: return
        val selection = history?.takeIf { it.roomId == roomId } ?: return
        val snapshot = state.value
        val room = snapshot.rooms.firstOrNull { it.id == roomId && it.membership == DirectMembership.JOINED } ?: return
        if (snapshot.roomOptionsUpdating || room.hasOption(option) == enabled) return
        mutableState.update { it.copy(roomOptionsUpdating = true, roomOptionsFailed = false) }
        host.scope.launch {
            val confirmed = try {
                host.session.setDirectRoomOption(roomId, option, enabled)
                withTimeoutOrNull(ROOM_OPTION_SYNC_MS) {
                    state.first { current ->
                        current.rooms.firstOrNull { it.id == roomId }?.hasOption(option) == enabled
                    }
                } != null
            } catch (_: DirectChatFailure) {
                false
            }
            if (active === host && history === selection) {
                mutableState.update { it.copy(roomOptionsUpdating = false, roomOptionsFailed = !confirmed) }
            }
        }
    }

    private fun DirectRoom.hasOption(option: DirectRoomOption): Boolean = when (option) {
        DirectRoomOption.PINNED -> pinned
        DirectRoomOption.MUTED -> muted
    }

    private fun resetRoomMetadata(host: Active) {
        host.recallBatch?.cancel()
        host.typingActivity = null
        host.typingChanged.trySend(Unit)
        host.readJob?.cancel()
        host.pendingRead = null
        peerTypingWatcher?.cancel()
        peerTypingWatcher = null
    }

    fun requestContact(identifier: String) = launchAction { host ->
        val roomId = host.session.addContactByIdentifier(identifier)
        if (active === host) openRoom(roomId)
    }

    /** Use the verified identity, including older accounts without a numeric UID.
     * The existing encrypted self-room path rechecks the synced directory before creation. */
    fun requestSelfChat(session: AndroidMatrixSession, ownerId: String) {
        if (active?.session !== session) return
        launchAction { host ->
            val roomId = host.session.addContact(ownerId)
            if (active === host) openRoom(roomId)
        }
    }

    suspend fun createGroup(name: String, users: Set<String>): String? {
        val host = beginAction() ?: return null
        var roomId: String? = null
        val succeeded = host.scope.async {
            runAction(host) { roomId = host.session.createGroup(name, users) }
        }.await()
        return roomId.takeIf { succeeded && host === active }
    }

    fun changeGroup(session: AndroidMatrixSession, ownId: String, roomId: String, action: GroupSettingsAction) {
        if (active?.session !== session) return
        val selection = history?.takeIf { it.roomId == roomId } ?: return
        val host = beginAction() ?: return
        host.scope.launch {
            runAction(host, selection) {
                if (active !== host || history !== selection) return@runAction
                if (!state.value.canChangeGroup(roomId, ownId, groupRoster.value, action)) {
                    throw DirectChatFailure(DirectChatFailureReason.CHAT_NOT_READY)
                }
                when (action) {
                    is GroupSettingsAction.Invite -> session.inviteGroupMember(roomId, action.userId)
                    is GroupSettingsAction.Remove -> session.removeGroupMember(roomId, action.userId)
                    is GroupSettingsAction.Rename -> session.renameGroup(roomId, action.name.trim())
                    is GroupSettingsAction.Highlight -> session.setGroupHighlight(roomId, action.eventId, action.enabled)
                    is GroupSettingsAction.PublishAnnouncement -> {
                        session.announceGroup(roomId, action.text.trim())
                        return@runAction // queued, delivery is tracked by the ordinary encrypted outbox
                    }
                    is GroupSettingsAction.SetOwnNickname ->
                        session.setOwnGroupNickname(roomId, action.name, action.previousName)
                    GroupSettingsAction.Leave -> {
                        session.leaveGroup(roomId)
                        if (active === host) {
                            clearImage(roomId)
                            if (state.value.selectedRoomId == roomId) closeRoom()
                        }
                        return@runAction
                    }
                }
                // A successful request can precede sync. Keep the controls disabled until the
                // observed roster/title changes; never fabricate membership or retry a mutation.
                val confirmed = withTimeoutOrNull(ROOM_OPTION_SYNC_MS) {
                    combine(state, groupRoster) { current, roster ->
                        history !== selection || current.selectedRoomId != roomId ||
                            action.isSynced(roomId, ownId, current.rooms, roster)
                    }.first { it }
                }
                if (confirmed == null) throw DirectChatFailure(DirectChatFailureReason.CHAT_NOT_READY)
                if (action is GroupSettingsAction.Rename && active === host) {
                    host.scope.launch {
                        try { session.groupDirectory.info(roomId) }
                        catch (_: io.github.kangqiovo.rinlo.chat.GroupDirectoryException) {
                            // The rename is already synced. The next profile read also refreshes the directory.
                        }
                    }
                }
            }
        }
    }

    fun canChangeGroupAvatar(roomId: String): Boolean = state.value.selectedRoomId == roomId && !state.value.busy &&
        groupRoster.value?.let { it.roomId == roomId && it.canChangeAvatar } == true

    fun changeGroupAvatar(roomId: String, jpeg: ByteArray?) {
        val host = active?.takeIf { canChangeGroupAvatar(roomId) }?.let { beginAction() }
        if (host == null) {
            jpeg?.fill(0)
            return
        }
        host.scope.launch {
            runAction(host) { host.session.changeGroupAvatar(roomId, jpeg) }
        }.invokeOnCompletion { jpeg?.fill(0) }
    }

    fun acceptContact(roomId: String) = launchAction { host ->
        host.session.acceptContact(roomId)
        if (active === host) openRoom(roomId)
    }

    fun removeContact(roomId: String, peerId: String) {
        if (!isJoinedSelection(roomId)) return
        val selected = history
        launchAction { host ->
            if (history !== selected || !isJoinedSelection(roomId) || state.value.rooms.none {
                    it.id == roomId && it.peerId == peerId && !it.isSelf && it.group == null
                }) throw DirectChatFailure(DirectChatFailureReason.CHAT_NOT_READY)
            host.session.removeContact(roomId, peerId)
            if (active === host) {
                clearImage(roomId)
                if (history === selected && state.value.selectedRoomId == roomId) closeRoom()
            }
        }
    }

    fun declineContact(roomId: String) = launchAction { host ->
        host.session.declineContact(roomId)
        if (active === host && state.value.selectedRoomId == roomId) closeRoom()
    }

    suspend fun reportMessage(roomId: String, id: String, category: ReportCategory): ReportOutcome =
        withContext(Dispatchers.Main.immediate) {
            val host = active?.takeIf { isJoinedSelection(roomId) } ?: return@withContext ReportOutcome.UNAVAILABLE
            val result = host.session.reportMessage(roomId, id, category)
            if (active === host && isJoinedSelection(roomId)) result else ReportOutcome.UNAVAILABLE
        }

    fun recallMessage(roomId: String, eventId: String) {
        if (!isJoinedSelection(roomId)) return
        launchAction { host -> host.session.recallMessage(roomId, eventId) }
    }

    fun observeRecallSelection(roomId: String, eventIds: Set<String>) = flow {
        val selected = history?.takeIf { it.roomId == roomId } ?: return@flow
        val host = active?.takeIf { isJoinedSelection(roomId) } ?: return@flow
        emitAll(host.session.observeRecallSelection(roomId, eventIds)
            .takeWhile { active === host && history === selected && isJoinedSelection(roomId) })
    }.catch { failure ->
        if (failure is CancellationException) throw failure
        emit(eventIds.map { MessageRecallEntry(it, MessageRecallStatus.Unavailable) })
    }

    suspend fun recallSelected(roomId: String, eventIds: Set<String>): List<MessageRecallEntry> =
        withContext(Dispatchers.Main.immediate) {
            if (eventIds.isEmpty() || !isJoinedSelection(roomId)) return@withContext emptyList()
            val selected = history?.takeIf { it.roomId == roomId } ?: return@withContext emptyList()
            val host = beginAction() ?: return@withContext emptyList()
            fun stillOpen() = active === host && history === selected && isJoinedSelection(roomId)
            val operation = host.scope.async {
                submitSelectedRecalls(eventIds, ::stillOpen) { host.session.recallSelectedMessage(roomId, it) }
            }
            host.recallBatch = operation
            try {
                operation.await().takeIf { stillOpen() }.orEmpty()
            } finally {
                withContext(NonCancellable) { operation.cancelAndJoin() }
                if (host.recallBatch === operation) {
                    host.recallBatch = null
                    if (active === host) mutableState.update { it.copy(busy = false) }
                }
            }
        }

    suspend fun sendMessage(
        roomId: String,
        text: String,
        replyTo: String? = null,
        originalQuality: Boolean = false,
        aiGenerated: Boolean = false,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        val selected = state.value
        if (selected.selectedRoomId != roomId || selected.rooms.none {
                it.id == roomId && it.membership == DirectMembership.JOINED
            }
        ) return@withContext false
        val host = beginAction() ?: return@withContext false
        val image = host.imageDrafts[roomId]
        updateTyping(roomId, false)
        host.scope.async {
            val sent = runManualAction(host, roomId) {
                if (image == null) host.session.sendDirectMessage(roomId, text, replyTo, aiGenerated = aiGenerated)
                else host.session.sendDirectImage(roomId, image.bytes.copyOf(), text, replyTo, originalQuality, aiGenerated = aiGenerated)
            }
            if (sent && image != null && host.imageDrafts[roomId] === image) clearImage(roomId)
            sent
        }.await()
    }

    suspend fun stageImage(roomId: String, bytes: ByteArray): Boolean = withContext(Dispatchers.Main.immediate) {
        try {
            val host = active ?: return@withContext false
            if (!isJoinedSelection(roomId) || state.value.busy || bytes.isEmpty() || bytes.size > ChatImageLimit) {
                return@withContext false
            }
            val previousDraftBytes = host.imageDrafts[roomId]?.bytes?.size ?: 0
            val heldBytes = host.imageDrafts.values.sumOf { it.bytes.size }
            if (heldBytes - previousDraftBytes + bytes.size > DraftImageBudget) return@withContext false
            val draft = ImageDraft(DirectImageDraft(roomId, ++host.lastImageDraftId), bytes.copyOf())
            host.imageDrafts.put(roomId, draft)?.bytes?.fill(0)
            mutableState.update { it.copy(imageDraft = draft.reference, error = null) }
            true
        } finally {
            bytes.fill(0)
        }
    }

    fun draftImage(roomId: String, draftId: Long): ByteArray? =
        active?.imageDrafts?.get(roomId)?.takeIf { it.reference.id == draftId }?.bytes?.copyOf()

    fun clearImage(roomId: String) {
        active?.imageDrafts?.remove(roomId)?.bytes?.fill(0)
        mutableState.update { if (it.imageDraft?.roomId == roomId) it.copy(imageDraft = null) else it }
    }

    suspend fun sendContactCard(roomId: String, card: DirectContactCard): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!isJoinedSelection(roomId)) return@withContext false
        val host = beginAction() ?: return@withContext false
        // The picker owns this request. Its timeout or disposal must cancel pending
        // authorization even if the account still exists. Leave SDK outbox entries alone.
        runAction(host) {
            currentCoroutineContext().ensureActive()
            val request = host.scope.async { host.session.sendDirectContactCard(roomId, card) }
            try {
                request.await()
            } finally {
                request.cancel()
            }
        }
    }

    suspend fun sendLocation(roomId: String, location: DirectLocation): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!isJoinedSelection(roomId)) return@withContext false
        val host = beginAction() ?: return@withContext false
        host.scope.async { runManualAction(host, roomId) { host.session.sendDirectLocation(roomId, location) } }.await()
    }

    suspend fun sendImage(roomId: String, bytes: ByteArray): Boolean = withContext(Dispatchers.Main.immediate) {
        try {
            if (!isJoinedRoom(roomId)) return@withContext false
            val host = beginAction() ?: return@withContext false
            updateTyping(roomId, false)
            // The UI may release its buffer before this account's submission completes.
            val copy = bytes.copyOf()
            host.scope.async {
                try {
                    runManualAction(host, roomId) { host.session.sendDirectImage(roomId, copy) }
                } finally {
                    copy.fill(0)
                }
            }.await()
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun loadImage(roomId: String, eventId: String, preview: Boolean): ByteArray? =
        withContext(Dispatchers.Main.immediate) {
            if (!isJoinedSelection(roomId)) return@withContext null
            val host = active ?: return@withContext null
            val selection = history ?: return@withContext null
            var received: ByteArray? = null
            val download = host.scope.async {
                host.session.loadDirectImage(roomId, eventId, preview, cacheOnly = mediaOffline.value).also { received = it }
            }
            try {
                val result = download.await()
                if (active === host && history === selection && isJoinedSelection(roomId) &&
                    state.value.lastRedactedEventId != eventId
                ) result.also { received = null } else null
            } finally {
                if (!download.isCompleted) withContext(NonCancellable) { download.cancelAndJoin() }
                received?.fill(0)
            }
        }

    private fun isJoinedRoom(roomId: String): Boolean =
        state.value.rooms.any { it.id == roomId && it.membership == DirectMembership.JOINED }

    fun updateTyping(roomId: String, typing: Boolean) {
        val host = active ?: return
        if (typing) {
            if (!isJoinedSelection(roomId)) return
            host.typingActivity = TypingActivity(roomId, SystemClock.elapsedRealtime())
        } else {
            if (host.typingActivity?.roomId != roomId) return
            host.typingActivity = null
        }
        host.typingChanged.trySend(Unit)
    }

    /** One serial writer per owner conflates edits and times out even when no stop event arrives. */
    private suspend fun publishTyping(host: Active) {
        var announcedRoom: String? = null
        var nextRefreshAt = 0L
        var nextStartAt = 0L
        while (active === host) {
            val now = SystemClock.elapsedRealtime()
            val activity = host.typingActivity?.takeIf {
                now - it.lastInputAt < LOCAL_TYPING_IDLE_MS && isJoinedSelection(it.roomId)
            }
            if (announcedRoom != null && announcedRoom != activity?.roomId) {
                sendTyping(host, announcedRoom, false)
                announcedRoom = null
                continue
            }
            if (activity == null) {
                host.typingChanged.receive()
                continue
            }
            val nextUpdate = if (announcedRoom == null) nextStartAt else nextRefreshAt
            if (now >= nextUpdate) {
                // Record the attempt as well: a cancelled HTTP call may already have reached the server.
                announcedRoom = activity.roomId
                nextStartAt = now + LOCAL_TYPING_START_MIN_MS
                nextRefreshAt = now + LOCAL_TYPING_REFRESH_MS
                sendTyping(host, activity.roomId, true)
            } else {
                val wait = minOf(nextUpdate, activity.lastInputAt + LOCAL_TYPING_IDLE_MS) - now
                withTimeoutOrNull(wait) { host.typingChanged.receive() }
            }
        }
    }

    private suspend fun sendTyping(host: Active, roomId: String, typing: Boolean) {
        withTimeoutOrNull(METADATA_REQUEST_MS) {
            try {
                host.session.setDirectTyping(roomId, typing)
            } catch (_: DirectChatFailure) {
                // Ephemeral presence failures never replace the chat or expose network errors.
            }
        }
    }

    fun markRead(roomId: String, eventId: String) {
        val host = active ?: return
        val request = ReadRequest(roomId, eventId)
        if (!isNewestReadable(request) || host.lastRead == request || host.pendingRead == request) return
        host.readJob?.cancel()
        host.pendingRead = request
        host.readJob = host.scope.launch {
            try {
                val delivered = deliverReadReceipt(
                    current = { active === host && host.pendingRead === request && isNewestReadable(request) },
                    submit = { host.session.markDirectRead(roomId, eventId) },
                )
                if (delivered && active === host) host.lastRead = request
            } finally {
                if (host.pendingRead === request) host.pendingRead = null
            }
        }
    }

    private val joinedSelection = JoinedRoomSelection()
    private fun isJoinedSelection(roomId: String) = joinedSelection.contains(state.value, roomId)

    private fun isNewestReadable(request: ReadRequest): Boolean =
        isJoinedSelection(request.roomId) && state.value.timeline.atLatest && state.value.timeline.messages.lastOrNull {
            it.groupChange == null && !it.own && it.status == DirectMessageStatus.SENT && it.eventId != null
        }?.eventId == request.eventId

    fun moveHistory(roomId: String, action: DirectHistoryAction) {
        val host = active ?: return
        val selection = history?.takeIf { it.roomId == roomId } ?: return
        val snapshot = state.value
        if (snapshot.selectedRoomId != roomId) return
        val restart = timelineWatcher?.isActive != true
        val next = if (restart && snapshot.timeline.archivedThrough != null && action == DirectHistoryAction.OLDER) {
            snapshot.timeline.copy(loadingHistory = true, historyLoadFailed = false)
        } else selection.move(snapshot.timeline, action, isJoinedSelection(roomId))
        if (next !== snapshot.timeline) {
            mutableState.update { it.acceptTimelineSnapshot(roomId, next) }
        }
        if (restart) watchTimeline(host, selection)
    }

    fun setTimelineViewport(roomId: String, followsLatest: Boolean) {
        history?.takeIf { it.roomId == roomId }?.viewport(followsLatest)
    }

    fun refreshLocalHistory(session: AndroidMatrixSession, roomId: String) {
        val host = active?.takeIf { it.session === session } ?: return
        val selection = history?.takeIf { it.roomId == roomId } ?: return
        // A cancelled locate/prefetch must not keep the new cursor in a permanent loading state.
        host.readJob?.cancel()
        host.pendingRead = null
        selection.stopped(state.value.timeline)
        selection.viewport(true)
        mutableState.update { it.acceptTimelineSnapshot(roomId, DirectTimeline(loadingHistory = true)) }
        watchTimeline(host, selection)
    }

    fun setTimelineConnection(roomId: String, online: Boolean?) {
        val host = active ?: return
        val selection = history?.takeIf { it.roomId == roomId } ?: return
        if (!selection.connection(online?.takeIf { isJoinedSelection(roomId) }, state.value.timeline)) return
        // An offline read may have exhausted all retries or still be backing off.
        // Only a new, uninterrupted viewport check may make another attempt.
        if (host.pendingRead?.roomId == roomId) {
            host.readJob?.cancel()
            host.pendingRead = null
        }
        mutableState.update { it.copy(historyReconnect = it.historyReconnect + 1) }
    }

    fun dismissError() = mutableState.update { it.copy(error = null) }

    private fun watchTimeline(host: Active, selection: DirectHistorySelection) {
        timelineWatcher?.cancel()
        timelineWatcher = host.scope.launch {
            host.session.observeDirectHistoryWindow(
                selection.roomId, selection.actions.receiveAsFlow(), selection.followsLatest, selection.visibleConnection,
            )
                .catch { failure ->
                    if (active !== host || history !== selection) return@catch
                    publishError(host, failure)
                    val stopped = selection.stopped(state.value.timeline)
                    mutableState.update { it.acceptTimelineSnapshot(selection.roomId, stopped) }
                }
                .collect { timeline ->
                    if (active !== host || history !== selection) return@collect
                    val displayed = selection.snapshot(timeline, isJoinedSelection(selection.roomId))
                    mutableState.update { it.acceptTimelineSnapshot(selection.roomId, displayed) }
                }
        }
    }

    private fun launchAction(action: suspend (Active) -> Unit) {
        val host = beginAction() ?: return
        host.scope.launch { runAction(host) { action(host) } }
    }

    private fun beginAction(): Active? {
        val host = active ?: return null
        if (state.value.busy) return null
        mutableState.update { it.copy(busy = true, error = null) }
        return host
    }

    // Keep manual ownership until the account's SDK operation finishes, even across rotation.
    private suspend fun runManualAction(host: Active, roomId: String, action: suspend () -> Unit): Boolean =
        sendManualReply(roomId, { AutoReplySession.request }) { runAction(host, action = action) }

    private suspend fun runAction(
        host: Active, selection: DirectHistorySelection? = null, action: suspend () -> Unit,
    ): Boolean = try {
        action()
        active === host
    } catch (failure: DirectChatFailure) {
        if (selection == null || history === selection) publishError(host, failure)
        false
    } finally {
        if (active === host) mutableState.update { it.copy(busy = false) }
    }

    private fun publishError(host: Active, failure: Throwable) {
        if (failure is CancellationException) throw failure
        if (active !== host) return
        val reason = (failure as? DirectChatFailure)?.reason ?: DirectChatFailureReason.OPERATION_FAILED
        mutableState.update { it.copy(error = reason) }
    }

    private companion object {
        const val DraftImageBudget = 32 * 1024 * 1024
        const val LOCAL_TYPING_IDLE_MS = 5_000L
        const val LOCAL_TYPING_START_MIN_MS = 2_000L
        const val LOCAL_TYPING_REFRESH_MS = 7_000L
        const val METADATA_REQUEST_MS = 3_000L
        const val ROOM_OPTION_SYNC_MS = 6_000L
    }
}

/** Each entry requires the same visit to the same room. An in-flight request can already
 * have reached the server when we leave. Never initiate another one after leaving. */
internal suspend fun submitSelectedRecalls(
    requested: Set<String>,
    current: () -> Boolean,
    submit: suspend (String) -> MessageRecallEntry,
): List<MessageRecallEntry> {
    val result = ArrayList<MessageRecallEntry>(requested.size)
    for (id in requested) {
        currentCoroutineContext().ensureActive()
        if (!current()) return emptyList()
        result += try {
            submit(id)
        } catch (failure: DirectChatFailure) {
            // CHAT_NOT_READY also represents a request timeout while the user is still
            // in the same room. Only a user-confirmed retry may submit it again.
            val status = when (failure.reason) {
                DirectChatFailureReason.RECALL_EXPIRED -> MessageRecallStatus.Expired
                DirectChatFailureReason.RECALL_UNAVAILABLE,
                DirectChatFailureReason.SESSION_UNAVAILABLE -> MessageRecallStatus.Unavailable
                else -> MessageRecallStatus.Failed
            }
            MessageRecallEntry(id, status)
        }
    }
    return result.takeIf { current() }.orEmpty()
}

// Only retry a previously viewed event. A newer event must independently pass the viewport check.
internal suspend fun deliverReadReceipt(
    current: () -> Boolean,
    submit: suspend () -> Boolean,
    waitFor: suspend (Long) -> Unit = { delay(it) },
): Boolean {
    for (pause in listOf(120L, 1_000L, 4_000L, 12_000L)) {
        waitFor(pause)
        if (!current()) return false
        val result = try {
            withTimeoutOrNull(3_000L) { submit() }
        } catch (failure: DirectChatFailure) {
            if (failure.reason != DirectChatFailureReason.OPERATION_FAILED) return false
            null
        }
        // A false result is an explicit rejection by the SDK. Only transient failures need retrying.
        if (result != null) return result
    }
    return false
}

internal fun DirectChatUiState.acceptTimelineSnapshot(roomId: String, snapshot: DirectTimeline): DirectChatUiState =
    if (selectedRoomId == roomId) copy(timeline = snapshot) else this
