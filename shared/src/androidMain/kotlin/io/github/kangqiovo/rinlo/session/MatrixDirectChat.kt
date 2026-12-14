package io.github.kangqiovo.rinlo.session

import io.github.kangqiovo.rinlo.chat.ReportCategory
import io.github.kangqiovo.rinlo.chat.ReportOutcome
import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.room.toFlowList
import de.connect2x.trixnity.client.store.OlmCryptoStore
import de.connect2x.trixnity.client.store.Room
import de.connect2x.trixnity.client.store.RoomOutboxMessage
import de.connect2x.trixnity.client.store.RoomTimelineStore
import de.connect2x.trixnity.client.store.RoomUserReceipts
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.client.store.joinedMemberCount
import de.connect2x.trixnity.client.user
import de.connect2x.trixnity.clientserverapi.client.SyncEvents
import de.connect2x.trixnity.clientserverapi.client.SyncState
import de.connect2x.trixnity.clientserverapi.model.sync.Sync
import de.connect2x.trixnity.clientserverapi.model.room.CreateRoom
import de.connect2x.trixnity.core.ClientEventEmitter.Priority
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.InitialStateEvent
import de.connect2x.trixnity.core.model.events.m.DirectEventContent
import de.connect2x.trixnity.core.model.events.m.Mentions
import de.connect2x.trixnity.core.model.events.m.ReceiptType
import de.connect2x.trixnity.core.model.events.m.RelatesTo
import de.connect2x.trixnity.core.model.events.m.TagEventContent
import de.connect2x.trixnity.core.model.events.m.TypingEventContent
import de.connect2x.trixnity.core.model.events.roomIdOrNull
import de.connect2x.trixnity.core.model.events.m.room.CreateEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptionEventContent
import de.connect2x.trixnity.core.model.events.m.room.HistoryVisibilityEventContent
import de.connect2x.trixnity.core.model.events.m.room.JoinRulesEventContent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.events.m.room.RedactionEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.FileBased.File as FileMessage
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.FileBased.Image
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.Location as MatrixLocation
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent.TextBased.Text
import de.connect2x.trixnity.core.model.keys.EncryptionAlgorithm
import de.connect2x.trixnity.core.subscribeContentAsFlow
import de.connect2x.trixnity.crypto.olm.MegolmEncryptionService
import io.github.kangqiovo.rinlo.chat.AutoReplyPrefix
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import io.github.kangqiovo.rinlo.chat.DirectIncoming
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import io.github.kangqiovo.rinlo.chat.MomentsMediaLink
import io.github.kangqiovo.rinlo.chat.MomentsPostLink
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.DirectRoomOption
import io.github.kangqiovo.rinlo.chat.isPendingDirectInvitation
import io.github.kangqiovo.rinlo.chat.DirectTimeline
import io.github.kangqiovo.rinlo.chat.GroupMessageReader
import io.github.kangqiovo.rinlo.chat.ForwardedRecord
import io.github.kangqiovo.rinlo.chat.MergedForwardFailure
import io.github.kangqiovo.rinlo.chat.MergedForwardResult
import io.github.kangqiovo.rinlo.chat.MessageRecallEntry
import io.github.kangqiovo.rinlo.chat.MessageRecallStatus
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import io.ktor.http.Url
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ChatUploadProgress(
    val roomId: String,
    val messageId: String,
    val transferred: Long,
    val total: Long?,
) {
    override fun toString() = "ChatUploadProgress(redacted)"
}

