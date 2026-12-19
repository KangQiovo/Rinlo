package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.clientserverapi.client.SyncState
import de.connect2x.trixnity.clientserverapi.client.getStateEvent
import de.connect2x.trixnity.core.ClientEventEmitter.Priority
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.ClientEvent.RoomEvent.StateEvent
import de.connect2x.trixnity.core.model.events.m.room.CreateEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.MemberEventContent
import de.connect2x.trixnity.core.model.events.m.room.Membership
import de.connect2x.trixnity.core.model.events.m.room.PowerLevelsEventContent
import de.connect2x.trixnity.core.model.events.m.room.RedactionEventContent
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.GroupHistoryState
import io.github.kangqiovo.rinlo.chat.GroupRole
import io.github.kangqiovo.rinlo.chat.HistoryPageSource
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Existing rooms use JOINED history visibility. A new device must not import a moderator's
 * Megolm sessions or inject fabricated events into the Matrix timeline. An online moderator
 * can instead show that device a read-only, paged transcript via the SDK Olm channel.
 * The copies live only in this session, isolated from receipts, the outbox and notifications.
 */
internal class MatrixGroupHistory(
    private val sdk: MatrixClient,
    owner: Job,
    private val transport: MatrixGroupTransport,
    private val limits: StateFlow<LocalHistoryLimits>,
    private val active: () -> Boolean,
    private val access: suspend (RoomId) -> GroupAccess,
    private val decrypt: suspend (RoomId, TimelineEvent) -> RoomMessageEventContent?,
    private val project: (RoomId, HistoryRow) -> DirectMessage?,
) {
    private class CachedPage(val ids: List<String>, val next: String?, val peer: String, val partial: Boolean)
    private class Window {
        val state = MutableStateFlow(GroupHistoryState())
        val rows = ConcurrentHashMap<String, HistoryRow>()
        val focused = ConcurrentHashMap<Any, Map<String, HistoryRow>>()
        val selectedFile = AtomicReference<HistoryRow?>()
        val pickerFile = AtomicReference<HistoryRow?>()
        val revision = MutableStateFlow(0L)
        val pageLock = Mutex()
        // Page numbers are stable as older rows are prepended to the display list.
        val searchPrefix = HistoryCopyPrefix + UUID.randomUUID() + "/"
        val pages = ConcurrentHashMap<Int, CachedPage>()
        val withdrawn = ConcurrentHashMap.newKeySet<String>()
        val cursors = mutableSetOf<String>()
        var after: String? = null
    }
    private class Exchange(
        val room: RoomId, val peer: UserId, val request: HistoryRequest, val before: Long,
    ) {
        val devices = mutableMapOf<String, HistoryParts>()
        val response = CompletableDeferred<HistoryPage>()
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob(owner))
    private val windows = ConcurrentHashMap<RoomId, Window>()
    private val requests = ConcurrentHashMap<String, Exchange>()
    private val serving = ConcurrentHashMap.newKeySet<Pair<String, String>>()
    private val capacity = Semaphore(2)
    private val fetching = Semaphore(2)
    private val unsubscribe = sdk.api.sync.subscribe(Priority.AFTER_DEFAULT) { sync ->
        val rooms = sync.syncResponse.room
        rooms?.leave?.keys?.forEach(::forget)
        for ((room, batch) in rooms?.join.orEmpty()) {
            for (event in batch.timeline?.events.orEmpty()) {
                if (event.roomId != room) continue
                val redacted = (event.content as? RedactionEventContent)?.redacts
                if (redacted != null) windows[room]?.let { window ->
                    val key = HistoryCopyPrefix + redacted.full
                    window.withdrawn.add(key)
                    window.rows.remove(key)
                    window.selectedFile.updateAndGet { it?.takeUnless { row -> row.id == redacted.full } }
                    window.pickerFile.updateAndGet { it?.takeUnless { row -> row.id == redacted.full } }
                    window.revision.update { it + 1 }
                    window.state.update { old -> old.copy(messages = old.messages.filterNot { it.id == key }) }
                }
                if (event is StateEvent<*> && event.confirmsGroupJoin(room, sdk.userId, event.id) &&
                    (event.unsigned?.previousContent as? MemberEventContent)?.membership != Membership.JOIN) {
                    // Server-side friend admission may skip an explicit joinRoom call.
                    // Do not load members or perform network I/O from the SDK callback.
                    scope.launch {
                        try {
                            if (sdk.room.getState(room, CreateEventContent::class).first()?.content?.type == RINLO_GROUP_ROOM_TYPE) {
                                request(room.full, firstOnly = true)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // The selected group will retry after local state becomes available.
                        }
                    }
                }
            }
        }
    }

    init {
        scope.launch {
            transport.historyIncoming.collect { item ->
                val packet = item.packet
                try {
                    val json = Json.parseToJsonElement(packet.payload).jsonObject
                    if ("join" in json) {
                        val request = HistoryRequest.read(json)
                        val key = packet.roomId to packet.userId
                        if (!serving.add(key)) return@collect
                        if (!capacity.tryAcquire()) {
                            serving.remove(key)
                            return@collect
                        }
                        launch {
                            try {
                                withTimeoutOrNull(25_000L) { serve(item, request) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // A revoked device, stale membership or unreadable page has no fallback.
                            } finally {
                                serving.remove(key)
                                capacity.release()
                            }
                        }
                    } else reply(packet, json)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Malformed messages and replies to an expired request are not actionable.
                }
            }
        }
        scope.launch {
            sdk.syncState.map { it == SyncState.RUNNING }.distinctUntilChanged().collect { online ->
                if (online) windows.forEach { (id, window) ->
                    if (window.state.value.failed) request(id.full)
                }
            }
        }
    }

    private fun reply(packet: GroupPacket, json: JsonObject) {
        val wait = requests[json.getValue("request").jsonPrimitive.content] ?: return
        if (packet.userId != wait.peer.full || packet.roomId != wait.room.full || wait.response.isCompleted) return
        val parts = wait.devices.getOrPut(packet.deviceId) { HistoryParts() }
        val page = parts.add(json, wait.request, sdk.userId.domain, wait.before) ?: return
        // A freshly signed-in moderator device may lack the keys which another
        // device on the same account already has. Prefer a complete answer.
        if (!page.incomplete) wait.response.complete(page)
        else scope.launch {
            delay(2_000L)
            if (requests[wait.request.id] === wait) wait.response.complete(page)
        }
    }

    fun observe(room: String): Flow<GroupHistoryState> {
        val id = RoomId(room)
        return windows.computeIfAbsent(id) { Window() }.state
    }

    /** Never pass a transcript cursor to Matrix or send search terms to group peers. */
    fun searchStart(room: RoomId, includeOlder: Boolean): String? {
        val window = windows.computeIfAbsent(room) { Window() }
        return if (window.pages.isNotEmpty() || includeOlder && window.state.value.canLoadOlder)
            window.searchPrefix + "0" else null
    }

    suspend fun search(
        room: RoomId, cursor: String, query: ChatHistoryQuery, allowedLink: (String) -> Boolean,
    ): ChatHistorySearchPage {
        val window = checkNotNull(windows[room])
        check(cursor.startsWith(window.searchPrefix))
        val position = cursor.removePrefix(window.searchPrefix).toInt()
        check(position in 0..window.pages.size)
        if (query.includeOlder && position == window.pages.size && window.state.value.canLoadOlder) {
            request(room.full)
            val current = window.state.first { !it.loading }
            if (current.failed) throw IOException("History unavailable")
        }
        check(active() && windows[room] === window)
        val page = window.pages[position]?.ids.orEmpty()
        val next = position + 1
        val more = next < window.pages.size || query.includeOlder && window.state.value.canLoadOlder
        val matches = page.mapNotNull { id -> row(room, id)?.let { project(room, it) } }
            .filter { query.matches(it, allowedLink) }
        return ChatHistorySearchPage(matches, if (more) window.searchPrefix + next else null, page.size,
            complete = true, partial = window.state.value.incomplete)
    }

    // Inbox search only keeps compact hits. Do not prepend thousands of pages to the
    // reading window or retain every moderator reply when a term has no matches.
    fun scanInbox(
        room: RoomId, cursor: String, query: ChatHistoryQuery, allowedLink: (String) -> Boolean,
    ): Flow<ChatHistorySearchPage> = flow {
        val window = checkNotNull(windows[room])
        check(query.includeOlder && cursor == window.searchPrefix + "0")
        val cachedState = window.state.first { !it.loading }
        var after: String? = null
        var peer = cachedState.sourceId
        var partial = false
        var index = 0
        val seen = mutableSetOf<String>()
        do {
            currentCoroutineContext().ensureActive()
            check(active() && windows[room] === window && limits.value[room.full] == null)
            val cached = window.pages[index]
            if (cached != null && !cached.partial) {
                val matches = cached.ids.mapNotNull { id -> row(room, id)?.let { project(room, it) } }
                    .filter { query.matches(it, allowedLink) }
                peer = cached.peer
                after = cached.next
                index++
                emit(ChatHistorySearchPage(matches, examined = cached.ids.size, committedBatch = true))
            } else {
                // An incomplete page must be fetched again from its own start. Its replacement
                // can have different boundaries, so do not splice later cached pages onto it.
                index = -1
                val (source, page) = readForSearch(room, window, after, peer) ?: break
                val matches = page.rows.mapNotNull { row ->
                    project(room, row)?.takeIf { it.id !in window.withdrawn && query.matches(it, allowedLink) }
                }
                partial = partial || page.incomplete
                peer = source.full
                emit(ChatHistorySearchPage(matches, examined = page.rows.size, committedBatch = true,
                    source = if (matches.isEmpty()) null else reopen(room, window, after, source.full)))
                after = page.next
            }
            check(after == null || seen.add(after))
        } while (after != null)
        emit(ChatHistorySearchPage(emptyList(), complete = true, partial = partial))
    }

    private suspend fun readForSearch(room: RoomId, window: Window, after: String?, peer: String?): Pair<UserId, HistoryPage>? {
        val page = fetching.withPermit {
            withTimeoutOrNull(65_000L) { Result.success(exchange(room, window, after, peer)) }
                ?: throw IOException("History unavailable")
        }
        check(active() && windows[room] === window && limits.value[room.full] == null)
        return page.getOrThrow()
    }

    /** Keep the cursor, never the moderator's decoded page. On click recheck both memberships
     * and withdrawals. Only the active detail view can resolve these attachment references. */
    private fun reopen(room: RoomId, window: Window, after: String?, peer: String) = HistoryPageSource {
        flow {
            val result = withTimeoutOrNull(90_000L) { readForSearch(room, window, after, peer) }
                ?: throw IOException("History unavailable")
            val (source, page) = result
            val rows = page.rows.associateBy { HistoryCopyPrefix + it.id }
            val key = Any()
            try {
                window.focused[key] = rows
                window.revision.update { it + 1 }
                emitAll(combine(window.revision, limits) { _, cutoff ->
                    if (windows[room] !== window || !active() || cutoff[room.full] != null) {
                        GroupHistoryState(canLoadOlder = false)
                    } else GroupHistoryState(
                        messages = rows.mapNotNull { (id, row) ->
                            if (id in window.withdrawn) null else project(room, row)
                        }.sortedBy { it.timestamp },
                        canLoadOlder = false, incomplete = page.incomplete, sourceId = source.full,
                    )
                })
            } finally {
                // A system document picker can put the chat in the background. Keep only
                // the selected attachment for a bounded return, not a page of messages.
                val file = window.selectedFile.get()
                if (file != null && rows[HistoryCopyPrefix + file.id] === file &&
                    window.selectedFile.compareAndSet(file, null) && windows[room] === window &&
                    HistoryCopyPrefix + file.id !in window.withdrawn && limits.value[room.full] == null) {
                    window.pickerFile.set(file)
                    scope.launch {
                        delay(120_000L)
                        window.pickerFile.compareAndSet(file, null)
                    }
                }
                window.focused.remove(key)
                window.revision.update { it + 1 }
            }
        }.catch {
            if (it is CancellationException || it !is Exception) throw it
            emit(GroupHistoryState(failed = true, canLoadOlder = false))
        }.flowOn(Dispatchers.IO)
    }

    fun request(room: String, firstOnly: Boolean = false, retry: Boolean = false) {
        if (!active() || !RoomId.isValid(room)) return
        val id = RoomId(room)
        val window = windows.computeIfAbsent(id) { Window() }
        val state = window.state.value
        if (state.loading || !state.canLoadOlder || firstOnly && window.after != null ||
            !window.state.compareAndSet(state, state.copy(loading = true, failed = false))) return
        scope.launch {
            try {
                val next = fetching.withPermit {
                    withTimeoutOrNull(65_000L) { fetch(id, window, state) }
                }
                if (windows[id] === window) window.state.update {
                    (next ?: state.copy(failed = true)).withoutWithdrawn(window)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (windows[id] === window) window.state.update { state.copy(failed = true).withoutWithdrawn(window) }
            }
            // The first JOIN and the other device's key list can land in different
            // sync batches. Retry once without a polling loop or requiring a new join.
            if (!retry && window.state.value.failed) {
                delay(3_000L)
                if (windows[id] === window && window.state.value.failed && sdk.syncState.value == SyncState.RUNNING) {
                    request(room, retry = true)
                }
            }
        }
    }

    private fun GroupHistoryState.withoutWithdrawn(window: Window) =
        if (window.withdrawn.isEmpty()) this else copy(messages = messages.filterNot { it.id in window.withdrawn })

    private suspend fun exchange(
        room: RoomId, window: Window, after: String?, preferred: String?,
    ): Pair<UserId, HistoryPage>? = window.pageLock.withLock {
        check(windows[room] === window)
        check(active() && sdk.syncState.value == SyncState.RUNNING)
        val policy = access(room)
        val self = checkNotNull(sdk.room.getState(room, MemberEventContent::class, sdk.userId.full).first() as? StateEvent<*>)
        check(self.confirmsGroupJoin(room, sdk.userId, self.id))
        if (self.sender == policy.matrixCreator || !limits.value.allows(room.full, self.originTimestamp)) {
            return@withLock null
        }
        val members = sdk.api.room.getMembers(room, membership = Membership.JOIN).getOrThrow()
        check(members.singleOrNull { it.sender == sdk.userId }?.confirmsGroupJoin(room, sdk.userId, self.id) == true)
        val moderators = members.filter {
            it.sender != sdk.userId && it.sender.domain == sdk.userId.domain &&
                policy.role(it.sender) != GroupRole.MEMBER && it.confirmsGroupJoin(room, it.sender, it.id)
        }.map { it.sender }.distinct().sortedBy {
            when {
                it.full == preferred -> 0
                it == policy.ownerId -> 1
                else -> 2
            }
        }
        check(moderators.isNotEmpty())
        var fallback: Pair<UserId, HistoryPage>? = null
        for (peer in moderators) {
            val request = HistoryRequest(self.id.full, after)
            val wait = Exchange(room, peer, request, self.originTimestamp)
            requests[request.id] = wait
            val page = try {
                if (!transport.sendHistory(room.full, peer, request.encode()) { active() }) continue
                withTimeoutOrNull(18_000L) { wait.response.await() } ?: continue
            } finally {
                requests.remove(request.id)
            }
            confirm(room, peer, sdk.userId, self.id)
            if (fallback == null || !page.incomplete || page.rows.size > fallback.second.rows.size) fallback = peer to page
            if (!page.incomplete) break
        }
        check(active() && windows[room] === window)
        checkNotNull(fallback)
    }

    private suspend fun fetch(room: RoomId, window: Window, old: GroupHistoryState): GroupHistoryState {
        val (source, page) = exchange(room, window, window.after, old.sourceId)
            ?: return GroupHistoryState(canLoadOlder = false)
        val through = limits.value[room.full]
        check(active() && windows[room] === window && (page.next == null || page.next !in window.cursors))
        val fresh = page.rows.filter { (through == null || it.time > through) &&
            HistoryCopyPrefix + it.id !in window.withdrawn && !window.rows.containsKey(HistoryCopyPrefix + it.id) }
            .mapNotNull { row -> project(room, row)?.let { it to row } }
        val added = fresh.map { it.first }.sortedBy { it.timestamp }
        val messages = when {
            added.isEmpty() -> old.messages
            old.messages.isEmpty() || added.last().timestamp <= old.messages.first().timestamp -> added + old.messages
            else -> (added + old.messages).sortedBy { it.timestamp }
        }
        val next = page.next?.takeUnless { through != null && page.rows.any { it.time <= through } }
        val result = GroupHistoryState(
            messages = messages, canLoadOlder = next != null, incomplete = old.incomplete || page.incomplete,
            sourceId = source.full,
        )
        currentCoroutineContext().ensureActive()
        window.after = next
        if (next != null) window.cursors.add(next)
        for ((message, row) in fresh) window.rows[message.id] = row
        window.pages[window.pages.size] = CachedPage(fresh.map { it.first.id }, next, source.full, page.incomplete)
        return result
    }

    // A stale role or INVITE must never be enough, even when the local roster has not
    // caught up. Match both real JOIN events and the current power-level version.
    private suspend fun confirm(room: RoomId, moderator: UserId, reader: UserId, join: EventId): StateEvent<*> {
        val policy = access(room)
        check(policy.role(moderator) != GroupRole.MEMBER && reader != moderator)
        val levels = sdk.api.room.getStateEvent<PowerLevelsEventContent>(room, "").getOrThrow()
        check(levels is StateEvent<*> && levels.roomId == room && levels.stateKey.isEmpty() &&
            levels.unsigned?.redactedBecause == null && levels.content == policy.levels &&
            sdk.room.getState(room, PowerLevelsEventContent::class).first()?.id == levels.id)
        val users = sdk.api.room.getMembers(room, membership = Membership.JOIN).getOrThrow()
        val member = users.single { it.stateKey == reader.full }
        val provider = users.single { it.stateKey == moderator.full }
        check(active() && member.confirmsGroupJoin(room, reader, join) &&
            provider.confirmsGroupJoin(room, moderator, provider.id))
        return member
    }

    private suspend fun serve(delivery: GroupDelivery, request: HistoryRequest) {
        val peer = UserId(delivery.packet.userId)
        val room = RoomId(delivery.packet.roomId)
        val member = confirm(room, sdk.userId, peer, EventId(request.join))
        val join = originalJoin(room, peer, member)
        val cursor = request.after ?: join.id.full
        val anchor = sdk.room.getTimelineEvent(room, EventId(cursor)) {
            // Only the authenticated join is eligible for an SDK context request.
            // Continuations must already exist in the moderator's own room window.
            fetchTimeout = if (request.after == null) 5.seconds else ZERO
            decryptionTimeout = ZERO
            allowReplaceContent = false
        }.first { it != null } ?: return
        check(anchor.event.id.full == cursor && anchor.event.roomId == room &&
            anchor.event.originTimestamp <= join.originTimestamp)
        val through = limits.value[room.full]
        val batch = sdk.room.readJoinedHistoryBatch(room, cursor, HistoryPageCount, through)
        val rows = mutableListOf<HistoryRow>()
        val originals = mutableListOf<TimelineEvent>()
        var last = cursor
        var size = 0
        var incomplete = through != null
        for ((id, item) in batch) {
            val original = checkNotNull(item)
            val event = original.event
            check(event.roomId == room && event.id.full == id && event.originTimestamp <= join.originTimestamp)
            if (event.content is MegolmEncryptedMessageEventContent && event.unsigned?.redactedBecause == null &&
                event.sender.domain == sdk.userId.domain && event.originTimestamp > 0) {
                val message = decrypt(room, original)
                if (message == null) incomplete = true else {
                    val row = HistoryRow(id, event.sender.full, event.originTimestamp, message)
                    if (project(room, row) != null) {
                        val bytes = row.encode().toString().encodeToByteArray().size
                        if (size > 0 && size + bytes > 18_000) break
                        rows.add(row)
                        originals.add(original)
                        size += bytes
                    }
                }
            }
            last = id
        }
        val next = last.takeIf { it != cursor && (batch.size == HistoryPageCount || it != batch.lastOrNull()?.first) }
        // Recheck against the server even when the entire page came from the local cache.
        // A redaction missed while offline must not reappear as a readable copy.
        val verified = mutableListOf<HistoryRow>()
        for (part in originals.indices.chunked(4)) {
            coroutineScope {
                part.map { index -> async {
                    val event = originals[index].event
                    val current = sdk.api.room.getEvent(room, event.id).getOrThrow()
                    rows[index].takeIf { matchesReplyTarget(room, event.id, event, current) }
                } }.awaitAll().filterNotNullTo(verified)
            }
        }
        for (part in HistoryPage(verified, next, incomplete).split(request.id)) {
            if (!transport.sendHistory(room.full, peer, part, delivery) {
                confirm(room, sdk.userId, peer, member.id)
                active() && verified.all { limits.value.allows(room.full, it.time) }
            }) return
        }
    }

    /** A nickname change is also a JOIN state update. Walk only this member's own
     * state chain to find the actual invitation boundary, never a caller-supplied date. */
    private suspend fun originalJoin(room: RoomId, user: UserId, latest: StateEvent<*>): StateEvent<*> {
        val seen = mutableSetOf<EventId>()
        var id = latest.id
        while (seen.add(id)) {
            val item = sdk.api.room.getEvent(room, id).getOrThrow() as? StateEvent<*> ?: error("Missing membership")
            check(item.confirmsGroupJoin(room, user, id))
            val prior = (item.unsigned?.previousContent as? MemberEventContent)?.membership
            if (prior != Membership.JOIN) return item
            id = checkNotNull(item.unsigned?.replacesState)
        }
        error("Invalid membership chain")
    }

    fun observeRow(room: RoomId, id: String): Flow<HistoryRow?> {
        val window = windows.computeIfAbsent(room) { Window() }
        return combine(window.state, window.revision, limits) { state, _, _ ->
            if (windows[room] !== window || (state.messages.none { it.id == id } &&
                    window.focused.values.none { it.containsKey(id) })) null else row(room, id)
        }.distinctUntilChanged()
    }

    fun selectFile(room: RoomId, id: String, row: HistoryRow) {
        val window = windows[room] ?: return
        if (window.focused.values.any { it[id] === row }) window.selectedFile.set(row)
    }

    fun row(room: RoomId, id: String): HistoryRow? {
        val window = windows[room] ?: return null
        val focused = window.focused.values.firstNotNullOfOrNull { it[id] }
        val picked = window.pickerFile.get()?.takeIf { HistoryCopyPrefix + it.id == id }
        return (window.rows[id] ?: (focused ?: picked)?.takeIf { limits.value[room.full] == null })?.takeIf {
            active() && id !in window.withdrawn && limits.value.allows(room.full, it.time)
        }
    }

    fun forget(room: RoomId) {
        windows.remove(room)?.apply {
            rows.clear()
            pages.clear()
            focused.clear()
            selectedFile.set(null)
            pickerFile.set(null)
            revision.update { it + 1 }
            state.value = GroupHistoryState(canLoadOlder = false)
        }
    }

    fun close() {
        unsubscribe()
        scope.cancel()
        requests.clear()
        windows.keys.forEach(::forget)
    }
}
