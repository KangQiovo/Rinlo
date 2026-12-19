package io.github.kangqiovo.rinlo

import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import io.github.kangqiovo.rinlo.admin.AdminFailure
import io.github.kangqiovo.rinlo.admin.AdminFailureKind
import io.github.kangqiovo.rinlo.chat.DirectChatUiState
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.MomentsMediaLink
import io.github.kangqiovo.rinlo.chat.MomentsPostLink
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.ChatNoticeSnapshot
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.MomentUploadControl
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.ui.*
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Home retains the SDK lease. Reopen the same owner's count stream after a transient
 * read failure without waiting for another login or starting a second sync. */
internal suspend fun collectChatNoticeSnapshots(
    current: () -> Boolean,
    subscribe: suspend () -> Flow<ChatNoticeSnapshot>,
    waitForRetry: suspend (Long) -> Unit = { delay(it) },
    publish: (ChatNoticeSnapshot) -> Unit,
) {
    var previous = emptyMap<String, Int>()
    var recovering = false
    flow<ChatNoticeSnapshot> {
        currentCoroutineContext().ensureActive()
        if (current()) emitAll(subscribe())
    }.retryWhen { cause, attempt ->
        // AndroidX SQLite uses android.database.SQLException on Android.
        val transient = when (cause) {
            is IOException, is android.database.SQLException -> true
            is MatrixSessionFailure -> cause.reason == SessionFailureReason.OPERATION_FAILED ||
                cause.reason == SessionFailureReason.RATE_LIMITED
            else -> false
        }
        if (!transient || !current()) return@retryWhen false
        recovering = true
        waitForRetry(1_000L shl attempt.coerceAtMost(5).toInt())
        current()
    }.catch { failure ->
        // retryWhen rethrows the original failure if the owner changed during
        // backoff. That expired subscription has no session left to notify.
        if (!current() && (failure is IOException || failure is android.database.SQLException)) return@catch
        // Lifecycle errors belong to the session owner. Never retry collector failures,
        // cancellation or programming errors.
        if (failure !is MatrixSessionFailure) throw failure
    }.takeWhile { current() }.collect { snapshot ->
        // The SDK replays server deltas before its local index. An omitted room in
        // this window is inconclusive, but an explicit zero takes effect immediately.
        if (snapshot.indexLoaded) recovering = false
        val next = if (recovering && previous.isNotEmpty()) {
            snapshot.copy(counts = previous + snapshot.counts)
        } else snapshot
        previous = next.counts
        publish(next)
    }
}