/** Reads and writes through the one SDK owner. No second history or contacts database. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class MatrixDirectChat(
    private val sdk: MatrixClient,
    ciphertextScratchDirectory: File,
    val timings: CallTimings? = null,
    private val recallClock: MessageRecallClock = MessageRecallClock(),
    private val sessionAcceptsForwarding: () -> Boolean = { false },
) {
    private val images = EncryptedDirectImages(sdk)
    private val files = EncryptedChatFiles(sdk, ciphertextScratchDirectory)
    private val groups = MatrixGroups(sdk) { sessionOpen.value }
    val groupTransport = MatrixGroupTransport(sdk, ::ownsForwarding, ::requireJoinedPeer) { id ->
        if (RoomId.isValid(id)) groups.roster(RoomId(id)).first() else null
    }
    private val peerRefresh = Mutex()
    private val localHistory = LocalChatHistory(sdk)
    private val historyLimits = timings?.historyLimits ?: MutableStateFlow(LocalHistoryLimits())
    private fun cutoff(room: RoomId) = historyLimits.map { it[room.full] }.distinctUntilChanged()
    private fun TimelineEvent.visibleIn(room: RoomId) = event.roomId == room &&
        historyLimits.value.allows(room.full, event.originTimestamp)
    val historyRetries = HistoryDecryptionRetries()
    private val delivery = ChatOutboxDelivery(
        read = { roomId, txn -> sdk.room.getOutbox(roomId, txn).first() },
        retryOriginal = { roomId, txn -> sdk.room.retrySendMessage(roomId, txn) },
    )
    private val membershipUpdates = timings?.let { MatrixContactUpdates(sdk, it) }
    private val contactDecisions = MatrixContactDecisions(sdk) { room, id ->
        // A declined DM may no longer appear in roomList(). Read the actual SDK mute tag.
        sdk.room.getAccountData(room, TagEventContent::class).first()?.tags?.containsKey(MutedRoomTag) != true &&
            membershipUpdates?.journal?.updates?.value?.none { it.id == id && (!it.unread || it.silent) } != false
    }
    private val sessionOpen = MutableStateFlow(true)
    val calls = MatrixCallSessions(sdk, ::ownsForwarding, ::requireJoinedPeer,
        local = { room, stored -> localPreview(room, stored).first() },
        limits = historyLimits,
    ) { room ->
        joinedRoom(room).first()?.let { peer ->
            val tags = sdk.room.getAccountData(room, TagEventContent::class).first()?.tags
            peer.copy(muted = tags?.containsKey(MutedRoomTag) == true)
        }
    }
    private val forwardMutex = Mutex()
    private val forwardingStaging = MatrixForwardStaging(
        sdk.api.room, sdk.userId, ::ownsForwarding,
        loadAudience = { roomId ->
            when (val audience = requireJoinedRoom(roomId)) {
                is RoomAudience.Direct -> MatrixForwardAudience.Direct(audience.peer)
                RoomAudience.Group -> MatrixForwardAudience.Group
            }
        },
        readDecrypted = { roomId, eventId -> decryptedEvent(roomId, eventId, fetch = ZERO) },
        visible = { proof -> historyLimits.value.allows(proof.roomId.full, proof.sentAt) },
        mayUploadDocument = { id -> sdk.groupFileAccess(id).mayUpload },
        resolveCards = { ids -> sdk.authorizedContactCards(ids) },
    )
    private val mergedForwarder = MatrixForwardBundleDelivery(sdk, MatrixForwardBundlePreparation(
        forwardingStaging, sdk.userId.domain, ::ownsForwarding, ::forwardedLabels, files::reencryptForForward,
    ), ::ownsForwarding)
    private val forwarder = MatrixForwardSubmit(sdk, forwardingStaging, files, mergedForwarder, ::ownsForwarding)
    private val managedRecalls = sdk.baseUrl == Url(RINLO_SERVER_URL) && sdk.userId.domain == RINLO_SERVER_NAME

    private sealed interface RoomAudience {
        data class Direct(val peer: UserId) : RoomAudience
        data object Group : RoomAudience
    }
    // Only accessed by serial session mutations. Covers the gap between create acknowledgment
    // and the SDK's sync of membership/m.direct. The SDK remains the durable source of truth.
    private val awaitingRoomSync = mutableMapOf<UserId, RoomId>()

    private fun directMappings() = sdk.user.getAccountData(DirectEventContent::class)
        .map { it?.mappings.orEmpty() }
        .distinctUntilChanged()

    fun rooms(): Flow<List<DirectRoom>> = roomList(withPreviews = true)

    suspend fun changeLocalHistory(room: String, restore: Boolean, selected: () -> Boolean): Boolean {
        val store = timings ?: return false
        fun current() = ownsForwarding() && selected()
        if (!RoomId.isValid(room) || !current()) return false
        val id = RoomId(room)
        if (joinedRoom(id).first() == null) return false
        // Bind the cut to a locally persisted server event. A shifted device clock must
        // not hide tomorrow's messages, and clearing must never fetch, redact or mark read.
        val through = if (restore) null else {
            val head = sdk.room.getById(id).first()?.lastRelevantEventId ?: return false
            val event = sdk.di.get<RoomTimelineStore>().get(head, id).first()?.event ?: return false
            if (event.roomId != id || event.id != head) return false
            event.originTimestamp
        }
        return store.changeHistory(room, through, ::current)
    }

    @Volatile private var coldResume = false

    fun beginNotificationWake(resume: Boolean = true, cold: Boolean = false) {
        coldResume = resume && cold
        contactDecisions.beginWake(allowRepair = coldResume)
        if (resume) membershipUpdates?.beginWake()
    }

    suspend fun notificationSnapshot(
        chat: Boolean, contacts: Boolean, readCounts: suspend () -> Map<String, Int>,
    ): MatrixWakeSnapshot {
        val snapshot = wakeRoomProjection(
            sdk.userId, { roomList(withOptions = true).first() }, readCounts,
            checkContactDecisions = contacts && coldResume,
        ) { room ->
            val id = RoomId(room.id)
            // Never fetch the roster of every pending invite on a cold wake.
            if (sdk.room.getById(id).first()?.joinedMemberCount != 2L) return@wakeRoomProjection false
            val peer = UserId(room.peerId)
            val invite = sdk.user.getById(id, peer).first()?.event as? StateEvent<*> ?: return@wakeRoomProjection false
            if (!isPendingWakeInvite(sdk.userId, id, peer, invite)) return@wakeRoomProjection false
            reconcileDirectInvite(id, peer, invite, wake = true)
        }
        val allRooms = snapshot.rooms
        val counts = snapshot.counts
        val rooms = allRooms.filter { room ->
            !room.muted && !room.isSelf && (
                contacts && room.membership == DirectMembership.INVITED ||
                    chat && room.membership == DirectMembership.JOINED && counts.getOrDefault(room.id, 0) > 0
                )
        }
        // The normal UI subscription starts with empty previews. Resolve only unread
        // local entries here, with no timeline fetch and no outgoing outbox preview.
        val previews = mutableMapOf<String, DirectMessage>()
        withTimeoutOrNull(3_500L) {
            for (room in rooms) {
                val audience = room.joinedAudience() ?: continue
                val id = RoomId(room.id)
                try {
                    val event = sdk.room.getById(id).first()?.lastRelevantEventId ?: continue
                    roomPreview(id, event, audience, includePending = false).first()?.let { previews[room.id] = it }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // No local keys, no text. Retain just this conversation's count.
                }
            }
        }
        val candidates = membershipUpdates?.pendingDecisions().orEmpty()
        val settled = mutableSetOf<String>()
        val decisions = if (contacts) contactDecisions.drainWake(candidates, settled) else {
            contactDecisions.discardWake()
            candidates.mapTo(settled) { it.id }
            emptyList()
        }
        val verified = decisions.mapTo(mutableSetOf()) { it.eventId }
        val retired = membershipUpdates?.journal?.settleDecisions(settled - verified) != false
        val retry = !retired || candidates.any { it.id !in settled }
        val limits = historyLimits.value
        return MatrixWakeSnapshot(rooms.map { room ->
            room.copy(localHistoryCleared = limits[room.id] != null,
                preview = previews[room.id]?.takeIf { limits.allows(room.id, it.timestamp) })
        } + allRooms.filter { it.muted }, counts, decisions, snapshot.retryPendingChats, retry) { published ->
            val confirmed = published && membershipUpdates?.journal?.settleDecisions(verified) != false
            if (!confirmed) contactDecisions.retryDelivery(verified)
            confirmed
        }
    }

    fun contactInvitationDecisions() = contactDecisions.observe()

    fun contactUpdates(): Flow<List<io.github.kangqiovo.rinlo.chat.ContactUpdate>> =
        membershipUpdates?.journal?.updates ?: flowOf(emptyList())

    fun markContactUpdatesRead(ids: Set<String>) = membershipUpdates?.journal?.markRead(ids) == true

    fun recordAdminUpdates(events: List<io.github.kangqiovo.rinlo.chat.ContactUpdate>) =
        membershipUpdates?.journal?.recordAdminUpdates(events) == true

    fun pauseContactInvitationDecisions() = contactDecisions.pause()

    private fun roomList(withPreviews: Boolean = false, withOptions: Boolean = withPreviews): Flow<List<DirectRoom>> =
        combine(sdk.room.getAll(), directMappings()) { rooms, mappings ->
            val mappedPeers = buildMap<RoomId, Set<UserId>> {
                mappings.forEach { (peer, roomIds) ->
                    roomIds.orEmpty().forEach { roomId -> put(roomId, get(roomId).orEmpty() + peer) }
                }
            }
            rooms.map { (id, room) ->
                val profiles = room.distinctUntilChanged().flatMapLatest { item ->
                    if (item == null) flowOf(MatrixRoomProfile(null, null))
                    else roomProjection(item, mappedPeers[id].orEmpty()).map { MatrixRoomProfile(it, item.lastRelevantEventId) }
                }
                val displayed = cutoff(id).flatMapLatest { through ->
                    val rows = if (!withPreviews) profiles.map { it.room }
                    else profiles.withRoomPreview { conversation, eventId ->
                        roomPreview(id, eventId, checkNotNull(conversation.joinedAudience()))
                    }
                    if (through == null) rows else rows.map { row ->
                        row?.copy(localHistoryCleared = true,
                            lastActivityAt = row.lastActivityAt?.takeIf { it > through })
                    }
                }.buffer(0)
                if (!withOptions) displayed else combine(
                    displayed,
                    sdk.room.getAccountData(id, TagEventContent::class),
                ) { conversation, data ->
                    conversation?.copy(
                        pinned = data?.tags?.containsKey(TagEventContent.TagName.Favourite) == true,
                        muted = data?.tags?.containsKey(MutedRoomTag) == true,
                    )
                }
            }
        }.flatMapLatest { roomFlows ->
            combineLatest(roomFlows).map { rooms ->
                rooms.filterNotNull().sortedWith(
                    compareByDescending<DirectRoom> { it.membership == DirectMembership.INVITED }
                        .thenByDescending { it.lastActivityAt }
                        .thenBy { it.id },
                )
            }
        }.distinctUntilChanged()

    suspend fun setRoomOption(room: String, option: DirectRoomOption, enabled: Boolean) {
        val roomId = RoomId(room)
        requireJoinedRoom(roomId)
        val tag = when (option) {
            DirectRoomOption.PINNED -> TagEventContent.TagName.Favourite
            DirectRoomOption.MUTED -> MutedRoomTag
        }
        if (enabled) sdk.api.room.setTag(sdk.userId, roomId, tag.name, TagEventContent.Tag()).getOrThrow()
        else sdk.api.room.deleteTag(sdk.userId, roomId, tag.name).getOrThrow()
    }

    private fun roomPreview(
        roomId: RoomId, eventId: EventId?, audience: RoomAudience, includePending: Boolean = true,
    ): Flow<DirectMessage?> {
        val latest: Flow<DirectMessage?> = if (eventId == null) flowOf(null) else sdk.di.get<RoomTimelineStore>().get(eventId, roomId)
            .flatMapLatest { item ->
                if (item == null || !audience.authorizes(roomId, item) && !audience.authorizesTombstone(roomId, item)) flowOf(null)
                else localPreview(roomId, item).transformLatest<TimelineEvent, DirectMessage?> { recent ->
                    val preview = visibleRoomPreview(recent, sdk.userId.full, (audience as? RoomAudience.Direct)?.peer?.full,
                        previous = { id ->
                            val updates = sdk.di.get<RoomTimelineStore>().get(id, roomId).flatMapLatest { stored ->
                                if (stored == null || stored.event.id != id || !audience.authorizes(roomId, stored) &&
                                    !audience.authorizesTombstone(roomId, stored)) flowOf(null)
                                else localPreview(roomId, stored)
                            }
                            // An outgoing hangup can decrypt before an incoming invite. Watch only
                            // that gap until its key arrives. Background notification reads never wait.
                            updates.firstPreviewEntry(includePending) { pending ->
                                emit(displayEvent(pending, roomId, audience, emptySet()))
                            }
                        },
                        display = { displayEvent(it, roomId, audience, emptySet()) },
                    )
                    emit(preview)
                }
            }
        val pending = if (includePending) pendingMessages(roomId) else flowOf(emptyList())
        return combine(latest, pending) { message, entries ->
            val recent = entries.asSequence().filter {
                (it.eventId == null || it.eventId != message?.eventId) && it.id != message?.id
            }.maxByOrNull { it.timestamp }
            if (recent != null && (message == null || recent.timestamp >= message.timestamp)) recent else message
        }.distinctUntilChanged().flatMapLatest { preview ->
            val shortened = preview?.copy(text = preview.text.take(PREVIEW_TEXT_LENGTH).trimEnd(Char::isHighSurrogate))
            if (shortened == null || shortened.own || audience != RoomAudience.Group || shortened.senderId == null) {
                flowOf(shortened)
            } else sdk.room.getState(roomId, MemberEventContent::class, shortened.senderId).map {
                shortened.copy(senderName = it?.content?.displayName?.takeIf(String::isNotBlank))
            }
        }
    }

    private fun localPreview(roomId: RoomId, item: TimelineEvent): Flow<TimelineEvent> {
        if (item.event.messageRedaction() != null) return flowOf(item.copy(content = null))
        val ciphertext = item.event.content as? MegolmEncryptedMessageEventContent ?: return flowOf(item)
        if (item.content?.isSuccess == true) return flowOf(item)
        @Suppress("UNCHECKED_CAST") // The preceding cast verifies the immutable event content type.
        val encryptedEvent = item.event as RoomEvent<MegolmEncryptedMessageEventContent>
        // The SDK's timeline service can request keys for unknown sessions or message indexes.
        // Preview only applies the SDK's local Megolm decryption to keys this device already has.
        return sdk.di.get<OlmCryptoStore>().getInboundMegolmSession(ciphertext.sessionId, roomId)
            .map { it?.firstKnownIndex }.distinctUntilChanged().map { firstIndex ->
                if (firstIndex == null) item else {
                    val decrypted = sdk.di.get<MegolmEncryptionService>().decryptMegolm(encryptedEvent).getOrNull()
                    if (decrypted == null) item else item.copy(content = Result.success(decrypted.content))
                }
            }
    }

    fun searchHistory(
        room: String, query: ChatHistoryQuery, after: String?, allowedLink: (String) -> Boolean,
    ): Flow<ChatHistorySearchPage> {
        val roomId = RoomId(room)
        val empty = flowOf(ChatHistorySearchPage(emptyList(), complete = true))
        if (!query.canSearch) return empty
        return joinedAudience(roomId).flatMapLatest { audience ->
            if (audience == null) return@flatMapLatest empty
            suspend fun match(item: TimelineEvent): DirectMessage? {
                if (!sessionOpen.value || !audience.authorizes(roomId, item)) return null
                val event = if (item.content?.isSuccess == true) item else localPreview(roomId, item).first()
                return displayEvent(event, roomId, audience, emptySet())?.takeIf { query.matches(it, allowedLink) }
            }
            scanLocalChatHistory(after, { cursor, maximum ->
                if (query.includeOlder) sdk.room.readJoinedHistoryBatch(roomId, cursor, maximum, historyLimits.value[room])
                else localHistory.loadBatch(roomId, cursor, maximum)
            }, ::match)
        }.flowOn(Dispatchers.Default).buffer(0).transformWhile { page ->
            emit(page)
            !page.complete
        }
    }

    private fun roomProjection(room: Room, mappedPeers: Set<UserId>): Flow<DirectRoom?> {
        fun project(create: CreateEventContent): Flow<DirectRoom?> = when (create.type) {
            RINLO_GROUP_ROOM_TYPE -> groups.room(room)
            SELF_CHAT_ROOM_TYPE -> if (mappedPeers.isEmpty() && room.membership == Membership.JOIN) selfRoom(room)
                else flowOf(null)
            null -> directRoom(room, mappedPeers)
            else -> flowOf(null)
        }
        return room.createEventContent?.let(::project)
            ?: sdk.room.getState(room.roomId, CreateEventContent::class).flatMapLatest {
                it?.content?.let(::project) ?: flowOf(null)
            }
    }

    // A lazy sync can advance the room count to two while the user index
    // still contains our original invite. Never infer acceptance from the count.
    private fun observedPeer(room: Room, peer: UserId) =
        sdk.user.getById(room.roomId, peer).flatMapLatest { user ->
            val invite = user?.event as? StateEvent<*>
            if (room.joinedMemberCount != 2L || invite == null ||
                user.event.content.membership != Membership.INVITE ||
                invite.sender != sdk.userId || invite.stateKey != peer.full
            ) flowOf(user)
            else sdk.syncState.map { it == SyncState.RUNNING }.distinctUntilChanged().transformLatest { online ->
                emit(user)
                if (online) {
                    delay(700)
                    reconcileDirectInvite(room.roomId, peer, invite)
                }
            }
        }.distinctUntilChanged()

    /** A cold syncOnce has already stopped when its notification snapshot is read.
     * True means recheck the SDK projection, never permission to post on its own. */
    private suspend fun reconcileDirectInvite(id: RoomId, peer: UserId, invite: StateEvent<*>, wake: Boolean = false): Boolean {
        suspend fun stillPending(): Boolean {
            val room = sdk.room.getById(id).first() ?: return false
            val state = sdk.syncState.value
            return sessionOpen.value && (state == SyncState.RUNNING || wake && state == SyncState.STOPPED) &&
                room.encrypted && room.membership == Membership.JOIN && room.joinedMemberCount == 2L &&
                directMappings().first().filterValues { it?.contains(id) == true }.keys == setOf(peer) &&
                sdk.user.getById(id, peer).first()?.event == invite
        }
        return try {
            withTimeoutOrNull(6_000) {
                peerRefresh.withLock {
                    if (!stillPending()) return@withLock false
                    val joined = if (wake) sdk.api.room.getMembers(id, notMembership = Membership.LEAVE).getOrThrow()
                        else sdk.api.room.getMembers(id, membership = Membership.JOIN).getOrThrow()
                    if (joined.size != 2 || joined.map { it.stateKey }.toSet() != setOf(sdk.userId.full, peer.full) ||
                        joined.any { it.roomId != id || it.content.membership != Membership.JOIN ||
                            it.stateKey != it.sender.full || it.unsigned?.redactedBecause != null }
                    ) return@withLock false
                    val member = joined.single { it.sender == peer }
                    val accepted = if (wake) {
                        resolveWakeJoin(invite, member) {
                            sdk.api.room.getEvent(id, member.id).getOrThrow() as? StateEvent<*>
                        } ?: return@withLock false
                    } else member
                    val replaced = accepted.unsigned?.replacesState
                    val stored = sdk.room.getState(id, MemberEventContent::class, peer.full).first() as? StateEvent<*>
                    if (accepted.originTimestamp < invite.originTimestamp || (replaced != null && replaced != invite.id) ||
                        (stored != null && stored.id != invite.id && stored.id != accepted.id) || !stillPending()
                    ) return@withLock false
                    val fresh = wake && sdk.syncState.value == SyncState.STOPPED &&
                        membershipUpdates?.journal?.updates?.value?.none { it.id == accepted.id.full } == true
                    // Feed the full original event. A generic lazy load never creates a decision candidate.
                    suspend fun emitJoin() {
                        sdk.api.sync.emit(SyncEvents(Sync.Response(""), listOf(accepted)))
                    }
                    if (fresh) membershipUpdates.emitRepaired(accepted, ::emitJoin)
                    else emitJoin()
                    if (fresh && sessionOpen.value && sdk.syncState.value == SyncState.STOPPED) {
                        contactDecisions.offerRepairedJoin(invite, accepted)
                    }
                    true
                }
            } ?: true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep waiting. A later connection or a new observation can retry.
            true
        }
    }

    private fun directRoom(room: Room, mappedPeers: Set<UserId>): Flow<DirectRoom?> {
        if (!room.encrypted || (room.joinedMemberCount ?: 0L) > 2L) return flowOf(null)
        val encryption = sdk.room.getState(room.roomId, EncryptionEventContent::class)
        return when (room.membership) {
            Membership.INVITE -> combine(encryption, ownMembership(room.roomId)) { state, invite ->
                val inviter = invite?.sender
                if (state?.content?.algorithm == EncryptionAlgorithm.Megolm &&
                    invite?.content?.isDirect == true && invite.content.membership == Membership.INVITE &&
                    inviter != null && inviter != sdk.userId &&
                    (mappedPeers.isEmpty() || mappedPeers == setOf(inviter))
                ) inviter else null
            }.distinctUntilChanged().flatMapLatest { inviter ->
                if (inviter == null) flowOf(null)
                else sdk.room.getState(room.roomId, MemberEventContent::class, inviter.full).map { member ->
                    val profile = member?.takeIf { it.sender == inviter && it.content.membership == Membership.JOIN }?.content
                    room.toContact(inviter, profile?.displayName, DirectMembership.INVITED).copy(
                        peerAvatarUrl = profile?.avatarUrl,
                        peerProfileKnown = profile != null,
                    )
                }
            }
            Membership.JOIN -> {
                val ownState = ownMembership(room.roomId)
                val peerIds = if (mappedPeers.isNotEmpty()) flowOf(mappedPeers.singleOrNull())
                else ownState.map { own ->
                    // Restored sessions can have a direct join without the optional m.direct entry.
                    // Only this account's explicit direct join can recover an untyped legacy room.
                    if (own?.sender == sdk.userId && own.content.membership == Membership.JOIN &&
                        own.content.isDirect == true && room.joinedMemberCount == 2L
                    ) room.name?.heroes.orEmpty().distinct().singleOrNull { it != sdk.userId }
                    else null
                }.distinctUntilChanged()
                peerIds.flatMapLatest { candidate ->
                    val peer = candidate?.takeIf { it != sdk.userId && it.domain == sdk.userId.domain }
                    if (peer == null) flowOf(null)
                    else combine(encryption, ownState, observedPeer(room, peer)) { state, own, member ->
                        // Lazy sync may omit this account's membership event until room state is loaded.
                        if (state?.content?.algorithm == EncryptionAlgorithm.Megolm &&
                            (own == null || own.content.membership == Membership.JOIN)
                        ) {
                            val peerMembership = member?.event?.content?.membership
                            val peerIsJoined = peerMembership == Membership.JOIN || peerMembership == null &&
                                room.joinedMemberCount == 2L && peer in room.name?.heroes.orEmpty()
                            val status = if (peerIsJoined) DirectMembership.JOINED else DirectMembership.WAITING
                            val conversation = room.toContact(peer, member?.event?.content?.displayName, status).copy(
                                peerAvatarUrl = member?.event?.content?.avatarUrl,
                                peerProfileKnown = peerMembership == Membership.JOIN,
                            )
                            val archivedLeave = (member?.event as? StateEvent<*>)?.takeIf {
                                own?.content?.membership == Membership.JOIN && room.joinedMemberCount == 1L &&
                                    mappedPeers == setOf(peer) && it.provesArchivedMembership(room.roomId, peer, Membership.LEAVE)
                            }
                            // A rejection leaves the inviter joined but ends the invitation.
                            // Keep a real former chat only through the archive proof below.
                            if (archivedLeave == null && peerMembership != null &&
                                peerMembership != Membership.JOIN && peerMembership != Membership.INVITE
                            ) null else conversation to archivedLeave
                        } else null
                    }.flatMapLatest projected@{ projection ->
                        if (projection == null) return@projected flowOf(null)
                        val (conversation, leave) = projection
                        if (leave == null) flowOf(conversation)
                        else archivedPredecessor(room.roomId, peer, leave).map { wasJoined ->
                            if (wasJoined) {
                                val knownPeer = leave.unsigned?.previousContent as? MemberEventContent
                                conversation.copy(
                                    label = knownPeer?.displayName?.takeIf(String::isNotBlank) ?: conversation.label,
                                    membership = DirectMembership.ARCHIVED,
                                    archivedThrough = leave.id.full,
                                )
                            } else null
                        }
                    }
                }
            }
            else -> flowOf(null)
        }
    }

    private fun archivedPredecessor(
        roomId: RoomId,
        peer: UserId,
        leave: StateEvent<*>,
    ): Flow<Boolean> {
        val unsigned = leave.unsigned ?: return flowOf(false)
        val precedingId = unsigned.replacesState?.takeIf { it != leave.id } ?: return flowOf(false)
        val precedingContent = unsigned.previousContent
        if (precedingContent != null && (precedingContent as? MemberEventContent)?.membership != Membership.JOIN) {
            return flowOf(false)
        }
        val store = sdk.di.get<RoomTimelineStore>()
        return combine(
            sdk.room.getState(roomId, CreateEventContent::class),
            sdk.room.getState(roomId, JoinRulesEventContent::class),
            sdk.room.getState(roomId, HistoryVisibilityEventContent::class),
            store.get(precedingId, roomId),
        ) { create, joinRules, visibility, preceding ->
            if (create == null || create.sender != sdk.userId && create.sender != peer || create.content.type != null ||
                create.content.federate != false || joinRules?.content?.joinRule != JoinRulesEventContent.JoinRule.Invite ||
                visibility?.content?.historyVisibility != HistoryVisibilityEventContent.HistoryVisibility.JOINED
            ) return@combine false
            val previous = preceding?.event
            if (previous != null) {
                previous is StateEvent<*> && previous.id == precedingId &&
                    previous.provesArchivedMembership(roomId, peer, Membership.JOIN)
            } else {
                // Authenticated homeserver state may supply the exact predecessor even if it predates this cache.
                precedingContent != null
            }
        }.distinctUntilChanged()
    }

    private fun selfRoom(room: Room): Flow<DirectRoom?> {
        if ((room.joinedMemberCount ?: 0L) > 1L) return flowOf(null)
        return combine(
            sdk.room.getState(room.roomId, CreateEventContent::class),
            sdk.room.getState(room.roomId, EncryptionEventContent::class),
            ownMembership(room.roomId),
        ) { create, encryption, own ->
            if (create?.sender == sdk.userId && create.content.type == SELF_CHAT_ROOM_TYPE &&
                encryption?.content?.algorithm == EncryptionAlgorithm.Megolm &&
                (own == null || own.content.membership == Membership.JOIN)
            ) {
                room.toContact(sdk.userId, own?.content?.displayName, DirectMembership.JOINED).copy(
                    peerAvatarUrl = own?.content?.avatarUrl,
                    peerProfileKnown = own != null,
                    isSelf = true,
                )
            } else null
        }
    }

    private fun Room.toContact(peer: UserId, name: String?, membership: DirectMembership) = DirectRoom(
        id = roomId.full,
        peerId = peer.full,
        label = name?.takeIf(String::isNotBlank) ?: peer.localpart,
        membership = membership,
        lastActivityAt = lastRelevantEventTimestamp?.toEpochMilliseconds(),
    )

    private fun ownMembership(roomId: RoomId) =
        sdk.room.getState(roomId, MemberEventContent::class, sdk.userId.full)

    suspend fun addContact(rawContact: String): String {
        val contact = rawContact.trim()
        if (!UserId.isValid(contact)) fail(DirectChatFailureReason.INVALID_CONTACT)
        val peer = UserId(contact)
        if (peer.domain != sdk.userId.domain) fail(DirectChatFailureReason.INVALID_CONTACT)
        existingRoom(peer)?.let { return it.full }
        // Contact creation is an online mutation. Wait for sync before deciding no saved room exists.
        sdk.syncState.first { it == SyncState.RUNNING }
        existingRoom(peer)?.let { return it.full }
        val self = peer == sdk.userId
        val roomId = sdk.api.room.createRoom(
            invite = if (self) null else setOf(peer),
            isDirect = !self,
            preset = CreateRoom.Request.Preset.PRIVATE,
            creationContent = CreateEventContent(federate = false, type = SELF_CHAT_ROOM_TYPE.takeIf { self }),
            initialState = listOf(
                InitialStateEvent(EncryptionEventContent(), stateKey = ""),
                InitialStateEvent(
                    HistoryVisibilityEventContent(HistoryVisibilityEventContent.HistoryVisibility.JOINED),
                    stateKey = "",
                ),
            ),
        ).getOrThrow()
        awaitingRoomSync[peer] = roomId
        return roomId.full
    }

    private suspend fun existingRoom(peer: UserId): RoomId? {
        val saved = roomList().first().filter { it.group == null && it.peerId == peer.full }
            .minByOrNull {
                when (it.membership) {
                    DirectMembership.JOINED -> 0
                    DirectMembership.INVITED -> 1
                    DirectMembership.WAITING -> 2
                    DirectMembership.ARCHIVED -> 3
                }
            }
        if (saved != null) {
            awaitingRoomSync.remove(peer)
            return RoomId(saved.id)
        }
        val pending = awaitingRoomSync[peer] ?: return null
        val membership = sdk.room.getById(pending).first()?.membership
        if (membership == null) return pending
        if (membership == Membership.JOIN) {
            // Creation acknowledgements only bridge the first sync. Do not reuse a declined request.
            val peerMembership = sdk.user.getById(pending, peer).first()?.event?.content?.membership
            if (peerMembership == null || peerMembership == Membership.JOIN || peerMembership == Membership.INVITE) {
                return pending
            }
        }
        awaitingRoomSync.remove(peer)
        return null
    }

    fun groupRoster(room: String) = groups.roster(RoomId(room))

    suspend fun createGroup(name: String, invited: Set<String>): String {
        val accepted = withTimeoutOrNull(groupContactCheckBudget(invited.size)) { acceptedContacts(invited) }
            ?: fail(DirectChatFailureReason.CHAT_NOT_READY)
        currentCoroutineContext().ensureActive()
        return groups.create(name, invited, accepted)
    }

    suspend fun inviteGroupMember(room: String, userId: String) {
        groups.invite(RoomId(room), userId, acceptedContacts(setOf(userId)))
    }

    /** Validate the exact encrypted friendship selected in the picker, without scanning all rooms per invite. */
    suspend fun inviteCurrentContact(ownId: String, room: String, contact: String, userId: String): Boolean {
        if (sdk.userId.full != ownId || userId == ownId || room == contact ||
            !sessionOpen.value || sdk.syncState.value != SyncState.RUNNING) return false
        val peer = try {
            requireJoinedPeer(RoomId(contact))
        } catch (_: DirectChatFailure) {
            return false
        }
        if (peer.full != userId || !sessionOpen.value || sdk.syncState.value != SyncState.RUNNING) return false
        return groups.invite(RoomId(room), userId, setOf(peer.full))
    }

    suspend fun removeGroupMember(room: String, userId: String) = groups.remove(RoomId(room), userId)

    suspend fun setGroupHighlight(room: String, event: String, enabled: Boolean) {
        val id = RoomId(room)
        // Also checks the decrypted target, same-room binding, local clear boundary and redactions.
        resolveReply(id, RoomAudience.Group, event)
        groups.setHighlight(id, EventId(event), enabled)
    }

    suspend fun announce(room: String, text: String) {
        val id = RoomId(room)
        if (text.isBlank() || text.length > 2_000 || groups.requireJoined(id).ownerId != sdk.userId) {
            fail(DirectChatFailureReason.INVALID_MESSAGE)
        }
        sdk.room.sendMessage(id) {
            content(Text(body = text, format = groupNoticeFormat, formattedBody = text, mentions = Mentions()))
        }
    }

    suspend fun recordGroupCall(
        room: String, call: String, video: Boolean, result: io.github.kangqiovo.rinlo.chat.DirectCallState, seconds: Long?,
        previous: io.github.kangqiovo.rinlo.chat.GroupCallLink? = null,
        next: io.github.kangqiovo.rinlo.chat.GroupCallLink? = null,
    ) {
        val id = RoomId(room)
        groups.requireJoined(id)
        val marker = groupCallMarker(room, sdk.userId.full, call, video, result, seconds, previous, next)
        currentCoroutineContext().ensureActive()
        sdk.room.sendMessage(id) { content(marker) }
    }

    suspend fun renameGroup(room: String, title: String) = groups.rename(RoomId(room), title)

    suspend fun setOwnGroupNickname(room: String, name: String, previousName: String) =
        groups.setOwnNickname(RoomId(room), name, previousName)

    suspend fun changeGroupAvatar(room: String, jpeg: ByteArray?) = groups.changeAvatar(RoomId(room), jpeg)

    suspend fun leaveGroup(room: String) = groups.leave(RoomId(room))

    private suspend fun acceptedContacts(requested: Set<String>): Set<String> =
        verifiedGroupContacts(requested, roomList().first()) { requireJoinedPeer(RoomId(it)).full }

    val syncRunning: Flow<Boolean> get() = sdk.syncState.map { it == SyncState.RUNNING }.distinctUntilChanged()

    suspend fun joinFriendGroup(room: String, sender: String) {
        val id = RoomId(room)
        suspend fun stillInvited(): Boolean {
            if (!sessionOpen.value || sdk.syncState.value != SyncState.RUNNING) return false
            val pending = projectedRoom(id).first() ?: return false
            return pending.membership == DirectMembership.INVITED && pending.group?.inviterId == sender
        }
        if (!stillInvited() || sender == sdk.userId.full) return
        // Never trust a cached title, contact index, or the inviter from an earlier invite.
        // requireJoinedPeer also checks the actual two joined members and Megolm encryption.
        if (sender !in acceptedContacts(setOf(sender))) fail(DirectChatFailureReason.INVITE_REQUIRED)
        if (stillInvited()) joinInvitation(id, group = true)
    }

    suspend fun removeContact(room: String, peer: String) {
        val roomId = RoomId(room)
        if (peer == sdk.userId.full || !sessionOpen.value || requireJoinedPeer(roomId).full != peer) {
            fail(DirectChatFailureReason.CHAT_NOT_READY)
        }
        // Only leave this verified two-party DM. Never kick another user or erase their history.
        val joined = sdk.api.room.getMembers(roomId, membership = Membership.JOIN).getOrThrow()
        if (joined.map { it.stateKey }.toSet() != setOf(sdk.userId.full, peer)) {
            fail(DirectChatFailureReason.CHAT_NOT_READY)
        }
        sdk.api.room.leaveRoom(roomId).getOrThrow()
    }

    suspend fun resolveInvitation(room: String, accept: Boolean) {
        val roomId = RoomId(room)
        val invite = roomList().first().singleOrNull { it.id == room && it.membership == DirectMembership.INVITED }
            ?: fail(DirectChatFailureReason.INVITE_REQUIRED)
        if (accept) joinInvitation(roomId, group = invite.group != null)
        else sdk.api.room.leaveRoom(roomId).getOrThrow()
    }

    private suspend fun joinInvitation(roomId: RoomId, group: Boolean) {
        if (sdk.api.room.joinRoom(roomId).getOrThrow() != roomId) fail(DirectChatFailureReason.OPERATION_FAILED)
        // A lazy-loaded first sync can omit the already-joined inviter. Ask the SDK
        // for member state once the join lands, without waiting for the full fetch.
        if (group) groups.confirmGroupJoin(roomId)
        else withTimeoutOrNull(8_000) {
            sdk.room.getById(roomId).first { it?.membership == Membership.JOIN }
        } ?: fail(DirectChatFailureReason.CHAT_NOT_READY)
        sdk.user.loadMembers(roomId, wait = false)
    }

    suspend fun sendPostReference(room: String, peerId: String, link: MomentsPostLink) =
        sendMomentsReference(room, peerId, link.messageText)

    suspend fun sendMediaReference(room: String, peerId: String, link: MomentsMediaLink) =
        sendMomentsReference(room, peerId, link.messageText)

    /** Revalidate the selected encrypted DM inside the account lock after the per-peer preflight. */
    private suspend fun sendMomentsReference(room: String, peerId: String, text: String) {
        val id = RoomId(room)
        val recipient = requireJoinedPeer(id)
        if (recipient == sdk.userId || recipient.full != peerId) fail(DirectChatFailureReason.INVALID_CONTACT)
        currentCoroutineContext().ensureActive()
        sdk.room.sendMessage(id) { content(matrixChatText(text, false, null)) }
    }

    suspend fun send(room: String, message: String, replyTo: String? = null, aiGenerated: Boolean = false) {
        if (message.isBlank() || message.encodeToByteArray().size > 16_384) {
            fail(DirectChatFailureReason.INVALID_MESSAGE)
        }
        val roomId = RoomId(room)
        val audience = requireJoinedRoom(roomId)
        val reply = resolveReply(roomId, audience, replyTo)
        sdk.room.sendMessage(roomId) { content(matrixChatText(message, aiGenerated, reply)) }
    }

    suspend fun shareText(room: String, message: String, dispatch: ExternalShareDispatch) {
        if (message.isBlank() || message.encodeToByteArray().size > 16_384) fail(DirectChatFailureReason.INVALID_MESSAGE)
        val roomId = RoomId(room)
        val peer = requireJoinedPeer(roomId)
        dispatch.enqueue(room, peer.full) {
            sdk.room.sendMessage(roomId) { content(matrixChatText(message, false, null)) }
        }
    }

    /** An automated reply is authorized for one specific DM, even if the UI still has an older room snapshot. */
    suspend fun sendAutoReply(
        room: String, expectedPeerId: String, message: String, gif: ByteArray? = null, isCurrent: suspend () -> Boolean,
    ): Boolean {
        if (message.isBlank() || message.encodeToByteArray().size > 16_384) {
            fail(DirectChatFailureReason.INVALID_MESSAGE)
        }
        val roomId = RoomId(room)
        val peer = requireJoinedPeer(roomId)
        if (peer == sdk.userId || peer.full != expectedPeerId) fail(DirectChatFailureReason.INVALID_CONTACT)
        currentCoroutineContext().ensureActive()
        // Resolving the session mutex and the joined peer can suspend while the user changes models.
        if (!isCurrent()) return false
        if (gif != null && gif.size in 14..3_145_728 &&
            gif.decodeToString(0, 6) in setOf("GIF89a", "GIF87a")
        ) {
            var dispatchStarted = false
            try {
                // Use one ordinary encrypted file event with an attributed caption. The SDK
                // stages encrypted bytes before dispatch and cleans them if authorization changes.
                val details = ChatFileDetails("Noto-Emoji-Google-CC-BY-4.0.gif", "image/gif", gif.size.toLong())
                return files.enqueue({ gif.inputStream() }, details, message, null, { _, _ -> }) { file ->
                    if (requireJoinedPeer(roomId) != peer || !isCurrent()) {
                        fail(DirectChatFailureReason.CHAT_NOT_READY)
                    }
                    currentCoroutineContext().ensureActive()
                    dispatchStarted = true
                    sdk.room.sendMessage(roomId) {
                        content(file.copy(mentions = Mentions(), format = RinloAiFormat, formattedBody = message))
                    }
                    true
                }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (dispatchStarted || failure is DirectChatFailure) throw failure
            }
            // Only an unsubmitted preparation failure may degrade to the original text.
            if (requireJoinedPeer(roomId) != peer || !isCurrent()) return false
        }
        sdk.room.sendMessage(roomId) { content(matrixChatText(message, aiGenerated = true)) }
        return true
    }

    suspend fun sendContactCard(room: String, card: DirectContactCard) {
        val message = card.matrixContent(sdk.userId.domain) ?: fail(DirectChatFailureReason.INVALID_CONTACT)
        if (!RoomId.isValid(room)) fail(DirectChatFailureReason.CHAT_NOT_READY)
        val target = forwardingStaging.target(RoomId(room)) ?: fail(DirectChatFailureReason.CHAT_NOT_READY)
        val encrypted = sdk.encryptForForward(target.roomId, message, ::ownsForwarding)
            ?: fail(DirectChatFailureReason.CHAT_NOT_READY)
        currentCoroutineContext().ensureActive()
        // A queued card could otherwise outlive the friendship or admin grant. Like calls,
        // use the SDK's online Megolm transport, checking every actual HTTP attempt.
        val result = sdk.api.baseClient.putVerifiedForward(target.roomId, UUID.randomUUID().toString(), encrypted) {
            forwardingStaging.authorizeContactDispatch(target, card)
        }
        when (result) {
            is MessageForwardResult.Accepted -> Unit
            MessageForwardResult.AuthorizationChanged -> fail(DirectChatFailureReason.INVALID_CONTACT)
            else -> fail(DirectChatFailureReason.OPERATION_FAILED)
        }
    }

    suspend fun sendLocation(room: String, location: DirectLocation) {
        val roomId = RoomId(room)
        requireJoinedRoom(roomId)
        sdk.room.sendMessage(roomId) { content(MatrixLocation(body = "Location", geoUri = location.geoUri(), mentions = Mentions())) }
    }

    suspend fun forwardMessage(
        operationId: String,
        sourceRoom: String,
        sourceEvent: String,
        targetRoom: String,
        onProgress: (Long, Long?) -> Unit,
    ): MessageForwardResult = forwardMutex.withLock {
        if (!ownsForwarding()) return@withLock MessageForwardResult.AuthorizationChanged
        if (!RoomId.isValid(sourceRoom) || !EventId.isValid(sourceEvent)) {
            return@withLock MessageForwardResult.SourceUnavailable
        }
        if (!RoomId.isValid(targetRoom)) return@withLock MessageForwardResult.DestinationUnavailable
        forwarder.send(operationId, RoomId(sourceRoom), EventId(sourceEvent), RoomId(targetRoom), onProgress)
    }

    suspend fun forwardMerged(
        operationId: String,
        sourceRoom: String,
        sourceEvents: List<String>,
        targetRoom: String,
        onProgress: (Long, Long?) -> Unit,
    ): MergedForwardResult = forwardMutex.withLock {
        if (!ownsForwarding()) return@withLock MergedForwardResult.Rejected(MergedForwardFailure.AUTHORIZATION_CHANGED)
        if (sourceEvents.size > MatrixForwardBundleItemLimit) return@withLock MergedForwardResult.Rejected(MergedForwardFailure.ENTRY_LIMIT)
        if (!RoomId.isValid(sourceRoom) || sourceEvents.isEmpty() || sourceEvents.any { !EventId.isValid(it) }) {
            return@withLock MergedForwardResult.Rejected(MergedForwardFailure.SOURCE_UNAVAILABLE)
        }
        if (!RoomId.isValid(targetRoom)) return@withLock MergedForwardResult.Rejected(MergedForwardFailure.DESTINATION_UNAVAILABLE)
        mergedForwarder.send(operationId, RoomId(sourceRoom), sourceEvents.map(::EventId), RoomId(targetRoom), onProgress)
    }

    suspend fun forwardRecordMedia(
        operationId: String,
        sourceRoom: String,
        recordEvent: String,
        entryIndex: Int,
        targetRoom: String,
        onProgress: (Long, Long?) -> Unit,
    ): MessageForwardResult = forwardMutex.withLock {
        if (!ownsForwarding()) return@withLock MessageForwardResult.AuthorizationChanged
        if (!RoomId.isValid(sourceRoom) || !EventId.isValid(recordEvent) || entryIndex !in 0 until MatrixForwardBundleItemLimit) {
            return@withLock MessageForwardResult.SourceUnavailable
        }
        if (!RoomId.isValid(targetRoom)) return@withLock MessageForwardResult.DestinationUnavailable
        forwarder.sendRecordMedia(operationId, RoomId(sourceRoom), EventId(recordEvent), entryIndex, RoomId(targetRoom), onProgress)
    }

    private suspend fun forwardedLabels(proof: MatrixForwardProof): ForwardBundleLabels? {
        val room = joinedRoom(proof.roomId).first() ?: return null
        val sender = sdk.room.getState(proof.roomId, MemberEventContent::class, proof.sender.full).first()
            ?.takeIf { it.roomId == proof.roomId && it.stateKey == proof.sender.full }
        val author = forwardBundleLabel(sender?.content?.displayName)
            ?: forwardBundleLabel(proof.sender.localpart) ?: "Unknown sender"
        val conversation = forwardBundleLabel(room.label)
            ?: if (room.group == null) forwardBundleLabel(UserId(room.peerId).localpart) ?: "Conversation" else "Group"
        return ForwardBundleLabels(author, conversation)
    }

    suspend fun close() {
        sessionOpen.value = false
        historyRetries.close()
        membershipUpdates?.close()
        timings?.close()
        groupTransport.close()
        calls.close()
        contactDecisions.close()
    }

    private fun ownsForwarding(): Boolean = sessionOpen.value && sessionAcceptsForwarding()

    suspend fun sendImage(
        room: String, data: ByteArray, caption: String, replyTo: String?, originalQuality: Boolean,
        aiGenerated: Boolean = false, dispatch: ExternalShareDispatch? = null,
    ) {
        if (data.isEmpty() || data.size > ChatImageLimit || caption.encodeToByteArray().size > 16_384) {
            fail(DirectChatFailureReason.INVALID_MESSAGE)
        }
        val roomId = RoomId(room)
        val audience = requireJoinedRoom(roomId)
        val peer = (audience as? RoomAudience.Direct)?.peer?.full
        if (dispatch != null && !dispatch.matches(room, peer)) fail(DirectChatFailureReason.CHAT_NOT_READY)
        images.enqueue(data, caption, originalQuality) { image ->
            if (requireJoinedRoom(roomId) != audience) fail(DirectChatFailureReason.CHAT_NOT_READY)
            // Encoding may outlive the reply target. Re-read only at the outbox boundary.
            val reply = resolveReply(roomId, audience, replyTo)
            val aiCaption = aiGenerated && caption.isNotBlank()
            val mediaFormat = mediaFormat(originalQuality, aiCaption)
            suspend fun queue() = sdk.room.sendMessage(roomId) {
                content(image.copy(relatesTo = reply, mentions = Mentions(), format = mediaFormat,
                    formattedBody = image.body.takeIf { mediaFormat != null }))
            }
            if (dispatch == null) queue() else dispatch.enqueue(room, peer, ::queue)
        }
    }

    suspend fun sendFile(
        room: String,
        source: () -> InputStream?,
        details: ChatFileDetails,
        caption: String,
        replyTo: String?,
        poster: ByteArray? = null,
        externalShare: ExternalShareDispatch? = null,
        aiGenerated: Boolean = false,
        onProgress: (Long, Long?) -> Unit,
    ): String {
        if (caption.encodeToByteArray().size > 16_384) fail(DirectChatFailureReason.INVALID_MESSAGE)
        val roomId = RoomId(room)
        val audience = requireJoinedRoom(roomId)
        val peer = (audience as? RoomAudience.Direct)?.peer?.full
        if (externalShare != null && !externalShare.matches(room, peer)) fail(DirectChatFailureReason.CHAT_NOT_READY)
        suspend fun checkGroupUpload() {
            if (audience == RoomAudience.Group && details.isGroupDocument && !sdk.groupFileAccess(roomId).mayUpload)
                fail(DirectChatFailureReason.OPERATION_FAILED)
        }
        checkGroupUpload()
        return files.enqueue(source, details, caption, poster, onProgress) { file ->
            if (requireJoinedRoom(roomId) != audience) fail(DirectChatFailureReason.CHAT_NOT_READY)
            val reply = resolveReply(roomId, audience, replyTo)
            // A large encrypted attachment can outlive a role or policy change.
            checkGroupUpload()
            val aiCaption = aiGenerated && caption.isNotBlank()
            val mediaFormat = mediaFormat(details.originalMedia && details.visualMedia, aiCaption,
                emojiMessage = details.isEmojiMessage && caption.isEmpty() && !aiGenerated)
            suspend fun queue() = sdk.room.sendMessage(roomId) {
                content(file.copy(relatesTo = reply, mentions = Mentions(), format = mediaFormat,
                    formattedBody = file.body.takeIf { mediaFormat != null }))
            }
            if (externalShare == null) queue() else externalShare.enqueue(room, peer, ::queue)
        }
    }

    fun observeAttachmentUploads(room: String): Flow<Map<String, Pair<Long, Long?>>> {
        val roomId = RoomId(room)
        return joinedAudience(roomId).flatMapLatest { audience ->
            if (audience == null) flowOf(emptyMap())
            else sdk.room.getOutbox(roomId).flatMapLatest(::attachmentUploads).map { uploads ->
                uploads.associate { it.messageId to (it.transferred to it.total) }
            }
        }.distinctUntilChanged()
    }

    fun observeAllAttachmentUploads(): Flow<List<ChatUploadProgress>> =
        sdk.room.getOutbox().flatMapLatest(::attachmentUploads).distinctUntilChanged()

    private fun attachmentUploads(entries: List<Flow<RoomOutboxMessage<*>?>>): Flow<List<ChatUploadProgress>> =
        combineLatest(entries.map { entry ->
            entry.flatMapLatest pendingEntry@{ pending ->
                if (pending == null || pending.isDraft || pending.eventId != null ||
                    pending.sentAt != null || pending.sendError != null
                ) return@pendingEntry flowOf(null)
                val size = when (val attachment = pending.content.directContent()) {
                    is FileMessage -> attachment.info?.size
                    is Image -> attachment.info?.size
                    else -> return@pendingEntry flowOf(null)
                }
                pending.mediaUploadProgress.map { transfer ->
                    transfer?.let {
                        ChatUploadProgress(pending.roomId.full, "txn:${pending.transactionId}", it.transferred, it.total ?: size)
                    }
                }
            }
        }).map { it.filterNotNull() }

    suspend fun retryQueuedMessage(room: String, messageId: String, attachmentOnly: Boolean = false): Boolean {
        val roomId = RoomId(room)
        val group = requireJoinedRoom(roomId) == RoomAudience.Group
        if (messageId.startsWith("txn:")) {
            val item = sdk.room.getOutbox(roomId, messageId.removePrefix("txn:")).first() ?: return false
            val content = item.queuedChatContent(attachmentOnly) ?: return false
            if (content is Text && content.format == ContactCardFormat) {
                val card = content.contactCard(sdk.userId.domain) ?: return false
                if (sdk.authorizedContactCards(setOf(card.userId))?.get(card.userId) != card) return false
            }
            if (group && content is FileMessage &&
                content.chatFileDetails()?.isGroupDocument == true && !sdk.groupFileAccess(roomId).mayUpload) return false
        }
        return delivery.retry(roomId, messageId, attachmentOnly)
    }

    suspend fun modifyQueuedAttachment(room: String, messageId: String, retry: Boolean): Boolean {
        if (retry) return retryQueuedMessage(room, messageId, attachmentOnly = true)
        val transactionId = messageId.removePrefix("txn:")
        if (transactionId == messageId || transactionId.isBlank()) return false
        val roomId = RoomId(room)
        requireJoinedRoom(roomId)
        val pending = sdk.room.getOutbox(roomId, transactionId).first() ?: return false
        if (pending.eventId != null || pending.sentAt != null || pending.queuedChatContent(attachmentOnly = true) == null) return false
        // The server can accept an in-flight request before its acknowledgement reaches this client.
        sdk.room.cancelSendMessage(roomId, transactionId)
        delivery.forget(roomId, transactionId)
        return true
    }

    private suspend fun resolveReply(roomId: RoomId, audience: RoomAudience, eventId: String?): RelatesTo.Reply? {
        if (eventId == null) return null
        if (!EventId.isValid(eventId)) fail(DirectChatFailureReason.INVALID_MESSAGE)
        val target = EventId(eventId)
        val item = decryptedEvent(roomId, target, fetch = 3.seconds)
            ?: fail(DirectChatFailureReason.INVALID_MESSAGE)
        if (!audience.authorizes(roomId, item) || !item.content?.getOrNull().isVisibleChatContent()
        ) fail(DirectChatFailureReason.INVALID_MESSAGE)
        val stored = sdk.di.get<RoomTimelineStore>().get(target, roomId).first()
        if (!ownsForwarding() || !item.visibleIn(roomId) || !matchesReplyTarget(roomId, target, item.event, stored?.event)) {
            fail(DirectChatFailureReason.INVALID_MESSAGE)
        }
        return RelatesTo.Reply(RelatesTo.ReplyTo(target))
    }

    suspend fun reportMessage(room: String, id: String, category: ReportCategory): ReportOutcome {
        if (!managedRecalls || !RoomId.isValid(room) || !EventId.isValid(id)) return ReportOutcome.UNAVAILABLE
        val roomId = RoomId(room)
        val eventId = EventId(id)
        val audience = requireJoinedRoom(roomId)
        val item = sdk.di.get<RoomTimelineStore>().get(eventId, roomId).first() ?: return ReportOutcome.UNAVAILABLE
        if (item.event.sender == sdk.userId || !audience.authorizes(roomId, item)) return ReportOutcome.UNAVAILABLE
        return sdk.api.baseClient.reportEncryptedEvent(roomId, eventId, category)
    }

    suspend fun recallMessage(room: String, rawEventId: String): Boolean =
        when (recallSelectedMessage(room, rawEventId, waitForEcho = true).status) {
            MessageRecallStatus.Recalled -> true
            MessageRecallStatus.Expired -> fail(DirectChatFailureReason.RECALL_EXPIRED)
            MessageRecallStatus.Failed -> fail(DirectChatFailureReason.OPERATION_FAILED)
            else -> fail(DirectChatFailureReason.RECALL_UNAVAILABLE)
        }

    fun observeRecallSelection(room: String, selected: Set<String>): Flow<List<MessageRecallEntry>> {
        if (selected.isEmpty()) return flowOf(emptyList())
        val ids = selected.toList()
        if (!managedRecalls || !RoomId.isValid(room)) return flowOf(ids.map(::unavailableRecall))
        val roomId = RoomId(room)
        val store = sdk.di.get<RoomTimelineStore>()
        return joinedAudience(roomId).flatMapLatest { audience ->
            if (audience == null) flowOf(ids.map(::unavailableRecall))
            else {
                val entries = combineLatest(ids.map { rawId ->
                    if (!EventId.isValid(rawId)) flowOf(unavailableRecall(rawId))
                    else store.get(EventId(rawId), roomId).map { item ->
                        recallCandidate(roomId, rawId, sdk.userId, item?.takeIf { it.visibleIn(roomId) }?.event,
                            recallClock) { audience.includes(it) }
                    }
                })
                combine(entries, recallClock.offsets) { items, _ ->
                    items.map { entry ->
                        if (entry.status != MessageRecallStatus.Ready || entry.sentAt == null) entry
                        else entry.copy(deadline = recallClock.localDeadline(entry.sentAt))
                    }
                }
            }
        }.distinctUntilChanged()
    }

    suspend fun recallSelectedMessage(
        room: String, rawEventId: String, waitForEcho: Boolean = false,
    ): MessageRecallEntry {
        if (!managedRecalls || !ownsForwarding() || !RoomId.isValid(room) || !EventId.isValid(rawEventId)) {
            return unavailableRecall(rawEventId)
        }
        val roomId = RoomId(room)
        val eventId = EventId(rawEventId)
        // The send acknowledgement may precede the sender's own timeline echo. Only
        // wait for a single recall, never once per missing item in a batch.
        val events = sdk.di.get<RoomTimelineStore>().get(eventId, roomId)
        val original = if (waitForEcho) withTimeoutOrNull(2_000L) { events.filterNotNull().first() }
        else events.first()
        val audience = requireJoinedRoom(roomId)
        if (original == null || !original.visibleIn(roomId)) return unavailableRecall(rawEventId)
        val candidate = recallCandidate(roomId, rawEventId, sdk.userId, original.event, recallClock) {
            audience.includes(it)
        }
        return candidate.submitRecall(recallClock) {
            if (!ownsForwarding() || !original.visibleIn(roomId)) fail(DirectChatFailureReason.RECALL_UNAVAILABLE)
            sdk.api.baseClient.requestMessageRecall(roomId, eventId)
        }
    }

    fun messageRedactions(room: String): Flow<String> {
        val roomId = RoomId(room)
        return sdk.api.sync.subscribeContentAsFlow<RedactionEventContent>(Priority.AFTER_DEFAULT)
            .filter { it.roomIdOrNull == roomId }
            .map { it.content.redacts.full }
    }

    private class Attachment(val item: TimelineEvent, val stillAllowed: suspend () -> Boolean)

    private suspend fun attachment(room: String, rawEventId: String, cacheOnly: Boolean): Attachment? {
        if (!ownsForwarding() || !RoomId.isValid(room) || !EventId.isValid(rawEventId)) return null
        val roomId = RoomId(room)
        val eventId = EventId(rawEventId)
        val audience = joinedAudience(roomId).first() ?: return null
        val store = sdk.di.get<RoomTimelineStore>()
        val item = if (cacheOnly) {
            val stored = store.get(eventId, roomId).first() ?: return null
            if (stored.event.id != eventId || !audience.authorizes(roomId, stored)) return null
            // A missing inbound session must not trigger a key request on an offline read.
            localPreview(roomId, stored).first()
        } else decryptedEvent(roomId, eventId, fetch = ZERO) ?: return null
        if (item.event.id != eventId || !audience.authorizes(roomId, item) || !ownsForwarding()) return null
        return Attachment(item) {
            val current = store.get(eventId, roomId).first()
            current != null && current.event.id == eventId && current.event.sender == item.event.sender &&
                current.event.content == item.event.content && audience.authorizes(roomId, current) &&
                joinedAudience(roomId).first() == audience && ownsForwarding()
        }
    }

    suspend fun loadImage(room: String, rawEventId: String, preview: Boolean, cacheOnly: Boolean): ByteArray? {
        val source = attachment(room, rawEventId, cacheOnly) ?: return null
        val image = source.item.content?.getOrNull() as? Image ?: return null
        val bytes = images.load(image, preview, cacheOnly) ?: return null
        var usable = false
        try {
            usable = source.stillAllowed()
            return bytes.takeIf { usable }
        } finally {
            if (!usable) bytes.fill(0)
        }
    }

    suspend fun loadFilePoster(room: String, rawEventId: String, cacheOnly: Boolean): ByteArray? {
        val source = attachment(room, rawEventId, cacheOnly) ?: return null
        val message = source.item.content?.getOrNull() as? FileMessage ?: return null
        return files.loadPoster(message, source.stillAllowed, cacheOnly)
    }

    suspend fun cacheReceivedFile(
        room: String, eventId: String, details: ChatFileDetails, visible: suspend () -> Boolean,
    ): Boolean {
        // Resolve only an already available room event. A speculative read never requests keys or history.
        val source = attachment(room, eventId, cacheOnly = true) ?: return false
        if (source.item.event.sender == sdk.userId) return false
        val file = source.item.content?.getOrNull() as? FileMessage ?: return false
        return files.cacheIncoming(file, details) { source.stillAllowed() && visible() }
    }

    suspend fun saveFile(
        room: String, rawEventId: String, destination: () -> OutputStream?, onProgress: (Long, Long?) -> Unit, cacheOnly: Boolean,
    ): Boolean {
        val source = attachment(room, rawEventId, cacheOnly) ?: return false
        val file = source.item.content?.getOrNull() as? FileMessage ?: return false
        return files.save(file, destination, onProgress, source.stillAllowed, cacheOnly)
    }

    fun observeForwardedRecord(rawRoomId: String, rawEventId: String): Flow<ForwardedRecord?> {
        if (!RoomId.isValid(rawRoomId) || !EventId.isValid(rawEventId)) return flowOf(null)
        val roomId = RoomId(rawRoomId)
        val eventId = EventId(rawEventId)
        return sessionOpen.flatMapLatest { open ->
            if (!open) flowOf(null)
            else joinedAudience(roomId).flatMapLatest { audience ->
                if (audience == null) flowOf(null) else sdk.room.getTimelineEvent(roomId, eventId) {
                    fetchTimeout = ZERO
                    decryptionTimeout = 5.seconds
                    allowReplaceContent = false
                }.map { item -> projectForwardedRecord(roomId, eventId, audience, item) }
            }
        }.distinctUntilChanged()
    }

    suspend fun readForwardedRecord(rawRoomId: String, rawEventId: String): ForwardedRecord? {
        if (!RoomId.isValid(rawRoomId) || !EventId.isValid(rawEventId) || !ownsForwarding()) return null
        val roomId = RoomId(rawRoomId)
        val eventId = EventId(rawEventId)
        val audience = joinedAudience(roomId).first() ?: return null
        val item = decryptedEvent(roomId, eventId, fetch = ZERO) ?: return null
        if (joinedAudience(roomId).first() != audience) return null
        val current = sdk.di.get<RoomTimelineStore>().get(eventId, roomId).first() ?: return null
        if (!audience.authorizes(roomId, current) || current.event.id != eventId ||
            current.event.sender != item.event.sender || current.event.content != item.event.content
        ) return null
        return projectForwardedRecord(roomId, eventId, audience, item)
    }

    private fun projectForwardedRecord(
        roomId: RoomId, eventId: EventId, audience: RoomAudience, item: TimelineEvent?,
    ): ForwardedRecord? {
        if (!ownsForwarding() || item == null || item.event.id != eventId || !audience.authorizes(roomId, item)) return null
        return item.content?.getOrNull().forwardedBundle()?.toForwardedRecord()
    }

    suspend fun copyForwardedRecordMedia(
        rawRoomId: String,
        rawEventId: String,
        entryIndex: Int,
        destination: () -> OutputStream?,
        onProgress: (Long, Long?) -> Unit,
    ): Boolean = withForwardedMedia(rawRoomId, rawEventId, entryIndex) { media, authorize ->
        files.save(media.toDownloadFile(), destination, onProgress, authorize)
    } ?: false

    suspend fun loadForwardedRecordPoster(roomId: String, eventId: String, entryIndex: Int): ByteArray? =
        withForwardedMedia(roomId, eventId, entryIndex, posterOnly = true) { media, authorize ->
            files.loadPoster(media.toDownloadFile(), authorize)
        }

    private suspend fun <T> withForwardedMedia(
        rawRoomId: String,
        rawEventId: String,
        entryIndex: Int,
        posterOnly: Boolean = false,
        action: suspend (ForwardBundleContent.Media, suspend () -> Boolean) -> T,
    ): T? {
        if (!RoomId.isValid(rawRoomId) || !EventId.isValid(rawEventId) || entryIndex !in 0 until MatrixForwardBundleItemLimit ||
            !ownsForwarding()
        ) return null
        val roomId = RoomId(rawRoomId)
        val source = forwardingStaging.bundleSource(roomId, EventId(rawEventId)) as? MatrixForwardBundleSource.Forwarded
            ?: return null
        val media = source.recordMediaAt(entryIndex) ?: return null
        // Older cards and failed frame transfers have no poster. Do not re-query membership or the event for nothing.
        if (posterOnly && media.poster == null) return null
        val target = forwardingStaging.target(roomId) ?: return null
        val authorize = suspend { forwardingStaging.authorizeDispatch(listOf(source.proof), target) }
        if (!authorize()) return null
        return action(media, authorize)
    }

    private suspend fun decryptedEvent(roomId: RoomId, eventId: EventId, fetch: Duration): TimelineEvent? =
        withTimeoutOrNull(fetch + 6.seconds) {
            sdk.room.getTimelineEvent(roomId, eventId) {
                fetchTimeout = fetch
                decryptionTimeout = 5.seconds
                allowReplaceContent = false
            }.first { item ->
                // The SDK emits stored ciphertext before attempting to decrypt it. After reopen the
                // plaintext is intentionally absent from disk, so awaiting the first value is too early.
                item != null && (item.event.content !is MegolmEncryptedMessageEventContent || item.content != null)
            }?.takeIf { it.visibleIn(roomId) }
        }

    private suspend fun requireJoinedPeer(roomId: RoomId): UserId {
        val peer = joinedPeer(roomId).first() ?: fail(DirectChatFailureReason.CHAT_NOT_READY)
        // Lazy sync may omit other members. Load the full member set before enrolling a DM in the outbox.
        if (sdk.room.getById(roomId).first()?.membersLoaded != true) sdk.user.loadMembers(roomId)
        val members = sdk.user.getAll(roomId).first().values.mapNotNull { it.first() }
        val expected = setOf(sdk.userId.full, peer.full)
        val joined = members.filter { it.event.content.membership == Membership.JOIN }.map { it.userId.full }.toSet()
        if (joined != expected || members.any {
                it.userId.full !in expected && it.event.content.membership == Membership.INVITE
            }
        ) fail(DirectChatFailureReason.CHAT_NOT_READY)
        val encryption = sdk.room.getState(roomId, EncryptionEventContent::class).first()
        if (encryption?.content?.algorithm != EncryptionAlgorithm.Megolm) {
            fail(DirectChatFailureReason.UNSUPPORTED_ENCRYPTION)
        }
        return peer
    }

    private fun projectedRoom(roomId: RoomId): Flow<DirectRoom?> =
        combine(sdk.room.getById(roomId), directMappings()) { stored, mappings ->
            val mappedPeers = mappings.filterValues { roomId in it.orEmpty() }.keys
            stored to mappedPeers
        }.distinctUntilChanged().flatMapLatest { (stored, peers) ->
            if (stored == null) flowOf(null)
            else roomProjection(stored, peers)
        }.distinctUntilChanged()

    private fun joinedRoom(roomId: RoomId): Flow<DirectRoom?> =
        projectedRoom(roomId).map { it?.takeIf { room -> room.membership == DirectMembership.JOINED } }.distinctUntilChanged()

    /** Reuse the encrypted room, direct mapping and invitation checks for just this room. */
    suspend fun currentInvitation(roomId: RoomId): DirectRoom? {
        if (!sessionOpen.value) return null
        val room = projectedRoom(roomId).first()?.takeIf { it.isPendingDirectInvitation } ?: return null
        // WAITING is also used while lazy sync populates the peer. Only look up a confirmed outbound invitation.
        if (room.membership == DirectMembership.WAITING) {
            val invite = sdk.user.getById(roomId, UserId(room.peerId)).first()?.event ?: return null
            if (invite.sender != sdk.userId || invite.stateKey != room.peerId ||
                invite.content.membership != Membership.INVITE || invite.content.isDirect != true
            ) return null
        }
        return room.takeIf { sessionOpen.value }
    }

    private fun joinedPeer(roomId: RoomId): Flow<UserId?> = joinedRoom(roomId).map {
        it?.takeIf { room -> room.group == null }?.peerId?.let(::UserId)
    }.distinctUntilChanged()

    private fun DirectRoom.joinedAudience(): RoomAudience? = when {
        membership != DirectMembership.JOINED -> null
        group != null -> RoomAudience.Group
        else -> RoomAudience.Direct(UserId(peerId))
    }

    private fun joinedAudience(roomId: RoomId): Flow<RoomAudience?> =
        joinedRoom(roomId).map { it?.joinedAudience() }.distinctUntilChanged()
            .combine(cutoff(roomId)) { audience, _ -> audience }

    private suspend fun requireJoinedRoom(roomId: RoomId): RoomAudience =
        when (joinedAudience(roomId).first()) {
            RoomAudience.Group -> RoomAudience.Group.also { groups.requireJoined(roomId) }
            is RoomAudience.Direct -> RoomAudience.Direct(requireJoinedPeer(roomId))
            null -> fail(DirectChatFailureReason.CHAT_NOT_READY)
        }

    private fun RoomAudience.includes(sender: UserId): Boolean = when (this) {
        RoomAudience.Group -> sender.domain == sdk.userId.domain
        is RoomAudience.Direct -> sender == sdk.userId || sender == peer
    }

    private fun RoomAudience.authorizes(roomId: RoomId, item: TimelineEvent): Boolean =
        item.visibleIn(roomId) && item.event.content is MegolmEncryptedMessageEventContent &&
            item.event.messageRedaction() == null && includes(item.event.sender)

    private fun RoomAudience.authorizesTombstone(roomId: RoomId, item: TimelineEvent): Boolean =
        item.visibleIn(roomId) && item.event.messageRedaction() != null && includes(item.event.sender)

    fun autoReplyMessages(room: String, expectedPeerId: String, notBefore: Long): Flow<DirectIncoming> {
        val roomId = RoomId(room)
        return joinedPeer(roomId).flatMapLatest { peer ->
            if (peer == null || peer == sdk.userId || peer.full != expectedPeerId) emptyFlow()
            else flow<EventId> {
                val pending = AutoReplyEventIds<EventId>()
                // Observe only subsequent joined-room timelines after the SDK has stored the ciphertext.
                val unsubscribe = sdk.api.sync.subscribe(Priority.AFTER_DEFAULT) { sync ->
                    val events = sync.syncResponse.room?.join?.get(roomId)?.timeline?.events.orEmpty()
                    for (event in events) {
                        val now = System.currentTimeMillis()
                        if (event.roomId == roomId && event.sender == peer &&
                            event.content is MegolmEncryptedMessageEventContent &&
                            event.originTimestamp in maxOf(notBefore, now - AUTO_REPLY_MAX_EVENT_AGE)..(now + 30_000L)
                        ) pending.offer(event.id, event.originTimestamp + AUTO_REPLY_MAX_EVENT_AGE)
                    }
                }
                try {
                    while (true) emit(pending.next() ?: break)
                } finally {
                    pending.close()
                    unsubscribe()
                }
            }.mapNotNull { eventId ->
                val item = decryptedEvent(roomId, eventId, fetch = ZERO) ?: return@mapNotNull null
                val event = item.event
                val content = item.content?.getOrNull() as? Text ?: return@mapNotNull null
                val body = content.body.trim()
                if (event.content !is MegolmEncryptedMessageEventContent || event.sender != peer ||
                    content.relatesTo != null || content.format == ContactCardFormat ||
                    content.aiAttributed || body.isEmpty() || body.startsWith(AutoReplyPrefix.trimEnd()) ||
                    body.startsWith("rinlo://") ||
                    event.originTimestamp < System.currentTimeMillis() - AUTO_REPLY_MAX_EVENT_AGE ||
                    requireJoinedPeer(roomId) != peer
                ) return@mapNotNull null
                DirectIncoming(event.id.full, body.take(3_000), event.originTimestamp)
            }
        }
    }

    fun typing(room: String): Flow<Boolean> {
        val roomId = RoomId(room)
        return joinedAudience(roomId).flatMapLatest { audience ->
            if (audience == null || audience == RoomAudience.Direct(sdk.userId)) flowOf(false)
            else sdk.api.sync.subscribeContentAsFlow<TypingEventContent>()
                .filter { it.roomIdOrNull == roomId }
                .flatMapLatest { event ->
                    typingWhileJoined(event.content.users, sdk.userId, (audience as? RoomAudience.Direct)?.peer,
                        TYPING_TIMEOUT_MS) { participant ->
                        sdk.user.getById(roomId, participant).map { member ->
                            member?.userId == participant && member.event.roomIdOrNull == roomId &&
                                member.event.content.membership == Membership.JOIN
                        }
                    }
                }
                .onStart { emit(false) }
        }.distinctUntilChanged()
    }

    suspend fun setTyping(room: String, typing: Boolean) {
        val roomId = RoomId(room)
        if (requireJoinedRoom(roomId) == RoomAudience.Direct(sdk.userId)) return
        sdk.api.room.setTyping(roomId, sdk.userId, typing, TYPING_TIMEOUT_MS.takeIf { typing }).getOrThrow()
    }

    suspend fun markRead(room: String, rawEventId: String): Boolean {
        if (!EventId.isValid(rawEventId)) return false
        val roomId = RoomId(room)
        val eventId = EventId(rawEventId)
        val audience = requireJoinedRoom(roomId)
        if (audience == RoomAudience.Direct(sdk.userId)) return false
        // Read only an actual decrypted peer event already in this owner's SDK timeline.
        val item = sdk.room.getTimelineEvent(roomId, eventId) {
            fetchTimeout = ZERO
            decryptionTimeout = ZERO
            allowReplaceContent = false
        }.first() ?: return false
        val event = item.event
        if (event.id != eventId || event.sender == sdk.userId || !audience.authorizes(roomId, item) ||
            !item.canMarkRead(audience)
        ) return false
        val marker = sdk.user.getReceiptsById(roomId, sdk.userId).first()
            ?.takeIf { it.roomId == roomId && it.userId == sdk.userId }?.receipts?.get(ReceiptType.Read)
        val alreadyRead = receiptAtOrBeyond(item, marker?.eventId) { id ->
            sdk.di.get<RoomTimelineStore>().get(id, roomId).first()
        }
        if (alreadyRead) return true
        sdk.api.room.setReceipt(roomId, eventId, ReceiptType.Read).getOrThrow()
        return true
    }

    private fun RoomAudience.historyEntry(roomId: RoomId, source: Flow<TimelineEvent>) =
        sdk.observeHistoryDecryption(roomId, source, historyRetries) { sessionOpen.value && authorizes(roomId, it) }

    fun timeline(room: String, limit: Int): Flow<DirectTimeline> {
        require(limit in 1 until Int.MAX_VALUE)
        val roomId = RoomId(room)
        return joinedAudience(roomId).flatMapLatest { audience ->
            if (audience == null) flowOf(DirectTimeline())
            else {
                val events = sdk.room.getLastTimelineEvents(roomId) {
                    fetchSize = 40
                    fetchTimeout = 6.seconds
                    decryptionTimeout = 20.seconds
                    allowReplaceContent = false
                    minSize = limit.toLong()
                    maxSize = limit.toLong() + 1
                }.toFlowList(MutableStateFlow(limit + 1))
                    .flatMapLatest { rows -> combineLatest(rows.map { audience.historyEntry(roomId, it) }) }
                val outbox = pendingMessages(roomId)
                combine(events, outbox, readReceipts(roomId, audience), timings?.revision ?: flowOf(0L),
                    recallClock.offsets) { latest, pending, receipt, _, _ ->
                    val window = latest.take(limit)
                    DirectTimeline(
                        messages = projectTimeline(roomId, audience, window, pending, receipt, latest),
                        canLoadOlder = window.lastOrNull()?.let {
                            it.visibleIn(roomId) && (latest.size > limit ||
                                it.previousEventId != null || it.gap?.hasGapBefore == true)
                        } == true,
                    )
                }
            }
        }.distinctUntilChanged()
    }

    fun historyWindow(
        room: String,
        actions: Flow<DirectHistoryAction>,
        followsLatest: StateFlow<Boolean>,
        recentSince: Long? = null,
    ): Flow<DirectTimeline> {
        val roomId = RoomId(room)
        return projectedRoom(roomId).map { conversation ->
            (conversation?.joinedAudience()) to conversation?.takeIf { it.membership == DirectMembership.ARCHIVED }
                ?.let { archived -> archived.archivedThrough?.let { EventId(it) to UserId(archived.peerId) } }
        }.distinctUntilChanged().combine(cutoff(roomId)) { audience, _ -> audience }
            .flatMapLatest { (audience, archive) ->
            if (archive != null) return@flatMapLatest archivedHistoryWindow(roomId, archive.first, archive.second, actions)
            if (audience == null) actions.mapNotNull { action ->
                (action as? DirectHistoryAction.Locate)?.let {
                    DirectTimeline(historyLoadFailed = true, locateRequest = it.requestId)
                }
            }.onStart { emit(DirectTimeline()) }
            else {
                // Cache only exact predecessor state for this joined window. No history or network
                // requests for a membership line, even while receipts or decryption are updating.
                val previousById = mutableMapOf<EventId, StateEvent<*>>()
                val events = channelFlow {
                    val windows = sdk.room.observeHistoryWindow(roomId, actions, followsLatest, historyLimits.value[room], recentSince) { target ->
                        sessionOpen.value && audience.authorizes(roomId, target) && target.canMarkRead(audience)
                    }.shareIn(this, SharingStarted.Eagerly, replay = 1)
                    val entries = windows.map { it.entries }.distinctUntilChanged().flatMapLatest { active ->
                        combineLatest(active.asReversed().map { audience.historyEntry(roomId, it) })
                            .map { items -> active to items.filter { it.event.roomId == roomId } }
                    }
                    combine(windows, entries) { window, (active, items) ->
                        // Updating the loading state should not restart up to three pages of decryption observers.
                        if (window.entries == active) window to items else null
                    }.filterNotNull().collect { send(it) }
                }
                val outbox = pendingMessages(roomId)
                combine(events, outbox, readReceipts(roomId, audience), timings?.revision ?: flowOf(0L),
                    recallClock.offsets) { (window, items), pending, receipt, _, _ ->
                    val messages = projectTimeline(
                        roomId, audience, items, if (window.showPending) pending else emptyList(), receipt,
                        membershipLines = if (audience == RoomAudience.Group) {
                            membershipLines(roomId, items, previousById)
                        } else emptyMap(),
                    )
                    val target = window.located
                    DirectTimeline(
                        messages = messages,
                        canLoadOlder = window.canLoadOlder,
                        canLoadNewer = window.canLoadNewer,
                        earlierFolded = window.earlierFolded,
                        atLatest = window.atLatest,
                        loadingHistory = window.loading,
                        // The SDK validates the hit before swapping windows. A later
                        // recall or user cancellation is not a paging failure.
                        historyLoadFailed = window.failed,
                        latestJump = window.latestJump,
                        locateRequest = target?.requestId ?: 0L,
                    )
                }
            }
        }.distinctUntilChanged()
    }

    private fun archivedHistoryWindow(
        roomId: RoomId,
        boundary: EventId,
        peer: UserId,
        actions: Flow<DirectHistoryAction>,
    ): Flow<DirectTimeline> {
        val audience = RoomAudience.Direct(peer)
        val store = sdk.di.get<RoomTimelineStore>()
        return store.observeArchivedRoomPage(roomId, sdk.userId, peer, boundary, actions, historyLimits.value[roomId.full]).flatMapLatest { page ->
            val entries = page.newestFirst.asReversed().map { id ->
                store.get(id, roomId).flatMapLatest { item ->
                    when {
                        item == null || item.event.id != id -> flowOf(null)
                        audience.authorizesTombstone(roomId, item) -> flowOf(displayEvent(item, roomId, audience, emptySet()))
                        audience.authorizes(roomId, item) -> localPreview(roomId, item).map {
                            displayEvent(it, roomId, audience, emptySet())?.copy(replyTo = null, recallDeadline = null)
                        }
                        else -> flowOf(null)
                    }
                }
            }
            val messages = if (entries.isEmpty()) flowOf(emptyList()) else combineLatest(entries)
            messages.map {
                DirectTimeline(
                    messages = it.filterNotNull(),
                    canLoadOlder = page.canLoadOlder,
                    canLoadNewer = page.canLoadNewer,
                    atLatest = !page.canLoadNewer,
                    archivedThrough = boundary.full,
                    locateRequest = page.rejectedLocate,
                    historyLoadFailed = page.rejectedLocate != 0L,
                )
            }
        }
    }

    private data class TimelineReceipts(
        val peer: RoomUserReceipts.Receipt? = null,
        val group: List<GroupReaderReceipt> = emptyList(),
    )

    private data class GroupReaderReceipt(val reader: GroupMessageReader, val marker: RoomUserReceipts.Receipt)

    private fun readReceipts(roomId: RoomId, audience: RoomAudience): Flow<TimelineReceipts> {
        val receipts = when (audience) {
            is RoomAudience.Direct -> if (audience.peer == sdk.userId) flowOf(TimelineReceipts())
            else sdk.user.getReceiptsById(roomId, audience.peer)
                .map { TimelineReceipts(peer = it?.receipts?.get(ReceiptType.Read)) }
            RoomAudience.Group -> sdk.user.getAllReceipts(roomId).flatMapLatest { users ->
                val participantReceipts = users.filterKeys { it != sdk.userId && it.domain == sdk.userId.domain }
                    .map { (participant, markers) ->
                        combine(markers, sdk.user.getById(roomId, participant)) { roomReceipts, member ->
                            val marker = roomReceipts?.receipts?.get(ReceiptType.Read)
                            val profile = member?.event?.content
                            if (roomReceipts?.roomId != roomId || roomReceipts.userId != participant || marker == null ||
                                member?.userId != participant || member.event.roomIdOrNull != roomId ||
                                profile?.membership != Membership.JOIN
                            ) null
                            else GroupReaderReceipt(
                                GroupMessageReader(participant.full, profile.displayName, profile.avatarUrl), marker,
                            )
                        }
                    }
                combineLatest(participantReceipts).map { TimelineReceipts(group = it.filterNotNull()) }
            }
        }
        return receipts.distinctUntilChanged()
    }

    private suspend fun membershipLines(
        room: RoomId, items: List<TimelineEvent>, previousById: MutableMap<EventId, StateEvent<*>>,
    ): Map<EventId, DirectMessage> {
        val visible = items.mapNotNull { item ->
            (item.event as? StateEvent<*>)?.takeIf { it.content is MemberEventContent && item.visibleIn(room) }
        }
        previousById.keys.retainAll(visible.mapNotNull { it.unsigned?.replacesState }.toSet())
        if (visible.isEmpty()) return emptyMap()
        val byId = visible.associateBy { it.id }
        val proof = membershipUpdates?.journal?.updates?.value.orEmpty().asSequence()
            .filter { it.roomId == room.full }.associateBy { it.id }
        val lines = mutableMapOf<EventId, DirectMessage>()
        for (event in visible) {
            val replacement = event.unsigned?.replacesState
            val previous = if (replacement == null) null else byId[replacement] ?: previousById[replacement]
                ?: if (event.unsigned?.previousContent != null || event.id.full in proof) null else {
                    val stored = sdk.di.get<RoomTimelineStore>().get(replacement, room).first()?.event as? StateEvent<*>
                    stored?.also { previousById[replacement] = it }
                }
            if (!sessionOpen.value) return emptyMap()
            groupMembershipLine(sdk.userId, room, event, previous, proof[event.id.full])?.let { lines[event.id] = it }
        }
        return lines
    }

    private suspend fun projectTimeline(
        roomId: RoomId,
        audience: RoomAudience,
        newestFirst: List<TimelineEvent>,
        pending: List<DirectMessage>,
        receipts: TimelineReceipts,
        receiptContext: List<TimelineEvent> = newestFirst,
        membershipLines: Map<EventId, DirectMessage> = emptyMap(),
    ): List<DirectMessage> {
        val receipt = receipts.peer
        val acknowledgedReads = coveredReadEvents(receiptContext, receipt?.eventId)
        val readAt = receipt?.receipt?.timestamp?.takeIf { it > 0 }
        val groupReads = groupReads(roomId, receiptContext, receipts.group)
        val seenIds = newestFirst.mapTo(mutableSetOf()) { it.event.id.full }
        val seenTransactions = newestFirst.mapNotNullTo(mutableSetOf()) {
            it.event.unsigned?.transactionId?.takeIf { _ -> it.event.sender == sdk.userId }?.let { txn -> "txn:$txn" }
        }
        val history = if (audience is RoomAudience.Direct && audience.peer != sdk.userId) {
            callHistory(roomId.full, audience.peer.full, sdk.userId.full,
                newestFirst.asReversed().filter { audience.authorizes(roomId, it) }, timings)
        } else emptyMap()
        val events = newestFirst.asReversed().mapNotNull {
            membershipLines[it.event.id]?.let { line -> return@mapNotNull line }
            history[it.event.id.full]?.let { record -> return@mapNotNull record }
            val message = displayEvent(it, roomId, audience, acknowledgedReads, readAt)
            val readers = groupReads[it.event.id]
            if (message?.own == true && readers != null) message.copy(groupReaders = readers) else message
        }
        val local = pending.filter {
            it.eventId !in seenIds && it.id !in seenTransactions
        }.sortedBy { it.timestamp }.map {
            if (it.eventId != null && it.eventId == receipt?.eventId?.full) {
                it.copy(status = DirectMessageStatus.READ, readAt = readAt)
            } else it
        }
        val visible = if (audience == RoomAudience.Group) collapseGroupCallMarkers(events) else events
        return (visible + local).distinctBy(DirectMessage::id)
    }

    private fun groupReads(
        roomId: RoomId,
        events: List<TimelineEvent>,
        receipts: List<GroupReaderReceipt>,
    ): Map<EventId, List<GroupMessageReader>> {
        if (receipts.isEmpty()) return emptyMap()
        val eligibleMessages = events.filter {
            RoomAudience.Group.authorizes(roomId, it) && it.canMarkRead(RoomAudience.Group)
        }.associateBy { it.event.id }
        val byEvent = mutableMapOf<EventId, MutableList<GroupMessageReader>>()
        for ((reader, marker) in receipts.sortedWith(compareByDescending<GroupReaderReceipt> { it.marker.receipt.timestamp }
            .thenBy { it.reader.userId })) {
            for (eventId in groupReadTargets(events, marker.eventId, eligibleMessages, sdk.userId)) {
                byEvent.getOrPut(eventId, ::mutableListOf).add(reader)
            }
        }
        return byEvent
    }

    private val groupNoticeFormat = "io.github.kangqiovo.rinlo.group.announcement.v1"

    private fun displayEvent(
        item: TimelineEvent, roomId: RoomId, audience: RoomAudience, readEvents: Set<EventId>, readAt: Long? = null,
    ): DirectMessage? {
        val event = item.event
        val own = event.sender == sdk.userId
        val transaction = event.unsigned?.transactionId?.takeIf { own }
        val key = transaction?.let { "txn:$it" } ?: event.id.full
        if (audience.authorizesTombstone(roomId, item)) {
            return DirectMessage(
                id = key, own = own, text = "", timestamp = event.originTimestamp,
                status = DirectMessageStatus.REDACTED, eventId = event.id.full, senderId = event.sender.full,
                recalledBySender = event.messageRedaction() == MessageRedaction.Sender,
            )
        }
        if (!audience.authorizes(roomId, item)) return null
        val decrypted = item.content?.getOrNull()
        if (audience == RoomAudience.Group && decrypted is RoomMessageEventContent.Unknown) {
            decrypted.groupCallSummary(roomId.full, event.sender.full, event.originTimestamp)?.let { summary ->
                return DirectMessage(id = "call:" + event.id.full, own = own, text = "", timestamp = event.originTimestamp,
                    status = DirectMessageStatus.SENT, eventId = event.id.full, senderId = event.sender.full, call = summary)
            }
        }
        val message = decrypted.directContent()
        val recordCount = decrypted.forwardedBundle()?.size
        val understood = message != null || recordCount != null
        if (!understood && item.content?.isSuccess == true) return null
        val read = understood && own && event.id in readEvents
        return DirectMessage(
            id = key,
            own = own,
            // The Matrix fallback is protocol text. Render a localized label from the decoded type.
            text = if (recordCount != null) "" else message.visibleBody(),
            timestamp = event.originTimestamp,
            status = when {
                !understood -> DirectMessageStatus.ENCRYPTED
                read -> DirectMessageStatus.READ
                else -> DirectMessageStatus.SENT
            },
            eventId = event.id.full,
            image = message is Image,
            originalPhoto = message is Image && message.sentAsOriginal,
            thumbnailRatio = (message as? Image)?.thumbnailRatio(),
            motionPhoto = message is Image && message.motionHint,
            replyTo = message?.relatesTo?.replyTo?.eventId?.full,
            senderId = event.sender.full,
            file = (message as? FileMessage)?.chatFileDetails(),
            location = (message as? MatrixLocation)?.validatedLocation(),
            contactCard = message.contactCard(sdk.userId.domain),
            readAt = readAt?.takeIf { read && it >= event.originTimestamp },
            recallDeadline = if (own && managedRecalls && understood) recallClock.localDeadline(event.originTimestamp) else null,
            forwardedRecordCount = recordCount,
            groupAnnouncement = audience == RoomAudience.Group && message is Text &&
                message.format == groupNoticeFormat && message.formattedBody == message.body &&
                groups.isOwner(roomId, event.sender),
            aiGenerated = message?.aiAttributed == true,
        )
    }

    private fun Any?.forwardedBundle(): List<ForwardBundleEntry>? = (this as? RoomMessageEventContent)
        ?.let { MatrixForwardBundleCodec.decode(it, sdk.userId.domain) }

    private fun Any?.isVisibleChatContent(): Boolean = directContent() != null || forwardedBundle() != null

    private fun TimelineEvent.canMarkRead(audience: RoomAudience): Boolean {
        val message = content?.getOrNull()
        return message.isVisibleChatContent() || audience == RoomAudience.Group &&
            message is RoomMessageEventContent.Unknown &&
            message.groupCallSummary(event.roomId.full, event.sender.full, event.originTimestamp) != null
    }

    private fun pendingMessages(roomId: RoomId): Flow<List<DirectMessage>> =
        sdk.room.getOutbox(roomId).flatMapLatest { entries ->
            combineLatest(entries.map { entry ->
                entry.flatMapLatest pendingEntry@{ pending ->
                    if (pending == null || pending.roomId != roomId) return@pendingEntry flowOf(null)
                    val content = pending.queuedChatContent() ?: return@pendingEntry flowOf(null)
                    // A sent item may linger in the SDK outbox during sync. Match it by
                    // real server time before showing it again. Unsent work is untouched.
                    val eventId = pending.eventId
                    val deliveryStatus = delivery.observe(pending)
                    if (eventId == null || historyLimits.value[roomId.full] == null) {
                        deliveryStatus.map { displayPending(pending, content, it) }
                    } else combine(deliveryStatus, sdk.di.get<RoomTimelineStore>().get(eventId, roomId)) { status, stored ->
                        if (stored != null && stored.event.id == eventId && stored.visibleIn(roomId)) {
                            displayPending(pending, content, status)
                        } else null
                    }
                }
            }).map { it.filterNotNull() }
        }

    private fun displayPending(
        pending: RoomOutboxMessage<*>, content: RoomMessageEventContent, status: DirectMessageStatus,
    ): DirectMessage {
        return DirectMessage(
            id = "txn:${pending.transactionId}",
            own = true,
            text = content.visibleBody(),
            aiGenerated = content.aiAttributed,
            timestamp = pending.createdAt.toEpochMilliseconds(),
            status = status,
            eventId = pending.eventId?.full,
            image = content is Image,
            originalPhoto = content is Image && content.sentAsOriginal,
            thumbnailRatio = (content as? Image)?.thumbnailRatio(),
            motionPhoto = content is Image && content.motionHint,
            replyTo = content.relatesTo?.replyTo?.eventId?.full,
            senderId = sdk.userId.full,
            file = (content as? FileMessage)?.chatFileDetails(),
            location = (content as? MatrixLocation)?.validatedLocation(),
            contactCard = content.contactCard(sdk.userId.domain),
        )
    }

    private companion object {
        const val TYPING_TIMEOUT_MS = 12_000L
        const val AUTO_REPLY_MAX_EVENT_AGE = 120_000L
        const val PREVIEW_TEXT_LENGTH = 512
        val SELF_CHAT_ROOM_TYPE = CreateEventContent.RoomType.Unknown("io.github.kangqiovo.rinlo.self_chat")
    }
}

