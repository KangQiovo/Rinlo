package io.github.kangqiovo.rinlo.session

import io.github.kangqiovo.rinlo.chat.ReportCategory
import io.github.kangqiovo.rinlo.chat.ReportOutcome
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.room3.Room
import de.connect2x.trixnity.client.CryptoDriverModule
import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.RepositoriesModule
import de.connect2x.trixnity.client.create
import de.connect2x.trixnity.client.cryptodriver.vodozemac.vodozemac
import de.connect2x.trixnity.client.key
import de.connect2x.trixnity.client.media.MediaStore
import de.connect2x.trixnity.client.store.AccountStore
import de.connect2x.trixnity.client.store.repository.room.TrixnityRoomDatabase
import de.connect2x.trixnity.client.store.repository.room.TrixnityRoomDatabaseConstructor
import de.connect2x.trixnity.client.store.repository.room.room
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.clientserverapi.client.SyncState
import de.connect2x.trixnity.clientserverapi.client.classicLoginWithPassword
import de.connect2x.trixnity.clientserverapi.model.authentication.IdentifierType
import de.connect2x.trixnity.core.ClientEventEmitter.Priority
import de.connect2x.trixnity.core.model.events.m.Presence
import de.connect2x.trixnity.crypto.key.DeviceTrustLevel
import io.github.kangqiovo.rinlo.admin.AdminAccess
import io.github.kangqiovo.rinlo.admin.AdminProbeResult
import io.github.kangqiovo.rinlo.admin.AdminService
import io.github.kangqiovo.rinlo.admin.AdminStorageSample
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.chat.ChatCacheRange
import io.github.kangqiovo.rinlo.chat.ChatStoragePreview
import io.github.kangqiovo.rinlo.chat.ChatStorageResult
import io.github.kangqiovo.rinlo.chat.CloudStorageUsage
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.github.kangqiovo.rinlo.chat.DirectIncoming
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import io.github.kangqiovo.rinlo.chat.MomentsMediaLink
import io.github.kangqiovo.rinlo.chat.MomentsPostLink
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.DirectRoomOption
import io.github.kangqiovo.rinlo.chat.DirectTimeline
import io.github.kangqiovo.rinlo.chat.ForwardedRecord
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.chat.MergedForwardFailure
import io.github.kangqiovo.rinlo.chat.MergedForwardResult
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import io.github.kangqiovo.rinlo.sdk.AndroidStoreKeyProvider
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.Url
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import io.github.kangqiovo.rinlo.chat.friendGroupInvites
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.dsl.module

enum class SessionStage {
    INPUT, LOGGING, OWNERSHIP, REPOSITORY, LOCAL_KEY, TRANSPORT,
    PASSWORD_LOGIN, REGISTRATION, NICKNAME_PROFILE, DEVICE_MANAGEMENT, CLIENT_CREATE, LIFECYCLE, SYNC_START, CLOSE,
}

private const val ChatFileOperationTimeout = 180_000L
private const val WakeSyncTimeoutMillis = 8_000L

enum class SessionFailureReason {
    INVALID_INPUT, LOGGING_NOT_DISABLED, ALREADY_OWNED, MISSING_STORE, RESUME_REQUIRED, ALREADY_OPEN,
    NOT_OPEN, CLOSED, SESSION_INVALIDATED, ORIGIN_MISMATCH, RATE_LIMITED, OPERATION_FAILED,
    REGISTRATION_UNAVAILABLE, INVITE_REJECTED, USERNAME_TAKEN, INVALID_USERNAME,
    PASSWORD_REJECTED, REGISTRATION_SIGN_IN_REQUIRED, REGISTRATION_VERIFICATION_REQUIRED,
    INVALID_NICKNAME, NICKNAME_RESERVED, CREDENTIALS_REJECTED, NICKNAME_UNAVAILABLE,
    INVALID_RECOVERY_KEY, TOTP_REQUIRED, TOTP_INVALID, DEVICE_TIMEOUT,
    TRUSTED_REQUEST_UNAVAILABLE, TRUSTED_REQUEST_PENDING, TRUSTED_VERIFICATION_FAILED, TRUSTED_RESTART_REQUIRED,
    ACCOUNT_LOCKED, ACCOUNT_DEACTIVATED, ACCOUNT_LOGIN_DISABLED, NEW_DEVICE_PAUSED, LOGIN_DENIED,
    LOGIN_SERVER_ERROR, LOGIN_TIMEOUT, LOGIN_CONNECTION_FAILED, LOGIN_CERTIFICATE_REJECTED, ALREADY_SAVED,
}

/** Diagnostics remain fixed. A validated member-facing explanation stays out of message and cause. */
class MatrixSessionFailure(
    val stage: SessionStage, val reason: SessionFailureReason, val restrictionReason: String? = null,
    val retryAfterMillis: Long? = null,
) :
    IllegalStateException("Matrix session unavailable: ${stage.name}/${reason.name}")

internal fun invalidatedSession() = MatrixSessionFailure(SessionStage.LIFECYCLE, SessionFailureReason.SESSION_INVALIDATED)

data class SessionIdentity(val userId: String, val deviceId: String)

/** Fixed test diagnostics; production constructors install a no-op observer. */
internal enum class SessionDiagnosticPhase {
    CLIENT_CLOSE_BEGIN, CLIENT_CLOSE_END,
    OWNER_JOIN_BEGIN, OWNER_JOIN_END,
    ENGINE_JOIN_BEGIN, ENGINE_JOIN_END,
    BOOTSTRAP_CLOSE_BEGIN, BOOTSTRAP_CLOSE_END,
    TRUST_CHECK_EMPTY, TRUST_CLAIM, TRUST_RECHECK, TRUST_CREATE_KEYS, TRUST_AUTHENTICATE, TRUST_SIGNED, TRUST_BACKUP,
}

/**
 * One complete SDK owner per local namespace. Retain across Activity rotation, close before replacing.
 * Encrypted chat storage and separate bounded account avatars. Closing preserves login.
 * A namespace must only be opened in the application's single process; multiprocess access is unsupported.
 */