internal class MomentsController(
    private val scope: CoroutineScope,
    chats: StateFlow<DirectChatUiState>,
    private val onProfileHint: (AndroidMatrixSession, OwnProfileHint) -> Unit,
    private val routes: Flow<PresenceRoute>,
    private val application: android.app.Application,
) {
    private val mutableState = MutableStateFlow(MomentsUiState())
    val state = mutableState.asStateFlow()
    private val mutableCounts = MutableStateFlow(RinloNoticeCounts())
    // The Dock can start empty. The notification tray can already have an unread wake
    // from this account and must wait for a confirmed count, even when that count is zero.
    private val confirmedActivityCounts = MutableStateFlow<RinloNoticeCounts?>(null)
    val activityNoticeCounts = confirmedActivityCounts.asStateFlow()
    // Notifications need explicit server zeros to retire provisional receipts. The UI
    // continues to receive only positive counts for joined, non-self conversations.
    private val roomNotifications = MutableStateFlow(ChatNoticeSnapshot(emptyMap(), indexLoaded = false))
    val chatNoticeCounts = roomNotifications.asStateFlow()
    private val mutableUnreadChatRooms = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadChatRooms = mutableUnreadChatRooms.asStateFlow()
    val counts = mutableCounts.asStateFlow()
    private val mutablePresenceStatuses = MutableStateFlow<Map<String, RinloPresenceStatus>>(emptyMap())
    val presenceStatuses = mutablePresenceStatuses.asStateFlow()
    private val noticePreviews = MomentsActivityPreviews(scope)
    val activityNoticePreviews = noticePreviews.state
    private var noticePreviewPreferences = RinloNoticePreferences(enabled = emptySet())
    private var session: AndroidMatrixSession? = null
    private var accountNamespace: String? = null
    private var query: Job? = null
    private var queryVersion = 0L
    private var mutation: Job? = null
    private var shareRequestId: String? = null
    private var shareWorker: Job? = null
    private var stopShareRequested = false
    private var shareReceipt: Job? = null
    private var refreshCounts: Job? = null
    private val activityCountsMutex = Mutex()
    private var activityCountsVersion = 0L
    private var activityReaders: CoroutineScope? = null
    private var activityReceipts: MomentsReadReceipts? = null
    private var failedReadBoundary: String? = null
    private val activityReadsInFlight = mutableSetOf<String>()
    private var viewedActivityId: String? = null
    private var livePresence: LivePresence? = null
    private val routeStack = mutableListOf<MomentsRoute>()
    private val mediaPostOrigins = mutableMapOf<String, Set<String>>()
    private val cursors = mutableMapOf<MomentsRoute, String>()
    private val foregroundState = MutableStateFlow(false)
    private val foreground get() = foregroundState.value
    private val postDrafts = MomentsDrafts()
    private var draftJournal: MomentDraftJournal? = null
    private var draftGrants: MomentDraftGrants? = null
    private val blockedDrafts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var damagedDrafts = emptyMap<String, String>()
    private val temporaryDrafts = mutableSetOf<String>()
    // Includes recovered rows, even if their first read failed. Editing restored
    // text must not acquire a new persistent permission for old attachments.
    private val savedDraftMedia =
        java.util.concurrent.ConcurrentHashMap<String, List<io.github.kangqiovo.rinlo.ui.MomentsLocalMedia>>()
    private val commentDrafts = MomentsDrafts()
    private var mediaDraftGeneration = 0L
    private var mediaPicker: MomentsPickerSnapshot? = null
    @Volatile private var publicationJob: Job? = null
    private var publicationRoute: MomentsRoute.Compose? = null
    private var publicationControl: MomentUploadControl? = null
    private var publicationNotice: MomentPublicationNotice? = null
    private var successTimer: Job? = null
    private val videoCovers = MomentVideoCovers()
    private var mediaMutation: Job? = null
    private val chatState = chats
    private val recentFeed = RecentMomentsFeed()
    // Ephemeral thumbnails belong to one visible page and its preview, never a disk cache.
    private var previewParent: MomentsRoute? = null
    private var pageThumbs = momentThumbnails()

    private fun forgetPreview() {
        previewParent = null
        pageThumbs.evictAll()
        pageThumbs = momentThumbnails()
    }

    private suspend fun restoreDrafts(owner: AndroidMatrixSession, userId: String) {
        val grants = draftGrants ?: return
        // Restore before exposing the editor. An unreadable account record must never
        // be overwritten by a newly created empty draft.
        val restored = try {
            withContext(Dispatchers.IO) {
                grants.update()
                val rows = owner.readMomentDrafts(userId)
                val decoded = decodeMomentDrafts(rows) { uri ->
                    try {
                        application.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    } catch (_: SecurityException) { false }
                }
                decoded to rows.filter { (key, body) -> decoded[key] == null && damagedMomentDraft(body) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
        if (session !== owner) return
        damagedDrafts = restored?.second.orEmpty()
        val decoded = restored?.first ?: return
        blockedDrafts.retainAll(decoded.keys)
        decoded.forEach { (key, value) ->
            if (value == null) blockedDrafts.add(key)
            else if (draftJournal == null || blockedDrafts.remove(key)) {
                savedDraftMedia[key] = value.draft.localMedia
                postDrafts.restore(key, value)
            }
        }
        if (draftJournal == null) {
            draftJournal = MomentDraftJournal(scope, onResult = { saved ->
                if (session === owner) mutableState.update { it.copy(draftStorageFailed = !saved) }
            }, stored = { key, record ->
                val previous = savedDraftMedia[key].orEmpty()
                val next = record?.draft?.localMedia.orEmpty()
                if (previous != next) {
                    val selected = next.filter { item -> previous.none { it.id == item.id } && !item.unavailable }
                    val retained = grants.update(key, next.draftUris(), selected.draftUris())
                    if (next.isEmpty()) savedDraftMedia.remove(key) else savedDraftMedia[key] = next
                    withContext(Dispatchers.Main.immediate) {
                        if (session === owner) {
                            if (retained || next.isEmpty()) temporaryDrafts.remove(key) else temporaryDrafts.add(key)
                            if ((state.value.route as? MomentsRoute.Compose)?.postDraftKey == key) {
                                mutableState.update { it.copy(temporaryDraftMedia = key in temporaryDrafts) }
                            }
                        }
                    }
                }
            }) { key, body -> key !in blockedDrafts && owner.writeMomentDraft(userId, key, body) }
        }
    }

    suspend fun attach(owner: AndroidMatrixSession, userId: String, namespace: String) {
        if (session === owner) return
        detach()
        session = owner
        accountNamespace = namespace
        val readers = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
        activityReaders = readers
        val activityApi = MomentsApi(owner)
        activityReceipts = MomentsReadReceipts { target ->
            activityApi.markActivityRead(target) { missing ->
                if (session === owner && activityReaders === readers) {
                    noticePreviews.forget { it.id == missing }
                    mutableState.update { state ->
                        state.copy(activity = state.activity.copy(items = state.activity.items.filterNot { it.id == missing }))
                    }
                }
            }
        }
        draftGrants = MomentDraftGrants(application, namespace, userId)
        restoreDrafts(owner, userId)
        if (session !== owner || activityReaders !== readers) return
        val original = MomentsRoute.Compose()
        val interrupted = postDrafts.snapshot(original.postDraftKey)?.takeIf { it.transaction != null }
        if (interrupted != null) publicationRoute = original
        var previousRooms = chatState.value.rooms
        mutableState.value = MomentsUiState(ownUserId = userId, feedInitialized = false,
            publication = interrupted?.let {
                MomentPublishProgress(MomentPublishStage.FAILED, 1, it.draft.attachmentCount.coerceAtLeast(1), interrupted = true)
            }).withChatDirectory(previousRooms)
        readers.launch {
            chatState.collect { snapshot ->
                if (session !== owner || activityReaders !== readers) return@collect
                // Keep only the latest reference. Replacing a preview must not retain its old text,
                // regroup every contact or rescan badge counts. Membership changes apply immediately.
                val before = previousRooms
                previousRooms = snapshot.rooms
                if (sameMomentsDirectory(before, snapshot.rooms)) return@collect
                mutableState.update { it.withChatDirectory(snapshot.rooms) }
                updateChatCount(snapshot)
                livePresence?.let { updatePresenceTargets(it, snapshot) }
            }
        }
        attachPresence(owner, userId)
        readers.launch {
            collectChatNoticeSnapshots(
                current = { session === owner && activityReaders === readers },
                subscribe = owner::chatNotificationSnapshots,
            ) { snapshot ->
                roomNotifications.value = snapshot
                updateChatCount(chatState.value)
            }
        }
        startPolling(owner)
    }

    fun attachPresence(owner: AndroidMatrixSession, userId: String) {
        if (session !== owner || livePresence != null) return
        val presence = LivePresence(owner, userId, scope, hint = { source, profile ->
            if (foreground && livePresence === source && session === owner) onProfileHint(owner, profile)
        }) { confirmed ->
            // An initial profile lookup may have preceded the sharing acknowledgement.
            if (livePresence === confirmed) confirmed.visible.refresh()
        }
        livePresence = presence
        watchPresence(presence)
        refreshPresenceActivity(presence)
    }

    suspend fun releasePresence(owner: AndroidMatrixSession) {
        val previous = presenceFor(owner) ?: return
        livePresence = null
        mutablePresenceStatuses.value = emptyMap()
        previous.visible.clearObservations()
        previous.scope.cancel()
        previous.publisher.close()
    }

    /** Voluntary account changes must not tear down the only copy of a pending edit.
     * Forced invalidation still detaches immediately and drains the journal. */
    suspend fun flushDraftsBeforeSwitch(): Boolean = withContext(Dispatchers.Main.immediate) {
        val owner = session
        val journal = draftJournal
        fun idle() = !state.value.busy && publicationJob?.isActive != true && state.value.draftExit == null
        idle() && journal?.flush() != false && session === owner && draftJournal === journal && idle()
    }

    suspend fun detach() {
        leaveMediaDraft()
        stopPublication()
        policy = io.github.kangqiovo.rinlo.chat.MemberFeatures("")
        postDrafts.uploads.clear()
        commentDrafts.uploads.clear()
        forgetPreview()
        videoCovers.clear()
        query?.cancel()
        mutation?.cancel()
        query = null
        mutation = null
        queryVersion++
        refreshCounts?.cancel()
        noticePreviews.clear()
        activityReaders?.cancel()
        activityReceipts?.close()
        activityReceipts = null
        failedReadBoundary = null
        livePresence?.visible?.clearObservations()
        livePresence?.scope?.cancel()
        shareReceipt?.cancel()
        shareReceipt = null
        shareRequestId = null
        shareWorker = null
        stopShareRequested = false
        session = null
        accountNamespace = null
        livePresence = null
        activityReaders = null
        activityReadsInFlight.clear()
        viewedActivityId = null
        routeStack.clear()
        recentFeed.clear()
        mediaPostOrigins.clear()
        cursors.clear()
        roomNotifications.value = ChatNoticeSnapshot(emptyMap(), indexLoaded = false)
        val pendingDrafts = draftJournal
        draftJournal = null
        draftGrants = null
        pendingDrafts?.drain()
        blockedDrafts.clear()
        damagedDrafts = emptyMap()
        savedDraftMedia.clear()
        temporaryDrafts.clear()
        postDrafts.clear()
        commentDrafts.clear()
        mutableState.value = MomentsUiState()
        mutableCounts.value = RinloNoticeCounts()
        confirmedActivityCounts.value = null
        mutableUnreadChatRooms.value = emptyMap()
        mutablePresenceStatuses.value = emptyMap()
    }

    private var policy = io.github.kangqiovo.rinlo.chat.MemberFeatures("")

    fun applyFeatures(next: io.github.kangqiovo.rinlo.chat.MemberFeatures) {
        if (next.userId != state.value.ownUserId) return
        val previous = policy
        policy = next
        if (!next.canPublish) {
            stopPublication()
            if (state.value.route is MomentsRoute.Compose || mediaPicker?.launch?.target != MomentsPickerTarget.BANNER)
                leaveMediaDraft()
        }
        if (!next.moments) {
            queryVersion++
            query?.cancel()
            recentFeed.clear()
            forgetPreview()
            videoCovers.clear()
            mutableState.update { it.copy(feed = MomentsPageItems(), feedInitialized = false, profilePosts = MomentsPageItems(),
                unreadCount = 0, activity = MomentsPageItems(), post = null, comment = null, comments = MomentsPageItems()) }
        }
        if (!next.chat || !next.moments) if (shareRequestId != null) mutation?.cancel()
        routeStack.removeAll { !next.permits(it) }
        if (!next.permits(state.value.route)) {
            routeStack.clear()
            setRoute(MomentsRoute.Feed)
        } else if ((!previous.moments && next.moments) ||
            (!next.moments && state.value.route is MomentsRoute.Profile)) load()
    }

    fun setForeground(value: Boolean) {
        if (value == foreground) return
        foregroundState.value = value
        if (value) {
            // Pausing clears the decoder cache and invalidates in-flight covers.
            // Only failed visible tiles observe this signal, including on search.
            if (session != null) mutableState.update { it.copy(mediaRefreshId = it.mediaRefreshId + 1) }
            draftGrants?.let { grants -> scope.launch { grants.update() } }
            (state.value.route as? MomentsRoute.Compose)?.let { editor ->
                postDrafts.expireMedia(editor.postDraftKey, System.currentTimeMillis())?.let { draft ->
                    mutableState.update { it.copy(postDraft = draft) }
                }
            }
        }
        if (!value) {
            val editor = state.value.route as? MomentsRoute.Compose
            if (editor != null && !state.value.busy && !state.value.draftBlocked) {
                draftJournal?.save(editor.postDraftKey, postDrafts.snapshot(editor.postDraftKey), immediate = true)
            }
            recentFeed.clear()
            forgetPreview()
            videoCovers.clear()
        }
        livePresence?.let(::refreshPresenceActivity)
    }

    fun setCallActive(owner: AndroidMatrixSession, active: Boolean) {
        val presence = presenceFor(owner) ?: return
        if (presence.visible.onCall == active) return
        presence.visible.onCall = active
        refreshPresenceActivity(presence)
    }

    private fun refreshPresenceActivity(presence: LivePresence) {
        val visible = presence.visible
        presence.idleTimer?.cancel()
        presence.idleTimer = null
        presence.idle = false
        if (visible.tracksIdle(foreground)) startIdleTimer(presence)
        if (!visible.needsNetwork(foreground)) {
            if (visible.reachable) presence.lastForegroundSeen = System.currentTimeMillis()
            presence.routeObserver?.cancel()
            presence.routeObserver = null
        } else if (presence.routeObserver?.isActive != true) {
            // The session owns the callback across minimization and Activity recreation.
            presence.routeObserver = presence.scope.launch {
                routes.collect { route ->
                    if (isActive && livePresence === presence) setPresenceRoute(presence.session, route)
                }
            }
        }
        updatePresenceTargets(presence, chatState.value)
        updatePublication(presence)
    }

    fun markUserInteraction(owner: AndroidMatrixSession) {
        val presence = presenceFor(owner) ?: return
        if (!presence.visible.tracksIdle(foreground)) return
        presence.lastInteraction = SystemClock.elapsedRealtime()
        if (presence.idle) {
            presence.idle = false
            updatePublication(presence)
            startIdleTimer(presence)
        }
    }

    private fun startIdleTimer(presence: LivePresence) {
        presence.idleTimer?.cancel()
        presence.lastInteraction = SystemClock.elapsedRealtime()
        presence.idleTimer = presence.scope.launch {
            while (isActive) {
                val remaining = remainingUntilIdle(presence.lastInteraction, SystemClock.elapsedRealtime())
                if (remaining == 0L) break
                delay(remaining)
            }
            if (livePresence === presence && presence.visible.tracksIdle(foreground)) {
                presence.idle = true
                updatePublication(presence)
            }
        }
    }

    fun setAssistancePresence(owner: AndroidMatrixSession, manual: Boolean, automated: Boolean) {
        val presence = presenceFor(owner) ?: return
        if (presence.manualAssistance == manual && presence.automatedAssistance == automated) return
        presence.manualAssistance = manual
        presence.automatedAssistance = automated
        updatePublication(presence)
    }

    private fun startPolling(owner: AndroidMatrixSession) {
        refreshCounts?.cancel()
        refreshCounts = scope.launch {
            val api = MomentsApi(owner)
            pollMomentsActivity(foregroundState, current = { session === owner }) {
                refreshActivityCounts(owner, api)
            }
        }
    }

    /** Source is unique to the visible surface and is removed by reporting an empty set. */
    fun setPresenceTargets(owner: AndroidMatrixSession, source: Any, userIds: Set<String>) {
        val presence = presenceFor(owner) ?: return
        if (presence.visible.report(source, userIds, foreground, chatState.value.rooms)) publishPresence(presence)
    }

    fun requestPresenceRefresh(owner: AndroidMatrixSession) {
        presenceFor(owner)?.visible?.refresh()
    }

    private fun setPresenceRoute(owner: AndroidMatrixSession, route: PresenceRoute) {
        val presence = presenceFor(owner) ?: return
        if (!presence.visible.needsNetwork(foreground)) return
        val previous = presence.visible.route
        val restored = route.restoredAfter(previous)
        if (!route.available && presence.visible.reachable) {
            presence.lastForegroundSeen = System.currentTimeMillis()
        }
        if (!presence.visible.updateRoute(route, chatState.value.rooms, foreground)) return
        // Do not display leases from the old route while the new lookup is pending or failing.
        if (restored || !route.available || previous == null) {
            presence.expiry?.cancel()
            presence.expiry = null
        }
        updatePublication(presence, restored)
    }

    private fun presenceFor(owner: AndroidMatrixSession): LivePresence? =
        livePresence?.takeIf { it.session === owner && session === owner }

    private fun updatePresenceTargets(presence: LivePresence, chats: DirectChatUiState) {
        if (livePresence !== presence) return
        if (presence.visible.reconcile(foreground, chats.rooms)) publishPresence(presence)
    }

    private fun watchPresence(presence: LivePresence) {
        presence.scope.launch {
            val api = MomentsApi(presence.session)
            presence.visible.visits.collectLatest { visit ->
                if (visit.userIds.isEmpty()) return@collectLatest
                delay(PresenceViewportDebounceMs)
                var retryMs = PresenceFirstRetryMs
                while (isActive && livePresence === presence && presence.visible.visits.value === visit) {
                    val success = refreshVisiblePresence(presence, visit, api)
                    val interval = if (success) presence.visible.nextLookupDelay(visit) else retryMs
                    retryMs = if (success) PresenceFirstRetryMs else (retryMs * 2).coerceAtMost(PresenceMaxBackoffMs)
                    delay(interval)
                }
            }
        }
    }

    private suspend fun refreshVisiblePresence(presence: LivePresence, visit: PresenceVisit, api: MomentsApi): Boolean {
        var success = true
        for (batch in presence.visible.due(visit).chunked(PresenceLookupBatchSize)) {
            currentCoroutineContext().ensureActive()
            if (livePresence !== presence || visit !== presence.visible.visits.value) return false
            val began = SystemClock.elapsedRealtime()
            val observation = presenceRequest<Result<Map<String, TimedPresence>>> {
                withContext(Dispatchers.Default) {
                    // Parsing the JSON and validating device leases is not UI work.
                    try {
                        val response = api.lookupPresence(batch.toSet())
                        val reference = response.serverNow ?: System.currentTimeMillis() + PresenceClockGuardMs
                        val accepted = buildMap {
                            for ((userId, value) in response.statuses) {
                                put(userId, value.timedPresence(began, reference) ?: continue)
                            }
                        }
                        Result.success(accepted)
                    } catch (failure: MomentsRequestFailure) {
                        if (failure.status != 401 && failure.issue != MomentsIssue.ACCESS) throw failure
                        Result.failure(failure)
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            if (livePresence !== presence || visit !== presence.visible.visits.value) return false
            if (observation == null) {
                // A transport error cannot extend an existing lease or prove that a contact went offline.
                success = false
            } else {
                val accepted = observation.getOrNull() ?: run {
                    // The endpoint denied the entire request. Don't reuse even offscreen
                    // entries or keep querying other batches under this authorization.
                    presence.visible.clearObservations()
                    publishPresence(presence)
                    return true
                }
                presence.visible.accept(visit, batch, accepted)
            }
            publishPresence(presence)
        }
        return success
    }

    private fun publishPresence(presence: LivePresence) {
        if (livePresence !== presence) return
        val now = SystemClock.elapsedRealtime()
        publishLocalPresence(presence)
        presence.expiry?.cancel()
        presence.expiry = presence.visible.nextExpiry(now)?.let { next ->
            presence.scope.launch {
                delay(next - now)
                presence.expiry = null
                publishPresence(presence)
            }
        }
    }

    private fun assistanceActive(presence: LivePresence): Boolean =
        presence.automatedAssistance || foreground && presence.visible.reachable && presence.manualAssistance

    private fun publishLocalPresence(presence: LivePresence) {
        if (livePresence !== presence) return
        val now = SystemClock.elapsedRealtime()
        val foregroundStatus = foregroundPresence(presence)
        val own = foregroundStatus.localStatus(presence.lastForegroundSeen, assistanceActive(presence))
        mutablePresenceStatuses.value = buildMap {
            presence.visible.copyVisibleTo(this, now)
            // Until the new observer reports, show neither the previous badge nor a false offline flash.
            if (!foreground || presence.visible.route != null) {
                val remote = get(presence.userId)
                val clients = if (!own.online) emptyList() else remote?.clients.orEmpty().ifEmpty {
                    listOf(PresenceClient(PresencePlatform.ANDROID, localClientChannel,
                        networkType = foregroundStatus.network?.type, carrierName = foregroundStatus.network?.carrier,
                        version = localClientVersion))
                }
                // The account can also be online on another device using a VPN. Use the
                // unexpired server observation for display only, never echo it into this device's lease.
                put(presence.userId, own.withAccountVpn(remote).copy(clients = clients))
            }
        }
    }

    private fun foregroundPresence(presence: LivePresence): ForegroundPresence =
        presence.visible.foregroundStatus(foreground, presence.idle)

    private fun updatePublication(presence: LivePresence, networkRestored: Boolean = false) {
        if (livePresence !== presence) return
        presence.publisher.update(
            foregroundPresence(presence),
            assistanceActive(presence), networkRestored,
        )
        publishLocalPresence(presence)
    }

    private fun updateChatCount(snapshot: DirectChatUiState) {
        val joined = snapshot.rooms.filter { it.membership == DirectMembership.JOINED && !it.isSelf }
            .mapTo(mutableSetOf()) { it.id }
        val countsByRoom = roomNotifications.value.counts.filter { (id, count) -> count > 0 && id in joined }
        mutableUnreadChatRooms.value = countsByRoom
        val total = chatBadgeTotal(snapshot.rooms, countsByRoom)
        mutableCounts.update { it.copy(chat = total) }
    }

    suspend fun refreshActivityForWake(owner: AndroidMatrixSession, authority: WakeAuthorization): Boolean =
        refreshActivityCounts(owner, MomentsApi(owner), authority)

    private suspend fun refreshActivityCounts(
        owner: AndroidMatrixSession,
        api: MomentsApi,
        authority: WakeAuthorization? = null,
    ): Boolean {
        val receipts = activityReceipts ?: return false
        return try {
            activityCountsMutex.withLock {
                if (session !== owner || activityReceipts !== receipts || authority?.runIfCurrent {} == false) return@withLock false
                val counts = api.counts()
                if (session !== owner || activityReceipts !== receipts) return@withLock false
                if (authority != null) authority.runIfCurrent { applyActivityCounts(owner, counts) }
                else {
                    val retry = receipts.retryAfterPoll(counts)
                    if (session !== owner || activityReceipts !== receipts) return@withLock false
                    val target = retry?.first
                    applyActivityCounts(owner, retry?.second ?: counts,
                        readId = target?.takeUnless { it.through }?.id, readThrough = target?.takeIf { it.through }?.id)
                    true
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep badge counts while offline, but do not retain details without current authority.
            val clearPreviews = {
                if (session === owner && activityReceipts === receipts) noticePreviews.clear()
            }
            if (authority == null) clearPreviews() else authority.runIfCurrent(clearPreviews)
            false
        }
    }

    private fun applyActivityCounts(
        owner: AndroidMatrixSession, counts: RinloNoticeCounts, readId: String? = null, readThrough: String? = null,
    ) {
        if (session !== owner) return
        activityCountsVersion++
        val through = readThrough?.toLongOrNull()
        val recovered = failedReadBoundary?.let { counts.hasReadActivity(it, null, through) } == true
        if (recovered) failedReadBoundary = null
        fun justRead(item: MomentsActivity) = counts.hasReadActivity(item, readId, through)
        if (readId != null || through != null || counts.oldestUnreadActivityId != null) {
            noticePreviews.forget(::justRead)
        }
        mutableCounts.update { counts.copy(chat = it.chat, contacts = it.contacts) }
        confirmedActivityCounts.value = counts
        mutableState.update { state ->
            val activity = if (state.activity.items.any { !it.read && justRead(it) }) {
                state.activity.copy(items = state.activity.items.map { if (!it.read && justRead(it)) it.copy(read = true) else it })
            } else state.activity
            val issue = state.issue.takeUnless { recovered && state.route == MomentsRoute.Activity && it == MomentsIssue.UNAVAILABLE }
            state.copy(unreadCount = counts.activity, activity = activity, issue = issue)
        }
        refreshNoticePreviews(owner, counts)
    }

    fun setNoticePreviewPreferences(preferences: RinloNoticePreferences) {
        if (preferences == noticePreviewPreferences) return
        noticePreviewPreferences = preferences
        session?.let { refreshNoticePreviews(it, mutableCounts.value) }
    }

    /** A notification carries only an opaque reference. Recheck the feed before opening any detail. */
    suspend fun resolveActivityNotice(
        owner: AndroidMatrixSession, namespace: String, target: NoticeDestination,
    ): MomentsActivity? {
        if (session !== owner || target.scope != namespace || !noticePreviewPreferences.systemAllowed) return null
        val api = MomentsApi(owner)
        var cursor: String? = null
        try {
            repeat(NoticeDetailPageLimit) {
                val (page, counts) = api.activity(cursor)
                if (session !== owner) return null
                target.activityFor(namespace, page.values, counts, noticePreviewPreferences)?.let { return it }
                cursor = page.cursor ?: return null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        return null
    }

    private fun refreshNoticePreviews(owner: AndroidMatrixSession, counts: RinloNoticeCounts) {
        val wanted = noticePreviewPreferences.wantedActivityPreviews(counts)
        noticePreviews.refresh(wanted) {
            activityCountsMutex.withLock {
                if (session !== owner) emptyMap() else loadNoticePreviews(wanted, MomentsApi(owner)::activity)
            }
        }
    }

    private fun markViewedActivity(owner: AndroidMatrixSession, route: MomentsRoute) {
        if (session !== owner || state.value.route != route) return
        val id = viewedActivityId ?: return
        val readers = activityReaders ?: return
        val receipts = activityReceipts ?: return
        if (!activityReadsInFlight.add(id)) return
        readers.launch {
            try {
                activityCountsMutex.withLock {
                    if (session !== owner || activityReaders !== readers) return@withLock
                    val counts = receipts.write(MomentsReadTarget(id, through = false))
                    if (session !== owner || activityReaders !== readers) return@withLock
                    applyActivityCounts(owner, counts, readId = id)
                    if (viewedActivityId == id) viewedActivityId = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Only a server acknowledgement changes the badge. Transient failures stay queued.
            } finally {
                if (activityReaders === readers) activityReadsInFlight.remove(id)
            }
        }
    }

    fun action(
        action: MomentsAction,
        pickImages: (MomentsPickerTarget, Int) -> Unit,
        moderatePost: (suspend (String) -> Unit)? = null,
    ) {
        val owner = session ?: return
        when (action) {
            is MomentsAction.Open -> open(action.route, action.activityId, action.fromNotification)
            MomentsAction.Back -> requestBack()
            is MomentsAction.Refresh -> if (state.value.route == action.route && state.value.ownUserId == action.ownUserId) {
                if (action.tabVisit) {
                    if (action.route == MomentsRoute.Feed && query?.isActive != true && !state.value.busy) {
                        load(PageLoad.ENTRY)
                    }
                } else {
                    requestPresenceRefresh(owner)
                    load(PageLoad.PULL_TO_REFRESH)
                }
            }
            is MomentsAction.RetryAudience -> if (state.value.route == action.route && state.value.ownUserId == action.ownUserId &&
                query?.isActive != true && !state.value.busy
            ) {
                load()
            }
            is MomentsAction.Search -> {
                val current = state.value
                if (current.ownUserId != action.viewer || current.route != action.from || !policy.moments) return
                val next = action.from.copy(query = action.query.trim())
                if (next != current.route) setRoute(next)
                else if (current.issue != null && query?.isActive != true) load()
            }
            MomentsAction.LoadMore -> load(PageLoad.APPEND)
            is MomentsAction.ChangeText -> if (action.validFor(state.value)) {
                editDraft(action.target) { it.copy(text = action.text) }
            }
            is MomentsAction.PickImages -> if (!state.value.busy) {
                if (action.target == MomentsPickerTarget.BANNER && !returnToCoverOwner()) return
                pickImages(action.target, action.limit)
            }
            is MomentsAction.SwipePhoto -> {
                val previous = state.value.route as? MomentsRoute.Photo ?: return
                val target = previous.gallery.singleOrNull { it.id == action.toId } ?: return
                if (previous.imageId != action.fromId || target.id == previous.imageId) return
                mediaPostOrigins[previous.imageId]?.let { mediaPostOrigins[target.id] = it }
                mutableState.update { it.copy(route = previous.copy(imageId = target.id, media = target)) }
            }
            is MomentsAction.ReorderMedia -> editDraft(action.target) { it.reordered(action.ids) }
            is MomentsAction.EditMedia -> editDraft(action.target) { it.edited(action.id, action.crop) }
            MomentsAction.CancelPublication -> requestPublicationExit()
            is MomentsAction.ReviewDraft -> {
                val current = state.value
                if (current.route !== action.route || current.ownUserId != action.owner || current.busy) return
                if (current.draftBlocked) {
                    mutableState.update { it.copy(busy = true) }
                    scope.launch {
                        restoreDrafts(owner, current.ownUserId)
                        if (session !== owner) return@launch
                        mutableState.update { it.copy(busy = false) }
                        if (state.value.route === action.route) setRoute(action.route)
                    }
                } else if (current.interruptedDraft) {
                    if (action.manual && current.manualReview) {
                        mutableState.update { it.copy(interruptedDraft = false, manualReview = false) }
                    } else if (!action.manual) reviewDraft(owner, current, action.route)
                }
            }
            is MomentsAction.ResolveDraftExit -> resolveDraftExit(action.request, action.decision)
            is MomentsAction.ResumeRepost -> manageSavedRepost(owner, action.entry, discard = false)
            is MomentsAction.DiscardRepost -> manageSavedRepost(owner, action.entry, discard = true)
            is MomentsAction.DiscardDamagedDraft -> discardDamagedDraft(owner, action.entry)
            MomentsAction.ReopenPublication -> {
                val destination = publicationRoute ?: return
                if (state.value.busy || state.value.publication?.stage != MomentPublishStage.FAILED) return
                val issue = state.value.publication?.issue
                publicationRoute = null
                mutableState.update { it.copy(publication = null) }
                open(destination, null, false)
                mutableState.update { it.copy(issue = issue) }
            }
            is MomentsAction.RemoveImage -> editDraft(action.target) { draft ->
                val updated = draft.copy(localMedia = draft.localMedia.filterNot { it.id == action.imageId })
                if (updated.media.isEmpty()) updated.copy(imageIds = updated.imageIds - action.imageId)
                else updated.withAttachments(updated.attachments.filterNot { it.id == action.imageId })
            }
            is MomentsAction.SetVisibility -> editDraft(MomentsPickerTarget.POST) { it.copy(visibility = action.visibility) }
            is MomentsAction.SetLocation -> if (state.value.route is MomentsRoute.Compose) {
                editDraft(MomentsPickerTarget.POST) { it.copy(location = action.location) }
            }
            is MomentsAction.ToggleAudience -> if (state.value.contacts.any { it.userId == action.userId }) {
                editDraft(MomentsPickerTarget.POST) { draft ->
                    val users = draft.selectedUsers
                    draft.copy(selectedUsers = if (action.userId in users) users - action.userId else users + action.userId)
                }
            }
            is MomentsAction.ChangeAudience -> {
                val current = state.value
                if (action.viewerId.isBlank() || action.viewerId != current.ownUserId || current.busy || action.route != current.route ||
                    current.postDraft.visibility != MomentsVisibility.SELECTED) return
                val eligible = current.contacts.asSequence().map { it.userId }.filter {
                    it.isNotBlank() && it != current.ownUserId && it in action.userIds
                }.toSet()
                editDraft(MomentsPickerTarget.POST) { draft ->
                    draft.copy(selectedUsers = if (action.add) draft.selectedUsers + eligible else draft.selectedUsers - eligible)
                }
            }
            is MomentsAction.RemoveUnavailable -> {
                val removable = state.value.removableAudience(action)
                if (removable.isNotEmpty()) editDraft(MomentsPickerTarget.POST) {
                    it.copy(selectedUsers = it.selectedUsers - removable)
                }
            }
            MomentsAction.Publish -> publish()
            is MomentsAction.SaveAudience -> {
                val current = state.value
                val route = current.route as? MomentsRoute.Audience ?: return
                val draft = current.postDraft
                if (!action.matches(current)) return
                mutate { api ->
                    api.visibility(route.postId, draft)
                    if (session === owner && state.value.route === route) back()
                }
            }
            is MomentsAction.DeletePost -> if (state.value.canDeletePost(action)) {
                mutate { api ->
                    api.deletePost(action.postId)
                    postRemoved(owner, action.postId)
                }
            }
            is MomentsAction.ModerateDeletePost -> if (moderatePost != null && state.value.canModeratePost(action)) {
                mutate {
                    moderatePost(action.postId)
                    postRemoved(owner, action.postId)
                }
            }
            is MomentsAction.Reply -> changeReplyDraft(action.reference)
            MomentsAction.CancelReply -> changeReplyDraft(null)
            MomentsAction.PublishComment -> publishComment()
            is MomentsAction.SetLike -> mutate { api ->
                api.like(action.postId, action.liked)
                if (session === owner) load()
            }
            is MomentsAction.RequestPostContact -> requestPostContact(owner, action)
            is MomentsAction.EditBanner -> editBanner(owner, action)
            is MomentsAction.RemoveBanner -> {
                val current = state.value
                if (current.busy || current.ownUserId != action.viewerId ||
                    current.profile?.bannerImageId != action.imageId || !returnToCoverOwner()) return
                mutate { api ->
                    api.setBanner(null)
                    if (session === owner) load()
                }
            }
            is MomentsAction.EditProfile -> if (!state.value.busy && ownPublicProfile() != null) {
                mutableState.update { it.copy(profileDraft = action.draft, issue = null) }
            }
            MomentsAction.SaveProfile -> saveProfile(owner)
            is MomentsAction.ShareToContacts -> share(owner, action)
            is MomentsAction.StopShare -> if (action.requestId == shareRequestId) {
                stopShareRequested = true
                shareWorker?.cancel()
            }
        }
    }

    fun postRemoved(owner: AndroidMatrixSession, postId: String) {
        if (session !== owner) return
        recentFeed.clear()
        val current = state.value
        forgetPreview()
        videoCovers.clear()
        val removed = current.deletedPostIds(postId)
        // Never discard a local draft just because an intermediate repost was not on this page.
        val hidden = current.unverifiedReposts(removed)
        fun unavailable(route: MomentsRoute): Boolean =
            route.postIdOrNull()?.let(removed::contains) == true ||
                (route as? MomentsRoute.Compose)?.repost?.id?.let(removed::contains) == true ||
                route.mediaIdOrNull()?.let { mediaPostOrigins[it]?.any(removed::contains) } == true

        if (publicationRoute?.repost?.id in removed) {
            stopPublication()
        }
        // The draft contains only the writer's own edits. A deleted source no longer
        // authorizes a preview, but it must not silently erase those edits or a pending receipt.
        for (id in removed) commentDrafts.discard(id)
        refreshSavedReposts()
        query?.cancel()
        queryVersion++
        routeStack.removeAll(::unavailable)
        cursors.keys.removeAll(::unavailable)
        mutableState.update { it.withoutDeletedPosts(hidden).copy(navigationDepth = routeStack.size) }
        noticePreviews.forget { it.postId in hidden }
        if (unavailable(current.route)) back() else load()
        startPolling(owner)
    }

    private fun requestPostContact(owner: AndroidMatrixSession, request: MomentsAction.RequestPostContact) {
        val shown = state.value
        val post = shown.requestablePost(request) ?: return
        if (!shown.canRequestPostContact(post)) return
        mutate { api ->
            val verified = try {
                api.post(request.postId)
            } catch (failure: MomentsRequestFailure) {
                if (failure.issue == MomentsIssue.ACCESS && session === owner) {
                    mutableState.update { it.updateContactPost(request.postId, verified = null) }
                }
                throw failure
            }
            val current = state.value
            if (session !== owner || current.route != shown.route || current.ownUserId != request.viewerId) return@mutate
            if (verified.id != request.postId || verified.author.userId != request.authorId) {
                mutableState.update { it.updateContactPost(request.postId, verified = null) }
                throw MomentsRequestFailure(MomentsIssue.ACCESS)
            }
            if (verified.visibility != MomentsVisibility.ALL) {
                mutableState.update { it.updateContactPost(request.postId, verified) }
                throw MomentsRequestFailure(MomentsIssue.CONTACT_POST_UNAVAILABLE)
            }
            if (current.requestablePost(request) == null || !current.canRequestPostContact(verified) ||
                chatState.value.directPeers().any { it.peerId == request.authorId }
            ) return@mutate
            try {
                owner.addContact(verified.author.userId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw MomentsRequestFailure(MomentsIssue.CONTACT_REQUEST)
            }
            // The SDK has acknowledged the request. Use the synced room as soon as it is available.
            if (session === owner && chatState.value.directPeers().none { it.peerId == request.authorId }) {
                mutableState.update { it.copy(sentContactRequests = it.sentContactRequests + request.authorId) }
            }
        }
    }

    private fun editBanner(owner: AndroidMatrixSession, action: MomentsAction.EditBanner) {
        val preview = state.value.route as? MomentsRoute.Photo ?: return
        val parent = routeStack.lastOrNull() as? MomentsRoute.Profile ?: return
        fun stillEditing(): Boolean {
            val shown = state.value
            return session === owner && shown.route === preview && routeStack.lastOrNull() === parent &&
                parent.userId == action.viewerId && shown.ownUserId == parent.userId &&
                shown.profile?.let { it.user.userId == parent.userId && it.bannerImageId == action.imageId } == true
        }
        if (state.value.busy || state.value.inspectingMedia || !stillEditing() ||
            preview.imageId != action.imageId || preview.gallery.isNotEmpty()) return
        mutate { api ->
            val edited = uploadEditedBanner(api, action.imageId, action.crop)
            if (!stillEditing()) return@mutate
            // Another signed-in device may have changed the cover while the editor was open.
            val profile = api.profile(parent.userId)
            if (!stillEditing()) return@mutate
            if (profile.user.userId != parent.userId || profile.bannerImageId != action.imageId) {
                back()
                load()
                throw MomentsRequestFailure(MomentsIssue.BANNER_CHANGED)
            }
            api.setBanner(edited.id)
            if (!stillEditing()) return@mutate
            back()
            mutableState.update { it.copy(profile = profile.copy(bannerImageId = edited.id, bannerMedia = edited)) }
        }
    }

    // Media picks and their encrypted draft ownership are bound to the profile route.
    // Validate the preview and its parent before popping, including after a share round trip.
    private fun returnToCoverOwner(): Boolean {
        val current = state.value
        if (current.route is MomentsRoute.Photo) {
            val photo = current.route as MomentsRoute.Photo
            val parent = routeStack.lastOrNull() as? MomentsRoute.Profile ?: return false
            if (current.ownUserId != parent.userId || photo.gallery.isNotEmpty() ||
                current.profile?.bannerImageId != photo.imageId || current.profile?.user?.userId != parent.userId) return false
            back()
        }
        return ownPublicProfile() != null
    }

    private fun ownPublicProfile(): MomentsProfile? {
        val current = state.value
        val route = current.route as? MomentsRoute.Profile ?: return null
        return current.profile?.takeIf { it.user.userId == route.userId && route.userId == current.ownUserId }
    }

    private fun saveProfile(owner: AndroidMatrixSession) {
        val userId = ownPublicProfile()?.user?.userId ?: return
        val draft = state.value.profileDraft ?: return
        mutate { api ->
            val profile = api.saveProfile(draft)
            if (session !== owner || ownPublicProfile()?.user?.userId != userId) return@mutate
            if (profile.user.userId != userId) throw MomentsRequestFailure(MomentsIssue.ACCESS)
            query?.cancel()
            mutableState.update { it.copy(profile = profile, profileDraft = null,
                profilePosts = it.profilePosts.copy(loading = false), refreshing = false) }
        }
    }

    private fun open(route: MomentsRoute, activityId: String?, fromNotification: Boolean) {
        val current = state.value
        val previous = current.route
        if (route is MomentsRoute.Search && (previous != MomentsRoute.Profile(route.userId) ||
                current.profile?.user?.userId != route.userId || !policy.moments || route.query.isNotEmpty())) return
        if (route is MomentsRoute.Compose) {
            // A pending discard must finish before this editor can read the draft again.
            if (current.busy) return
            if (publicationJob?.isActive == true) {
                if (previous != MomentsRoute.Activity) open(MomentsRoute.Activity, null, false)
                return
            }
            if (publicationRoute?.postDraftKey == route.postDraftKey) {
                publicationRoute = null
                mutableState.update { it.copy(publication = null) }
            }
        }
        if (fromNotification) {
            if (previous != route) routeStack.add(previous)
            if (activityId != null && (route is MomentsRoute.Post || route is MomentsRoute.Comment)) {
                setRoute(route, activityId, fromNotification = true)
            } else {
                mutableState.update { it.copy(activity = MomentsPageItems()) }
                setRoute(MomentsRoute.Activity)
            }
            return
        }
        if (route == previous) {
            // Re-opening a shared post must not reuse an earlier authorization.
            if (route is MomentsRoute.Post) setRoute(route)
            if (route == MomentsRoute.Feed && !state.value.feed.loading && state.value.feed.items.isEmpty()) load()
            if (route == MomentsRoute.Activity && query?.isActive != true) load(PageLoad.ENTRY)
            return
        }
        if (route == MomentsRoute.Feed) routeStack.clear() else routeStack.add(previous)
        if (route is MomentsRoute.Photo) {
            current.mediaPostOrigin(route.imageId)?.let { mediaPostOrigins[route.imageId] = it }
        }
        val viewed = activityId?.takeIf { id ->
            previous == MomentsRoute.Activity && state.value.activity.items.any {
                it.id == id && !it.read && it.destination == route
            }
        }
        setRoute(route, viewed)
    }

    private fun back() = setRoute(routeStack.removeLastOrNull() ?: MomentsRoute.Feed)

    private fun setRoute(route: MomentsRoute, viewedActivityId: String? = null, fromNotification: Boolean = false) {
        leaveMediaDraft()
        query?.cancel()
        // Even a quick round trip to the same feed must not resume the abandoned batch.
        if (shareRequestId != null) {
            shareRequestId = null
            mutation?.cancel()
        }
        shareReceipt?.cancel()
        val retainedMedia = (routeStack.asSequence() + sequenceOf(route)).mapNotNull { it.mediaIdOrNull() }.toSet()
        mediaPostOrigins.keys.retainAll(retainedMedia)
        val before = state.value
        val previous = before.route
        val parent = previewParent
        val enterPreview = route is MomentsRoute.Photo && previous !is MomentsRoute.Share &&
            before.visibleAttachment(route.imageId) != null && !before.busy
        val insidePreview = parent != null && (
            previous is MomentsRoute.Photo && route is MomentsRoute.Share && previous.imageId == route.imageId ||
            previous is MomentsRoute.Share && route is MomentsRoute.Photo && previous.imageId == route.imageId)
        val closing = previous is MomentsRoute.Photo && route == parent &&
            before.copy(route = route).visibleAttachment(previous.imageId) != null
        if (!fromNotification && before.issue != MomentsIssue.ACCESS && policy.permits(route) &&
            (enterPreview || insidePreview || closing)) {
            // Preserve pagination, comment draft and a search cursor across the overlay. A real
            // re-entry, logout, permission change or background trip invalidates the shortcut.
            queryVersion++
            if (enterPreview) previewParent = previous
            if (closing) previewParent = null
            mutableState.update {
                it.loading(previous, false).copy(route = route, navigationDepth = routeStack.size,
                    issue = null, sharedPostId = null, shareResult = null, refreshing = false)
            }
            return
        }
        forgetPreview()
        // Do not retain a search phrase after leaving its in-memory navigation entry.
        cursors.keys.removeAll { it is MomentsRoute.Search }
        this.viewedActivityId = viewedActivityId
        if (route is MomentsRoute.Compose) postDrafts.expireMedia(route.postDraftKey, System.currentTimeMillis())
        val saved = if (route == MomentsRoute.Activity) postDrafts.savedReposts(publicationRoute?.postDraftKey)
            else emptyList()
        mutableState.update {
            it.copy(
                savedReposts = saved,
                route = route, issue = null, sharedPostId = null, shareResult = null,
                draftExit = it.draftExit?.takeIf { prompt -> prompt.uploading || route === it.route },
                refreshing = false, navigationDepth = routeStack.size,
                postDraft = postDrafts.get((route as? MomentsRoute.Compose)?.postDraftKey),
                interruptedDraft = route is MomentsRoute.Compose && postDrafts.snapshot(route.postDraftKey)?.transaction != null,
                manualReview = false,
                draftBlocked = route is MomentsRoute.Compose && (draftJournal == null || route.postDraftKey in blockedDrafts),
                damagedDraft = if (route is MomentsRoute.Compose && route.postDraftKey in damagedDrafts) DamagedDraft() else null,
                temporaryDraftMedia = route is MomentsRoute.Compose && route.postDraftKey in temporaryDrafts,
                commentDraft = commentDrafts.get(route.postIdOrNull()),
                profile = it.profile?.takeIf { profile ->
                    profile.user.userId == (route as? MomentsRoute.Profile)?.userId ||
                        (profile.user.userId == it.ownUserId && profile.bannerImageId != null &&
                            (route is MomentsRoute.Photo || route is MomentsRoute.Share) &&
                            profile.bannerImageId == route.mediaIdOrNull())
                },
                profileDraft = null,
                profilePosts = MomentsPageItems(),
                // Audience controls must not submit a cached draft before its current policy arrives.
                post = it.post.takeIf { item ->
                    !fromNotification && route !is MomentsRoute.Audience && route !is MomentsRoute.Post &&
                        item?.id == route.postIdOrNull()
                },
                comments = MomentsPageItems(), comment = null,
            )
        }
        load(if (fromNotification) PageLoad.NOTICE else PageLoad.ENTRY)
    }

    /** Preload only the first, reusable public page. Never mark activity as read,
     * fetch media, or replace a newer foreground query with a speculative result. */
    suspend fun prepareHomeFeed(owner: AndroidMatrixSession) {
        if (!policy.moments) return
        fun eligible() = foreground && session === owner && query?.isActive != true &&
            state.value.let { it.route == MomentsRoute.Feed && it.feed.items.isEmpty() &&
                !it.busy && it.issue == null && !recentFeed.freshFor(it.ownUserId) }
        if (!eligible()) return
        val version = queryVersion
        val result = try {
            MomentsApi(owner).feed()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Visiting the tab will perform a normal request with normal error handling.
            return
        }
        currentCoroutineContext().ensureActive()
        if (version != queryVersion || !eligible() || !result.values.reusablePublicPage()) return
        applyPage(owner, MomentsRoute.Feed, result) { copy(feed = feed.merge(result, false, MomentsPost::id), feedInitialized = true) }
        recentFeed.accept(state.value.ownUserId, state.value.feed.items, append = false)
    }

    /** Join an existing entry/refresh without cancelling it if the gesture is abandoned. */
    suspend fun loadFeedEnd(owner: AndroidMatrixSession): Int? {
        fun current() = foreground && session === owner && policy.moments && state.value.route == MomentsRoute.Feed
        if (!current()) return null
        val initial = queryVersion
        val pending = query?.takeIf { it.isActive }
        pending?.join()
        if (!current() || queryVersion != initial || state.value.busy || (pending != null && state.value.issue != null)) return null
        if (state.value.feed.hasMore) {
            load(PageLoad.FEED_END)
            val job = query ?: return null
            val version = queryVersion
            try {
                job.join()
            } finally {
                if (job.isActive) job.cancel()
            }
            if (job.isCancelled || version != queryVersion || !current()) return null
        }
        val finalState = state.value
        return finalState.feed.items.size.takeIf { finalState.issue == null && !finalState.feed.loading && !finalState.feed.hasMore }
    }

    private enum class PageLoad { ENTRY, NOTICE, STANDARD, APPEND, FEED_END, PULL_TO_REFRESH }

    private fun load(request: PageLoad = PageLoad.STANDARD) {
        if (!policy.permits(state.value.route)) return
        val owner = session ?: return
        val current = state.value
        val route = current.route
        if (route is MomentsRoute.Compose || route is MomentsRoute.Photo || route is MomentsRoute.Share) return
        if (route is MomentsRoute.Search && route.query.isBlank()) return
        val append = request == PageLoad.APPEND || request == PageLoad.FEED_END
        val refreshing = request == PageLoad.PULL_TO_REFRESH
        val feedVisit = request == PageLoad.ENTRY && route == MomentsRoute.Feed
        if (feedVisit && current.issue == null && !current.busy && !current.feed.loading &&
            recentFeed.freshFor(current.ownUserId)
        ) return
        // An existing timeline stays in place while its head is being revalidated.
        val silent = feedVisit && current.feed.items.isNotEmpty()
        if ((append || refreshing) && query?.isActive == true) return
        if (refreshing && (!route.supportsPullToRefresh() || current.busy || current.profileDraft != null)) return
        val cursor = if (append) cursors[route] ?: return else null
        val version = ++queryVersion
        failedReadBoundary = null
        query?.cancel()
        if (!append) forgetPreview()
        if (route == MomentsRoute.Feed && !append) recentFeed.clear()
        mutableState.update { it.loading(route, loading = !silent).copy(issue = null, refreshing = refreshing) }
        val api = MomentsApi(owner)
        val readOnEntry = if (route == MomentsRoute.Activity && (request == PageLoad.ENTRY || refreshing)) {
            val readers = checkNotNull(activityReaders)
            val receipts = checkNotNull(activityReceipts)
            val countsVersion = activityCountsVersion
            readers.readMomentsActivityOnEntry(
                countsLock = activityCountsMutex,
                currentAccount = { session === owner && activityReaders === readers },
                fetch = api::openingActivity,
                showPage = { result ->
                    if (queryVersion == version) {
                        applyPage(owner, route, result) { copy(activity = activity.merge(result, false, MomentsActivity::id)) }
                    }
                },
                markThrough = { id ->
                    try {
                        receipts.write(MomentsReadTarget(id, through = true))
                    } catch (failure: Exception) {
                        if (activityReceipts === receipts && queryVersion == version && failure.isTransientReadFailure()) {
                            failedReadBoundary = id
                        }
                        throw failure
                    }
                },
                receive = { counts, through ->
                    // A poll may have advanced the badge while this page was loading.
                    if (through != null || activityCountsVersion == countsVersion) {
                        applyActivityCounts(owner, counts, readThrough = through)
                    }
                },
            )
        } else null
        query = scope.launch {
            suspend fun readPost(id: String): MomentsPost = try {
                api.post(id)
            } catch (failure: MomentsRequestFailure) {
                // A missing comment, connectivity failure or stale response must not evict a visible post.
                ensureActive()
                if ((failure.status == 403 || failure.status == 404) && session === owner &&
                    state.value.route == route && queryVersion == version
                ) {
                    recentFeed.clear()
                    forgetPreview()
                    videoCovers.clear()
                    val hidden = state.value.unverifiedReposts(setOf(id))
                    mutableState.update { it.withoutDeletedPosts(hidden) }
                    noticePreviews.forget { it.postId in hidden }
                }
                throw failure
            }
            try {
                when (route) {
                    MomentsRoute.Feed -> {
                        val tail = if (request == PageLoad.FEED_END) withContext(Dispatchers.Default) {
                            readFeedTail(checkNotNull(cursor)) { api.feed(cursor = it) }
                        } else null
                        val result = tail?.page ?: api.feed(cursor = cursor)
                        // Earlier responses in a long batch may already be older than the
                        // cover lease. Let visible tiles revalidate instead of renewing it.
                        applyPage(owner, route, result, renewCovers = tail == null) {
                            copy(feed = feed.merge(result, append, MomentsPost::id), feedInitialized = true)
                        }
                        tail?.failure?.let {
                            recentFeed.clear()
                            throw it
                        }
                        if (foreground && session === owner && queryVersion == version && state.value.route == route) {
                            recentFeed.accept(state.value.ownUserId, state.value.feed.items, append)
                        }
                    }
                    is MomentsRoute.Search -> {
                        val result = api.search(route, cursor)
                        applyPage(owner, route, result) {
                            copy(profilePosts = profilePosts.merge(result, append, MomentsPost::id))
                        }
                    }
                    is MomentsRoute.Profile -> {
                        val profile = if (append) null else api.profile(route.userId)
                        val result = if (policy.moments) api.feed(route.userId, cursor, current.ownUserId)
                            else MomentsResults<MomentsPost>(emptyList(), null)
                        val restricted = result.values.filter { it.deletionOnly }.mapTo(mutableSetOf()) { it.id }
                        if (restricted.isNotEmpty() && session === owner && queryVersion == version) recentFeed.clear()
                        applyPage(owner, route, result) {
                            val refreshed = if (restricted.isEmpty()) this else withoutDeletedPosts(unverifiedReposts(restricted))
                            refreshed.copy(profile = profile ?: this.profile,
                                profilePosts = refreshed.profilePosts.merge(result, append, MomentsPost::id))
                        }
                    }
                    is MomentsRoute.Post, is MomentsRoute.Comment -> {
                        val postId = checkNotNull(route.postIdOrNull())
                        val post = if (append) null else readPost(postId)
                        val comment = if (!append && route is MomentsRoute.Comment) api.comment(postId, route.commentId) else null
                        if (request == PageLoad.NOTICE && (post?.id != postId ||
                                route is MomentsRoute.Comment && comment?.id != route.commentId)
                        ) throw MomentsRequestFailure(MomentsIssue.ACCESS)
                        val result = api.comments(postId, cursor, (route as? MomentsRoute.Comment)?.commentId)
                        applyPage(owner, route, result) {
                            copy(post = post ?: this.post, comment = comment ?: this.comment,
                                comments = comments.merge(result, append, MomentsComment::id))
                        }
                        if (!append && post != null && (route !is MomentsRoute.Comment || comment != null)) {
                            markViewedActivity(owner, route)
                        }
                    }
                    is MomentsRoute.Audience -> {
                        val post = readPost(route.postId)
                        ensureActive()
                        if (post.author.userId != state.value.ownUserId) throw MomentsRequestFailure(MomentsIssue.ACCESS)
                        if (session === owner && state.value.route == route) {
                            mutableState.update {
                                it.copy(post = post, postDraft = MomentsDraft(visibility = post.visibility, selectedUsers = post.selectedUsers))
                            }
                        }
                    }
                    MomentsRoute.Activity -> {
                        if (readOnEntry != null) readOnEntry.await()
                        else activityCountsMutex.withLock {
                            val (result, counts) = api.activity(cursor)
                            applyPage(owner, route, result) { copy(activity = activity.merge(result, append, MomentsActivity::id)) }
                            applyActivityCounts(owner, counts)
                        }
                    }
                    is MomentsRoute.Compose, is MomentsRoute.Photo, is MomentsRoute.Share -> return@launch
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (session === owner && state.value.route == route && queryVersion == version) {
                    if ((failure as? MomentsRequestFailure)?.issue == MomentsIssue.ACCESS) {
                        recentFeed.clear()
                        forgetPreview()
                        videoCovers.clear()
                    }
                    if (request == PageLoad.NOTICE) {
                        // Access can change after the activity lookup. Drop stale snapshots before fallback.
                        mutableState.update { it.removeInaccessiblePage(route).copy(activity = MomentsPageItems()) }
                        setRoute(MomentsRoute.Activity)
                        return@launch
                    }
                    val issue = (failure as? MomentsRequestFailure)?.issue ?: MomentsIssue.UNAVAILABLE
                    if (issue == MomentsIssue.ACCESS) cursors.remove(route)
                    mutableState.update {
                        val snapshot = if (issue == MomentsIssue.ACCESS) it.removeInaccessiblePage(route) else it
                        snapshot.copy(issue = issue)
                    }
                }
            } finally {
                if (session === owner && state.value.route == route && queryVersion == version) {
                    mutableState.update { it.loading(route, loading = false).copy(refreshing = false) }
                }
            }
        }
    }

    private suspend fun <T> applyPage(
        owner: AndroidMatrixSession,
        route: MomentsRoute,
        result: MomentsResults<T>,
        renewCovers: Boolean = true,
        apply: MomentsUiState.() -> MomentsUiState,
    ) {
        currentCoroutineContext().ensureActive()
        if (session !== owner || state.value.route != route) return
        val cursor = result.cursor
        if (cursor == null) cursors.remove(route) else cursors[route] = cursor
        // Renew only the rows in this authorized response. A merge or a page switch
        // must never refresh access to previously loaded attachments on other pages.
        if (renewCovers) for (item in result.values) {
            val media = when (item) {
                is MomentsPost -> if (item.deletionOnly) continue else item.media
                is MomentsComment -> item.media
                else -> continue
            }
            for (attachment in media) if (attachment.kind == MomentsMediaKind.VIDEO) {
                videoCovers.authorized(attachment)
            }
        }
        mutableState.update { previous ->
            val page = apply(previous)
            // An identical response still permits a retry of failed visible tiles.
            if (previous.refreshing) page.copy(mediaRefreshId = previous.mediaRefreshId + 1) else page
        }
    }

    private fun editDraft(target: MomentsPickerTarget, change: (MomentsDraft) -> MomentsDraft) {
        if (state.value.busy) return
        if (target == MomentsPickerTarget.POST && (state.value.draftBlocked || state.value.interruptedDraft)) return
        when (target) {
            MomentsPickerTarget.POST -> {
                val changed = when (val route = state.value.route) {
                    is MomentsRoute.Compose -> postDrafts.change(route.postDraftKey, change).also {
                        draftJournal?.save(route.postDraftKey, postDrafts.snapshot(route.postDraftKey),
                            immediate = it.localMedia != state.value.postDraft.localMedia)
                    }
                    is MomentsRoute.Audience -> change(state.value.postDraft)
                    else -> return
                }
                mutableState.update {
                    it.copy(postDraft = changed, issue = null, interruptedDraft = it.interruptedDraft && it.postDraft == changed)
                }
            }
            MomentsPickerTarget.COMMENT -> {
                val postId = state.value.route.postIdOrNull() ?: return
                val changed = commentDrafts.change(postId, change)
                mutableState.update { it.copy(commentDraft = changed, issue = null) }
            }
            MomentsPickerTarget.BANNER -> Unit
        }
    }

    private fun changeReplyDraft(reply: MomentsReference?) {
        if (state.value.busy || state.value.commentDraft.replyTo == reply) return
        leaveMediaDraft()
        editDraft(MomentsPickerTarget.COMMENT) { it.copy(replyTo = reply) }
    }

    private fun requestBack() {
        val current = state.value
        current.draftExit?.let { return resolveDraftExit(it, MomentDraftDecision.RESUME) }
        val editor = current.route as? MomentsRoute.Compose ?: return back()
        if (current.busy) return // A text-only publish has already been submitted.
        if (current.interruptedDraft || current.draftBlocked ||
            (current.postDraft == MomentsDraft() && postDrafts.snapshot(editor.postDraftKey)?.transaction == null)
        ) return back()
        mutableState.update { it.copy(draftExit = MomentDraftExit(uploading = false)) }
    }

    private fun requestPublicationExit() {
        val current = state.value
        if (current.draftExit != null) return
        when (current.publication?.stage) {
            MomentPublishStage.PREPARING, MomentPublishStage.UPLOADING, MomentPublishStage.PROCESSING -> {
                if (publicationControl?.pause() != true) return
                publicationNotice?.paused(true)
                mutableState.update { it.copy(draftExit = MomentDraftExit(uploading = true)) }
            }
            else -> Unit // A stale click must not cancel a post already submitted to the server.
        }
    }

    private fun resolveDraftExit(request: MomentDraftExit, decision: MomentDraftDecision) {
        if (state.value.draftExit !== request) return
        mutableState.update { it.copy(draftExit = null) }
        if (decision == MomentDraftDecision.RESUME) {
            if (request.uploading) {
                publicationNotice?.paused(false)
                publicationControl?.resume()
            }
            return
        }
        val route = (if (request.uploading) publicationRoute else state.value.route as? MomentsRoute.Compose) ?: return
        val progress = state.value.publication
        if (request.uploading) stopPublication()
        val key = route.postDraftKey
        val owner = session ?: return
        val discard = decision == MomentDraftDecision.DISCARD
        val checkpoint = draftJournal?.save(key, if (discard) null else postDrafts.snapshot(key), immediate = true)
        mutableState.update { it.copy(busy = true) }
        scope.launch {
            try {
                // A failed restore leaves the encrypted record untouched. The user
                // can still explicitly discard the unsaved in-memory edit and leave.
                if (checkpoint == null && !discard) return@launch
                val saved = checkpoint?.await()
                if (session !== owner) return@launch
                if (saved == false) {
                    if (request.uploading && progress != null && policy.canPublish) {
                        publicationRoute = route
                        mutableState.update {
                            it.copy(publication = progress.copy(stage = MomentPublishStage.FAILED, issue = MomentsIssue.UNAVAILABLE))
                        }
                    }
                    return@launch
                }
                if (discard) {
                    postDrafts.discard(key)
                }
                if (!request.uploading && state.value.route === route) back()
            } finally {
                if (session === owner) mutableState.update { it.copy(busy = false) }
            }
        }
    }

    private fun stopPublication() {
        successTimer?.cancel()
        successTimer = null
        val previous = publicationJob
        publicationJob = null
        publicationRoute = null
        publicationControl?.stop()
        publicationControl = null
        publicationNotice?.close()
        publicationNotice = null
        previous?.cancel()
        mutableState.update { it.copy(publication = null, draftExit = null) }
    }

    private fun published(count: Int) {
        // A receipt for a different post must not overwrite a failed upload's only shortcut.
        if (publicationRoute != null) return
        successTimer?.cancel()
        successTimer = scope.showMomentPublicationSuccess(mutableState, count)
    }

    private fun discardDamagedDraft(owner: AndroidMatrixSession, entry: DamagedDraft) {
        val before = state.value
        val editor = before.route as? MomentsRoute.Compose ?: return
        val key = editor.postDraftKey
        val expected = damagedDrafts[key] ?: return
        if (before.busy || before.damagedDraft !== entry || !policy.canPublish || key !in blockedDrafts ||
            publicationJob?.isActive == true || draftJournal == null) return
        mutate {
            if (session !== owner || state.value.damagedDraft !== entry) return@mutate
            if (!owner.discardDamagedMomentDraft(before.ownUserId, key, expected)) {
                throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
            }
            if (session !== owner) return@mutate
            damagedDrafts = damagedDrafts - key
            blockedDrafts.remove(key)
            postDrafts.discard(key)
            savedDraftMedia.remove(key)
            temporaryDrafts.remove(key)
            if (state.value.route === editor) setRoute(editor)
            draftGrants?.update(key)
        }
    }

    private fun refreshSavedReposts() {
        if (state.value.route == MomentsRoute.Activity) {
            val saved = postDrafts.savedReposts(publicationRoute?.postDraftKey)
            mutableState.update { it.copy(savedReposts = saved) }
        }
    }

    private fun manageSavedRepost(owner: AndroidMatrixSession, entry: SavedRepost, discard: Boolean) {
        val before = state.value
        val journal = draftJournal ?: return
        fun current() = session === owner && draftJournal === journal && policy.canPublish &&
            state.value.route == MomentsRoute.Activity && state.value.savedReposts.any { it === entry }
        if (before.busy || publicationJob?.isActive == true || !current()) return
        val key = repostDraftKey(entry.sourceId)
        val record = postDrafts.snapshot(key) ?: return
        if (key in blockedDrafts || key == publicationRoute?.postDraftKey) return
        mutate { api ->
            try {
                if (discard) {
                    if (!journal.save(key, null, immediate = true).await()) {
                        throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
                    }
                    if (session === owner && draftJournal === journal) postDrafts.discard(key)
                    return@mutate
                }
                // Check the receipt by ID first. A success must not depend on the source
                // still being readable, and a local draft never contains its author's data.
                val result = if (record.transaction == null) DraftReview.EDITABLE else {
                    postDrafts.review(key, record.draft, journal, ::current) {
                        api.reviewPublication(it, before.ownUserId, entry.sourceId)
                    } ?: return@mutate
                }
                if (!current()) return@mutate
                if (result == DraftReview.PUBLISHED) {
                    published(record.draft.attachmentCount.coerceAtLeast(1))
                    return@mutate
                }
                val source = api.post(entry.sourceId)
                if (!current()) return@mutate
                routeStack.add(MomentsRoute.Activity)
                setRoute(MomentsRoute.Compose(MomentsReference(source.id, source.author)))
                if (result == DraftReview.LEGACY) mutableState.update { it.copy(manualReview = true) }
            } finally {
                if (session === owner) refreshSavedReposts()
            }
        }
    }

    private fun reviewDraft(owner: AndroidMatrixSession, before: MomentsUiState, route: MomentsRoute.Compose) {
        val key = route.postDraftKey
        val journal = draftJournal ?: return
        // Reconcile before checking the current audience or touching potentially expired media.
        fun current() = session === owner && state.value.route === route && draftJournal === journal &&
            policy.canPublish && state.value.ownUserId == before.ownUserId && state.value.interruptedDraft
        mutate { api ->
            val result = postDrafts.review(key, before.postDraft, journal, ::current) { txn ->
                api.reviewPublication(txn, before.ownUserId, route.repost?.id)
            }
            if (!current()) return@mutate
            when (result) {
                DraftReview.PUBLISHED -> {
                    published(before.postDraft.localMedia.size.coerceAtLeast(1))
                    back()
                }
                DraftReview.EDITABLE -> mutableState.update { it.copy(interruptedDraft = false, manualReview = false) }
                DraftReview.LEGACY -> mutableState.update { it.copy(manualReview = true) }
                null -> Unit
            }
        }
    }

    private fun publish() {
        if (mediaPicker != null || state.value.inspectingMedia || state.value.busy || state.value.draftExit != null ||
            publicationJob?.isActive == true || !state.value.canSubmitAudience()) return
        val owner = session ?: return
        val namespace = accountNamespace ?: return
        val route = state.value.route as? MomentsRoute.Compose ?: return
        val draft = state.value.postDraft
        postDrafts.expireMedia(route.postDraftKey, System.currentTimeMillis())?.let { expired ->
            mutableState.update { it.copy(postDraft = expired) }
            return
        }
        if (state.value.draftBlocked || state.value.interruptedDraft || draft.localMedia.any { it.unavailable }) return
        val journal = draftJournal ?: return
        if (draft.text.isBlank() && draft.attachmentCount == 0 && draft.location == null && route.repost == null) return
        val key = route.postDraftKey
        val author = state.value.ownUserId
        if (draft.localMedia.isEmpty()) {
            mutate { api ->
                val accepted = try {
                    postDrafts.submitPost(key, draft, journal, current = { session === owner },
                        confirmed = { api.publicationConfirmed(it, author, route.repost?.id) }) { wire, id ->
                        api.publish(wire, route.repost, id, author)
                    }
                } catch (failure: Exception) {
                    // Keep the on-screen editor subject to the same review as a reopened draft.
                    if (session === owner && postDrafts.snapshot(key)?.transaction != null) {
                        mutableState.update { it.reviewUnconfirmedPost(key, draft) }
                    }
                    throw failure
                }
                if (!accepted) return@mutate
                published(1)
                val current = state.value.route
                if (current === route) back()
                else if (current == MomentsRoute.Feed) load()
                else if ((current as? MomentsRoute.Compose)?.postDraftKey == key) {
                    mutableState.update { it.copy(postDraft = MomentsDraft()) }
                }
            }
            return
        }

        // Keep this independent of page reads, tab switches, comment mutations and activity receipts.
        publicationRoute = route
        val count = draft.localMedia.size
        val initial = MomentPublishProgress(MomentPublishStage.PREPARING, 1, count)
        val control = MomentUploadControl()
        publicationControl = control
        mutableState.update { it.copy(publication = initial) }
        open(MomentsRoute.Feed, null, false)
        val job = scope.launch(control, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val api = MomentsApi(owner)
            val identity = currentCoroutineContext()[Job]
            fun current() = session === owner && publicationJob === identity
            val notice = MomentPublicationNotice.start(application, namespace, initial)
            publicationNotice = notice
            try {
                val accepted = postDrafts.submitPost(key, draft, journal, ::current, confirmed = { txn ->
                    val published = api.publicationConfirmed(txn, author, route.repost?.id)
                    control.checkpoint()
                    published
                }, prepare = {
                    val wire = postDrafts.uploads.prepare(draft, application, api) { progress ->
                        mutableState.update {
                            if (current() && control.running && it.draftExit == null) it.copy(publication = progress) else it
                        }
                        if (current() && control.running) notice.progress(progress)
                    }
                    // Stop accepting cancellation on Main before persisting the final transaction.
                    control.checkpoint()
                    if (current()) {
                        val submitting = MomentPublishProgress(MomentPublishStage.PUBLISHING, count, count, 1, 1)
                        mutableState.update { it.copy(publication = submitting) }
                        notice.progress(submitting)
                    }
                    wire
                }) { wire, id ->
                    api.publish(wire, route.repost, id, author)
                }
                if (!accepted) {
                    if (current()) {
                        publicationRoute = null
                        mutableState.update { it.copy(publication = null) }
                    }
                    return@launch
                }
                recentFeed.clear()
                publicationRoute = null
                published(count)
                if (state.value.route == MomentsRoute.Feed) load()
            } catch (failure: Exception) {
                control.checkpoint()
                if (current()) mutableState.update {
                    it.copy(publication = it.publication?.copy(stage = MomentPublishStage.FAILED,
                        issue = (failure as? MomentsRequestFailure)?.issue ?: MomentsIssue.UNAVAILABLE,
                        interrupted = postDrafts.snapshot(key)?.transaction != null))
                }
            } finally {
                control.stop()
                notice.close()
                if (current()) {
                    publicationControl = null
                    publicationNotice = null
                    publicationJob = null
                }
            }
        }
        publicationJob = job
        job.start()
    }

    private fun publishComment() {
        if (mediaPicker != null || state.value.inspectingMedia || state.value.busy) return
        val publishingOwner = session ?: return
        val route = state.value.route
        val postId = route.postIdOrNull() ?: return
        val draft = commentDrafts.get(postId).let { current ->
            if (current.replyTo != null || route !is MomentsRoute.Comment) current
            else current.copy(replyTo = state.value.comment?.let { MomentsReference(it.id, it.author) } ?: return)
        }
        if (draft.text.isBlank() && draft.attachmentCount == 0) return
        val id = commentDrafts.transaction(postId, draft)
        mutate { api ->
            val wire = commentDrafts.uploads.prepare(draft, application, api) {}
            if (session !== publishingOwner || !commentDrafts.pending(postId, id)) return@mutate
            api.reply(postId, wire, id)
            if (session !== publishingOwner || !commentDrafts.complete(postId, id)) return@mutate
            if (state.value.route.postIdOrNull() == postId) {
                leaveMediaDraft()
                mutableState.update { it.copy(commentDraft = MomentsDraft()) }
                load()
            }
        }
    }

    fun beginMediaPick(owner: AndroidMatrixSession, target: MomentsPickerTarget, requested: Int): MomentsPickerLaunch? {
        if (session !== owner || state.value.busy || mediaPicker != null || state.value.inspectingMedia ||
            (target != MomentsPickerTarget.BANNER && !policy.canPublish)) return null
        val current = state.value
        val allowed = when (target) {
            MomentsPickerTarget.POST -> current.route is MomentsRoute.Compose
            MomentsPickerTarget.COMMENT -> current.route.postIdOrNull()?.let { it == current.post?.id } == true
            MomentsPickerTarget.BANNER -> ownPublicProfile() != null
        }
        val remaining = slotsFor(target)
        val limit = minOf(requested, remaining)
        if (!allowed || limit < 1) return null
        val launch = MomentsPickerLaunch(UUID.randomUUID().toString(), target, limit)
        mediaPicker = MomentsPickerSnapshot(launch, owner, current.route, mediaDraftGeneration)
        return launch
    }

    fun completeMediaPick(
        owner: AndroidMatrixSession?,
        token: String,
        selection: List<Uri>,
        launchFailed: Boolean,
        upload: suspend (MomentsApi, Uri, Boolean) -> MomentsMediaReference,
    ) {
        val pick = mediaPicker?.takeIf { it.launch.token == token } ?: return
        mediaPicker = null
        if (owner !== pick.owner || !ownsMediaDraft(pick) || state.value.busy) return
        if (launchFailed) {
            val issue = if (pick.launch.target == MomentsPickerTarget.BANNER) MomentsIssue.BANNER else MomentsIssue.MEDIA
            mutableState.update { it.copy(issue = issue) }
            return
        }
        if (selection.isEmpty()) return
        if (selection.size > minOf(pick.launch.limit, slotsFor(pick.launch.target)) *
            (if (pick.launch.target == MomentsPickerTarget.BANNER) 1 else 2)) {
            mutableState.update { it.copy(issue = MomentsIssue.ATTACHMENT_LIMIT) }
            return
        }
        val target = pick.launch.target
        if (target == MomentsPickerTarget.BANNER) {
            mediaMutation = mutate { api ->
                val media = upload(api, selection.single(), true)
                if (!ownsMediaDraft(pick)) return@mutate
                if (media.kind == MomentsMediaKind.VIDEO) throw MomentsRequestFailure(MomentsIssue.BANNER)
                api.setBanner(media.id)
                if (ownsMediaDraft(pick)) load()
            }
            return
        }
        mutableState.update { it.copy(inspectingMedia = true, issue = null) }
        mediaMutation = scope.launch {
            try {
                val items = inspectMomentsSelection(application, selection.distinct())
                if (!ownsMediaDraft(pick)) return@launch
                if (items.size > minOf(pick.launch.limit, slotsFor(target))) {
                    mutableState.update { it.copy(issue = MomentsIssue.ATTACHMENT_LIMIT) }
                } else editDraft(target) {
                    val until = System.currentTimeMillis() + DraftGrantLifetime
                    it.copy(localMedia = it.localMedia + if (target == MomentsPickerTarget.POST)
                        items.map { item -> item.copy(readUntil = until) } else items)
                }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (ownsMediaDraft(pick)) mutableState.update { it.copy(issue = MomentsIssue.MEDIA) }
            } finally {
                if (ownsMediaDraft(pick)) mutableState.update { it.copy(inspectingMedia = false) }
            }
        }
    }

    fun currentMediaPick(owner: AndroidMatrixSession, token: String): MomentsPickerLaunch? =
        mediaPicker?.takeIf { it.owner === owner && it.launch.token == token && ownsMediaDraft(it) && !state.value.busy }
            ?.launch

    fun leaveMediaDraft() {
        mediaDraftGeneration++
        mediaPicker = null
        mediaMutation?.cancel()
        mediaMutation = null
        mutableState.update { it.copy(inspectingMedia = false) }
    }

    private fun slotsFor(target: MomentsPickerTarget): Int = when (target) {
        MomentsPickerTarget.POST -> MOMENTS_ATTACHMENT_LIMIT - state.value.postDraft.attachmentCount
        MomentsPickerTarget.COMMENT -> MOMENTS_ATTACHMENT_LIMIT - state.value.commentDraft.attachmentCount
        MomentsPickerTarget.BANNER -> 1
    }

    private fun ownsMediaDraft(pick: MomentsPickerSnapshot): Boolean = session === pick.owner &&
        state.value.route == pick.route && mediaDraftGeneration == pick.generation

    suspend fun downloadPreview(owner: AndroidMatrixSession, media: MomentsMediaReference, destination: java.io.File): Boolean {
        val route = state.value.route as? MomentsRoute.Photo ?: return false
        val expectedMime = when (media.kind) {
            MomentsMediaKind.GIF -> MomentsMediaLink.Kind.GIF.mimeType
            MomentsMediaKind.VIDEO -> MomentsMediaLink.Kind.VIDEO.mimeType
            MomentsMediaKind.IMAGE -> return false
        }
        if (session !== owner || route.imageId != media.id || route.media != media || media.contentType != expectedMime) return false
        MomentsApi(owner).downloadMedia(media, destination)
        return session === owner && state.value.route === route
    }

    fun ownsExportPreview(owner: AndroidMatrixSession, route: MomentsRoute.Photo): Boolean =
        session === owner && state.value.route === route && route.mayRequestExternalShare

    suspend fun downloadExport(owner: AndroidMatrixSession, route: MomentsRoute.Photo, destination: java.io.File): String {
        check(ownsExportPreview(owner, route))
        return MomentsApi(owner).exportMedia(route.imageId, route.media, destination)
    }

    suspend fun preparePostShare(
        owner: AndroidMatrixSession,
        post: MomentsPost,
        caption: String,
        linksOnly: Boolean,
        files: ChatFiles,
        active: () -> Boolean,
    ): android.content.Intent? {
        val route = state.value.route
        val referenceOnly = post.repost != null || !post.mayRequestPostShare
        fun current(): Boolean = session === owner && active() && state.value.route === route &&
            (if (referenceOnly) state.value.displayedPost(post.id)?.author?.userId == post.author.userId
             else state.value.maySharePost(post))
        if (!current()) return null
        val api = MomentsApi(owner)
        return try {
            if (referenceOnly) {
                val link = MomentsPostLink.create(post.id) ?: return null
                api.authorizePostReference(post.id)
                currentCoroutineContext().ensureActive()
                return if (current()) postReferenceIntent(link) else null
            }
            val web = api.authorizePostExport(post)
            val link = MomentsPostLink.create(post.id) ?: return null
            val links = listOfNotNull(web, link.messageText).joinToString("\n")
            currentCoroutineContext().ensureActive()
            if (!current()) return null
            if (linksOnly) return momentsShareIntent(links, emptyList())
            val sharedText = listOf(caption, links).filter(String::isNotBlank).joinToString("\n")
            val media = post.attachments
            if (media.isEmpty()) return momentsShareIntent(sharedText, emptyList())
            files.prepareMomentsExternalShare(
                owner, ::current, count = media.size, caption = sharedText,
                // The author may have changed the audience during a long download.
                confirm = { check(api.authorizePostExport(post) == web) },
            ) { index, destination ->
                val attachment = media[index]
                api.exportMedia(attachment.id, attachment, destination)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    fun cachedVideoCover(owner: AndroidMatrixSession, id: String): ImageBitmap? {
        if (session !== owner || !policy.moments) return null
        if (!foreground) return null
        val page = state.value
        val media = page.visibleAttachment(id) ?: return null
        return if (media.kind == MomentsMediaKind.VIDEO) videoCovers.cached(media)
            else pageThumbs.get(id) ?: recentFeed.thumbnailsFor(page.ownUserId, id)?.get(id)
    }

    suspend fun loadImage(imageId: String, preview: Boolean): ImageBitmap? {
        val owner = session ?: return null
        val current = state.value
        if (imageId.startsWith("cover:") && !preview) {
            val id = imageId.removePrefix("cover:")
            val media = current.visibleVideo(id) ?: return null
            val api = MomentsApi(owner)
            return videoCovers.get(media, visible = {
                foreground && session === owner && policy.moments && state.value.visibleVideo(id) == media
            }) { offset, length -> api.readVideoRange(media, offset, length, cover = true) }
        }
        val thumbnails = if (!preview && foreground && current.route == MomentsRoute.Feed && current.issue == null)
            recentFeed.thumbnailsFor(current.ownUserId, imageId) else null
        val pageCache = pageThumbs.takeIf {
            !preview && foreground && policy.moments && current.visibleAttachment(imageId) != null
        }
        pageCache?.get(imageId)?.let { return it }
        thumbnails?.get(imageId)?.let { return it }
        return try {
            val bytes = MomentsApi(owner).media(imageId, coverOnly = current.visibleAttachment(imageId)?.motion == true)
            try {
                val image = decodeMomentsImage(bytes, preview)
                if (session !== owner) return null
                if (pageCache != null && pageCache === pageThumbs && foreground &&
                    state.value.visibleAttachment(imageId) != null) pageCache.put(imageId, image)
                if (thumbnails != null && thumbnails === recentFeed.thumbnailsFor(current.ownUserId, imageId)) {
                    thumbnails.put(imageId, image)
                }
                image
            } finally { bytes.fill(0) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (session === owner && (failure as? MomentsRequestFailure)?.issue == MomentsIssue.ACCESS) {
                forgetPreview()
                recentFeed.clear()
            }
            null
        }
    }

    private fun share(owner: AndroidMatrixSession, action: MomentsAction.ShareToContacts) {
        val shown = state.value
        if (shown.ownUserId != action.viewerId || action.requestId == shareRequestId ||
            action.requestId == shown.shareResult?.requestId
        ) return
        val post = (action as? MomentsAction.SendPostToContact)?.let { MomentsPostLink.create(it.postId) }
        val media = (action as? MomentsAction.SendMediaToContact)?.let { shown.route.shareLink(it.imageId) }
        val recipients = action.userIds.toSet()
        val busy = shown.busy || mutation?.isCompleted == false
        if (busy || recipients.isEmpty() || (post == null && media == null)) {
            val issue = if (busy) MomentsIssue.UNAVAILABLE else MomentsIssue.ACCESS
            val rejected = MomentsShareResult(action.requestId, emptySet(), recipients.associateWith { issue })
            mutableState.update { it.copy(shareResult = rejected, sharedPostId = null) }
            return
        }

        shareReceipt?.cancel()
        shareRequestId = action.requestId
        stopShareRequested = false
        val chat = chatState.value
        mutableState.update { it.copy(sharedPostId = null, shareResult = null,
            shareProgress = MomentsShareProgress(action.requestId, 0, recipients.size)) }
        mutate { api ->
            val result = try {
                val destinations = MomentsShareDirectory(
                    action, shown, chat.rooms,
                    current = { if (session === owner && shareRequestId == action.requestId) state.value else null },
                    rooms = { chatState.value.rooms },
                )
                dispatchMomentsShare(
                    action.requestId, recipients,
                    roomFor = destinations::resolve,
                    authorize = { peer ->
                        when (action) {
                            is MomentsAction.SendPostToContact -> api.authorizePostReference(action.postId, peer)
                            is MomentsAction.SendMediaToContact -> api.authorizeShare(action.imageId, peer)
                        }
                    },
                    enqueue = { room, peer ->
                        if (post != null) owner.sendPostReference(room, peer, post)
                        else owner.sendMediaReference(room, peer, checkNotNull(media))
                    },
                    onWorker = { worker ->
                        if (session !== owner || action.requestId != shareRequestId) worker.cancel()
                        else {
                            shareWorker = worker
                            if (stopShareRequested) worker.cancel()
                        }
                    },
                    onProgress = { count ->
                        if (session === owner && shareRequestId == action.requestId) mutableState.update {
                            it.copy(shareProgress = MomentsShareProgress(action.requestId, count, recipients.size))
                        }
                    },
                )
            } finally {
                if (session === owner && shareRequestId == action.requestId) {
                    shareRequestId = null
                    shareWorker = null
                    stopShareRequested = false
                    mutableState.update { it.copy(shareProgress = null) }
                }
            }
            currentCoroutineContext().ensureActive()
            if (session !== owner || state.value.route !== shown.route) return@mutate
            val success = result.failed.isEmpty()
            mutableState.update { it.copy(shareResult = result, sharedPostId = post?.id?.takeIf { success }) }
            if (!success) return@mutate
            if (media != null) back()
            else shareReceipt = scope.launch {
                delay(1_800)
                if (session === owner && state.value.shareResult?.requestId == action.requestId) {
                    mutableState.update { it.copy(sharedPostId = null) }
                }
            }
        }
    }

    private fun mutate(block: suspend (MomentsApi) -> Unit): Job? {
        val owner = session ?: return null
        if (mutation?.isCompleted == false) return null
        recentFeed.clear()
        mutableState.update { it.copy(busy = true, issue = null) }
        mutation = scope.launch {
            try {
                block(MomentsApi(owner))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val issue = when ((failure as? AdminFailure)?.kind) {
                    AdminFailureKind.APPROVAL_REJECTED -> MomentsIssue.APPROVAL_DENIED
                    AdminFailureKind.APPROVAL_EXPIRED -> MomentsIssue.APPROVAL_EXPIRED
                    else -> (failure as? MomentsRequestFailure)?.issue ?: MomentsIssue.UNAVAILABLE
                }
                if (session === owner) mutableState.update { it.copy(issue = issue) }
            } finally {
                if (session === owner) mutableState.update { it.copy(busy = false) }
            }
        }
        return mutation
    }
}

internal data class MomentsPickerLaunch(val token: String, val target: MomentsPickerTarget, val limit: Int)

private class MomentsPickerSnapshot(
    val launch: MomentsPickerLaunch,
    val owner: AndroidMatrixSession,
    val route: MomentsRoute,
    val generation: Long,
)

internal fun RinloPresenceStatus.withAccountVpn(observed: RinloPresenceStatus?): RinloPresenceStatus =
    if (online && !vpnInChat && observed?.online == true && observed.vpnInChat) copy(vpnInChat = true) else this

/** A running background service keeps its own lease but cannot make a disconnected handset look online. */
internal fun ForegroundPresence.localStatus(lastSeenAt: Long?, assisted: Boolean) =
    RinloPresenceStatus(online = online, lastSeenAt = lastSeenAt, vpnInChat = online && vpnInChat,
        idle = online && idle, aiActive = online && assisted)

private const val PresenceViewportDebounceMs = 120L
private const val PresenceFirstRetryMs = 3_000L
private const val PresenceFreshnessMs = 35_000L
private const val PresenceMaxBackoffMs = 60_000L
private const val PresenceClockGuardMs = 1_000L

private class LivePresence(
    val session: AndroidMatrixSession,
    val userId: String,
    parent: CoroutineScope,
    hint: (LivePresence, OwnProfileHint) -> Unit,
    confirmed: (LivePresence) -> Unit,
) {
    val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val api = MomentsApi(session)
    val publisher = PresencePublisher(
        scope, ensureSharing = { api.presenceSharing() || api.setPresenceSharing(true) },
        publishForeground = { status ->
            val profile = api.presence(status)
            if (status.online && profile != null) hint(this, profile)
        },
        publishAssistance = api::assistancePresence,
        confirmed = { confirmed(this) },
    )
    val visible = VisiblePresence(userId)
    var idle = false
    var lastInteraction = 0L
    var lastForegroundSeen: Long? = null
    var idleTimer: Job? = null
    var routeObserver: Job? = null
    var manualAssistance = false
    var automatedAssistance = false
    var expiry: Job? = null
}

/** Server deadlines are converted to elapsed time at request start, never extended by a slow response. */
internal fun MomentsPresenceObservation.timedPresence(began: Long, serverNow: Long): TimedPresence? {
    fun deadline(lease: Long?): Long? = lease?.takeIf { it > serverNow }?.let {
        began + (it - serverNow).coerceAtMost(PresenceFreshnessMs)
    }
    val online = deadline(leaseUntil).takeIf { status.online }
    val ai = deadline(aiLeaseUntil).takeIf { status.aiActive }
    val vpn = deadline(vpnLeaseUntil).takeIf {
        status.vpnInChat && online != null && leaseUntil != null && vpnLeaseUntil != null && vpnLeaseUntil <= leaseUntil
    }
    val expiry = if (!status.online) began + PresenceFreshnessMs else maxOf(online ?: began, ai ?: began)
    val visibleClients = clients.mapNotNull { lease ->
        deadline(lease.until)?.takeIf { online != null && it <= online }?.let { lease.copy(until = it) }
    }
    return if (expiry <= began) null else TimedPresence(status, began, expiry, online, vpn, ai, visibleClients)
}

internal class TimedPresence(
    private val status: RinloPresenceStatus,
    val checkedAt: Long,
    val expiresAt: Long,
    val onlineExpiresAt: Long?,
    val vpnExpiresAt: Long?,
    val aiExpiresAt: Long?,
    private val clients: List<PresenceClientLease> = emptyList(),
) {
    fun nextExpiry(now: Long): Long {
        var next = expiresAt
        if (onlineExpiresAt != null && onlineExpiresAt > now) next = minOf(next, onlineExpiresAt)
        if (vpnExpiresAt != null && vpnExpiresAt > now) next = minOf(next, vpnExpiresAt)
        if (aiExpiresAt != null && aiExpiresAt > now) next = minOf(next, aiExpiresAt)
        clients.forEach { if (it.until > now) next = minOf(next, it.until) }
        return next
    }

    fun at(now: Long): RinloPresenceStatus {
        val online = onlineExpiresAt != null && now < onlineExpiresAt
        return status.copy(online = online, idle = online && status.idle,
            clients = if (online) clients.filter { it.until > now }.map { it.client } else emptyList(),
            vpnInChat = online && vpnExpiresAt != null && now < vpnExpiresAt,
            aiActive = aiExpiresAt != null && now < aiExpiresAt)
    }
}

private fun MomentsRoute.postIdOrNull() = when (this) {
    is MomentsRoute.Post -> id
    is MomentsRoute.Comment -> postId
    is MomentsRoute.Audience -> postId
    else -> null
}

private fun MomentsRoute.mediaIdOrNull() = when (this) {
    is MomentsRoute.Photo -> imageId
    is MomentsRoute.Share -> imageId
    else -> null
}

/** A retained feed is not a grant to show the same clip on another, still loading page. */
internal fun MomentsUiState.visibleVideo(id: String): MomentsMediaReference? =
    visibleAttachment(id)?.takeIf { it.kind == MomentsMediaKind.VIDEO }

internal fun MomentsUiState.visibleAttachment(id: String): MomentsMediaReference? {
    if (issue == MomentsIssue.ACCESS || ownUserId.isBlank()) return null
    fun List<MomentsMediaReference>.findMedia() = firstOrNull { it.id == id }
    fun MomentsPost.video() = if (deletionOnly) null else attachments.findMedia()
    fun byAuthor(authorId: String) = profilePosts.items.firstNotNullOfOrNull {
        if (it.author.userId == authorId) it.video() else null
    }
    return when (val page = route) {
        MomentsRoute.Feed -> feed.items.firstNotNullOfOrNull { it.video() }
        is MomentsRoute.Profile -> profile?.takeIf { it.user.userId == page.userId }?.bannerMedia?.takeIf { it.id == id }
            ?: byAuthor(page.userId)
        is MomentsRoute.Search -> if (page.query.isBlank()) null else byAuthor(page.userId)
        is MomentsRoute.Post -> post?.takeIf { it.id == page.id }?.let { current ->
            current.video() ?: comments.items.firstNotNullOfOrNull { it.attachments.findMedia() }
        }
        is MomentsRoute.Comment -> comment?.takeIf { it.id == page.commentId && post?.id == page.postId }?.let { current ->
            current.attachments.findMedia() ?: comments.items.firstNotNullOfOrNull { it.attachments.findMedia() }
        }
        is MomentsRoute.Photo -> page.media?.takeIf { it.id == id } ?: page.gallery.findMedia()
        else -> null
    }
}

private fun MomentsUiState.cachedPosts() = feed.items + profilePosts.items + listOfNotNull(post)

private fun MomentsUiState.mediaPostOrigin(imageId: String): Set<String>? {
    val posts = cachedPosts().associateBy(MomentsPost::id)
    var id = route.postIdOrNull() ?: posts.values.firstOrNull { post ->
        post.attachments.any { it.id == imageId }
    }?.id ?: return null
    val ancestors = mutableSetOf<String>()
    while (ancestors.add(id)) {
        id = posts[id]?.repost?.id ?: break
    }
    return ancestors
}

internal fun MomentsUiState.deletedPostIds(postId: String): Set<String> = dependentPosts(setOf(postId))

// IDs increase from source to repost. An uncached intermediate post newer than the removed
// ancestor could lead back to it. Hide those rows until a new authenticated page confirms access.
internal fun MomentsUiState.unverifiedReposts(denied: Set<String>): Set<String> {
    val oldest = denied.mapNotNull { it.toLongOrNull() }.minOrNull() ?: return dependentPosts(denied)
    val posts = cachedPosts()
    val present = posts.mapTo(mutableSetOf()) { it.id }
    val uncertain = posts.mapNotNull { post ->
        val source = post.repost?.id ?: return@mapNotNull null
        post.id.takeIf { source !in present && (source.toLongOrNull() ?: Long.MAX_VALUE) > oldest }
    }
    return dependentPosts(denied + uncertain)
}

private fun MomentsUiState.dependentPosts(roots: Set<String>): Set<String> {
    val repostsBySource = cachedPosts().mapNotNull { post -> post.repost?.let { it.id to post.id } }
        .groupBy({ it.first }, { it.second })
    val removed = roots.toMutableSet()
    val pending = ArrayDeque(roots)
    while (pending.isNotEmpty()) {
        for (repost in repostsBySource[pending.removeFirst()].orEmpty()) {
            if (removed.add(repost)) pending.add(repost)
        }
    }
    return removed
}

internal fun MomentsUiState.withoutDeletedPosts(removed: Set<String>): MomentsUiState {
    val clearDetail = route.postIdOrNull()?.let(removed::contains) == true || post?.id?.let(removed::contains) == true
    return copy(
        feed = feed.copy(items = feed.items.filterNot { it.id in removed }),
        profilePosts = profilePosts.copy(items = profilePosts.items.filterNot { it.id in removed }),
        activity = activity.copy(items = activity.items.filterNot { it.postId in removed }),
        sharedPostId = sharedPostId?.takeUnless(removed::contains),
        shareResult = if (sharedPostId?.let(removed::contains) == true) null else shareResult,
        post = if (clearDetail) null else post,
        comment = if (clearDetail) null else comment,
        comments = if (clearDetail) MomentsPageItems() else comments,
        commentDraft = if (clearDetail) MomentsDraft() else commentDraft,
    )
}

private fun MomentsUiState.requestablePost(request: MomentsAction.RequestPostContact): MomentsPost? {
    if (ownUserId != request.viewerId) return null
    val candidate = when (val shown = route) {
        MomentsRoute.Feed -> feed.items.firstOrNull { it.id == request.postId }
        is MomentsRoute.Profile -> profilePosts.items.firstOrNull { it.id == request.postId && it.author.userId == shown.userId }
        is MomentsRoute.Post -> post?.takeIf { it.id == shown.id && it.id == request.postId }
        else -> null
    }
    return candidate?.takeIf { it.author.userId == request.authorId && it.visibility == MomentsVisibility.ALL }
}

// Reject callbacks from a departed page or another signed-in account. The server still verifies
// ownership for self-deletion, and LoginViewModel supplies the separate authorized moderation path.
internal fun MomentsUiState.canDeletePost(action: MomentsAction.DeletePost): Boolean =
    !busy && ownUserId == action.viewerId && displayedPost(action.postId)?.author?.userId == ownUserId

internal fun MomentsUiState.canModeratePost(action: MomentsAction.ModerateDeletePost): Boolean =
    !busy && ownUserId == action.viewerId && action.authorId != ownUserId &&
        displayedPost(action.postId)?.author?.userId == action.authorId

private fun MomentsUiState.displayedPost(postId: String): MomentsPost? {
    if (ownUserId.isBlank()) return null
    return when (val shown = route) {
        MomentsRoute.Feed -> feed.items.firstOrNull { it.id == postId }
        is MomentsRoute.Profile -> profilePosts.items.firstOrNull { it.id == postId && it.author.userId == shown.userId }
        is MomentsRoute.Post -> post?.takeIf { it.id == shown.id && it.id == postId }
        else -> null
    }
}

/** One sequential share worker owns these indexes. Even our first send can reorder the room list.
 * Keep the confirmed bindings fixed and rebuild only changed, immutable directory snapshots off UI. */
internal class MomentsShareDirectory(
    private val action: MomentsAction.ShareToContacts,
    private val shown: MomentsUiState,
    private val initialRooms: List<DirectRoom>,
    private val current: () -> MomentsUiState?,
    private val rooms: () -> List<DirectRoom>,
) {
    private var boundContacts = emptySet<String>()
    private var boundRooms: Map<String, Set<String>>? = null
    private var indexedContacts: List<MomentsIdentity>? = null
    private var indexedRooms: List<DirectRoom>? = null
    private var allowed = emptySet<String>()
    private var byPeer = emptyMap<String, Set<String>>()

    private suspend fun index(people: List<MomentsIdentity>, chats: List<DirectRoom>) {
        if (indexedContacts !== people) {
            allowed = withContext(Dispatchers.Default) {
                val ids = hashSetOf<String>()
                for (person in people) {
                    ensureActive()
                    ids.add(person.userId)
                }
                ids
            }
            indexedContacts = people
        }
        if (indexedRooms !== chats) {
            val approved = boundRooms
            byPeer = withContext(Dispatchers.Default) {
                val ids = hashMapOf<String, MutableSet<String>>()
                val owners = hashMapOf<String, String>()
                val rejected = hashSetOf<String>()
                for (room in chats) {
                    ensureActive()
                    val peer = room.peerId
                    val prior = owners.putIfAbsent(room.id, peer)
                    if (prior != null) {
                        rejected.add(prior)
                        rejected.add(peer)
                        continue
                    }
                    if (peer !in action.userIds || room.group != null || room.isSelf ||
                        room.membership != DirectMembership.JOINED || room.id.isBlank()) continue
                    // Every current DM must be part of the original set for this exact person.
                    // Check additions during this scan; a size check in resolve detects removals.
                    if (approved != null && approved[peer]?.contains(room.id) != true) rejected.add(peer)
                    else ids.getOrPut(peer) { linkedSetOf() }.add(room.id)
                }
                for (peer in rejected) ids.remove(peer)
                ids
            }
            indexedRooms = chats
        }
    }

    suspend fun resolve(peer: String): String? = withTimeout(5_000L) {
        if (peer.isBlank() || peer == shown.ownUserId || peer !in action.userIds ||
            shown.ownUserId != action.viewerId) return@withTimeout null
        if (boundRooms == null) {
            index(shown.contacts, initialRooms)
            boundContacts = allowed
            boundRooms = byPeer
        }
        if (peer !in boundContacts) return@withTimeout null
        val approved = boundRooms?.get(peer) ?: return@withTimeout null
        // Re-read the live session, route, content and both directories after every suspension.
        var state = current() ?: return@withTimeout null
        var live = rooms()
        while (indexedContacts !== state.contacts || indexedRooms !== live) {
            index(state.contacts, live)
            state = current() ?: return@withTimeout null
            live = rooms()
        }
        // Keep the first approved room even if another original DM is now more recent.
        approved.first().takeIf {
            state.route === shown.route && state.maySendReference(action) && peer in allowed &&
                byPeer[peer]?.size == approved.size
        }
    }
}

private fun MomentsUiState.maySendReference(action: MomentsAction.ShareToContacts) =
    ownUserId.isNotBlank() && ownUserId == action.viewerId && when (action) {
        is MomentsAction.SendPostToContact -> displayedPost(action.postId)?.deletionOnly == false
        is MomentsAction.SendMediaToContact -> route.shareLink(action.imageId) != null
    }

internal fun MomentsRoute.shareLink(imageId: String): MomentsMediaLink? {
    if (this !is MomentsRoute.Share || this.imageId != imageId || (media?.id ?: imageId) != imageId) return null
    val kind = when (media?.kind) {
        MomentsMediaKind.GIF -> MomentsMediaLink.Kind.GIF
        MomentsMediaKind.VIDEO -> MomentsMediaLink.Kind.VIDEO
        MomentsMediaKind.IMAGE, null -> MomentsMediaLink.Kind.PHOTO
    }
    return MomentsMediaLink.create(imageId, kind)
}

internal fun MomentsUiState.maySharePost(expected: MomentsPost): Boolean {
    if (!expected.mayRequestPostShare || expected.repost != null) return false
    val candidate = displayedPost(expected.id) ?: return false
    return candidate.mayRequestPostShare && candidate.author == expected.author &&
        candidate.text == expected.text && candidate.location == expected.location &&
        candidate.attachments == expected.attachments && candidate.repost == expected.repost
}

private fun MomentsUiState.updateContactPost(postId: String, verified: MomentsPost?): MomentsUiState {
    fun refresh(page: MomentsPageItems<MomentsPost>) = page.copy(items =
        page.items.mapNotNull { if (it.id == postId) verified else it })
    val matchingDetail = post?.id == postId
    return copy(feed = refresh(feed), profilePosts = refresh(profilePosts),
        post = if (matchingDetail) verified else post,
        comments = if (matchingDetail && verified == null) MomentsPageItems() else comments)
}

private fun DirectChatUiState.directPeers() = rooms.filter { it.group == null && !it.isSelf && it.peerId.isNotBlank() }

internal fun MomentsUiState.reviewUnconfirmedPost(key: String, draft: MomentsDraft): MomentsUiState =
    if ((route as? MomentsRoute.Compose)?.postDraftKey == key && postDraft == draft) copy(interruptedDraft = true)
    else this

private fun MomentsUiState.loading(route: MomentsRoute, loading: Boolean) = when (route) {
    MomentsRoute.Feed -> copy(feed = feed.copy(loading = loading))
    is MomentsRoute.Profile, is MomentsRoute.Search -> copy(profilePosts = profilePosts.copy(loading = loading))
    is MomentsRoute.Post, is MomentsRoute.Comment -> copy(comments = comments.copy(loading = loading))
    MomentsRoute.Activity -> copy(activity = activity.copy(loading = loading))
    else -> this
}

private fun MomentsUiState.removeInaccessiblePage(route: MomentsRoute) = when (route) {
    MomentsRoute.Feed -> copy(feed = MomentsPageItems())
    MomentsRoute.Activity -> copy(activity = MomentsPageItems())
    is MomentsRoute.Profile, is MomentsRoute.Search -> copy(profile = null, profilePosts = MomentsPageItems(), profileDraft = null)
    is MomentsRoute.Post, is MomentsRoute.Comment, is MomentsRoute.Audience ->
        copy(post = null, comment = null, comments = MomentsPageItems())
    else -> this
}

private fun <T> MomentsPageItems<T>.merge(page: MomentsResults<T>, append: Boolean, id: (T) -> String) =
    MomentsPageItems(
        items = (if (append) items + page.values else page.values).distinctBy(id),
        hasMore = page.cursor != null,
    )
