package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.chat.ReportCategory
import io.github.kangqiovo.rinlo.chat.ReportOutcome
import android.app.Application
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import android.os.SystemClock
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.kangqiovo.rinlo.admin.AdminFailure
import io.github.kangqiovo.rinlo.admin.AdminFailureKind
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.ChatStorageActions
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.DirectRoomOption
import io.github.kangqiovo.rinlo.chat.RoomDirectory
import io.github.kangqiovo.rinlo.chat.samePendingInvitation
import io.github.kangqiovo.rinlo.chat.ForwardedRecord
import io.github.kangqiovo.rinlo.chat.GroupSettingsAction
import io.github.kangqiovo.rinlo.chat.MergedForwardFailure
import io.github.kangqiovo.rinlo.chat.MergedForwardResult
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.session.AccountDeletionResult
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.TrustedDeviceLoginRequest
import io.github.kangqiovo.rinlo.session.TrustedLoginStatus
import io.github.kangqiovo.rinlo.session.beginTrustedDeviceLogin
import io.github.kangqiovo.rinlo.session.trustedDeviceLoginStatus
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.CurrentDeviceTrust
import io.github.kangqiovo.rinlo.session.HistoryVerificationPhase
import io.github.kangqiovo.rinlo.session.SessionHistoryVerification
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.session.SessionStage
import io.github.kangqiovo.rinlo.ui.ChatCardCandidate
import io.github.kangqiovo.rinlo.ui.ChatContactCards
import io.github.kangqiovo.rinlo.ui.ProfileCardSharing
import io.github.kangqiovo.rinlo.ui.AccountDeletionIssue
import io.github.kangqiovo.rinlo.ui.AccountDeletionState
import io.github.kangqiovo.rinlo.ui.AiIssue
import io.github.kangqiovo.rinlo.ui.DeviceManagementState
import io.github.kangqiovo.rinlo.ui.AvatarIssue
import io.github.kangqiovo.rinlo.ui.AvatarProfile
import io.github.kangqiovo.rinlo.ui.MomentPublishStage
import io.github.kangqiovo.rinlo.ui.MomentsAction
import io.github.kangqiovo.rinlo.ui.MomentsActivity
import io.github.kangqiovo.rinlo.ui.MomentsMediaReference
import io.github.kangqiovo.rinlo.ui.MomentsPickerTarget
import io.github.kangqiovo.rinlo.ui.MomentsPost
import io.github.kangqiovo.rinlo.ui.MomentsRoute
import io.github.kangqiovo.rinlo.ui.MomentsUiState
import io.github.kangqiovo.rinlo.ui.RinloNoticeCounts
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import io.github.kangqiovo.rinlo.ui.DeliveryCheck
import io.github.kangqiovo.rinlo.ui.DeliveryMode
import io.github.kangqiovo.rinlo.ui.DeliveryRoute
import io.github.kangqiovo.rinlo.ui.RinloAction
import io.github.kangqiovo.rinlo.ui.AiAssistAction
import io.github.kangqiovo.rinlo.ui.AiAssistResult
import io.github.kangqiovo.rinlo.ui.AiMemePreview
import io.github.kangqiovo.rinlo.ui.AiSource
import io.github.kangqiovo.rinlo.ui.AiSettingsAction
import io.github.kangqiovo.rinlo.ui.DeviceRevokeIssue
import io.github.kangqiovo.rinlo.ui.AuthenticatorFailure
import io.github.kangqiovo.rinlo.ui.AuthenticatorIssue
import io.github.kangqiovo.rinlo.ui.DeviceSecurityIssue
import io.github.kangqiovo.rinlo.ui.DeviceTrustState
import io.github.kangqiovo.rinlo.ui.LoginError
import io.github.kangqiovo.rinlo.ui.LoginSecondFactor
import io.github.kangqiovo.rinlo.ui.TrustedSecondFactor
import io.github.kangqiovo.rinlo.ui.NicknameIssue
import io.github.kangqiovo.rinlo.ui.NicknameProfile
import io.github.kangqiovo.rinlo.ui.VerifiedEmailActions
import io.github.kangqiovo.rinlo.ui.SignupEmailForm
import io.github.kangqiovo.rinlo.ui.SignupEmailIssue
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.notice_contact_accepted
import io.github.kangqiovo.rinlo.ui.resources.notice_contact_accepted_by
import io.github.kangqiovo.rinlo.ui.resources.notice_contact_declined
import io.github.kangqiovo.rinlo.ui.resources.notice_contact_declined_by
import io.github.kangqiovo.rinlo.session.MIN_REGISTRATION_PASSWORD_LENGTH
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_NAME
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import io.github.kangqiovo.rinlo.session.MAX_RINLO_ACCOUNTS_PER_DEVICE
import io.github.kangqiovo.rinlo.session.prepareAdditionalAccountLogin
import io.github.kangqiovo.rinlo.session.prepareAdditionalAccountRegistration
import io.github.kangqiovo.rinlo.session.ManagedRegistrationResult
import io.github.kangqiovo.rinlo.session.PreparedAdditionalAccount
import io.github.kangqiovo.rinlo.session.EmailVerificationFailure
import io.github.kangqiovo.rinlo.session.EmailVerificationReason
import io.github.kangqiovo.rinlo.session.isValidVerificationEmail
import io.github.kangqiovo.rinlo.session.normalizeContactEmail
import io.github.kangqiovo.rinlo.session.isVerificationCode
import io.github.kangqiovo.rinlo.session.sendRegistrationEmailCode
import io.github.kangqiovo.rinlo.session.EmailCodeChallenge
import io.github.kangqiovo.rinlo.session.SignupTurnstile
import io.github.kangqiovo.rinlo.session.SignupTurnstileProof
import io.github.kangqiovo.rinlo.session.SignupTurnstileRejected
import io.github.kangqiovo.rinlo.session.SignupTurnstileResult
import io.github.kangqiovo.rinlo.session.verifyRegistrationEmailCode
import io.github.kangqiovo.rinlo.session.isValidNewNickname
import io.github.kangqiovo.rinlo.session.managedMatrixLocalpart
import io.github.kangqiovo.rinlo.session.normalizeSignInInput
import io.github.kangqiovo.rinlo.session.normalizedAccountNumber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.getString

enum class LoginPhase {
    CheckingStorage, SignIn, SigningIn, Registering, Restoring, Ready,
    StartingSync, SigningOut, SwitchingAccount, SyncFailed, RestoreFailed, StorageFailed,
}

enum class LoginEntry { Default, Registration }

enum class LoginHostIssue {
    LoginFailed, RestoreFailed, StorageUnavailable, OwnerBusy, SyncUnavailable, DraftSaveFailed, Publishing,
}

internal sealed interface PasswordSaveAuthorization {
    class Confirmed(val userId: String) : PasswordSaveAuthorization
    class Failed(val issue: DeviceSecurityIssue) : PasswordSaveAuthorization
}

// A timeout can occur after the server has committed a backup. Until a fresh, read-only
// check confirms what exists, do not offer another bootstrap or reuse the last input.
internal fun DeviceTrustState.failedBackupChange(issue: DeviceSecurityIssue): DeviceTrustState = when (issue) {
    DeviceSecurityIssue.Timeout, DeviceSecurityIssue.Unavailable ->
        // A phrase restore always revalidates the current identity and existing
        // backup. It never creates a new one, so the same form is safe to retry.
        if (status == CurrentDeviceTrust.RECOVERY_REQUIRED) copy(busy = false, issue = issue)
        else DeviceTrustState(status = CurrentDeviceTrust.UNAVAILABLE, issue = issue)
    else -> copy(busy = false, issue = issue)
}

internal val DeviceTrustState.needsRecoveryRead: Boolean
    get() = !busy && (status == null || status == CurrentDeviceTrust.UNAVAILABLE)

internal suspend fun readBackupState(
    sameOwner: () -> Boolean, status: suspend () -> CurrentDeviceTrust, usesPhrase: suspend () -> Boolean,
): DeviceTrustState? {
    if (!sameOwner()) return null
    val result = try {
        val trust = status()
        if (!sameOwner()) return null
        DeviceTrustState(status = trust, usesPhrase = trust == CurrentDeviceTrust.RECOVERY_REQUIRED && usesPhrase())
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        DeviceTrustState(status = CurrentDeviceTrust.UNAVAILABLE,
            issue = DeviceSecurityIssue.Timeout.takeIf {
                (failure as? MatrixSessionFailure)?.reason == SessionFailureReason.DEVICE_TIMEOUT
            })
    }
    currentCoroutineContext().ensureActive()
    return result.takeIf { sameOwner() }
}

/** Presentation data only. The password and invitation code never enter a StateFlow. */
data class LoginUiState(
    val phase: LoginPhase = LoginPhase.CheckingStorage,
    val entry: LoginEntry = LoginEntry.Default,
    val userId: String = "",
    val registeredAccount: String? = null,
    val registrationRank: Long? = null,
    val registrationAcknowledgementFailed: Boolean = false,
    val signupEmail: SignupEmailForm = SignupEmailForm(),
    val registrationNickname: String = "",
    val nickname: NicknameProfile = NicknameProfile(),
    val avatar: AvatarProfile = AvatarProfile(),
    val loginError: LoginError? = null,
    val restrictionReason: String? = null,
    val issue: LoginHostIssue? = null,
    val reauthenticating: Boolean = false,
    val reauthenticationAccount: String? = null,
    val secondFactor: LoginSecondFactor? = null,
    val trustedSecondFactor: TrustedSecondFactor? = null,
    val ownerNamespace: String? = null,
    val signOutFailed: Boolean = false,
    val addingAccount: Boolean = false,
    val accountSwitchFailed: Boolean = false,
    val accountDeletionComplete: Boolean = false,
) {
    val serverUrl: String get() = RINLO_SERVER_URL
    override fun toString() = "LoginUiState(phase=$phase, entry=$entry, redacted)"
}

/** An admin reset or another device can change the account profile while the app is away.
 * Keep a draft and its validation error, and discard a read superseded by a save or owner change. */
internal suspend fun MutableStateFlow<LoginUiState>.readOwnNickname(
    namespace: String, expectedUserId: String, sameOwner: () -> Boolean, fetch: suspend () -> String?,
) {
    fun LoginUiState.current() = phase == LoginPhase.Ready && ownerNamespace == namespace &&
        userId == expectedUserId && !nickname.saving && sameOwner()
    val before = value.takeIf { it.current() }?.nickname ?: return
    val refreshed = try {
        before.copy(value = fetch(), loaded = true, issue = before.issue?.takeUnless { it == NicknameIssue.LoadUnavailable })
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        if (before.loaded || before.pending != null) return
        before.copy(issue = NicknameIssue.LoadUnavailable)
    }
    update { state ->
        if (state.current() && state.nickname === before) state.copy(nickname = refreshed) else state
    }
}

internal fun loginErrorForFailure(failure: Exception?): LoginError = when ((failure as? MatrixSessionFailure)?.reason) {
    SessionFailureReason.RATE_LIMITED -> LoginError.RateLimited
    SessionFailureReason.REGISTRATION_UNAVAILABLE -> LoginError.RegistrationUnavailable
    SessionFailureReason.INVITE_REJECTED -> LoginError.InviteRejected
    SessionFailureReason.USERNAME_TAKEN -> LoginError.AccountUnavailable
    SessionFailureReason.INVALID_USERNAME -> LoginError.InvalidAccount
    SessionFailureReason.PASSWORD_REJECTED -> LoginError.PasswordRejected
    SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED -> LoginError.RegistrationSignInRequired
    SessionFailureReason.CREDENTIALS_REJECTED -> LoginError.CredentialsRejected
    SessionFailureReason.ACCOUNT_LOCKED -> LoginError.AccountLocked
    SessionFailureReason.ACCOUNT_DEACTIVATED -> LoginError.AccountDeactivated
    SessionFailureReason.ACCOUNT_LOGIN_DISABLED -> LoginError.AccountLoginDisabled
    SessionFailureReason.NEW_DEVICE_PAUSED -> LoginError.NewDevicePaused
    SessionFailureReason.ALREADY_SAVED -> LoginError.AlreadySaved
    SessionFailureReason.LOGIN_DENIED -> LoginError.LoginDenied
    SessionFailureReason.LOGIN_SERVER_ERROR -> LoginError.ServerUnavailable
    SessionFailureReason.LOGIN_TIMEOUT -> LoginError.RequestTimeout
    SessionFailureReason.LOGIN_CONNECTION_FAILED -> LoginError.ConnectionFailed
    SessionFailureReason.LOGIN_CERTIFICATE_REJECTED -> LoginError.CertificateRejected
    SessionFailureReason.INVALID_NICKNAME -> LoginError.InvalidNickname
    SessionFailureReason.NICKNAME_RESERVED -> LoginError.NicknameReserved
    SessionFailureReason.NICKNAME_UNAVAILABLE -> LoginError.NicknameUnavailable
    SessionFailureReason.TOTP_REQUIRED -> LoginError.TotpRequired
    SessionFailureReason.TOTP_INVALID -> LoginError.TotpInvalid
    SessionFailureReason.TRUSTED_REQUEST_UNAVAILABLE -> LoginError.TrustedRequestUnavailable
    SessionFailureReason.TRUSTED_REQUEST_PENDING -> LoginError.TrustedRequestPending
    SessionFailureReason.TRUSTED_VERIFICATION_FAILED -> LoginError.TrustedVerificationFailed
    SessionFailureReason.TRUSTED_RESTART_REQUIRED -> LoginError.TrustedRestartRequired
    else -> LoginError.Unknown
}

internal val LoginError.endsLoginChallenge: Boolean get() = when (this) {
    LoginError.AccountLocked, LoginError.AccountDeactivated, LoginError.AccountLoginDisabled,
    LoginError.NewDevicePaused, LoginError.LoginDenied, LoginError.AlreadySaved -> true
    else -> false
}

/** Only a password-login challenge can open the code form. Rejections belong to an existing attempt. */
internal fun LoginUiState.loginSubmissionError(failure: Exception?): LoginError {
    val error = loginErrorForFailure(failure)
    val passwordLogin = phase == LoginPhase.SigningIn && entry == LoginEntry.Default &&
        (failure as? MatrixSessionFailure)?.stage == SessionStage.PASSWORD_LOGIN
    return when (error) {
        LoginError.TotpRequired -> if (passwordLogin) error else LoginError.Unknown
        LoginError.TotpInvalid -> if (passwordLogin && secondFactor != null) error else LoginError.Unknown
        LoginError.TrustedVerificationFailed ->
            if (passwordLogin && secondFactor != null && trustedSecondFactor?.acceptsCode == true) error
            else LoginError.Unknown
        else -> error
    }
}

/** Drop both factors without changing the selected account, its pinned identity or its owner. */
internal fun LoginUiState.withoutLoginChallenge(error: LoginError? = null): LoginUiState = copy(
    secondFactor = null, trustedSecondFactor = null,
    loginError = error, restrictionReason = null, issue = LoginHostIssue.LoginFailed.takeIf { error != null },
)

/** The platform chooser may outlive the sign-in form that launched it. */
internal fun StoredPasswordLookup.forLoginForm(requested: LoginUiState, current: LoginUiState): StoredPasswordLookup {
    if (requested === current && current.phase == LoginPhase.SignIn && current.entry == LoginEntry.Default &&
        current.secondFactor == null) return this
    (this as? StoredPasswordLookup.Found)?.password?.fill('\u0000')
    return StoredPasswordLookup.Cancelled
}

internal fun LoginUiState.blockedByDraft(post: MomentsUiState, consumedChallenge: Boolean): LoginUiState {
    val publishing = post.busy || when (post.publication?.stage) {
        null, MomentPublishStage.FAILED, MomentPublishStage.COMPLETE -> false
        else -> true
    }
    val returning = if (consumedChallenge) withoutLoginChallenge() else this
    return returning.copy(
        phase = if (addingAccount) LoginPhase.SignIn else LoginPhase.Ready,
        issue = if (publishing && !post.draftStorageFailed) LoginHostIssue.Publishing else LoginHostIssue.DraftSaveFailed,
        accountSwitchFailed = false, signOutFailed = false,
    )
}

internal fun LoginUiState.afterTrustedRequestFailure(error: LoginError): LoginUiState =
    if (error.endsLoginChallenge) withoutLoginChallenge(error)
    else copy(trustedSecondFactor = TrustedSecondFactor.Unavailable, loginError = error)

/** Poll sequentially. A missed update never disables manual code entry or extends the local lease. */
internal suspend fun observeTrustedLoginStatus(
    remainingMillis: () -> Long,
    current: () -> Boolean,
    query: suspend () -> TrustedLoginStatus,
    pause: suspend (Long) -> Unit = { delay(it) },
    confirmPendingAtDeadline: Boolean = false,
    update: (TrustedLoginStatus) -> Unit,
) {
    var pending = confirmPendingAtDeadline
    while (current()) {
        val remaining = remainingMillis()
        if (remaining > 0) pause(minOf(6_000L, remaining))
        if (!current()) return
        val budget = remainingMillis()
        if (budget <= 0 && !pending) break
        // Check once for an approval during the last poll interval. This cannot enable
        // submission unless the gateway supplies a fresh, non-expired code lifetime.
        if (budget <= 0) pending = false
        val status = try {
            withTimeoutOrNull(if (budget > 0) budget else 6_000L) { query() }
        } catch (_: Exception) {
            // Includes transport timeouts. Parent cancellation is checked before any state change.
            null
        } catch (_: LinkageError) {
            null
        }
        currentCoroutineContext().ensureActive()
        if (!current()) return
        if (status == TrustedLoginStatus.Ended) break
        if (status == TrustedLoginStatus.Approved) pending = false
        if (remainingMillis() <= 0) {
            if (pending) continue
            break
        }
        if (status == TrustedLoginStatus.Approved) update(status)
    }
    if (current()) update(TrustedLoginStatus.Ended)
}

class LoginViewModel(application: Application) : AndroidViewModel(application) {
    private val metadata by lazy { LoginMetadata(getApplication<Application>()) }
    private val challengePassword = LoginChallengePassword()
    private val signupPasswordDraft = LoginChallengePassword()
    private val signupInviteDraft = LoginChallengePassword()
    private val mutableState = MutableStateFlow(LoginUiState())
    val state = mutableState.asStateFlow()
    private val mutableSavedAccounts = MutableStateFlow<List<SavedRinloAccount>>(emptyList())
    private val chatTextDrafts = ChatTextDrafts()
    internal val savedAccounts = mutableSavedAccounts.asStateFlow()
    private val mutableAccountDeletion = MutableStateFlow(AccountDeletionState())
    internal val accountDeletion = mutableAccountDeletion.asStateFlow()
    private val mediaOffline = MutableStateFlow(false)
    internal fun setChatMediaOffline(offline: Boolean) { mediaOffline.value = offline }
    private val chat = DirectChatController(viewModelScope, mediaOffline)
    internal var homeStartup = HomeStartup()
        private set

    internal suspend fun prepareHomeFeed(namespace: String) {
        readyOwner(namespace)?.let { social.prepareHomeFeed(it.session) }
    }

    internal suspend fun loadFeedEnd(namespace: String) = readyOwner(namespace)?.let { social.loadFeedEnd(it.session) }

    val directChat = chat.state
    private val chatCamera = ChatCameraCapture(application, viewModelScope, canUseRoom = { owner, roomId ->
        readyOwner(owner.namespace) === owner && directChat.value.selectedRoomId == roomId &&
            directChat.value.rooms.any { it.id == roomId && it.membership == DirectMembership.JOINED }
    }, sendImage = { room, image -> memberFeatures.value.chat && chat.sendImage(room, image) })
    internal val chatCameraState = chatCamera.state
    private val chatLocation = ChatLocationCapture(application, viewModelScope, canUseRoom = { owner, roomId ->
        readyOwner(owner.namespace) === owner && directChat.value.selectedRoomId == roomId &&
            directChat.value.rooms.any { it.id == roomId && it.membership == DirectMembership.JOINED }
    }, sendLocation = { room, location -> memberFeatures.value.chat && chat.sendLocation(room, location) })
    internal val chatLocationState = chatLocation.state
    private val announcements = ManagedAnnouncements(application, viewModelScope)
    private val banners = InboxBanners(viewModelScope)
    internal val inboxBanners = banners.state
    internal fun visibleBanners(namespace: String, snapshot: InboxBanners.Snapshot?) =
        snapshot?.forOwner(readyOwner(namespace)).orEmpty()

    internal val activeAnnouncement = announcements.notice
    internal val openingFullScreenAnnouncement = announcements.openingFullScreen
    private val mainAnnouncementWindow = MutableStateFlow(false)
    internal val groupRoster = chat.groupRoster
    internal val chatFiles = ChatFiles(application, viewModelScope, chat.state, mediaOffline)
    internal val chatVoice = ChatVoiceController(application, viewModelScope, canUseRoom = { owner, roomId ->
        readyOwner(owner.namespace) === owner && directChat.value.selectedRoomId == roomId &&
            directChat.value.rooms.any { it.id == roomId && it.membership == DirectMembership.JOINED }
    }, sendVoice = { owner, roomId, clip ->
        manualChatSend(roomId) { chatFiles.sendVoice(owner.session, roomId, clip) }
    })
    private val social = MomentsController(
        viewModelScope, chat.state, ::refreshChangedProfile, presenceRoutes(getApplication<Application>()), application,
    )
    internal val administration = AdminController(application, viewModelScope) { owner, postId ->
        if (readyOwner(owner.namespace) === owner) social.postRemoved(owner.session, postId)
    }
    internal val updates = RinloUpdateController(application, viewModelScope) { readyOwner(it)?.updateSession }
    private val ai = AiController(application, viewModelScope)
    internal val aiSettings = ai.settings
    internal val aiRooms = ai.rooms
    internal val harness = ai.harness
    internal val moments = social.state
    internal val presenceStatuses = social.presenceStatuses
    internal val noticeCounts = social.counts
    internal val unreadChatRooms = social.unreadChatRooms
    internal val systemNotices = RinloSystemNotices(application)
    private val pushEnrollment = RinloPushEnrollment(application, systemNotices)
    private val mutableDeliveryCheck = MutableStateFlow<DeliveryCheck?>(null)
    internal val deliveryCheck = mutableDeliveryCheck.asStateFlow()
    private val mutableDeliveryMode = MutableStateFlow<DeliveryMode?>(null)
    internal val deliveryMode = mutableDeliveryMode.asStateFlow()
    private val choosingDelivery = MutableStateFlow(false)
    internal val selectingDelivery = choosingDelivery.asStateFlow()
    private val unconfirmedProvider = MutableStateFlow(false)
    internal val registrationFailed = unconfirmedProvider.asStateFlow()
    private var deliveryCheckJob: Job? = null
    private val mutableNoticePreferences = MutableStateFlow(systemNotices.read())
    internal val noticePreferences = mutableNoticePreferences.asStateFlow()
    private val noticeFocus = MutableStateFlow(NoticeFocus())
    private val mutableDevices = MutableStateFlow(DeviceManagementState())
    val devices = mutableDevices.asStateFlow()
    private val mutableDeviceTrust = MutableStateFlow(DeviceTrustState())
    val deviceTrust = mutableDeviceTrust.asStateFlow()
    private val historyGuide = HistoryRecoveryGuide(viewModelScope)
    internal val historyPrompt = historyGuide.prompt
    private val verifier = MutableStateFlow<SessionHistoryVerification?>(null)
    internal val historyVerifier = verifier.asStateFlow()