internal val MutedRoomTag = TagEventContent.TagName.Unknown("u.rinlo.muted")

internal fun RoomOutboxMessage<*>.queuedChatContent(attachmentOnly: Boolean = false): RoomMessageEventContent? =
    if (isDraft) null else content.directContent()?.takeIf { !attachmentOnly || it is FileMessage || it is Image }

private fun Any?.directContent(): RoomMessageEventContent? = when (this) {
    is Text -> takeUnless { isForwardBundle }
    is Image -> takeIf(Image::isEncryptedImage)
    is FileMessage -> takeIf { chatFileDetails() != null }
    is MatrixLocation -> takeIf { validatedLocation() != null }
    else -> null
}

private fun MatrixLocation.validatedLocation(): DirectLocation? =
    geoUri.takeIf { externalUrl == null }?.let(DirectLocation::fromGeoUri)

/** A recall can move the newest visible peer message backwards. Don't replace our own
 * newer public marker with that older message. Inspect only adjacent, locally stored
 * links. An unrelated receipt, gap or missing entry never proves the target was read. */
internal suspend fun receiptAtOrBeyond(
    target: TimelineEvent, marker: EventId?, local: suspend (EventId) -> TimelineEvent?,
): Boolean {
    if (marker == null) return false
    if (marker == target.event.id) return true
    var older = target
    val visited = mutableSetOf(target.event.id)
    while (visited.size < 256 && older.gap?.hasGapAfter != true) {
        val id = older.nextEventId ?: return false
        if (!visited.add(id)) return false
        val next = local(id) ?: return false
        if (next.event.id != id || next.event.roomId != target.event.roomId ||
            next.previousEventId != older.event.id || next.gap?.hasGapBefore == true
        ) return false
        if (id == marker) return true
        older = next
    }
    return false
}

