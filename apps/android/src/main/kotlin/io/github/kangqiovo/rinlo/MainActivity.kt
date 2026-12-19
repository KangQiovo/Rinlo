package io.github.kangqiovo.rinlo

import android.Manifest
import android.app.Application
import android.app.LocaleManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import android.widget.Toast
import io.github.kangqiovo.rinlo.admin.AdminSection
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.DirectRoomOption
import io.github.kangqiovo.rinlo.chat.ForwardedRecordContent
import io.github.kangqiovo.rinlo.sdk.AndroidSdkPreflight
import io.github.kangqiovo.rinlo.sdk.AndroidStoreKeyProvider
import io.github.kangqiovo.rinlo.sdk.SdkPreflightReport
import io.github.kangqiovo.rinlo.media.readPickedMotionPhoto
import io.github.kangqiovo.rinlo.session.MAX_RINLO_ACCOUNTS_PER_DEVICE
import io.github.kangqiovo.rinlo.session.completePasswordRecovery
import io.github.kangqiovo.rinlo.session.startPasswordRecovery
import io.github.kangqiovo.rinlo.ui.ChatCameraPhase
import io.github.kangqiovo.rinlo.ui.AccountSwitchPage
import io.github.kangqiovo.rinlo.ui.ChatHistoryLookup
import io.github.kangqiovo.rinlo.ui.ChatLocationActions
import io.github.kangqiovo.rinlo.ui.DeviceSecurityIssue
import io.github.kangqiovo.rinlo.ui.DeviceSecuritySection
import io.github.kangqiovo.rinlo.ui.HistoryVerificationDialog
import io.github.kangqiovo.rinlo.ui.HistoryPhraseRestoreDialog
import io.github.kangqiovo.rinlo.ui.AuthenticatorActions
import io.github.kangqiovo.rinlo.ui.HomeNotificationDestination
import io.github.kangqiovo.rinlo.ui.HomeRoute
import io.github.kangqiovo.rinlo.ui.AgentLanding
import io.github.kangqiovo.rinlo.ui.RinloAction
import io.github.kangqiovo.rinlo.ui.AvatarImageProvider
import io.github.kangqiovo.rinlo.ui.AvatarImageSource
import io.github.kangqiovo.rinlo.ui.LoginScreen
import io.github.kangqiovo.rinlo.ui.LocalRinloMapRoute
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import io.github.kangqiovo.rinlo.ui.BrowserChoiceDialog
import io.github.kangqiovo.rinlo.ui.ChatWebBrowser
import io.github.kangqiovo.rinlo.ui.LocalChatWebBrowser
import io.github.kangqiovo.rinlo.ui.LoginSecondFactor
import io.github.kangqiovo.rinlo.ui.TrustedDeviceApprovalSettings
import io.github.kangqiovo.rinlo.ui.TrustedDeviceCredentialDialog
import io.github.kangqiovo.rinlo.ui.TrustedLoginApprovalDialog
import io.github.kangqiovo.rinlo.ui.TrustedLoginCodeDialog
import io.github.kangqiovo.rinlo.ui.TrustedPasswordResetApprovalDialog
import io.github.kangqiovo.rinlo.ui.TrustedPasswordResetCodeDialog
import io.github.kangqiovo.rinlo.ui.MessengerHome
import io.github.kangqiovo.rinlo.ui.ChatVoiceActions
import io.github.kangqiovo.rinlo.ui.ChatVoiceIssue
import io.github.kangqiovo.rinlo.ui.ChatVoicePhase
import io.github.kangqiovo.rinlo.ui.MomentsAction
import io.github.kangqiovo.rinlo.ui.MomentsActivity
import io.github.kangqiovo.rinlo.ui.MomentsHome
import io.github.kangqiovo.rinlo.ui.TopAnnouncementWindow
import io.github.kangqiovo.rinlo.ui.MemberFeatureNoticeDialog
import io.github.kangqiovo.rinlo.ui.RinloBuildNotice
import io.github.kangqiovo.rinlo.ui.RinloPresenceActions
import io.github.kangqiovo.rinlo.ui.MomentsPickerTarget
import io.github.kangqiovo.rinlo.ui.MomentsRoute
import io.github.kangqiovo.rinlo.ui.AiAssistPanel
import io.github.kangqiovo.rinlo.ui.HarnessAccount
import io.github.kangqiovo.rinlo.ui.HarnessInstall
import io.github.kangqiovo.rinlo.ui.HarnessState
import io.github.kangqiovo.rinlo.ui.PageTransition
import io.github.kangqiovo.rinlo.ui.PasswordRecoveryScreen
import io.github.kangqiovo.rinlo.ui.RegistrationCompleteDialog
import io.github.kangqiovo.rinlo.ui.RinloApp
import io.github.kangqiovo.rinlo.ui.AppUpdates
import io.github.kangqiovo.rinlo.ui.AppUpdateAvailableDialog
import io.github.kangqiovo.rinlo.ui.RinloAppIcon
import io.github.kangqiovo.rinlo.ui.RinloAppInfo
import io.github.kangqiovo.rinlo.ui.RinloAdmin
import io.github.kangqiovo.rinlo.ui.RinloAdminActions
import io.github.kangqiovo.rinlo.ui.AccountDeletionActions
import io.github.kangqiovo.rinlo.ui.RinloFrame
import io.github.kangqiovo.rinlo.ui.RinloFilePreview
import io.github.kangqiovo.rinlo.ui.rememberOriginalSourceInfo
import io.github.kangqiovo.rinlo.ui.ChatFileAction
import io.github.kangqiovo.rinlo.ui.RinloNoticeActions
import io.github.kangqiovo.rinlo.ui.RinloPermissionActions
import io.github.kangqiovo.rinlo.ui.RinloPermissionStatus
import io.github.kangqiovo.rinlo.ui.RinloThemeMode
import io.github.kangqiovo.rinlo.ui.SavedPasswordIssue
import io.github.kangqiovo.rinlo.ui.SecondFactorScreen
import io.github.kangqiovo.rinlo.ui.SessionLoadingOverlay
import io.github.kangqiovo.rinlo.ui.SessionScreen
import io.github.kangqiovo.rinlo.ui.SystemPasswordFeedback
import io.github.kangqiovo.rinlo.ui.SwitchableAccount
import io.github.kangqiovo.rinlo.ui.defaultServerIdentifierLabel
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private enum class ActivityPage(val depth: Int) {
    LOGIN(0), REGISTRATION(1), RECOVERY(1), SAVED_ACCOUNTS(1), SECOND_FACTOR(1), STATUS(1), HOME(2), DIAGNOSTICS(3),
}

private data class BackDestination(
    val owner: String?,
    val phase: LoginPhase,
    val entry: LoginEntry,
    val route: HomeRoute,
    val roomId: String?,
    val previewId: String?,
    val momentsRoute: MomentsRoute,
    val diagnostics: Boolean,
    val secondFactor: Boolean,
    val passwordRecovery: Boolean,
    val savedAccountPicker: Boolean,
    val addingAccount: Boolean,
    val composerTools: Boolean,
    val selectingMessages: Boolean,
    val chatCamera: Boolean,
    val chatVoice: Boolean,
    val adminSection: AdminSection?,
    val shareId: Long?,
    val momentsDepth: Int,
)