    internal fun refreshAfterVerification(request: SessionHistoryVerification) {
        val owner = activeOwner ?: return
        if (verifier.value !== request || readyOwner(owner.namespace) !== owner) return
        val previous = deviceTrustOperation
        // A minimized SAS exchange may finish while a status read or a phrase restore is
        // running. Supersede an old read, but never cancel a write. Recheck the exact owner.
        if (previous?.isActive == true && mutableDeviceTrust.value.busy) {
            viewModelScope.launch {
                previous.join()
                if (deviceTrustOperation === previous && verifier.value === request &&
                    readyOwner(owner.namespace) === owner) refreshDeviceTrust(owner, BackupReadOrigin.RECHECK)
            }
        } else {
            previous?.cancel()
            refreshDeviceTrust(owner, BackupReadOrigin.RECHECK)
        }
    }

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var activeOwner: LoginSessionOwner? = null
    private val mutableCalls = MutableStateFlow<RinloCallController?>(null)
    private var callWatcher: Job? = null
    internal val calls = mutableCalls.asStateFlow()
    private val restrictions = MemberAccess(getApplication())
    internal val memberFeatures = restrictions.state
    internal val featureNotice = restrictions.notices.state
    internal fun acknowledgeFeatures(notice: MemberFeatureNotice) {
        if (noticeFocus.value.foreground && readyOwner(notice.namespace)?.identity?.userId == notice.policy.userId)
            restrictions.notices.acknowledge(notice)
    }
    private var policyJob: Job? = null

    private fun watchMemberFeatures(owner: LoginSessionOwner) {
        policyJob?.cancel()
        restrictions.bind(owner)
        policyJob = viewModelScope.launch {
            launch {
                memberFeatures.collect { policy ->
                    if (activeOwner !== owner || policy.userId != owner.identity?.userId) return@collect
                    if (!policy.canCall) mutableCalls.value?.let { controller ->
                        controller.state.value?.let { controller.end(it.id) }
                        controller.groups?.setListForeground(false)
                    }
                    if (!policy.chat) {
                        AutoReplySession.stop(getApplication<Application>())
                        chatFiles.clearExternalShare()
                        chatFiles.closePreview()
                        chatCamera.close()
                        chatVoice.close()
                        chatLocation.close()
                        chat.closeRoom()
                    }
                    social.applyFeatures(policy)
                    systemNotices.applyRestrictions(owner.namespace, policy)
                }
            }
            noticeFocus.map { it.foreground }.distinctUntilChanged().collectLatest { foreground ->
                while (activeOwner === owner) {
                    restrictions.refresh(owner)
                    val next = memberFeatures.value.restrictions.values.mapNotNull { it.until }.minOrNull()
                    val cadence = when {
                        foreground -> 10_000L
                        mutableCalls.value?.state?.value != null -> 25_000L
                        else -> 180_000L
                    }
                    delay(minOf(cadence, next?.let { (it - System.currentTimeMillis() + 500L).coerceAtLeast(5000L) } ?: cadence))
                }
            }
        }
    }

    private fun closeCalls() {
        callWatcher?.cancel()
        callWatcher = null
        try {
            clearColdCall(getApplication<Application>())
        } finally {
            val current = mutableCalls.value
            mutableCalls.value = null
            current?.close()
        }
    }

    private fun startCalls(owner: LoginSessionOwner, wake: ForegroundMatrixWake) {
        // Cold sync already consumed the to-device event. Preserve only an opaque route so the
        // new SDK owner can ask for fresh authenticated state before honoring a pickup.
        GroupRingHandoff.prepare(getApplication<Application>(), owner.namespace)
        closeCalls()
        val signalling = MatrixSignalling(owner.session, checkNotNull(owner.identity), peerFor = { id ->
            directChat.first { state -> state.rooms.any { it.id == id } }.rooms.singleOrNull {
                it.id == id && it.membership == DirectMembership.JOINED && !it.isSelf && it.group == null
            }?.peerId
        }) { readyOwner(owner.namespace) === owner && memberFeatures.value.canCall }
        val controller = RinloCallController(getApplication<Application>(), signalling, owner.namespace,
            ownId = checkNotNull(owner.identity).userId)
        mutableCalls.value = controller
        callWatcher = viewModelScope.launch {
            launch {
                owner.session.committedSyncProgress(checkNotNull(owner.identity))
                    .catch { error ->
                        // A lost progress observation must not stop call delivery or presence.
                        // A wake without progress will take the bounded retry path.
                        if (error is CancellationException || error !is Exception && error !is LinkageError) throw error
                    }
                    .collect { wake.committed() }
            }
            launch {
                val ready = state.map { it.phase == LoginPhase.Ready && it.ownerNamespace == owner.namespace }
                    .distinctUntilChanged()
                launch {
                    combine(ready, noticeFocus.map { it.foreground }.distinctUntilChanged(), mediaOffline) {
                        signedIn, foreground, offline -> signedIn && foreground && !offline
                    }.distinctUntilChanged().collect { enabled ->
                        if (mutableCalls.value === controller) controller.groups?.setListForeground(enabled)
                    }
                }
                combine(controller.state.map { it?.stage.keepsPresenceActive() }.distinctUntilChanged(), ready) {
                    active, signedIn -> active && signedIn
                }.distinctUntilChanged().collect { active ->
                    if (mutableCalls.value === controller) social.setCallActive(owner.session, active)
                }
            }
            var projected = false
            combine(controller.state.map { it?.id }.distinctUntilChanged(),
                directChat.map { it.rooms }.distinctUntilChanged(), ::Pair).collect { (id, rooms) ->
                if (rooms.isNotEmpty()) projected = true
                if (projected && mutableCalls.value === controller) {
                    controller.groups?.validate(rooms)
                    // Idle siblings also need the verified room list to receive a move request.
                    controller.validateRooms(rooms)
                }
                if (id != null && mutableCalls.value === controller) {
                    chatFiles.stopVoice()
                    chatVoice.interruptForCall()
                }
            }
        }
    }

    @Volatile private var submittedPassword: CharArray? = null
    @Volatile private var submittedInviteCode: CharArray? = null
    @Volatile private var submittedVerificationCode: CharArray? = null
    @Volatile private var submittedRegistrationTicket: CharArray? = null
    @Volatile private var submittedEmailCode: CharArray? = null
    @Volatile private var submittedDevicePassword: CharArray? = null
    @Volatile private var submittedTrustSecrets: Pair<CharArray, CharArray?>? = null
    @Volatile private var cleared = false
    private var running = false
    private var operation: Job? = null
    private var signupEmailSend: Job? = null
    private var signupEmailCooldown: Job? = null
    private var signupTurnstileExpiresAt = 0L

    // Main thread, one registration form only. Do not cache the entered OTP,
    // Turnstile response, or any of these records in saved instance state.
    private class SignupMailbox {
        var challengeId: String? = null
        var ticket: CharArray? = null
        var expiresAt = 0L
        var resendAt = 0L

        fun clearProof() {
            ticket?.fill('\u0000')
            ticket = null
            challengeId = null
            expiresAt = 0L
        }
    }
    private val signupMailboxes = mutableMapOf<String, SignupMailbox>()
    private var nicknameOperation: Job? = null
    private var avatarOperation: Job? = null
    private val avatarCrop = AvatarCropRequests()
    internal val avatarCropRequest = avatarCrop.request
    private var chatPhotoPick: ChatPhotoPick? = null
    private val pendingPhotoCrop = MutableStateFlow<PickedPhotoCrop?>(null)
    internal val pickedPhotoCrop = pendingPhotoCrop.asStateFlow()
    private var devicesOperation: Job? = null
    private var deviceTrustOperation: Job? = null
    private var invalidationWatcher: Job? = null
    private var challengeTimeout: Job? = null
    private var challengeDeadline: Long? = null
    private var trustedLoginJob: Job? = null
    @Volatile private var trustedLoginRequest: TrustedDeviceLoginRequest? = null
    @Volatile private var accountAddition: AccountAddition? = null

    private data class AccountAddition(val original: LoginUiState, val expired: SavedRinloAccount?)
    private class ChatPhotoPick(
        val owner: LoginSessionOwner, val roomId: String, val token: String, val draftRevision: Long?, val imageId: Long?,
    )

    internal val diagnosticRuns = DiagnosticRuns(application, viewModelScope)