/** A public receipt identifies an event, not a wall-clock interval. Receipt timestamps
 * can order avatars but cannot invalidate the marker or extend it to a later event. */
internal fun groupReadTargets(
    events: List<TimelineEvent>, marker: EventId, eligibleMessages: Map<EventId, TimelineEvent>, owner: UserId,
): List<EventId> {
    if (marker !in eligibleMessages) return emptyList()
    val covered = coveredReadEvents(events, marker, allowRelatedCoverage = false, eligibleMessages = eligibleMessages.keys)
    return covered.filter { eligibleMessages[it]?.event?.sender == owner }
}

internal fun coveredReadEvents(
    events: List<TimelineEvent>,
    readEventId: EventId?,
    allowRelatedCoverage: Boolean = true,
    eligibleMessages: Set<EventId>? = null,
): Set<EventId> {
    if (readEventId == null) return emptySet()
    val marker = events.indexOfFirst { it.event.id == readEventId }
    if (marker == -1) return setOf(readEventId)
    val marked = events[marker]
    // Trixnity discards thread_id. Propagate along locally linked main-timeline messages.
    // In a group, even a reply can belong to a thread through its parent relation.
    fun TimelineEvent.allowsReadCoverage(): Boolean {
        val message = content?.getOrNull() as? RoomMessageEventContent ?: return false
        // Reuse the already validated group set rather than decoding a bundle once per reader.
        if (eligibleMessages != null) {
            if (event.id !in eligibleMessages) return false
        } else if (message.directContent() == null &&
            MatrixForwardBundleCodec.decode(message, event.sender.domain) == null
        ) return false
        return if (allowRelatedCoverage) message.relatesTo !is RelatesTo.Thread else message.relatesTo == null
    }
    if (!marked.allowsReadCoverage()) return setOf(readEventId)
    return buildSet {
        add(readEventId)
        var newer = marked
        for (index in marker + 1 until events.size) {
            val older = events[index]
            if (newer.event.roomId != older.event.roomId || newer.previousEventId != older.event.id ||
                newer.gap?.hasGapBefore == true
            ) break
            if (older.allowsReadCoverage()) add(older.event.id)
            newer = older
        }
    }
}

internal fun RoomMessageEventContent?.visibleBody(): String {
    if (this == null) return ""
    val authored = body.withoutForwardReplyFallback(relatesTo)
    return when (this) {
        is Text -> if (format != ContactCardFormat && authored.hasLegacyAiPrefix()) authored.removePrefix(AutoReplyPrefix) else authored
        is Image -> authored.takeIf { fileName != null && it != fileName }.orEmpty()
        is FileMessage -> authored.takeIf { fileName != null && it != fileName }.orEmpty()
        else -> ""
    }
}

private inline fun <reified T> combineLatest(flows: Collection<Flow<T>>): Flow<List<T>> =
    if (flows.isEmpty()) flowOf(emptyList()) else combine(flows) { it.toList() }

private fun fail(reason: DirectChatFailureReason): Nothing = throw DirectChatFailure(reason)