class MainActivity : ComponentActivity() {
    private val model by lazy(LazyThreadSafetyMode.NONE) { ViewModelProvider(this)[LoginViewModel::class.java] }
    private var pendingNativeSave: CharArray? = null
    private var updateOnly = false
    private val notificationDestination = MutableStateFlow<NoticeDestination?>(null)
    private val updateNoticeOwner = MutableStateFlow<String?>(null)
    // A share delivered from another task must reuse this Activity and its single Matrix session.
    private val shareIntentFiles get() = model.chatFiles.inbox.pending
    private val postInbox by lazy(LazyThreadSafetyMode.NONE) { ViewModelProvider(this)[MomentsPostInbox::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (BuildConfig.BUILD_TYPE == "debug") {
            val wasUpdateOnly = savedInstanceState?.getBoolean("rinlo.updateOnly") == true
            if (DebugServices.blocked) enterUpdateOnly(recreating = wasUpdateOnly)
            else if (wasUpdateOnly) viewModelStore.clear()
            watchDebugPolicy()
            if (updateOnly) return
        }
        val initialIntent = intent
        if (initialIntent?.action == Intent.ACTION_VIEW) {
            // Keep the launch identity stable through recreation. Only the in-memory inbox
            // can consume it; restored and history launches never requeue a previous tap.
            if (savedInstanceState == null) receivePostLink(initialIntent)
        } else {
            readNotificationIntent(initialIntent)
            if (savedInstanceState == null && initialIntent != null) captureShare(initialIntent)
        }
        enableEdgeToEdge()
        val preferences = AppearancePreferences(this)
        // Skip unrelated service queries while restoring an account. Each destination
        // still sees real platform capabilities on its first frame.
        val aboutInfo by lazy(LazyThreadSafetyMode.NONE) {
            val info = packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            RinloAppInfo(
                version = info.versionName.orEmpty(),
                build = info.longVersionCode,
                revision = BuildConfig.SOURCE_REVISION,
                sourceDate = BuildConfig.SOURCE_DATE,
                buildTime = BuildConfig.BUILD_TIME,
                debug = BuildConfig.DEBUG,
            )
        }
        val localeManager by lazy(LazyThreadSafetyMode.NONE) { checkNotNull(getSystemService(LocaleManager::class.java)) }
        val passwordManager by lazy(LazyThreadSafetyMode.NONE) { AndroidPasswordManager(this) }
        val passwordReceipt by lazy(LazyThreadSafetyMode.NONE) { SystemPasswordReceipt(applicationContext) }
        val authenticatorActions = AuthenticatorActions(
            model::authenticatorStatus, model::beginAuthenticator, model::enableAuthenticator,
            model::disableAuthenticator, ::copySecurityValue,
        )
        val trustedApproval = TrustedDeviceApprovalController(this, model::trustedApprovalOwner) { namespace, id ->
            model.devices.value.takeIf { it.ownerNamespace == namespace }?.entries
                ?.firstOrNull { it.id == id }?.let { it.modelName ?: it.name }
        }
        val administration = model.administration
        val adminActions = RinloAdminActions(
            loadMemberFeatures = administration::loadMemberFeatures,
            announcementRecipients = administration::announcementRecipients,
            setMemberFeatures = administration::setMemberFeatures,
            resolveReport = administration::resolveReport,
            resolveAppeal = administration::resolveAppeal,
            appealEvidence = administration::appealEvidence,
            load = administration::load,
            refresh = administration::refresh,
            openRoom = administration::openRoom,
            previewRoomCleanup = administration::previewRoomCleanup,
            applyRoomCleanup = administration::applyRoomCleanup,
            discardRoomCleanup = administration::discardRoomCleanup,
            lock = administration::lock,
            deactivate = administration::deactivate,
            resetNickname = administration::resetNickname,
            sendPasswordResetEmail = administration::sendPasswordResetEmail,
            setAdministrator = administration::setAdministrator,
            setDebugPolicy = administration::setDebugPolicy,
            decide = administration::decide,
            startBackup = administration::startBackup,
            probeService = administration::probeService,
            markTest = administration::markTest,
            createInvite = administration::createInvite,
            revokeInvite = administration::revokeInvite,
            previewAnnouncement = administration::previewAnnouncement,
            saveAnnouncement = administration::saveAnnouncement,
            withdrawAnnouncement = administration::withdrawAnnouncement,
            deleteMoment = administration::deleteMoment,
            dismissIssuedInvite = administration::dismissIssuedInvite,
            dismissFeedback = administration::dismissFeedback,
            copyInvite = { code ->
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    administration.state.value.issuedInvite?.code == code) copySecurityValue(code)
            },
        )
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val accountDeletion by model.accountDeletion.collectAsStateWithLifecycle()
            val deletionCompleteLabel = stringResource(Res.string.account_deletion_done)
            LaunchedEffect(state.accountDeletionComplete) {
                if (state.accountDeletionComplete) {
                    Toast.makeText(this@MainActivity, deletionCompleteLabel, Toast.LENGTH_SHORT).show()
                    model.acknowledgeAccountDeletion()
                }
            }
            val savedAccounts by model.savedAccounts.collectAsStateWithLifecycle()
            val adminState by administration.state.collectAsStateWithLifecycle()
            val updateState by model.updates.state.collectAsStateWithLifecycle()
            // The login field also lives in state.userId. Typing into it is not an
            // account change and must not re-hash every saved account on each key.
            val signedInId = state.userId.takeIf { state.phase == LoginPhase.Ready }
            val accountsForDisplay by remember(
                savedAccounts, state.ownerNamespace, signedInId, state.nickname.value, adminState.administratorId,
            ) {
                lazy(LazyThreadSafetyMode.NONE) {
                    savedAccounts.map { account ->
                        val current = account.userId == signedInId
                        SwitchableAccount(
                            userId = account.userId,
                            nickname = state.nickname.value.takeIf { current },
                            isAdministrator = if (current) adminState.administratorId == account.userId else
                                !account.requiresSignIn && administration.wasAdministrator(account.userId),
                            requiresSignIn = account.requiresSignIn,
                        )
                    }
                }
            }
            val inboxBanners by model.inboxBanners.collectAsStateWithLifecycle()
            val activeAnnouncement by model.activeAnnouncement.collectAsStateWithLifecycle()
            val openingAnnouncement by model.openingFullScreenAnnouncement.collectAsStateWithLifecycle()
            val trustedSettings by trustedApproval.settings.collectAsStateWithLifecycle()
            val trustedCredential by trustedApproval.credential.collectAsStateWithLifecycle()
            val trustedRequest by trustedApproval.request.collectAsStateWithLifecycle()
            val trustedCode by trustedApproval.code.collectAsStateWithLifecycle()
            val avatarCrop by model.avatarCropRequest.collectAsStateWithLifecycle()
            val chat by model.directChat.collectAsStateWithLifecycle()
            val calls by model.calls.collectAsStateWithLifecycle()
            val features by model.memberFeatures.collectAsStateWithLifecycle()
            val featureNotice by model.featureNotice.collectAsStateWithLifecycle()
            val groupRoster by model.groupRoster.collectAsStateWithLifecycle()
            val chatFileDraft by model.chatFiles.draft.collectAsStateWithLifecycle()
            val chatCamera by model.chatCameraState.collectAsStateWithLifecycle()
            val chatVoice by model.chatVoice.state.collectAsStateWithLifecycle()
            val chatLocation by model.chatLocationState.collectAsStateWithLifecycle()
            val chatFileProgress by model.chatFiles.progress.collectAsStateWithLifecycle()
            val chatAttachmentUploads by model.chatFiles.uploads.collectAsStateWithLifecycle()
            val chatShareTargets by model.chatFiles.shares.collectAsStateWithLifecycle()
            val filePreview by model.chatFiles.preview.collectAsStateWithLifecycle()
            val inlineVoice by model.chatFiles.inlineVoice.collectAsStateWithLifecycle()
            val voiceTranscripts by model.chatFiles.voiceTranscripts.collectAsStateWithLifecycle()
            val incomingFiles by shareIntentFiles.collectAsStateWithLifecycle()
            val devices by model.devices.collectAsStateWithLifecycle()
            val deviceTrust by model.deviceTrust.collectAsStateWithLifecycle()
            val historyPrompt by model.historyPrompt.collectAsStateWithLifecycle()
            val historyVerifier by model.historyVerifier.collectAsStateWithLifecycle()
            val moments by model.moments.collectAsStateWithLifecycle()
            val photoCrop by model.pickedPhotoCrop.collectAsStateWithLifecycle()
            val aiSettings by model.aiSettings.collectAsStateWithLifecycle()
            val aiRooms by model.aiRooms.collectAsStateWithLifecycle()
            val autoReply by model.autoReply.collectAsStateWithLifecycle()
            val noticeCounts by model.noticeCounts.collectAsStateWithLifecycle()
            val unreadChatRooms by model.unreadChatRooms.collectAsStateWithLifecycle()
            val noticePreferences by model.noticePreferences.collectAsStateWithLifecycle()
            val deliveryRoute by BackgroundDelivery.route.collectAsStateWithLifecycle()
            val receiverRunning by BackgroundDelivery.connected.collectAsStateWithLifecycle()
            val receiverOwner by BackgroundDelivery.continuityNamespace.collectAsStateWithLifecycle()
            val deliveryLaunch by BackgroundDelivery.launchState.collectAsStateWithLifecycle()
            val pausedDeliveryOwner by BackgroundDelivery.pausedNamespace.collectAsStateWithLifecycle()
            val deliveryRestore by BackgroundDelivery.resumeOnOpen.collectAsStateWithLifecycle()
            val deliveryBoot by BackgroundDelivery.resumeOnBoot.collectAsStateWithLifecycle()
            val deliveryCheck by model.deliveryCheck.collectAsStateWithLifecycle()
            val deliveryMode by model.deliveryMode.collectAsStateWithLifecycle()
            val selectingDelivery by model.selectingDelivery.collectAsStateWithLifecycle()
            val registrationFailed by model.registrationFailed.collectAsStateWithLifecycle()
            val pendingNotice by notificationDestination.collectAsStateWithLifecycle()
            val credentialScope = rememberCoroutineScope()
            var appearance by remember { mutableStateOf(preferences.read()) }
            val homeNamespace = state.ownerNamespace
            val ownsReceiver = homeNamespace != null && receiverOwner == homeNamespace
            val deliveryConnected = ownsReceiver && receiverRunning
            val homeLaunch = deliveryLaunch?.takeIf { it.namespace == homeNamespace }?.status
            var resolvedNotice by remember(pendingNotice, homeNamespace) { mutableStateOf(false) }
            var contactRoom by remember(pendingNotice, homeNamespace) { mutableStateOf<String?>(null) }
            var noticeChange by remember(pendingNotice, homeNamespace) { mutableStateOf<String?>(null) }
            var noticeActivity by remember(pendingNotice, homeNamespace) { mutableStateOf<MomentsActivity?>(null) }
            val reviewAllowed = pendingNotice?.let { !it.groupReviews || it.allowsRoom(noticePreferences) } ?: true
            LaunchedEffect(pendingNotice, homeNamespace, state.phase, reviewAllowed) {
                val target = pendingNotice ?: return@LaunchedEffect
                if (target.tab == HomeNotificationDestination.MESSAGES) return@LaunchedEffect
                if (state.phase != LoginPhase.Ready || homeNamespace == null) return@LaunchedEffect
                if (!target.accepts(homeNamespace) || !reviewAllowed) {
                    consumeNotice(target)
                    return@LaunchedEffect
                }
                // A cold start can finish restoring the account before the first room projection.
                if (target.tab == HomeNotificationDestination.CONTACTS && target.roomKey != null &&
                    target.allowsRoom(noticePreferences)
                ) {
                    val match = withTimeoutOrNull(3_000L) {
                        target.contactTarget(homeNamespace, model.contactUpdates(homeNamespace), model.directChat.map { it.rooms })
                    }
                    noticeChange = (match as? ContactNoticeTarget.Update)?.eventId
                    contactRoom = (match as? ContactNoticeTarget.Invitation)?.roomId
                }
                noticeActivity = if (target.activityKey == null) null else withTimeoutOrNull(4_000L) {
                    model.resolveActivityNotice(homeNamespace, target)
                }
                resolvedNotice = true
            }
            var homeRoute by rememberSaveable(homeNamespace) { mutableStateOf(HomeRoute.TABS) }
            var fromUpdatePrompt by rememberSaveable(homeNamespace) { mutableStateOf(false) }
            fun returnFromUpdates() {
                fromUpdatePrompt = false
                homeRoute = HomeRoute.TABS
            }
            val visiblePhotoCrop = photoCrop?.takeIf { request ->
                model.isPickedPhotoCropCurrent(request) && when (request.destination) {
                    is PickedPhotoDestination.Chat -> homeRoute == HomeRoute.TABS
                    is PickedPhotoDestination.Moments -> homeRoute == HomeRoute.MOMENTS
                }
            }
            LaunchedEffect(photoCrop, visiblePhotoCrop, chat.selectedRoomId, moments.route, state.phase) {
                if (visiblePhotoCrop == null) photoCrop?.let(model::dismissPickedPhotoCrop)
            }
            var composerToolsOpen by key(homeNamespace, chat.selectedRoomId) {
                rememberSaveable { mutableStateOf(false) }
            }
            // Keep only stable source IDs and original timestamps across history window changes.
            var selectedChatMessages by remember(homeNamespace, chat.selectedRoomId) { mutableStateOf(emptyMap<String, Long>()) }
            var diagnostics by rememberSaveable { mutableStateOf(false) }
            var openChatRecord by rememberSaveable(homeNamespace, chat.selectedRoomId) { mutableStateOf<String?>(null) }
            val fileSelection = remember(homeNamespace, homeRoute, chat.selectedRoomId, openChatRecord) {
                ChatFileSelection(credentialScope)
            }
            DisposableEffect(fileSelection) {
                model.chatFiles.retainPreviewFor(chat.selectedRoomId.takeIf { homeRoute == HomeRoute.TABS }, openChatRecord)
                onDispose { fileSelection.dispose() }
            }
            fun closeFilePreview() {
                fileSelection.cancel()
                model.chatFiles.closePreview()
            }
            var momentsReturnRoute by rememberSaveable(homeNamespace) { mutableStateOf(HomeRoute.TABS) }
            var shareReturnRoute by rememberSaveable(homeNamespace) { mutableStateOf(HomeRoute.TABS) }
            val shareRequestId = chatShareTargets?.requestId
            val visibleShareRooms = chat.rooms
            fun cancelShare() {
                if (!model.chatFiles.dismissShare(shareRequestId)) return
                if (homeRoute == HomeRoute.SHARE_TARGETS) homeRoute = shareReturnRoute
            }
            LaunchedEffect(state.phase, incomingFiles) {
                if (state.phase != LoginPhase.Ready) return@LaunchedEffect
                val request = incomingFiles ?: return@LaunchedEffect
                if (shareIntentFiles.compareAndSet(request, null) && model.memberFeatures.value.chat)
                    model.chatFiles.stageExternal(request)
            }
            LaunchedEffect(features, homeRoute, moments.route, chat.selectedRoomId) {
                if (state.phase != LoginPhase.Ready) return@LaunchedEffect
                if (!features.chat) {
                    if (chat.selectedRoomId != null) model.closeRoom()
                    if (homeRoute in setOf(HomeRoute.SHARE_TARGETS, HomeRoute.CHAT_CAMERA,
                            HomeRoute.CHAT_VOICE, HomeRoute.CHAT_LOCATION)) homeRoute = HomeRoute.TABS
                }
                if (homeRoute == HomeRoute.MOMENTS && !features.permits(moments.route)) {
                    homeRoute = HomeRoute.TABS
                }
            }
            LaunchedEffect(chatShareTargets?.requestId, features.chat) {
                if (!features.chat) {
                    if (chatShareTargets != null) model.chatFiles.clearExternalShare()
                    return@LaunchedEffect
                }
                if (chatShareTargets != null && homeRoute != HomeRoute.SHARE_TARGETS) {
                    shareReturnRoute = homeRoute
                    model.chatFiles.closePreview()
                    homeRoute = HomeRoute.SHARE_TARGETS
                } else if (chatShareTargets == null && homeRoute == HomeRoute.SHARE_TARGETS) {
                    homeRoute = shareReturnRoute
                }
            }
            LaunchedEffect(model) {
                model.chatFiles.feedback.collect { feedback ->
                    val message = when (feedback) {
                        ChatFileFeedback.Unavailable -> R.string.chat_file_unavailable_native
                        ChatFileFeedback.EmojiStill -> R.string.chat_emoji_still_native
                        ChatFileFeedback.Downloaded -> R.string.chat_file_downloaded_native
                        ChatFileFeedback.DownloadFailed -> R.string.chat_file_download_failed_native
                        ChatFileFeedback.DownloadCancelled -> R.string.chat_file_download_cancelled_native
                        ChatFileFeedback.NoViewer -> R.string.chat_file_no_viewer_native
                        ChatFileFeedback.TooManyFiles -> R.string.chat_file_too_many_native
                        ChatFileFeedback.QueueChanged -> R.string.chat_attachment_queue_changed_native
                    }
                    Toast.makeText(this@MainActivity, getString(message), Toast.LENGTH_SHORT).show()
                }
            }
            var documentOwner by rememberSaveable { mutableStateOf<String?>(null) }
            var documentRoom by rememberSaveable { mutableStateOf<String?>(null) }
            // AndroidX keys launcher registration on the contract instance. Keep it stable
            // through recompositions without capturing stale callbacks or account state.
            val documentPicker = rememberLauncherForActivityResult(remember { ActivityResultContracts.OpenDocument() }) { uri ->
                val owner = documentOwner
                val room = documentRoom
                documentOwner = null
                documentRoom = null
                if (uri != null && room != null && owner == model.state.value.ownerNamespace &&
                    model.directChat.value.selectedRoomId == room && homeRoute == HomeRoute.TABS
                ) {
                    model.chatFiles.stage(room, uri) { model.clearChatImage(room) }
                }
            }
            fun chooseChatDocument(room: String, types: Array<String>) {
                if (documentRoom == null) {
                    documentOwner = homeNamespace
                    documentRoom = room
                    try {
                        documentPicker.launch(types)
                    } catch (_: RuntimeException) {
                        documentOwner = null
                        documentRoom = null
                        model.chatFiles.report(ChatFileFeedback.Unavailable)
                    }
                }
            }
            // Don't reuse a launcher still awaiting the previous account's result.
            var choosingDestination by rememberSaveable { mutableStateOf(false) }
            val downloadPicker = rememberLauncherForActivityResult(remember { ActivityResultContracts.StartActivityForResult() }) { result ->
                choosingDestination = false
                model.chatFiles.saveSelected(result.data?.data?.takeIf { result.resultCode == RESULT_OK })
            }
            fun currentSource(reference: ChatFileReference): Boolean {
                val account = model.state.value
                return account.phase == LoginPhase.Ready && homeNamespace != null && account.ownerNamespace == homeNamespace &&
                    homeRoute == HomeRoute.TABS && reference.belongsTo(model.directChat.value.selectedRoomId, openChatRecord)
            }
            fun chooseFileDestination(reference: ChatFileReference, previewAfterSave: Boolean = false) {
                if (choosingDestination || !currentSource(reference)) return
                val request = model.chatFiles.prepareDownload(reference, previewAfterSave) ?: return
                choosingDestination = true
                try {
                    downloadPicker.launch(request)
                } catch (_: RuntimeException) {
                    choosingDestination = false
                    model.chatFiles.saveSelected(null)
                    Toast.makeText(
                        this@MainActivity, getString(R.string.chat_file_download_failed_native), Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            suspend fun exportAttachment(
                reference: ChatFileReference,
                view: Boolean = false,
                source: ChatFilePreviewState? = null,
            ) {
                val request = model.chatFiles.prepareExternalFile(reference, view) ?: return
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !currentSource(reference) ||
                    model.chatFiles.preview.value !== source
                ) {
                    model.chatFiles.clearExternalShare()
                    return
                }
                try {
                    startActivity(Intent.createChooser(request, null))
                } catch (_: android.content.ActivityNotFoundException) {
                    model.chatFiles.clearExternalShare()
                    model.chatFiles.report(ChatFileFeedback.NoViewer)
                } catch (_: SecurityException) {
                    model.chatFiles.clearExternalShare()
                    model.chatFiles.report(ChatFileFeedback.NoViewer)
                }
            }
            suspend fun openAttachment(reference: ChatFileReference, action: ChatFileAction) {
                if (!currentSource(reference)) return
                when (action) {
                    ChatFileAction.Choosing -> return // Handled before looking up the attachment.
                    ChatFileAction.PlayVoice -> model.chatFiles.toggleVoice(reference) {
                        currentSource(reference) && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                            !diagnostics && selectedChatMessages.isEmpty() && model.chatFiles.preview.value == null &&
                            model.chatVoice.state.value?.phase.let { it == null || it == ChatVoicePhase.READY }
                    }
                    ChatFileAction.Preview -> model.chatFiles.openPreview(reference)
                    ChatFileAction.DownloadAndPreview -> chooseFileDestination(reference, previewAfterSave = true)
                    ChatFileAction.External, ChatFileAction.Share -> {
                        model.chatFiles.closePreview()
                        exportAttachment(reference, view = action == ChatFileAction.External)
                    }
                }
            }
            val avatarGroupRoomId = chat.selectedRoomId?.takeIf { id ->
                homeRoute == HomeRoute.GROUP_MEMBERS || (homeRoute == HomeRoute.TABS &&
                    chat.rooms.any { it.id == id && it.group != null })
            }
            val canShowAvatarCrop = homeRoute == HomeRoute.EDIT_AVATAR || avatarGroupRoomId != null
            val avatarPicker = rememberLauncherForActivityResult(remember { ActivityResultContracts.PickVisualMedia() }) { image ->
                model.acceptAvatarPhoto(image.takeIf { canShowAvatarCrop }, avatarGroupRoomId)
            }
            fun launchAvatarPicker() {
                val started = try {
                    avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    true
                } catch (_: android.content.ActivityNotFoundException) { false }
                catch (_: SecurityException) { false }
                if (!started) {
                    model.acceptAvatarPhoto(null)
                    Toast.makeText(this@MainActivity, R.string.avatar_crop_unavailable, Toast.LENGTH_SHORT).show()
                }
            }
            LaunchedEffect(homeRoute, homeNamespace, state.phase, avatarGroupRoomId) {
                if (!canShowAvatarCrop || state.phase != LoginPhase.Ready ||
                    (avatarCrop != null && avatarCrop?.groupRoomId != avatarGroupRoomId)
                ) {
                    model.clearAvatarCrop()
                }
            }
            var momentsPickerToken by rememberSaveable { mutableStateOf<String?>(null) }
            fun acceptMomentsMedia(media: List<Uri>, failed: Boolean = false) {
                val token = momentsPickerToken ?: return
                momentsPickerToken = null
                model.acceptMomentsPhotoPicker(token, media.takeIf { homeRoute == HomeRoute.MOMENTS }.orEmpty(), failed)
            }
            val momentsPicker = rememberLauncherForActivityResult(remember { ActivityResultContracts.PickMultipleVisualMedia(18) }) {
                acceptMomentsMedia(it)
            }
            LaunchedEffect(homeRoute, homeNamespace) {
                if (homeRoute != HomeRoute.MOMENTS) model.leaveMomentsMediaDraft()
            }
            fun stagePickedImage(owner: String, room: String, uri: Uri) {
                fun isCurrent() = homeRoute == HomeRoute.TABS && owner == model.state.value.ownerNamespace &&
                    model.directChat.value.selectedRoomId == room
                if (!isCurrent()) return
                credentialScope.launch {
                    val bytes = readPickedMotionPhoto(this@MainActivity, uri, null) ?: return@launch
                    try {
                        if (!isCurrent()) return@launch
                        if (bytes.hasGifSignature()) {
                            if (model.chatFiles.stagePastedGif(room, bytes)) model.clearChatImage(room)
                        } else if (model.stageChatImage(room, bytes)) {
                            model.chatFiles.clearDraft(room)
                        }
                    } finally { bytes.fill(0) }
                }
            }
            var chatPickerToken by rememberSaveable { mutableStateOf<String?>(null) }
            val chatImagePicker = rememberLauncherForActivityResult(remember { ActivityResultContracts.PickMultipleVisualMedia() }) { items ->
                val token = chatPickerToken
                chatPickerToken = null
                if (token != null) model.acceptChatPhotoPicker(token, items.takeIf { homeRoute == HomeRoute.TABS }.orEmpty())
            }
            fun chooseChatImage(room: String, videosOnly: Boolean = false) {
                if (homeNamespace == null || homeRoute != HomeRoute.TABS || model.directChat.value.selectedRoomId != room ||
                    chatPickerToken != null) return
                val token = model.beginChatPhotoPicker(homeNamespace, room) ?: return
                chatPickerToken = token
                try {
                    val type = if (videosOnly) ActivityResultContracts.PickVisualMedia.VideoOnly
                        else ActivityResultContracts.PickVisualMedia.ImageAndVideo
                    chatImagePicker.launch(PickVisualMediaRequest.Builder().setMediaType(type).setOrderedSelection(true).build())
                } catch (_: RuntimeException) {
                    chatPickerToken = null
                    model.acceptChatPhotoPicker(token, emptyList())
                    model.chatFiles.report(ChatFileFeedback.Unavailable)
                }
            }
            val chatCameraLauncher = rememberLauncherForActivityResult(ChatCameraPicture) { taken ->
                model.finishChatCameraCapture(taken)
            }
            fun launchChatCamera() {
                if (homeRoute != HomeRoute.TABS || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                val uri = model.beginChatCameraCapture() ?: return
                try {
                    chatCameraLauncher.launch(uri)
                } catch (_: android.content.ActivityNotFoundException) {
                    model.finishChatCameraCapture(false, unavailable = true)
                } catch (_: SecurityException) {
                    model.finishChatCameraCapture(false, unavailable = true)
                } catch (_: IllegalStateException) {
                    model.finishChatCameraCapture(false, unavailable = true)
                }
            }
            val cameraDenied = stringResource(Res.string.direct_camera_permission)
            var cameraOwner by rememberSaveable { mutableStateOf<String?>(null) }
            var cameraRoom by rememberSaveable { mutableStateOf<String?>(null) }
            val cameraAccess = rememberLauncherForActivityResult(remember { ActivityResultContracts.RequestPermission() }) { granted ->
                val owner = cameraOwner
                val room = cameraRoom
                lifecycleScope.launch {
                    try {
                        lifecycle.withResumed {
                            if (homeRoute == HomeRoute.TABS && owner != null && room != null &&
                                owner == model.state.value.ownerNamespace && room == model.chatCameraState.value?.roomId &&
                                room == model.directChat.value.selectedRoomId
                            ) {
                                if (granted && model.calls.value?.state?.value == null) launchChatCamera()
                                else {
                                    model.closeChatCamera()
                                    if (!granted) Toast.makeText(this@MainActivity, cameraDenied, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    } finally {
                        cameraOwner = null
                        cameraRoom = null
                    }
                }
            }
            fun takeChatPhoto() {
                if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    launchChatCamera()
                    return
                }
                if (cameraOwner != null || homeRoute != HomeRoute.TABS || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                val room = model.chatCameraState.value?.roomId ?: return
                cameraOwner = model.state.value.ownerNamespace ?: return
                cameraRoom = room
                try {
                    cameraAccess.launch(Manifest.permission.CAMERA)
                } catch (_: RuntimeException) {
                    cameraOwner = null
                    cameraRoom = null
                    model.closeChatCamera()
                    Toast.makeText(this@MainActivity, cameraDenied, Toast.LENGTH_SHORT).show()
                }
            }
            fun closeChatCamera() {
                if (model.chatCameraState.value?.phase == ChatCameraPhase.SENDING) return
                model.closeChatCamera()
            }
            LaunchedEffect(homeRoute, chatCamera?.roomId, chatCamera?.phase, chatCamera?.issue, chat.selectedRoomId, state.phase, cameraOwner) {
                if (homeRoute == HomeRoute.CHAT_CAMERA) homeRoute = HomeRoute.TABS
                val current = model.chatCameraState.value
                if (current != null && (homeRoute != HomeRoute.TABS || state.phase != LoginPhase.Ready ||
                        chat.selectedRoomId != current.roomId || current.phase == ChatCameraPhase.READY && current.issue == null && cameraOwner == null)
                ) {
                    model.closeChatCamera()
                }
            }
            val momentsLookupRoute = moments.route
            val locateForMoments = rememberMomentsLocationLookup(lifecycle) {
                homeNamespace != null && homeRoute == HomeRoute.MOMENTS && !diagnostics &&
                    model.state.value.phase == LoginPhase.Ready && model.state.value.ownerNamespace == homeNamespace &&
                    momentsLookupRoute is MomentsRoute.Compose && model.moments.value.route === momentsLookupRoute &&
                    !model.moments.value.busy
            }
            fun finishLocationPermission() {
                lifecycleScope.launch {
                    lifecycle.withResumed {
                        model.finishChatLocationPermission(homeRoute == HomeRoute.CHAT_LOCATION && !diagnostics &&
                            foregroundLocationAccess() != LocationAccess.NONE)
                    }
                }
            }
            val chatLocationPermission = rememberLauncherForActivityResult(remember { ActivityResultContracts.RequestMultiplePermissions() }) {
                finishLocationPermission()
            }
            fun locateForChat() {
                if (homeRoute != HomeRoute.CHAT_LOCATION ||
                    !this@MainActivity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                    !model.beginChatLocationLookup()
                ) return
                try {
                    requestForegroundLocation { chatLocationPermission.launch(it) }
                } catch (_: RuntimeException) {
                    finishLocationPermission()
                }
            }
            fun closeChatLocation() {
                if (model.chatLocationState.value?.sending == true) return
                model.closeChatLocation()
                homeRoute = HomeRoute.TABS
            }
            LaunchedEffect(homeRoute, chatLocation?.roomId, chat.selectedRoomId, state.phase) {
                val current = model.chatLocationState.value
                if (homeRoute == HomeRoute.CHAT_LOCATION) {
                    if (state.phase != LoginPhase.Ready || current == null || chat.selectedRoomId != current.roomId) {
                        model.closeChatLocation()
                        homeRoute = HomeRoute.TABS
                    }
                } else if (current != null) {
                    model.closeChatLocation()
                }
            }
            var voicePermissionOwner by rememberSaveable { mutableStateOf<String?>(null) }
            var voicePermissionRoom by rememberSaveable { mutableStateOf<String?>(null) }
            val voicePermission = rememberLauncherForActivityResult(remember { ActivityResultContracts.RequestPermission() }) { granted ->
                val owner = voicePermissionOwner
                val room = voicePermissionRoom
                voicePermissionOwner = null
                voicePermissionRoom = null
                if (homeRoute == HomeRoute.TABS && owner != null && room != null &&
                    owner == model.state.value.ownerNamespace && room == model.chatVoice.state.value?.roomId &&
                    room == model.directChat.value.selectedRoomId
                ) model.chatVoice.refreshPermission(requestWasDenied = !granted)
            }
            fun requestChatMicrophone() {
                if (homeRoute != HomeRoute.TABS || voicePermissionOwner != null ||
                    !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                ) return
                val owner = model.state.value.ownerNamespace ?: return
                val room = model.chatVoice.state.value?.roomId ?: return
                if (room != model.directChat.value.selectedRoomId) return
                voicePermissionOwner = owner
                voicePermissionRoom = room
                try {
                    voicePermission.launch(Manifest.permission.RECORD_AUDIO)
                } catch (_: RuntimeException) {
                    voicePermissionOwner = null
                    voicePermissionRoom = null
                    model.chatVoice.refreshPermission(requestWasDenied = true)
                }
            }
            fun openMicrophoneSettings() {
                val room = model.chatVoice.state.value?.roomId ?: return
                if (homeRoute != HomeRoute.TABS || room != model.directChat.value.selectedRoomId) return
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                } catch (_: android.content.ActivityNotFoundException) {
                    model.chatVoice.refreshPermission(requestWasDenied = true)
                }
            }
            fun closeChatVoice() {
                if (model.chatVoice.state.value?.phase == ChatVoicePhase.SENDING) return
                model.chatVoice.close()
            }
            LaunchedEffect(homeRoute, chatVoice?.roomId, chatVoice?.phase, chat.selectedRoomId, state.phase,
                filePreview, openChatRecord, selectedChatMessages.isNotEmpty()) {
                if (homeRoute == HomeRoute.CHAT_VOICE) homeRoute = HomeRoute.TABS
                val current = model.chatVoice.state.value
                val covered = filePreview != null || openChatRecord != null || selectedChatMessages.isNotEmpty()
                if (current != null && (homeRoute != HomeRoute.TABS || state.phase != LoginPhase.Ready ||
                        chat.selectedRoomId != current.roomId || covered && current.phase != ChatVoicePhase.SENDING)
                ) model.chatVoice.close()
            }
            fun onMomentsAction(action: MomentsAction) {
                if (!model.memberFeatures.value.permits(action)) return
                if (action is MomentsAction.Open && action.route != MomentsRoute.Feed) {
                    if (homeRoute != HomeRoute.MOMENTS) momentsReturnRoute = homeRoute
                    homeRoute = HomeRoute.MOMENTS
                }
                model.momentsAction(action) { target, limit ->
                    val namespace = homeNamespace ?: return@momentsAction
                    if (homeRoute != HomeRoute.MOMENTS || momentsPickerToken != null) return@momentsAction
                    val pick = model.beginMomentsPick(namespace, target, limit) ?: return@momentsAction
                    momentsPickerToken = pick.token
                    try {
                        // One Live Photo can arrive as an explicitly selected JPEG/HEIC + MOV pair.
                        momentsPicker.launch(PickVisualMediaRequest.Builder()
                            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            .setMaxItems(pick.limit * 2).setOrderedSelection(true).build())
                    } catch (_: android.content.ActivityNotFoundException) {
                        acceptMomentsMedia(emptyList(), failed = true)
                    } catch (_: IllegalStateException) {
                        acceptMomentsMedia(emptyList(), failed = true)
                    } catch (_: SecurityException) {
                        acceptMomentsMedia(emptyList(), failed = true)
                    }
                }
                if (action == MomentsAction.ReopenPublication && model.moments.value.route is MomentsRoute.Compose) {
                    if (homeRoute != HomeRoute.MOMENTS) momentsReturnRoute = homeRoute
                    homeRoute = HomeRoute.MOMENTS
                }
                if (homeRoute == HomeRoute.MOMENTS && model.moments.value.route == MomentsRoute.Feed) {
                    homeRoute = if (action == MomentsAction.Publish) HomeRoute.TABS else momentsReturnRoute
                }
            }
            fun isGranted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            fun readRuntimePermissions() = RinloPermissionStatus(
                microphoneGranted = isGranted(Manifest.permission.RECORD_AUDIO),
                cameraGranted = isGranted(Manifest.permission.CAMERA),
                approximateLocationGranted = isGranted(Manifest.permission.ACCESS_COARSE_LOCATION),
                preciseLocationGranted = isGranted(Manifest.permission.ACCESS_FINE_LOCATION),
                overlayGranted = Settings.canDrawOverlays(this@MainActivity),
                fullScreenCallsGranted = fullScreenCallsAllowed(),
            )
            // Only the permissions destination reads this revision. On resume invalidate its
            // snapshot without making six platform calls on login or the message list.
            var permissionRevision by remember { mutableIntStateOf(0) }
            var permissionSettingsUnavailable by remember { mutableStateOf(false) }
            fun refreshRuntimePermissions() {
                permissionRevision++
                model.refreshNoticePermission()
            }
            fun openPermissionSettings(intent: Intent) {
                permissionSettingsUnavailable = false
                try {
                    startActivity(intent)
                } catch (_: android.content.ActivityNotFoundException) {
                    permissionSettingsUnavailable = true
                } catch (_: SecurityException) {
                    permissionSettingsUnavailable = true
                }
            }
            fun openAppPermissionSettings() {
                if (homeRoute != HomeRoute.PERMISSIONS || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                openPermissionSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null)))
            }
            var permissionsAlreadyAsked by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
            val pagePermission = rememberLauncherForActivityResult(remember { ActivityResultContracts.RequestPermission() }) {
                refreshRuntimePermissions()
            }
            val pageLocation = rememberLauncherForActivityResult(remember { ActivityResultContracts.RequestMultiplePermissions() }) {
                refreshRuntimePermissions()
            }
            fun requestPagePermission(permission: String) {
                if (homeRoute != HomeRoute.PERMISSIONS || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                if (isGranted(permission) || permission in permissionsAlreadyAsked && !shouldShowRequestPermissionRationale(permission)) {
                    openAppPermissionSettings()
                    return
                }
                try {
                    permissionSettingsUnavailable = false
                    if (permission == Manifest.permission.ACCESS_FINE_LOCATION) {
                        requestForegroundLocation { pageLocation.launch(it) }
                    } else pagePermission.launch(permission)
                    if (permission !in permissionsAlreadyAsked) permissionsAlreadyAsked = permissionsAlreadyAsked + permission
                } catch (_: RuntimeException) {
                    openAppPermissionSettings()
                }
            }
            var noticePermissionAsked by rememberSaveable { mutableStateOf(false) }
            val noticePermission = rememberLauncherForActivityResult(remember { ActivityResultContracts.RequestPermission() }) {
                refreshRuntimePermissions()
            }
            fun configureSystemNotices() {
                if (homeRoute != HomeRoute.NOTIFICATIONS || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                val permission = Manifest.permission.POST_NOTIFICATIONS
                if (!isGranted(permission) && (!noticePermissionAsked || shouldShowRequestPermissionRationale(permission))) {
                    try {
                        noticePermission.launch(permission)
                        noticePermissionAsked = true
                        return
                    } catch (_: RuntimeException) {
                        // The system settings screen remains available if the prompt cannot be opened.
                    }
                }
                openPermissionSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }
            val device = if (homeRoute == HomeRoute.NOTIFICATIONS) {
                rememberDeliveryDevice(applicationContext, permissionRevision, deliveryCheck)
            } else null
            fun openDeliveryBatterySettings() {
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                // An explicit background restriction is per app and separate from Doze.
                val restricted = device?.backgroundRestricted == true
                if (restricted) {
                    openPermissionSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)))
                    if (!permissionSettingsUnavailable) return
                }
                val running = !restricted && homeRoute == HomeRoute.NOTIFICATIONS && BackgroundDelivery.connected.value
                for (intent in deliveryBatteryIntents(applicationContext, running)) {
                    openPermissionSettings(intent)
                    if (!permissionSettingsUnavailable) break
                }
            }
            LaunchedEffect(homeRoute) {
                if (homeRoute == HomeRoute.PERMISSIONS || homeRoute == HomeRoute.NOTIFICATIONS) model.refreshNoticePermission()
            }
            val deviceCheck = device?.currentCheck(deliveryCheck, deliveryRoute, deliveryMode, deliveryConnected)
            val deliveryOptions = device?.options(noticePreferences, features, deviceCheck, deliveryRoute, registrationFailed)
            val switchFailure = stringResource(Res.string.delivery_mode_failed)

            fun viewChatLocation(owner: String, point: DirectLocation) {
                if (homeRoute != HomeRoute.TABS || model.state.value.ownerNamespace != owner) return
                try {
                    startActivity(chatLocationMapIntent(point))
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(this@MainActivity, R.string.chat_location_no_app, Toast.LENGTH_SHORT).show()
                } catch (_: SecurityException) {
                    Toast.makeText(this@MainActivity, R.string.chat_location_no_app, Toast.LENGTH_SHORT).show()
                }
            }
            var recoveringPassword by remember { mutableStateOf(false) }
            var choosingSavedAccount by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(state.phase) {
                if (state.phase == LoginPhase.Ready) choosingSavedAccount = false
            }
            // Form secrets are kept outside saved Activity state and ViewModel UI state.
            var password by remember { mutableStateOf("") }
            var signupPassword by remember { mutableStateOf(model.signupPasswordInput()) }
            var signupInviteCode by remember { mutableStateOf(model.signupInviteInput()) }
            var loginVerificationCode by remember { mutableStateOf("") }
            LaunchedEffect(state.secondFactor, state.trustedSecondFactor?.acceptsCode) {
                // A waiting device may become approved while the user is typing.
                // Keep that input, but discard it when the password lease expires.
                if (state.secondFactor != LoginSecondFactor.Code || state.trustedSecondFactor?.acceptsCode == false) {
                    loginVerificationCode = ""
                }
            }
            var devicePassword by remember { mutableStateOf("") }
            var deviceSaveEmail by remember { mutableStateOf("") }
            var authenticatorClearEntryGeneration by remember { mutableIntStateOf(0) }
            var agentEpoch by remember { mutableLongStateOf(0L) }
            var agentLanding by remember(homeNamespace) { mutableStateOf<AgentLanding?>(null) }
            var foreground by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
            val chatTap = pendingNotice?.takeIf { it.tab == HomeNotificationDestination.MESSAGES }
            val coldChat = remember(chatTap, homeNamespace, state.phase) {
                chatTap != null && !model.homeStartup.revealed
            }
            val chatRoute = if (chatTap != null && foreground && state.phase == LoginPhase.Ready && homeNamespace != null) {
                rememberChatNoticeRoute(
                    chatTap, homeNamespace, chat, noticePreferences,
                    chatEnabled = features.chat, coldStart = coldChat, diagnostics = diagnostics,
                    closeDiagnostics = {
                        if (notificationDestination.value === chatTap && model.state.value.ownerNamespace == homeNamespace) {
                            diagnostics = false
                        }
                    },
                    discard = { consumeNotice(chatTap) },
                )
            } else null
            val readyNotice = if (chatTap != null) chatTap.takeIf { chatRoute != null }
                else pendingNotice.takeIf { resolvedNotice && reviewAllowed }
            LaunchedEffect(state.phase, homeNamespace) {
                administration.setOwner(homeNamespace?.takeIf { state.phase == LoginPhase.Ready }?.let(model::trustedApprovalOwner))
            }
            fun updatePageVisible() = homeRoute.isUpdatePage && !diagnostics &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && model.calls.value?.state?.value == null
            val installAccess = rememberLauncherForActivityResult(remember { ActivityResultContracts.StartActivityForResult() }) {
                lifecycleScope.launch {
                    lifecycle.withResumed {
                        if (homeNamespace != null) model.updates.permissionReturned(homeNamespace)
                    }
                }
            }
            val viewingUpdates = homeRoute.isUpdatePage && !diagnostics
            LaunchedEffect(homeNamespace, homeRoute, foreground, state.phase) {
                if (foreground && state.phase == LoginPhase.Ready && homeNamespace != null &&
                    (homeRoute == HomeRoute.CHAT_STORAGE_CLOUD || homeRoute == HomeRoute.CHAT_MIGRATION)
                ) model.inspectHistoryRecovery(homeNamespace)
            }
            LaunchedEffect(state.phase, homeNamespace, foreground, viewingUpdates) {
                val active = homeNamespace?.takeIf { state.phase == LoginPhase.Ready }?.let(model::trustedApprovalOwner)
                model.updates.follow(active?.updateSession, foreground, viewingUpdates)
            }
            // Keep an explicit installation request across navigation, calls and the Settings round trip.
            val blockInstaller = diagnostics || accountDeletion.open || chatCamera != null || chatVoice != null ||
                trustedRequest != null || trustedCode != null
            LaunchedEffect(state.phase, homeNamespace, calls, blockInstaller) {
                if (blockInstaller || state.phase != LoginPhase.Ready || homeNamespace == null) return@LaunchedEffect
                val active = model.trustedApprovalOwner(homeNamespace) ?: return@LaunchedEffect
                model.updates.serveInstaller(active.updateSession, this@MainActivity, calls?.state,
                    visible = { !diagnostics && model.calls.value?.state?.value == null }) { installAccess.launch(it) }
            }
            LaunchedEffect(homeRoute, foreground) {
                if (homeRoute != HomeRoute.PROFILE_DETAILS) model.dismissAccountDeletion()
                if (homeRoute != HomeRoute.ADMIN_SECTION) administration.leaveSection()
            }
            // A fast pause/resume can be conflated into one foreground frame. Observe the
            // lifecycle directly so returning to cached records always requires a new check.
            // Overview already reauthenticates both of its live endpoints on every resume.
            if (homeRoute == HomeRoute.ADMIN || homeRoute == HomeRoute.ADMIN_SECTION) {
                DisposableEffect(lifecycle, homeNamespace, homeRoute) {
                    val menu = homeRoute == HomeRoute.ADMIN
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME &&
                            (menu || administration.state.value.section != AdminSection.OVERVIEW)
                        ) administration.checkAccess()
                    }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }
            }
            val watchOverview = !diagnostics && state.phase == LoginPhase.Ready && homeNamespace != null &&
                homeRoute == HomeRoute.ADMIN_SECTION && adminState.section == AdminSection.OVERVIEW &&
                adminState.administratorId == state.userId
            if (watchOverview) DisposableEffect(lifecycle, homeNamespace, state.userId) {
                // Invalidate synchronously on pause, even if Compose never renders a background frame.
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> administration.resumeOverview()
                        Lifecycle.Event.ON_PAUSE -> administration.pauseOverview()
                        else -> Unit
                    }
                }
                lifecycle.addObserver(observer)
                onDispose {
                    lifecycle.removeObserver(observer)
                    administration.pauseOverview()
                }
            }
            LaunchedEffect(homeNamespace, foreground) {
                if (foreground && homeNamespace != null && state.phase == LoginPhase.Ready &&
                    homeRoute !in setOf(HomeRoute.ADMIN, HomeRoute.ADMIN_SECTION)
                ) administration.revisitAccount(model.trustedApprovalOwner(homeNamespace))
            }
            if (homeNamespace != null && signedInId != null && adminState.administratorId == signedInId) {
                AdminAppealReminder(
                    namespace = homeNamespace,
                    state = adminState,
                    foreground = foreground && !diagnostics && homeRoute != HomeRoute.ADMIN_SECTION,
                    canNotify = trustedRequest == null && trustedCode == null && activeAnnouncement == null &&
                        pendingNotice == null && io.github.kangqiovo.rinlo.ui.RinloNoticeKind.CONTACT in noticePreferences.enabled,
                    onShown = { count, revision ->
                        model.trustedApprovalOwner(homeNamespace)?.identity?.takeIf { it.userId == signedInId }?.let {
                            AdminAppealNotices.seen(this@MainActivity, homeNamespace, it, count, revision)
                        }
                    },
                    refresh = { model.trustedApprovalOwner(homeNamespace)?.let { administration.refreshAppealCount(it) } },
                )
            }
            LaunchedEffect(adminState.administratorId, adminState.checking, homeRoute) {
                if (!adminState.checking && adminState.administratorId != state.userId &&
                    homeRoute in setOf(HomeRoute.ADMIN, HomeRoute.ADMIN_SECTION)
                ) homeRoute = HomeRoute.TABS
            }
            val observingDevices = homeRoute == HomeRoute.DEVICES || homeRoute == HomeRoute.TRUSTED_APPROVAL
            LaunchedEffect(homeRoute) {
                if (!observingDevices) trustedApproval.closeCredential()
            }
            var deviceRecoveryInput by remember { mutableStateOf("") }
            var generatedRecoveryKey by remember { mutableStateOf<CharArray?>(null) }
            var readingSavedPassword by remember { mutableStateOf(false) }
            var savedPasswordIssue by remember { mutableStateOf<SavedPasswordIssue?>(null) }
            var savingSystemPassword by remember { mutableStateOf(false) }
            var passwordFeedback by remember(homeNamespace) { mutableStateOf<SystemPasswordFeedback?>(null) }
            var managingRecovery by remember { mutableStateOf(false) }
            var managedRecoveryFeedback by remember { mutableStateOf<SystemPasswordFeedback?>(null) }
            var showHistoryPhrase by remember(homeNamespace, historyVerifier) { mutableStateOf(false) }
            var passwordSaved by remember(homeNamespace, signedInId) { mutableStateOf(false) }
            fun clearDeviceSecrets() {
                devicePassword = ""
                deviceSaveEmail = ""
                deviceRecoveryInput = ""
                generatedRecoveryKey?.fill('\u0000')
                generatedRecoveryKey = null
                pendingNativeSave?.fill('\u0000')
                pendingNativeSave = null
            }
            fun clearFormSecrets() {
                password = ""
                signupPassword = ""
                signupInviteCode = ""
                loginVerificationCode = ""
                clearDeviceSecrets()
            }
            fun chooseSavedPassword() {
                if (readingSavedPassword) return
                val form = model.state.value
                savedPasswordIssue = null
                readingSavedPassword = true
                credentialScope.launch {
                    try {
                        val account = form.userId.trim().takeIf { it.matches(Regex("[0-9]{8}")) }
                        when (val credential = passwordManager.choose(account).forLoginForm(form, model.state.value)) {
                            is StoredPasswordLookup.Found -> {
                                clearFormSecrets()
                                if (!model.loginWithSavedPassword(credential.account, credential.password)) {
                                    savedPasswordIssue = SavedPasswordIssue.Unavailable
                                }
                            }
                            StoredPasswordLookup.Empty -> savedPasswordIssue = SavedPasswordIssue.Empty
                            StoredPasswordLookup.Unavailable, StoredPasswordLookup.Timeout ->
                                savedPasswordIssue = SavedPasswordIssue.Unavailable
                            StoredPasswordLookup.Cancelled -> Unit
                        }
                    } finally {
                        readingSavedPassword = false
                    }
                }
            }
            fun validRecoveryOwner(userId: String, namespace: String?): Boolean =
                namespace != null && model.state.value.let {
                    it.phase == LoginPhase.Ready && it.userId == userId && it.ownerNamespace == namespace
                } && homeRoute == HomeRoute.DEVICES
            fun saveSystemPassword(secret: CharArray) {
                val userId = state.userId
                val namespace = homeNamespace
                if (savingSystemPassword || !passwordManager.available || namespace == null ||
                    !validRecoveryOwner(userId, namespace)
                ) {
                    secret.fill('\u0000')
                    return
                }
                savingSystemPassword = true
                passwordFeedback = null
                pendingNativeSave = secret
                val email = deviceSaveEmail
                deviceSaveEmail = ""
                credentialScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        val feedback = saveLoginCredential(
                            userId, email, secret,
                            current = {
                                pendingNativeSave === secret && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                                    validRecoveryOwner(userId, namespace)
                            },
                            authorize = model::authorizePasswordSave,
                            matchesOwnEmail = { model.matchesPasswordEmail(namespace, it) },
                            save = { id, value -> passwordManager.save(id, value) },
                        )
                        if (validRecoveryOwner(userId, namespace)) {
                            passwordFeedback = feedback
                            if (feedback == SystemPasswordFeedback.Saved) {
                                passwordReceipt.markSaved(userId)
                                passwordSaved = true
                            }
                        }
                    } finally {
                        secret.fill('\u0000')
                        if (pendingNativeSave === secret) pendingNativeSave = null
                        savingSystemPassword = false
                    }
                }
            }
            fun initializeManagedTrust(secret: CharArray) {
                val current = model.state.value
                if (managingRecovery || !passwordManager.available || !validRecoveryOwner(current.userId, current.ownerNamespace)) {
                    secret.fill('\u0000')
                    return
                }
                managingRecovery = true
                managedRecoveryFeedback = null
                credentialScope.launch {
                    var recovery: CharArray? = null
                    try {
                        when (val authorization = model.authorizePasswordSave(secret.copyOf())) {
                            is PasswordSaveAuthorization.Failed -> managedRecoveryFeedback = when (authorization.issue) {
                                DeviceSecurityIssue.Rejected -> SystemPasswordFeedback.Rejected
                                DeviceSecurityIssue.RateLimited -> SystemPasswordFeedback.RateLimited
                                DeviceSecurityIssue.Timeout -> SystemPasswordFeedback.Timeout
                                DeviceSecurityIssue.Unavailable, DeviceSecurityIssue.InvalidRecoveryKey -> SystemPasswordFeedback.Unavailable
                            }
                            is PasswordSaveAuthorization.Confirmed -> {
                                if (!validRecoveryOwner(authorization.userId, current.ownerNamespace)) return@launch
                                val key = model.newDeviceRecoveryKey()?.also { recovery = it }
                                if (key == null) {
                                    managedRecoveryFeedback = SystemPasswordFeedback.Unavailable
                                    return@launch
                                }
                                when (passwordManager.saveRecovery(authorization.userId, key.copyOf())) {
                                    StoredPasswordSave.Saved -> if (validRecoveryOwner(authorization.userId, current.ownerNamespace)) {
                                        model.initializeDeviceTrust(key.copyOf(), secret.copyOf())
                                    }
                                    StoredPasswordSave.Cancelled -> managedRecoveryFeedback = SystemPasswordFeedback.Cancelled
                                    StoredPasswordSave.Timeout -> managedRecoveryFeedback = SystemPasswordFeedback.Timeout
                                    StoredPasswordSave.Unavailable -> managedRecoveryFeedback = SystemPasswordFeedback.Unavailable
                                }
                            }
                        }
                    } finally {
                        recovery?.fill('\u0000')
                        secret.fill('\u0000')
                        managingRecovery = false
                    }
                }
            }

            fun restoreManagedTrust() {
                val current = model.state.value
                if (managingRecovery || !passwordManager.available || !validRecoveryOwner(current.userId, current.ownerNamespace)) return
                managingRecovery = true
                managedRecoveryFeedback = null
                credentialScope.launch {
                    try {
                        val result = passwordManager.chooseRecovery(current.userId)
                        if (!validRecoveryOwner(current.userId, current.ownerNamespace)) {
                            (result as? StoredPasswordLookup.Found)?.password?.fill('\u0000')
                            return@launch
                        }
                        when (val credential = result) {
                            is StoredPasswordLookup.Found -> model.verifyDeviceTrust(credential.password)
                            StoredPasswordLookup.Empty -> managedRecoveryFeedback = SystemPasswordFeedback.NoRecoveryKey
                            StoredPasswordLookup.Timeout -> managedRecoveryFeedback = SystemPasswordFeedback.Timeout
                            StoredPasswordLookup.Unavailable -> managedRecoveryFeedback = SystemPasswordFeedback.Unavailable
                            StoredPasswordLookup.Cancelled -> managedRecoveryFeedback = SystemPasswordFeedback.Cancelled
                        }
                    } finally {
                        managingRecovery = false
                    }
                }
            }
            // Avoid retaining the first account's one-shot agent destination on pause.
            LaunchedEffect(homeNamespace, foreground) {
                if (!foreground) agentLanding = null
            }
            DisposableEffect(lifecycle) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        foreground = true
                        model.watchAnnouncements(true)
                        model.checkLoginChallengeExpiry()
                        refreshRuntimePermissions()
                        model.chatVoice.setForeground(true)
                        model.setSocialForeground(true)
                        signupPassword = model.signupPasswordInput()
                        signupInviteCode = model.signupInviteInput()
                    }
                    if (event == Lifecycle.Event.ON_PAUSE) {
                        foreground = false
                        administration.pauseConfirmations()
                        model.watchAnnouncements(false)
                        agentEpoch++
                        agentLanding = null
                        model.chatFiles.stopVoice()
                        model.chatVoice.setForeground(false)
                        model.cancelChatLocationLookup()
                        model.setSocialForeground(false)
                    }
                    if (event == Lifecycle.Event.ON_STOP) {
                        if (!isChangingConfigurations) model.updates.leftApp()
                        // Clear visible inputs, including the OTP. The current login challenge
                        // owns its own bounded lifetime across authenticator app switches.
                        clearFormSecrets()
                        trustedApproval.closeCode()
                        authenticatorClearEntryGeneration++
                    }
                }
                lifecycle.addObserver(observer)
                model.chatVoice.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                onDispose {
                    clearFormSecrets()
                    trustedApproval.follow(namespace = null, foreground = false)
                    model.chatFiles.stopVoice()
                    lifecycle.removeObserver(observer)
                }
            }
            LaunchedEffect(state.reauthenticating) {
                if (state.reauthenticating) {
                    clearFormSecrets()
                    diagnostics = false
                    homeRoute = HomeRoute.TABS
                }
            }
            LaunchedEffect(state.phase, state.entry) {
                if (state.entry != LoginEntry.Registration ||
                    (state.phase != LoginPhase.SignIn && state.phase != LoginPhase.Registering)
                ) {
                    signupPassword = ""
                    signupInviteCode = ""
                }
            }
            LaunchedEffect(homeNamespace, state.phase, homeRoute, moments.route, chat.selectedRoomId, filePreview) {
                if (homeRoute == HomeRoute.MOMENTS && moments.route == MomentsRoute.Feed) {
                    homeRoute = momentsReturnRoute
                }
                if (state.phase == LoginPhase.Ready && homeNamespace != null) model.setNoticeFocus(
                    namespace = homeNamespace,
                    roomId = chat.selectedRoomId.takeIf { homeRoute == HomeRoute.TABS && filePreview == null },
                    activity = homeRoute == HomeRoute.MOMENTS && moments.route == MomentsRoute.Activity,
                )
            }
            val filePreviewRedacted = filePreview?.reference?.let { reference ->
                val original = reference.eventId.removePrefix("history:")
                reference.roomId == chat.selectedRoomId && (original == chat.lastRedactedEventId ||
                    chat.timeline.messages.any {
                        it.eventId == original && it.status == io.github.kangqiovo.rinlo.chat.DirectMessageStatus.REDACTED
                    })
            } == true
            LaunchedEffect(filePreviewRedacted, filePreview?.reference) {
                if (filePreviewRedacted) model.chatFiles.closePreview()
            }
            DisposableEffect(model) {
                AnnouncementWindows.owner.value = model
                onDispose {
                    if (AnnouncementWindows.owner.compareAndSet(model, null)) model.watchAnnouncements(false)
                }
            }
            val showingSecondFactor = state.phase == LoginPhase.SignIn && state.secondFactor != null
            val canReturnToLogin = state.phase == LoginPhase.SignIn && !state.reauthenticating &&
                state.entry != LoginEntry.Default
            val selectedRoomId = chat.selectedRoomId
            val joinedChatVisible = selectedRoomId != null && state.phase == LoginPhase.Ready &&
                homeRoute == HomeRoute.TABS && filePreview == null && !diagnostics && chat.rooms.any {
                    it.id == selectedRoomId && it.membership == DirectMembership.JOINED
                }
            val voiceAllowed = joinedChatVisible && foreground && selectedChatMessages.isEmpty() &&
                (chatVoice == null || chatVoice?.phase == ChatVoicePhase.READY)
            LaunchedEffect(voiceAllowed) { if (!voiceAllowed) model.chatFiles.stopVoice() }
            val selectingChatMessages = joinedChatVisible && selectedChatMessages.isNotEmpty()
            val composerToolsVisible = composerToolsOpen && joinedChatVisible && !selectingChatMessages
            val showingPasswordRecovery = recoveringPassword && state.phase == LoginPhase.SignIn && !showingSecondFactor
            val showingSavedAccountPicker = choosingSavedAccount && state.phase == LoginPhase.SignIn &&
                !state.addingAccount && !showingPasswordRecovery && !showingSecondFactor
            val canCancelAccountAddition = state.phase == LoginPhase.SignIn && state.addingAccount
            val hasHomeBack = state.phase == LoginPhase.Ready &&
                (chat.selectedRoomId != null || homeRoute != HomeRoute.TABS || filePreview != null)
            val backPreview = Modifier.rememberPredictivePageBack(
                enabled = diagnostics || showingPasswordRecovery || showingSecondFactor || canReturnToLogin ||
                    hasHomeBack || showingSavedAccountPicker || canCancelAccountAddition,
                destination = BackDestination(
                    homeNamespace, state.phase, state.entry, homeRoute, chat.selectedRoomId,
                    filePreview?.reference?.eventId, moments.route, diagnostics, showingSecondFactor, showingPasswordRecovery,
                    showingSavedAccountPicker, canCancelAccountAddition, composerToolsVisible,
                    selectingChatMessages, chatCamera != null, chatVoice != null,
                    adminState.section.takeIf { homeRoute == HomeRoute.ADMIN_SECTION },
                    shareRequestId.takeIf { homeRoute == HomeRoute.SHARE_TARGETS },
                    if (homeRoute == HomeRoute.MOMENTS) moments.navigationDepth else 0,
                ),
                motion = appearance.pageMotion,
                // Local tools close in place. A busy transfer may also consume back without leaving.
                previewsPage = when {
                    diagnostics -> true
                    filePreview != null -> false // Its own dialog window handles predictive back.
                    homeRoute == HomeRoute.SHARE_TARGETS -> chatShareTargets?.sending != true
                    homeRoute == HomeRoute.CHAT_LOCATION -> chatLocation?.sending != true
                    homeRoute == HomeRoute.TABS -> !composerToolsVisible && !selectingChatMessages &&
                        chatVoice == null && chatCamera == null
                    else -> true
                },
            ) {
                when {
                    diagnostics -> {
                        clearFormSecrets()
                        diagnostics = false
                    }
                    showingSecondFactor -> {
                        clearFormSecrets()
                        model.cancelSecondFactor()
                    }
                    showingPasswordRecovery -> recoveringPassword = false
                    showingSavedAccountPicker -> choosingSavedAccount = false
                    canCancelAccountAddition -> {
                        clearFormSecrets()
                        model.cancelAccountAddition()
                    }
                    canReturnToLogin -> {
                        clearFormSecrets()
                        model.showRegistration(false)
                    }
                    filePreview != null -> closeFilePreview()
                    homeRoute == HomeRoute.APP_UPDATES && fromUpdatePrompt -> returnFromUpdates()
                    homeRoute == HomeRoute.SHARE_TARGETS -> cancelShare()
                    homeRoute == HomeRoute.GROUP_MEMBERS || homeRoute == HomeRoute.CONTACT_REQUESTS ||
                        homeRoute == HomeRoute.CONTACT_UPDATES ||
                        homeRoute == HomeRoute.CREATE_GROUP -> homeRoute = HomeRoute.TABS
                    homeRoute.isChatStorage || homeRoute == HomeRoute.NOTIFICATIONS ||
                        homeRoute == HomeRoute.PERMISSIONS -> homeRoute = homeRoute.parent()
                    homeRoute == HomeRoute.TABS && chatVoice != null -> closeChatVoice()
                    homeRoute == HomeRoute.TABS && chatCamera != null -> closeChatCamera()
                    homeRoute == HomeRoute.CHAT_LOCATION -> closeChatLocation()
                    homeRoute == HomeRoute.MOMENTS -> onMomentsAction(MomentsAction.Back)
                    selectingChatMessages -> selectedChatMessages = emptyMap()
                    composerToolsVisible -> composerToolsOpen = false
                    chat.selectedRoomId != null -> model.closeRoom()
                    else -> {
                        clearDeviceSecrets()
                        homeRoute = homeRoute.parent()
                    }
                }
            }
            val systemDark = isSystemInDarkTheme()
            val dark = when (appearance.theme) {
                RinloThemeMode.SYSTEM -> systemDark
                RinloThemeMode.DARK -> true
                RinloThemeMode.LIGHT -> false
            }
            LaunchedEffect(window, dark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val page = when {
                diagnostics -> ActivityPage.DIAGNOSTICS
                state.registeredAccount != null -> ActivityPage.STATUS
                state.phase == LoginPhase.Ready -> ActivityPage.HOME
                showingSecondFactor -> ActivityPage.SECOND_FACTOR
                showingPasswordRecovery -> ActivityPage.RECOVERY
                showingSavedAccountPicker -> ActivityPage.SAVED_ACCOUNTS
                state.phase == LoginPhase.Registering -> ActivityPage.REGISTRATION
                state.phase == LoginPhase.SignIn -> when (state.entry) {
                    LoginEntry.Default -> ActivityPage.LOGIN
                    LoginEntry.Registration -> ActivityPage.REGISTRATION
                }
                else -> ActivityPage.STATUS
            }
            val pendingPost by postInbox.pending.collectAsStateWithLifecycle()
            pendingPost?.let { request ->
                val inCall = calls?.state?.collectAsStateWithLifecycle()?.value != null
                val verifyingHistory = historyVerifier?.state?.collectAsStateWithLifecycle()?.value != null
                val canNavigate = page == ActivityPage.HOME && foreground && !inCall && !verifyingHistory &&
                    !accountDeletion.open && chatCamera == null && chatVoice == null && trustedRequest == null &&
                    trustedCode == null && trustedCredential == null && !trustedSettings.busy && !managingRecovery &&
                    activeAnnouncement == null && featureNotice == null && pendingNotice == null &&
                    incomingFiles == null && chatShareTargets == null &&
                    filePreview == null && openChatRecord == null && visiblePhotoCrop == null && avatarCrop == null &&
                    !selectingChatMessages && !moments.busy && moments.profileDraft == null &&
                    !adminState.mutating && adminState.waiting == null &&
                    homeRoute !in setOf(HomeRoute.ADMIN, HomeRoute.ADMIN_SECTION, HomeRoute.ACCOUNT_SWITCHER,
                        HomeRoute.DEVICES, HomeRoute.AUTHENTICATOR, HomeRoute.TRUSTED_APPROVAL, HomeRoute.SHARE_TARGETS,
                        HomeRoute.CHAT_LOCATION, HomeRoute.CHAT_CAMERA, HomeRoute.CHAT_VOICE) &&
                    (homeRoute != HomeRoute.MOMENTS || moments.route !is MomentsRoute.Compose &&
                        moments.route !is MomentsRoute.Audience && moments.route !is MomentsRoute.Share &&
                        moments.route !is MomentsRoute.Photo)
                LaunchedEffect(request, state.phase, homeNamespace, state.addingAccount, moments.ownUserId, canNavigate) {
                    val login = model.state.value
                    val owner = login.ownerNamespace?.let(model::trustedApprovalOwner)?.identity
                    val ready = canNavigate && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                        login.ownerNamespace == homeNamespace && login.userId == moments.ownUserId &&
                        model.calls.value?.state?.value == null && trustedApproval.request.value == null &&
                        trustedApproval.credential.value == null && trustedApproval.code.value == null
                    postInbox.take(request, login, owner, ready)?.let(::onMomentsAction)
                }
            }
            val savedPages = rememberSaveableStateHolder()
            var previousHomeNamespace by rememberSaveable { mutableStateOf<String?>(null) }
            LaunchedEffect(homeNamespace) {
                clearDeviceSecrets()
                previousHomeNamespace?.takeUnless { it == homeNamespace }?.let(savedPages::removeState)
                previousHomeNamespace = homeNamespace
            }
            val buildNotice = if (BuildConfig.BUILD_TYPE == "debug" && state.phase.loadingStatus() == null)
                firstDebugEntry() else null
            // A cancelled departure can land on the account picker, the login form or
            // Home. Mount the message on the window's Miuix host across page transitions.
            val draftIssue = when (state.issue) {
                LoginHostIssue.DraftSaveFailed -> Res.string.mp_storage_error
                LoginHostIssue.Publishing -> Res.string.mp_publishing
                else -> null
            }
            val notice = buildNotice ?: if (foreground && draftIssue != null) RinloBuildNotice(
                title = stringResource(Res.string.operation_issue_title),
                message = stringResource(draftIssue), action = stringResource(Res.string.dismiss),
                enabled = true, onConfirm = model::dismissDraftIssue,
            ) else null
            NetworkAwareTheme(appearance, showStatus = page != ActivityPage.HOME || homeRoute.usesNetwork(),
                buildNotice = notice) { health ->
                val online = health != NetworkHealth.OFFLINE
                LaunchedEffect(calls, selectedRoomId, foreground, joinedChatVisible, groupRoster, online) {
                    val manager = calls?.groups ?: return@LaunchedEffect
                    val roster = groupRoster?.takeIf { it.roomId == selectedRoomId } ?: return@LaunchedEffect
                    if (online && foreground && joinedChatVisible) manager.watchVisible(roster)
                }
                SideEffect { model.setChatMediaOffline(!online) }
                val visibleHistory = joinedChatVisible && foreground
                LaunchedEffect(homeNamespace, selectedRoomId, visibleHistory, health) {
                    if (homeNamespace != null && selectedRoomId != null &&
                        (!visibleHistory || health != NetworkHealth.WEAK)
                    ) model.setChatTimelineConnection(homeNamespace, selectedRoomId, online.takeIf { visibleHistory })
                }
                LaunchedEffect(state.phase, homeNamespace, foreground, observingDevices, online) {
                    trustedApproval.follow(
                        homeNamespace.takeIf { state.phase == LoginPhase.Ready }, foreground, observingDevices, online,
                    )
                }
                // Replace the page tree instead of drawing on top of it. AnimatedContent would
                // otherwise keep the previous account's form and accessibility nodes alive.
                val loading = if (page == ActivityPage.STATUS) state.phase.loadingStatus() else null
                if (loading != null) {
                    val submitting = state.phase == LoginPhase.SigningIn
                    val status = if (submitting && state.secondFactor != null) Res.string.auth_verifying else loading
                    SessionLoadingOverlay(stringResource(status), showProgressLabel = submitting ||
                        state.phase == LoginPhase.SwitchingAccount)
                    if (foreground && openingAnnouncement) {
                        TopAnnouncementWindow(null, true, true, onClose = model::cancelOpeningAnnouncement)
                    }
                    return@NetworkAwareTheme
                }
                val accountLabel = stringResource(Res.string.host_account_clipboard)
                PageTransition(
                    targetState = page,
                    modifier = Modifier.fillMaxSize().pageBackSurface(window, backPreview),
                    direction = { from, to ->
                        if (from == ActivityPage.STATUS || to == ActivityPage.STATUS) 0 else to.depth.compareTo(from.depth)
                    },
                ) { visiblePage ->
                    val diagnosticTitle = stringResource(Res.string.host_diagnostics)
                    when (visiblePage) {
                        ActivityPage.DIAGNOSTICS -> RinloFrame(title = diagnosticTitle, onBack = { diagnostics = false }) { topPadding ->
                            val preflight = remember { ViewModelProvider(this@MainActivity)[PreflightViewModel::class.java] }
                            val report by preflight.state.collectAsStateWithLifecycle()
                            val namespace = homeNamespace?.takeIf { state.phase == LoginPhase.Ready }
                            key(namespace) {
                                var refresh by remember { mutableIntStateOf(0) }
                                val live = rememberDeviceDiagnostics(
                                    model, namespace, diagnostics && foreground && page == ActivityPage.DIAGNOSTICS, refresh,
                                )
                                PreflightContent(report, { refresh++; preflight.check(manual = true) }, topPadding, live)
                            }
                        }
                        ActivityPage.HOME -> if (state.phase == LoginPhase.Ready && homeNamespace != null) {
                            val homeCall = calls?.state?.collectAsStateWithLifecycle()?.value
                            HomeStartupFrame(
                                startup = model.homeStartup,
                                directory = chat.directory,
                                online = online,
                                bypass = pendingNotice != null || pendingPost != null || incomingFiles != null ||
                                    homeRoute != HomeRoute.TABS || chat.selectedRoomId != null ||
                                    homeCall != null,
                                status = stringResource(Res.string.host_starting_sync),
                                prepareFeed = { model.prepareHomeFeed(homeNamespace) },
                            ) {
                            savedPages.SaveableStateProvider(homeNamespace) {
                                val conversationStyles = remember(homeNamespace, state.userId) {
                                    ConversationPreferences(applicationContext, state.userId, homeNamespace) { target ->
                                        lifecycleScope.launch {
                                            dismissChatPreview(applicationContext, homeNamespace, target)
                                        }
                                    }
                                }
                                LaunchedEffect(conversationStyles) { conversationStyles.loadGroupAliases() }
                                if (selectedRoomId != null && joinedChatVisible && foreground &&
                                    health == NetworkHealth.HEALTHY && chatFileProgress == null && openChatRecord == null &&
                                    conversationStyles[selectedRoomId].autoCacheFiles &&
                                    calls?.state?.collectAsStateWithLifecycle()?.value == null
                                ) {
                                    LaunchedEffect(conversationStyles, selectedRoomId) {
                                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                                            val owner = model.trustedApprovalOwner(homeNamespace) ?: return@repeatOnLifecycle
                                            model.chatFiles.autoCacheFiles(owner.session, selectedRoomId) {
                                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                                    model.trustedApprovalOwner(homeNamespace) === owner &&
                                                    homeRoute == HomeRoute.TABS && !diagnostics && openChatRecord == null &&
                                                    conversationStyles[selectedRoomId].autoCacheFiles
                                            }
                                        }
                                    }
                                }
                                val presenceStatuses by key(homeNamespace) {
                                    model.presenceStatuses.collectAsStateWithLifecycle()
                                }
                                val contactUpdates by key(homeNamespace) {
                                    remember(homeNamespace) { model.contactUpdates(homeNamespace) }
                                        .collectAsStateWithLifecycle(initialValue = emptyList())
                                }
                                val groupDirectory = model.groupDirectory(homeNamespace)
                                val languageState = rememberApplicationLanguage(localeManager, lifecycle)
                                val avatars = remember(homeNamespace) {
                                    AvatarImageSource(
                                        cached = { user, mxc -> model.cachedAvatarImage(homeNamespace, user, mxc) },
                                        load = { user, mxc -> model.avatarImage(homeNamespace, user, mxc) },
                                        loadPreview = { user, mxc -> model.avatarImage(homeNamespace, user, mxc, preview = true) },
                                        destinations = { chat.rooms },
                                        loadOriginal = { user, mxc ->
                                            model.originalAvatar(homeNamespace, user, mxc) { intent ->
                                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                                    model.state.value.ownerNamespace == homeNamespace &&
                                                    runCatching { startActivity(Intent.createChooser(intent, null)) }.isSuccess
                                            }
                                        },
                                    )
                                }
                                val changeHomeRoute: (HomeRoute) -> Unit = changeRoute@ {
                                    if (model.chatVoice.state.value != null && it != HomeRoute.TABS) {
                                        if (model.chatVoice.state.value?.phase == ChatVoicePhase.SENDING) return@changeRoute
                                        model.chatVoice.close()
                                    }
                                    if (model.chatCameraState.value != null && it != HomeRoute.TABS) {
                                        model.closeChatCamera()
                                    }
                                    if (homeRoute == HomeRoute.CHAT_LOCATION && it != HomeRoute.CHAT_LOCATION) {
                                        model.closeChatLocation()
                                    }
                                    if (it != HomeRoute.TABS) {
                                        composerToolsOpen = false
                                        selectedChatMessages = emptyMap()
                                    }
                                    model.dismissChatError()
                                    if (it != HomeRoute.DEVICES) clearDeviceSecrets()
                                    if (homeRoute == HomeRoute.SHARE_TARGETS && it != HomeRoute.SHARE_TARGETS) {
                                        if (!model.chatFiles.dismissShare(shareRequestId)) return@changeRoute
                                    }
                                    if (homeRoute == HomeRoute.APP_UPDATES && it == HomeRoute.ABOUT && fromUpdatePrompt) {
                                        returnFromUpdates()
                                    } else {
                                        if (!it.isUpdatePage) fromUpdatePrompt = false
                                        homeRoute = it
                                    }
                                }
                                val openDownloadFor by updateNoticeOwner.collectAsStateWithLifecycle()
                                openDownloadFor?.let { owner ->
                                    val inCall = calls?.state?.collectAsStateWithLifecycle()?.value != null
                                    val verifying = historyVerifier?.state?.collectAsStateWithLifecycle()?.value != null
                                    val ready = page == ActivityPage.HOME && foreground && !inCall && !verifying &&
                                        !blockInstaller && chatShareTargets == null && incomingFiles == null &&
                                        filePreview == null && visiblePhotoCrop == null && avatarCrop == null
                                    LaunchedEffect(owner, homeNamespace, ready) {
                                        if (owner != homeNamespace) {
                                            updateNoticeOwner.compareAndSet(owner, null)
                                        } else if (ready && updateNoticeOwner.compareAndSet(owner, null)) {
                                            if (!homeRoute.isUpdatePage) fromUpdatePrompt = true
                                            changeHomeRoute(HomeRoute.APP_UPDATES)
                                        }
                                    }
                                }
                                val inAi = page == ActivityPage.HOME && foreground && homeRoute == HomeRoute.AI_SETTINGS &&
                                    !accountDeletion.open
                                val harness = model.harness
                                val storage = if (inAi) {
                                    val flow = remember { RinloHarnessWork.observe(applicationContext) }
                                    flow.collectAsStateWithLifecycle(HarnessStorage()).value
                                } else HarnessStorage()
                                fun canOperate() = foreground && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                    !diagnostics && homeRoute == HomeRoute.AI_SETTINGS &&
                                    !model.accountDeletion.value.open && model.chatVoice.state.value == null &&
                                    model.chatCameraState.value == null && model.state.value.ownerNamespace == homeNamespace
                                fun startRoomCall(controller: RinloCallController, room: DirectRoom, video: Boolean): Boolean {
                                    if (!foreground || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                                        !model.memberFeatures.value.canCall || model.calls.value !== controller || controller.state.value != null ||
                                        model.state.value.ownerNamespace != homeNamespace ||
                                        model.directChat.value.selectedRoomId != room.id ||
                                        model.directChat.value.rooms.none { it.id == room.id && it.peerId == room.peerId &&
                                            it.group == null && !it.isSelf && it.membership == DirectMembership.JOINED }
                                    ) return false
                                    controller.start(room.id, room.peerId, room.label, video)
                                    return controller.state.value?.let {
                                        it.peerId == room.peerId && it.video == video && it.stage == CallStage.PERMISSION
                                    } == true
                                }
                                fun performContactAction(action: RinloAction, room: DirectRoom): Boolean {
                                    if (!canOperate() || model.calls.value?.state?.value != null) return false
                                    if (action == RinloAction.OPEN_CONTACT_PROFILE) {
                                        val profile = MomentsRoute.Profile(room.peerId)
                                        onMomentsAction(MomentsAction.Open(profile))
                                        return model.moments.value.route == profile
                                    }
                                    val calling = action == RinloAction.VOICE_CALL || action == RinloAction.VIDEO_CALL
                                    if (!model.memberFeatures.value.chat || (calling && !model.memberFeatures.value.canCall)) return false
                                    val controller = if (calling) model.calls.value ?: return false else null
                                    val option = when (action) {
                                        RinloAction.PIN_CHAT, RinloAction.UNPIN_CHAT -> DirectRoomOption.PINNED
                                        RinloAction.MUTE_CHAT, RinloAction.UNMUTE_CHAT -> DirectRoomOption.MUTED
                                        RinloAction.CHOOSE_IMAGE, RinloAction.CHOOSE_VIDEO, RinloAction.CHOOSE_FILE,
                                        RinloAction.CHOOSE_LOCATION, RinloAction.OPEN_CHAT_TOOLS,
                                        RinloAction.OPEN_CHAT, RinloAction.OPEN_CHAT_OPTIONS, RinloAction.SEARCH_CHAT,
                                        RinloAction.VOICE_CALL, RinloAction.VIDEO_CALL -> null
                                        else -> return false
                                    }
                                    model.openRoom(room.id)
                                    if (model.directChat.value.selectedRoomId != room.id) return false
                                    if (controller != null && !startRoomCall(controller, room, action == RinloAction.VIDEO_CALL)) {
                                        model.closeRoom()
                                        return false
                                    }
                                    if (option != null) {
                                        val enable = action == RinloAction.PIN_CHAT || action == RinloAction.MUTE_CHAT
                                        model.setRoomOption(homeNamespace, room.id, option, enable)
                                    }
                                    changeHomeRoute(HomeRoute.TABS)
                                    // Only launch a picker. Nothing is selected or sent on the user's behalf.
                                    // Preserve any existing attachment draft by showing it in the composer.
                                    when (action) {
                                        RinloAction.CHOOSE_IMAGE, RinloAction.CHOOSE_VIDEO, RinloAction.CHOOSE_FILE -> {
                                            if (model.directChat.value.imageDraft == null && !model.chatFiles.hasDraft(room.id)) {
                                                when (action) {
                                                    RinloAction.CHOOSE_IMAGE -> chooseChatImage(room.id)
                                                    RinloAction.CHOOSE_VIDEO -> chooseChatImage(room.id, videosOnly = true)
                                                    else -> chooseChatDocument(room.id, arrayOf("*/*"))
                                                }
                                            }
                                        }
                                        RinloAction.CHOOSE_LOCATION -> if (model.openChatLocation(homeNamespace, room.id)) {
                                            changeHomeRoute(HomeRoute.CHAT_LOCATION)
                                        }
                                        RinloAction.OPEN_CHAT, RinloAction.VOICE_CALL, RinloAction.VIDEO_CALL -> Unit
                                        else -> agentLanding = AgentLanding(action, room.id)
                                    }
                                    return true
                                }
                                @Composable
                                fun commandSession(useAccount: Boolean): RinloAgentSession? {
                                    if (!inAi || !aiSettings.enabled) return null
                                    // Testing, editing or saving a custom endpoint must not discard an
                                    // independent DeepSeek browser session or an in-progress review.
                                    if (!useAccount && aiSettings.busy != null) return null
                                    val provider = if (useAccount) harness.sessionIdentity ?: return null
                                        else aiSettings.configuration
                                    val epoch = agentEpoch
                                    val session = remember(homeNamespace, provider, epoch, useAccount) {
                                        model.agentSession(homeNamespace, useAccount,
                                            current = { epoch == agentEpoch && canOperate() },
                                            contactAction = ::performContactAction,
                                            commit = applyChange@ { actions ->
                                                val change = reviewedChange(actions, appearance) ?: return@applyChange false
                                                val destination = actions.last()
                                                val me = model.state.value.userId
                                                if (destination == RinloAction.OPEN_MY_QR &&
                                                    !me.removePrefix("@").substringBefore(':').matches(Regex("[0-9]{8}"))
                                                ) return@applyChange false
                                                if (change.appearance != appearance) {
                                                    preferences.write(change.appearance)
                                                    appearance = change.appearance
                                                }
                                                val page = change.page ?: return@applyChange true
                                                val moment = when (destination) {
                                                    RinloAction.OPEN_COMPOSE_POST -> MomentsRoute.Compose()
                                                    RinloAction.OPEN_INTERACTIONS -> MomentsRoute.Activity
                                                    RinloAction.OPEN_MY_HOMEPAGE -> MomentsRoute.Profile(me)
                                                    else -> null
                                                }
                                                if (moment != null) {
                                                    onMomentsAction(MomentsAction.Open(moment))
                                                    return@applyChange model.moments.value.route == moment
                                                }
                                                if (page == HomeRoute.TABS || destination == RinloAction.OPEN_SCANNER ||
                                                    destination == RinloAction.OPEN_MY_QR
                                                ) agentLanding = AgentLanding(destination)
                                                if ((page == HomeRoute.ADD_CONTACT || page == HomeRoute.CREATE_GROUP) &&
                                                    model.directChat.value.selectedRoomId != null
                                                ) model.closeRoom()
                                                changeHomeRoute(page)
                                                homeRoute == page
                                            },
                                        )
                                    }
                                    DisposableEffect(session) { onDispose { session?.close() } }
                                    return session
                                }
                                val customAgent = commandSession(false)?.ui
                                val accountAgent = if (storage.state == HarnessInstall.INSTALLED &&
                                    harness.state == HarnessState.SIGNED_IN
                                ) commandSession(true)?.ui else null
                                val browserChoice = remember(homeNamespace, state.userId) { WebPageChoice() }
                                val accountControls = if (inAi) HarnessAccount(
                                    state = harness.state,
                                    model = harness.model,
                                    install = storage.state, bytes = storage.bytes, total = storage.total,
                                    download = { if (canOperate()) RinloHarnessWork.download(applicationContext) },
                                    remove = {
                                        if (canOperate()) {
                                            val confirmed = storage.state != HarnessInstall.DOWNLOADING
                                            if (confirmed) harness.close()
                                            RinloHarnessWork.remove(applicationContext, confirmed)
                                        }
                                    },
                                    signIn = {
                                        if (canOperate() && model.aiSettings.value.enabled) {
                                            browserChoice.request(appearance.webDestination, "platform.deepseek.com", true) { internal ->
                                                if (canOperate() && model.aiSettings.value.enabled) harness.signIn { url ->
                                                    canOperate() && model.aiSettings.value.enabled && openHarnessPage(url, internal)
                                                }
                                            }
                                        }
                                    },
                                    cancel = harness::close, signOut = harness::signOut, agent = accountAgent,
                                ) else null
                                val mapRoute = remember(homeNamespace) { model.mapRoute(homeNamespace) }
                                val webFailure = stringResource(Res.string.chat_web_failed)
                                val webBrowser = remember(browserChoice, webFailure, appearance.webDestination, homeNamespace) {
                                    fun navigate(url: String, valid: () -> Boolean) {
                                        fun current() = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                            model.state.value.ownerNamespace == homeNamespace && !model.accountDeletion.value.open &&
                                            valid()
                                        val host = messageWebPage(url)?.host
                                        if (current() && host != null) {
                                            browserChoice.request(appearance.webDestination, host, false) { internal ->
                                                if (current() && !openMessagePage(url, internal)) {
                                                    Toast.makeText(this@MainActivity, webFailure, Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    }
                                    ChatWebBrowser(allowed = { messageWebPage(it) != null }, openBanner = { id, revision, url ->
                                        navigate(url) {
                                            model.visibleBanners(homeNamespace, model.inboxBanners.value).any {
                                                it.id == id && it.revision == revision && it.bannerAction == "url" &&
                                                    it.bannerUrl == url
                                            }
                                        }
                                    }) { url -> navigate(url) { true } }
                                }
                                val platformUri = LocalUriHandler.current
                                val browserUri = remember(platformUri, webBrowser) {
                                    object : UriHandler {
                                        override fun openUri(uri: String) {
                                            if (uri.startsWith("https:", true) || uri.startsWith("http:", true)) {
                                                if (webBrowser.allowed(uri)) webBrowser.open(uri)
                                                else Toast.makeText(this@MainActivity, webFailure, Toast.LENGTH_SHORT).show()
                                            } else platformUri.openUri(uri)
                                        }
                                    }
                                }
                                val openHistoryPhrase: (() -> Unit)? = historyVerifier?.takeIf {
                                    deviceTrust.usesPhrase && !deviceTrust.busy && !managingRecovery &&
                                        deviceTrust.status == io.github.kangqiovo.rinlo.session.CurrentDeviceTrust.RECOVERY_REQUIRED
                                }?.let { transfer ->
                                    {
                                        if (model.historyVerifier.value === transfer && foreground &&
                                            model.state.value.ownerNamespace == homeNamespace && !model.deviceTrust.value.busy) {
                                            clearDeviceSecrets()
                                            model.dismissDeviceTrustIssue()
                                            showHistoryPhrase = true
                                        }
                                    }
                                }
                                CompositionLocalProvider(LocalRinloMapRoute provides mapRoute,
                                    io.github.kangqiovo.rinlo.ui.LocalHomeIconPin provides remember {
                                        { shape: io.github.kangqiovo.rinlo.ui.HomeIconShape ->
                                            RinloHomeIcons.pin(this@MainActivity, shape)
                                        }
                                    },
                                    io.github.kangqiovo.rinlo.ui.LocalPreviewCopies provides { source ->
                                        AndroidPreviewCopies(model, homeNamespace, source, chat.selectedRoomId, filePreview)
                                    },
                                    io.github.kangqiovo.rinlo.ui.LocalMemberFeatures provides features,
                                    LocalChatWebBrowser provides webBrowser, LocalUriHandler provides browserUri,
                                    io.github.kangqiovo.rinlo.ui.LocalMomentsVideoCover provides remember(homeNamespace, model) {
                                        { id: String -> model.cachedMomentsVideoCover(homeNamespace, id) }
                                    },
                                    io.github.kangqiovo.rinlo.ui.LocalMomentsDraftVideo provides { uri, name ->
                                        ChatPreviewMedia(android.net.Uri.parse(uri), name, onLongPress = null)
                                    }) {
                                  AvatarImageProvider(avatars) {
                                    MessengerHome(
                                        inboxBanners = model.visibleBanners(homeNamespace, inboxBanners),
                                        chat = chat,
                                        ownId = state.userId,
                                        profileCards = remember(model, homeNamespace, state.userId, adminState.administratorId) {
                                            model.profileCards(homeNamespace, adminState.administratorId == state.userId)
                                        },
                                        contactCards = remember(model, homeNamespace, chat.selectedRoomId, adminState.administratorId) {
                                            model.contactCards(homeNamespace, chat.selectedRoomId, adminState.administratorId == state.userId)
                                        },
                                        chatTextDrafts = model.textDrafts(homeNamespace, state.userId),
                                        chatReadingSession = model.readingSession(homeNamespace, state.userId),
                                        chatStorage = remember(homeNamespace, model, languageState, conversationStyles) {
                                            val sync = portablePreferences(
                                                homeNamespace, model, preferences, languageState, this@MainActivity,
                                                conversations = conversationStyles,
                                                current = { appearance }, apply = { appearance = it },
                                            )
                                            model.chatStorage(homeNamespace, sync.cloud)
                                        },
                                        route = homeRoute,
                                        administration = adminState.takeIf { it.administratorId == state.userId }
                                            ?.let { RinloAdmin(if (foreground) it else it.copy(checking = true), adminActions,
                                                if (watchOverview && foreground) administration.liveStorage else null) },
                                        switchableAccounts = accountsForDisplay,
                                        onSelectSavedAccount = model::chooseSavedAccount,
                                        onAddStoredAccount = model::beginAccountAddition,
                                        accountSwitchFailed = state.accountSwitchFailed,
                                        accountDeletion = AccountDeletionActions(
                                            state = accountDeletion,
                                            onOpen = { model.openAccountDeletion(homeNamespace) },
                                            onDismiss = model::dismissAccountDeletion,
                                            onSubmit = { uid, password, code -> model.deleteAccount(homeNamespace, uid, password, code) },
                                        ),
                                        onRouteChange = changeHomeRoute,
                                        onOpenRoom = model::openRoom,
                                        onCloseRoom = model::closeRoom,
                                        onRequestContact = model::requestContact,
                                        onRequestSelfChat = { owner -> model.requestSelfChat(homeNamespace, owner) },
                                        onAcceptContact = model::acceptContact,
                                        onDeclineContact = model::declineContact,
                                        onRemoveContact = model::removeContact,
                                        onSend = model::sendMessage,
                                        onSendAiDraft = model::sendAiDraft,
                                        onSendNotoEmoji = { room, code, replyTo, animated ->
                                            model.sendNotoEmoji(homeNamespace, room, code, replyTo, animated)
                                        },
                                        loadNotoEmoji = ::loadNotoEmoji,
                                        chatAiDrafts = model.aiDrafts(homeNamespace, state.userId),
                                        composerToolsExpanded = composerToolsVisible,
                                        onComposerToolsChange = { room, open ->
                                            if (model.state.value.ownerNamespace == homeNamespace &&
                                                model.directChat.value.selectedRoomId == room && homeRoute == HomeRoute.TABS
                                            ) composerToolsOpen = open
                                        },
                                        onRecallMessage = model::recallMessage,
                                        onReportMessage = { room, id, category -> model.reportMessage(homeNamespace, room, id, category) },
                                        selectedMessageTimes = selectedChatMessages.takeIf { joinedChatVisible }.orEmpty(),
                                        onMessageSelectionChange = { room, times ->
                                            if (model.state.value.ownerNamespace == homeNamespace &&
                                                model.directChat.value.selectedRoomId == room && homeRoute == HomeRoute.TABS
                                            ) {
                                                selectedChatMessages = times
                                                if (times.isNotEmpty()) composerToolsOpen = false
                                            }
                                        },
                                        observeMessageRecallSelection = { room, ids -> model.observeRecallSelection(homeNamespace, room, ids) },
                                        onRecallSelectedMessages = { room, ids -> model.recallSelectedMessages(homeNamespace, room, ids) },
                                        onMoveHistory = { room, action -> model.moveChatHistory(homeNamespace, room, action) },
                                        onTimelineViewport = { room, follow -> model.setChatTimelineViewport(homeNamespace, room, follow) },
                                        onVisibleEncryptedPreviews = remember(model, homeNamespace, model.homeStartup) {
                                            model.encryptedPreviewReporter(homeNamespace)
                                        }.takeIf {
                                            page == ActivityPage.HOME && model.homeStartup.revealed && openChatRecord == null &&
                                                filePreview == null && incomingFiles == null && chatShareTargets == null &&
                                                homeCall?.showsMiniWindow != false
                                        },
                                        onDismissError = model::dismissChatError,
                                        onDiagnostics = { diagnostics = true },
                                        onCopyAccount = { account -> copyAccount(account, accountLabel) },
                                        onSignOut = model::signOut,
                                        signOutFailed = state.signOutFailed,
                                        wallpaperAvailable = true,
                                        language = languageState.selected,
                                        nickname = state.nickname,
                                        onRefreshNickname = {
                                            model.refreshNickname(homeNamespace)
                                            administration.revisitAccount(model.trustedApprovalOwner(homeNamespace))
                                        },
                                        onSaveNickname = model::saveNickname,
                                        avatar = state.avatar,
                                        onChooseAvatar = {
                                            if (model.beginAvatarPhotoPicker(homeNamespace)) launchAvatarPicker()
                                        },
                                        onRemoveAvatar = { model.removeAvatar(homeNamespace) },
                                        onRefreshAvatar = { model.refreshAvatar(homeNamespace) },
                                        onRefreshInvitation = { model.refreshInvitationProfile(homeNamespace, it) },
                                        verifiedEmailActions = remember(homeNamespace) { model.emailBindingActions(homeNamespace) },
                                        devices = remember(devices, trustedSettings, homeNamespace) {
                                            devices.withLoginTrust(homeNamespace, trustedSettings)
                                        },
                                        devicePassword = devicePassword,
                                        onDevicePasswordChange = { devicePassword = it },
                                        onRestoreHistoryPhrase = openHistoryPhrase,
                                        onRestoreChatHistory = historyVerifier?.let { transfer ->
                                            {
                                                if (model.historyVerifier.value === transfer && foreground &&
                                                    state.ownerNamespace == homeNamespace && !deviceTrust.busy) {
                                                    clearDeviceSecrets()
                                                    transfer.request()
                                                }
                                            }
                                        },
                                        historyPromptCurrent = historyPrompt?.takeIf { it.matches(state) }?.let { offer ->
                                            {
                                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                                    homeRoute == HomeRoute.TABS && model.directChat.value.selectedRoomId == null &&
                                                    model.historyPromptCurrent(offer)
                                            }
                                        },
                                        onRefreshDevices = { manual ->
                                            if (manual) trustedApproval.refresh()
                                            model.refreshDevices(manual)
                                        },
                                        onRevokeDevice = model::revokeDevice,
                                        onDismissRevokeIssue = model::dismissDeviceRevokeIssue,
                                        aboutInfo = aboutInfo,
                                        appUpdates = null,
                                        aboutLogo = {
                                            RinloAppIcon(Modifier.fillMaxSize())
                                        },
                                        authenticatorActions = authenticatorActions,
                                        authenticatorClearEntryGeneration = authenticatorClearEntryGeneration,
                                        activeForeground = foreground,
                                        onTypingActivity = model::updateTyping,
                                        onRead = { room, event -> model.markRead(homeNamespace, room, event) },
                                        onStartCall = calls?.takeIf { features.canCall }?.let { controller ->
                                            { room, video -> startRoomCall(controller, room, video) }
                                        },
                                        groupCalls = calls?.groups?.let { manager ->
                                            remember(manager) {
                                                fun visible(id: String) = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                                    model.calls.value?.groups === manager && model.directChat.value.selectedRoomId == id
                                                io.github.kangqiovo.rinlo.ui.GroupCallAccess(
                                                    manager.banners,
                                                    start = { room, video, open, invite, ids, roster ->
                                                        if (visible(room.id)) manager.start(room, video, open, invite, ids, roster)
                                                    },
                                                    join = { room, id -> if (visible(room)) manager.join(room, id) },
                                                )
                                            }
                                        },
                                        onSetRoomOption = { roomId, option, enabled ->
                                            model.setRoomOption(homeNamespace, roomId, option, enabled)
                                        },
                                        changeLocalHistory = { room, restore ->
                                            fun current() = homeNamespace != null && model.state.value.ownerNamespace == homeNamespace &&
                                                model.state.value.phase == LoginPhase.Ready &&
                                                model.directChat.value.selectedRoomId == room && homeRoute == HomeRoute.TABS
                                            val updated = current() && model.changeLocalHistory(room, restore) && current()
                                            if (updated && !restore) {
                                                closeFilePreview()
                                                openChatRecord = null
                                            }
                                            updated
                                        },
                                        historyLookup = ChatHistoryLookup(
                                            recalls = { model.inboxRedactions(homeNamespace) },
                                            inbox = { room, query, after ->
                                                model.searchChatHistory(homeNamespace, room, query, after, inbox = true)
                                            },
                                            groupHistory = io.github.kangqiovo.rinlo.ui.GroupHistoryAccess(
                                                observe = { model.groupHistory(homeNamespace, it) },
                                                request = { model.loadGroupHistory(homeNamespace, it) },
                                            ),
                                            search = { room, query, after ->
                                                model.searchChatHistory(homeNamespace, room, query, after)
                                            },
                                            cachedThumbnail = { room, message ->
                                                model.cachedHistoryThumbnail(homeNamespace, room, message)
                                            },
                                        ),
                                        moments = MomentsHome(moments.copy(
                                            publishOrigin = if (homeRoute == HomeRoute.MOMENTS &&
                                                moments.route is MomentsRoute.Compose && foreground &&
                                                moments.ownUserId == state.userId && moments.ownUserId.isNotBlank()
                                            ) rememberPublishOrigin(homeNamespace, moments.ownUserId, online, model) else null,
                                            canModeratePosts = adminState.administratorId == state.userId &&
                                                moments.ownUserId == state.userId,
                                        ), ::onMomentsAction, { id, preview -> model.loadMomentsImage(homeNamespace, id, preview) },
                                            locate = locateForMoments,
                                            loadFeedEnd = { model.loadFeedEnd(homeNamespace) },
                                            loadBanner = { media -> model.loadAnimatedBanner(homeNamespace, media) },
                                            mediaPreview = { attachment ->
                                                NativeMomentsPreview(homeNamespace, attachment, readVideoRange = { offset, length ->
                                                    model.readMomentsVideoRange(homeNamespace, attachment, offset, length)
                                                }) { destination ->
                                                    model.downloadMomentsPreview(homeNamespace, attachment, destination)
                                                }
                                            },
                                            onExternalShare = share@{ preview ->
                                                fun isCurrent() = homeRoute == HomeRoute.MOMENTS &&
                                                    model.state.value.ownerNamespace == homeNamespace &&
                                                    model.moments.value.route === preview &&
                                                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                                                if (!isCurrent()) return@share false
                                                val intent = model.prepareMomentsExternalShare(homeNamespace, preview) ?: return@share false
                                                val launched = isCurrent() && runCatching {
                                                    startActivity(Intent.createChooser(intent, null))
                                                }.isSuccess
                                                if (!launched) model.chatFiles.clearExternalShare()
                                                launched
                                            },
                                            onSharePost = postShare@{ post, caption, linksOnly, isVisible ->
                                                val source = homeRoute
                                                fun isCurrent() = (source == HomeRoute.TABS || source == HomeRoute.MOMENTS) &&
                                                    homeRoute == source && isVisible() &&
                                                    model.state.value.ownerNamespace == homeNamespace &&
                                                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                                                if (!isCurrent()) return@postShare false
                                                val intent = model.prepareMomentsPostShare(homeNamespace, post, caption, linksOnly, ::isCurrent)
                                                    ?: return@postShare false
                                                val launched = isCurrent() && runCatching {
                                                    startActivity(Intent.createChooser(intent, null))
                                                }.isSuccess
                                                if (!launched && post.attachments.isNotEmpty()) model.chatFiles.clearExternalShare()
                                                launched
                                            }),
                                        presence = RinloPresenceActions(
                                            ownerKey = homeNamespace,
                                            statuses = presenceStatuses,
                                            onVisibleUsers = { source, userIds ->
                                                model.setVisiblePresenceUsers(homeNamespace, source, userIds)
                                            },
                                        ),
                                        noticeCounts = noticeCounts,
                                        onPendingApproval = if (trustedSettings.hasPendingRequest) trustedApproval::openPending else null,
                                        unreadChatRooms = unreadChatRooms,
                                        notificationActions = RinloNoticeActions(
                                            noticePreferences, model::setNoticeEnabled, ::configureSystemNotices,
                                            route = deliveryRoute,
                                            connected = deliveryConnected,
                                            directStarting = homeLaunch == BackgroundDelivery.Launch.STARTING,
                                            directPaused = pausedDeliveryOwner == homeNamespace,
                                            directStartDenied = homeLaunch == BackgroundDelivery.Launch.DENIED,
                                            directStartFailed = homeLaunch == BackgroundDelivery.Launch.FAILED,
                                            networkOffline = !online,
                                            onConnectivityChange = { enabled ->
                                                if (!enabled) model.pauseDelivery(homeNamespace) {
                                                    Toast.makeText(applicationContext, switchFailure, Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            resumeOnOpen = ownsReceiver && deliveryRestore,
                                            onResumeChange = { BackgroundDelivery.rememberContinuity(applicationContext, homeNamespace, it) },
                                            resumeOnBoot = ownsReceiver && deliveryBoot,
                                            onBootChange = { BackgroundDelivery.rememberBoot(applicationContext, homeNamespace, it) },
                                            mode = deliveryMode,
                                            advice = deliveryOptions?.advice,
                                            onModeChange = { mode ->
                                                model.chooseDelivery(homeNamespace, mode) {
                                                    Toast.makeText(applicationContext, switchFailure, Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            selectingMode = selectingDelivery || device == null,
                                            backgroundRestricted = device?.backgroundRestricted == true,
                                            canUseDirect = deliveryOptions?.canUseDirect == true,
                                            blockedChannels = deliveryOptions?.blocked.orEmpty(),
                                            onOpenNoticeChannel = { kind ->
                                                openPermissionSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                                                    .putExtra(Settings.EXTRA_CHANNEL_ID, kind.systemChannelId))
                                                if (permissionSettingsUnavailable) configureSystemNotices()
                                            },
                                            check = deviceCheck,
                                            onCheck = { model.checkDelivery(homeNamespace) },
                                            statusChannelAllowed = device?.channel != false,
                                            onChannel = {
                                                openPermissionSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                                                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                                                    .putExtra(Settings.EXTRA_CHANNEL_ID, MessageContinuityService.CHANNEL))
                                            },
                                            batteryExempt = device?.exempt,
                                            onBattery = ::openDeliveryBatterySettings,
                                            settingsUnavailable = permissionSettingsUnavailable,
                                        ),
                                        permissionActions = RinloPermissionActions(
                                            status = { remember(permissionRevision) { readRuntimePermissions() } },
                                            onMicrophone = { requestPagePermission(Manifest.permission.RECORD_AUDIO) },
                                            onCamera = { requestPagePermission(Manifest.permission.CAMERA) },
                                            onLocation = { requestPagePermission(Manifest.permission.ACCESS_FINE_LOCATION) },
                                            onSystemSettings = ::openAppPermissionSettings,
                                            onFullScreenCalls = {
                                                if (homeRoute == HomeRoute.PERMISSIONS &&
                                                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                                                ) {
                                                    openPermissionSettings(incomingCallSettings())
                                                    if (permissionSettingsUnavailable) openAppPermissionSettings()
                                                }
                                            },
                                            onOverlay = {
                                                if (homeRoute == HomeRoute.PERMISSIONS &&
                                                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                                                ) {
                                                    openPermissionSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                        Uri.fromParts("package", packageName, null)))
                                                    if (permissionSettingsUnavailable) openAppPermissionSettings()
                                                }
                                            },
                                            settingsUnavailable = permissionSettingsUnavailable,
                                        ),
                                        notificationDestination = readyNotice?.tab,
                                        notificationGroupReviews = readyNotice?.groupReviews == true,
                                        appealNoticeKey = readyNotice?.appealToken,
                                        openAppealNotice = appeal@{
                                            val target = readyNotice ?: return@appeal false
                                            val active = model.trustedApprovalOwner(homeNamespace) ?: return@appeal false
                                            val identity = active.identity ?: return@appeal false
                                            val from = homeRoute
                                            fun requested() = notificationDestination.value === target &&
                                                target.accepts(homeNamespace) && homeRoute == from &&
                                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                                model.trustedApprovalOwner(homeNamespace) === active && active.identity == identity &&
                                                AdminAppealNotices.accepts(this@MainActivity, homeNamespace, identity, target.appealToken)
                                            requested() && administration.openAppealNotice(active, ::requested)
                                        },
                                        notificationContactUpdateId = noticeChange.takeIf { readyNotice?.allowsRoom(noticePreferences) == true },
                                        notificationRoomId = chatRoute?.roomId
                                            ?: contactRoom.takeIf { readyNotice?.allowsRoom(noticePreferences) == true },
                                        notificationActivity = noticeActivity?.takeIf { resolvedNotice && noticePreferences.systemAllowed &&
                                            it.kind.noticeKind() in noticePreferences.enabled },
                                        onNotificationDestinationConsumed = { readyNotice?.let(::consumeNotice) },
                                        onContactsNoticeVisibility = { visible ->
                                            model.setContactsNoticeVisibility(homeNamespace, visible)
                                        },
                                        onChooseChatImage = { room -> chooseChatImage(room) },
                                        onOpenChatCamera = { room ->
                                            val working = model.chatCameraState.value?.phase in setOf(
                                                ChatCameraPhase.CAPTURING, ChatCameraPhase.PREPARING, ChatCameraPhase.SENDING,
                                            )
                                            if (homeRoute == HomeRoute.TABS && !working &&
                                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && model.openChatCamera(homeNamespace, room)
                                            ) {
                                                composerToolsOpen = false
                                                takeChatPhoto()
                                            }
                                        },
                                        chatCamera = chatCamera,
                                        onCaptureChatPhoto = ::takeChatPhoto,
                                        onSendChatPhoto = model::retryCameraPhoto,
                                        onCloseChatCamera = ::closeChatCamera,
                                        onOpenChatLocation = { room ->
                                            if (model.openChatLocation(homeNamespace, room)) {
                                                composerToolsOpen = false
                                                homeRoute = HomeRoute.CHAT_LOCATION
                                            }
                                        },
                                        chatLocation = chatLocation?.let { current ->
                                            ChatLocationActions(current, ::locateForChat,
                                                model::setChatLocationCoordinates, model::confirmChatLocation)
                                        },
                                        onViewChatLocation = { point -> viewChatLocation(homeNamespace, point) },
                                        onReceiveChatImage = { room, image -> stagePickedImage(homeNamespace, room, Uri.parse(image)) },
                                        onOpenChatVoice = { room ->
                                            if (homeRoute == HomeRoute.TABS && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                                model.openChatVoice(homeNamespace, room)
                                            ) {
                                                composerToolsOpen = false
                                            }
                                        },
                                        chatVoice = chatVoice,
                                        inlineVoice = inlineVoice?.let { (ref, playback) ->
                                            if (ref.belongsTo(chat.selectedRoomId, null)) ref.eventId to playback else null
                                        },
                                        voiceTranscripts = voiceTranscripts,
                                        onCloseChatVoice = ::closeChatVoice,
                                        chatVoiceActions = chatVoice?.let { current ->
                                            val voice = model.chatVoice
                                            ChatVoiceActions(
                                                requestPermission = ::requestChatMicrophone,
                                                openMicrophoneSettings = if (current.issue == ChatVoiceIssue.PERMISSION &&
                                                    !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                                                ) ::openMicrophoneSettings else null,
                                                beginHold = {
                                                    model.chatFiles.stopVoice()
                                                    voice.beginHold()
                                                }, endHold = voice::endHold,
                                                beginTap = {
                                                    model.chatFiles.stopVoice()
                                                    voice.beginTap()
                                                }, endTap = voice::endTap,
                                                cancelRecording = voice::cancelRecording, togglePlayback = voice::togglePlayback,
                                                discard = voice::discard, send = voice::send,
                                                prepareModel = voice::prepareModel, transcribe = voice::transcribeDraft,
                                                stopTranscribing = voice::stopTranscribing,
                                            )
                                        },
                                        draftChatImage = { room, id -> model.draftChatImage(room, id) },
                                        onClearChatImage = model::clearChatImage,
                                        loadChatImage = { room, event, preview ->
                                            if (model.state.value.ownerNamespace == homeNamespace)
                                                model.loadChatImage(room, event, preview) else null
                                        },
                                        onForwardChatMessage = { operation, room, event, target ->
                                            model.forwardChatMessage(homeNamespace, operation, room, event, target)
                                        },
                                        onForwardMergedMessages = { operation, room, events, target ->
                                            model.forwardMergedMessages(homeNamespace, operation, room, events, target)
                                        },
                                        onOpenForwardedRecord = { room, event ->
                                            if (homeRoute == HomeRoute.TABS && chat.selectedRoomId == room &&
                                                model.state.value.ownerNamespace == homeNamespace
                                            ) {
                                                fileSelection.cancel()
                                                model.chatFiles.retainPreviewFor(room, event)
                                                openChatRecord = event
                                            }
                                        },
                                        onExportChatImage = { room, event, external ->
                                            fileSelection.select {
                                                val reference = model.chatFiles.imageReference(room, event)
                                                when {
                                                    reference == null -> model.chatFiles.report(ChatFileFeedback.Unavailable)
                                                    external -> exportAttachment(reference)
                                                    else -> chooseFileDestination(reference)
                                                }
                                            }
                                        },
                                        chatShareTargets = chatShareTargets,
                                        onConfirmChatShare = { ids -> model.chatFiles.confirmShare(shareRequestId, ids, visibleShareRooms) },
                                        onCancelChatShare = ::cancelShare,
                                        chatFileDraft = chatFileDraft,
                                        onReviewChatMedia = { room, revision ->
                                            if (homeNamespace != null && homeRoute == HomeRoute.TABS)
                                                model.reviewChatMedia(homeNamespace, room, revision)
                                        },
                                        loadInlineFile = { request ->
                                            if (model.state.value.ownerNamespace == homeNamespace)
                                                model.chatFiles.loadInline(request) else null
                                        },
                                        coverKey = model.chatFiles::coverKey,
                                        chatFileProgress = chatFileProgress,
                                        chatAttachmentUploads = chatAttachmentUploads,
                                        onQueuedChatAttachmentAction = model.chatFiles::modifyQueuedAttachment,
                                        onChooseChatFile = { room -> chooseChatDocument(room, arrayOf("*/*")) },
                                        onUploadGroupDocument = { room, revision ->
                                            model.state.value.ownerNamespace == homeNamespace && homeRoute == HomeRoute.TABS &&
                                                model.chatFiles.uploadGroupDocument(room, revision)
                                        },
                                        onChooseChatVideo = { room -> chooseChatImage(room) },
                                        onClearChatFile = model.chatFiles::clearDraft,
                                        onOpenChatFile = { room, event, action ->
                                            if (action == ChatFileAction.Choosing) closeFilePreview()
                                            else fileSelection.select {
                                                if (model.state.value.ownerNamespace == homeNamespace &&
                                                    model.directChat.value.selectedRoomId == room && homeRoute == HomeRoute.TABS
                                                ) {
                                                    val reference = model.chatFiles.reference(room, event)
                                                    if (reference != null) openAttachment(reference, action)
                                                    else model.chatFiles.report(ChatFileFeedback.Unavailable)
                                                }
                                            }
                                        },
                                        onCreateGroup = { name, users ->
                                            val owner = model.trustedApprovalOwner(homeNamespace)
                                            if (owner != null && homeRoute == HomeRoute.CREATE_GROUP) credentialScope.launch {
                                                val room = model.createGroup(name, users)
                                                // The SDK may finish after Back or an account change.
                                                if (room != null && homeRoute == HomeRoute.CREATE_GROUP &&
                                                    model.trustedApprovalOwner(homeNamespace) === owner
                                                ) {
                                                    homeRoute = HomeRoute.TABS
                                                    model.openRoom(room)
                                                }
                                            }
                                        },
                                        groupRoster = groupRoster,
                                        groupDirectory = groupDirectory,
                                        onGroupReviewsViewed = { snapshot ->
                                            val owner = model.readyOwner(homeNamespace)
                                            if (owner != null && owner.session.groupDirectory === groupDirectory &&
                                                foreground && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                                                !diagnostics && homeRoute == HomeRoute.CONTACT_REQUESTS
                                            ) GroupReviewNotices.viewed(this@MainActivity, owner, snapshot)
                                        },
                                        contactDiscovery = model.contactDiscovery(homeNamespace),
                                        contactUpdates = contactUpdates,
                                        onReadContactUpdates = { model.readContactUpdates(homeNamespace, it) },
                                        groupModeration = model.groupModeration(homeNamespace),
                                        onChangeGroup = { roomId, action -> model.changeGroup(homeNamespace, roomId, action) },
                                        conversationStyles = conversationStyles,
                                        onOpenGroupMembers = { homeRoute = HomeRoute.GROUP_MEMBERS },
                                        onPickGroupAvatar = { room ->
                                            if (model.beginGroupAvatarPicker(homeNamespace, room)) launchAvatarPicker()
                                        },
                                        onRemoveGroupAvatar = { room -> model.removeGroupAvatar(homeNamespace, room) },
                                        aiSettings = aiSettings,
                                        agent = customAgent, harness = accountControls,
                                        agentLanding = agentLanding?.takeIf { it.roomId == null || it.roomId == chat.selectedRoomId },
                                        consumeAgentLanding = { if (agentLanding === it) agentLanding = null },
                                        onAiSettings = model::aiSettingsAction,
                                        chatAiAccessory = if (aiSettings.enabled) {
                                            { room, editDraft ->
                                                key(homeNamespace, room) {
                                                    AiAssistPanel(
                                                        (aiRooms[room] ?: model.aiRoom(room)).copy(
                                                            autoEnabled = autoReply.roomId == room && autoReply.running,
                                                            autoStarting = autoReply.roomId == room && !autoReply.running,
                                                            autoRunningElsewhere = autoReply.roomId != null && autoReply.roomId != room,
                                                        ),
                                                        onAction = { action -> model.aiAssistAction(homeNamespace, room, action) },
                                                        onInsertDraft = editDraft,
                                                        onChooseMemeImage = { chooseChatImage(room) },
                                                        onChooseMemeGif = { chooseChatDocument(room, arrayOf("image/gif")) },
                                                        loadMeme = { answer, source ->
                                                            model.previewReaction(homeNamespace, room, answer, source)
                                                        },
                                                        autoEligible = chat.rooms.any {
                                                            it.id == room && !it.isSelf && it.group == null &&
                                                                it.membership == io.github.kangqiovo.rinlo.chat.DirectMembership.JOINED
                                                        },
                                                    )
                                                }
                                            }
                                        } else null,
                                        modalContent = { chatPhotoViewerVisible ->
                                            browserChoice.pending?.let { request ->
                                                if (foreground) BrowserChoiceDialog(request.host, request.login,
                                                    onDismiss = { browserChoice.resolve(request, null) },
                                                    choose = { browserChoice.resolve(request, it) })
                                            }
                                            DisposableEffect(fileSelection, chatPhotoViewerVisible) {
                                                if (chatPhotoViewerVisible) fileSelection.cancel()
                                                onDispose { if (chatPhotoViewerVisible) fileSelection.cancel() }
                                            }
                                            val momentsPreview = homeRoute == HomeRoute.MOMENTS &&
                                                (moments.route is MomentsRoute.Photo || moments.route is MomentsRoute.Share)
                                            val canShow = foreground && page == ActivityPage.HOME && state.phase == LoginPhase.Ready &&
                                                state.ownerNamespace == homeNamespace && state.registeredAccount == null &&
                                                filePreview == null && openChatRecord == null && avatarCrop == null &&
                                                visiblePhotoCrop == null && !chatPhotoViewerVisible && !momentsPreview &&
                                                !accountDeletion.open && !managingRecovery && chatCamera == null && chatVoice == null
                                            val visibleCode = trustedCode.takeIf { canShow }
                                            val visibleCredential = trustedCredential.takeIf { observingDevices && canShow && visibleCode == null }
                                            val visibleRequest = trustedRequest.takeIf {
                                                canShow && visibleCode == null && visibleCredential == null
                                            }
                                            TrustedLoginCodeDialog(visibleCode, onDismiss = trustedApproval::closeCode)
                                            TrustedPasswordResetCodeDialog(visibleCode, onDismiss = trustedApproval::closeCode)
                                            TrustedDeviceCredentialDialog(
                                                trustedCredential, trustedSettings.busy, trustedSettings.issue,
                                                onDismiss = trustedApproval::closeCredential,
                                                onConfirm = trustedApproval::submitCredential,
                                                visible = visibleCredential != null, owner = homeNamespace,
                                                resumeActivation = if (trustedSettings.canResumeActivation)
                                                    trustedApproval::resumeActivation else null,
                                                onOpenAuthenticator = { homeRoute = HomeRoute.AUTHENTICATOR },
                                            )
                                            TrustedLoginApprovalDialog(
                                                visibleRequest, trustedSettings.busy, trustedSettings.issue,
                                                onDismiss = trustedApproval::closeRequest, onDecide = trustedApproval::decide,
                                            )
                                            TrustedPasswordResetApprovalDialog(
                                                visibleRequest, trustedSettings.busy, trustedSettings.issue,
                                                onDismiss = trustedApproval::closeRequest, onDecide = trustedApproval::decidePasswordReset,
                                            )
                                            // Miuix overlays must be hosted inside the home scaffold, even on the
                                            // receiving device. Never cover a login decision or a credential prompt.
                                            val canShowHistory = canShow && visibleCode == null &&
                                                visibleCredential == null && visibleRequest == null
                                            val historyStep = historyVerifier?.state?.collectAsStateWithLifecycle()?.value
                                            historyVerifier?.let { transfer ->
                                                key(transfer) {
                                                    HistoryVerificationDialog(
                                                        historyStep?.takeIf { canShowHistory && !it.minimized },
                                                        restoreWithPhrase = openHistoryPhrase?.let { open ->
                                                            { active ->
                                                                if (model.historyVerifier.value === transfer &&
                                                                    transfer.state.value === active && active.canRetry) {
                                                                    transfer.respond(active, false)
                                                                    open()
                                                                }
                                                            }
                                                        },
                                                    ) { active, accept ->
                                                        if (model.historyVerifier.value === transfer && canShowHistory &&
                                                            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                                            if (active.isProgress) transfer.hide(active)
                                                            else transfer.respond(active, accept)
                                                        }
                                                    }
                                                    if (canShowHistory && showHistoryPhrase &&
                                                        (historyStep == null || historyStep.minimized)) {
                                                        HistoryPhraseRestoreDialog(
                                                            deviceTrust, authenticatorClearEntryGeneration,
                                                            dismiss = {
                                                                showHistoryPhrase = false
                                                                if (model.historyVerifier.value === transfer)
                                                                    model.dismissDeviceTrustIssue()
                                                            },
                                                            clearIssue = model::dismissDeviceTrustIssue,
                                                        ) { phrase ->
                                                            if (model.historyVerifier.value === transfer &&
                                                                model.state.value.ownerNamespace == homeNamespace &&
                                                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                                                model.useBackupPhrase(phrase, null)
                                                            } else phrase.fill('\u0000')
                                                        }
                                                    }
                                                }
                                            }
                                            val offer by model.updates.prompt.collectAsStateWithLifecycle()
                                            val canShowNotice = canShowHistory && historyStep == null && !showHistoryPhrase && buildNotice == null &&
                                                activeAnnouncement == null && !blockInstaller && pendingNotice == null &&
                                                incomingFiles == null && chatShareTargets == null &&
                                                calls?.state?.collectAsStateWithLifecycle()?.value == null
                                            featureNotice?.takeIf {
                                                canShowNotice && it.namespace == homeNamespace && it.policy.userId == state.userId &&
                                                    it.policy == features && browserChoice.pending == null &&
                                                    homeRoute != HomeRoute.ACCOUNT_SWITCHER
                                            }?.let { notice ->
                                                key(notice) {
                                                    MemberFeatureNoticeDialog(notice.policy, notice.restored) {
                                                        model.acknowledgeFeatures(notice)
                                                    }
                                                }
                                            }
                                            val canPrompt = canShowNotice && featureNotice == null &&
                                                homeRoute == HomeRoute.TABS && chat.selectedRoomId == null
                                            io.github.kangqiovo.rinlo.ui.DeliveryReminder(
                                                homeNamespace, canPrompt && offer == null && !selectingDelivery &&
                                                    !openingAnnouncement &&
                                                    homeLaunch != BackgroundDelivery.Launch.STARTING,
                                                noticePreferences, deliveryRoute, deliveryConnected,
                                                paused = pausedDeliveryOwner == homeNamespace,
                                                onSettings = { changeHomeRoute(HomeRoute.NOTIFICATIONS) },
                                                onBattery = ::openDeliveryBatterySettings,
                                                mode = deliveryMode,
                                            )
                                            offer?.takeIf { canPrompt }?.let { target ->
                                                AppUpdateAvailableDialog(target, aboutInfo,
                                                    onLater = { model.updates.resolvePrompt(target, open = false) },
                                                    onUpdate = {
                                                        if (model.updates.resolvePrompt(target, open = true)) {
                                                            fromUpdatePrompt = true
                                                            changeHomeRoute(HomeRoute.APP_UPDATES)
                                                        }
                                                    },
                                                )
                                            }
                                        },
                                        currentDeviceSecurity = {
                                            DeviceSecuritySection(
                                                trust = deviceTrust,
                                                loginApproval = trustedSettings.checkedFor(homeNamespace),
                                                onVerifyDevice = trustedApproval::choose,
                                                savedPassword = passwordSaved || remember(homeNamespace, state.userId) {
                                                    state.userId.isNotEmpty() && passwordReceipt.has(state.userId)
                                                },
                                                savingPassword = savingSystemPassword,
                                                saveFeedback = passwordFeedback,
                                                saveEmailInput = deviceSaveEmail.takeIf { passwordLoginUid(state.userId) == null },
                                                onSaveEmailInput = { deviceSaveEmail = it },
                                                passwordInput = devicePassword,
                                                recoveryInput = deviceRecoveryInput,
                                                generatedRecoveryKey = generatedRecoveryKey,
                                                onPasswordInput = { devicePassword = it },
                                                onRecoveryInput = { deviceRecoveryInput = it },
                                                onClearSecrets = ::clearDeviceSecrets,
                                                onSavePassword = if (passwordManager.available) ::saveSystemPassword else null,
                                                onGenerateRecoveryKey = {
                                                    generatedRecoveryKey = model.newDeviceRecoveryKey()
                                                    generatedRecoveryKey != null
                                                },
                                                onInitializeTrust = model::initializeDeviceTrust,
                                                onVerifyTrust = model::verifyDeviceTrust,
                                                onUseBackupPhrase = model::useBackupPhrase,
                                                clearEntryGeneration = authenticatorClearEntryGeneration,
                                                onCheckBackup = historyVerifier?.let { verifier ->
                                                    { model.refreshAfterVerification(verifier) }
                                                },
                                                onTransferHistory = historyVerifier?.let { transfer ->
                                                    {
                                                        if (model.historyVerifier.value === transfer && foreground && !deviceTrust.busy) {
                                                            clearDeviceSecrets()
                                                            transfer.request()
                                                        }
                                                    }
                                                },
                                                onDismissFeedback = {
                                                    passwordFeedback = null
                                                    managedRecoveryFeedback = null
                                                    model.dismissDeviceTrustIssue()
                                                },
                                                onOpenAuthenticator = {
                                                    clearDeviceSecrets()
                                                    homeRoute = HomeRoute.AUTHENTICATOR
                                                },
                                                onOpenTrustedApproval = {
                                                    clearDeviceSecrets()
                                                    homeRoute = HomeRoute.TRUSTED_APPROVAL
                                                },
                                                onInitializeManagedTrust = if (passwordManager.available) ::initializeManagedTrust else null,
                                                onRestoreManagedTrust = if (passwordManager.available) ::restoreManagedTrust else null,
                                                managingRecovery = managingRecovery,
                                                managedRecoveryFeedback = managedRecoveryFeedback,
                                            )
                                        },
                                        trustedApprovalSettings = {
                                            TrustedDeviceApprovalSettings(
                                                trustedSettings.checkedFor(homeNamespace),
                                                onManage = trustedApproval::choose,
                                                onOpenPending = trustedApproval::openPending,
                                                onRetry = trustedApproval::refresh,
                                                onOpenAuthenticator = { homeRoute = HomeRoute.AUTHENTICATOR },
                                            )
                                        },
                                        onLanguageChange = languageState::select,
                                        onAppearanceChange = {
                                            preferences.write(it)
                                            appearance = it
                                        },
                                    )
                                    avatarCrop?.takeIf { canShowAvatarCrop && it.groupRoomId == avatarGroupRoomId }
                                        ?.let { AvatarCropPage(it, model::dismissAvatarCrop, model::saveAvatarCrop) }
                                    visiblePhotoCrop?.let { pending ->
                                        when (val destination = pending.destination) {
                                            is PickedPhotoDestination.Chat -> ChatMediaReviewDialog(
                                                pending, destination.review, model.chatFiles::inspectMedia,
                                                onDismiss = { model.dismissPickedPhotoCrop(pending) },
                                                onConfirm = { model.confirmChatMedia(pending) },
                                            )
                                            is PickedPhotoDestination.Moments ->
                                                PickedPhotoCropDialog(pending, model::dismissPickedPhotoCrop, model::confirmPickedPhotoCrop)
                                        }
                                    }
                                    if (homeRoute == HomeRoute.TABS) {
                                        val room = chat.selectedRoomId
                                        val event = openChatRecord
                                        if (room != null && event != null) key(homeNamespace, room, event) {
                                            ForwardedChatRecordDialog(
                                                event,
                                                inlineVoice = inlineVoice?.let { (ref, playback) ->
                                                    ref.forwardedEntry?.takeIf { ref.belongsTo(room, event) }?.let { it to playback }
                                                },
                                                progress = chatFileProgress?.takeIf {
                                                    it.roomId == room && it.eventId == event && it.forwardedEntry != null
                                                },
                                                observe = { model.observeForwardedRecord(homeNamespace, room, it) },
                                                onOpenContactProfile = { userId ->
                                                    if (openChatRecord == event && model.state.value.ownerNamespace == homeNamespace &&
                                                        model.directChat.value.selectedRoomId == room) {
                                                        closeFilePreview()
                                                        model.chatFiles.retainPreviewFor(room, null)
                                                        openChatRecord = null
                                                        onMomentsAction(MomentsAction.Open(MomentsRoute.Profile(userId)))
                                                    }
                                                },
                                                coverKey = { index, media ->
                                                    model.chatFiles.coverKey(room, event, media.details, index)
                                                },
                                                loadInline = { index, media ->
                                                    if (model.state.value.ownerNamespace != homeNamespace) null
                                                    else model.chatFiles.loadForwardedInline(room, event, index, media)
                                                },
                                                onBack = {
                                                    closeFilePreview()
                                                    model.chatFiles.retainPreviewFor(room, null)
                                                    openChatRecord = null
                                                },
                                                onOpenMedia = { entry, action ->
                                                    if (action == ChatFileAction.Choosing) closeFilePreview()
                                                    else fileSelection.select {
                                                        val record = model.readForwardedRecord(homeNamespace, room, event)
                                                        val media = record?.entries?.firstOrNull { it.index == entry }
                                                            ?.content as? ForwardedRecordContent.Media
                                                        if (media != null && openChatRecord == event) {
                                                            openAttachment(ChatFileReference(
                                                                room, event, media.details, forwardedEntry = entry,
                                                            ), action)
                                                        } else if (openChatRecord == event && homeNamespace == model.state.value.ownerNamespace &&
                                                            model.directChat.value.selectedRoomId == room && homeRoute == HomeRoute.TABS
                                                        ) {
                                                            model.chatFiles.report(ChatFileFeedback.Unavailable)
                                                        }
                                                    }
                                                },
                                                onOpenLocation = { entry ->
                                                    fileSelection.select {
                                                        val record = model.readForwardedRecord(homeNamespace, room, event)
                                                        val point = record?.entries?.firstOrNull { it.index == entry }
                                                            ?.content as? ForwardedRecordContent.Position
                                                        if (point != null && openChatRecord == event) {
                                                            viewChatLocation(homeNamespace, point.location)
                                                        }
                                                    }
                                                },
                                                onCopyText = { entry ->
                                                    fileSelection.select {
                                                        val record = model.readForwardedRecord(homeNamespace, room, event)
                                                        val content = record?.entries?.firstOrNull { it.index == entry }?.content
                                                        val text = when (content) {
                                                            is ForwardedRecordContent.Text -> content.body
                                                            is ForwardedRecordContent.Media -> content.caption
                                                            else -> null
                                                        }
                                                        if (!text.isNullOrBlank() && openChatRecord == event) {
                                                            copySecurityValue(text)
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                    filePreview?.takeUnless { filePreviewRedacted }?.let { preview ->
                                        val file = preview.file
                                        val format = preview.format
                                        val details = preview.reference.details
                                        val visual = details.visualMedia || format?.kind == ChatFileFormat.Kind.Image ||
                                            format?.kind == ChatFileFormat.Kind.AnimatedImage
                                        RinloFilePreview(
                                            sourceInfo = rememberOriginalSourceInfo(
                                                file = file,
                                                original = details.originalMedia && when (format?.kind) {
                                                    ChatFileFormat.Kind.Image, ChatFileFormat.Kind.AnimatedImage -> true
                                                    ChatFileFormat.Kind.Media -> details.isVideo
                                                    else -> false
                                                },
                                                video = format?.kind == ChatFileFormat.Kind.Media && details.isVideo,
                                            ),
                                            name = if (details.isRinloVoiceClip) stringResource(Res.string.chat_voice_title) else details.name,
                                            busy = format == null && !preview.failed,
                                            failed = preview.failed,
                                            text = format?.text,
                                            markdown = format?.kind == ChatFileFormat.Kind.Markdown,
                                            shortened = format?.shortened == true,
                                            pageCount = format?.pageCount ?: 0,
                                            renderPage = { pageNumber ->
                                                if (file != null && format != null) renderFilePage(file, format, pageNumber) else null
                                            },
                                            onBack = ::closeFilePreview,
                                            onRetry = { fileSelection.select { model.chatFiles.openPreview(preview.reference) } },
                                            onDownload = {
                                                fileSelection.cancel()
                                                chooseFileDestination(preview.reference)
                                            },
                                            progress = chatFileProgress?.takeIf {
                                                it.roomId == preview.reference.roomId && it.eventId == preview.reference.eventId &&
                                                    it.forwardedEntry == preview.reference.forwardedEntry
                                            },
                                            onExternal = if (file == null) null else {
                                                {
                                                    try {
                                                        fileSelection.cancel()
                                                        val request = model.chatFiles.externalViewer(preview)
                                                        if (request != null) startActivity(Intent.createChooser(request, null))
                                                        else model.chatFiles.report(ChatFileFeedback.Unavailable)
                                                    } catch (_: android.content.ActivityNotFoundException) {
                                                        model.chatFiles.report(ChatFileFeedback.NoViewer)
                                                    } catch (_: SecurityException) {
                                                        model.chatFiles.report(ChatFileFeedback.NoViewer)
                                                    }
                                                }
                                            },
                                            media = if (file != null) when (format?.kind) {
                                                ChatFileFormat.Kind.Media -> { onLongPress ->
                                                    if (details.mimeType.startsWith("audio/")) ChatVoiceAttachmentPreview(file, foreground, onLongPress)
                                                    else ChatPreviewMedia(file, details.name, onLongPress)
                                                }
                                                ChatFileFormat.Kind.Image, ChatFileFormat.Kind.AnimatedImage ->
                                                    { onLongPress -> ChatPreviewImage(file, details.name, onLongPress) }
                                                else -> null
                                            } else null,
                                            onForward = if (preview.reference.historyCopy) null else {
                                                { if (model.chatFiles.stageForward(preview.reference)) closeFilePreview() }
                                            },
                                            onSystemShare = {
                                                fileSelection.select { exportAttachment(preview.reference, source = preview) }
                                            },
                                            visualMedia = visual,
                                        )
                                    }
                                  }
                                }
                            }
                            }
                        }
                        ActivityPage.SAVED_ACCOUNTS -> RinloFrame(
                            title = stringResource(Res.string.account_switch_title),
                            onBack = { choosingSavedAccount = false },
                        ) { topPadding ->
                            AccountSwitchPage(
                                accounts = accountsForDisplay,
                                activeUserId = "",
                                busy = false,
                                onSwitch = model::chooseSavedAccount,
                                onAdd = { choosingSavedAccount = false },
                                topPadding = topPadding,
                                switchFailed = state.accountSwitchFailed,
                            )
                        }
                        ActivityPage.RECOVERY -> PasswordRecoveryScreen(
                            initialIdentifier = state.userId,
                            onBack = { recoveringPassword = false },
                            onStart = { identifier, method -> startPasswordRecovery(identifier, method, applicationContext) },
                            onComplete = ::completePasswordRecovery,
                        )
                        ActivityPage.SECOND_FACTOR -> SecondFactorScreen(
                            mode = state.secondFactor ?: LoginSecondFactor.Code,
                            trusted = state.trustedSecondFactor,
                            trustedRemainingMillis = model::trustedLoginRemainingMillis,
                            passwordInput = password,
                            codeInput = loginVerificationCode,
                            error = state.loginError,
                            restrictionReason = state.restrictionReason,
                            onPasswordInput = { password = it },
                            onCodeInput = { loginVerificationCode = it },
                            onSubmit = {
                                val code = loginVerificationCode.trim().toCharArray()
                                val replacementPassword = password.toCharArray()
                                clearFormSecrets()
                                if (state.trustedSecondFactor?.acceptsCode != false) {
                                    model.submitSecondFactor(code, replacementPassword)
                                } else {
                                    code.fill('\u0000')
                                    model.requestTrustedApproval(replacementPassword)
                                }
                            },
                            onUseTrustedDevice = {
                                loginVerificationCode = ""
                                model.showTrustedSecondFactor()
                            },
                            onCancel = {
                                clearFormSecrets()
                                model.cancelSecondFactor()
                            },
                        )
                        ActivityPage.LOGIN, ActivityPage.REGISTRATION -> LoginScreen(
                            userId = state.userId,
                            password = if (visiblePage == ActivityPage.REGISTRATION) signupPassword else password,
                            busy = state.phase == LoginPhase.Registering || state.phase == LoginPhase.SigningIn,
                            error = state.loginError,
                            restrictionReason = state.restrictionReason,
                            registration = visiblePage == ActivityPage.REGISTRATION,
                            registrationAvailable = savedAccounts.size < MAX_RINLO_ACCOUNTS_PER_DEVICE,
                            registrationNickname = state.registrationNickname,
                            signupEmail = state.signupEmail,
                            onSignupEmailChange = model::editSignupEmail,
                            onSignupEmailCodeChange = model::editSignupEmailCode,
                            onSendSignupEmailCode = model::sendSignupEmailCode,
                            onSignupTurnstileResult = model::finishSignupTurnstile,
                            reauthenticating = state.reauthenticating,
                            activeForeground = foreground,
                            accountLocked = state.reauthenticationAccount != null,
                            readingSavedPassword = readingSavedPassword,
                            savedPasswordIssue = savedPasswordIssue,
                            onUseSavedPassword = if (visiblePage == ActivityPage.LOGIN && passwordManager.available) {
                                ::chooseSavedPassword
                            } else null,
                            onForgotPassword = if (visiblePage == ActivityPage.LOGIN) {
                                {
                                    clearFormSecrets()
                                    recoveringPassword = true
                                }
                            } else null,
                            onCancelAccountAddition = if (state.addingAccount) model::cancelAccountAddition else null,
                            onChooseStoredAccount = if (visiblePage == ActivityPage.LOGIN && !state.addingAccount && savedAccounts.isNotEmpty()) {
                                { choosingSavedAccount = true }
                            } else null,
                            inviteCode = signupInviteCode,
                            onUserIdChange = model::editUserId,
                            onRegistrationNicknameChange = model::editRegistrationNickname,
                            onPasswordChange = {
                                if (visiblePage == ActivityPage.REGISTRATION) {
                                    signupPassword = it
                                    model.editSignupPassword(it)
                                } else {
                                    password = it
                                }
                            },
                            onInviteCodeChange = {
                                signupInviteCode = it
                                model.editSignupInvite(it)
                            },
                            onRegistrationChange = {
                                clearFormSecrets()
                                savedPasswordIssue = null
                                model.showRegistration(it)
                            },
                            onSubmit = {
                                if (state.entry == LoginEntry.Registration) {
                                    model.register(signupPassword.toCharArray(), signupInviteCode.trim().toCharArray())
                                } else {
                                    val submittedPassword = password.toCharArray()
                                    clearFormSecrets()
                                    model.login(submittedPassword)
                                }
                            },
                        )
                        ActivityPage.STATUS -> RinloFrame(
                            title = "",
                            actionLabel = diagnosticTitle,
                            onAction = {
                                clearFormSecrets()
                                diagnostics = true
                            },
                        ) { topPadding ->
                            if (state.phase != LoginPhase.Ready) SessionStatusScreen(state, model, topPadding)
                            RegistrationCompleteDialog(
                                account = state.registeredAccount?.let(::defaultServerIdentifierLabel),
                                rank = state.registrationRank,
                                onCopy = { state.registeredAccount?.let { copyAccount(it, accountLabel) } },
                                onContinue = model::dismissRegisteredAccount,
                                acknowledgementFailed = state.registrationAcknowledgementFailed,
                            )
                        }
                }
                }
                calls?.let { controller ->
                    key(controller) {
                        val account = homeNamespace
                        if (account != null) {
                            val callerImages = remember(account) {
                                AvatarImageSource(
                                    cached = { user, mxc -> model.cachedAvatarImage(account, user, mxc) },
                                    load = { user, mxc -> model.avatarImage(account, user, mxc) },
                                )
                            }
                            AvatarImageProvider(callerImages) { RinloCallHost(controller, appearance) }
                        }
                    }
                }
                // Outside the page animation, account panels, media viewers and call overlays.
                // A cold notification tap gets a blank loading surface until the audience is verified.
                if (foreground && (openingAnnouncement || activeAnnouncement != null)) {
                    val call = calls?.state?.collectAsStateWithLifecycle()?.value
                    key(call?.id, call?.showsMiniWindow) {
                        val visible = activeAnnouncement
                        if (openingAnnouncement) {
                            TopAnnouncementWindow(null, true, true, onClose = model::cancelOpeningAnnouncement)
                        } else if (visible != null && homeNamespace != null && state.phase == LoginPhase.Ready &&
                            model.ownsAnnouncement(homeNamespace, visible)
                        ) {
                            RoutedAnnouncementWindow(visible, appearance.webDestination) {
                                model.dismissAnnouncement(homeNamespace, visible.announcement)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun watchDebugPolicy() {
        // Keep this observer alive while a call or an automatic reply owns a background
        // service. Only a visible window needs to poll for the end of a suspension.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    DebugServices.refresh()
                    kotlinx.coroutines.delay(if (DebugServices.blocked) 20_000L else 45_000L)
                }
            }
        }
        lifecycleScope.launch {
            while (true) {
                kotlinx.coroutines.delay(60_000L)
                if (!updateOnly && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) DebugServices.refresh()
            }
        }
        lifecycleScope.launch {
            DebugServices.current.collect { policy ->
                if (policy.disabled && !updateOnly) enterUpdateOnly()
                else if (!policy.disabled && updateOnly && !isFinishing && !isDestroyed) {
                    // A new Activity creates a fresh SDK owner. Never replay the old intent,
                    // a call action, share, scanner result, draft or pending installer request.
                    viewModelStore.clear()
                    recreate()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (updateOnly) outState.putBoolean("rinlo.updateOnly", true)
    }

    private fun enterUpdateOnly(recreating: Boolean = false) {
        updateOnly = true
        pendingNativeSave?.fill('\u0000')
        pendingNativeSave = null
        notificationDestination.value = null
        updateNoticeOwner.value = null
        setIntent(Intent.makeMainActivity(componentName))
        // Release the session lease and its ViewModel-owned jobs immediately, including
        // for a stopped Activity. No logout, credential retirement or history deletion.
        if (!recreating) viewModelStore.clear()
        enableEdgeToEdge()
        val preferences = AppearancePreferences(this)
        setContent { DebugUpdateOnly(preferences) }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (!updateOnly && !DebugServices.blocked) model.markSocialInteraction()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (updateOnly || DebugServices.blocked) {
            DebugServices.refresh()
            return
        }
        if (intent.action == Intent.ACTION_VIEW) {
            receivePostLink(intent)
            return
        }
        val login = model.state.value
        if (intent.isStaleAccountNotice(login.ownerNamespace.takeIf { login.phase == LoginPhase.Ready })) return
        setIntent(intent)
        readNotificationIntent(intent)
        captureShare(intent)
        if (notificationDestination.value != null || shareIntentFiles.value != null) postInbox.clearPending()
    }

    private fun captureShare(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        setIntent(Intent.makeMainActivity(componentName))
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val request = model.chatFiles.inbox.capture(intent) ?: return
        if (!shareIntentFiles.compareAndSet(null, request)) {
            android.widget.Toast.makeText(this, R.string.chat_file_unavailable_native, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun receivePostLink(intent: Intent) {
        val login = model.state.value
        postInbox.capture(intent, login, login.ownerNamespace?.let(model::trustedApprovalOwner)?.identity)
    }

    private fun readNotificationIntent(intent: Intent?) {
        if (intent?.action == AnnouncementReminders.OPEN) {
            notificationDestination.value = null
            updateNoticeOwner.value = null
            postInbox.clearPending()
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0)
                intent.identifier?.takeIf { it.length == 43 }?.let(model::openAnnouncement)
            setIntent(Intent.makeMainActivity(componentName))
            return
        }
        if (UpdateDownloadNotice.consumeOpen(intent)) {
            notificationDestination.value = null
            updateNoticeOwner.value = model.state.value.ownerNamespace
            postInbox.clearPending()
            setIntent(Intent.makeMainActivity(componentName))
            return
        }
        updateNoticeOwner.value = null
        RinloCallService.handleIntent(intent)
        notificationDestination.value = intent?.noticeDestination()
    }

    private fun consumeNotice(target: NoticeDestination) {
        // Retire the entire consumed notification, including account and destination extras.
        // Restoring the launcher intent also gives a recreated Activity its normal entry point.
        if (notificationDestination.compareAndSet(target, null)) setIntent(Intent.makeMainActivity(componentName))
    }

    private fun copyAccount(accountId: String, label: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, defaultServerIdentifierLabel(accountId)))
    }

    private fun copySecurityValue(value: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText("Rinlo", value)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        clipboard.setPrimaryClip(clip)
    }
}

private fun LoginPhase.loadingStatus() = when (this) {
    LoginPhase.CheckingStorage -> Res.string.host_checking_storage
    LoginPhase.Restoring -> Res.string.host_restoring
    LoginPhase.StartingSync -> Res.string.host_starting_sync
    LoginPhase.SigningIn -> Res.string.host_signing_in
    LoginPhase.SigningOut -> Res.string.account_signing_out
    LoginPhase.SwitchingAccount -> Res.string.account_switch_working
    LoginPhase.SignIn, LoginPhase.Registering, LoginPhase.Ready,
    LoginPhase.SyncFailed, LoginPhase.RestoreFailed, LoginPhase.StorageFailed -> null
}

@Composable
private fun SessionStatusScreen(state: LoginUiState, model: LoginViewModel, topPadding: Dp) {
    val (title, detail) = when (state.phase) {
        LoginPhase.SyncFailed -> Res.string.host_sync_failed to Res.string.host_sync_hint
        LoginPhase.RestoreFailed -> Res.string.host_restore_failed to Res.string.host_restore_failed_hint
        LoginPhase.StorageFailed -> Res.string.host_storage_failed to Res.string.host_storage_failed_hint
        else -> return
    }
    SessionScreen(
        title = stringResource(title),
        detail = stringResource(detail),
        busy = false,
        accountLabel = null,
        issue = when {
            state.issue == LoginHostIssue.OwnerBusy -> stringResource(Res.string.host_owner_busy)
            else -> null
        },
        actionLabel = when {
            state.phase == LoginPhase.SyncFailed -> stringResource(Res.string.host_retry_sync)
            else -> stringResource(Res.string.host_retry)
        },
        onAction = model::retry,
        topPadding = topPadding,
    )
}

data class PreflightUiState(
    val report: SdkPreflightReport? = null,
    val checking: Boolean = true,
    val refreshing: Boolean = false,
)

@Composable
private fun PreflightContent(
    state: PreflightUiState,
    onRetry: () -> Unit,
    topPadding: Dp,
    diagnostics: io.github.kangqiovo.rinlo.ui.DeviceDiagnostics,
) {
    val report = state.report
    val status = when {
        state.checking -> stringResource(Res.string.host_crypto_checking)
        report != null && report.nativeCryptoVerified && report.repositoryRoundTripVerified &&
            report.wrongKeyRejected && report.plaintextAbsent -> stringResource(Res.string.host_checks_passed)
        else -> stringResource(Res.string.host_checks_failed)
    }
    val details = if (report != null) {
        listOf(
            stringResource(Res.string.host_native_crypto, checkResult(report.nativeCryptoVerified)),
            stringResource(Res.string.host_repository, checkResult(report.repositoryRoundTripVerified)),
            stringResource(Res.string.host_wrong_key, checkResult(report.wrongKeyRejected)),
            stringResource(Res.string.host_plaintext, checkResult(report.plaintextAbsent)),
            stringResource(if (report.recoveredPreviousRun) Res.string.host_recovered else Res.string.host_created),
            stringResource(Res.string.host_runs, report.successfulRuns),
        )
    } else if (state.checking) emptyList()
    else listOf(stringResource(Res.string.host_diagnostics_failed))
    RinloApp(status, details, state.checking, onRetry, topPadding, state.refreshing, diagnostics)
}

@Composable
private fun checkResult(passed: Boolean) = stringResource(
    if (passed) Res.string.host_passed else Res.string.host_failed,
)

/** The view model keeps one check alive across rotation, with no secret in UI state. */
class PreflightViewModel(application: Application) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow(PreflightUiState())
    val state = mutableState.asStateFlow()
    private var running = false

    init { check() }

    fun check(manual: Boolean = false) {
        if (running) return
        running = true
        mutableState.value = PreflightUiState(refreshing = manual)
        viewModelScope.launch {
            try {
                val report = withContext(Dispatchers.IO) {
                    val context = getApplication<Application>()
                    val key = AndroidStoreKeyProvider(context).getOrCreate()
                    try {
                        AndroidSdkPreflight(context).run(key)
                    } finally {
                        key.fill(0)
                    }
                }
                mutableState.value = PreflightUiState(report, checking = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = PreflightUiState(checking = false)
            } catch (_: LinkageError) {
                mutableState.value = PreflightUiState(checking = false)
            } finally {
                running = false
            }
        }
    }
}