    init {
        // A minimized transfer can finish with no active home composition.
        viewModelScope.launch {
            verifier.collectLatest { request ->
                if (request != null) request.state.collect { step ->
                    if (step?.phase == HistoryVerificationPhase.FINISHED) refreshAfterVerification(request)
                }
            }
        }
        viewModelScope.launch {
            combine(state, mainAnnouncementWindow, AnnouncementWindows.secondaryVisible, AnnouncementWindows.owner) {
                login, main, secondary, host ->
                login.ownerNamespace.takeIf { login.phase == LoginPhase.Ready &&
                    (main || (secondary && host === this@LoginViewModel)) }
            }.distinctUntilChanged().collect { namespace ->
                val owner = namespace?.let(::readyOwner)
                announcements.setForegroundOwner(owner)
                banners.setForegroundOwner(owner)
            }
        }
        viewModelScope.launch {
            combine(state, administration.state) { login, admin ->
                val namespace = login.ownerNamespace.takeIf { login.phase == LoginPhase.Ready }
                namespace to (namespace != null && admin.administratorId != null && admin.administratorId == login.userId)
            }.distinctUntilChanged().collect { (namespace, isAdmin) -> diagnosticRuns.bind(namespace, isAdmin) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            sweepStaleMomentsViews(getApplication())
            sweepStaleMomentUploads(getApplication())
        }
        retry()
        viewModelScope.launch {
            val activeNamespace = state.map { login -> login.ownerNamespace.takeIf { login.phase == LoginPhase.Ready } }
                .distinctUntilChanged()
            val selectedRoom = directChat.map { chat ->
                chat.selectedRoomId?.takeIf { id ->
                    chat.rooms.any { it.id == id && it.membership == DirectMembership.JOINED }
                }
            }.distinctUntilChanged()
            combine(activeNamespace, AutoReplySession.state, aiRooms, selectedRoom) { namespace, automatic, rooms, selected ->
                Triple(namespace, automatic, selected?.let(rooms::get))
            }.collect { (namespace, automatic, helper) ->
                val owner = namespace?.let(::readyOwner)
                social.setForeground(owner != null && noticeFocus.value.foreground)
                if (owner == null) {
                    activeOwner?.let { social.setAssistancePresence(it.session, manual = false, automated = false) }
                    return@collect
                }
                val manual = helper?.let { it.masterEnabled && it.roomEnabled && it.configured && it.modelId.isNotBlank() } == true
                val automated = automatic.running && AutoReplySession.request?.let { running ->
                    running.roomId == automatic.roomId && running.isAllowed()
                } == true
                social.setAssistancePresence(owner.session, manual, automated)
            }
        }
        viewModelScope.launch {
            noticePreferences.collect { social.setNoticePreviewPreferences(it) }
        }
        viewModelScope.launch {
            BackgroundDelivery.route.collect { route ->
                if (route == DeliveryRoute.FCM) unconfirmedProvider.value = false
                mutableDeliveryCheck.update { it.currentOn(route) }
            }
        }
        // An additional sign-in is still using the original SDK lease until adoption.
        // Keep its delivery jobs alive, including a provider refresh already in progress.
        val receiving = state.map { notificationOwner() }.distinctUntilChanged()
        viewModelScope.launch {
            combine(receiving, noticeFocus.map { it.foreground }) { owner, foreground -> owner.takeIf { foreground } }
                .distinctUntilChanged().collectLatest { owner ->
                    if (owner == null) return@collectLatest
                    val identity = owner.identity ?: return@collectLatest
                    withContext(Dispatchers.IO) {
                        owner.ifReadyForPush(identity) {
                            if (noticeFocus.value.foreground && notificationOwner() === owner) {
                                BackgroundDelivery.restoreContinuity(application, owner.namespace, identity)
                            }
                        }
                    }
                }
        }
        viewModelScope.launch {
            val choices = combine(noticePreferences, deliveryMode) { prefs, mode ->
                PushSelection.from(prefs) to mode
            }.distinctUntilChanged()
            // Never cancel enrollment on backgrounding. An owner becoming ready or a token
            // rotating while hidden must still be processed. Resume also retries failed binds.
            val resume = noticeFocus.map { it.foreground }.distinctUntilChanged()
                .filter { it }.onStart { emit(false) }
            combine(receiving, choices, resume, RinloFirebaseTransport.tokenChanges) { owner, desired, _, _ ->
                owner to desired
            }.collectLatest { (owner, selection) ->
                if (owner == null || notificationOwner() !== owner) return@collectLatest
                val (desired, mode) = selection
                if (mode != deliveryMode.value) return@collectLatest
                if (desired.any) {
                    refreshPushRoute(
                        current = { notificationOwner() === owner && deliveryMode.value == mode &&
                            PushSelection.from(noticePreferences.value) == desired },
                        route = { BackgroundDelivery.route.value },
                    ) { deferred -> pushEnrollment.reconcile(owner, desired, deferFallback = deferred) }
                } else pushEnrollment.reconcile(owner, desired)
                if (mode.permitsFcm && desired.any && noticeFocus.value.foreground &&
                    withContext(Dispatchers.IO) { RinloFirebaseTransport.allowsProvider(application) } &&
                    BackgroundDelivery.route.value == DeliveryRoute.PERIODIC
                ) {
                    delay(30_000)
                    if (notificationOwner() === owner && BackgroundDelivery.route.value == DeliveryRoute.PERIODIC) {
                        pushEnrollment.reconcile(owner, desired)
                    }
                }
            }
        }
        viewModelScope.launch {
            val conversations = directChat.map { it.rooms to it.directory }.distinctUntilChanged()
            state.map { login ->
                // Preserve startup transitions even when there is no SDK yet. Once ready,
                // restart only on a new SDK instance, including reopening the same account.
                val owner = notificationOwner()
                owner to if (owner == null) login.phase else LoginPhase.Ready
            }.distinctUntilChanged().collectLatest { (owner, phase) ->
                if (owner == null) {
                    // Keep a cold wake through startup until the SDK confirms its owner.
                    if (state.value.phase == phase && phase !in setOf(
                            LoginPhase.CheckingStorage, LoginPhase.Restoring, LoginPhase.StartingSync,
                        )
                    ) {
                        systemNotices.clear()
                    }
                    return@collectLatest
                }
                if (notificationOwner() !== owner) return@collectLatest
                val namespace = owner.namespace
                val visibility = NoticeVisibility(namespace, noticeFocus, calls)
                val incoming = IncomingRequestNotices()
                val noticeInputs = combine(
                    social.activityNoticeCounts, social.chatNoticeCounts, noticePreferences, visibility.changes,
                    conversations,
                ) { counts, snapshot, options, focus, (rooms, directory) ->
                    val input = projectSystemNotices(counts, snapshot.counts, options, focus, rooms, directory,
                        snapshot.indexLoaded)
                    // Derive invitations from the same directory and focus as readiness. An
                    // independently collected empty list could retire a cold request first.
                    val suppress = focus.viewingContacts(namespace) || !options.systemAllowed ||
                        RinloNoticeKind.CONTACT !in options.enabled
                    val invitations = incoming.update(input.rooms, suppress)
                    if (suppress) input else input.copy(rooms = input.rooms.filterNot {
                        it.membership == DirectMembership.INVITED && !it.muted
                    } + invitations)
                }.distinctUntilChanged()
                val contacts = MutableStateFlow(ContactNoticeSet())
                coroutineScope {
                    launch { collectContactNotices(owner, contacts, visibility) }
                    launch {
                        // Home keeps the original SDK alive. Its service cannot open another
                        // encrypted store and the UI's slow reconciliation alone misses bursts.
                        // The outer collector already tracks the notification owner. A sign-in
                        // form for another account covers the UI without retiring that owner.
                        // Keep the authenticated wait across Home, in-app browsing and brief overlays.
                        // Pausing direct delivery or changing network/owner still cancels this exact wait.
                        BackgroundDelivery.receiverRoute.collectLatest { route ->
                            if (route != null && notificationOwner() === owner) listenForDirectHints(owner, route)
                        }
                    }
                    launch {
                        // A minimized Activity can still own the SDK while the opt-in foreground
                        // service waits for its lease. Keep the same directory cadence in that gap.
                        combine(noticeFocus, BackgroundDelivery.connected, noticePreferences) { focus, connected, options ->
                            focus.foreground || connected && options.systemAllowed && RinloNoticeKind.CONTACT in options.enabled
                        }.distinctUntilChanged().collectLatest { enabled ->
                            if (enabled) while (notificationOwner() === owner) {
                                owner.session.tryRefreshAdminUpdates()
                                if (!noticeFocus.value.foreground) refreshAppealsAfterWake(owner)
                                delay(120_000L)
                            }
                        }
                    }
                    launch {
                        val id = owner.identity?.userId ?: return@launch
                        contactUpdates(owner).map { latestAdminGrant(id, it) }.distinctUntilChanged().collect { granted ->
                            if (granted != null && readyOwner(namespace) === owner && noticeFocus.value.foreground &&
                                granted != (administration.state.value.administratorId == id)
                            ) administration.revisitAccount(owner)
                        }
                    }
                    val contactInput = combine(contacts, contactUpdates(owner)) { status, updates -> status to updates }
                    combine(noticeInputs, social.activityNoticePreviews, contactInput, ::Triple)
                        .collectLatest delivery@{ (input, activity, joinedContacts) ->
                            val (contactResults, updates) = joinedContacts
                            val current = visibility.authorization(input.focus) { notificationOwner() === owner }
                            if (!current.runIfCurrent {}) return@delivery
                            val interactions = activity.filterKeys {
                                input.preferences.systemAllowed && it in input.preferences.enabled && !input.viewingActivity
                            }
                            val previews = buildNoticePreviews(emptyList(), emptyMap(), null, interactions)
                            val viewingContacts = input.focus.viewingContacts(namespace)
                            val published = systemNotices.updateMatrix(
                                namespace, input.rooms, input.unread,
                                contactResults.previews, contactResults.count, input.preferences, current,
                                clearDecisions = viewingContacts,
                                updates = updates,
                                activeRoomId = input.activeRoomId,
                                ownId = checkNotNull(owner.identity).userId,
                                chatsReady = input.chatsReady,
                            )
                            // A foreground owner can take over after the service committed its
                            // sync cursor. Keep those exact IDs retryable until this publication.
                            val handled = contactResults.handoffs
                            if (published && handled.isNotEmpty() && owner.session.confirmContactDecisions(handled)) {
                                contacts.update { it.copy(handoffs = it.handoffs - handled) }
                            }
                            if (current.runIfCurrent {}) {
                                systemNotices.update(
                                    input.counts, input.preferences, input.viewingActivity, previews, scope = namespace,
                                    activities = activity, interactionsOnly = true, ownId = checkNotNull(owner.identity).userId,
                                )
                            }
                        }
                }
            }
        }
    }

    private suspend fun collectContactNotices(
        owner: LoginSessionOwner, contacts: MutableStateFlow<ContactNoticeSet>, visibility: NoticeVisibility,
    ) =
        coroutineScope {
            val namespace = owner.namespace
            launch {
                visibility.changes.map { it.viewingContacts(namespace) }.distinctUntilChanged().collect { visible ->
                    if (visible && notificationOwner() === owner) {
                        val handled = contacts.value.handoffs
                        contacts.value = ContactNoticeSet()
                        if (handled.isNotEmpty()) owner.session.confirmContactDecisions(handled)
                    }
                }
            }
            noticePreferences.map { it.systemAllowed && RinloNoticeKind.CONTACT in it.enabled }
                .distinctUntilChanged().collectLatest { enabled ->
                    if (!enabled) {
                        contacts.value = ContactNoticeSet()
                        owner.session.pauseContactInvitationDecisions()
                        return@collectLatest
                    }
                    owner.session.observeContactInvitationDecisions().catch { failure ->
                        if (failure is CancellationException) throw failure
                    }.collect { decision ->
                        if (notificationOwner() !== owner) return@collect
                        val preview = decision.contactPreview()
                        if (notificationOwner() !== owner) return@collect
                        val handoff = owner.session.pendingContactDecision(decision.eventId)
                        if (visibility.current.viewingContacts(namespace)) {
                            if (handoff) owner.session.confirmContactDecisions(setOf(decision.eventId))
                        } else {
                            contacts.update {
                                val nextCount = if (it.count == Int.MAX_VALUE) it.count else it.count + 1
                                it.copy(count = nextCount,
                                    previews = (listOf(preview) + it.previews).take(NoticePreviewLimit),
                                    handoffs = if (handoff) it.handoffs + decision.eventId else it.handoffs)
                            }
                        }
                    }
                }
        }

    internal fun textDrafts(namespace: String, userId: String): MutableMap<String, String>? =
        if (readyOwner(namespace)?.identity?.userId == userId) chatTextDrafts.forAccount(namespace, userId) else null

    internal fun readingSession(namespace: String, userId: String) =
        if (readyOwner(namespace)?.identity?.userId == userId) chatTextDrafts.readingForAccount(namespace, userId) else null

    internal fun aiDrafts(namespace: String, userId: String): MutableMap<String, Boolean>? =
        if (readyOwner(namespace)?.identity?.userId == userId) chatTextDrafts.generatedForAccount(namespace, userId) else null

    internal fun profileCards(namespace: String, administrator: Boolean): ProfileCardSharing? {
        val owner = readyOwner(namespace) ?: return null
        val self = owner.identity?.userId ?: return null
        fun current() = readyOwner(namespace) === owner && memberFeatures.value.chat &&
            (administration.state.value.administratorId == self) == administrator
        val destinations = ShareRoomIndex()
        return ProfileCardSharing(self, administrator, ::current) { target, card ->
            // The profile may have been opened from a different room. Bind the exact
            // reviewed destination and public identity, never the selected conversation.
            val page = moments.value
            val identity = page.profile?.user
            val rooms = directChat.value.rooms
            val live = destinations.resolve(rooms, target.id)
            if (!current() || page.ownUserId != self || page.route != MomentsRoute.Profile(card.userId) ||
                identity == null || identity.userId != card.userId || identity.nickname != card.nickname ||
                identity.avatarUrl != card.avatarUrl || target.membership != DirectMembership.JOINED ||
                live == null || live.membership != DirectMembership.JOINED || live.peerId != target.peerId ||
                live.isSelf != target.isSelf || (live.group == null) != (target.group == null)
            ) return@ProfileCardSharing false
            if (!administrator && (card.userId == self || page.directContactStates[card.userId] != DirectMembership.JOINED ||
                    rooms.none { it.peerId == card.userId && !it.isSelf && it.group == null && it.membership == DirectMembership.JOINED })
            ) return@ProfileCardSharing false
            currentCoroutineContext().ensureActive()
            // The encrypted dispatch rechecks the recipient audience, current card and
            // friendship/admin authorization at every attempt. An uncertain write is never retried here.
            try {
                owner.session.sendDirectContactCard(target.id, card)
                true
            } catch (error: io.github.kangqiovo.rinlo.chat.DirectChatFailure) {
                if (error.reason != io.github.kangqiovo.rinlo.chat.DirectChatFailureReason.INVALID_CONTACT) throw error
                false
            }
        }
    }

    internal fun contactCards(namespace: String, room: String?, administrator: Boolean): ChatContactCards? {
        if (room == null) return null
        val owner = readyOwner(namespace) ?: return null
        val self = owner.identity?.userId ?: return null
        fun current() = readyOwner(namespace) === owner && memberFeatures.value.chat &&
            (administration.state.value.administratorId == self) == administrator &&
            directChat.value.let { snapshot -> snapshot.selectedRoomId == room &&
                snapshot.rooms.any { it.id == room && it.membership == DirectMembership.JOINED } }
        fun contacts() = directChat.value.rooms.asSequence().filter {
            it.group == null && !it.isSelf && it.peerId != self && it.membership == DirectMembership.JOINED
        }.map { it.peerId }.toSet()
        // Keep only the public snapshot for the current room. A send never trusts caller-provided labels.
        var candidates = emptyMap<String, io.github.kangqiovo.rinlo.chat.DirectContactCard>()
        return ChatContactCards(
            isAdmin = administrator,
            load = {
                candidates = emptyMap()
                check(current())
                val people = owner.session.shareableCards(contacts(), administrator)
                check(current())
                val allowed = if (administrator) people else {
                    val joined = contacts()
                    people.filter { it.contact && it.card.userId in joined }
                }
                candidates = allowed.associate { it.card.userId to it.card }
                allowed.map { ChatCardCandidate(it.card, it.contact, it.test, it.banned) }
            },
            send = { roomId, id ->
                val card = candidates[id]
                room == roomId && card != null && current() && (administrator || id in contacts()) &&
                    manualChatSend(room) { chat.sendContactCard(room, card) }
            },
        )
    }

    fun openRoom(roomId: String) { if (memberFeatures.value.chat) chat.openRoom(roomId) }
    fun closeRoom() = chat.closeRoom()
    internal fun searchLocalChatHistory(
        namespace: String, roomId: String, query: String, after: String?,
    ) = searchChatHistory(namespace, roomId, ChatHistoryQuery(query), after)

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun searchChatHistory(
        namespace: String, roomId: String, query: ChatHistoryQuery, after: String?,
        inbox: Boolean = false,
    ): Flow<ChatHistorySearchPage> {
        val empty = flowOf(ChatHistorySearchPage(emptyList(), complete = true))
        val owner = readyOwner(namespace) ?: return empty
        return combine(state, directChat, memberFeatures) { login, conversation, features ->
            if (login.phase == LoginPhase.Ready && login.ownerNamespace == namespace &&
                activeOwner === owner && features.chat && (inbox || conversation.selectedRoomId == roomId)
            ) conversation.rooms.firstOrNull { it.id == roomId }?.membership else null
        }.distinctUntilChanged().flatMapLatest { membership ->
            when (membership) {
                DirectMembership.JOINED -> owner.session.searchDirectHistory(roomId, query, after, inbox) { messageWebPage(it) != null }
                DirectMembership.ARCHIVED -> if (inbox && !query.includeOlder)
                    owner.session.searchArchivedInbox(roomId, query, after) else empty
                else -> empty
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun groupHistory(namespace: String, roomId: String): Flow<io.github.kangqiovo.rinlo.chat.GroupHistoryState> {
        val empty = flowOf(io.github.kangqiovo.rinlo.chat.GroupHistoryState(canLoadOlder = false))
        val owner = readyOwner(namespace) ?: return empty
        return combine(state, directChat, memberFeatures) { login, conversation, features ->
            features.chat && login.phase == LoginPhase.Ready && login.ownerNamespace == namespace &&
                activeOwner === owner && conversation.selectedRoomId == roomId && conversation.rooms.any {
                    it.id == roomId && it.group != null && it.membership == DirectMembership.JOINED
                }
        }.distinctUntilChanged().flatMapLatest { allowed -> if (allowed) owner.session.observeGroupHistory(roomId) else empty }
    }

    internal fun inboxRedactions(namespace: String): Flow<Pair<String, String>> =
        readyOwner(namespace)?.session?.observeInboxRedactions() ?: kotlinx.coroutines.flow.emptyFlow()

    internal fun loadGroupHistory(namespace: String, roomId: String) {
        val owner = readyOwner(namespace) ?: return
        val conversation = directChat.value
        if (memberFeatures.value.chat && conversation.selectedRoomId == roomId && conversation.rooms.any {
                it.id == roomId && it.group != null && it.membership == DirectMembership.JOINED
            }) owner.session.requestGroupHistory(roomId)
    }

    /** Search never downloads an attachment. The SDK revalidates the encrypted event and its audience. */
    internal suspend fun cachedHistoryThumbnail(namespace: String, roomId: String, message: DirectMessage): ByteArray? {
        val eventId = message.eventId ?: return null
        val owner = readyOwner(namespace) ?: return null
        fun current() = readyOwner(namespace) === owner && directChat.value.let { chat ->
            chat.selectedRoomId == roomId && chat.lastRedactedEventId != eventId &&
                chat.rooms.any { it.id == roomId && it.membership == DirectMembership.JOINED }
        }
        if (!current()) return null
        val bytes = when {
            message.image -> owner.session.loadDirectImage(roomId, eventId, preview = false, cacheOnly = true)
            message.file?.isVideo == true -> owner.session.loadChatFilePoster(roomId, eventId, cacheOnly = true)
            else -> null
        } ?: return null
        if (current()) return bytes
        bytes.fill(0)
        return null
    }

    fun requestContact(userId: String) = chat.requestContact(userId)
    internal fun requestSelfChat(namespace: String, expectedOwner: String) {
        if (!memberFeatures.value.chat) return
        val owner = readyOwner(namespace) ?: return
        val identity = owner.identity?.takeIf { it.userId == expectedOwner } ?: return
        chat.requestSelfChat(owner.session, identity.userId)
    }
    fun acceptContact(roomId: String) = chat.acceptContact(roomId)
    fun declineContact(roomId: String) = chat.declineContact(roomId)
    fun removeContact(roomId: String, peerId: String) = chat.removeContact(roomId, peerId)
    suspend fun sendMessage(roomId: String, text: String, replyTo: String?, originalQuality: Boolean): Boolean =
        sendComposerMessage(roomId, text, replyTo, originalQuality, aiGenerated = false)

    internal suspend fun sendNotoEmoji(
        namespace: String, roomId: String, code: String, replyTo: String?, animated: Boolean,
    ): Boolean {
        val owner = readyOwner(namespace) ?: return false
        return manualChatSend(roomId) {
            chatFiles.sendNotoEmoji(owner.session, roomId, code, replyTo, animated) {
                readyOwner(namespace) === owner && memberFeatures.value.chat
            }
        }
    }

    internal suspend fun sendAiDraft(roomId: String, text: String, replyTo: String?, originalQuality: Boolean): Boolean =
        sendComposerMessage(roomId, text, replyTo, originalQuality, aiGenerated = true)

    private suspend fun sendComposerMessage(
        roomId: String, text: String, replyTo: String?, originalQuality: Boolean, aiGenerated: Boolean,
    ): Boolean {
        if (!memberFeatures.value.chat) return false
        if (chatFiles.hasDraft(roomId)) return chatFiles.sendDraft(roomId, text, replyTo, originalQuality, aiGenerated)
        return chat.sendMessage(roomId, text, replyTo, originalQuality, aiGenerated)
    }

    private suspend fun manualChatSend(roomId: String, send: suspend () -> Boolean): Boolean =
        memberFeatures.value.chat && sendManualReply(roomId, { AutoReplySession.request }, send)

    internal suspend fun reportMessage(namespace: String, roomId: String, eventId: String, category: ReportCategory) =
        if (readyOwner(namespace) != null) chat.reportMessage(roomId, eventId, category) else ReportOutcome.UNAVAILABLE

    internal fun recallMessage(roomId: String, eventId: String) = chat.recallMessage(roomId, eventId)
    internal fun observeRecallSelection(namespace: String, roomId: String, eventIds: Set<String>) =
        if (readyOwner(namespace) != null) chat.observeRecallSelection(roomId, eventIds) else flowOf(emptyList())
    internal suspend fun recallSelectedMessages(namespace: String, roomId: String, eventIds: Set<String>) =
        if (readyOwner(namespace) != null) chat.recallSelected(roomId, eventIds) else emptyList()
    internal suspend fun createGroup(name: String, users: Set<String>): String? = chat.createGroup(name, users)

    internal fun changeGroup(namespace: String, roomId: String, action: GroupSettingsAction) {
        val owner = readyOwner(namespace) ?: return
        val ownId = owner.identity?.userId ?: return
        chat.changeGroup(owner.session, ownId, roomId, action)
    }

    internal suspend fun stageChatImage(roomId: String, bytes: ByteArray): Boolean = chat.stageImage(roomId, bytes)

    internal fun beginChatPhotoPicker(namespace: String, roomId: String): String? {
        val owner = readyOwner(namespace) ?: return null
        if (chatPhotoPick != null || pendingPhotoCrop.value != null || chat.state.value.selectedRoomId != roomId ||
            chatFiles.progress.value != null
        ) return null
        val token = java.util.UUID.randomUUID().toString()
        chatPhotoPick = ChatPhotoPick(owner, roomId, token,
            chatFiles.draft.value?.takeIf { it.roomId == roomId }?.revision, directChat.value.imageDraft?.id)
        return token
    }

    internal fun acceptChatPhotoPicker(token: String, photos: List<Uri>) {
        val pick = chatPhotoPick?.takeIf { it.token == token } ?: return
        chatPhotoPick = null
        if (photos.isEmpty() || pendingPhotoCrop.value != null || readyOwner(pick.owner.namespace) !== pick.owner ||
            chat.state.value.selectedRoomId != pick.roomId
        ) return
        if (chatFiles.draft.value?.takeIf { it.roomId == pick.roomId }?.revision != pick.draftRevision ||
            directChat.value.imageDraft?.id != pick.imageId
        ) {
            chatFiles.report(ChatFileFeedback.QueueChanged)
            return
        }
        val review = ChatPickedMediaReview(photos, pick.draftRevision, previousImageId = pick.imageId)
        pendingPhotoCrop.value = PickedPhotoCrop(pick.owner, PickedPhotoDestination.Chat(pick.roomId, review), review.photos)
    }

    internal fun reviewChatMedia(namespace: String, roomId: String, revision: Long) {
        val owner = readyOwner(namespace) ?: return
        if (chatPhotoPick != null || pendingPhotoCrop.value != null || chat.state.value.selectedRoomId != roomId) return
        val items = chatFiles.pendingMedia(owner.session, roomId, revision) ?: return
        val review = ChatPickedMediaReview(items.map { it.uri }, revision, items)
        pendingPhotoCrop.value = PickedPhotoCrop(owner, PickedPhotoDestination.Chat(roomId, review), review.photos)
    }

    internal fun confirmChatMedia(request: PickedPhotoCrop) {
        val destination = request.destination as? PickedPhotoDestination.Chat ?: return
        val items = destination.review.snapshot() ?: return
        if (!isPickedPhotoCropCurrent(request)) return
        val room = destination.roomId
        if (directChat.value.imageDraft?.id == destination.review.previousImageId &&
            chatFiles.stageMedia(request.owner.session, room, destination.review.previousRevision, items)
        ) {
            clearChatImage(room)
            pendingPhotoCrop.value = null
        } else {
            chatFiles.report(ChatFileFeedback.Unavailable)
        }
    }

    internal fun isPickedPhotoCropCurrent(request: PickedPhotoCrop): Boolean =
        pendingPhotoCrop.value === request && readyOwner(request.owner.namespace) === request.owner &&
            when (val destination = request.destination) {
                is PickedPhotoDestination.Chat -> chat.state.value.selectedRoomId == destination.roomId
                is PickedPhotoDestination.Moments -> social.currentMediaPick(request.owner.session, destination.pick.token) != null
            }

    internal fun dismissPickedPhotoCrop(request: PickedPhotoCrop) {
        if (pendingPhotoCrop.value !== request) return
        pendingPhotoCrop.value = null
        val destination = request.destination as? PickedPhotoDestination.Moments ?: return
        completeMomentsPick(destination.pick.token, emptyList())
    }

    internal fun confirmPickedPhotoCrop(request: PickedPhotoCrop, region: PhotoCropRegion?) {
        val destination = request.destination as? PickedPhotoDestination.Moments ?: return
        if (!isPickedPhotoCropCurrent(request)) {
            dismissPickedPhotoCrop(request)
            return
        }
        val regions = if (region == null) request.regions else request.regions + (request.photo to region)
        if (request.index + 1 < request.photos.size) {
            pendingPhotoCrop.value = request.copy(index = request.index + 1, regions = regions)
            return
        }
        pendingPhotoCrop.value = null
        completeMomentsPick(destination.pick.token, request.photos, crops = regions, liveCover = destination.liveCover)
    }

    internal fun openChatCamera(namespace: String, roomId: String): Boolean =
        readyOwner(namespace)?.let { chatCamera.open(it, roomId) } == true
    internal fun beginChatCameraCapture(): Uri? = chatCamera.beginCapture()
    internal fun finishChatCameraCapture(taken: Boolean, unavailable: Boolean = false) = chatCamera.onCaptureResult(taken, unavailable)
    internal fun retryCameraPhoto() = chatCamera.retrySend()
    internal fun closeChatCamera() = chatCamera.close()
    internal fun openChatVoice(namespace: String, roomId: String): Boolean =
        readyOwner(namespace)?.let { chatVoice.open(it, roomId) } == true
    internal fun mapRoute(namespace: String): io.github.kangqiovo.rinlo.ui.RinloMapRoute? {
        val owner = readyOwner(namespace)?.takeIf { it.session.supportsMapRelay } ?: return null
        val identity = owner.identity ?: return null
        return { zoom, x, y ->
            if (readyOwner(namespace) !== owner) null
            else try {
                owner.session.mapTile(identity, zoom, x, y).takeIf { readyOwner(namespace) === owner }
            } catch (failure: java.io.IOException) {
                if (readyOwner(namespace) === owner) throw failure else null
            }
        }
    }

    internal fun openChatLocation(namespace: String, roomId: String): Boolean =
        readyOwner(namespace)?.let { chatLocation.open(it, roomId) } == true
    internal fun beginChatLocationLookup(): Boolean = chatLocation.beginLookup()
    internal fun finishChatLocationPermission(granted: Boolean) = chatLocation.onPermissionResult(granted)
    internal fun setChatLocationCoordinates(latitude: String, longitude: String) = chatLocation.updateCoordinates(latitude, longitude)
    internal fun confirmChatLocation(location: DirectLocation) = chatLocation.confirm(location)
    internal fun cancelChatLocationLookup() = chatLocation.cancelLookup()
    internal fun closeChatLocation() = chatLocation.close()
    internal fun draftChatImage(roomId: String, draftId: Long): ByteArray? = chat.draftImage(roomId, draftId)
    internal fun clearChatImage(roomId: String) = chat.clearImage(roomId)
    internal suspend fun loadChatImage(roomId: String, eventId: String, preview: Boolean): ByteArray? =
        chat.loadImage(roomId, eventId, preview)
    internal suspend fun forwardChatMessage(
        namespace: String,
        operation: String,
        roomId: String,
        eventId: String,
        target: String,
    ): MessageForwardResult {
        val owner = readyOwner(namespace) ?: return MessageForwardResult.AuthorizationChanged
        if (chat.state.value.selectedRoomId != roomId) return MessageForwardResult.SourceUnavailable
        val result = owner.session.forwardMessage(operation, roomId, eventId, target)
        return if (readyOwner(namespace) === owner) result else MessageForwardResult.AuthorizationChanged
    }

    internal suspend fun forwardMergedMessages(
        namespace: String,
        operation: String,
        roomId: String,
        eventIds: List<String>,
        target: String,
    ): MergedForwardResult {
        val owner = readyOwner(namespace) ?: return MergedForwardResult.Rejected(MergedForwardFailure.AUTHORIZATION_CHANGED)
        if (chat.state.value.selectedRoomId != roomId) return MergedForwardResult.Rejected(MergedForwardFailure.SOURCE_UNAVAILABLE)
        val result = owner.session.forwardMerged(operation, roomId, eventIds, target)
        return if (readyOwner(namespace) === owner) result
        else MergedForwardResult.Rejected(MergedForwardFailure.AUTHORIZATION_CHANGED)
    }

    internal fun observeForwardedRecord(namespace: String, roomId: String, eventId: String) =
        readyOwner(namespace)?.session?.observeForwardedRecord(roomId, eventId) ?: flowOf(null)

    internal suspend fun readForwardedRecord(namespace: String, roomId: String, eventId: String): ForwardedRecord? {
        val owner = readyOwner(namespace) ?: return null
        if (chat.state.value.selectedRoomId != roomId) return null
        val record = owner.session.readForwardedRecord(roomId, eventId)
        return record.takeIf { readyOwner(namespace) === owner && chat.state.value.selectedRoomId == roomId }
    }
    internal fun setSocialForeground(foreground: Boolean) {
        restrictions.notices.setForeground(foreground)
        social.setForeground(foreground && mutableState.value.phase == LoginPhase.Ready)
        if (foreground) mutableState.value.ownerNamespace?.let(::refreshNickname)
        noticeFocus.update { it.copy(foreground = foreground) }
    }
    internal fun markSocialInteraction() {
        val namespace = mutableState.value.ownerNamespace ?: return
        readyOwner(namespace)?.let { social.markUserInteraction(it.session) }
    }
    internal fun watchAnnouncements(foreground: Boolean) { mainAnnouncementWindow.value = foreground }
    internal fun cancelOpeningAnnouncement() = announcements.cancelOpening()

    internal fun ownsAnnouncement(namespace: String, notice: AnnouncementNotice): Boolean =
        readyOwner(namespace)?.let { announcements.isCurrent(it, notice) } == true

    internal fun openAnnouncement(token: String) = announcements.open(token)

    internal fun dismissAnnouncement(namespace: String, announcement: io.github.kangqiovo.rinlo.session.ManagedAnnouncement) {
        readyOwner(namespace)?.let { announcements.dismiss(it, announcement) }
    }
    internal fun setVisiblePresenceUsers(namespace: String, source: Any, userIds: Set<String>) {
        // A disposed viewport may finish after the login form has opened for another account.
        val owner = if (userIds.isEmpty()) activeOwner?.takeIf { it.namespace == namespace } else readyOwner(namespace)
        owner?.let { social.setPresenceTargets(it.session, source, userIds) }
    }
    internal fun setNoticeFocus(namespace: String, roomId: String?, activity: Boolean) {
        if (readyOwner(namespace) == null) return
        noticeFocus.update { it.copy(pageNamespace = namespace, roomId = roomId, activity = activity) }
    }
    internal fun setContactsNoticeVisibility(namespace: String, visible: Boolean) {
        noticeFocus.update { focus ->
            when {
                visible && readyOwner(namespace) != null -> focus.copy(contactsNamespace = namespace)
                !visible && focus.contactsNamespace == namespace -> focus.copy(contactsNamespace = null)
                else -> focus
            }
        }
    }
    internal fun setNoticeEnabled(kind: RinloNoticeKind, enabled: Boolean) {
        updateNoticePermission(systemNotices.setEnabled(kind, enabled))
    }
    internal fun refreshNoticePermission() {
        updateNoticePermission(systemNotices.read())
    }

    private fun updateNoticePermission(preferences: RinloNoticePreferences) {
        if (mutableNoticePreferences.value != preferences) {
            if (!preferences.systemAllowed || RinloNoticeKind.CONTACT !in preferences.enabled) {
                AdminAppealNotices.clear(getApplication<Application>())
            }
            // Only a different subscription restarts reconciliation. A change within
            // the same subscription (e.g. likes vs comments) must finish its check.
            if (PushSelection.from(mutableNoticePreferences.value) != PushSelection.from(preferences)) {
                deliveryCheckJob?.cancel()
                deliveryCheckJob = null
                mutableDeliveryCheck.value = null
            }
            if (!PushSelection.from(preferences).matrix) {
                BackgroundDelivery.setConnected(getApplication<Application>(), false)
            }
        }
        mutableNoticePreferences.value = preferences
    }

    internal fun pauseDelivery(namespace: String, failed: () -> Unit) {
        val owner = readyOwner(namespace) ?: return
        if (!choosingDelivery.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val paused = withContext(Dispatchers.IO) {
                    readyOwner(namespace) === owner && BackgroundDelivery.pause(getApplication(), owner)
                }
                if (!paused && readyOwner(namespace) === owner) failed()
            } finally {
                choosingDelivery.value = false
            }
        }
    }

    internal fun chooseDelivery(namespace: String, mode: DeliveryMode, failed: () -> Unit) {
        val owner = readyOwner(namespace) ?: return
        if (!noticeFocus.value.foreground || deliveryCheckJob?.isActive == true ||
            !choosingDelivery.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                refreshNoticePermission()
                val previousFallback = deliveryMode.value.fellBackFromProvider(BackgroundDelivery.route.value)
                val (saved, failedRegistration) = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    val unconfirmed = previousFallback && RinloFirebaseTransport.available(app)
                    val switched = noticeFocus.value.foreground && readyOwner(namespace) === owner &&
                        BackgroundDelivery.choose(app, owner, mode)
                    switched to unconfirmed
                }
                if (activeOwner !== owner) return@launch
                if (saved) {
                    unconfirmedProvider.value = mode != DeliveryMode.FCM &&
                        (unconfirmedProvider.value || failedRegistration || deliveryCheck.value == DeliveryCheck.UNCONFIRMED)
                    mutableDeliveryCheck.value = null
                    mutableDeliveryMode.value = mode
                } else if (readyOwner(namespace) === owner) failed()
            } finally {
                choosingDelivery.value = false
            }
        }
    }

    internal fun checkDelivery(namespace: String) {
        val owner = readyOwner(namespace) ?: return
        if (!noticeFocus.value.foreground || deliveryCheckJob?.isActive == true || choosingDelivery.value) return
        refreshNoticePermission()
        mutableDeliveryCheck.value = DeliveryCheck.CHECKING
        deliveryCheckJob = viewModelScope.launch {
            try {
                val result = pushEnrollment.verify(owner)
                if (activeOwner === owner && coroutineContext[Job]?.isActive == true &&
                    mutableDeliveryCheck.value == DeliveryCheck.CHECKING) {
                    mutableDeliveryCheck.value = result.currentOn(BackgroundDelivery.route.value)
                }
            } finally {
                // Adding another login can hide the original screen while its owner remains active.
                // Never strand its radios in CHECKING or change a later owner's result.
                if (activeOwner === owner && deliveryCheckJob === coroutineContext[Job]) {
                    mutableDeliveryCheck.compareAndSet(DeliveryCheck.CHECKING, null)
                }
            }
        }
    }

    internal suspend fun resolveActivityNotice(namespace: String, target: NoticeDestination): MomentsActivity? {
        val owner = readyOwner(namespace) ?: return null
        if (target.scope != namespace || target.activityKey == null) return null
        return social.resolveActivityNotice(owner.session, namespace, target)?.takeIf { readyOwner(namespace) === owner }
    }
    internal fun momentsAction(action: MomentsAction, pick: (MomentsPickerTarget, Int) -> Unit = { _, _ -> }) {
        // A departing screen can still deliver an input callback while its account is being saved.
        val owner = mutableState.value.ownerNamespace?.let(::readyOwner) ?: return
        if (!memberFeatures.value.permits(action)) return
        if (action !is MomentsAction.ModerateDeletePost) {
            social.action(action, pick)
            return
        }
        val identity = owner.identity ?: return
        if (administration.state.value.administratorId != identity.userId) return
        social.action(action, pick) { postId ->
            check(readyOwner(owner.namespace) === owner)
            try {
                administration.authorizedWrite(owner, identity) { it.deleteMoment(postId, postId) }
            } catch (failure: AdminFailure) {
                if (failure.kind == AdminFailureKind.FORBIDDEN || failure.kind == AdminFailureKind.UNAUTHENTICATED) {
                    administration.checkAccess()
                }
                throw failure
            }
        }
    }
    internal fun beginMomentsPick(namespace: String, target: MomentsPickerTarget, limit: Int): MomentsPickerLaunch? =
        readyOwner(namespace)?.let { social.beginMediaPick(it.session, target, limit) }

    internal fun acceptMomentsPhotoPicker(token: String, selection: List<Uri>, launchFailed: Boolean) {
        val owner = mutableState.value.ownerNamespace?.let(::readyOwner)
        val pick = owner?.let { social.currentMediaPick(it.session, token) }
        if (owner == null || pick == null) {
            completeMomentsPick(token, emptyList())
            return
        }
        if (launchFailed || selection.isEmpty() || selection.size > pick.limit * 2) {
            completeMomentsPick(token, selection, launchFailed)
            return
        }
        if (pendingPhotoCrop.value != null) {
            completeMomentsPick(token, emptyList())
            return
        }
        if (pick.target == MomentsPickerTarget.BANNER) {
            viewModelScope.launch {
                val item = try {
                    inspectMomentsSelection(getApplication<Application>(), selection.distinct()).singleOrNull()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (social.currentMediaPick(owner.session, token) != pick) return@launch
                if (item == null || item.kind == io.github.kangqiovo.rinlo.ui.MomentsMediaKind.VIDEO) {
                    completeMomentsPick(token, emptyList(), launchFailed = true)
                } else if (pendingPhotoCrop.value == null) {
                    // A matching MOV belongs to the still. Preview and confirm the pair only once.
                    val destination = PickedPhotoDestination.Moments(pick, liveCover = item.takeIf { it.motion })
                    pendingPhotoCrop.value = PickedPhotoCrop(owner, destination, listOf(Uri.parse(item.uri)))
                } else completeMomentsPick(token, emptyList())
            }
        } else completeMomentsPick(token, selection)
    }

    private fun completeMomentsPick(
        token: String, selection: List<Uri>, launchFailed: Boolean = false, crops: Map<Uri, PhotoCropRegion> = emptyMap(),
        liveCover: io.github.kangqiovo.rinlo.ui.MomentsLocalMedia? = null,
    ) {
        val owner = mutableState.value.ownerNamespace?.let(::readyOwner)
        social.completeMediaPick(owner?.session, token, selection, launchFailed) { api, uri, banner ->
            uploadPickedMoment(getApplication<Application>(), api, uri, banner, crops[uri],
                motion = liveCover?.motion == true, companion = liveCover?.pairedVideoUri?.let(Uri::parse))
        }
    }

    internal fun leaveMomentsMediaDraft() {
        if (pendingPhotoCrop.value?.destination is PickedPhotoDestination.Moments) pendingPhotoCrop.value = null
        social.leaveMediaDraft()
    }
    internal suspend fun loadPublishOrigin(namespace: String, userId: String): io.github.kangqiovo.rinlo.ui.MomentsPublishOrigin? {
        val owner = readyOwner(namespace) ?: return null
        fun current() = readyOwner(namespace) === owner && state.value.userId == userId &&
            moments.value.ownUserId == userId && moments.value.route is MomentsRoute.Compose
        if (!current()) return null
        return MomentsApi(owner.session).publishOrigin(userId).takeIf { current() }
    }

    internal fun cachedMomentsVideoCover(namespace: String, id: String): ImageBitmap? =
        readyOwner(namespace)?.let { social.cachedVideoCover(it.session, id) }

    internal suspend fun loadMomentsImage(namespace: String, id: String, preview: Boolean): ImageBitmap? {
        val owner = readyOwner(namespace) ?: return null
        return social.loadImage(id, preview).takeIf { readyOwner(namespace) === owner }
    }
    internal suspend fun loadAnimatedBanner(namespace: String, media: MomentsMediaReference): ByteArray? {
        val owner = withContext(Dispatchers.Main.immediate) { readyOwner(namespace) } ?: return null
        fun current(): Boolean {
            val page = moments.value
            if (media.motion && media.contentType == "image/jpeg") {
                val photo = page.route as? MomentsRoute.Photo
                return if (photo != null) photo.imageId == media.id && photo.media == media
                    else page.visibleAttachment(media.id) == media
            }
            val profile = page.profile ?: return false
            return (page.route as? MomentsRoute.Profile)?.userId == profile.user.userId &&
                profile.bannerImageId == media.id && profile.bannerMedia == media
        }
        if (!current() || (!media.motion && media.contentType != "image/gif")) return null
        val bytes = MomentsApi(owner.session).media(media.id)
        var delivered = false
        return try {
            if (bytes.size.toLong() != media.size || !current() ||
                !withContext(Dispatchers.Main.immediate) { readyOwner(namespace) === owner }
            ) return null
            delivered = true
            bytes
        } finally {
            if (!delivered) bytes.fill(0)
        }
    }
    internal suspend fun readMomentsVideoRange(
        namespace: String, media: MomentsMediaReference, offset: Long, size: Int,
    ): ByteArray {
        val owner = withContext(Dispatchers.Main.immediate) { readyOwner(namespace) } ?: throw java.io.IOException()
        fun valid(): Boolean {
            val page = moments.value.route as? MomentsRoute.Photo ?: return false
            return page.imageId == media.id && page.media == media && media.kind == io.github.kangqiovo.rinlo.ui.MomentsMediaKind.VIDEO
        }
        if (!valid()) throw java.io.IOException()
        val bytes = MomentsApi(owner.session).readVideoRange(media, offset, size)
        if (!valid() || withContext(Dispatchers.Main.immediate) { readyOwner(namespace) !== owner }) {
            bytes.fill(0)
            throw java.io.IOException()
        }
        return bytes
    }
    internal suspend fun downloadMomentsPreview(namespace: String, media: MomentsMediaReference, destination: java.io.File): Boolean {
        val owner = readyOwner(namespace) ?: return false
        return social.downloadPreview(owner.session, media, destination)
    }
    internal fun ownsMomentExport(owner: LoginSessionOwner, route: MomentsRoute.Photo): Boolean =
        readyOwner(owner.namespace) === owner && social.ownsExportPreview(owner.session, route)

    internal suspend fun downloadMomentExport(owner: LoginSessionOwner, route: MomentsRoute.Photo, destination: java.io.File) {
        check(ownsMomentExport(owner, route))
        social.downloadExport(owner.session, route, destination)
    }

    internal suspend fun prepareMomentsExternalShare(namespace: String, route: MomentsRoute.Photo): android.content.Intent? {
        val owner = readyOwner(namespace) ?: return null
        return chatFiles.prepareMomentsExternalShare(
            owner.session,
            isCurrent = { readyOwner(namespace) === owner && social.ownsExportPreview(owner.session, route) },
        ) { _, destination -> social.downloadExport(owner.session, route, destination) }
    }
    internal suspend fun prepareMomentsPostShare(
        namespace: String, post: MomentsPost, caption: String, linksOnly: Boolean, visible: () -> Boolean,
    ): android.content.Intent? {
        val owner = readyOwner(namespace) ?: return null
        return social.preparePostShare(owner.session, post, caption, linksOnly, chatFiles) {
            readyOwner(namespace) === owner && visible()
        }
    }
    internal fun agentSession(
        namespace: String,
        useAccount: Boolean,
        current: () -> Boolean,
        commit: (List<RinloAction>) -> Boolean,
        contactAction: (RinloAction, DirectRoom) -> Boolean,
    ): RinloAgentSession? {
        val owner = readyOwner(namespace) ?: return null
        val outbox = AgentOutbox({ directChat.value.rooms }, contactAction) { room, peer, body, isCurrent ->
            owner.session.sendReviewedAgentMessage(room, peer, body, isCurrent)
        }
        return ai.agentSession(mutableState.value.userId, useAccount,
            { readyOwner(namespace) === owner && current() }, commit, outbox)
    }

    internal fun aiRoom(room: String) = ai.room(room)
    internal suspend fun previewReaction(
        namespace: String,
        room: String,
        answer: AiAssistResult,
        source: AiSource,
    ): AiMemePreview? {
        val owner = readyOwner(namespace) ?: return null
        fun current() = readyOwner(namespace) === owner && directChat.value.selectedRoomId == room &&
            autoReply.value.roomId != room && ai.room(room).canPreviewReaction(answer, source)
        if (!current()) return null
        val media = AiReactionMediaLoader().load(source.url) ?: return null
        if (!current()) return null
        return media.preview { animated ->
            if (!current() || chatFiles.hasDraft(room) || directChat.value.imageDraft != null ||
                chatPhotoPick != null || pendingPhotoCrop.value != null
            ) return@preview false
            if (animated) chatFiles.stageAnimation(owner.session, room, media)
            else stageChatImage(room, media.bytes.copyOf())
        }?.takeIf { current() }
    }

    internal val autoReply = AutoReplySession.state
    internal fun aiSettingsAction(action: AiSettingsAction) {
        if (action is AiSettingsAction.Save || action is AiSettingsAction.SetEnabled && !action.enabled) {
            AutoReplySession.stop(getApplication<Application>())
        }
        ai.settingsAction(action)
    }
    internal fun aiAssistAction(namespace: String, room: String, action: AiAssistAction) {
        val owner = readyOwner(namespace) ?: return
        if (directChat.value.selectedRoomId != room) return
        val context = getApplication<Application>()
        if (action is AiAssistAction.SetAutomatic) {
            if (!action.enabled) {
                if (autoReply.value.roomId == room) AutoReplySession.stop(context)
                ai.automaticStatus(room, null)
                return
            }
            if (autoReply.value.roomId == room) return
            val modelRoom = directChat.value.rooms.firstOrNull { it.id == room && !it.isSelf && it.group == null }
                ?: return ai.automaticStatus(room, AiIssue.UNAVAILABLE)
            val allowed = {
                memberFeatures.value.chat && readyOwner(namespace) === owner && ai.canRunAutomatically(room) &&
                    directChat.value.rooms.any {
                        it.id == room && !it.isSelf && it.group == null && it.peerId == modelRoom.peerId &&
                            it.membership == DirectMembership.JOINED
                    }
            }
            if (!allowed() || !systemNotices.read().systemAllowed) {
                ai.automaticStatus(room, AiIssue.UNAVAILABLE)
                return
            }
            ai.automaticStatus(room, null)
            suspend fun sendReply(message: AutoReplyMessage, gif: ByteArray?, current: () -> Boolean): Boolean =
                allowed() && owner.session.sendAutoReplyTo(
                    room, modelRoom.peerId, message.sourceEventId, message.text, gif, message.sourceEventIds, current,
                )
            val reactions = AutoReplyReactions(
                permitted = { allowed() && ai.allowsAutomaticReactions() },
                send = ::sendReply,
            )
            val started = try {
                AutoReplySession.start(
                    context, room, owner.session.autoReplyMessages(room, modelRoom.peerId), allowed,
                    sourcesCurrent = { ids -> allowed() && owner.session.validAutoReplySources(room, modelRoom.peerId, ids) },
                    generate = { incoming -> ai.automaticDraft(room, incoming)?.let(reactions::prepare) },
                    send = { reply, isCurrent -> sendReply(reply, null, isCurrent) },
                    report = { issue -> if (readyOwner(namespace) === owner) ai.automaticStatus(room, issue) },
                )
            } catch (_: RuntimeException) {
                false
            }
            if (!started) ai.automaticStatus(room, AiIssue.UNAVAILABLE)
            return
        }
        if (action is AiAssistAction.SetRoomEnabled && !action.enabled && autoReply.value.roomId == room) {
            AutoReplySession.stop(context)
        }
        ai.assistAction(room, action)
    }
    internal fun moveChatHistory(namespace: String, roomId: String, action: DirectHistoryAction) {
        if (readyOwner(namespace) != null) chat.moveHistory(roomId, action)
    }
    internal fun setChatTimelineViewport(namespace: String, roomId: String, followsLatest: Boolean) {
        if (readyOwner(namespace) != null) chat.setTimelineViewport(roomId, followsLatest)
    }
    internal fun encryptedPreviewReporter(namespace: String): ((Any, Set<String>) -> Unit)? {
        val owner = readyOwner(namespace) ?: return null
        return { source, rooms ->
            if (rooms.isEmpty() || readyOwner(namespace) === owner && memberFeatures.value.chat) {
                chat.setVisiblePreviews(owner.session, source, rooms)
            }
        }
    }
    internal fun setChatTimelineConnection(namespace: String, roomId: String, online: Boolean?) {
        if (readyOwner(namespace) != null) chat.setTimelineConnection(roomId, online)
    }
    fun updateTyping(roomId: String, typing: Boolean) {
        if (typing && directChat.value.selectedRoomId == roomId) markSocialInteraction()
        chat.updateTyping(roomId, typing)
    }
    internal fun markRead(namespace: String, roomId: String, eventId: String) {
        if (readyOwner(namespace) != null) chat.markRead(roomId, eventId)
    }

    internal fun setRoomOption(namespace: String, roomId: String, option: DirectRoomOption, enabled: Boolean) {
        if (readyOwner(namespace) != null) chat.setRoomOption(roomId, option, enabled)
    }

    internal suspend fun changeLocalHistory(roomId: String, restore: Boolean): Boolean {
        val owner = activeOwner ?: return false
        fun selected() = readyOwner(owner.namespace) === owner && directChat.value.let { state ->
            state.selectedRoomId == roomId && state.rooms.any { it.id == roomId && it.membership == DirectMembership.JOINED }
        }
        if (!selected()) return false
        val changed = try {
            owner.session.changeLocalHistory(roomId, restore, ::selected)
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            false
        }
        if (!changed) return false
        if (!restore) viewModelScope.launch(Dispatchers.IO) {
            try {
                dismissChatPreview(getApplication<Application>(), owner.namespace, noticeRoomKey(owner.namespace, roomId))
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                // Notification access is optional; the local visibility change already committed.
            }
        }
        return withContext(Dispatchers.Main.immediate) {
            if (!selected()) return@withContext false
            chat.refreshLocalHistory(owner.session, roomId)
            true
        }
    }
    fun dismissChatError() = chat.dismissError()

    internal fun dismissDraftIssue() {
        mutableState.update {
            when (it.issue) {
                LoginHostIssue.DraftSaveFailed, LoginHostIssue.Publishing -> it.copy(issue = null)
                else -> it
            }
        }
    }

    private class DraftPending(val consumedChallenge: Boolean) : Exception()

    /** Only voluntary departures can wait for a draft. Invalidation and teardown must always
     * release the old account. Run before any rollback handler that can call closeOwner(). */
    private suspend fun requireSavedDrafts(consumedChallenge: Boolean = false) {
        if (activeOwner == null) return
        val saved = try {
            social.flushDraftsBeforeSwitch()
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            false
        }
        if (!saved) throw DraftPending(consumedChallenge)
    }

    /** On Main after any prepared device has been discarded. A completed remote registration
     * goes through adoptAdditionalAccount's existing sign-in-required path instead. */
    private fun resumeAfterDraftFailure(failure: DraftPending) {
        if (failure.consumedChallenge) {
            clearTrustedLogin()
            clearChallengePassword()
        }
        val returning = mutableState.value.blockedByDraft(moments.value, failure.consumedChallenge)
        mutableState.value = returning
        // Submission suspended these clocks. Resume the original deadlines on a local veto.
        if (returning.entry == LoginEntry.Registration) refreshSignupEmailClock()
        if (returning.secondFactor != null) startChallengePasswordTimeout()
    }

    internal fun beginAccountAddition() = beginAccountAddition(null)

    private fun clearLoginCredentials() {
        clearTrustedLogin()
        clearChallengePassword()
        clearSignupEmail()
    }

    private fun beginAccountAddition(expired: SavedRinloAccount?) {
        val current = mutableState.value
        if (cleared || running || current.addingAccount || accountAddition != null) return
        if (current.phase != LoginPhase.Ready && current.phase != LoginPhase.SignIn) return
        if (current.phase == LoginPhase.SignIn && expired == null) return
        if (expired == null && savedAccounts.value.size >= MAX_RINLO_ACCOUNTS_PER_DEVICE) return
        if (expired != null && (!expired.requiresSignIn || expired !in savedAccounts.value)) return
        AutoReplySession.stop(getApplication<Application>())
        clearLoginCredentials()
        accountAddition = AccountAddition(current, expired)
        mutableState.value = LoginUiState(
            phase = LoginPhase.SignIn,
            userId = expired?.userId.orEmpty(),
            reauthenticationAccount = expired?.userId,
            ownerNamespace = current.ownerNamespace,
            addingAccount = true,
        )
        // The sign-in form covers the previous conversation and both notification inboxes.
        noticeFocus.update { NoticeFocus(foreground = it.foreground) }
    }

    internal fun cancelAccountAddition() {
        val addition = accountAddition ?: return
        if (running || cleared) return
        clearLoginCredentials()
        accountAddition = null
        if (addition.original.phase == LoginPhase.SignIn ||
            activeOwner?.let { it.namespace == addition.original.ownerNamespace && it.identity?.userId == addition.original.userId } == true
        ) {
            mutableState.value = addition.original
        } else {
            launchOperation(LoginPhase.Restoring) {
                require(metadata.readAccount()?.namespace == addition.original.ownerNamespace)
                restore()
            }
        }
    }

    internal fun chooseSavedAccount(userId: String) {
        val current = mutableState.value
        if (running || cleared || current.addingAccount || current.phase !in setOf(LoginPhase.Ready, LoginPhase.SignIn)) return
        val target = savedAccounts.value.firstOrNull { it.userId == userId } ?: return
        if (current.phase == LoginPhase.Ready && userId == current.userId) return
        // A failed switch or cancelled reauthentication must not restore another account's challenge.
        if (current.secondFactor != null) {
            clearTrustedLogin()
            clearChallengePassword()
            mutableState.value = current.withoutLoginChallenge()
        }
        val original = mutableState.value
        if (target.requiresSignIn) {
            beginAccountAddition(target)
            return
        }
        AutoReplySession.stop(getApplication<Application>())
        launchOperation(LoginPhase.SwitchingAccount) {
            requireSavedDrafts()
            val checkpoint = metadata.readAccount()
            if (original.phase == LoginPhase.Ready) {
                require(checkpoint?.namespace == original.ownerNamespace)
            }
            try {
                selectSavedAccount(checkpoint, target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if ((failure as? MatrixSessionFailure)?.reason == SessionFailureReason.SESSION_INVALIDATED &&
                    metadata.readAccount() == checkpoint
                ) {
                    metadata.markSavedAccountExpired(checkpoint, target.namespace, target.userId)
                    refreshSavedAccounts()
                }
                if (!closeOwner()) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
                if (original.phase == LoginPhase.Ready) restore() else mutableState.value = original
                mutableState.update { it.copy(accountSwitchFailed = true) }
            }
        }
    }

    private suspend fun selectSavedAccount(checkpoint: LoginHostRecord?, target: SavedRinloAccount) {
        require(target in metadata.readRoster().entries && !target.requiresSignIn)
        if (!closeOwner()) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
        val owner = LoginSessionOwner.acquire(getApplication<Application>(), RINLO_SERVER_URL, target.namespace)
            .also { activeOwner = it }
        val identity = owner.session.resume()
        if (identity.userId != target.userId) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
        owner.session.confirmSavedLogin(identity)
        owner.rememberIdentity(identity)
        owner.session.startSync()
        persistVerifiedSelection(checkpoint, owner)
        refreshSavedAccounts()
        accountAddition = null
        presentSavedSession(owner, syncStarted = true)
    }

    private fun refreshSavedAccounts() {
        val saved = metadata.readRoster().entries
        chatTextDrafts.retain(saved)
        mutableSavedAccounts.value = saved
    }

    private fun persistVerifiedSelection(
        checkpoint: LoginHostRecord?,
        owner: LoginSessionOwner,
        replacingExpired: SavedRinloAccount? = null,
        registration: ManagedRegistrationResult? = null,
    ) {
        val identity = checkNotNull(owner.identity)
        try {
            metadata.rememberVerifiedAccount(checkpoint, RINLO_SERVER_URL, owner.namespace, identity,
                registration = registration, replacingExpired = replacingExpired)
        } catch (failure: Exception) {
            // An error after rename can leave a complete new record visible to the next reader.
            val committed = runCatching {
                val roster = metadata.readRoster()
                roster.activeNamespace == owner.namespace && roster.entries.any {
                    it.namespace == owner.namespace && it.userId == identity.userId && !it.requiresSignIn
                }
            }.getOrDefault(false)
            if (!committed) throw failure
        }
    }

    fun showRegistration(show: Boolean) {
        val entry = if (show) LoginEntry.Registration else LoginEntry.Default
        val current = mutableState.value
        if (running || cleared || current.reauthenticationAccount != null || current.reauthenticating || current.secondFactor != null ||
            current.phase != LoginPhase.SignIn || current.entry == entry ||
            show && (savedAccounts.value.size >= MAX_RINLO_ACCOUNTS_PER_DEVICE || DebugServices.blocked ||
                current.addingAccount && accountAddition?.original?.phase != LoginPhase.Ready)
        ) return
        clearSignupEmail()
        mutableState.update {
            it.copy(
                entry = entry,
                registrationNickname = "",
                signupEmail = SignupEmailForm(),
                loginError = null, restrictionReason = null,
                issue = null,
            )
        }
    }

    private fun signupEditable(): Boolean = mutableState.value.let {
        !cleared && !running && it.phase == LoginPhase.SignIn && it.entry == LoginEntry.Registration
    }

    internal fun signupPasswordInput(): String = signupPasswordDraft.editableText()
    internal fun signupInviteInput(): String = signupInviteDraft.editableText()

    internal fun editSignupPassword(value: String) {
        if (signupEditable()) signupPasswordDraft.replace(value)
    }

    internal fun editSignupInvite(value: String) {
        if (signupEditable()) signupInviteDraft.replace(value)
    }

    fun editSignupEmail(value: String) {
        val previous = mutableState.value.signupEmail
        if (!signupEditable() || value == previous.email) return
        val key = signupMailboxKey(value)
        if (key != null && key == signupMailboxKey(previous.email)) {
            mutableState.update { it.copy(signupEmail = it.signupEmail.copy(email = value)) }
            return
        }
        signupEmailSend?.cancel()
        signupTurnstileExpiresAt = 0L
        mutableState.update {
            it.copy(signupEmail = SignupEmailForm(email = value), loginError = null, restrictionReason = null)
        }
        refreshSignupEmailClock()
    }

    fun editSignupEmailCode(value: String) {
        if (!signupEditable() || value.length > 6 || value.any { it !in '0'..'9' }) return
        mutableState.update { it.copy(signupEmail = it.signupEmail.copy(code = value, issue = null)) }
    }

    fun sendSignupEmailCode() = requestSignupEmailCode(null)

    fun finishSignupTurnstile(challenge: SignupTurnstile, result: SignupTurnstileResult) {
        if (!signupEditable() || mutableState.value.signupEmail.turnstile !== challenge) return
        if (result is SignupTurnstileProof && result.challenge === challenge &&
            SystemClock.elapsedRealtime() < signupTurnstileExpiresAt
        ) {
            requestSignupEmailCode(result)
            return
        }
        signupEmailSend?.cancel()
        signupTurnstileExpiresAt = 0L
        mutableState.update {
            it.copy(signupEmail = it.signupEmail.copy(turnstile = null,
                issue = SignupEmailIssue.HumanCheckFailed.takeUnless { result == SignupTurnstileResult.Cancelled }))
        }
    }

    private fun requestSignupEmailCode(proof: SignupTurnstileProof?) {
        val form = mutableState.value.signupEmail
        if (!signupEditable() || form.sending || form.verified || form.turnstile !== proof?.challenge ||
            (signupMailbox()?.resendAt ?: 0L) > SystemClock.elapsedRealtime()) return
        if (!isValidVerificationEmail(form.email)) {
            setSignupEmailIssue(SignupEmailIssue.InvalidEmail)
            return
        }
        signupEmailSend?.cancel()
        signupTurnstileExpiresAt = 0L
        mutableState.update {
            it.copy(signupEmail = form.copy(sending = true, issue = null, turnstile = null),
                loginError = null, restrictionReason = null)
        }
        signupEmailSend = viewModelScope.launch {
            try {
                val started = SystemClock.elapsedRealtime()
                val reply = withContext(Dispatchers.IO) { sendRegistrationEmailCode(form.email, proof) }
                ensureActive()
                if (reply is SignupTurnstile) {
                    signupTurnstileExpiresAt = started + 300_000L
                    mutableState.update { it.copy(signupEmail = it.signupEmail.copy(sending = false, turnstile = reply)) }
                    delay((signupTurnstileExpiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    if (mutableState.value.signupEmail.turnstile === reply) setSignupEmailIssue(SignupEmailIssue.HumanCheckFailed)
                    return@launch
                }
                acceptSignupChallenge(form.email, reply as EmailCodeChallenge)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SignupTurnstileRejected) {
                ensureActive()
                setSignupEmailIssue(SignupEmailIssue.HumanCheckFailed)
            } catch (failure: EmailVerificationFailure) {
                ensureActive()
                failure.retryAfterSeconds?.let(::startSignupEmailCooldown)
                setSignupEmailIssue(failure.reason.signupEmailIssue())
            } catch (_: Exception) {
                ensureActive()
                setSignupEmailIssue(SignupEmailIssue.Unavailable)
            }
        }
    }

    // The gateway folds both ASCII parts, including the local part, before issuing a challenge.
    private fun signupMailboxKey(value: String) = normalizeContactEmail(value)?.lowercase()

    private fun signupMailbox(): SignupMailbox? =
        signupMailboxKey(mutableState.value.signupEmail.email)?.let { signupMailboxes[it] }

    private fun acceptSignupChallenge(address: String, challenge: EmailCodeChallenge) {
        val key = signupMailboxKey(address) ?: return
        if (!signupEditable() || key != signupMailboxKey(mutableState.value.signupEmail.email)) return
        val now = SystemClock.elapsedRealtime()
        val mailbox = signupMailboxes.getOrPut(key) { SignupMailbox() }
        mailbox.clearProof()
        mailbox.challengeId = challenge.challengeId
        mailbox.expiresAt = now + challenge.expiresInSeconds * 1000L
        mailbox.resendAt = now + challenge.retryAfterSeconds * 1000L
        mutableState.update {
            it.copy(signupEmail = it.signupEmail.copy(code = "", sending = false, codeSent = true))
        }
        refreshSignupEmailClock()
    }

    private fun startSignupEmailCooldown(seconds: Int) {
        val key = signupMailboxKey(mutableState.value.signupEmail.email) ?: return
        val mailbox = signupMailboxes.getOrPut(key) { SignupMailbox() }
        mailbox.resendAt = maxOf(mailbox.resendAt, SystemClock.elapsedRealtime() + seconds * 1000L)
        refreshSignupEmailClock()
    }

    private fun refreshSignupEmailClock() {
        signupEmailCooldown?.cancel()
        signupEmailCooldown = viewModelScope.launch {
            while (true) {
                val now = SystemClock.elapsedRealtime()
                var next = Long.MAX_VALUE
                val entries = signupMailboxes.values.iterator()
                while (entries.hasNext()) {
                    val mailbox = entries.next()
                    if (mailbox.expiresAt <= now) mailbox.clearProof()
                    if (mailbox.expiresAt > now) next = minOf(next, mailbox.expiresAt)
                    if (mailbox.resendAt > now) next = minOf(next, mailbox.resendAt)
                    else if (mailbox.expiresAt == 0L) entries.remove()
                }
                val active = signupMailbox()
                val remaining = ((active?.resendAt ?: 0L) - now).coerceAtLeast(0L)
                val seconds = ((remaining + 999L) / 1000L).toInt()
                val sent = active?.challengeId != null
                mutableState.update { state ->
                    val form = state.signupEmail
                    state.copy(signupEmail = form.copy(
                        cooldownSeconds = seconds, codeSent = sent, verified = active?.ticket != null,
                        code = if (sent) form.code else "",
                    ))
                }
                if (next == Long.MAX_VALUE) break
                if (seconds > 0) next = minOf(next, now + remaining - (seconds - 1) * 1000L)
                delay((next - now).coerceAtLeast(1L))
            }
        }
    }

    private fun setSignupEmailIssue(issue: SignupEmailIssue) {
        mutableState.update { it.copy(signupEmail = it.signupEmail.copy(sending = false, issue = issue, turnstile = null)) }
    }

    private fun EmailVerificationReason.signupEmailIssue(): SignupEmailIssue = when (this) {
        EmailVerificationReason.InvalidEmail -> SignupEmailIssue.InvalidEmail
        EmailVerificationReason.InvalidCode -> SignupEmailIssue.InvalidCode
        EmailVerificationReason.RateLimited -> SignupEmailIssue.RateLimited
        EmailVerificationReason.AlreadyInUse -> SignupEmailIssue.AlreadyInUse
        EmailVerificationReason.Unavailable -> SignupEmailIssue.Unavailable
    }

    private fun clearSignupEmail() {
        signupEmailSend?.cancel()
        signupTurnstileExpiresAt = 0L
        signupEmailCooldown?.cancel()
        signupMailboxes.values.forEach { it.clearProof() }
        signupMailboxes.clear()
        clearSignupDraft()
    }

    private fun clearSignupDraft() {
        signupPasswordDraft.clear()
        signupInviteDraft.clear()
    }

    fun dismissRegisteredAccount() {
        val owner = activeOwner ?: return
        val identity = owner.identity ?: return
        if (mutableState.value.registeredAccount != identity.userId.substringAfter('@').substringBefore(':')) return
        viewModelScope.launch {
            val acknowledged = try {
                withContext(Dispatchers.IO) {
                    metadata.acknowledgeRegistration(RINLO_SERVER_URL, owner.namespace, identity)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (activeOwner !== owner || cleared) return@launch
            mutableState.update {
                when {
                    acknowledged -> it.copy(
                        registeredAccount = null,
                        registrationRank = null,
                        registrationAcknowledgementFailed = false,
                    )
                    it.registeredAccount != null -> it.copy(registrationAcknowledgementFailed = true)
                    else -> it
                }
            }
        }
    }

    fun editUserId(value: String) {
        val current = mutableState.value
        if (!running && current.reauthenticationAccount == null && current.secondFactor == null &&
            current.phase == LoginPhase.SignIn && current.entry != LoginEntry.Registration
        ) {
            mutableState.value = current.copy(userId = value, loginError = null, restrictionReason = null)
        }
    }

    fun editRegistrationNickname(value: String) {
        val current = mutableState.value
        if (!running && current.phase == LoginPhase.SignIn && current.entry == LoginEntry.Registration) {
            mutableState.value = current.copy(registrationNickname = value, loginError = null, restrictionReason = null)
        }
    }

    fun login(password: CharArray) = submit(password, inviteCode = null)

    fun submitSecondFactor(code: CharArray, replacementPassword: CharArray) {
        checkLoginChallengeExpiry()
        val current = mutableState.value
        val trusted = current.trustedSecondFactor
        val request = trustedLoginRequest
        if (running || cleared || current.phase != LoginPhase.SignIn || current.secondFactor == null ||
            trusted != null && !trusted.acceptsCode ||
            code.size !in 1..128 || code.any(Char::isISOControl) ||
            trusted != null && (code.size != 6 || code.any { it !in '0'..'9' })
        ) {
            code.fill('\u0000')
            replacementPassword.fill('\u0000')
            if (!running && !cleared && current.phase == LoginPhase.SignIn && current.secondFactor != null &&
                trusted?.acceptsCode != false
            ) {
                mutableState.value = current.copy(loginError = LoginError.TotpInvalid)
            }
            return
        }
        if (trusted != null && request?.awaitingApproval(SystemClock.elapsedRealtime()) != true) {
            code.fill('\u0000')
            replacementPassword.fill('\u0000')
            expireTrustedLogin()
            return
        }
        val secret = replacementPassword.takeIf { it.isNotEmpty() } ?: challengePassword.copy()
        if (secret == null) {
            code.fill('\u0000')
            mutableState.value = current.copy(secondFactor = LoginSecondFactor.PasswordAndCode)
            return
        }
        submit(secret, inviteCode = null, verificationCode = code, approvedRequest = request.takeIf { trusted != null })
    }

    fun showTrustedSecondFactor() {
        val current = mutableState.value
        if (running || cleared || current.phase != LoginPhase.SignIn || current.secondFactor == null ||
            current.trustedSecondFactor != null
        ) return
        mutableState.value = current.copy(trustedSecondFactor = TrustedSecondFactor.Request, loginError = null, restrictionReason = null)
    }

    fun requestTrustedApproval(replacementPassword: CharArray) {
        checkLoginChallengeExpiry()
        val current = mutableState.value
        if (running || cleared || current.phase != LoginPhase.SignIn || current.secondFactor == null ||
            current.trustedSecondFactor !in setOf(TrustedSecondFactor.Request, TrustedSecondFactor.Unavailable, TrustedSecondFactor.Expired)
        ) {
            replacementPassword.fill('\u0000')
            return
        }
        val secret = replacementPassword.takeIf { it.isNotEmpty() } ?: challengePassword.copy()
        if (secret == null) {
            mutableState.value = current.copy(secondFactor = LoginSecondFactor.PasswordAndCode)
            return
        }
        val identifier = loginIdentifier(current)
        if (identifier == null) {
            secret.fill('\u0000')
            cancelSecondFactor()
            mutableState.update { it.copy(loginError = LoginError.InvalidAccount) }
            return
        }
        clearTrustedLogin()
        val replacing = replacementPassword.isNotEmpty()
        if (replacing) clearChallengePassword()
        // The request has its own bounded network timeout. Keep the original
        // deadline for fallback if it fails, even after multiple attempts.
        challengeTimeout?.cancel()
        mutableState.value = current.copy(
            trustedSecondFactor = TrustedSecondFactor.Requesting,
            secondFactor = if (replacing) LoginSecondFactor.PasswordAndCode else LoginSecondFactor.Code,
            loginError = null, restrictionReason = null,
        )
        trustedLoginJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val request = try {
                challengePassword.requestApproval(secret, replacing) { submitted ->
                    beginTrustedDeviceLogin(identifier, submitted,
                        reauthenticationAccount = current.reauthenticationAccount, context = getApplication<Application>())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                val error = loginErrorForFailure(failure)
                if (error.endsLoginChallenge) {
                    clearChallengePassword()
                    clearTrustedLogin()
                }
                mutableState.update { it.afterTrustedRequestFailure(error).copy(
                    restrictionReason = (failure as? MatrixSessionFailure)?.restrictionReason,
                ) }
                if (error == LoginError.CredentialsRejected) clearSecondFactorPassword()
                else startChallengePasswordTimeout()
                return@launch
            } catch (_: LinkageError) {
                ensureActive()
                mutableState.update { it.copy(trustedSecondFactor = TrustedSecondFactor.Unavailable) }
                startChallengePasswordTimeout()
                return@launch
            }
            ensureActive()
            trustedLoginRequest = request
            challengeDeadline = null
            mutableState.update { it.copy(trustedSecondFactor = TrustedSecondFactor.Waiting, secondFactor = LoginSecondFactor.Code) }
            observeTrustedLogin(request)
        }
    }

    internal fun trustedLoginRemainingMillis(): Long =
        trustedLoginRequest?.remainingMillis(SystemClock.elapsedRealtime()) ?: 0L

    private suspend fun observeTrustedLogin(request: TrustedDeviceLoginRequest) {
        observeTrustedLoginStatus(
            remainingMillis = { request.remainingMillis(SystemClock.elapsedRealtime()) },
            current = {
                val form = mutableState.value
                !cleared && !running && trustedLoginRequest === request && form.phase == LoginPhase.SignIn &&
                    form.trustedSecondFactor?.acceptsCode == true
            },
            query = { trustedDeviceLoginStatus(request, getApplication<Application>()) },
            confirmPendingAtDeadline = mutableState.value.trustedSecondFactor == TrustedSecondFactor.Waiting,
        ) { status ->
            when (status) {
                TrustedLoginStatus.Waiting -> Unit
                TrustedLoginStatus.Approved -> mutableState.update { it.copy(trustedSecondFactor = TrustedSecondFactor.CodeSent) }
                TrustedLoginStatus.Ended -> expireTrustedLogin()
            }
        }
    }

    private fun expireTrustedLogin() {
        clearTrustedLogin()
        clearChallengePassword()
        mutableState.update { it.copy(
            secondFactor = LoginSecondFactor.PasswordAndCode, trustedSecondFactor = TrustedSecondFactor.Expired,
            loginError = null, restrictionReason = null,
        ) }
    }

    private fun clearTrustedLogin() {
        trustedLoginRequest = null
        trustedLoginJob?.cancel()
        trustedLoginJob = null
    }

    fun cancelSecondFactor() {
        val current = mutableState.value
        if (running || current.phase != LoginPhase.SignIn || current.secondFactor == null) return
        if (current.trustedSecondFactor != null) {
            // Switching methods within this login must not renew its lifetime.
            trustedLoginRequest?.let { request ->
                val now = SystemClock.elapsedRealtime()
                challengeDeadline = now + request.remainingMillis(now)
            }
            clearTrustedLogin()
            mutableState.value = current.copy(trustedSecondFactor = null, loginError = null, restrictionReason = null, issue = null)
            startChallengePasswordTimeout()
            return
        }
        clearChallengePassword()
        mutableState.value = current.withoutLoginChallenge()
    }

    // Android delay may be suspended during deep sleep. Recheck elapsed time
    // on return and before reading the in-memory copy for either method.
    internal fun checkLoginChallengeExpiry() {
        val form = mutableState.value
        if (running || cleared || form.phase != LoginPhase.SignIn) return
        val now = SystemClock.elapsedRealtime()
        if (form.entry == LoginEntry.Registration && signupMailboxes.isNotEmpty()) refreshSignupEmailClock()
        // Coroutine delays can pause during deep sleep. Never reload an expired web challenge.
        form.signupEmail.turnstile?.let { widget ->
            if (now >= signupTurnstileExpiresAt) finishSignupTurnstile(widget, SignupTurnstileResult.Failed)
            return
        }
        if (form.secondFactor == null) return
        val request = trustedLoginRequest
        if (request != null) {
            // A pending request still gets one final status check for a code
            // issued just before its deadline. Submission always checks the lease.
            if (form.trustedSecondFactor == TrustedSecondFactor.CodeSent && request.remainingMillis(now) == 0L) {
                expireTrustedLogin()
            }
        } else if (form.trustedSecondFactor != TrustedSecondFactor.Requesting &&
            challengeDeadline?.let { now >= it } == true
        ) clearSecondFactorPassword()
    }

    private fun clearSecondFactorPassword() {
        clearChallengePassword()
        mutableState.update { state ->
            if (state.secondFactor == null) state else state.copy(secondFactor = LoginSecondFactor.PasswordAndCode)
        }
    }

    private fun clearChallengePassword() {
        challengeTimeout?.cancel()
        challengeTimeout = null
        challengeDeadline = null
        challengePassword.clear()
    }

    private fun startChallengePasswordTimeout() {
        challengeTimeout?.cancel()
        // The trusted-device poll already enforces its own server deadlines
        // for approval and the subsequent code, including a final status check.
        if (cleared || trustedLoginRequest != null || !challengePassword.isAvailable()) return
        val now = SystemClock.elapsedRealtime()
        val deadline = challengeDeadline ?: (now + 300_000L).also { challengeDeadline = it }
        if (deadline <= now) {
            clearSecondFactorPassword()
            return
        }
        challengeTimeout = viewModelScope.launch {
            delay(deadline - now)
            clearSecondFactorPassword()
        }
    }

    // Only a locked, previously stored account can supply an internal Matrix identifier.
    private fun loginIdentifier(form: LoginUiState): String? {
        val locked = form.reauthenticationAccount ?: return normalizeSignInInput(form.userId)
        return locked.takeIf { it == form.userId && managedMatrixLocalpart(it) != null }
    }

    fun loginWithSavedPassword(account: String, password: CharArray): Boolean {
        val current = mutableState.value
        val locked = current.reauthenticationAccount
        val identifier = if (locked == null) normalizeSignInInput(account) else {
            locked.takeIf { account == it || account == managedMatrixLocalpart(it) }
        }
        if (running || cleared || current.phase != LoginPhase.SignIn || current.entry != LoginEntry.Default ||
            current.secondFactor != null || identifier == null
        ) {
            password.fill('\u0000')
            return false
        }
        mutableState.value = current.copy(userId = identifier, loginError = null, restrictionReason = null)
        submit(password, inviteCode = null)
        return true
    }

    fun register(password: CharArray, inviteCode: CharArray) = submit(password, inviteCode)

    /** Consumes every provided secret, including a duplicate or invalid submission. */
    private fun submit(
        password: CharArray, inviteCode: CharArray?, verificationCode: CharArray? = null,
        approvedRequest: TrustedDeviceLoginRequest? = null,
    ) {
        val form = mutableState.value
        val registering = form.entry == LoginEntry.Registration
        if (running || cleared || form.phase != LoginPhase.SignIn || registering != (inviteCode != null) ||
            (form.secondFactor != null) != (verificationCode != null) ||
            (form.trustedSecondFactor != null) != (approvedRequest != null) ||
            registering && (form.signupEmail.sending || form.signupEmail.turnstile != null)
        ) {
            password.fill('\u0000')
            inviteCode?.fill('\u0000')
            verificationCode?.fill('\u0000')
            return
        }
        val nickname = form.registrationNickname.trim()
        val account = if (registering) "" else loginIdentifier(form).orEmpty()
        val knownId = form.reauthenticationAccount ?: normalizedAccountNumber(account)?.let { "@$it:$RINLO_SERVER_NAME" }
        val problem = when {
            registering && !isValidNewNickname(nickname) -> LoginError.InvalidNickname
            registering && Character.codePointCount(password, 0, password.size) !in MIN_REGISTRATION_PASSWORD_LENGTH..1024 ->
                LoginError.PasswordRejected
            registering && inviteCode != null && (inviteCode.size > 256 || inviteCode.any(Char::isWhitespace)) ->
                LoginError.InviteRejected
            !registering && account.isEmpty() -> LoginError.InvalidAccount
            !registering && password.isEmpty() -> LoginError.CredentialsRejected
            !registering && knownId != null && accountAddition?.original?.phase == LoginPhase.Ready &&
                savedAccounts.value.any { it.userId == knownId && !it.requiresSignIn } -> LoginError.AlreadySaved
            else -> null
        }
        if (problem != null) {
            password.fill('\u0000')
            inviteCode?.fill('\u0000')
            verificationCode?.fill('\u0000')
            mutableState.update { it.copy(loginError = problem) }
            return
        }
        val mailbox = if (registering) signupMailbox() else null
        val challengeId = mailbox?.challengeId
        val emailIssue = when {
            !registering -> null
            !isValidVerificationEmail(form.signupEmail.email) -> SignupEmailIssue.InvalidEmail
            mailbox == null || mailbox.expiresAt <= SystemClock.elapsedRealtime() -> SignupEmailIssue.RequestCode
            mailbox.ticket != null -> null
            challengeId == null -> SignupEmailIssue.RequestCode
            !isVerificationCode(form.signupEmail.code) -> SignupEmailIssue.CodeRequired
            else -> null
        }
        if (emailIssue != null) {
            password.fill('\u0000')
            inviteCode?.fill('\u0000')
            if (emailIssue == SignupEmailIssue.RequestCode) refreshSignupEmailClock()
            setSignupEmailIssue(emailIssue)
            return
        }
        val ticket = mailbox?.ticket?.copyOf()
        val emailCode = if (registering && ticket == null) form.signupEmail.code.toCharArray() else null
        if (registering) {
            signupEmailCooldown?.cancel()
            mutableState.update { it.copy(signupEmail = it.signupEmail.copy(verified = false, issue = null)) }
        }
        // A rejected OTP must not refresh the password's lifetime.
        if (verificationCode == null || form.secondFactor == LoginSecondFactor.PasswordAndCode) {
            clearChallengePassword()
        } else challengeTimeout?.cancel()
        if (!registering) challengePassword.replace(password)
        val phase = if (registering) LoginPhase.Registering else LoginPhase.SigningIn
        if (!form.addingAccount && savedAccounts.value.isNotEmpty()) {
            val expired = savedAccounts.value.firstOrNull { it.requiresSignIn && it.userId == form.reauthenticationAccount }
            accountAddition = AccountAddition(form, expired)
        }
        // A status response from before submission cannot invalidate a subsequent retry.
        if (approvedRequest != null) {
            trustedLoginJob?.cancel()
            trustedLoginJob = null
        }
        launchOperation(phase, password, inviteCode, verificationCode, ticket, emailCode) {
            suspend fun verifiedEmailTicket(): CharArray = ticket ?:
                verifyRegistrationEmailCode(checkNotNull(challengeId), checkNotNull(emailCode))
                    .also { submittedRegistrationTicket = it }
            val addition = accountAddition
            if (addition != null) {
                // Do not consume an email ticket, login approval or create a device on a full disk.
                requireSavedDrafts()
                val checkpoint = metadata.readAccount()
                if (addition.original.phase == LoginPhase.Ready) {
                    require(checkpoint?.namespace == addition.original.ownerNamespace)
                }
                // Reserve capacity before consuming an email code or creating a remote account.
                val namespace = if (registering) {
                    require(addition.expired == null && form.reauthenticationAccount == null)
                    metadata.newAccountNamespace()
                } else null
                val prepared = if (registering) {
                    prepareAdditionalAccountRegistration(nickname, password, checkNotNull(inviteCode),
                        verifiedEmailTicket().copyOf(), context = getApplication<Application>())
                } else prepareAdditionalAccountLogin(account, password, verificationCode,
                    trustedRequest = approvedRequest, reauthenticationAccount = addition.expired?.userId,
                    addingToActiveRoster = addition.original.phase == LoginPhase.Ready && addition.expired == null,
                    context = getApplication<Application>())
                adoptAdditionalAccount(addition, checkpoint, prepared, namespace)
                return@launchOperation
            }
            val stored = metadata.readAccount()
            val namespace = stored?.namespace ?: PRIMARY_NAMESPACE
            // An encrypted repository is only opened with the credentials that created it.
            if (stored != null && (!stored.needsSignIn || stored.endpoint != RINLO_SERVER_URL) ||
                metadata.repositoryNeedsResume(namespace)
            ) {
                throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
            }
            val registrationProof = if (registering) verifiedEmailTicket() else null
            val owner = LoginSessionOwner.acquire(getApplication<Application>(), RINLO_SERVER_URL, namespace)
                .also { activeOwner = it }
            if (metadata.readAccount() != stored || metadata.repositoryNeedsResume(namespace)) {
                throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
            }
            val registration = inviteCode?.let {
                owner.session.registerManaged(nickname, password, it, checkNotNull(registrationProof).copyOf())
            }
            val identity = registration?.identity ?: when {
                approvedRequest != null ->
                    owner.session.loginWithTrustedDevice(approvedRequest, password, checkNotNull(verificationCode))
                else -> owner.session.loginManaged(account, password, verificationCode,
                    reauthenticationAccount = form.reauthenticationAccount)
            }
            challengePassword.clear()
            owner.rememberIdentity(identity)
            metadata.rememberVerifiedAccount(stored, RINLO_SERVER_URL, namespace, identity, registration)
            refreshSavedAccounts()
            withContext(Dispatchers.Main.immediate) {
                clearTrustedLogin()
                if (registering) clearSignupEmail()
            }
            mutableState.update {
                it.copy(
                    userId = identity.userId,
                    registeredAccount = identity.userId.substringAfter('@').substringBefore(':').takeIf { registering },
                    registrationRank = registration?.rank,
                    registrationAcknowledgementFailed = false,
                    registrationNickname = "",
                    signupEmail = SignupEmailForm(),
                    reauthenticating = false,
                    reauthenticationAccount = null,
                    secondFactor = null,
                    trustedSecondFactor = null,
                    nickname = NicknameProfile(),
                )
            }
            startSync(owner)
        }
    }

    private suspend fun adoptAdditionalAccount(
        addition: AccountAddition,
        checkpoint: LoginHostRecord?,
        prepared: PreparedAdditionalAccount,
        registrationNamespace: String?,
    ) {
        var newOwner: LoginSessionOwner? = null
        var committed = false
        try {
            val expected = addition.expired
            if (expected != null && expected.userId != prepared.identity.userId) {
                throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
            }
            val saved = metadata.readRoster().entries.firstOrNull { it.userId == prepared.identity.userId }
            if (metadata.readAccount() != checkpoint || prepared.registration != null && saved != null) {
                throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
            }
            if (expected != null && saved != expected) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
            if (saved != null && !saved.requiresSignIn) {
                if (!prepared.discard()) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
                finishAdditionalCredentials()
                // Resolve an email to the verified account before selecting a storage namespace.
                if (addition.original.phase == LoginPhase.Ready) {
                    mutableState.update { it.copy(
                        phase = LoginPhase.SignIn, loginError = LoginError.AlreadySaved,
                        secondFactor = null, trustedSecondFactor = null,
                    ) }
                } else selectSavedAccount(checkpoint, saved)
                return
            }
            // An upload can finish and queue a new write while the remote login is in flight.
            requireSavedDrafts(consumedChallenge = true)
            val namespace = registrationNamespace ?: metadata.newAccountNamespace(saved)
            if (!closeOwner()) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
            val owner = LoginSessionOwner.acquire(getApplication<Application>(), RINLO_SERVER_URL, namespace)
                .also { activeOwner = it; newOwner = it }
            val verified = owner.session.openAdditionalAccount(prepared)
            if (verified != prepared.identity) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
            owner.rememberIdentity(verified)
            owner.session.startSync()
            persistVerifiedSelection(checkpoint, owner, replacingExpired = saved, registration = prepared.registration)
            committed = true
            accountAddition = null
            refreshSavedAccounts()
            finishAdditionalCredentials()
            presentSavedSession(owner, syncStarted = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // The gateway already assigned a UID. A local bootstrap failure must not invite a second signup.
            if (!committed && prepared.registration != null) {
                throw MatrixSessionFailure(SessionStage.REGISTRATION, SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED)
            }
            throw failure
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                val stillOriginal = !committed && runCatching { metadata.readAccount() == checkpoint }.getOrDefault(false)
                if (stillOriginal) newOwner?.takeIf { it.identity == prepared.identity }?.let {
                    runCatching { it.session.signOutCurrentDevice() }
                }
                prepared.discard()
            }
        }
    }

    private suspend fun finishAdditionalCredentials() = withContext(Dispatchers.Main.immediate) {
        clearTrustedLogin()
        clearChallengePassword()
        clearSignupEmail()
    }

    fun retry() {
        if (running || cleared) return
        // A stale retry from the loading screen must never close a live account or its add form.
        if (mutableState.value.phase !in setOf(LoginPhase.CheckingStorage, LoginPhase.StorageFailed,
                LoginPhase.RestoreFailed, LoginPhase.SyncFailed)) return
        if (mutableState.value.phase == LoginPhase.SyncFailed && activeOwner != null) {
            launchOperation(LoginPhase.StartingSync) { startSync(checkNotNull(activeOwner)) }
            return
        }
        launchOperation(LoginPhase.CheckingStorage) {
            if (!closeOwner()) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
            val stored = metadata.readAccount()
            refreshSavedAccounts()
            when {
                // The explicit administrator entry never restores the suspended account.
                DebugServices.blocked -> mutableState.value = LoginUiState(phase = LoginPhase.SignIn)
                stored != null && stored.endpoint != RINLO_SERVER_URL -> {
                    metadata.retireSession(stored.endpoint, stored.namespace, userSignedOut = true,
                        replacementEndpoint = RINLO_SERVER_URL)
                    showReauthentication(expired = false)
                }
                stored != null && stored.needsSignIn && !metadata.repositoryNeedsResume(stored.namespace) ->
                    showReauthentication(expired = !stored.userSignedOut)
                stored != null || metadata.repositoryNeedsResume(PRIMARY_NAMESPACE) -> {
                    mutableState.update { it.copy(phase = LoginPhase.Restoring) }
                    restore()
                }
                else -> mutableState.value = mutableState.value.copy(phase = LoginPhase.SignIn)
            }
        }
    }

    private suspend fun restore() {
        val stored = metadata.readAccount()
        if (stored != null && stored.endpoint != RINLO_SERVER_URL) {
            throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
        }
        val namespace = stored?.namespace ?: PRIMARY_NAMESPACE
        val owner = LoginSessionOwner.acquire(getApplication<Application>(), RINLO_SERVER_URL, namespace)
            .also { activeOwner = it }
        if (metadata.readAccount() != stored) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
        val identity = try {
            owner.session.resume()
        } catch (failure: MatrixSessionFailure) {
            if (failure.reason == SessionFailureReason.SESSION_INVALIDATED && stored != null) {
                BackgroundDelivery.invalidatedOnRestore(getApplication<Application>(), owner, stored)
            }
            throw failure
        }
        // SDK origin validation must succeed before an orphan repository gains host metadata.
        owner.rememberIdentity(identity)
        metadata.rememberVerifiedAccount(stored, RINLO_SERVER_URL, namespace, identity)
        refreshSavedAccounts()
        presentSavedSession(owner)
    }

    private suspend fun presentSavedSession(owner: LoginSessionOwner, syncStarted: Boolean = false) {
        val identity = checkNotNull(owner.identity)
        val receipt = metadata.pendingRegistration(RINLO_SERVER_URL, owner.namespace, identity)
        mutableState.value = LoginUiState(
            phase = LoginPhase.StartingSync,
            userId = identity.userId,
            registeredAccount = receipt?.let { identity.userId.substringAfter('@').substringBefore(':') },
            registrationRank = receipt?.rank,
            registrationAcknowledgementFailed = false,
            reauthenticating = false,
            reauthenticationAccount = null,
        )
        startSync(owner, syncStarted)
    }

    private suspend fun listenForDirectHints(owner: LoginSessionOwner, route: BackgroundDelivery.ReceiverRoute) {
        val identity = owner.identity ?: return
        val account = withContext(Dispatchers.IO) {
            BackgroundDelivery.activeReceiver(getApplication<Application>(), route.generation)
        } ?: return
        if (account.namespace != owner.namespace || account.identity != identity) return
        val auth = WakeAuthorization { publish ->
            var current = false
            owner.ifReadyForPush(identity) {
                if (BackgroundDelivery.receiverRoute.value == route && notificationOwner() === owner) {
                    current = true
                    publish()
                }
            }
            current
        }
        coroutineScope {
            val content = Channel<Unit>(Channel.CONFLATED)
            val reminderChanges = Channel<Unit>(Channel.CONFLATED)
            val contentJob = launch(Dispatchers.Main.immediate) {
                for (ignored in content) {
                    if (!auth.runIfCurrent {}) break
                    announcements.refresh(owner)
                    banners.refresh(owner)
                    delay(1_000L)
                }
            }
            val interaction = Channel<Unit>(Channel.CONFLATED)
            val directory = Channel<Unit>(Channel.CONFLATED)
            val accessHints = Channel<Long>(Channel.CONFLATED)
            val reviewHints = Channel<Unit>(Channel.CONFLATED)
            val reviews = launch {
                GroupReviewNotices.listen(getApplication<Application>(), owner.session, owner.namespace, auth, reviewHints)
            }
            val reminders = launch(Dispatchers.IO) {
                // The foreground announcement window already refreshes and reconciles this schedule.
                noticeFocus.map { it.foreground }.distinctUntilChanged().collectLatest { foreground ->
                    if (!foreground) AnnouncementReminders.listenDirect(auth, waitForWake = { timeout ->
                        withTimeoutOrNull(timeout) { reminderChanges.receive() }
                    }) {
                        AnnouncementReminders.refresh(getApplication<Application>(), owner.session, owner.namespace, identity, auth)
                    }
                }
            }
            val accessJob = launch {
                RinloDirectPush.receiveAccessHints(accessHints, auth) { stamp ->
                    restrictions.refreshAfterHint(owner, stamp, auth)
                }
            }
            val activityJob = launch {
                for (ignored in interaction) {
                    if (!auth.runIfCurrent {}) break
                    if (!systemNotices.allowsWake(WakeKind.Moments)) continue
                    if (!social.refreshActivityForWake(owner.session, auth)) {
                        delay(1_500L)
                        if (auth.runIfCurrent {} && systemNotices.allowsWake(WakeKind.Moments)) {
                            social.refreshActivityForWake(owner.session, auth)
                        }
                    }
                }
            }
            val directoryJob = launch {
                for (ignored in directory) {
                    if (!auth.runIfCurrent {}) break
                    owner.session.tryRefreshAdminUpdates()
                    refreshAppealsAfterWake(owner)
                    delay(15_000L)
                }
            }
            try {
                RinloDirectPush.receive(auth, owner.session::waitForRinloPush, signal = { hint ->
                    if (hint.matrix) {
                        accessHints.trySend(SystemClock.elapsedRealtimeNanos())
                        reviewHints.trySend(Unit)
                        directory.trySend(Unit)
                    }
                    if (hint.contentChanged) {
                        content.trySend(Unit)
                        if (!noticeFocus.value.foreground) reminderChanges.trySend(Unit)
                    }
                    if (hint.moments) interaction.trySend(Unit)
                })
            } finally {
                contentJob.cancel()
                activityJob.cancel()
                accessJob.cancel()
                reviews.cancel()
                reminders.cancel()
                directoryJob.cancel()
            }
        }
    }

    private suspend fun refreshAppealsAfterWake(owner: LoginSessionOwner) {
        val identity = owner.identity ?: return
        if (notificationOwner() !== owner) return
        if (noticeFocus.value.foreground) {
            if (readyOwner(owner.namespace) === owner) administration.refreshAppealCount(owner)
            return
        }
        val auth = WakeAuthorization { publish ->
            var current = false
            owner.ifReadyForPush(identity) {
                if (!noticeFocus.value.foreground && notificationOwner() === owner) {
                    current = true
                    publish()
                }
            }
            current
        }
        owner.session.refreshAppealNotice(getApplication<Application>(), owner.namespace, identity, auth)
    }

    private suspend fun startSync(owner: LoginSessionOwner, syncStarted: Boolean = false) {
        mutableState.update { it.copy(phase = LoginPhase.StartingSync) }
        try {
            if (!syncStarted) owner.session.startSync()
            val savedMode = withContext(Dispatchers.IO) {
                DeliveryModePreference(getApplication<Application>(), owner.namespace, checkNotNull(owner.identity)).mode
            }
            withContext(Dispatchers.Main.immediate) {
                homeStartup = HomeStartup()
                chat.attach(owner.session, combine(noticeFocus, memberFeatures, state) { focus, features, login ->
                    focus.foreground && features.chat && login.phase == LoginPhase.Ready &&
                        login.ownerNamespace == owner.namespace && login.registeredAccount == null
                }.distinctUntilChanged())
                chatFiles.attach(owner.session, noticePreferences)
                social.attach(owner.session, mutableState.value.userId, owner.namespace)
                ai.attach(mutableState.value.userId)
                val wake = ForegroundMatrixWake()
                var roleLookup: Job? = null
                var roleRefreshPending = false
                owner.ready(announcements = { authority ->
                    AnnouncementReminders.refresh(getApplication(), owner.session, owner.namespace, checkNotNull(owner.identity), authority)
                }, awaitMatrix = {
                    withContext(Dispatchers.Main.immediate) {
                        val calls = mutableCalls.value
                        if (calls == null || notificationOwner() !== owner) false
                        else {
                            // A site role change can wake a live owner without a Matrix timeline event.
                            roleRefreshPending = true
                            if (roleLookup?.isActive != true) roleLookup = viewModelScope.launch {
                                while (roleRefreshPending && notificationOwner() === owner) {
                                    roleRefreshPending = false
                                    restrictions.refresh(owner)
                                    owner.session.tryRefreshAdminUpdates()
                                    refreshAppealsAfterWake(owner)
                                    delay(15_000L)
                                }
                            }
                            wake.await(calls.state)
                        }
                    }
                }) { authority ->
                    withContext(Dispatchers.Main.immediate) {
                        if (notificationOwner() !== owner) false
                        else social.refreshActivityForWake(owner.session, authority)
                    }
                }
                // Publish a fresh delivery state before the next account's UI can observe the
                // preceding account's FCM badge or its missing-provider warning.
                owner.ifReadyForPush(checkNotNull(owner.identity)) {
                    mutableDeliveryMode.value = savedMode
                    BackgroundDelivery.schedule.reset()
                }
                mutableState.value = mutableState.value.copy(
                    phase = LoginPhase.Ready,
                    ownerNamespace = owner.namespace,
                    issue = null,
                )
                watchMemberFeatures(owner)
                DebugServices.ownerReady(owner)
                startCalls(owner, wake)
                watchSession(owner)
                val transfer = owner.session.historyVerification()
                verifier.value = transfer
                refreshNickname(owner.namespace)
                fun current() = readyOwner(owner.namespace) === owner &&
                    owner.identity?.userId == mutableState.value.userId && verifier.value === transfer
                historyGuide.check(mutableState.value, owner.session::awaitInitialSync, readTrust@{
                    // A delayed reconnect must never restart or replace an explicit verification.
                    if (transfer.state.value != null || mutableDeviceTrust.value.busy) {
                        return@readTrust CurrentDeviceTrust.UNAVAILABLE
                    }
                    val status = transfer.resumeHistory()
                    // Use the first validated backup read to offer its phrase right
                    // from the inbox. Do not replace a newer read or explicit restore.
                    val previous = mutableDeviceTrust.value
                    if (status == CurrentDeviceTrust.VERIFIED && current() && !previous.busy &&
                        transfer.state.value == null) {
                        // The storage page may have read an incomplete state during resume.
                        if (deviceTrustOperation?.isActive == true) refreshAfterVerification(transfer)
                        else mutableDeviceTrust.value = DeviceTrustState(status = status)
                    }
                    if (status == CurrentDeviceTrust.RECOVERY_REQUIRED && previous.needsRecoveryRead &&
                        current() && deviceTrustOperation?.isActive != true) {
                        refreshDeviceTrust(owner, BackupReadOrigin.RECOVERY_REQUIRED)
                    }
                    if (mutableDeviceTrust.value.status == CurrentDeviceTrust.VERIFIED) CurrentDeviceTrust.VERIFIED else status
                }, ::current)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: MatrixSessionFailure) {
            if (failure.reason == SessionFailureReason.SESSION_INVALIDATED) throw failure
            mutableState.update { it.copy(phase = LoginPhase.SyncFailed, issue = LoginHostIssue.SyncUnavailable) }
        } catch (_: Exception) {
            mutableState.update { it.copy(phase = LoginPhase.SyncFailed, issue = LoginHostIssue.SyncUnavailable) }
        } catch (_: LinkageError) {
            mutableState.update { it.copy(phase = LoginPhase.SyncFailed, issue = LoginHostIssue.SyncUnavailable) }
        }
    }

    private fun watchSession(owner: LoginSessionOwner) {
        invalidationWatcher?.cancel()
        invalidationWatcher = viewModelScope.launch {
            owner.session.awaitSessionInvalidation()
            operation?.join()
            if (activeOwner !== owner || cleared) return@launch
            // An expired original session can interrupt another account's device
            // approval or registration. Stop that work before retirement can suspend.
            clearLoginCredentials()
            mutableState.update { it.withoutLoginChallenge().copy(reauthenticating = true, signupEmail = SignupEmailForm()) }
            launchOperation(LoginPhase.CheckingStorage) {
                retireOwner(owner, userSignedOut = false)
            }
        }
    }

    internal fun openAccountDeletion(namespace: String) {
        if (mutableAccountDeletion.value.busy) return
        val owner = readyOwner(namespace) ?: return
        val admin = administration.state.value.administratorId == owner.identity?.userId
        mutableAccountDeletion.value = AccountDeletionState(
            issue = AccountDeletionIssue.Administrator.takeIf { admin }, open = true,
        )
    }

    internal fun dismissAccountDeletion() {
        if (!mutableAccountDeletion.value.busy) mutableAccountDeletion.value = AccountDeletionState()
    }

    internal fun acknowledgeAccountDeletion() {
        mutableState.update { it.copy(accountDeletionComplete = false) }
    }

    internal fun deleteAccount(namespace: String, confirmation: String, password: CharArray, code: CharArray?) {
        val owner = readyOwner(namespace)
        val identity = owner?.identity
        if (owner == null || identity == null || running || cleared || administration.state.value.administratorId == identity.userId) {
            password.fill('\u0000')
            code?.fill('\u0000')
            return
        }
        val current = mutableAccountDeletion.value
        AutoReplySession.stop(getApplication<Application>())
        mutableAccountDeletion.value = current.copy(busy = true, issue = null)
        launchOperation(LoginPhase.Ready, password = password, verificationCode = code) {
            try {
                val result = try {
                    owner.session.deleteOwnAccount(identity, confirmation, password, code)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: MatrixSessionFailure) {
                    AccountDeletionResult.Unavailable
                }
                if (result == AccountDeletionResult.Deleted) {
                    mutableAccountDeletion.value = AccountDeletionState()
                    ConversationPreferences.clearGroupAliases(getApplication<Application>(), identity.userId)
                    retireOwner(owner, userSignedOut = true)
                    mutableState.update { it.copy(accountDeletionComplete = true) }
                } else {
                    val issue = when (result) {
                        AccountDeletionResult.Rejected -> AccountDeletionIssue.Rejected
                        AccountDeletionResult.AuthenticatorRequired -> AccountDeletionIssue.AuthenticatorRequired
                        AccountDeletionResult.AuthenticatorRejected -> AccountDeletionIssue.AuthenticatorRejected
                        AccountDeletionResult.Protected -> AccountDeletionIssue.Protected
                        AccountDeletionResult.RateLimited -> AccountDeletionIssue.RateLimited
                        else -> AccountDeletionIssue.Unavailable
                    }
                    mutableAccountDeletion.value = current.copy(issue = issue,
                        requiresAuthenticator = current.requiresAuthenticator ||
                            result in setOf(AccountDeletionResult.AuthenticatorRequired, AccountDeletionResult.AuthenticatorRejected))
                }
            } finally {
                mutableAccountDeletion.update { it.copy(busy = false) }
            }
        }
    }

    fun signOut() {
        val owner = activeOwner ?: return
        val current = mutableState.value
        if (running || cleared || current.phase != LoginPhase.Ready || current.ownerNamespace != owner.namespace) return
        mutableState.value = current.copy(signOutFailed = false)
        AutoReplySession.stop(getApplication<Application>())
        launchOperation(LoginPhase.SigningOut) {
            requireSavedDrafts()
            owner.beginRetirement()
            try {
                pushEnrollment.beforeExplicitSignOut(owner)
                withContext(Dispatchers.Main.immediate) { social.releasePresence(owner.session) }
                if (!logoutCompleted(owner)) {
                    withContext(Dispatchers.Main.immediate) {
                        check(!cleared && activeOwner === owner && owner.identity?.userId == current.userId)
                        owner.cancelRetirement()
                        social.attachPresence(owner.session, current.userId)
                        mutableState.update { it.copy(phase = LoginPhase.Ready, signOutFailed = true) }
                        // The same owner can span both state emissions. Explicitly recheck the
                        // current choices and obtain a fresh receipt even if the flow conflated them.
                        check(notificationOwner() === owner)
                        RinloFirebaseTransport.signalTokenChanged()
                    }
                    return@launchOperation
                }
            } catch (interrupted: Throwable) {
                // Cancellation or a lost owner must not leave a service authorized to take over.
                pushEnrollment.clearLocal(owner)
                throw interrupted
            }
            retireOwner(owner, userSignedOut = true)
        }
    }

    private suspend fun logoutCompleted(owner: LoginSessionOwner): Boolean = try {
        owner.session.signOutCurrentDevice()
        true
    } catch (failure: MatrixSessionFailure) {
        when (failure.reason) {
            SessionFailureReason.SESSION_INVALIDATED -> true
            SessionFailureReason.OPERATION_FAILED, SessionFailureReason.DEVICE_TIMEOUT,
            SessionFailureReason.RATE_LIMITED -> false
            else -> throw failure
        }
    }

    private suspend fun retireOwner(owner: LoginSessionOwner, userSignedOut: Boolean) {
        check(activeOwner === owner)
        owner.beginRetirement()
        pushEnrollment.clearLocal(owner)
        metadata.retireSession(RINLO_SERVER_URL, owner.namespace, userSignedOut)
        owner.identity?.userId?.let(administration::clearBadge)
        refreshSavedAccounts()
        if (!closeOwner()) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
        if (userSignedOut) owner.identity?.let {
            MomentDraftGrants(getApplication<Application>(), owner.namespace, it.userId).update(retire = true)
        }
        showReauthentication(
            account = owner.identity?.userId.takeUnless { userSignedOut },
            expired = !userSignedOut,
        )
    }

    private fun showReauthentication(account: String? = null, expired: Boolean = true) {
        accountAddition = null
        clearTrustedLogin()
        clearChallengePassword()
        val knownAccount = account?.takeIf(String::isNotBlank)
        mutableState.value = LoginUiState(
            phase = LoginPhase.SignIn,
            userId = knownAccount.orEmpty(),
            loginError = LoginError.SessionExpired.takeIf { expired },
            reauthenticating = expired,
            reauthenticationAccount = knownAccount,
        )
    }

    fun cachedAvatarImage(namespace: String, userId: String?, mxc: String?): ImageBitmap? =
        readyOwner(namespace)?.avatarImages?.cached(userId, mxc)

    suspend fun avatarImage(namespace: String, userId: String?, mxc: String?, preview: Boolean = false): ImageBitmap? {
        val owner = readyOwner(namespace) ?: return null
        return owner.avatarImages.load(userId, mxc, preview).takeIf { readyOwner(namespace) === owner }
    }

    internal suspend fun originalAvatar(
        namespace: String,
        userId: String?,
        mxc: String?,
        launchShare: (android.content.Intent) -> Boolean,
    ): io.github.kangqiovo.rinlo.ui.AvatarOriginal? {
        val owner = readyOwner(namespace) ?: return null
        val source = withTimeoutOrNull(22_000L) { owner.avatarImages.original(userId, mxc) } ?: return null
        val sender = AvatarShareSender(source.bytes, { readyOwner(namespace) === owner }, { directChat.value.rooms }) {
            room, bytes -> owner.session.sendDirectImage(room, bytes, originalQuality = true)
        }
        fun active() = sender.active()
        if (!active()) {
            sender.release()
            return null
        }
        return io.github.kangqiovo.rinlo.ui.AvatarOriginal(
            bitmap = source.bitmap,
            save = { source.save(getApplication<Application>().contentResolver, ::active) != null },
            share = share@{
                if (!active()) return@share false
                val intent = chatFiles.prepareMomentsExternalShare(owner.session, isCurrent = ::active) { _, destination ->
                    val data = source.bytes.copyOf()
                    try {
                        withContext(Dispatchers.IO) { destination.writeBytes(data) }
                    } finally {
                        data.fill(0)
                    }
                    source.mime
                } ?: return@share false
                val launched = active() && launchShare(intent)
                if (!launched) chatFiles.clearExternalShare()
                launched
            },
            enqueue = sender::enqueue,
            isCurrent = ::active,
            copyForEditing = { if (active()) source.bytes.copyOf() else null },
            release = sender::release,
        )
    }

    internal suspend fun refreshInvitationProfile(namespace: String, room: DirectRoom): DirectRoom {
        val owner = readyOwner(namespace) ?: return room
        fun stillPending() = readyOwner(namespace) === owner && directChat.value.rooms.any {
            it.samePendingInvitation(room)
        }
        if (!stillPending()) return room
        val updated = owner.session.refreshInvitationProfile(room)
        return if (stillPending()) updated else room
    }

    fun refreshAvatar(namespace: String) {
        val owner = readyOwner(namespace) ?: return
        val current = mutableState.value
        if (current.avatar.loading || current.avatar.saving) return
        // This visit can be the third in a quick profile → editor → profile round trip.
        // A failed lookup or write always leaves the explicit retry available.
        if (current.avatar.issue == null && owner.avatarReadAt?.let { SystemClock.elapsedRealtime() - it in 0L..<20_000L } == true) return
        mutableState.update { it.copy(avatar = it.avatar.copy(loading = true, issue = null)) }
        avatarOperation = viewModelScope.launch {
            val result = try {
                AvatarProfile(location = owner.session.profileAvatar(current.userId))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                current.avatar.copy(loading = false, issue = AvatarIssue.Load)
            }
            if (activeOwner === owner) {
                owner.avatarReadAt = SystemClock.elapsedRealtime().takeIf { result.issue == null }
                mutableState.update { it.copy(avatar = result) }
            }
        }
    }

    internal fun beginAvatarPhotoPicker(namespace: String): Boolean {
        val owner = readyOwner(namespace) ?: return false
        return !state.value.avatar.saving && avatarCrop.startPicker(owner)
    }

    internal fun beginGroupAvatarPicker(namespace: String, roomId: String): Boolean {
        val owner = readyOwner(namespace) ?: return false
        return chat.canChangeGroupAvatar(roomId) && avatarCrop.startPicker(owner, roomId)
    }

    internal fun acceptAvatarPhoto(photo: Uri?, groupRoomId: String? = null) {
        val owner = activeOwner?.let { readyOwner(it.namespace) }
        avatarCrop.acceptPicker(photo, owner, groupRoomId)
    }

    internal fun dismissAvatarCrop(request: AvatarCropRequest) {
        avatarCrop.dismiss(request)
    }

    internal fun clearAvatarCrop() = avatarCrop.clear()

    internal fun saveAvatarCrop(request: AvatarCropRequest, jpeg: ByteArray) {
        if (readyOwner(request.owner.namespace) !== request.owner || !avatarCrop.dismiss(request)) {
            jpeg.fill(0)
            return
        }
        val roomId = request.groupRoomId
        if (roomId == null) changeAvatar(request.owner, jpeg) else chat.changeGroupAvatar(roomId, jpeg)
    }

    fun removeAvatar(namespace: String) {
        val owner = readyOwner(namespace) ?: return
        changeAvatar(owner, null)
    }

    internal fun removeGroupAvatar(namespace: String, roomId: String) {
        if (readyOwner(namespace) != null) chat.changeGroupAvatar(roomId, null)
    }

    private fun changeAvatar(owner: LoginSessionOwner, jpeg: ByteArray?) {
        val current = mutableState.value.avatar
        if (current.saving) {
            jpeg?.fill(0)
            return
        }
        avatarOperation?.cancel()
        mutableState.update { it.copy(avatar = it.avatar.copy(loading = false, saving = true, issue = null)) }
        avatarOperation = viewModelScope.launch {
            val result = try {
                AvatarProfile(location = owner.session.changeProfileAvatar(jpeg))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                current.copy(loading = false, saving = false, issue = AvatarIssue.Save)
            }
            if (activeOwner === owner) {
                owner.avatarReadAt = SystemClock.elapsedRealtime().takeIf { result.issue == null }
                mutableState.update { it.copy(avatar = result) }
            }
        }.also { operation -> operation.invokeOnCompletion { jpeg?.fill(0) } }
    }

    /** Delivery only. A failed draft flush must not clear the current account's notices.
     * During sign-in the entered UID belongs to the candidate, so validate against the
     * saved original. Retirement and close revoke the delivery lease independently. */
    private fun notificationOwner(): LoginSessionOwner? {
        val login = mutableState.value
        val namespace = login.ownerNamespace ?: return null
        val expected = when (login.phase) {
            LoginPhase.SwitchingAccount, LoginPhase.SigningOut -> login.userId
            LoginPhase.SignIn, LoginPhase.SigningIn, LoginPhase.Registering -> {
                if (!login.addingAccount) return null
                val original = accountAddition?.original ?: return null
                if (original.phase != LoginPhase.Ready || original.ownerNamespace != namespace) return null
                original.userId
            }
            else -> return readyOwner(namespace)
        }
        val owner = activeOwner ?: return null
        val identity = owner.identity ?: return null
        if (cleared || owner.namespace != namespace || identity.userId != expected) return null
        return owner.takeIf { owner.ifReadyForPush(identity) {} }
    }

    internal fun readyOwner(namespace: String): LoginSessionOwner? {
        val current = mutableState.value
        return activeOwner?.takeIf {
            !cleared && current.phase == LoginPhase.Ready && it.namespace == namespace && current.ownerNamespace == namespace
        }
    }

    internal fun trustedApprovalOwner(namespace: String): LoginSessionOwner? = readyOwner(namespace)

    internal suspend fun <T> withDiagnosticSession(namespace: String, action: suspend (AndroidMatrixSession) -> T): T {
        currentCoroutineContext().ensureActive()
        val owner = checkNotNull(readyOwner(namespace))
        val result = action(owner.session)
        currentCoroutineContext().ensureActive()
        check(readyOwner(namespace) === owner)
        return result
    }

    internal fun groupModeration(namespace: String) = readyOwner(namespace)?.session?.groupModeration

    internal fun contactDiscovery(namespace: String) = readyOwner(namespace)?.session?.contactDiscovery

    internal fun contactUpdates(namespace: String) = contactUpdates(readyOwner(namespace))

    private fun contactUpdates(owner: LoginSessionOwner?) =
        owner?.session?.observeContactUpdates()?.catch { failure ->
            if (failure is CancellationException) throw failure
            emit(emptyList())
        } ?: flowOf(emptyList())

    internal fun readContactUpdates(namespace: String, ids: Set<String>) {
        val owner = readyOwner(namespace) ?: return
        if (ids.isEmpty()) return
        val snapshot = ids.toSet()
        viewModelScope.launch {
            if (readyOwner(namespace) !== owner) return@launch
            try {
                owner.session.markContactUpdatesRead(snapshot)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A closed session or failed write leaves the original unread flags intact.
            }
        }
    }

    internal fun groupDirectory(namespace: String) = readyOwner(namespace)?.session?.groupDirectory

    internal suspend fun settingsBackup(namespace: String, encoded: String? = null, layout: Boolean = false): String? {
        val owner = checkNotNull(readyOwner(namespace))
        return owner.session.settingsBackup(encoded, layout).also { check(readyOwner(namespace) === owner) }
    }

    internal fun chatStorage(
        namespace: String,
        preferences: io.github.kangqiovo.rinlo.chat.PreferenceBackup? = null,
        migration: io.github.kangqiovo.rinlo.chat.LocalMigrationActions? = null,
    ) = ChatStorageActions(
        migration = migration,
        usage = {
            val owner = checkNotNull(readyOwner(namespace))
            owner.session.chatStorageUsage().also { check(readyOwner(namespace) === owner) }
        },
        preferences = preferences,
        archive = readyOwner(namespace)?.takeIf { it.identity != null }?.let { owner ->
            ReceivedChatArchive(getApplication(), owner) { readyOwner(namespace) === owner }
        },
        cloud = { command, previous ->
            val owner = checkNotNull(readyOwner(namespace))
            owner.session.chatBackup(command, previous).also { check(readyOwner(namespace) === owner) }
        },
        inspect = { range ->
            val owner = checkNotNull(readyOwner(namespace))
            owner.session.inspectChatStorage(range).also { check(readyOwner(namespace) === owner) }
        },
        clear = { preview ->
            val owner = checkNotNull(readyOwner(namespace))
            owner.session.clearChatStorage(preview) { readyOwner(namespace) === owner }
                .also { check(readyOwner(namespace) === owner) }
        },
    )

    internal fun emailBindingActions(namespace: String): VerifiedEmailActions =
        VerifiedEmailActions(
            status = { withEmailOwner(namespace) { it.verifiedEmailStatus() } },
            sendCode = { email -> withEmailOwner(namespace) { it.sendBindingEmailCode(email) } },
            bind = { challenge, code -> withEmailOwner(namespace) { it.bindVerifiedEmail(challenge, code) } },
        )

    private suspend fun <T> withEmailOwner(namespace: String, action: suspend (AndroidMatrixSession) -> T): T {
        val owner = readyOwner(namespace) ?: throw MatrixSessionFailure(
            SessionStage.LIFECYCLE, SessionFailureReason.NOT_OPEN,
        )
        return action(owner.session).also {
            check(readyOwner(namespace) === owner)
        }
    }

    private fun refreshChangedProfile(session: AndroidMatrixSession, hint: OwnProfileHint) {
        val state = mutableState.value
        val namespace = state.ownerNamespace ?: return
        if (readyOwner(namespace)?.session === session && hint.needsRead(state.nickname)) {
            refreshNickname(namespace)
        }
    }

    internal fun refreshNickname(namespace: String) {
        val owner = readyOwner(namespace) ?: return
        val identity = owner.identity ?: return
        if (nicknameOperation?.isActive == true) return
        nicknameOperation = viewModelScope.launch {
            mutableState.readOwnNickname(namespace, identity.userId, {
                readyOwner(namespace) === owner && owner.identity == identity
            }) {
                withContext(Dispatchers.IO) { owner.session.nickname() }
            }
        }
    }

    fun saveNickname(input: String) {
        val current = mutableState.value
        val owner = activeOwner ?: return
        if (current.phase != LoginPhase.Ready || current.nickname.saving) return
        val nickname = input.trim()
        if (!isValidNewNickname(nickname)) {
            mutableState.update { it.copy(nickname = current.nickname.copy(pending = nickname, issue = NicknameIssue.Invalid)) }
            return
        }
        nicknameOperation?.cancel()
        mutableState.value = current.copy(nickname = current.nickname.copy(pending = nickname, saving = true, issue = null))
        nicknameOperation = viewModelScope.launch {
            val profile = try {
                val saved = withContext(Dispatchers.IO) { owner.session.setNickname(nickname) }
                NicknameProfile(value = saved, loaded = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                current.nickname.copy(
                    pending = nickname,
                    saving = false,
                    issue = when ((failure as? MatrixSessionFailure)?.reason) {
                        SessionFailureReason.INVALID_NICKNAME -> NicknameIssue.Invalid
                        SessionFailureReason.NICKNAME_RESERVED -> NicknameIssue.Reserved
                        else -> NicknameIssue.SaveUnavailable
                    },
                )
            }
            if (activeOwner === owner) {
                mutableState.value = mutableState.value.copy(nickname = profile)
            }
        }
    }

    internal fun historyPromptCurrent(offer: HistoryRecoveryPrompt): Boolean {
        val login = mutableState.value
        val owner = login.ownerNamespace?.let(::readyOwner) ?: return false
        return owner.identity?.userId == login.userId && historyGuide.isCurrent(offer, login)
    }

    fun refreshDevices(manual: Boolean = false) {
        val owner = activeOwner ?: return
        val current = mutableDevices.value
        if (!canManageDevices()) return
        if (current.loading || current.revokingId != null) return
        if (manual) historyGuide.retryRead()
        refreshDeviceTrust(owner)
        mutableDevices.value = current.copy(loading = true, loadFailed = false, loadTimedOut = false, refreshing = manual)
        devicesOperation = viewModelScope.launch {
            try {
                val devices = owner.session.devices().map { device ->
                    // This installation knows its own build even before the first heartbeat after an update.
                    if (device.current) device.copy(clientChannel = localClientChannel, clientVersion = localClientVersion)
                    else device
                }
                if (activeOwner === owner) {
                    mutableDevices.value = DeviceManagementState(
                        entries = devices.sortedByDescending { it.current }, ownerNamespace = owner.namespace,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (activeOwner === owner) {
                    mutableDevices.value = current.copy(loading = false, loadFailed = true, refreshing = false,
                        loadTimedOut = (failure as? MatrixSessionFailure)?.reason == SessionFailureReason.DEVICE_TIMEOUT)
                }
            }
        }
    }

    private fun recordTrust(state: DeviceTrustState) {
        mutableDeviceTrust.value = state
        historyGuide.observed(mutableState.value, checkNotNull(state.status))
    }

    /** Reopen a missing phrase entry after a network timeout. No key creation or verification requests. */
    internal fun inspectHistoryRecovery(namespace: String) {
        val owner = readyOwner(namespace) ?: return
        if (mutableDeviceTrust.value.needsRecoveryRead && verifier.value?.state?.value == null) {
            historyGuide.retryRead()
            refreshDeviceTrust(owner)
        }
    }

    private fun refreshDeviceTrust(owner: LoginSessionOwner, origin: BackupReadOrigin = BackupReadOrigin.INSPECTION) {
        if (deviceTrustOperation?.isActive == true) return
        if (mutableDeviceTrust.value.status == CurrentDeviceTrust.UNAVAILABLE) {
            mutableDeviceTrust.value = DeviceTrustState()
        }
        deviceTrustOperation = viewModelScope.launch {
            historyGuide.readDeviceState(origin, { readyOwner(owner.namespace) === owner },
                owner.session::currentDeviceTrust, owner.session::backupUsesPhrase, ::recordTrust)
        }
    }

    fun dismissDeviceTrustIssue() {
        mutableDeviceTrust.value = mutableDeviceTrust.value.copy(issue = null)
    }

    fun newDeviceRecoveryKey(): CharArray? {
        val owner = activeOwner ?: return null
        if (!canManageDevices() || mutableDeviceTrust.value.status != CurrentDeviceTrust.SETUP_REQUIRED) return null
        return try {
            owner.session.newRecoveryKey()
        } catch (_: Exception) {
            mutableDeviceTrust.value = mutableDeviceTrust.value.copy(issue = DeviceSecurityIssue.Unavailable)
            null
        }
    }

    fun initializeDeviceTrust(recoveryKey: CharArray, password: CharArray) = changeDeviceTrust(recoveryKey, password)

    fun verifyDeviceTrust(recoveryKey: CharArray) = changeDeviceTrust(recoveryKey, null)

    internal fun useBackupPhrase(phrase: CharArray, password: CharArray?) =
        changeDeviceTrust(phrase, password, usePhrase = true)

    private fun changeDeviceTrust(recoveryKey: CharArray, password: CharArray?, usePhrase: Boolean = false) {
        val owner = activeOwner
        val current = mutableDeviceTrust.value
        val expected = if (password == null) CurrentDeviceTrust.RECOVERY_REQUIRED else CurrentDeviceTrust.SETUP_REQUIRED
        if (owner == null || !canManageDevices() || current.status != expected || current.busy || recoveryKey.isEmpty()) {
            recoveryKey.fill('\u0000')
            password?.fill('\u0000')
            return
        }
        deviceTrustOperation?.cancel()
        val secrets = recoveryKey to password
        submittedTrustSecrets = secrets
        mutableDeviceTrust.value = current.copy(busy = true, issue = null)
        deviceTrustOperation = viewModelScope.launch {
            try {
                // Both paths return only after checking the signature, cloud version and
                // SDK key. A second HTTP request here could fail after a successful write.
                if (password == null) owner.session.verifyCurrentDevice(recoveryKey, usePhrase)
                else owner.session.initializeDeviceTrust(recoveryKey, password, usePhrase)
                ensureActive()
                if (readyOwner(owner.namespace) === owner) {
                    recordTrust(DeviceTrustState(status = CurrentDeviceTrust.VERIFIED))
                }
            } catch (failure: Exception) {
                ensureActive()
                if (readyOwner(owner.namespace) === owner) recordTrust(current.failedBackupChange(securityIssue(failure)))
            } finally {
                recoveryKey.fill('\u0000')
                password?.fill('\u0000')
                if (submittedTrustSecrets === secrets) submittedTrustSecrets = null
            }
        }
    }

    internal suspend fun matchesPasswordEmail(namespace: String, email: String): Boolean =
        withEmailOwner(namespace) { it.matchesVerifiedLoginEmail(email) }

    /** Verifies the current account password without creating another server device. */
    internal suspend fun authorizePasswordSave(password: CharArray): PasswordSaveAuthorization {
        try {
            val owner = activeOwner
            val userId = mutableState.value.userId
            if (owner == null || readyOwner(owner.namespace) !== owner || owner.identity?.userId != userId ||
                managedMatrixLocalpart(userId) == null
            ) {
                return PasswordSaveAuthorization.Failed(DeviceSecurityIssue.Unavailable)
            }
            val confirmed = owner.session.confirmCurrentPassword(password)
            return when {
                !confirmed -> PasswordSaveAuthorization.Failed(DeviceSecurityIssue.Rejected)
                readyOwner(owner.namespace) !== owner || mutableState.value.userId != userId ->
                    PasswordSaveAuthorization.Failed(DeviceSecurityIssue.Unavailable)
                else -> PasswordSaveAuthorization.Confirmed(userId)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return PasswordSaveAuthorization.Failed(securityIssue(failure))
        } finally {
            password.fill('\u0000')
        }
    }

    private fun securityIssue(failure: Exception) = when ((failure as? MatrixSessionFailure)?.reason) {
        SessionFailureReason.INVALID_RECOVERY_KEY -> DeviceSecurityIssue.InvalidRecoveryKey
        SessionFailureReason.CREDENTIALS_REJECTED, SessionFailureReason.PASSWORD_REJECTED -> DeviceSecurityIssue.Rejected
        SessionFailureReason.RATE_LIMITED -> DeviceSecurityIssue.RateLimited
        SessionFailureReason.DEVICE_TIMEOUT -> DeviceSecurityIssue.Timeout
        else -> DeviceSecurityIssue.Unavailable
    }

    fun dismissDeviceRevokeIssue() {
        mutableDevices.value = mutableDevices.value.copy(revokeIssue = null)
    }

    /** Consumes the password even if the device was already removed or the owner is closing. */
    fun revokeDevice(deviceId: String, password: CharArray) {
        val owner = activeOwner
        val current = mutableDevices.value
        if (owner == null || !canManageDevices() || current.loading || current.revokingId != null ||
            current.entries.orEmpty().none { it.id == deviceId && !it.current } || password.isEmpty()
        ) {
            password.fill('\u0000')
            return
        }
        submittedDevicePassword = password
        mutableDevices.value = current.copy(revokingId = deviceId, revokeIssue = null)
        devicesOperation = viewModelScope.launch {
            try {
                val revoked = owner.session.revokeDevice(deviceId, password)
                if (activeOwner === owner) {
                    mutableDevices.value = if (revoked) {
                        current.copy(entries = current.entries?.filterNot { it.id == deviceId }, revokeIssue = null)
                    } else {
                        current.copy(revokeIssue = DeviceRevokeIssue.Unavailable)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (activeOwner === owner) {
                    val issue = when ((failure as? MatrixSessionFailure)?.reason) {
                        SessionFailureReason.CREDENTIALS_REJECTED -> DeviceRevokeIssue.CredentialsRejected
                        SessionFailureReason.RATE_LIMITED -> DeviceRevokeIssue.RateLimited
                        SessionFailureReason.DEVICE_TIMEOUT -> DeviceRevokeIssue.Timeout
                        else -> DeviceRevokeIssue.Unavailable
                    }
                    mutableDevices.value = current.copy(revokeIssue = issue)
                }
            } finally {
                password.fill('\u0000')
                if (submittedDevicePassword === password) submittedDevicePassword = null
            }
        }
    }

    private fun canManageDevices(): Boolean {
        val current = mutableState.value
        return !cleared && current.phase == LoginPhase.Ready
    }

    private fun launchOperation(
        phase: LoginPhase,
        password: CharArray? = null,
        inviteCode: CharArray? = null,
        verificationCode: CharArray? = null,
        ticket: CharArray? = null,
        emailCode: CharArray? = null,
        action: suspend () -> Unit,
    ) {
        if (running || cleared) {
            password?.fill('\u0000')
            inviteCode?.fill('\u0000')
            verificationCode?.fill('\u0000')
            ticket?.fill('\u0000')
            emailCode?.fill('\u0000')
            return
        }
        running = true
        submittedPassword = password
        submittedInviteCode = inviteCode
        submittedVerificationCode = verificationCode
        submittedRegistrationTicket = ticket
        submittedEmailCode = emailCode
        mutableState.value = mutableState.value.copy(phase = phase, loginError = null, restrictionReason = null, issue = null)
        operation = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
            } catch (pending: DraftPending) {
                // The original SDK is still live. Generic failure handling can close it.
                resumeAfterDraftFailure(pending)
            } catch (cancelled: CancellationException) {
                challengePassword.clear()
                // ViewModel teardown cancels this scope before onCleared. Let its cleanup
                // join this operation and decide whether the saved account can keep receiving.
                if (!cleared && viewModelScope.coroutineContext[Job]?.isActive == true) {
                    withContext(NonCancellable + Dispatchers.IO) { closeOwner() }
                    if (!cleared) mutableState.value = mutableState.value.copy(
                        phase = LoginPhase.RestoreFailed, issue = LoginHostIssue.RestoreFailed,
                    )
                }
                throw cancelled
            } catch (failure: Exception) {
                handleFailure(phase, failure)
            } catch (_: LinkageError) {
                handleFailure(phase, null)
            } finally {
                password?.fill('\u0000')
                inviteCode?.fill('\u0000')
                verificationCode?.fill('\u0000')
                if (submittedPassword === password) submittedPassword = null
                if (submittedInviteCode === inviteCode) submittedInviteCode = null
                if (submittedVerificationCode === verificationCode) submittedVerificationCode = null
                submittedRegistrationTicket?.fill('\u0000')
                submittedRegistrationTicket = null
                emailCode?.fill('\u0000')
                if (submittedEmailCode === emailCode) submittedEmailCode = null
                if (phase == LoginPhase.Registering) {
                    // Also wipe inactive mailbox proofs when a storage failure or cancellation
                    // exits registration without passing through a normal navigation action.
                    val form = mutableState.value
                    if (cleared || form.phase != LoginPhase.SignIn || form.entry != LoginEntry.Registration) clearSignupEmail()
                }
                running = false
                if (phase == LoginPhase.SigningIn) {
                    val form = mutableState.value
                    val request = trustedLoginRequest
                    if (cleared || form.phase != LoginPhase.SignIn || form.secondFactor == null) {
                        // Includes storage failures during account-switch rollback.
                        clearTrustedLogin()
                        clearChallengePassword()
                    } else if (request != null && form.trustedSecondFactor?.acceptsCode == true) {
                        trustedLoginJob = viewModelScope.launch { observeTrustedLogin(request) }
                    }
                }
            }
        }
    }

    private suspend fun handleFailure(startedPhase: LoginPhase, failure: Exception?) {
        withContext(NonCancellable + Dispatchers.IO) {
            val reason = (failure as? MatrixSessionFailure)?.reason
            val error = mutableState.value.loginSubmissionError(failure)
            if (startedPhase == LoginPhase.SigningIn && error.endsLoginChallenge) {
                withContext(Dispatchers.Main.immediate) {
                    clearChallengePassword()
                    clearTrustedLogin()
                    mutableState.update { it.withoutLoginChallenge(error) }
                }
            }
            val waitingForCode = error == LoginError.TotpRequired || mutableState.value.secondFactor != null
            val keepPassword = when (error) {
                LoginError.TotpRequired, LoginError.TotpInvalid, LoginError.TrustedVerificationFailed,
                LoginError.RateLimited -> waitingForCode
                // Keep only an existing, in-memory authenticator challenge. A trusted
                // grant is single-use and cannot be replayed after an ambiguous reply.
                LoginError.RequestTimeout, LoginError.ConnectionFailed ->
                    waitingForCode && mutableState.value.trustedSecondFactor == null
                else -> false
            }
            if (!keepPassword) challengePassword.clear()
            val addition = accountAddition
            if (addition != null && startedPhase == LoginPhase.SigningIn) {
                if (activeOwner?.namespace != addition.original.ownerNamespace && !closeOwner()) {
                    mutableState.update { it.copy(phase = LoginPhase.StorageFailed, issue = LoginHostIssue.StorageUnavailable) }
                    return@withContext
                }
                val form = mutableState.value
                val trustedExpired = form.trustedSecondFactor?.acceptsCode == true &&
                    trustedLoginRequest?.awaitingApproval(SystemClock.elapsedRealtime()) != true
                withContext(Dispatchers.Main.immediate) {
                    if (trustedExpired) {
                        clearTrustedLogin()
                        clearChallengePassword()
                    }
                    if (waitingForCode && challengePassword.isAvailable()) startChallengePasswordTimeout()
                }
                mutableState.value = form.copy(
                    phase = LoginPhase.SignIn,
                    secondFactor = if (!waitingForCode) null else if (challengePassword.isAvailable()) {
                        LoginSecondFactor.Code
                    } else LoginSecondFactor.PasswordAndCode,
                    trustedSecondFactor = if (trustedExpired) TrustedSecondFactor.Expired else form.trustedSecondFactor,
                    loginError = error,
                    restrictionReason = (failure as? MatrixSessionFailure)?.restrictionReason,
                    issue = LoginHostIssue.LoginFailed,
                )
                if (!form.addingAccount) accountAddition = null
                return@withContext
            }
            val addingRegistration = addition?.takeIf { startedPhase == LoginPhase.Registering }
            if (reason == SessionFailureReason.SESSION_INVALIDATED && addingRegistration == null) {
                val owner = activeOwner
                val retired = try {
                    owner?.beginRetirement()
                    owner?.let(pushEnrollment::clearLocal)
                    val stored = metadata.readAccount()
                    metadata.retireSession(RINLO_SERVER_URL, owner?.namespace ?: stored?.namespace ?: PRIMARY_NAMESPACE)
                    refreshSavedAccounts()
                    true
                } catch (_: Exception) { false }
                if (closeOwner() && retired) showReauthentication()
                else mutableState.value = mutableState.value.copy(phase = LoginPhase.StorageFailed, issue = LoginHostIssue.StorageUnavailable)
                return@withContext
            }
            // A rejected signup or verification code belongs to the new account. Keep the original
            // SDK running and its encrypted store intact until a verified device has been issued.
            val original = addingRegistration?.original
            val keepOriginal = original?.phase == LoginPhase.Ready && activeOwner?.let {
                it.namespace == original.ownerNamespace && it.identity?.userId == original.userId
            } == true
            if (!keepOriginal && !closeOwner()) {
                challengePassword.clear()
                mutableState.value = mutableState.value.copy(phase = LoginPhase.StorageFailed, issue = LoginHostIssue.StorageUnavailable)
                return@withContext
            }
            val ownerBusy = failure is LoginHostFailure && failure.reason == HostFailureReason.OWNER_BUSY ||
                failure is MatrixSessionFailure && failure.reason == SessionFailureReason.ALREADY_OWNED
            try {
                val stored = metadata.readAccount()
                val returnToAddition = original != null &&
                    (original.phase != LoginPhase.Ready || stored?.namespace == original.ownerNamespace)
                val needsResume = !returnToAddition && metadata.repositoryNeedsResume(stored?.namespace ?: PRIMARY_NAMESPACE)
                mutableState.value = when {
                    needsResume || !returnToAddition && stored != null && !stored.needsSignIn -> mutableState.value.copy(
                        phase = LoginPhase.RestoreFailed,
                        issue = if (ownerBusy) LoginHostIssue.OwnerBusy else LoginHostIssue.RestoreFailed,
                    )
                    startedPhase == LoginPhase.SigningIn || startedPhase == LoginPhase.Registering -> {
                        val form = mutableState.value
                        val trustedExpired = form.trustedSecondFactor?.acceptsCode == true &&
                            trustedLoginRequest?.awaitingApproval(SystemClock.elapsedRealtime()) != true
                        if (trustedExpired) withContext(Dispatchers.Main.immediate) {
                            clearTrustedLogin()
                            clearChallengePassword()
                        }
                        val signInAfterRegistration = failure is MatrixSessionFailure &&
                            failure.reason == SessionFailureReason.REGISTRATION_SIGN_IN_REQUIRED
                        form.copy(
                            phase = LoginPhase.SignIn,
                            entry = if (signInAfterRegistration) LoginEntry.Default else form.entry,
                            userId = if (signInAfterRegistration) form.signupEmail.email.trim() else form.userId,
                            registrationNickname = if (signInAfterRegistration) "" else form.registrationNickname,
                            signupEmail = if (signInAfterRegistration) SignupEmailForm() else form.signupEmail,
                            secondFactor = if (!waitingForCode) null else if (challengePassword.isAvailable()) {
                                LoginSecondFactor.Code
                            } else {
                                LoginSecondFactor.PasswordAndCode
                            },
                            trustedSecondFactor = if (trustedExpired) TrustedSecondFactor.Expired else form.trustedSecondFactor,
                            restrictionReason = (failure as? MatrixSessionFailure)?.restrictionReason,
                            loginError = when {
                                failure is EmailVerificationFailure || reason == SessionFailureReason.REGISTRATION_VERIFICATION_REQUIRED -> null
                                else -> error
                            },
                            issue = LoginHostIssue.LoginFailed,
                        )
                    }
                    else -> mutableState.value.copy(phase = LoginPhase.StorageFailed, issue = LoginHostIssue.StorageUnavailable)
                }
                if (startedPhase == LoginPhase.Registering) {
                    withContext(Dispatchers.Main.immediate) {
                        val current = mutableState.value
                        if (!current.addingAccount) accountAddition = null
                        if (current.phase != LoginPhase.SignIn || current.entry != LoginEntry.Registration) clearSignupEmail()
                        if (!cleared && current.phase == LoginPhase.SignIn && current.entry == LoginEntry.Registration) {
                            val verificationFailure = failure as? EmailVerificationFailure
                            val submitted = submittedRegistrationTicket
                            val mailbox = signupMailbox()
                            if (verificationFailure != null) {
                                if (verificationFailure.reason == EmailVerificationReason.AlreadyInUse) mailbox?.clearProof()
                                setSignupEmailIssue(verificationFailure.reason.signupEmailIssue())
                            } else if (reason == SessionFailureReason.REGISTRATION_VERIFICATION_REQUIRED) {
                                mailbox?.clearProof()
                                setSignupEmailIssue(SignupEmailIssue.RequestCode)
                            } else if (submitted != null && mailbox != null) {
                                // The OTP has been consumed. Only a definitive rejection that leaves
                                // the ticket reusable may be retried. Never renew a previous deadline.
                                if (reason in setOf(SessionFailureReason.INVITE_REJECTED, SessionFailureReason.NICKNAME_RESERVED,
                                        SessionFailureReason.INVALID_NICKNAME, SessionFailureReason.PASSWORD_REJECTED,
                                        SessionFailureReason.RATE_LIMITED)) {
                                    if (mailbox.ticket == null) {
                                        mailbox.challengeId = null
                                        mailbox.ticket = submitted.copyOf()
                                        mailbox.expiresAt = SystemClock.elapsedRealtime() + 600_000L
                                    }
                                } else mailbox.clearProof()
                            }
                            refreshSignupEmailClock()
                        }
                    }
                }
                if (mutableState.value.phase == LoginPhase.SignIn && mutableState.value.secondFactor != null &&
                    challengePassword.isAvailable()
                ) {
                    withContext(Dispatchers.Main.immediate) {
                        startChallengePasswordTimeout()
                    }
                } else {
                    challengePassword.clear()
                }
            } catch (_: Exception) {
                challengePassword.clear()
                mutableState.value = mutableState.value.copy(phase = LoginPhase.StorageFailed, issue = LoginHostIssue.StorageUnavailable)
            }
        }
    }

    private fun canRetainNoticesOnExit(owner: LoginSessionOwner): Boolean {
        val login = mutableState.value
        when (login.phase) {
            LoginPhase.Ready, LoginPhase.Restoring, LoginPhase.StartingSync -> Unit
            LoginPhase.SignIn, LoginPhase.SigningIn, LoginPhase.Registering -> if (!login.addingAccount) return false
            else -> return false
        }
        val account = runCatching { BackgroundDelivery.selected(getApplication<Application>())?.account }
            .getOrNull() ?: return false
        return account.namespace == owner.namespace && account.identity == owner.identity
    }

    private suspend fun closeOwner(releasingUi: Boolean = false): Boolean {
        val owner = activeOwner ?: return true
        return LoginCleanup().closeSession(
            close = owner::close,
            onClosed = { if (activeOwner === owner) activeOwner = null },
        ) {
            step { owner.beginClose() }
            // Finishing an Activity doesn't mark messages read. Check the persisted delivery
            // binding on IO while this SDK still excludes a replacement owner or a cold wake.
            val keepNotices = releasingUi && canRetainNoticesOnExit(owner)
            withContext(Dispatchers.Main.immediate) {
                noticeFocus.update { NoticeFocus(foreground = it.foreground) }
                step { deliveryCheckJob?.cancel() }
                deliveryCheckJob = null
                mutableDeliveryCheck.value = null
                mutableDeliveryMode.value = null
                unconfirmedProvider.value = false
                step { closeCalls() }
                step { administration.setOwner(null) }
                step { updates.follow(null, foreground = false, viewing = false) }
                step { AutoReplySession.stop(getApplication<Application>()) }
                step { invalidationWatcher?.cancel() }
                step { historyGuide.clear() }
                verifier.value = null
                step { nicknameOperation?.cancelAndJoin() }
                step { avatarCrop.clear() }
                pendingPhotoCrop.value = null
                chatPhotoPick = null
                step { chatCamera.close() }
                step { chatVoice.close() }
                step { chatLocation.close() }
                step { avatarOperation?.cancelAndJoin() }
                step { devicesOperation?.cancelAndJoin() }
                step { deviceTrustOperation?.cancelAndJoin() }
                mutableDevices.value = DeviceManagementState()
                mutableDeviceTrust.value = DeviceTrustState()
                step { banners.setForegroundOwner(null) }
                step { announcements.clearAccount() }
                step { social.releasePresence(owner.session) }
                step { policyJob?.cancel() }
                policyJob = null
                step { restrictions.unbind() }
                step { social.detach() }
                step { ai.detach() }
                if (!keepNotices) step { systemNotices.clear() }
                step { chatFiles.detach() }
                step { chat.detach() }
            }
        }
    }

    suspend fun authenticatorStatus(): Boolean = withAuthenticator { it.totpEnabled() }

    suspend fun beginAuthenticator(password: CharArray): CharArray =
        try { withAuthenticator { it.beginTotp(password) } } finally { password.fill('\u0000') }

    suspend fun enableAuthenticator(code: CharArray): List<CharArray> =
        try { withAuthenticator { it.enableTotp(code) } } finally { code.fill('\u0000') }

    suspend fun disableAuthenticator(password: CharArray, code: CharArray) {
        try {
            withAuthenticator { it.disableTotp(password, code) }
        } finally {
            password.fill('\u0000')
            code.fill('\u0000')
        }
    }

    private suspend fun <T> withAuthenticator(action: suspend (AndroidMatrixSession) -> T): T {
        val owner = activeOwner?.takeIf { canManageDevices() }
            ?: throw AuthenticatorFailure(AuthenticatorIssue.Unavailable)
        try {
            val result = action(owner.session)
            if (readyOwner(owner.namespace) !== owner) {
                if (result is CharArray) result.fill('\u0000')
                if (result is List<*>) result.forEach { (it as? CharArray)?.fill('\u0000') }
                throw AuthenticatorFailure(AuthenticatorIssue.Unavailable)
            }
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: MatrixSessionFailure) {
            val issue = when (failure.reason) {
                SessionFailureReason.CREDENTIALS_REJECTED -> AuthenticatorIssue.Password
                SessionFailureReason.TOTP_INVALID -> AuthenticatorIssue.Code
                SessionFailureReason.RATE_LIMITED -> AuthenticatorIssue.RateLimited
                SessionFailureReason.DEVICE_TIMEOUT -> AuthenticatorIssue.Timeout
                else -> AuthenticatorIssue.Unavailable
            }
            throw AuthenticatorFailure(issue)
        }
    }

    override fun onCleared() {
        cleared = true
        val cleanup = LoginCleanup()
        cleanup.step { activeOwner?.beginClose() }
        cleanup.step { diagnosticRuns.current.stop() }
        cleanup.step { closeCalls() }
        cleanup.step { chatTextDrafts.retain(emptyList()) }
        cleanup.step { chatCamera.close() }
        cleanup.step { chatVoice.dispose() }
        cleanup.step { chatLocation.close() }
        submittedPassword?.fill('\u0000')
        submittedPassword = null
        submittedInviteCode?.fill('\u0000')
        submittedInviteCode = null
        submittedVerificationCode?.fill('\u0000')
        submittedVerificationCode = null
        cleanup.step { clearSignupEmail() }
        submittedRegistrationTicket?.fill('\u0000')
        submittedRegistrationTicket = null
        submittedEmailCode?.fill('\u0000')
        submittedEmailCode = null
        cleanup.step { clearChallengePassword() }
        cleanup.step { clearTrustedLogin() }
        submittedDevicePassword?.fill('\u0000')
        submittedDevicePassword = null
        submittedTrustSecrets?.let { (key, password) ->
            key.fill('\u0000')
            password?.fill('\u0000')
        }
        submittedTrustSecrets = null
        val finishing = listOfNotNull(operation, nicknameOperation, devicesOperation, deviceTrustOperation)
        finishing.forEach { job -> cleanup.step { job.cancel() } }
        // Do not launch cleanup on the cancelled viewModelScope. Joining first also covers an
        // owner assigned inside an IO action while cancellation is being delivered to its caller.
        cleanupScope.launch {
            try {
                finishing.forEach { job -> cleanup.step { job.join() } }
                closeOwner(releasingUi = true)
            } finally { cleanupScope.cancel() }
        }
        super.onCleared()
    }
}

internal data class NoticeFocus(
    val foreground: Boolean = false,
    val roomId: String? = null,
    val activity: Boolean = false,
    val contactsNamespace: String? = null,
    val pageNamespace: String? = null,
) {
    fun viewingContacts(namespace: String): Boolean = foreground && contactsNamespace == namespace
    override fun toString() = "NoticeFocus(redacted)"
}

internal fun interface NoticeCallWindow {
    fun callStateFor(namespace: String): StateFlow<CallUi?>?
}

/** A resumed Activity can lie entirely behind the call dialog. Keep presence and the
 * underlying route intact, but suppress notifications only for content the user can see. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class NoticeVisibility(
    private val namespace: String,
    private val pages: StateFlow<NoticeFocus>,
    private val controllers: StateFlow<NoticeCallWindow?>,
) {
    val current: NoticeFocus
        get() {
            val page = pages.value
            val covered = controllers.value?.callStateFor(namespace)?.value?.showsMiniWindow == false
            if (!page.foreground || covered) return NoticeFocus(foreground = page.foreground)
            val samePage = page.pageNamespace == namespace
            return NoticeFocus(
                foreground = true,
                roomId = page.roomId.takeIf { samePage },
                activity = samePage && page.activity,
                contactsNamespace = page.contactsNamespace.takeIf { it == namespace },
            )
        }

    private val coverage = controllers.flatMapLatest { controller ->
        controller?.callStateFor(namespace)?.map { it?.showsMiniWindow == false }?.distinctUntilChanged()
            ?: flowOf(false)
    }
    val changes = combine(pages, coverage) { _, _ -> current }.distinctUntilChanged()

    // Projection, Android's notification snapshot and pacing can suspend. A stale foreground
    // projection must never commit suppression receipts for a newly covered conversation.
    fun authorization(expected: NoticeFocus, ownerActive: () -> Boolean) = WakeAuthorization { commit ->
        if (!ownerActive() || current != expected) false else {
            commit()
            true
        }
    }
}

private data class ContactNoticeSet(
    val count: Int = 0,
    val previews: List<RinloNoticePreview> = emptyList(),
    val handoffs: Set<String> = emptySet(),
)

internal data class SystemNoticeInput(
    val counts: RinloNoticeCounts?,
    val preferences: RinloNoticePreferences,
    val focus: NoticeFocus,
    val rooms: List<DirectRoom>,
    val unread: Map<String, Int>,
    val chatsReady: Boolean,
) {
    val activeRoomId: String? get() = focus.roomId.takeIf { focus.foreground }
    val viewingActivity: Boolean get() = focus.foreground && focus.activity
    override fun toString(): String = "SystemNoticeInput(redacted)"
}

/**
 * During restoration the SDK repeatedly fills in previews, avatars and read receipts. Only
 * project rooms that can change a notification or a suppression receipt. Keep focus changes
 * (including resume) and every change of an unread event even if its count stays the same.
 * The distinct collector is recreated per owner, without delaying delivery.
 */
internal fun projectSystemNotices(
    counts: RinloNoticeCounts?,
    unread: Map<String, Int>,
    options: RinloNoticePreferences,
    focus: NoticeFocus,
    chats: List<DirectRoom>,
    directory: RoomDirectory = RoomDirectory.READY,
    indexLoaded: Boolean = true,
): SystemNoticeInput {
    val activeRoom = focus.roomId.takeIf { focus.foreground }
    val rooms = mutableListOf<DirectRoom>()
    val noticeCounts = mutableMapOf<String, Int>()
    for (room in chats) {
        if (room.isSelf) continue
        when (room.membership) {
            DirectMembership.INVITED -> rooms.add(room)
            DirectMembership.JOINED -> {
                val count = unread[room.id]
                // A viewed event can still be redelivered by a later cold wake. Keep it even
                // after the local read receipt. Muted and disabled rooms also need suppression.
                if ((count ?: 0) > 0 || room.id == activeRoom || room.muted ||
                    room.localHistoryCleared && room.preview == null) rooms.add(room)
                // Preserve an explicit zero without projecting every read room's preview.
                if (count != null && count >= 0) noticeCounts[room.id] = count
            }
            DirectMembership.ARCHIVED, DirectMembership.WAITING -> Unit
        }
    }
    // Only interaction counts go to update(interactionsOnly = true). The Matrix publisher
    // uses the per-room counts and contact decisions directly, never the Dock totals.
    return SystemNoticeInput(counts?.copy(chat = 0, contacts = 0), options, focus, rooms, noticeCounts,
        chatsReady = directory == RoomDirectory.READY && indexLoaded)
}