class AndroidMatrixSession private constructor(
    context: Context,
    private val namespace: String,
    private val endpoint: Url,
    private val engineFactory: (Url) -> HttpClientEngine,
    private val diagnosticObserver: (SessionDiagnosticPhase) -> Unit,
) {
    constructor(context: Context, namespace: String, homeserver: String) :
        this(context, namespace, checkedSessionEndpoint(homeserver), sessionEngineFactory(context), {})

    private val appContext = context.applicationContext
    private val store = try { SessionStore(appContext, namespace) }
    catch (failure: Exception) {
        throw failure as? MatrixSessionFailure
            ?: MatrixSessionFailure(SessionStage.REPOSITORY, SessionFailureReason.OPERATION_FAILED)
    }
    private val mutex = Mutex()
    private val profileMutex = Mutex()
    // Don't queue a short-lived TOTP, device list or login decision behind profile work or backup checks.
    private val historyTrustMutex = Mutex()
    private val deviceListMutex = Mutex()
    private val deviceSecurityMutex = Mutex()
    private val approvalMutex = Mutex()
    // Resume starts both GETs together. Keep them out of the write queue and let
    // the local unread flow subscribe even when either network request stalls.
    private val activityCountMutex = Mutex()
    private val announcementMutex = Mutex()
    private val announcementBodies = AnnouncementBodyCache()
    private val inboxBodies = AnnouncementBodyCache()
    private val unreadFlowMutex = Mutex()
    // Volume polling and manual service diagnostics share one lane, separate from profile writes.
    private val adminStorageMutex = Mutex()
    // A notification check must not wait for an interactive write or delay profile changes.
    private val adminAppealAccessMutex = Mutex()
    // A slow cloud request must not block a local scan or a different backup.
    // Serialize reads and writes to the same resource, and drain every lane on account changes.
    private val chatStorageMutex = Mutex()
    private val chatBackupMutex = Mutex()
    private val cloudUsageMutex = Mutex()
    private val settingsBackupMutex = Mutex()
    private val archiveMutex = Mutex()
    // Capture the visible inbox page without queuing behind a slow feed or notification poll.
    private val inboxEntryMutex = Mutex()
    // A read-only preview must never delay the actual publish request.
    private val publishRegionMutex = Mutex()
    private val memberFeaturesMutex = Mutex()
    private val networkInspectionMutex = Mutex()
    private val diagnosticRouteMutex = Mutex()
    private val diagnosticFeedbackMutex = Mutex()
    // Visible invitation rows share a single request lane, separate from account edits and sync.
    private val invitationProfileMutex = Mutex()
    // A slow profile, timeline or account request must not consume a presence heartbeat's deadline.
    private val presenceMutex = Mutex()
    // Peer lookups and assistant status cannot stall the device's foreground lease.
    // The three independent lanes are still drained together before closing the SDK.
    private val presenceLookupMutex = Mutex()
    private val assistancePresenceMutex = Mutex()
    private val callLane = Mutex()
    // A slow metadata request must not hold the SDK owner lock while the user is sending.
    private val typingLane = Mutex()
    private val autoReplyReadLane = Mutex()
    private val readReceiptLane = Mutex()
    private val invitationLane = Mutex()
    private val groupDirectoryLane = Mutex()
    private val groupCreationLane = Mutex()
    private val groupInviteLanes = List(2) { Mutex() }
    private val contactUpdateLane = Mutex()
    private val contactCardLane = Mutex()
    private val roomOptionLane = Mutex()
    private val tileLanes = List(3) { Mutex() }
    // A feed of 9 live photos must not queue playback behind covers or delay the next post.
    private val imageCoverLane = Mutex()
    private val imagePlaybackLane = Mutex()
    private val accountRequestLanes = listOf(
        deviceListMutex, deviceSecurityMutex, approvalMutex, historyTrustMutex, imageCoverLane, imagePlaybackLane,
        profileMutex, adminStorageMutex, chatStorageMutex, chatBackupMutex, cloudUsageMutex, settingsBackupMutex, archiveMutex,
        presenceMutex, invitationProfileMutex, inboxEntryMutex, publishRegionMutex, memberFeaturesMutex, callLane,
        typingLane, readReceiptLane, invitationLane, groupDirectoryLane, roomOptionLane, presenceLookupMutex, assistancePresenceMutex,
        contactUpdateLane, contactCardLane, groupCreationLane, adminAppealAccessMutex, networkInspectionMutex, diagnosticRouteMutex, diagnosticFeedbackMutex,
    ) + groupInviteLanes + tileLanes + listOf(activityCountMutex, announcementMutex, unreadFlowMutex)
    private val momentsTransferMutex = Mutex()
    private val momentsVideoMutex = Mutex()
    private val momentsCoverMutex = Mutex()
    // A pending wake-up is cancelled with its SDK owner, never drained as an account operation.
    private val rinloPushMutex = Mutex()
    private val updateTransferMutex = Mutex()
    private val policyMutex = Mutex()
    private val runtimeMutex = Mutex()
    private var client: MatrixClient? = null
    private var sessionDatabase: TrixnityRoomDatabase? = null
    @Volatile private var directChat: MatrixDirectChat? = null
    private var unreadCounts: ChatUnreadCounts? = null
    private var engine: HttpClientEngine? = null
    private var ownerJob: Job? = null
    private var historyVerification: SessionHistoryVerification? = null
    private var bootstrap: SessionBootstrap? = null
    private var resourceAttempt: Any? = null
    private var ownsStore = false
    @Volatile private var ready = false
    private var closed = false

    /** Consumes the caller's mutable password, clearing it on success, failure, and cancellation. */
    suspend fun login(userId: String, password: CharArray): SessionIdentity = try {
        atOpenBoundary { attempt ->
            if (!userId.matches(Regex("@[^\\s:]+:[^\\s]+")) || password.isEmpty()) {
                throw MatrixSessionFailure(SessionStage.INPUT, SessionFailureReason.INVALID_INPUT)
            }
            open(attempt, SessionStage.PASSWORD_LOGIN) { engine ->
                val auth = MatrixClientAuthProviderData.classicLoginWithPassword(
                    baseUrl = endpoint,
                    identifier = IdentifierType.User(userId),
                    password = String(password),
                    initialDeviceDisplayName = "Rinlo Android",
                    refreshToken = true,
                    httpClientEngine = engine,
                    httpClientConfig = { passwordLoginTransport() },
                ).getOrThrow()
                IssuedSession(auth)
            }
        }
    } finally { password.fill('\u0000') }

    /** Only a previously verified local slot can supply a full identity for reauthentication. */
    suspend fun loginManaged(
        identifier: String, password: CharArray, code: CharArray? = null, reauthenticationAccount: String? = null,
    ): SessionIdentity = try {
        atOpenBoundary { attempt ->
            val account = ManagedLoginIdentifier(endpoint, identifier, reauthenticationAccount)
            checkLoginInput(password, code)
            open(attempt, SessionStage.PASSWORD_LOGIN) { engine ->
                loginAtManagedServer(account, engine, password, code)
            }
        }
    } finally {
        password.fill('\u0000')
        code?.fill('\u0000')
    }

    /** Consumes an explicit approved-code request through the normal encrypted Matrix bootstrap. */
    suspend fun loginWithTrustedDevice(
        request: TrustedDeviceLoginRequest, password: CharArray, code: CharArray,
    ): SessionIdentity = try {
        atOpenBoundary { attempt ->
            if (endpoint != Url(RINLO_SERVER_URL)) {
                throw MatrixSessionFailure(SessionStage.OWNERSHIP, SessionFailureReason.ORIGIN_MISMATCH)
            }
            requireTrustedPassword(password)
            requireTrustedCode(code)
            open(attempt, SessionStage.PASSWORD_LOGIN) { engine ->
                loginAtTrustedDeviceGateway(endpoint, engine, request, password, code)
            }
        }
    } finally {
        password.fill('\u0000')
        code.fill('\u0000')
    }

    /** Adopt a verified secondary login into this fresh namespace using the ordinary encrypted bootstrap. */
    suspend fun openAdditionalAccount(prepared: PreparedAdditionalAccount): SessionIdentity = prepared.adopt { receipt ->
        atOpenBoundary { attempt ->
            if (endpoint != Url(RINLO_SERVER_URL) || receipt.auth.baseUrl != endpoint) {
                throw MatrixSessionFailure(SessionStage.OWNERSHIP, SessionFailureReason.ORIGIN_MISMATCH)
            }
            val stage = if (prepared.registration != null) SessionStage.REGISTRATION else SessionStage.PASSWORD_LOGIN
            open(attempt, stage) { receipt }
        }
    }

    private fun checkLoginInput(password: CharArray, code: CharArray?) {
        if (password.isEmpty() || Character.codePointCount(password, 0, password.size) > 1024) {
            throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, SessionFailureReason.CREDENTIALS_REJECTED)
        }
        if (code != null && code.size !in 1..128) {
            throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, SessionFailureReason.TOTP_INVALID)
        }
    }

    /** Consumes both secret arrays. The same repository owns registration and the first sync. */
    suspend fun register(username: String, password: CharArray, inviteCode: CharArray): SessionIdentity = try {
        atOpenBoundary { attempt ->
            if (!registrationUsername.matches(username)) {
                throw MatrixSessionFailure(SessionStage.REGISTRATION, SessionFailureReason.INVALID_USERNAME)
            }
            if (password.isEmpty() || password.size > 4096) {
                throw MatrixSessionFailure(SessionStage.REGISTRATION, SessionFailureReason.PASSWORD_REJECTED)
            }
            if (inviteCode.size > MAX_REGISTRATION_CODE_LENGTH) {
                throw MatrixSessionFailure(SessionStage.REGISTRATION, SessionFailureReason.INVITE_REJECTED)
            }
            val code = String(inviteCode)
            if (!registrationToken.matches(code)) {
                throw MatrixSessionFailure(SessionStage.REGISTRATION, SessionFailureReason.INVITE_REJECTED)
            }
            open(attempt, SessionStage.REGISTRATION) { engine ->
                registerMatrixAccount(endpoint, engine, username, password, code)
            }
        }
    } finally {
        password.fill('\u0000')
        inviteCode.fill('\u0000')
    }

    /** The official gateway assigns the account and issues the very device this session opens. */
    suspend fun registerManaged(
        nickname: String, password: CharArray, inviteCode: CharArray, verificationTicket: CharArray,
    ): ManagedRegistrationResult = try {
        atOpenBoundary { attempt ->
            if (endpoint != Url(RINLO_SERVER_URL)) {
                throw MatrixSessionFailure(SessionStage.REGISTRATION, SessionFailureReason.ORIGIN_MISMATCH)
            }
            checkManagedRegistration(nickname, password, inviteCode, verificationTicket)
            var rank: Long? = null
            val identity = open(attempt, SessionStage.REGISTRATION) { engine ->
                registerAtManagedGateway(endpoint, engine, nickname, password, inviteCode.concatToString(),
                    verificationTicket.concatToString())
                    .also { rank = it.registrationRank }
            }
            ManagedRegistrationResult(identity, rank)
        }
    } finally {
        password.fill('\u0000')
        inviteCode.fill('\u0000')
        verificationTicket.fill('\u0000')
    }

    /** Loads SDK authentication and identity from the existing encrypted repository; no new login. */
    suspend fun resume(): SessionIdentity = atOpenBoundary { open(it) }

    /** Returns on terminal SDK authentication, including when subscribed after the event. */
    suspend fun awaitSessionInvalidation() {
        val guard = mutex.withLock {
            if (closed || !ready) throw MatrixSessionFailure(SessionStage.LIFECYCLE, SessionFailureReason.NOT_OPEN)
            checkNotNull(bootstrap)
        }
        guard.awaitInvalidation()
    }

    private suspend fun <T> atOpenBoundary(operation: suspend (Any) -> T): T {
        val attempt = Any()
        try {
            return withContext(Dispatchers.IO) { mutex.withLock { operation(attempt) } }
        } catch (cancelled: CancellationException) {
            // The IO block may have succeeded before prompt cancellation on the return dispatch.
            // A later call on this same instance must never be disposed by this old attempt.
            withContext(NonCancellable + Dispatchers.IO) {
                mutex.withLock {
                    if (resourceAttempt === attempt && !dispose()) {
                        throw MatrixSessionFailure(SessionStage.CLOSE, SessionFailureReason.OPERATION_FAILED)
                    }
                }
            }
            throw cancelled
        }
    }

    /** Starts the SDK sync owner. Return is not a claim that a response or message has arrived. */
    suspend fun startSync() = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkOpen()
            requireSilentSdkLogging()
            try { checkNotNull(client).startSync(Presence.OFFLINE) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (bootstrap?.isInvalidated == true) throw invalidatedSession()
                throw MatrixSessionFailure(SessionStage.SYNC_START, SessionFailureReason.OPERATION_FAILED)
            }
            catch (_: LinkageError) { throw MatrixSessionFailure(SessionStage.SYNC_START, SessionFailureReason.OPERATION_FAILED) }
        }
    }

    /** A restored local index is authoritative even offline. A new account starts without a cursor. */
    fun observeLocalRoomIndex(): Flow<Boolean> = flow {
        val sdk = mutex.withLock {
            checkOpen()
            checkNotNull(client)
        }
        val accounts = sdk.di.get<AccountStore>().getAccountAsFlow()
        if (accounts.first()?.syncBatchToken.isNullOrBlank()) {
            emit(false)
            accounts.first { !it?.syncBatchToken.isNullOrBlank() }
        }
        mutex.withLock { checkOpen(); check(client === sdk) }
        emit(true)
    }.flowOn(Dispatchers.IO)

    /** Wait for a committed SDK cursor without blocking profile requests or holding the session lock. */
    suspend fun awaitInitialSync(): Boolean = withContext(Dispatchers.IO) {
        val sdk = mutex.withLock {
            checkOpen()
            checkNotNull(client)
        }
        withTimeoutOrNull(60_000L) {
            sdk.syncState.first { it == SyncState.RUNNING }
            sdk.di.get<AccountStore>().getAccountAsFlow().first { !it?.syncBatchToken.isNullOrBlank() }
            mutex.withLock {
                checkOpen()
                client === sdk && sdk.syncState.value == SyncState.RUNNING
            }
        } ?: false
    }

    /** Observe the existing client's local account store only. Its initial persisted cursor
     * is a baseline, not evidence that this process has processed a new sync response. */
    fun committedSyncProgress(expected: SessionIdentity): Flow<Unit> = flow {
        val sdk = mutex.withLock {
            checkOpen()
            checkNotNull(client).also { check(SessionIdentity(it.userId.full, it.deviceId) == expected) }
        }
        sdk.di.get<AccountStore>().getAccountAsFlow().filterNotNull()
            .map { it.syncBatchToken }.distinctUntilChanged().drop(1)
            .collect { cursor ->
                if (cursor.isNullOrBlank()) missingSyncCursor()
                emit(Unit)
            }
    }.flowOn(Dispatchers.IO)

    /** An idle /sync may repeat the stored cursor. Require a new authenticated
     * response from this SDK and match its cursor without starting another poll. */
    suspend fun awaitForegroundSyncResponse(expected: SessionIdentity): Boolean = withContext(Dispatchers.IO) {
        val sdk = mutex.withLock { checkOpen(); checkNotNull(client) }
        if (SessionIdentity(sdk.userId.full, sdk.deviceId) != expected || sdk.syncState.value != SyncState.RUNNING) {
            return@withContext false
        }
        val clock = sdk.di.get<MessageRecallClock>()
        val previous = clock.syncHeadersAt
        val received = CompletableDeferred<String>()
        val unsubscribe = sdk.api.sync.subscribe(Priority.AFTER_DEFAULT) { sync ->
            val headers = clock.syncHeadersAt
            val next = sync.syncResponse.nextBatch
            if (headers != null && headers != previous && next.isNotBlank()) received.complete(next)
        }
        val cursor = try { received.await() } finally { unsubscribe() }
        sdk.di.get<AccountStore>().getAccountAsFlow().first { it?.syncBatchToken == cursor }
        mutex.withLock { client === sdk && !closed && bootstrap?.isInvalidated == false && sdk.syncState.value == SyncState.RUNNING }
    }

    /** The SDK long poll and its local notification index drive the same receiver.
     * Neither the cursor nor the response leaves the SDK layer. */
    fun notificationBatches(): Flow<Unit> = flow {
        val (sdk, unread) = mutex.withLock {
            checkOpen()
            val active = checkNotNull(client)
            val resume = !active.di.get<AccountStore>().getAccountAsFlow().first()?.syncBatchToken.isNullOrBlank()
            checkNotNull(directChat).beginNotificationWake(resume)
            active to checkNotNull(unreadCounts)
        }
        startSync()
        check(awaitInitialSync())
        val commits = sdk.di.get<AccountStore>().getAccountAsFlow()
            .map { it?.syncBatchToken }
            .distinctUntilChanged()
            .map { cursor ->
                if (cursor.isNullOrBlank()) missingSyncCursor()
                Unit
            }
        emitAll(unread.notificationBatches(commits))
    }.flowOn(Dispatchers.IO)

    // Only a terminal SDK auth event invalidates the login. An empty cursor by
    // itself must not retire the local binding or turn off the user's receiver.
    private suspend fun missingSyncCursor(): Nothing = mutex.withLock {
        checkOpen()
        throw MatrixSessionFailure(SessionStage.SYNC_START, SessionFailureReason.OPERATION_FAILED)
    }

    /** A cold owner may advance an existing sync cursor once while preserving its device identity. */
    suspend fun syncExistingSessionForWake(expected: SessionIdentity): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkOpen()
            requireSilentSdkLogging()
            val sdk = checkNotNull(client)
            if (SessionIdentity(sdk.userId.full, sdk.deviceId) != expected || sdk.syncState.value != SyncState.STOPPED) {
                return@withLock false
            }
            try {
                withTimeoutOrNull(WakeSyncTimeoutMillis) {
                    val accounts = sdk.di.get<AccountStore>().getAccountAsFlow()
                    if (accounts.first()?.syncBatchToken.isNullOrBlank()) return@withTimeoutOrNull false
                    checkNotNull(directChat).beginNotificationWake(cold = true)
                    val next = sdk.syncOnce(presence = Presence.OFFLINE, timeout = Duration.ZERO) {
                        it.syncResponse.nextBatch
                    }.getOrThrow()
                    if (next.isBlank()) return@withTimeoutOrNull false
                    // The SDK callback precedes the account-store write.
                    accounts.first { it?.syncBatchToken == next }
                    true
                } ?: false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (bootstrap?.isInvalidated == true) throw invalidatedSession()
                throw MatrixSessionFailure(SessionStage.SYNC_START, SessionFailureReason.OPERATION_FAILED)
            } catch (_: LinkageError) {
                throw MatrixSessionFailure(SessionStage.SYNC_START, SessionFailureReason.OPERATION_FAILED)
            }
        }
    }

    suspend fun nickname(): String? = withAccountApi(SessionStage.NICKNAME_PROFILE) { it.readNickname() }

    suspend fun memberFeatures(): io.github.kangqiovo.rinlo.chat.MemberFeatures =
        withAccountClient(SessionStage.NICKNAME_PROFILE, requestMutex = memberFeaturesMutex) {
            it.api.baseClient.fetchMemberFeatures(it.userId.full)
        }

    suspend fun inspectNetwork(): NetworkInspection =
        withDeviceClient(15_000L, networkInspectionMutex) { owner ->
            check(owner.baseUrl == Url(RINLO_SERVER_URL))
            owner.api.baseClient.readNetworkInspection(SessionIdentity(owner.userId.full, owner.deviceId))
        }

    suspend fun connectDiagnosticRoute(id: String, monitor: Boolean = false): DiagnosticRouteResult =
        withDeviceClient(7_000L, diagnosticRouteMutex) { owner ->
            check(owner.baseUrl == Url(RINLO_SERVER_URL))
            owner.api.baseClient.connectDiagnosticRoute(id, monitor)
        }

    suspend fun disconnectDiagnosticRoute(id: String) {
        withDeviceClient(3_000L, diagnosticRouteMutex) { owner ->
            check(owner.baseUrl == Url(RINLO_SERVER_URL))
            owner.api.baseClient.disconnectDiagnosticRoute(id)
        }
    }

    suspend fun submitIpCorrection(inspection: NetworkInspection, correct: Boolean, region: String, message: String) {
        val accepted = withDeviceClient(15_000L, diagnosticFeedbackMutex) { owner ->
            check(owner.baseUrl == Url(RINLO_SERVER_URL))
            owner.api.baseClient.reportNetworkInspection(
                SessionIdentity(owner.userId.full, owner.deviceId), inspection, correct, region, message,
            )
        }
        if (!accepted) throw NetworkInspectionExpiredException()
    }

    suspend fun submitDeviceFeedback(text: String) {
        withDeviceClient(15_000L, diagnosticFeedbackMutex) { owner ->
            check(owner.baseUrl == Url(RINLO_SERVER_URL))
            owner.api.baseClient.reportDeviceFeedback(text)
        }
    }

    suspend fun chatStorageUsage(): CloudStorageUsage =
        withAccountClient(SessionStage.REPOSITORY, requestMutex = cloudUsageMutex) { sdk ->
            sdk.api.baseClient.readCloudStorageUsage(sdk.userId.full)
        }

    suspend fun chatBackup(
        command: io.github.kangqiovo.rinlo.chat.BackupCommand,
        before: io.github.kangqiovo.rinlo.chat.BackupStatus?,
    ) = withAccountClient(SessionStage.REPOSITORY, requestMutex = chatBackupMutex) { sdk ->
        val status = sdk.cloudBackup(command, before)
        if (command == io.github.kangqiovo.rinlo.chat.BackupCommand.RESTORE) directChat?.historyRetries?.backupReady()
        status
    }

    suspend fun settingsBackup(encoded: String? = null, layout: Boolean = false): String? =
        withAccountClient(SessionStage.REPOSITORY, requestMutex = settingsBackupMutex) { sdk ->
            sdk.settingsBackupRequest(encoded, layout)
        }

    suspend fun inspectChatStorage(range: ChatCacheRange): ChatStoragePreview =
        withAccountClient(SessionStage.REPOSITORY, requestMutex = chatStorageMutex) { sdk ->
            val media = sdk.di.get<MediaStore>() as? CiphertextChatMediaStore ?: throw MediaUnavailable()
            val bytes = withContext(Dispatchers.IO) { store.accountDatabaseBytes() }
            media.inspect(range, bytes)
        }

    suspend fun clearChatStorage(preview: ChatStoragePreview, current: () -> Boolean): ChatStorageResult =
        withAccountClient(SessionStage.REPOSITORY, requestMutex = chatStorageMutex) { sdk ->
            val store = sdk.di.get<MediaStore>() as? CiphertextChatMediaStore ?: throw MediaUnavailable()
            store.clear(preview) { bootstrap?.isInvalidated != true && current() }
        }

    suspend fun archiveReceived(range: ChatCacheRange, pass: ReceivedArchivePass, current: () -> Boolean): ChatStorageResult =
        withAccountClient(SessionStage.REPOSITORY, requestMutex = archiveMutex) { sdk ->
            val media = sdk.di.get<MediaStore>() as? CiphertextChatMediaStore ?: throw MediaUnavailable()
            media.archive(range, { bootstrap?.isInvalidated != true && current() }, pass, sdk::canFetchArchive)
        }

    suspend fun setNickname(nickname: String): String = withAccountApi(SessionStage.NICKNAME_PROFILE) { it.writeNickname(nickname) }

    val contactDiscovery = io.github.kangqiovo.rinlo.chat.ContactDiscovery { enabled ->
        withAccountApi(SessionStage.NICKNAME_PROFILE) { it.emailSearchSetting(enabled) }
    }

    suspend fun verifiedEmailStatus(): VerifiedEmailStatus = withAccountApi(SessionStage.NICKNAME_PROFILE) { api ->
        api.readVerifiedEmailStatus()
    }

    /** Check the supplied mailbox against this live identity without creating a contact or device. */
    suspend fun matchesVerifiedLoginEmail(email: String): Boolean =
        withDeviceClient(10_000L) { owner ->
            owner.api.baseClient.matchesVerifiedLoginEmail(email, owner.userId)
        }

    suspend fun sendBindingEmailCode(email: String): EmailCodeChallenge = withAccountApi(SessionStage.NICKNAME_PROFILE) { api ->
        val normalized = normalizeContactEmail(email) ?: throw EmailVerificationFailure(EmailVerificationReason.InvalidEmail)
        api.sendEmailCode(normalized, requireAuth = true)
    }

    suspend fun bindVerifiedEmail(challengeId: String, code: CharArray) {
        try {
            withAccountApi(SessionStage.NICKNAME_PROFILE) { it.bindVerifiedEmail(challengeId, code) }
        } finally {
            code.fill('\u0000')
        }
    }

    suspend fun profileAvatar(userId: String): String? =
        withAvatar { it.location(userId) }

    suspend fun downloadProfileAvatar(location: String): ByteArray? =
        withAvatar { it.download(location) }

    suspend fun changeProfileAvatar(image: ByteArray?): String? = withAccountClient(SessionStage.NICKNAME_PROFILE) { client ->
        val avatar = MatrixProfileAvatar(client.api, client.userId)
        if (image == null) {
            avatar.clear()
            null
        } else {
            avatar.replace(image)
        }
    }

    private suspend fun <T> withAvatar(action: suspend (MatrixProfileAvatar) -> T): T = withContext(Dispatchers.IO) {
        val owner = mutex.withLock {
            checkOpen()
            requireSilentSdkLogging()
            checkNotNull(client)
        }
        withGatewayErrors(SessionStage.NICKNAME_PROFILE) { action(MatrixProfileAvatar(owner.api, owner.userId)) }
    }

    private suspend fun <T> withDeviceClient(
        timeoutMillis: Long, lane: Mutex = deviceSecurityMutex, action: suspend (MatrixClient) -> T,
    ): T = deviceExchange(timeoutMillis) {
        withAccountClient(SessionStage.DEVICE_MANAGEMENT, requestMutex = lane, action = action)
    }

    private suspend fun <T> withApprovalClient(
        expected: SessionIdentity, timeoutMillis: Long = 20_000L, action: suspend (MatrixClient) -> T,
    ): T = deviceExchange(timeoutMillis) {
        withOfficialAccountClient(expected, requestMutex = approvalMutex, action = action)
    }

    /**
     * Only for an explicit account switch. A completed local store can resume offline, and
     * startSync returns before the first response. Neither proves the saved login still works.
     * Use this SDK owner's normal authentication / refresh path before publishing the selection.
     */
    suspend fun confirmSavedLogin(expected: SessionIdentity) = deviceExchange(8_000L) {
        withOfficialAccountClient(expected) { owner ->
            val actual = owner.api.authentication.whoAmI().getOrThrow()
            if (actual.userId.full != expected.userId || actual.deviceId != expected.deviceId) {
                throw MatrixSessionFailure(SessionStage.OWNERSHIP, SessionFailureReason.ORIGIN_MISMATCH)
            }
        }
    }

    suspend fun devices(): List<SessionDevice> = withDeviceClient(12_000L, deviceListMutex) { owner ->
        val devices = owner.api.baseClient.listDevices()
        withTimeoutOrNull(3_000) {
            devices.map { device ->
                val trust = owner.key.getTrustLevel(owner.userId, device.id).first()
                device.copy(verified = trust is DeviceTrustLevel.CrossSigned && trust.verified)
            }
        } ?: devices
    }

    suspend fun revokeDevice(deviceId: String, password: CharArray): Boolean = try {
        withDeviceClient(20_000L, deviceListMutex) { it.api.baseClient.revokeLoginDevice(deviceId, password) }
    } finally { password.fill('\u0000') }

    suspend fun confirmCurrentPassword(password: CharArray): Boolean = try {
        withDeviceClient(15_000L) { it.api.baseClient.confirmDevicePassword(password) }
    } finally { password.fill('\u0000') }

    /** Native logout revokes only this device. Retain the encrypted state and permanently retire this namespace. */
    suspend fun signOutCurrentDevice() = withContext(Dispatchers.IO) {
        mutex.withLock {
            checkOpen()
            withAccountRequestsDrained {
                requireSilentSdkLogging()
                withGatewayErrors(SessionStage.DEVICE_MANAGEMENT) {
                    checkNotNull(client).api.authentication.logout().getOrThrow()
                    announcementBodies.clear()
                    inboxBodies.clear()
                    checkNotNull(bootstrap).retireAfterLogout()
                }
            }
        }
    }

    suspend fun totpEnabled(): Boolean =
        withDeviceClient(10_000L) { it.api.baseClient.readTotpEnabled() }

    suspend fun beginTotp(password: CharArray): CharArray = try {
        withDeviceClient(20_000L) { it.api.baseClient.beginTotpEnrollment(password) }
    } finally { password.fill('\u0000') }

    suspend fun enableTotp(code: CharArray): List<CharArray> = try {
        withDeviceClient(20_000L) { it.api.baseClient.enableTotpEnrollment(code) }
    } finally { code.fill('\u0000') }

    suspend fun disableTotp(password: CharArray, code: CharArray) {
        try { withDeviceClient(20_000L) { it.api.baseClient.disableTotpEnrollment(password, code) } }
        finally {
            password.fill('\u0000')
            code.fill('\u0000')
        }
    }

    suspend fun deleteOwnAccount(
        expected: SessionIdentity, confirmation: String, password: CharArray, code: CharArray?,
    ): AccountDeletionResult = try {
        withOfficialAccountClient(expected, acceptRevokedReceipt = { it == AccountDeletionResult.Deleted }) { owner ->
            owner.api.baseClient.deleteCurrentAccount(expected.userId, confirmation, password, code)
        }
    } finally {
        password.fill('\u0000')
        code?.fill('\u0000')
    }

    suspend fun trustedDeviceStatus(expected: SessionIdentity): TrustedDeviceStatus =
        withApprovalClient(expected, 8_000L) { it.api.baseClient.readTrustedDeviceStatus() }

    suspend fun pendingTrustedDevice(expected: SessionIdentity): TrustedDevicePending? =
        withApprovalClient(expected, 6_000L) { it.api.baseClient.readPendingTrustedDevice() }

    suspend fun decideSessionLogin(
        expected: SessionIdentity, challengeId: String, approve: Boolean,
    ): TrustedDeviceApprovedCode? = withApprovalClient(expected) {
        it.api.baseClient.decideSessionLogin(challengeId, approve)
    }

    suspend fun enrollTrustedDevice(
        expected: SessionIdentity, attemptId: java.util.UUID, publicKey: ByteArray,
        password: CharArray, totp: CharArray,
    ): TrustedDeviceProofChallenge = try {
        withApprovalClient(expected) {
            it.api.baseClient.enrollTrustedDevice(attemptId, publicKey, password, totp)
        }
    } finally {
        password.fill('\u0000')
        totp.fill('\u0000')
    }

    suspend fun activateTrustedDevice(
        expected: SessionIdentity, attemptId: java.util.UUID, nonce: ByteArray, signature: ByteArray,
    ): TrustedDeviceBinding = try {
        withApprovalClient(expected) {
            it.api.baseClient.activateTrustedDevice(attemptId, nonce, signature).also { binding ->
                check(binding.deviceId == expected.deviceId)
            }
        }
    } finally {
        signature.fill(0)
    }

    suspend fun requestTrustedDeviceProof(
        expected: SessionIdentity, generation: String, challengeId: String, decision: TrustedDeviceDecision,
    ): TrustedDeviceProofChallenge = withApprovalClient(expected) {
        it.api.baseClient.requestTrustedDeviceProof(generation, challengeId, decision)
    }

    suspend fun decideTrustedDeviceProof(
        expected: SessionIdentity, generation: String, challengeId: String, decision: TrustedDeviceDecision,
        nonce: ByteArray, signature: ByteArray,
    ): TrustedDeviceApprovedCode? = try {
        withApprovalClient(expected) {
            it.api.baseClient.decideTrustedDeviceProof(generation, challengeId, decision, nonce, signature)
        }
    } finally {
        signature.fill(0)
    }

    suspend fun revokeTrustedDevice(
        expected: SessionIdentity, generation: String, password: CharArray, totp: CharArray,
    ): Boolean = try {
        withApprovalClient(expected) { it.api.baseClient.revokeTrustedDevice(generation, password, totp) }
    } finally {
        password.fill('\u0000')
        totp.fill('\u0000')
    }

    suspend fun historyVerification(): SessionHistoryVerification = mutex.withLock {
        checkOpen()
        historyVerification ?: SessionHistoryVerification(
            checkNotNull(client), checkNotNull(ownerJob), checkNotNull(directChat).historyRetries::backupReady,
        ).also {
            historyVerification = it
        }
    }

    suspend fun currentDeviceTrust(): CurrentDeviceTrust =
        withDeviceClient(28_000L, historyTrustMutex) { it.currentTrustStatus() }

    suspend fun backupUsesPhrase(): Boolean = withDeviceClient(3_000L, historyTrustMutex) { it.backupUsesPhrase() }

    suspend fun waitForRinloPush(cursor: String): RinloPushSignal =
        withTransferApi(rinloPushMutex, null) { it.waitForRinloPush(cursor) }

    suspend fun pushBinding(expected: SessionIdentity): ManagedPushBinding? =
        withOfficialAccountClient(expected) { it.api.baseClient.managedPushBinding() }

    suspend fun bindPush(
        expected: SessionIdentity, providerToken: CharArray, matrix: Boolean, moments: Boolean, previousGeneration: String?,
    ): ManagedPushBinding = try {
        withOfficialAccountClient(expected) {
            it.api.baseClient.bindManagedPush(providerToken, matrix, moments, previousGeneration, appContext.packageName)
        }
    } finally {
        providerToken.fill('\u0000')
    }

    suspend fun revokePush(expected: SessionIdentity, generation: String): Boolean =
        withOfficialAccountClient(expected) { it.api.baseClient.revokeManagedPush(generation) }

    suspend fun changeMatrixPusher(
        expected: SessionIdentity, binding: ManagedPushBinding, languageTag: String?,
    ): MatrixPusherChange = withOfficialAccountClient(expected) { owner ->
        val updates = MatrixPusherUpdates.forSdk(owner) {
            owner === client && ready && bootstrap?.isInvalidated != true
        }
        val pusher = MatrixPusherBinding(expected, binding.pushKey)
        if (languageTag == null) updates.remove(pusher) else updates.install(pusher, languageTag)
    }

    private suspend fun <T> withOfficialAccountClient(
        expected: SessionIdentity,
        acceptRevokedReceipt: (T) -> Boolean = { false },
        requestMutex: Mutex = profileMutex,
        action: suspend (MatrixClient) -> T,
    ): T = withAccountClient(SessionStage.DEVICE_MANAGEMENT, acceptRevokedReceipt, requestMutex) { owner ->
            if (owner.baseUrl != Url(RINLO_SERVER_URL)) {
                throw MatrixSessionFailure(SessionStage.OWNERSHIP, SessionFailureReason.ORIGIN_MISMATCH)
            }
            if (SessionIdentity(owner.userId.full, owner.deviceId) != expected) {
                throw MatrixSessionFailure(SessionStage.OWNERSHIP, SessionFailureReason.CREDENTIALS_REJECTED)
            }
            action(owner)
        }

    val supportsMapRelay: Boolean get() = endpoint == Url(RINLO_SERVER_URL)

    suspend fun mapTile(expected: SessionIdentity, zoom: Int, x: Int, y: Int): ByteArray? =
        withOfficialAccountClient(expected, requestMutex = tileLanes[(x xor y).mod(tileLanes.size)]) {
            it.api.baseClient.mapTileRequest(zoom, x, y, appContext.cacheDir)
        }

    private suspend fun momentDraftStorage(userId: String) = mutex.withLock {
        check(userId.isNotBlank() && client?.userId?.full == userId)
        checkNotNull(availableChat().timings)
    }

    suspend fun readMomentDrafts(userId: String) = withContext(Dispatchers.IO) {
        momentDraftStorage(userId).readMomentDrafts(userId)
    }

    suspend fun writeMomentDraft(userId: String, source: String, body: String?) = withContext(Dispatchers.IO) {
        momentDraftStorage(userId).writeMomentDraft(userId, source, body)
    }

    suspend fun discardDamagedMomentDraft(userId: String, source: String, expected: String): Boolean =
        withContext(Dispatchers.IO) {
            // Keep disposal and account changes behind the same lock through the conditional delete.
            mutex.withLock {
                if (userId.isBlank() || client?.userId?.full != userId || !ready || closed ||
                    bootstrap?.isInvalidated == true) return@withLock false
                availableChat().timings?.discardDamagedMomentDraft(userId, source, expected) == true
            }
        }

    suspend fun openingMomentsActivity(): MomentsResponse = withAccountClient(
        SessionStage.NICKNAME_PROFILE, requestMutex = inboxEntryMutex,
    ) {
        it.api.baseClient.momentsGatewayRequest(listOf("activity"), emptyMap(), null, null, false)
    }

    suspend fun momentsRequest(
        segments: List<String>,
        query: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        image: ByteArray? = null,
        download: Boolean = false,
        coverOnly: Boolean = false,
    ): MomentsResponse {
        // Snapshot the route before waiting, so the request cannot change lanes in flight.
        val path = segments.toList()
        val parameters = query.toMap()
        val lane = when {
            download -> if (coverOnly) imageCoverLane else imagePlaybackLane
            path == listOf("publish-region") && parameters.isEmpty() &&
                jsonBody == null && image == null && !download -> publishRegionMutex
            path == listOf("presence", "lookup") -> presenceLookupMutex
            path == listOf("presence", "assistance") -> assistancePresenceMutex
            path.firstOrNull() == "presence" -> presenceMutex
            path == listOf("activity", "count") && parameters.isEmpty() &&
                jsonBody == null && image == null && !download -> activityCountMutex
            else -> profileMutex
        }
        return withAccountClient(SessionStage.NICKNAME_PROFILE, requestMutex = lane) {
            it.api.baseClient.momentsGatewayRequest(path, parameters, jsonBody, image, download, coverOnly)
        }
    }

    suspend fun uploadMomentsMedia(
        mime: String,
        size: Long,
        openSource: () -> InputStream,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        banner: Boolean = false,
    ): MomentsResponse {
        // The session transfer runs in its own lifetime. Carry only the caller's pause control.
        val control = kotlinx.coroutines.currentCoroutineContext()[MomentUploadControl]
        return withMomentsTransferApi { api ->
            withContext(control ?: kotlin.coroutines.EmptyCoroutineContext) {
                api.uploadMomentsMediaStream(mime, size, openSource, onProgress, banner)
            }
        }
    }

    /** Range reads must not queue behind a whole-video upload/export or a profile edit. */
    suspend fun readMomentsVideoRange(id: String, total: Long, offset: Long, size: Int, cover: Boolean = false): ByteArray =
        withTransferApi(if (cover) momentsCoverMutex else momentsVideoMutex, null) {
            it.momentVideoRange(id, total, offset, size)
        }

    /** The caller supplies a new file path inside its protected media directory. */
    suspend fun downloadMomentsMedia(
        id: String,
        expectedMime: String?,
        expectedSize: Long?,
        destination: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Int = transferMomentsMedia(id, expectedMime, expectedSize, destination, onProgress, export = false).status

    suspend fun exportMomentsMedia(
        id: String,
        expectedMime: String?,
        expectedSize: Long?,
        destination: File,
    ): MomentsMediaTransfer = transferMomentsMedia(id, expectedMime, expectedSize, destination, { _, _ -> }, export = true)

    private suspend fun transferMomentsMedia(
        id: String,
        expectedMime: String?,
        expectedSize: Long?,
        destination: File,
        onProgress: (Long, Long) -> Unit,
        export: Boolean,
    ): MomentsMediaTransfer {
        var completed = false
        try {
            return withMomentsTransferApi { api ->
                api.downloadMomentsMediaStream(id, expectedMime, expectedSize, destination, onProgress, export)
                    .also { completed = it.status in 200..299 }
            }
        } catch (failure: Throwable) {
            if (completed) withContext(NonCancellable + Dispatchers.IO) { destination.delete() }
            throw failure
        }
    }

    suspend fun debugRuntimeArchive(
        expected: SessionIdentity, path: String, size: Long, offset: Long,
        receive: suspend (java.io.InputStream, Long) -> Unit,
    ) = withTransferApi(runtimeMutex, expected) { it.debugRuntimeArchive(path, size, offset, receive) }

    suspend fun debugServicePolicy(expected: SessionIdentity): String =
        withTransferApi(policyMutex, expected) { it.debugAvailability() }

    suspend fun androidReleaseStatus(expected: SessionIdentity): AndroidReleaseStatus =
        withTransferApi(updateTransferMutex, expected) { it.androidReleaseStatus() }

    suspend fun androidReleasePage(expected: SessionIdentity, origin: AndroidReleaseOrigin?, page: Int): AndroidReleasePage =
        withTransferApi(updateTransferMutex, expected) { it.androidReleases(origin, page) }

    suspend fun downloadAndroidRelease(
        expected: SessionIdentity, asset: AndroidReleaseAsset, source: AndroidDownloadSource,
        destination: java.io.OutputStream, onSource: (AndroidDownloadSource) -> Unit = {}, progress: (Long) -> Unit,
    ): Boolean = withTransferApi(updateTransferMutex, expected) {
        it.androidApk(asset, source, destination, onSource, progress)
    }

    private suspend fun <T> withMomentsTransferApi(action: suspend (MatrixClientServerApiBaseClient) -> T): T =
        withTransferApi(momentsTransferMutex, null, action)

    private suspend fun <T> withTransferApi(
        lane: Mutex, expected: SessionIdentity?, action: suspend (MatrixClientServerApiBaseClient) -> T,
    ): T {
        val (owner, lifetime) = mutex.withLock {
            checkOpen()
            checkNotNull(client) to checkNotNull(ownerJob)
        }
        // Long-lived media traffic must stay isolated from profile/settings and the SDK's chat sync.
        val transfer = CoroutineScope(Dispatchers.IO + lifetime).async {
            lane.withLock {
                mutex.withLock {
                    if (expected != null) {
                        check(owner.baseUrl == Url(RINLO_SERVER_URL))
                        check(SessionIdentity(owner.userId.full, owner.deviceId) == expected)
                    }
                    checkOpen()
                    check(client === owner)
                    requireSilentSdkLogging()
                }
                val result = withGatewayErrors(SessionStage.NICKNAME_PROFILE) { action(owner.api.baseClient) }
                mutex.withLock {
                    checkOpen()
                    check(client === owner)
                }
                result
            }
        }
        return try {
            transfer.await()
        } finally {
            withContext(NonCancellable) { transfer.cancelAndJoin() }
        }
    }

    suspend fun inboxBannerPage(cursor: String?): ManagedAnnouncementPage =
        withAccountClient(SessionStage.NICKNAME_PROFILE, requestMutex = announcementMutex) {
            it.api.baseClient.activeAnnouncementPage(cursor, inboxBodies, inbox = true)
        }

    suspend fun activeAnnouncementPage(cursor: String?): ManagedAnnouncementPage =
        withAccountClient(SessionStage.NICKNAME_PROFILE, requestMutex = announcementMutex) {
            it.api.baseClient.activeAnnouncementPage(cursor, announcementBodies)
        }

    suspend fun <T> administer(expected: SessionIdentity, operation: suspend (RinloAdminApi) -> T): T =
        withAdminApi(expected, profileMutex, operation)

    /** Reacquire the current session per request so a human approval never blocks sign-out or sync. */
    suspend fun <T> administerWithApproval(
        expected: SessionIdentity,
        waiting: (io.github.kangqiovo.rinlo.admin.AdminWaiting?) -> Unit,
        operation: suspend (RinloAdminApi) -> T,
    ): T {
        val api = RinloAdminApi(expected.userId, waiting) { request ->
            withOfficialAccountClient(expected) { owner -> request(owner.api.baseClient) }
        }
        return try {
            operation(api)
        } finally {
            api.finish()
        }
    }

    suspend fun readAdminStorage(expected: SessionIdentity): AdminStorageSample =
        withAdminApi(expected, adminStorageMutex) { it.liveStorage() }

    /** Check the current role and pending counters without requesting any appeal content. */
    suspend fun readAdminAppealAccess(expected: SessionIdentity): AdminAccess =
        withAdminApi(expected, adminAppealAccessMutex) { it.access() }

    suspend fun probeAdminService(expected: SessionIdentity, service: AdminService): AdminProbeResult =
        withAdminApi(expected, adminStorageMutex) { it.probeService(service) }

    private suspend fun <T> withAdminApi(
        expected: SessionIdentity, requestMutex: Mutex, operation: suspend (RinloAdminApi) -> T,
    ): T =
        withOfficialAccountClient(expected, requestMutex = requestMutex) { owner ->
            val api = RinloAdminApi(owner.api.baseClient, expected.userId)
            try {
                operation(api)
            } finally {
                api.finish()
            }
        }

    suspend fun chatNotificationCounts(): Flow<Map<String, Int>> =
        chatNotificationSnapshots().map { it.counts }.distinctUntilChanged()

    suspend fun chatNotificationSnapshots(): Flow<ChatNoticeSnapshot> =
        withAccountClient(SessionStage.SYNC_START, requestMutex = unreadFlowMutex) { checkNotNull(unreadCounts).snapshots }

    suspend fun backgroundNotices(chat: Boolean, contacts: Boolean): MatrixWakeSnapshot =
        withAccountClient(SessionStage.SYNC_START) {
            val counts = if (chat) checkNotNull(unreadCounts).snapshot()
                else ChatNoticeSnapshot(emptyMap(), indexLoaded = true)
            checkNotNull(directChat).notificationSnapshot(chat, contacts, counts)
        }

    fun newRecoveryKey(): CharArray = generateDeviceRecoveryKey()

    suspend fun initializeDeviceTrust(recoveryKey: CharArray, password: CharArray, usePhrase: Boolean = false) {
        try {
            withDeviceClient(62_000L, historyTrustMutex) {
                val retries = checkNotNull(directChat).historyRetries
                it.setupOwnTrust(recoveryKey, password, ::diagnostic, usePhrase)
                retries.backupReady()
            }
        } finally {
            recoveryKey.fill('\u0000')
            password.fill('\u0000')
        }
    }

    suspend fun verifyCurrentDevice(recoveryKey: CharArray, usePhrase: Boolean = false) {
        try {
            withDeviceClient(62_000L, historyTrustMutex) {
                val retries = checkNotNull(directChat).historyRetries
                it.recoverOwnTrust(recoveryKey, usePhrase)
                retries.backupReady()
            }
        } finally { recoveryKey.fill('\u0000') }
    }

    private suspend fun <T> withAccountApi(stage: SessionStage, action: suspend (MatrixClientServerApiBaseClient) -> T): T =
        withAccountClient(stage) { action(it.api.baseClient) }

    // Callers hold the session mutex so no lane can admit a new owner during a transition.
    private suspend fun <T> withAccountRequestsDrained(index: Int = 0, action: suspend () -> T): T =
        if (index == accountRequestLanes.size) action()
        else accountRequestLanes[index].withLock { withAccountRequestsDrained(index + 1, action) }

    private suspend fun <T> withAccountClient(
        stage: SessionStage,
        acceptRevokedReceipt: (T) -> Boolean = { false },
        requestMutex: Mutex = profileMutex,
        action: suspend (MatrixClient) -> T,
    ): T =
        withContext(Dispatchers.IO) {
            val owner = mutex.withLock {
                checkOpen()
                checkNotNull(client)
            }
            // Chat can continue during a profile request. Disposal waits before closing its SDK owner.
            requestMutex.withLock {
                if (!ready || owner !== client) {
                    throw MatrixSessionFailure(SessionStage.LIFECYCLE, SessionFailureReason.NOT_OPEN)
                }
                requireSilentSdkLogging()
                if (bootstrap?.isInvalidated == true) throw invalidatedSession()
                try {
                    val result = withGatewayErrors(stage) { action(owner) }
                    // A confirmed account deletion itself revokes the session used to request it.
                    if (bootstrap?.isInvalidated == true && !acceptRevokedReceipt(result)) throw invalidatedSession()
                    result
                } catch (failure: MatrixSessionFailure) {
                    if (bootstrap?.isInvalidated == true) throw invalidatedSession()
                    throw failure
                }
            }
        }

    suspend fun loadCallTurn(expected: SessionIdentity): RinloTurn? =
        withOfficialAccountClient(expected, requestMutex = callLane) { it.api.baseClient.requestCallTurn() }

    fun recordCallEnd(roomId: String, peerId: String, callId: String, durationSeconds: Long, interrupted: Boolean) {
        directChat?.timings?.record(roomId, peerId, callId, durationSeconds, interrupted)
    }

    fun observeCallMoves(): Flow<CallDeviceDelivery> = observeChat { it.groupTransport.moves }

    suspend fun sendCallMove(room: String, recipients: Map<String, String?>, move: CallDeviceMove): Boolean =
        withForwardingOwner(fallback = false, ownerLost = false) {
            it.groupTransport.move(room, recipients, move)
        }

    fun observeGroupPackets(): Flow<GroupPacket> = observeChat { it.groupTransport.incoming }

    /** An existing ring needs fresh membership and mute settings even on an empty sync.
     * Skip message previews and leave the one-shot Olm packets untouched during lookup. */
    suspend fun groupInvitationRooms(ringing: Boolean): List<DirectRoom>? {
        if (!ringing && !mutex.withLock { availableChat() }.groupTransport.hasPendingInvitations()) return null
        return observeReviewRooms().first()
    }

    suspend fun drainGroupInvitations(): List<GroupPacket> =
        mutex.withLock { availableChat() }.groupTransport.drainInvitations()

    suspend fun sendGroupPacket(
        roomId: String, targets: Map<String, String?>, payload: String, wakeUsers: Set<String> = emptySet(),
    ): Boolean = withForwardingOwner(fallback = false, ownerLost = false) {
        it.groupTransport.send(roomId, targets, payload, wakeUsers)
    }

    fun observeCallSignals(): Flow<RinloCallEnvelope> = observeChat { it.calls.observe() }

    suspend fun recentMissedCalls(): List<RinloCallEnvelope> = withContext(Dispatchers.IO) {
        val active = mutex.withLock { availableChat() }
        active.calls.missed()
    }

    suspend fun pendingCall(): RinloCallEnvelope? = withContext(Dispatchers.IO) {
        val active = mutex.withLock { availableChat() }
        active.calls.outstanding().firstOrNull { it.signal.type == "offer" && it.remainingMillis() > 0L }
    }

    suspend fun sendCallSignal(roomId: String, peerId: String, signal: RinloCallSignal): Boolean =
        withAccountClient(SessionStage.SYNC_START, requestMutex = callLane) {
            checkNotNull(directChat).calls.send(de.connect2x.trixnity.core.model.RoomId(roomId), peerId, signal)
        }

    fun observeDirectRooms(): Flow<List<DirectRoom>> = observeChat(MatrixDirectChat::rooms)

    /** Only the active inbox may request backup keys for visible, locked previews. */
    fun observeDirectRooms(visiblePreviews: Flow<Set<String>>): Flow<List<DirectRoom>> =
        observeChat { it.rooms(visiblePreviews) }

    /** Watch membership, roles and mute changes without decrypting timeline previews. */
    fun observeReviewRooms(): Flow<List<DirectRoom>> = observeChat(MatrixDirectChat::reviewRooms)

    /** Refresh one visible incoming DM invitation without mutating the SDK's stripped room state. */
    suspend fun refreshInvitationProfile(room: DirectRoom): DirectRoom = try {
        withAccountClient(SessionStage.NICKNAME_PROFILE, requestMutex = invitationProfileMutex) { owner ->
            val chat = directChat ?: return@withAccountClient room
            withTimeoutOrNull(3_000L) {
                MatrixProfileAvatar(owner.api, owner.userId).invitationProfile(room, chat::currentInvitation)
            } ?: room
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        room
    }

    fun observeMessageRedactions(roomId: String): Flow<String> = observeChat { it.messageRedactions(roomId) }

    fun observeInboxRedactions(): Flow<Pair<String, String>> = observeChat(MatrixDirectChat::inboxRedactions)

    fun observeIncomingVoices(): Flow<IncomingVoiceUpdate> = observeChat(MatrixDirectChat::incomingVoices)

    suspend fun reportMessage(roomId: String, eventId: String, category: ReportCategory): ReportOutcome =
        changeChat { it.reportMessage(roomId, eventId, category) }

    suspend fun recallMessage(roomId: String, eventId: String): Boolean = changeChat { it.recallMessage(roomId, eventId) }

    fun observeRecallSelection(roomId: String, eventIds: Set<String>) = observeChat { it.observeRecallSelection(roomId, eventIds) }

    suspend fun recallSelectedMessage(roomId: String, eventId: String) = changeChat { it.recallSelectedMessage(roomId, eventId) }

    fun observeContactInvitationDecisions() = observeChat(MatrixDirectChat::contactInvitationDecisions)

    fun pendingContactDecision(id: String) = directChat?.pendingContactDecision(id) == true

    /** A verified handoff is not complete until the foreground publisher handles it. */
    suspend fun confirmContactDecisions(ids: Set<String>) = withContext(Dispatchers.IO + NonCancellable) {
        mutex.withLock { directChat?.confirmContactDecisions(ids) == true }
    }

    fun observeContactUpdates() = observeChat(MatrixDirectChat::contactUpdates)

    suspend fun shareableCards(contactIds: Set<String>, administrator: Boolean): List<ShareableCard> {
        val contacts = contactIds.toSet()
        return withAccountClient(SessionStage.SYNC_START, requestMutex = contactCardLane) { owner ->
            if (administrator) check(owner.baseUrl == Url(RINLO_SERVER_URL))
            owner.shareableCards(contacts, administrator)
        }
    }

    suspend fun refreshAdminUpdates() = withAccountClient(SessionStage.SYNC_START, requestMutex = contactUpdateLane) { owner ->
        val chat = availableChat()
        val ids = chat.contactUpdates().first().mapNotNull {
            it.id.takeIf { id -> id.startsWith("app-admin-") }?.substringAfterLast('-')?.toLongOrNull()
        }.sorted()
        val contiguous = mutableSetOf<String>()
        for (id in ids) {
            if (id != contiguous.size + 1L) break
            contiguous.add("app-admin-$id")
        }
        collectAdminUpdates(contiguous, { cursor ->
            owner.api.baseClient.loadAdminUpdates(owner.userId.full, cursor)
        }, chat::recordAdminUpdates)
    }

    suspend fun markContactUpdatesRead(ids: Set<String>) =
        chatRequest(contactUpdateLane) { it.markContactUpdatesRead(ids) }

    suspend fun recordAdminUpdates(events: List<io.github.kangqiovo.rinlo.chat.ContactUpdate>) =
        chatRequest(contactUpdateLane) { it.recordAdminUpdates(events) }

    suspend fun pauseContactInvitationDecisions() = withContext(Dispatchers.IO) {
        mutex.withLock { directChat?.pauseContactInvitationDecisions() }
        Unit
    }

    suspend fun setDirectRoomOption(
        roomId: String,
        option: DirectRoomOption,
        enabled: Boolean,
    ) = chatRequest(roomOptionLane) { it.setRoomOption(roomId, option, enabled) }

    suspend fun changeLocalHistory(roomId: String, restore: Boolean, selected: () -> Boolean): Boolean =
        chatRequest(roomOptionLane) { it.changeLocalHistory(roomId, restore, selected) }

    val groupModeration = object : io.github.kangqiovo.rinlo.chat.GroupModeration {
        override val lifecycle = io.github.kangqiovo.rinlo.chat.GroupLifecycle { expected, roomId, change ->
            withAccountClient(SessionStage.SYNC_START, requestMutex = groupDirectoryLane) {
                check(it.userId.full == expected)
                it.changeGroupOwner(roomId, change)
            }
        }

        override val files = object : io.github.kangqiovo.rinlo.chat.GroupFilePolicy {
            override suspend fun read(roomId: String) =
                withAccountClient(SessionStage.SYNC_START, requestMutex = groupDirectoryLane) {
                    it.groupFileAccess(de.connect2x.trixnity.core.model.RoomId(roomId))
                }

            override suspend fun setMemberUploads(roomId: String, allowed: Boolean) {
                withAccountClient(SessionStage.SYNC_START, requestMutex = groupDirectoryLane) {
                    it.setGroupFileUploads(roomId, allowed)
                }
            }
        }

        override val invitations = io.github.kangqiovo.rinlo.chat.GroupInviteSender { ownId, room, contact, user ->
            chatRequest(groupInviteLanes[user.hashCode() and 1]) {
                it.inviteCurrentContact(ownId, room, contact, user)
            }
        }

        override suspend fun setAdmin(roomId: String, userId: String, admin: Boolean) {
            withAccountClient(SessionStage.SYNC_START, requestMutex = groupDirectoryLane) {
                it.setGroupAdmin(roomId, userId, admin)
            }
        }

        override suspend fun muteMembers(roomId: String, muted: Boolean) {
            withAccountClient(SessionStage.SYNC_START, requestMutex = groupDirectoryLane) {
                it.setGroupMembersMuted(roomId, muted)
            }
        }

        override suspend fun muteMember(roomId: String, userId: String, muted: Boolean) {
            withAccountClient(SessionStage.SYNC_START, requestMutex = groupDirectoryLane) {
                it.setGroupMemberMuted(roomId, userId, muted)
            }
        }
    }

    val groupDirectory: io.github.kangqiovo.rinlo.chat.GroupDirectory = GroupDirectoryGateway { op, payload ->
        withAccountClient(SessionStage.SYNC_START, requestMutex = groupDirectoryLane) { owner ->
            owner.userId to owner.api.baseClient.groupPost(op, payload)
        }
    }

    fun observeGroupMembers(roomId: String): Flow<GroupRoster?> = observeChat { it.groupRoster(roomId) }

    fun observeGroupHistory(roomId: String): Flow<io.github.kangqiovo.rinlo.chat.GroupHistoryState> =
        observeChat { it.groupHistory(roomId) }

    fun requestGroupHistory(roomId: String) {
        if (ready) directChat?.requestGroupHistory(roomId)
    }

    fun historyFileDetails(
        roomId: String, eventId: String, forwardedEntry: Int? = null, retainForPicker: Boolean = false,
    ): ChatFileDetails? = if (ready) directChat?.historyFileDetails(roomId, eventId, forwardedEntry, retainForPicker) else null

    fun observeDirectTimeline(roomId: String, limit: Int = 40): Flow<DirectTimeline> =
        observeChat { it.timeline(roomId, limit) }

    fun observeForwardedRecord(roomId: String, eventId: String): Flow<ForwardedRecord?> =
        observeChat { it.observeForwardedRecord(roomId, eventId) }.catch { emit(null) }

    suspend fun readForwardedRecord(roomId: String, eventId: String): ForwardedRecord? =
        withForwardingOwner(fallback = null, ownerLost = null) { it.readForwardedRecord(roomId, eventId) }

    /** Streams only the exact selected entry after authorizing the parent event in this room. */
    suspend fun copyForwardedRecordMedia(
        roomId: String,
        eventId: String,
        entryIndex: Int,
        openDestination: () -> OutputStream?,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): Boolean = withForwardingOwner(fallback = false, ownerLost = false, timeoutMillis = ChatFileTransferTimeoutMillis) {
        it.copyForwardedRecordMedia(roomId, eventId, entryIndex, openDestination, onProgress)
    }

    // Session-owned, local only. Freeze the cutoff once per room opening so an
    // active reader never loses a message as it passes the retention boundary.
    @Volatile private var recentDays: Int? = null

    fun selectArchiveWindow(window: io.github.kangqiovo.rinlo.chat.ArchiveWindow) {
        recentDays = window.range?.days
    }

    fun observeDirectHistoryWindow(
        roomId: String,
        actions: Flow<io.github.kangqiovo.rinlo.chat.DirectHistoryAction>,
        followsLatest: kotlinx.coroutines.flow.StateFlow<Boolean>,
        visibleConnection: kotlinx.coroutines.flow.StateFlow<Boolean?>? = null,
    ): Flow<DirectTimeline> {
        val since = recentDays?.let { System.currentTimeMillis() - it * 86_400_000L }
        return observeChat { it.historyWindow(roomId, actions, followsLatest, since, visibleConnection) }
    }

    fun searchLocalDirectHistory(roomId: String, query: String, after: String?) =
        searchDirectHistory(roomId, ChatHistoryQuery(query), after) { false }

    fun searchDirectHistory(
        roomId: String, query: ChatHistoryQuery, after: String?, inbox: Boolean = false, allowedLink: (String) -> Boolean,
    ) = observeChat { it.searchHistory(roomId, query, after, allowedLink, inbox) }

    fun searchArchivedInbox(
        room: String, query: ChatHistoryQuery, after: String?,
    ): Flow<ChatHistorySearchPage> = observeChat { it.searchArchivedInbox(room, query, after) }

    fun observeDirectTyping(roomId: String): Flow<Boolean> = observeChat { it.typing(roomId) }

    fun autoReplyMessages(
        roomId: String,
        expectedPeerId: String,
        notBefore: Long = System.currentTimeMillis(),
    ): Flow<DirectIncoming> = observeChat { it.autoReplyMessages(roomId, expectedPeerId, notBefore) }

    /** Recheck the entire input before sharing a turn with the model. Keep local reads off the send lane. */
    suspend fun validAutoReplySources(room: String, peerId: String, sourceEventIds: List<String>): Boolean {
        val sources = sourceEventIds.toList()
        return chatRequest(autoReplyReadLane, timeoutMillis = 7_000L) {
            it.validAutoReplySources(room, peerId, sources)
        }
    }

    /** GIFs are optional. Never enqueue a second message if dispatch has already started. */
    suspend fun sendAutoReplyTo(
        roomId: String, expectedPeerId: String, sourceEventId: String, text: String,
        gif: ByteArray? = null, sourceEventIds: List<String> = listOf(sourceEventId), isCurrent: () -> Boolean,
    ): Boolean = try {
        val sources = sourceEventIds.toList()
        changeChat { it.sendAiMessage(roomId, expectedPeerId, text, sourceEventId, gif, sources) { isCurrent() } }
    } finally {
        gif?.fill(0)
    }

    /** The foreground review belongs to Main. Recheck after the Matrix mutex and member load. */
    suspend fun sendReviewedAgentMessage(
        roomId: String, expectedPeerId: String, text: String, isCurrent: () -> Boolean,
    ): Boolean = changeChat { chat ->
        chat.sendAiMessage(roomId, expectedPeerId, text, sourceEventId = null) {
            withContext(Dispatchers.Main.immediate) { isCurrent() }
        }
    }

    suspend fun setDirectTyping(roomId: String, typing: Boolean) = chatRequest(typingLane) { it.setTyping(roomId, typing) }

    suspend fun markDirectRead(roomId: String, eventId: String): Boolean = chatRequest(readReceiptLane) { it.markRead(roomId, eventId) }

    suspend fun addContact(userId: String): String = changeChat { it.addContact(userId) }

    suspend fun createGroup(name: String, members: Set<String>): String {
        val selected = members.toSet()
        // Large selections can require cold SDK membership reads. Keep the ordinary request
        // window for the single createRoom mutation, without locking chat or metadata.
        return chatRequest(groupCreationLane, timeoutMillis = 30_000L + groupContactCheckBudget(selected.size)) {
            it.createGroup(name, selected)
        }
    }

    suspend fun inviteGroupMember(roomId: String, userId: String) = changeChat { it.inviteGroupMember(roomId, userId) }

    suspend fun removeGroupMember(roomId: String, userId: String) = changeChat { it.removeGroupMember(roomId, userId) }

    suspend fun setGroupHighlight(roomId: String, event: String, enabled: Boolean) =
        chatRequest(roomOptionLane) { it.setGroupHighlight(roomId, event, enabled) }

    suspend fun announceGroup(roomId: String, text: String) = changeChat { it.announce(roomId, text) }

    suspend fun recordGroupCall(
        roomId: String, call: String, video: Boolean, result: io.github.kangqiovo.rinlo.chat.DirectCallState, seconds: Long?,
        previous: io.github.kangqiovo.rinlo.chat.GroupCallLink? = null,
        next: io.github.kangqiovo.rinlo.chat.GroupCallLink? = null,
    ) = changeChat { it.recordGroupCall(roomId, call, video, result, seconds, previous, next) }

    suspend fun renameGroup(roomId: String, title: String) = changeChat { it.renameGroup(roomId, title) }

    // A membership edit copies the avatar from the server. Serialize with
    // profile changes so this device never resubmits its own stale avatar.
    suspend fun setOwnGroupNickname(roomId: String, name: String, previousName: String) =
        chatRequest(profileMutex) { it.setOwnGroupNickname(roomId, name, previousName) }

    suspend fun changeGroupAvatar(roomId: String, jpeg: ByteArray?) = changeChat { it.changeGroupAvatar(roomId, jpeg) }

    suspend fun leaveGroup(roomId: String) = changeChat { it.leaveGroup(roomId) }

    /** The add-friend entry accepts only a short account number or a verified mailbox. */
    suspend fun addContactByIdentifier(identifier: String): String = try {
        val parsed = normalizeContactIdentifier(identifier) ?: throw DirectChatFailure(DirectChatFailureReason.INVALID_CONTACT)
        val peer = withAccountClient(SessionStage.NICKNAME_PROFILE) { sdk ->
            val number = normalizedAccountNumber(parsed)
            if (number == null) sdk.api.baseClient.resolveVerifiedContact(parsed, sdk.userId)
            else "@$number:${sdk.userId.domain}"
        }
        addContact(peer)
    } catch (failure: Exception) {
        throw chatFailure(failure)
    }

    /** Collect once in the active account scope. Sync/reconnect drives retries, not a polling timer.
     * Never block the screen projection behind a slow join. Keep a manual path on repeated failure. */
    suspend fun followFriendGroupInvites(
        rooms: Flow<List<DirectRoom>>,
        onUnsupported: () -> Unit = {},
    ) {
        val candidates = rooms.map { it.friendGroupInvites() }.distinctUntilChanged()
        val running = observeChat { it.syncRunning }
        combine(candidates, running) { invites, online -> if (online) invites else emptyMap() }
            .distinctUntilChanged().conflate().collect { invites ->
                for ((room, sender) in invites) {
                    for (attempt in 0..1) {
                        try {
                            chatRequest(invitationLane) { it.joinFriendGroup(room, sender) }
                            break
                        } catch (failure: DirectChatFailure) {
                            if (failure.reason == DirectChatFailureReason.UNSUPPORTED_ENCRYPTION) {
                                onUnsupported()
                                break
                            }
                            if (attempt == 0) delay(1_500)
                        }
                    }
                }
            }
    }

    suspend fun acceptContact(roomId: String) = chatRequest(invitationLane) { it.resolveInvitation(roomId, accept = true) }

    suspend fun removeContact(roomId: String, peerId: String) =
        chatRequest(invitationLane) { it.removeContact(roomId, peerId) }

    suspend fun declineContact(roomId: String) = chatRequest(invitationLane) { it.resolveInvitation(roomId, accept = false) }

    suspend fun sendDirectMessage(roomId: String, text: String, replyTo: String? = null, aiGenerated: Boolean = false) =
        changeChat { it.send(roomId, text, replyTo, aiGenerated) }

    suspend fun shareDirectText(roomId: String, text: String, dispatch: ExternalShareDispatch) =
        changeChat { it.shareText(roomId, text, dispatch) }

    suspend fun sendPostReference(roomId: String, peerId: String, link: MomentsPostLink) =
        changeChat { it.sendPostReference(roomId, peerId, link) }

    suspend fun sendMediaReference(roomId: String, peerId: String, link: MomentsMediaLink) =
        changeChat { it.sendMediaReference(roomId, peerId, link) }

    suspend fun sendDirectContactCard(roomId: String, card: DirectContactCard) =
        changeChat { it.sendContactCard(roomId, card) }

    suspend fun sendDirectLocation(roomId: String, location: DirectLocation) =
        changeChat { it.sendLocation(roomId, location) }

    /** Keep one random UUID across explicit retries of an already selected forwarding operation. */
    suspend fun forwardMessage(
        operationId: String,
        sourceRoomId: String,
        sourceEventId: String,
        targetRoomId: String,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): MessageForwardResult = withForwardingOwner(
        MessageForwardResult.Unconfirmed, MessageForwardResult.AuthorizationChanged, timeoutMillis = ChatFileTransferTimeoutMillis,
    ) {
        it.forwardMessage(operationId, sourceRoomId, sourceEventId, targetRoomId, onProgress)
    }

    /** Keep the same UUID, parent event, and zero-based entry for an explicit retry. */
    suspend fun forwardRecordMedia(
        operationId: String,
        sourceRoomId: String,
        recordEventId: String,
        entryIndex: Int,
        targetRoomId: String,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): MessageForwardResult = withForwardingOwner(
        MessageForwardResult.Unconfirmed, MessageForwardResult.AuthorizationChanged, timeoutMillis = ChatFileTransferTimeoutMillis,
    ) {
        it.forwardRecordMedia(operationId, sourceRoomId, recordEventId, entryIndex, targetRoomId, onProgress)
    }

    /** Keep the same operation UUID and exact selected root event IDs for explicit retry. */
    suspend fun forwardMerged(
        operationId: String,
        sourceRoomId: String,
        sourceEventIds: List<String>,
        targetRoomId: String,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): MergedForwardResult {
        if (sourceEventIds.size > MatrixForwardBundleItemLimit) return MergedForwardResult.Rejected(MergedForwardFailure.ENTRY_LIMIT)
        val selection = sourceEventIds.toList()
        return withForwardingOwner(
            MergedForwardResult.Rejected(MergedForwardFailure.UNCONFIRMED),
            MergedForwardResult.Rejected(MergedForwardFailure.AUTHORIZATION_CHANGED),
            timeoutMillis = ChatFileTransferTimeoutMillis,
        ) { it.forwardMerged(operationId, sourceRoomId, selection, targetRoomId, onProgress) }
    }

    private suspend fun <T> withForwardingOwner(
        fallback: T, ownerLost: T, timeoutMillis: Long = ChatFileOperationTimeout, run: suspend (MatrixDirectChat) -> T,
    ): T =
        withContext(Dispatchers.IO) {
            try {
                val (chat, lifetime) = mutex.withLock { availableChat() to checkNotNull(ownerJob) }
                val attempt = CoroutineScope(Dispatchers.IO + lifetime).async {
                    withTimeoutOrNull(timeoutMillis) { run(chat) } ?: fallback
                }
                try {
                    attempt.await()
                } finally {
                    withContext(NonCancellable) { attempt.cancelAndJoin() }
                }
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                ownerLost
            } catch (_: MatrixSessionFailure) {
                ownerLost
            } catch (_: Exception) {
                fallback
            }
        }

    suspend fun sendDirectImage(
        roomId: String,
        data: ByteArray,
        caption: String = "",
        replyTo: String? = null,
        originalQuality: Boolean = false,
        aiGenerated: Boolean = false,
        dispatch: ExternalShareDispatch? = null,
    ) {
        try {
            changeChat { it.sendImage(roomId, data, caption, replyTo, originalQuality, aiGenerated, dispatch) }
        } finally {
            data.fill(0)
        }
    }

    /** cacheOnly uses only this owner's local timeline, Megolm keys and encrypted media. */
    suspend fun loadDirectImage(roomId: String, eventId: String, preview: Boolean, cacheOnly: Boolean = false): ByteArray? =
        loadVerifiedBytes { it.loadImage(roomId, eventId, preview, cacheOnly) }

    /** Returns only an authenticated small JPEG. Never opens the associated video. */
    suspend fun loadChatFilePoster(roomId: String, eventId: String, cacheOnly: Boolean = false): ByteArray? =
        loadVerifiedBytes { it.loadFilePoster(roomId, eventId, cacheOnly) }

    suspend fun loadForwardedRecordPoster(roomId: String, eventId: String, entryIndex: Int): ByteArray? =
        loadVerifiedBytes { it.loadForwardedRecordPoster(roomId, eventId, entryIndex) }

    private suspend fun loadVerifiedBytes(read: suspend (MatrixDirectChat) -> ByteArray?): ByteArray? {
        var received: ByteArray? = null
        try {
            return withForwardingOwner<ByteArray?>(fallback = null, ownerLost = null) { chat ->
                withTimeoutOrNull(30_000) {
                    read(chat)?.also { received = it }
                }
            }.also { if (it != null) received = null }
        } finally {
            received?.fill(0)
        }
    }

    /** The picker grant is consumed only while streaming encrypted content into the SDK upload queue. */
    suspend fun sendChatFile(
        roomId: String,
        context: Context,
        uri: Uri,
        details: ChatFileDetails,
        caption: String = "",
        replyTo: String? = null,
        poster: ByteArray? = null,
        externalShare: ExternalShareDispatch? = null,
        aiGenerated: Boolean = false,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): String {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw DirectChatFailure(DirectChatFailureReason.INVALID_MESSAGE)
        return sendChatFile(roomId, { context.contentResolver.openInputStream(uri) }, details, caption, replyTo, poster, aiGenerated, onProgress, externalShare)
    }

    /** Stages an app-owned media variant without exchanging a public storage grant. */
    suspend fun sendLocalChatFile(
        roomId: String,
        file: File,
        details: ChatFileDetails,
        caption: String,
        replyTo: String?,
        poster: ByteArray? = null,
        aiGenerated: Boolean = false,
        dispatch: ExternalShareDispatch? = null,
        onProgress: (Long, Long?) -> Unit,
    ): String = sendChatFile(roomId, { file.inputStream() }, details, caption, replyTo, poster, aiGenerated, onProgress, dispatch)

    /** Each recipient gets a fresh SDK encryption of the same confirmed external source. */
    suspend fun shareDirectFile(
        roomId: String,
        openSource: () -> InputStream,
        details: ChatFileDetails,
        poster: ByteArray?,
        dispatch: ExternalShareDispatch,
    ): String = sendChatFile(roomId, openSource, details, "", null, poster, false, { _, _ -> }, dispatch)

    suspend fun sendChatFile(
        roomId: String,
        bytes: ByteArray,
        details: ChatFileDetails,
        caption: String,
        replyTo: String?,
        poster: ByteArray? = null,
        aiGenerated: Boolean = false,
        dispatch: ExternalShareDispatch? = null,
        onProgress: (Long, Long?) -> Unit,
    ): String = sendChatFile(roomId, { bytes.inputStream() }, details, caption, replyTo, poster, aiGenerated, onProgress, dispatch)

    private suspend fun sendChatFile(
        roomId: String,
        openSource: () -> InputStream?,
        details: ChatFileDetails,
        caption: String,
        replyTo: String?,
        poster: ByteArray?,
        aiGenerated: Boolean = false,
        onProgress: (Long, Long?) -> Unit,
        externalShare: ExternalShareDispatch? = null,
    ): String = withContext(Dispatchers.IO) {
        try {
            val chat = mutex.withLock { availableChat() }
            val timeout = if (details.size == null || details.size > LegacyChatFileLimit)
                ChatFileTransferTimeoutMillis else ChatFileOperationTimeout
            withTimeoutOrNull(timeout) {
                chat.sendFile(roomId, openSource, details, caption, replyTo, poster, externalShare, aiGenerated, onProgress)
            } ?: throw DirectChatFailure(DirectChatFailureReason.OPERATION_FAILED)
        } catch (failure: Exception) {
            throw chatFailure(failure)
        }
    }

    suspend fun saveChatFile(
        roomId: String,
        eventId: String,
        context: Context,
        destination: Uri,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): Boolean = destination.scheme == ContentResolver.SCHEME_CONTENT && copyChatFile(
        roomId, eventId, { context.contentResolver.openOutputStream(destination, "rwt") }, onProgress,
    )

    /** SDK HTTP upload byte progress for active attachments in the current owner's room. */
    fun observeChatAttachmentUploads(roomId: String): Flow<Map<String, Pair<Long, Long?>>> =
        observeChat { it.observeAttachmentUploads(roomId) }

    /** Account-bound SDK uploads, independent of the screen currently selected by the user. */
    fun observeAllChatAttachmentUploads(): Flow<List<ChatUploadProgress>> =
        observeChat { it.observeAllAttachmentUploads() }

    suspend fun modifyQueuedChatAttachment(roomId: String, messageId: String, retry: Boolean): Boolean =
        changeChat { it.modifyQueuedAttachment(roomId, messageId, retry) }

    /** Retry only an existing, unacknowledged SDK transaction from the current chat. */
    suspend fun retryQueuedChatMessage(roomId: String, messageId: String): Boolean =
        changeChat { it.retryQueuedMessage(roomId, messageId) }

    suspend fun cacheReceivedChatFile(
        roomId: String, eventId: String, details: ChatFileDetails, visible: suspend () -> Boolean,
    ): Boolean = withForwardingOwner(fallback = false, ownerLost = false) {
        it.cacheReceivedFile(roomId, eventId, details, visible)
    }

    /** Opens the explicit caller destination only after verification of the complete ciphertext. */
    suspend fun copyChatFile(
        roomId: String,
        eventId: String,
        openDestination: () -> OutputStream?,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): Boolean = copyChatFile(roomId, eventId, openDestination, onProgress, cacheOnly = false)

    suspend fun copyChatFile(
        roomId: String,
        eventId: String,
        openDestination: () -> OutputStream?,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
        cacheOnly: Boolean,
    ): Boolean = withForwardingOwner(fallback = false, ownerLost = false, timeoutMillis = ChatFileTransferTimeoutMillis) {
        it.saveFile(roomId, eventId, openDestination, onProgress, cacheOnly)
    }

    private fun availableChat(): MatrixDirectChat {
        checkOpen()
        requireSilentSdkLogging()
        return checkNotNull(directChat)
    }

    private fun <T> observeChat(observe: (MatrixDirectChat) -> Flow<T>): Flow<T> = flow {
        val chat = mutex.withLock { availableChat() }
        emitAll(observe(chat))
    }.catch { failure ->
        when (failure) {
            is Exception, is LinkageError -> throw chatFailure(failure)
            else -> throw failure
        }
    }.flowOn(Dispatchers.IO)

    /** Use the existing account lifetime barrier. Calls on a given lane remain ordered and
     * logout drains them before closing the client. Do not route outbox mutations through this. */
    private suspend fun <T : Any> chatRequest(
        lane: Mutex, timeoutMillis: Long = 30_000L, change: suspend (MatrixDirectChat) -> T,
    ): T =
        try {
            withTimeoutOrNull(timeoutMillis) {
                withAccountClient(SessionStage.SYNC_START, requestMutex = lane) {
                    try {
                        change(availableChat())
                    } catch (failure: Exception) {
                        // Preserve retryable chat failures instead of mapping them to gateway errors.
                        throw chatFailure(failure)
                    }
                }
            } ?: throw DirectChatFailure(DirectChatFailureReason.CHAT_NOT_READY)
        } catch (failure: Exception) {
            throw chatFailure(failure)
        } catch (failure: LinkageError) {
            throw chatFailure(failure)
        }

    private suspend fun <T : Any> changeChat(change: suspend (MatrixDirectChat) -> T): T =
        withContext(Dispatchers.IO) {
            try {
                withTimeoutOrNull(30_000) { mutex.withLock { change(availableChat()) } }
                    ?: throw DirectChatFailure(DirectChatFailureReason.CHAT_NOT_READY)
            } catch (failure: Exception) {
                throw chatFailure(failure)
            } catch (failure: LinkageError) {
                throw chatFailure(failure)
            }
        }

    private fun chatFailure(failure: Throwable): Throwable = when (failure) {
        is CancellationException, is DirectChatFailure -> failure
        is MatrixSessionFailure -> DirectChatFailure(DirectChatFailureReason.SESSION_UNAVAILABLE)
        else -> DirectChatFailure(DirectChatFailureReason.OPERATION_FAILED)
    }

    /** Graceful close, never logout/clearCache. Cleanup continues even when the caller is cancelled. */
    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            closed = true
            if (!dispose()) throw MatrixSessionFailure(SessionStage.CLOSE, SessionFailureReason.OPERATION_FAILED)
        }
    }

    private suspend fun open(
        attempt: Any,
        authStage: SessionStage = SessionStage.PASSWORD_LOGIN,
        authenticate: (suspend (HttpClientEngine) -> IssuedSession)? = null,
    ): SessionIdentity {
        if (closed) throw MatrixSessionFailure(SessionStage.LIFECYCLE, SessionFailureReason.CLOSED)
        if (client != null || ownsStore) throw MatrixSessionFailure(SessionStage.LIFECYCLE, SessionFailureReason.ALREADY_OPEN)
        var stage = SessionStage.LOGGING
        var key: ByteArray? = null
        val resume = authenticate == null
        var confirmedIdentity: SessionIdentity? = null
        try {
            requireSilentSdkLogging()
            stage = SessionStage.REPOSITORY
            store.checkBeforeOpening(resume)
            stage = SessionStage.OWNERSHIP
            store.acquire()
            ownsStore = true
            resourceAttempt = attempt
            // Recheck after claiming the path, before any key or database write.
            stage = SessionStage.REPOSITORY
            store.checkBeforeOpening(resume)
            stage = SessionStage.LOCAL_KEY
            val databaseKey = AndroidStoreKeyProvider(appContext, namespace).getOrCreate().also { key = it }
            stage = SessionStage.TRANSPORT
            val activeEngine = engineFactory(endpoint).also { engine = it }
            val pending = if (store.bootstrapJournal.exists()) {
                BootstrapJournal.open(store.bootstrapJournal, databaseKey)
            } else if (resume) null else {
                stage = authStage
                val issued = checkNotNull(authenticate)(activeEngine)
                confirmedIdentity = issued.identity
                // Once accepted auth is available, finish its local commit even if cancelled.
                withContext(NonCancellable) {
                    BootstrapJournal.create(store.bootstrapJournal, databaseKey, issued.auth)
                }
            }
            val activeBootstrap = try {
                SessionBootstrap(store.bootstrapJournal, pending, endpoint, databaseKey).also { bootstrap = it }
            } catch (failure: Throwable) {
                pending?.close()
                throw failure
            }
            stage = SessionStage.CLIENT_CREATE
            val job = SupervisorJob().also { ownerJob = it }
            // Trixnity 5.10.1 closes its Room singleton when a child supervisor finishes.
            // Notification persistence runs in sibling jobs and may still be binding a
            // native statement at that point. Give this session sole ownership instead.
            val builder = Room.databaseBuilder<TrixnityRoomDatabase>(
                context = appContext,
                name = store.database.absolutePath,
                factory = TrixnityRoomDatabaseConstructor::initialize,
            ).setDriver(sessionEncryptedDriver(databaseKey))
            val database = builder.setQueryCoroutineContext(Dispatchers.IO).build()
                .also { sessionDatabase = it }
            val repositories = RepositoriesModule.room(builder)
            val chatMediaDirectory = File(store.directory.parentFile, "${store.directory.name}-chat-media")
            val recallClock = MessageRecallClock()
            val activeClient = MatrixClient.create(
                repositoriesModule = repositories,
                mediaStoreModule = ciphertextChatMediaModule(chatMediaDirectory),
                cryptoDriverModule = CryptoDriverModule.vodozemac(),
                authProviderData = activeBootstrap.authData(),
                coroutineContext = Dispatchers.IO + job,
            ) {
                name = "rinlo-session"
                httpClientEngine = activeEngine
                httpClientConfig = {
                    sessionTransport()
                    install(recallClock.transport(endpoint))
                }
                storeTimelineEventContentUnencrypted = false
                lastRelevantEventFilter = ::encryptedMessagePreviewEvent
                autoJoinUpgradedRooms = false
                modulesFactories += { activeBootstrap.module() }
                modulesFactories += { module {
                    single<TrixnityRoomDatabase> { database }
                    single<MessageRecallClock> { recallClock }
                } }
                matrixClientServerApiClientFactory = activeBootstrap.apiFactory
            }.getOrThrow().also { client = it }
            check(activeClient.di.get<TrixnityRoomDatabase>() === database)
            val actualIdentity = SessionIdentity(activeClient.userId.full, activeClient.deviceId)
            if (activeClient.baseUrl != endpoint || confirmedIdentity?.let { it != actualIdentity } == true) {
                throw MatrixSessionFailure(SessionStage.CLIENT_CREATE, SessionFailureReason.ORIGIN_MISMATCH)
            }
            activeBootstrap.finish(activeClient, databaseKey)
            val timings = CallTimings(store.callTimings, databaseKey, CoroutineScope(Dispatchers.IO + job))
            (activeClient.di.get<MediaStore>() as? CiphertextChatMediaStore)?.receipts =
                EncryptedDownloadReceipts(timings, chatMediaDirectory)
            directChat = MatrixDirectChat(activeClient, File(chatMediaDirectory, ChatFileIntegrityDirectory),
                job, timings, recallClock) {
                job.isActive && !activeBootstrap.isInvalidated
            }
            unreadCounts = ChatUnreadCounts(activeClient, checkNotNull(directChat).calls, ChatUnreadCache(timings, actualIdentity))
            withAccountRequestsDrained {
                if (activeBootstrap.isInvalidated) throw invalidatedSession()
                ready = true
            }
            return actualIdentity
        } catch (cancelled: CancellationException) {
            dispose()
            throw cancelled
        } catch (failure: Exception) {
            val invalidated = bootstrap?.isInvalidated == true
            if (!dispose()) throw MatrixSessionFailure(SessionStage.CLOSE, SessionFailureReason.OPERATION_FAILED)
            if (invalidated) throw invalidatedSession()
            throw failure as? MatrixSessionFailure ?: MatrixSessionFailure(
                stage,
                when {
                    stage == SessionStage.PASSWORD_LOGIN -> passwordLoginFailure(failure)
                    stage == SessionStage.REGISTRATION && confirmedIdentity != null ->
                        SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED
                    else -> SessionFailureReason.OPERATION_FAILED
                },
            )
        } catch (_: LinkageError) {
            if (!dispose()) throw MatrixSessionFailure(SessionStage.CLOSE, SessionFailureReason.OPERATION_FAILED)
            throw MatrixSessionFailure(stage, SessionFailureReason.OPERATION_FAILED)
        } finally { key?.fill(0) }
    }

    private fun checkOpen() {
        if (closed) throw MatrixSessionFailure(SessionStage.LIFECYCLE, SessionFailureReason.CLOSED)
        if (bootstrap?.isInvalidated == true) throw invalidatedSession()
        if (!ready || client == null) throw MatrixSessionFailure(SessionStage.LIFECYCLE, SessionFailureReason.NOT_OPEN)
    }

    private suspend fun dispose(): Boolean = withContext(NonCancellable) {
        historyVerification?.close()
        historyVerification = null
        // Existing requests may still be reading the notification snapshot. Keep the count
        // listener until the last sync is stopped, including during a slow account request.
        withAccountRequestsDrained {
            ready = false
            announcementBodies.clear()
            inboxBodies.clear()
        }
        var success = true
        try {
            if (unreadCounts != null) client?.stopSync()
        } catch (_: Exception) { success = false }
        catch (_: LinkageError) { success = false }
        unreadCounts?.close()
        directChat?.close()
        // Retained resources after a failed close are only available to a later close retry.
        unreadCounts = null
        directChat = null
        var ownerStopped = false
        var engineStopped = false
        diagnostic(SessionDiagnosticPhase.CLIENT_CLOSE_BEGIN)
        try { client?.closeSuspending(); diagnostic(SessionDiagnosticPhase.CLIENT_CLOSE_END) }
        catch (_: Exception) { success = false }
        catch (_: LinkageError) { success = false }
        diagnostic(SessionDiagnosticPhase.OWNER_JOIN_BEGIN)
        try {
            ownerJob?.cancelAndJoin()
            ownerStopped = true
            diagnostic(SessionDiagnosticPhase.OWNER_JOIN_END)
        }
        catch (_: Exception) { success = false }
        catch (_: LinkageError) { success = false }
        diagnostic(SessionDiagnosticPhase.ENGINE_JOIN_BEGIN)
        try {
            engine?.close()
            engine?.coroutineContext?.get(Job)?.join()
            engineStopped = true
            diagnostic(SessionDiagnosticPhase.ENGINE_JOIN_END)
        } catch (_: Exception) { success = false }
        catch (_: LinkageError) { success = false }
        if (ownerStopped && engineStopped) {
            // Also covers cancelled construction and failed authentication after Room opened.
            try {
                sessionDatabase?.close()
                sessionDatabase = null
            } catch (_: Exception) { success = false }
            catch (_: LinkageError) { success = false }
            diagnostic(SessionDiagnosticPhase.BOOTSTRAP_CLOSE_BEGIN)
            try { bootstrap?.close(); diagnostic(SessionDiagnosticPhase.BOOTSTRAP_CLOSE_END) }
            catch (_: Exception) { success = false }
            catch (_: LinkageError) { success = false }
        }
        if (success) {
            client = null
            ownerJob = null
            engine = null
            bootstrap = null
            if (ownsStore) { store.release(); ownsStore = false }
            resourceAttempt = null
        }
        // A failed close retains the lease and references for a retry, never permitting a second owner.
        success
    }

    private fun diagnostic(phase: SessionDiagnosticPhase) {
        // A test reporter must not alter resource cleanup or carry raw exceptions into logs.
        try { diagnosticObserver(phase) }
        catch (_: Exception) { }
        catch (_: LinkageError) { }
    }

    internal suspend fun historyRetriesForTesting() = mutex.withLock { availableChat().historyRetries }

    /** Internal device-test seam for real SDK room/SAS/backup assertions in later slices. */
    internal suspend fun <T> withSdkForTesting(block: suspend (MatrixClient) -> T): T = mutex.withLock {
        checkOpen()
        requireSilentSdkLogging()
        block(checkNotNull(client))
    }

    companion object {
        /** Test code alone supplies a verified CA engine; production always uses system trust. */
        internal fun forTesting(
            context: Context,
            namespace: String,
            homeserver: String,
            diagnosticObserver: (SessionDiagnosticPhase) -> Unit = {},
            engineFactory: (Url) -> HttpClientEngine,
        ): AndroidMatrixSession = AndroidMatrixSession(context, namespace, checkedSessionEndpoint(homeserver), engineFactory, diagnosticObserver)
    }
}
