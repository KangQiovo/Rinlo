package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.chat.ReportCategory
import io.github.kangqiovo.rinlo.chat.ReportOutcome
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalViewConfiguration
import kotlin.time.TimeSource
import kotlin.time.TimeMark
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.ChatHistoryFilter
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.ChatStorageActions
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.github.kangqiovo.rinlo.chat.DirectChatUiState
import io.github.kangqiovo.rinlo.chat.RoomDirectory
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import androidx.compose.runtime.collectAsState
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.DirectRoomOption
import io.github.kangqiovo.rinlo.chat.DirectTimeline
import io.github.kangqiovo.rinlo.chat.GroupDirectory
import io.github.kangqiovo.rinlo.chat.GroupInboxSnapshot
import io.github.kangqiovo.rinlo.chat.GroupRole
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.chat.GroupSettingsAction
import io.github.kangqiovo.rinlo.admin.AdminAccountFilter
import io.github.kangqiovo.rinlo.admin.AdminSection
import io.github.kangqiovo.rinlo.chat.MessageRecallEntry
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import io.github.kangqiovo.rinlo.chat.MergedForwardResult
import io.github.kangqiovo.rinlo.chat.MomentsMediaLink
import io.github.kangqiovo.rinlo.session.normalizeContactIdentifier
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal enum class HomeTab(val titleRes: StringResource, val icon: ImageVector) {
    MESSAGES(Res.string.tab_messages, messageNavigationIcon),
    CONTACTS(Res.string.tab_contacts, contactsNavigationIcon),
    MOMENTS(Res.string.moments_title, momentsNavigationIcon),
    PROFILE(Res.string.tab_profile, profileNavigationIcon),
}

enum class HomeRoute {
    TABS, ADD_CONTACT, CONTACT_REQUESTS, APPEARANCE, EDIT_NICKNAME, EDIT_AVATAR, VERIFIED_EMAIL, DEVICES, AUTHENTICATOR, TRUSTED_APPROVAL, ABOUT,
    APP_CREDITS, APP_PRIVACY, APP_AUTHOR, APP_UPDATES, PERMISSIONS, NOTIFICATIONS, MOMENTS, PROFILE_DETAILS, AI_SETTINGS, CREATE_GROUP, GROUP_MEMBERS,
    SHARE_TARGETS, CHAT_CAMERA, CHAT_LOCATION, CHAT_VOICE, ADMIN, ADMIN_SECTION, ACCOUNT_SWITCHER, APP_UPDATE_HISTORY, CHAT_SETTINGS, PRIVACY_SETTINGS,
    CONTACT_UPDATES, CHAT_STORAGE_LOCAL, CHAT_STORAGE_CLOUD, CHAT_MIGRATION, OTHER_SETTINGS;

    val isChatStorage get() = this == CHAT_STORAGE_LOCAL || this == CHAT_STORAGE_CLOUD || this == CHAT_MIGRATION

    val isUpdatePage get() = this == APP_UPDATES || this == APP_UPDATE_HISTORY

    fun parent(): HomeRoute = when (this) {
        APP_UPDATE_HISTORY -> APP_UPDATES
        APP_CREDITS, APP_PRIVACY, APP_AUTHOR, APP_UPDATES -> ABOUT
        AUTHENTICATOR, TRUSTED_APPROVAL -> DEVICES
        ADMIN_SECTION -> ADMIN
        CHAT_STORAGE_LOCAL, CHAT_STORAGE_CLOUD, CHAT_MIGRATION -> CHAT_SETTINGS
        NOTIFICATIONS -> PERMISSIONS
        EDIT_NICKNAME, EDIT_AVATAR, VERIFIED_EMAIL, DEVICES, ACCOUNT_SWITCHER -> PROFILE_DETAILS
        else -> TABS
    }
}

enum class NicknameIssue { Invalid, Reserved, LoadUnavailable, SaveUnavailable }

data class NicknameProfile(
    val value: String? = null,
    val loaded: Boolean = false,
    val pending: String? = null,
    val saving: Boolean = false,
    val issue: NicknameIssue? = null,
)

/** Only retain user edits. A clean field always reads the latest server value. */
private class NicknameDraft {
    private var original: String? = null
    var text by mutableStateOf<String?>(null)
        private set
    var submittedFrom by mutableStateOf<NicknameProfile?>(null)

    fun edit(input: String, current: String) {
        submittedFrom = null
        val baseline = original ?: current
        text = input.takeUnless { it == baseline || it == current }
        original = baseline.takeIf { text != null }
    }
}

private data class MessengerPage(
    val route: HomeRoute,
    val tab: HomeTab? = null,
    val roomId: String? = null,
    val momentsRoute: MomentsRoute? = null,
    val momentsDepth: Int = 0,
    val contextRoomId: String? = null,
    val adminSection: AdminSection? = null,
    val shareRequestId: Long? = null,
    val visit: Any? = null,
)

enum class HomeNotificationDestination { MESSAGES, MOMENTS, CONTACTS, ADMIN_APPEALS }

data class MomentsHome(
    val state: MomentsUiState,
    val action: (MomentsAction) -> Unit,
    val loadImage: suspend (id: String, preview: Boolean) -> ImageBitmap?,
    val mediaPreview: (@Composable (MomentsMediaReference) -> Unit)? = null,
    val onExternalShare: (suspend (MomentsRoute.Photo) -> Boolean)? = null,
    val onSharePost: MomentsPostShare? = null,
    val locate: MomentsLocationLookup? = null,
    val loadBanner: (suspend (MomentsMediaReference) -> ByteArray?)? = null,
    /** Returns the final post count, or null if the feed changed or loading failed. */
    val loadFeedEnd: (suspend () -> Int?)? = null,
)

@Composable
fun MessengerHome(
    chat: DirectChatUiState,
    ownId: String,
    route: HomeRoute,
    onRouteChange: (HomeRoute) -> Unit,
    onOpenRoom: (String) -> Unit,
    onCloseRoom: () -> Unit,
    onRequestContact: (String) -> Unit,
    onAcceptContact: (String) -> Unit,
    onDeclineContact: (String) -> Unit,
    onSend: suspend (String, String, String?, Boolean) -> Boolean,
    composerToolsExpanded: Boolean = false,
    onComposerToolsChange: (String, Boolean) -> Unit = { _, _ -> },
    onRecallMessage: ((String, String) -> Unit)? = null,
    onReportMessage: (suspend (String, String, ReportCategory) -> ReportOutcome)? = null,
    selectedMessageTimes: Map<String, Long> = emptyMap(),
    onMessageSelectionChange: ((String, Map<String, Long>) -> Unit)? = null,
    observeMessageRecallSelection: ((String, Set<String>) -> Flow<List<MessageRecallEntry>>)? = null,
    onRecallSelectedMessages: (suspend (String, Set<String>) -> List<MessageRecallEntry>)? = null,
    onMoveHistory: (String, DirectHistoryAction) -> Unit,
    onTimelineViewport: (String, Boolean) -> Unit,
    onDismissError: () -> Unit,
    onDiagnostics: () -> Unit,
    onCopyAccount: (String) -> Unit,
    onAppearanceChange: (RinloAppearance) -> Unit,
    wallpaperAvailable: Boolean,
    language: RinloLanguage = RinloLanguage.SYSTEM,
    onLanguageChange: ((RinloLanguage) -> Unit)? = null,
    nickname: NicknameProfile = NicknameProfile(),
    onRefreshNickname: (() -> Unit)? = null,
    onSaveNickname: ((String) -> Unit)? = null,
    avatar: AvatarProfile = AvatarProfile(),
    onChooseAvatar: (() -> Unit)? = null,
    onRemoveAvatar: (() -> Unit)? = null,
    onRefreshAvatar: (() -> Unit)? = null,
    onRefreshInvitation: (suspend (DirectRoom) -> DirectRoom)? = null,
    verifiedEmailActions: VerifiedEmailActions? = null,
    devices: DeviceManagementState = DeviceManagementState(),
    devicePassword: String = "",
    onDevicePasswordChange: (String) -> Unit = {},
    onRefreshDevices: ((Boolean) -> Unit)? = null,
    onRevokeDevice: ((String, CharArray) -> Unit)? = null,
    onDismissRevokeIssue: () -> Unit = {},
    aboutInfo: RinloAppInfo? = null,
    aboutLogo: @Composable () -> Unit = {},
    appUpdates: AppUpdates? = null,
    authenticatorActions: AuthenticatorActions? = null,
    authenticatorClearEntryGeneration: Int = 0,
    activeForeground: Boolean = false,
    onTypingActivity: (String, Boolean) -> Unit = { _, _ -> },
    onSetRoomOption: ((String, DirectRoomOption, Boolean) -> Unit)? = null,
    onStartCall: ((room: DirectRoom, video: Boolean) -> Unit)? = null,
    onRead: (String, String) -> Unit = { _, _ -> },
    onSignOut: (() -> Unit)? = null,
    signOutFailed: Boolean = false,
    currentDeviceSecurity: (@Composable () -> Unit)? = null,
    trustedApprovalSettings: (@Composable () -> Unit)? = null,
    onPendingApproval: (() -> Unit)? = null,
    administration: RinloAdmin? = null,
    switchableAccounts: List<SwitchableAccount> = emptyList(),
    onSelectSavedAccount: ((String) -> Unit)? = null,
    onAddStoredAccount: (() -> Unit)? = null,
    accountSwitchFailed: Boolean = false,
    moments: MomentsHome? = null,
    presence: RinloPresenceActions? = null,
    noticeCounts: RinloNoticeCounts = RinloNoticeCounts(),
    notificationActions: RinloNoticeActions? = null,
    permissionActions: RinloPermissionActions? = null,
    notificationDestination: HomeNotificationDestination? = null,
    openAppealNotice: suspend () -> Boolean = { false },
    appealNoticeKey: String? = null,
    notificationRoomId: String? = null,
    notificationActivity: MomentsActivity? = null,
    onNotificationDestinationConsumed: () -> Unit = {},
    onContactsNoticeVisibility: (Boolean) -> Unit = {},
    onChooseChatImage: ((String) -> Unit)? = null,
    onOpenChatCamera: ((String) -> Unit)? = null,
    chatCamera: ChatCameraUiState? = null,
    onCaptureChatPhoto: () -> Unit = {},
    onSendChatPhoto: () -> Unit = {},
    onCloseChatCamera: () -> Unit = {},
    onOpenChatLocation: ((String) -> Unit)? = null,
    chatLocation: ChatLocationActions? = null,
    onViewChatLocation: ((DirectLocation) -> Unit)? = null,
    onReceiveChatImage: ((String, String) -> Unit)? = null,
    onOpenChatVoice: ((String) -> Unit)? = null,
    chatVoice: ChatVoiceUiState? = null,
    inlineVoice: Pair<String, ChatVoicePlayback>? = null,
    voiceTranscripts: ChatVoiceTranscripts? = null,
    chatVoiceActions: ChatVoiceActions? = null,
    onCloseChatVoice: () -> Unit = {},
    draftChatImage: suspend (String, Long) -> ByteArray? = { _, _ -> null },
    onClearChatImage: (String) -> Unit = {},
    loadChatImage: suspend (String, String, Boolean) -> ByteArray? = { _, _, _ -> null },
    onForwardChatMessage: (suspend (String, String, String, String) -> MessageForwardResult)? = null,
    onForwardMergedMessages: (suspend (String, String, List<String>, String) -> MergedForwardResult)? = null,
    onOpenForwardedRecord: ((roomId: String, eventId: String) -> Unit)? = null,
    onExportChatImage: ((roomId: String, eventId: String, external: Boolean) -> Unit)? = null,
    modalContent: @Composable (chatPhotoViewerVisible: Boolean) -> Unit = {},
    aiSettings: AiSettingsUiState? = null,
    onAiSettings: (AiSettingsAction) -> Unit = {},
    chatAiAccessory: (@Composable (String, (String) -> Unit) -> Unit)? = null,
    chatShareTargets: ChatShareTargetsUiState? = null,
    onConfirmChatShare: (Set<String>) -> Unit = {},
    onCancelChatShare: () -> Unit = {},
    onChooseChatFile: ((String) -> Unit)? = null,
    onChooseChatVideo: ((String) -> Unit)? = null,
    chatFileDraft: ChatFileDraftUiState? = null,
    onReviewChatMedia: ((String, Long) -> Unit)? = null,
    loadInlineFile: suspend (InlineFileRequest) -> ByteArray? = { null },
    coverKey: ChatCoverKey = { _, _, _, _ -> null },
    chatFileProgress: ChatFileProgressUiState? = null,
    chatAttachmentUploads: Map<String, ChatFileProgressUiState> = emptyMap(),
    onQueuedChatAttachmentAction: ((String, String, ChatAttachmentQueueAction) -> Unit)? = null,
    onClearChatFile: (String) -> Unit = {},
    onOpenChatFile: ((roomId: String, eventId: String, action: ChatFileAction) -> Unit)? = null,
    onCreateGroup: ((String, Set<String>) -> Unit)? = null,
    groupRoster: GroupRoster? = null,
    onChangeGroup: ((String, GroupSettingsAction) -> Unit)? = null,
    conversationStyles: ConversationStyles? = null,
    changeLocalHistory: (suspend (roomId: String, restore: Boolean) -> Boolean)? = null,
    onOpenGroupMembers: ((String) -> Unit)? = null,
    onPickGroupAvatar: ((String) -> Unit)? = null,
    onRemoveGroupAvatar: ((String) -> Unit)? = null,
    unreadChatRooms: Map<String, Int> = emptyMap(),
    searchLocalChatHistory: ((roomId: String, query: String, after: String?) -> Flow<ChatHistorySearchPage>)? = null,
    accountDeletion: AccountDeletionActions? = null,
    chatTextDrafts: MutableMap<String, String>? = null,
    chatReadingSession: ChatReadingSession? = null,
    agent: RinloAgent? = null,
    agentLanding: AgentLanding? = null,
    consumeAgentLanding: (AgentLanding) -> Unit = {},
    harness: HarnessAccount? = null,
    historyPromptCurrent: (() -> Boolean)? = null,
    onRestoreChatHistory: (() -> Unit)? = null,
    onRestoreHistoryPhrase: (() -> Unit)? = null,
    chatAiDrafts: MutableMap<String, Boolean>? = null,
    onCopyChatText: ((String) -> Unit)? = null,
    onSendAiDraft: (suspend (String, String, String?, Boolean) -> Boolean)? = null,
    onSendNotoEmoji: (suspend (roomId: String, code: String, replyTo: String?, animated: Boolean) -> Boolean)? = null,
    loadNotoEmoji: (suspend (String) -> ByteArray?)? = null,
    groupCalls: GroupCallAccess? = null,
    groupDirectory: GroupDirectory? = null,
    contactDiscovery: io.github.kangqiovo.rinlo.chat.ContactDiscovery? = null,
    groupModeration: io.github.kangqiovo.rinlo.chat.GroupModeration? = null,
    onUploadGroupDocument: (suspend (String, Long) -> Boolean)? = null,
    historyLookup: ChatHistoryLookup? = null,
    chatStorage: ChatStorageActions? = null,
    contactUpdates: List<ContactUpdate> = emptyList(),
    onReadContactUpdates: (Set<String>) -> Unit = {},
    onRemoveContact: ((String, String) -> Unit)? = null,
    notificationContactUpdateId: String? = null,
    onRequestSelfChat: ((String) -> Unit)? = null,
    contactCards: ChatContactCards? = null,
    profileCards: ProfileCardSharing? = null,
    notificationGroupReviews: Boolean = false,
    onGroupReviewsViewed: (GroupInboxSnapshot) -> Unit = {},
    onVisibleEncryptedPreviews: ((source: Any, roomIds: Set<String>) -> Unit)? = null,
    inboxBanners: List<ManagedAnnouncement> = emptyList(),
) {
    val features = LocalMemberFeatures.current
    val tabs = remember(features.chat, features.moments) { features.homeTabs() }
    var selectedTab by rememberSaveable(ownId) { mutableStateOf(tabs.first()) }
    val tab = selectedTab.takeIf { it in tabs } ?: tabs.first()
    if (tab != selectedTab) SideEffect { selectedTab = tab }
    // Resolve revoked destinations before composing either bar or pane. An outgoing
    // transition must not retain the previous room, even for a single frame.
    val requestedRoute = route
    val allowed = features.allows(requestedRoute, moments?.state?.route)
    val route = if (allowed) requestedRoute else HomeRoute.TABS
    if (!allowed) LaunchedEffect(ownId, requestedRoute) {
        onRouteChange(HomeRoute.TABS)
    }
    val groupCalls = groupCalls.takeIf { features.canCall }
    val archivedSearch = rememberArchiveSearch(chatStorage.takeIf { features.chat }, activeForeground)
    val legacyEmail = rememberLegacyEmailCheck(ownId, verifiedEmailActions, route, activeForeground)
    val roomId = chat.selectedRoomId.takeIf { features.chat }
    val rooms = chat.rooms
    val room = rememberRoom(rooms, roomId)
    val readingSession = chatReadingSession ?: remember(ownId) { ChatReadingSession() }
    // Rebuild only a cleared room's timeline, including its local image viewer and selection
    // dialogs. The draft and upload queues live outside this subtree and remain untouched.
    val historyRevisions = remember(ownId) { mutableStateMapOf<String, Int>() }
    val reading = remember(readingSession, roomId, room?.archivedThrough, roomId?.let { historyRevisions[it] }) {
        roomId?.let { id ->
            readingSession.selected?.takeIf { it.id == id && it.archivedThrough == room?.archivedThrough }
                ?: ReadingRoom(id, room?.archivedThrough)
        }
    }
    SideEffect { readingSession.selected = reading }
    val archivedRoom = room?.takeIf { it.membership == DirectMembership.ARCHIVED }
    var chatPhotoViewerRoom by remember(ownId) { mutableStateOf<String?>(null) }
    var chooseCall by remember(ownId, roomId, route, room?.membership, activeForeground, features.canCall) { mutableStateOf(false) }
    var groupSetup by remember(ownId, roomId, route, room?.membership, activeForeground, features.canCall) { mutableStateOf<Boolean?>(null) }
    val canCall = features.canCall && activeForeground && route == HomeRoute.TABS && room?.membership == DirectMembership.JOINED &&
        !room.isSelf && (if (room.group == null) onStartCall != null else groupCalls != null)
    var showRoomOptions by remember(ownId, roomId, room?.membership, route) { mutableStateOf(false) }
    var previewGroup by remember(ownId, roomId, groupDirectory, room?.membership, route, activeForeground) {
        mutableStateOf(false)
    }
    val openMembers: (() -> Unit)? = if (room?.group != null && room.membership == DirectMembership.JOINED &&
        onOpenGroupMembers != null) {
        {
            previewGroup = false
            onOpenGroupMembers(room.id)
            onRouteChange(HomeRoute.GROUP_MEMBERS)
        }
    } else null
    val coverPicker = remember(ownId, roomId, room?.membership, route) { mutableStateOf(false) }
    val coverPickerVisibility: (Boolean) -> Unit = remember(coverPicker) { { coverPicker.value = it } }
    var choosingSource by rememberSaveable(ownId, route) { mutableStateOf(false) }
    var scanningFriend by remember(ownId, route) { mutableStateOf(false) }
    var myFriendCard by remember(ownId, route) { mutableStateOf(false) }
    var scannedFriend by remember(ownId, route) { mutableStateOf<String?>(null) }
    val searchHistory: ((String, ChatHistoryQuery, String?) -> Flow<ChatHistorySearchPage>)? =
        historyLookup?.search ?: searchLocalChatHistory?.let { local ->
            { id, query, cursor -> local(id, query.text, cursor) }
        }
    var historySearchOpen by remember(ownId, roomId, route, room?.membership) { mutableStateOf(false) }
    val historySearch = remember(ownId, roomId, route, room?.membership) { ChatSearchNavigation() }
    var groupVisit by remember(ownId, roomId, route, room?.membership, activeForeground) {
        mutableStateOf<GroupHistoryVisit?>(null)
    }
    val inboxLookup = historyLookup?.inbox
    val inboxVisit = remember(ownId, route, tab, features.chat, activeForeground, inboxLookup != null) {
        mutableStateOf(false)
    }
    var inboxSearch by inboxVisit
    var archivedHit by remember(ownId, roomId, room?.archivedThrough, route, activeForeground) {
        mutableStateOf<InboxSelection?>(null)
    }
    LaunchedEffect(activeForeground) {
        if (!activeForeground) {
            if (!coverPicker.value) showRoomOptions = false
            // The document picker temporarily backgrounds the Activity. The panel is already
            // hidden when inactive, and changing accounts, rooms or membership discards it.
            if (room?.group == null || historySearch.initial.filter != io.github.kangqiovo.rinlo.chat.ChatHistoryFilter.FILE)
                historySearchOpen = false
        }
    }
    val selfRoom = remember(rooms) { rooms.firstOrNull(DirectRoom::isSelf) }
    val ownLabel = nickname.value?.takeIf(String::isNotBlank)
        ?: selfRoom?.label?.takeIf { label ->
            label.isNotBlank() && label != ownId && label != ownId.removePrefix("@").substringBefore(':')
        }
        ?: stringResource(Res.string.home_message_yourself)
    val page = when {
        route == HomeRoute.MOMENTS -> MessengerPage(
            route, momentsRoute = moments?.state?.route?.navigationIdentity(), momentsDepth = moments?.state?.navigationDepth ?: 0,
        )
        route == HomeRoute.GROUP_MEMBERS -> MessengerPage(route, contextRoomId = roomId)
        route == HomeRoute.CHAT_LOCATION -> MessengerPage(
            route, contextRoomId = roomId, visit = remember(ownId, roomId) { Any() },
        )
        route == HomeRoute.SHARE_TARGETS -> {
            // Clearing the request can precede the navigation event by one frame.
            val requestId = rememberExitValue(ownId, chatShareTargets?.requestId)
            MessengerPage(route, shareRequestId = requestId, visit = remember(ownId, requestId) { Any() })
        }
        route == HomeRoute.ADMIN_SECTION -> MessengerPage(route, adminSection = administration?.state?.section)
        route != HomeRoute.TABS -> MessengerPage(route)
        roomId != null -> MessengerPage(HomeRoute.TABS, roomId = roomId)
        else -> MessengerPage(route, tab = tab)
    }
    val tabState = rememberSaveableStateHolder()
    val chatSettingsList = key(ownId) { rememberLazyListState() }
    if (route.isChatStorage && (chatStorage == null || route == HomeRoute.CHAT_MIGRATION && chatStorage.migration == null)) {
        LaunchedEffect(ownId, route) { onRouteChange(HomeRoute.CHAT_SETTINGS) }
    }
    val momentsPages = rememberSaveableStateHolder()
    // Retain the list position across visits, but drop the search text together with
    // its results. Otherwise a private history query becomes a room-name filter on resume.
    val messagesListState = key(ownId) { rememberRoomListState(inboxVisit) }
    val contactsListState = key(ownId) { rememberRoomListState() }
    // AnimatedContent disposes departing tabs. Keep the lazy row projections beside
    // their scroll states so revisiting a tab never sorts or groups unchanged rooms.
    var revealHidden by remember(ownId) { mutableStateOf(false) }
    // A roster heartbeat, mute change or ticking timer must not invalidate every inbox row.
    val callStarts = if (groupCalls == null) emptyMap() else key(ownId, groupCalls.banners) {
        remember(groupCalls.banners) {
            groupCalls.banners.map { active -> active.mapValues { it.value.announcedAt } }.distinctUntilChanged()
        }.collectAsState(initial = groupCalls.banners.value.mapValues { it.value.announcedAt }).value
    }
    val messages = remember(rooms, messagesListState, ownLabel, conversationStyles, revealHidden, callStarts) {
        MessageRows(rooms, messagesListState, ownLabel, conversationStyles, revealHidden, callStarts)
    }
    // The animated list leaves composition on narrow screens. Keep exactly one search
    // and recall subscription alive while reading a hit, and forget both on exit.
    val inboxHistory = if (inboxSearch && inboxLookup != null && activeForeground && features.chat &&
        route == HomeRoute.TABS && tab == HomeTab.MESSAGES) key(ownId) {
        rememberInboxHistory(messages.searchable, messagesListState.query, historyRevisions, inboxLookup, historyLookup?.recalls)
    } else null
    // Room selection is asynchronous. A new query, retry or history cutoff creates
    // a new viewport. A later page of the same scan keeps the pending navigation.
    var selectedHit by remember(inboxHistory?.viewport) { mutableStateOf<InboxSelection?>(null) }
    LaunchedEffect(selectedHit, roomId, room?.membership) {
        val selection = selectedHit ?: return@LaunchedEffect
        if (roomId != selection.hit.roomId) return@LaunchedEffect
        selectedHit = null
        // A recall can arrive after the tap and before the room opens.
        if (inboxHistory?.canOpen(selection) != true) return@LaunchedEffect
        if (archivedRoom != null) {
            archivedHit = selection
            return@LaunchedEffect
        }
        if (room?.membership != DirectMembership.JOINED) return@LaunchedEffect
        historySearchOpen = false
        historySearch.exit()
        val message = selection.hit.message
        if (message.eventId?.startsWith("history:") == true && room.group != null) {
            groupVisit = GroupHistoryVisit(message.eventId, selection.query, selection.hit.source)
        } else {
            groupVisit = null
            historySearch.select(message, selection.query, chat.timeline) { onMoveHistory(roomId, it) }
        }
    }
    LaunchedEffect(roomId, route, tab) {
        if (roomId != null || route != HomeRoute.TABS || tab != HomeTab.MESSAGES) revealHidden = false
    }
    val contacts = remember(rooms, contactsListState, ownLabel, conversationStyles) {
        ContactRows(rooms, contactsListState, ownLabel, conversationStyles)
    }
    val drafts = chatTextDrafts ?: remember(ownId) { mutableStateMapOf<String, String>() }
    val aiDrafts = chatAiDrafts ?: remember(ownId) { mutableStateMapOf<String, Boolean>() }
    // Outside the animated content so a width-class or configuration change keeps this visit.
    // Changing account or leaving the editor (including system back) discards the draft.
    val nicknameDraft = retain(ownId, route == HomeRoute.EDIT_NICKNAME) { NicknameDraft() }
    val creatingGroup = route == HomeRoute.CREATE_GROUP
    val groupDraft = retain(ownId, creatingGroup) {
        GroupCreationDraft(room?.takeIf { creatingGroup && it.group == null && !it.isSelf &&
            it.membership == DirectMembership.JOINED }?.peerId)
    }
    var sendingRoom by remember { mutableStateOf<String?>(null) }
    var showContactActions by remember(ownId) { mutableStateOf(false) }
    var addingGroup by remember(ownId, groupDirectory, route, tab) { mutableStateOf(false) }
    var reviewingGroup by remember(ownId, groupDirectory, route, tab) { mutableStateOf<String?>(null) }
    var requestedGroupTab by remember(ownId) { mutableStateOf<Boolean?>(null) }
    var requestVisit by remember(ownId) { mutableStateOf(0L) }
    var requestedUpdate by remember(ownId) { mutableStateOf<String?>(null) }
    val colors = LocalRinloColors.current
    val appearance = LocalRinloAppearance.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val closeInboxSearch: () -> Unit = {
        inboxSearch = false
        messagesListState.query = ""
        selectedHit = null
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
    ChatSearchBack(inboxSearch && activeForeground && roomId == null, closeInboxSearch)
    var contactGroup by remember(ownId, features.chat, route, activeForeground) { mutableStateOf<String?>(null) }
    val openRoom: (String) -> Unit = { id ->
        focus.clearFocus(force = true)
        keyboard?.hide()
        if (features.chat) onOpenRoom(id)
        else rooms.firstOrNull { it.id == id }?.let { contact ->
            when {
                contact.membership == DirectMembership.INVITED -> onRouteChange(HomeRoute.CONTACT_REQUESTS)
                contact.group != null -> contactGroup = id
                else -> moments?.action?.invoke(MomentsAction.Open(MomentsRoute.Profile(
                    if (contact.isSelf) ownId else contact.peerId,
                )))
            }
        }
    }
    val addContact: () -> Unit = {
        focus.clearFocus(force = true)
        keyboard?.hide()
        if (roomId != null) onCloseRoom()
        onRouteChange(HomeRoute.ADD_CONTACT)
    }
    val createGroup: () -> Unit = {
        focus.clearFocus(force = true)
        keyboard?.hide()
        if (roomId != null) onCloseRoom()
        onRouteChange(HomeRoute.CREATE_GROUP)
    }

    LaunchedEffect(roomId) {
        if (roomId != null && route in setOf(HomeRoute.ADD_CONTACT, HomeRoute.CONTACT_REQUESTS, HomeRoute.CONTACT_UPDATES)) {
            onRouteChange(HomeRoute.TABS)
            selectedTab = HomeTab.CONTACTS
        }
    }
    LaunchedEffect(archivedRoom?.id, route) {
        val archived = archivedRoom ?: return@LaunchedEffect
        showRoomOptions = false
        if (selectedMessageTimes.isNotEmpty()) onMessageSelectionChange?.invoke(archived.id, emptyMap())
        if (composerToolsExpanded) onComposerToolsChange(archived.id, false)
        when (route) {
            HomeRoute.CHAT_CAMERA, HomeRoute.CHAT_LOCATION, HomeRoute.CHAT_VOICE -> onRouteChange(HomeRoute.TABS)
            HomeRoute.SHARE_TARGETS -> {
                if (chatShareTargets?.forwarding == true && !chatShareTargets.sending) onCancelChatShare()
            }
            else -> Unit
        }
    }
    LaunchedEffect(route) {
        if (route == HomeRoute.DEVICES) onRefreshDevices?.invoke(false)
    }
    LaunchedEffect(page) {
        if (page.tab == HomeTab.PROFILE || page.route == HomeRoute.EDIT_AVATAR) onRefreshAvatar?.invoke()
    }
    // A moderation reset can happen while the same profile screen remains in the background.
    LaunchedEffect(ownId, page.route, page.tab, activeForeground) {
        if (activeForeground && (page.tab == HomeTab.PROFILE || page.route == HomeRoute.PROFILE_DETAILS)) {
            onRefreshNickname?.invoke()
        }
    }
    LaunchedEffect(ownId, selfRoom?.id) {
        if (selfRoom != null && avatar.location == null) onRefreshAvatar?.invoke()
    }
    val contactsVisible = activeForeground && roomId == null &&
        (page.route == HomeRoute.CONTACT_REQUESTS || page.tab == HomeTab.CONTACTS && page.route == HomeRoute.TABS)
    val updateContactsNoticeVisibility by rememberUpdatedState(onContactsNoticeVisibility)
    DisposableEffect(contactsVisible, ownId) {
        updateContactsNoticeVisibility(contactsVisible)
        onDispose { if (contactsVisible) updateContactsNoticeVisibility(false) }
    }

    val incomingRequestCount = remember(chat.rooms) { chat.rooms.count { it.membership == DirectMembership.INVITED } }
    val unreadContactUpdates = remember(contactUpdates) { contactUpdates.count { it.unread } }
    val reviewingRequests = route == HomeRoute.CONTACT_REQUESTS
    val canRefreshApplications = activeForeground && roomId == null && reviewingGroup == null &&
        groupDirectory != null && remember(chat.rooms) {
            chat.rooms.any { it.membership == DirectMembership.JOINED &&
                (it.group?.role == GroupRole.OWNER || it.group?.role == GroupRole.ADMIN) }
        }
    val reviews = remember(ownId, groupDirectory) { ApplicationInbox() }
    val applications = rememberGroupApplications(
        reviews, groupDirectory, chat.rooms,
        activeForeground && (route == HomeRoute.TABS || reviewingRequests) && roomId == null && reviewingGroup == null,
        contactsVisible, reviewingRequests && canRefreshApplications && !notificationGroupReviews,
        onGroupReviewsViewed,
    )
    val currentAdmin = administration?.takeIf { it.state.administratorId == ownId }
    val verifiedAdmin = currentAdmin?.takeUnless { it.state.checking }
    val appealCount = (verifiedAdmin?.state?.pendingAppeals ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong())
    val badges = HomeBadgeCounts(
        messages = remember(chat.rooms, unreadChatRooms) { chatBadgeTotal(chat.rooms, unreadChatRooms) },
        contacts = incomingRequestCount + applications.rooms.size + unreadContactUpdates,
        moments = noticeCounts.activity,
        profile = (appealCount + if (onPendingApproval != null) 1L else 0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
    )
    val directPeer = room?.takeIf {
        activeForeground && route == HomeRoute.TABS && it.group == null && it.membership == DirectMembership.JOINED
    }?.peerId
    val chatPresence = directPeer?.let { presence?.statuses?.get(it) }
    val presenceSource = remember(presence?.ownerKey) { Any() }
    DisposableEffect(presenceSource, directPeer) {
        if (directPeer != null && directPeer != ownId) presence?.onVisibleUsers?.invoke(presenceSource, setOf(directPeer))
        onDispose { presence?.onVisibleUsers?.invoke(presenceSource, emptySet()) }
    }
    val selectTab: (HomeTab) -> Unit = selectTab@ { next ->
        if (next !in tabs) return@selectTab
        if (chatVoice?.roomId == roomId && chatVoice?.phase == ChatVoicePhase.SENDING) return@selectTab
        if (route == HomeRoute.SHARE_TARGETS) {
            if (chatShareTargets?.sending == true) return@selectTab
            onCancelChatShare()
        }
        val enteringMomentsFeed = tab != HomeTab.MOMENTS || route != HomeRoute.TABS || roomId != null
        focus.clearFocus(force = true)
        keyboard?.hide()
        showContactActions = false
        if (roomId != null) onCloseRoom()
        if (route != HomeRoute.TABS) onRouteChange(HomeRoute.TABS)
        selectedTab = next
        if (next == HomeTab.MOMENTS && moments != null) {
            if (moments.state.route != MomentsRoute.Feed) {
                moments.action(MomentsAction.Open(MomentsRoute.Feed))
            } else if (enteringMomentsFeed && moments.state.feedInitialized &&
                notificationDestination != HomeNotificationDestination.MOMENTS) {
                moments.action(MomentsAction.Refresh(MomentsRoute.Feed, ownId, tabVisit = true))
            }
        }
    }
    if (agentLanding != null) LaunchedEffect(agentLanding, activeForeground, route, roomId) {
        if (activeForeground && features.allows(agentLanding.action) && (route == agentLanding.action.page ||
                route == HomeRoute.TABS && agentLanding.roomId != null)
        ) {
            when (agentLanding.action) {
                RinloAction.OPEN_CONTACTS -> selectTab(HomeTab.CONTACTS)
                RinloAction.OPEN_MESSAGES -> selectTab(HomeTab.MESSAGES)
                RinloAction.OPEN_MOMENTS -> selectTab(HomeTab.MOMENTS)
                RinloAction.OPEN_ME -> selectTab(HomeTab.PROFILE)
                RinloAction.OPEN_SCANNER -> scanningFriend = true
                RinloAction.OPEN_MY_QR -> myFriendCard = true
                RinloAction.OPEN_CHAT_TOOLS, RinloAction.SEARCH_CHAT, RinloAction.OPEN_CHAT_OPTIONS,
                RinloAction.PIN_CHAT, RinloAction.UNPIN_CHAT, RinloAction.MUTE_CHAT, RinloAction.UNMUTE_CHAT -> {
                    if (roomId == agentLanding.roomId && room?.membership == DirectMembership.JOINED) {
                        when (agentLanding.action) {
                            RinloAction.OPEN_CHAT_TOOLS -> onComposerToolsChange(room.id, true)
                            RinloAction.SEARCH_CHAT -> {
                                historySearch.initial = ChatHistoryQuery("")
                                historySearch.exit()
                                historySearchOpen = true
                            }
                            else -> showRoomOptions = true
                        }
                    }
                }
                else -> Unit
            }
        }
        consumeAgentLanding(agentLanding)
    }
    val deferNotice = (notificationDestination == HomeNotificationDestination.ADMIN_APPEALS || notificationGroupReviews) && !activeForeground ||
        chatVoice?.phase == ChatVoicePhase.SENDING ||
        route == HomeRoute.SHARE_TARGETS && chatShareTargets?.sending == true
    LaunchedEffect(notificationDestination, notificationRoomId, notificationActivity, notificationContactUpdateId,
        notificationGroupReviews, deferNotice, ownId, appealNoticeKey) {
        if (deferNotice) return@LaunchedEffect
        when (notificationDestination) {
            HomeNotificationDestination.ADMIN_APPEALS -> {
                if (openAppealNotice()) onRouteChange(HomeRoute.ADMIN_SECTION)
            }
            HomeNotificationDestination.MESSAGES -> if (features.chat) {
                selectTab(HomeTab.MESSAGES)
                notificationRoomId?.takeIf { id ->
                    chat.rooms.any { room ->
                        room.id == id && room.membership == DirectMembership.JOINED &&
                            !room.isSelf && !room.muted
                    }
                }?.let(openRoom)
            }
            HomeNotificationDestination.CONTACTS -> {
                selectTab(HomeTab.CONTACTS)
                // MainActivity has already resolved this id against the current account's journal.
                // On a cold start the page can still be collecting its first snapshot.
                val direct = notificationContactUpdateId
                val invite = chat.rooms.firstOrNull {
                    it.id == notificationRoomId && it.membership == DirectMembership.INVITED && !it.isSelf && !it.muted
                }
                val result = if (notificationRoomId == null) null else contactUpdates.asSequence().filter {
                    it.roomId == notificationRoomId && it.groupName == null &&
                        (it.kind == ContactUpdateKind.FRIEND_ACCEPTED || it.kind == ContactUpdateKind.FRIEND_DECLINED)
                }.maxByOrNull { it.timestamp }
                if (notificationGroupReviews) {
                    reviewingGroup = null
                    requestedGroupTab = true
                    // A mounted pager can be on Friends even if its initial tab was Groups.
                    requestVisit++
                    reviews.requestSnapshot()
                    onRouteChange(HomeRoute.CONTACT_REQUESTS)
                } else if (direct != null) {
                    requestedUpdate = direct
                    onRouteChange(HomeRoute.CONTACT_UPDATES)
                } else if (invite != null) {
                    reviewingGroup = null
                    requestedGroupTab = invite.group != null
                    requestVisit++
                    onRouteChange(HomeRoute.CONTACT_REQUESTS)
                } else if (result != null) {
                    requestedUpdate = result.id
                    onRouteChange(HomeRoute.CONTACT_UPDATES)
                }
            }
            HomeNotificationDestination.MOMENTS -> if (features.moments) {
                selectTab(HomeTab.MOMENTS)
                val detail = notificationActivity?.takeUnless { it.read }
                moments?.action?.invoke(if (detail != null) {
                    MomentsAction.Open(detail.destination, detail.id, fromNotification = true)
                } else MomentsAction.Open(MomentsRoute.Activity, fromNotification = true))
            }
            null -> return@LaunchedEffect
        }
        onNotificationDestinationConsumed()
    }
    val feedScroll = key(ownId) { rememberLazyListState() }
    val onFeed = features.moments && route == HomeRoute.TABS && roomId == null &&
        moments?.state?.route == MomentsRoute.Feed && moments.state.ownUserId == ownId
    // Restoring the selected tab after process death does not call selectTab.
    // Use the same first read for that case and for a tap during account startup.
    if (onFeed && tab == HomeTab.MOMENTS && activeForeground && notificationDestination != HomeNotificationDestination.MOMENTS &&
        moments != null && !moments.state.feedInitialized && !moments.state.feed.loading &&
        !moments.state.busy && moments.state.issue == null) {
        LaunchedEffect(ownId) {
            moments.action(MomentsAction.Refresh(MomentsRoute.Feed, ownId, tabVisit = true))
        }
    }
    // Stop a running jump when the tab leaves the screen, including during animated navigation.
    val dockScope = key(ownId, onFeed, tab, activeForeground) { rememberCoroutineScope() }
    val currentMoments by rememberUpdatedState(moments)
    val canPublish by rememberUpdatedState(features.canPublish)
    var jump by remember(dockScope) { mutableStateOf<Job?>(null) }
    LaunchedEffect(dockScope) {
        feedScroll.interactionSource.interactions.collect { if (it is DragInteraction.Start) jump?.cancel() }
    }
    val doubleTapWindow = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var lastFeedTap by remember(ownId, onFeed, activeForeground) { mutableStateOf<TimeMark?>(null) }
    // Both native Miuix bars and the rail invoke their selection callback on reselection.
    // Count only those activations, leaving the glass bar's slide gesture and tab semantics intact.
    val selectFromDock: (HomeTab) -> Unit = { next ->
        val feed = next == HomeTab.MOMENTS && tab == HomeTab.MOMENTS && onFeed
        val repeated = feed &&
            (lastFeedTap?.elapsedNow()?.inWholeMilliseconds ?: Long.MAX_VALUE) <= doubleTapWindow
        lastFeedTap = if (feed && !repeated) TimeSource.Monotonic.markNow() else null
        if (repeated && activeForeground) {
            val running = jump?.takeIf { it.isActive }
            running?.cancel()
            if (running == null || feedScroll.canScrollBackward) {
                val task = dockScope.launch { feedScroll.toggleFeedEdge({ currentMoments }, { canPublish }) }
                jump = task
                task.invokeOnCompletion { if (jump === task) jump = null }
            }
        } else selectTab(next)
    }
    TabletNavigationLayout(tab, badges, selectFromDock) { windowWidth, useRail ->
        val showConversationList = features.chat && windowWidth >= 840.dp && route == HomeRoute.TABS &&
            (tab == HomeTab.MESSAGES || tab == HomeTab.CONTACTS)
        // Include the card, avatar and timestamp as well as room for a readable name.
        val listMinimum = 300.dp * appearance.textSize.scale.coerceAtMost(1.15f)
        val conversationListWidth = (windowWidth * 0.32f).coerceIn(listMinimum, 376.dp)
        AppScaffold(
            glassNavigation = !useRail && roomId == null && route == HomeRoute.TABS,
            topBar = {
                when {
                    inboxSearch && roomId == null -> AppTopBar(stringResource(Res.string.inbox_search_title),
                        onBack = closeInboxSearch)
                    groupVisit != null -> AppTopBar(stringResource(Res.string.before_join_title),
                        onBack = { groupVisit = null })
                    route == HomeRoute.MOMENTS && moments != null -> AppTopBar(
                        momentsPageTitle(moments.state.route), onBack = { moments.action(MomentsAction.Back) },
                        trailingContent = moments.state.editableCover()?.let { cover ->
                            @Composable { CoverActions(moments, cover) }
                        },
                    )
                    route == HomeRoute.SHARE_TARGETS -> AppTopBar(stringResource(
                        if (chatShareTargets?.forwarding == true) Res.string.chat_forward_title else Res.string.chat_share_title,
                    ),
                        onBack = onCancelChatShare.takeUnless { chatShareTargets?.forwarding == true && chatShareTargets.sending })
                    route == HomeRoute.GROUP_MEMBERS -> AppTopBar(stringResource(Res.string.group_members),
                        onBack = { onRouteChange(HomeRoute.TABS) })
                    route == HomeRoute.CHAT_LOCATION -> AppTopBar(stringResource(Res.string.chat_location_title),
                        onBack = { if (chatLocation?.state?.sending != true) onRouteChange(HomeRoute.TABS) })
                    route == HomeRoute.TABS && roomId != null && historySearchOpen && searchHistory != null -> AppTopBar(
                        title = stringResource(when {
                            historySearch.initial.announcementsOnly -> Res.string.group_extra_bulletin
                            historySearch.initial.filter == ChatHistoryFilter.FILE -> Res.string.group_extra_documents
                            else -> Res.string.history_search_title
                        }),
                        onBack = {
                            focus.clearFocus(force = true)
                            keyboard?.hide()
                            historySearchOpen = false
                        },
                    )
                    route == HomeRoute.TABS && roomId != null && archivedRoom == null && selectedMessageTimes.isNotEmpty() -> AppTopBar(ChatSelectionTitle(selectedMessageTimes.size),
                        onBack = { onMessageSelectionChange?.invoke(roomId, emptyMap()) })
                    route == HomeRoute.TABS && roomId != null -> {
                        val canPreview = room?.group != null && room.membership == DirectMembership.JOINED && groupDirectory != null
                        val openGroupDetails: (() -> Unit)? = if (canPreview) ({
                            focus.clearFocus(force = true)
                            keyboard?.hide()
                            previewGroup = true
                        }) else openMembers
                        val groupDetailsLabel = stringResource(if (canPreview) Res.string.group_preview_open else Res.string.group_members)
                        val showOptions = room?.membership == DirectMembership.JOINED && (onSetRoomOption != null || changeLocalHistory != null)
                        val subtitle = when {
                            room?.group != null -> groupRoomLabel(room)
                            directPeer != null && directPeer != ownId && chat.peerTyping -> stringResource(Res.string.chat_peer_typing)
                            chatPresence != null -> chatNetworkStatus(chatPresence)
                            else -> ""
                        }
                        AppTopBar(
                            title = room?.let { target ->
                                if (target.group != null) conversationStyles?.get(target.id)?.groupAlias
                                else target.localFriendAlias(conversationStyles)
                            }
                                ?.takeIf { it.isNotBlank() } ?: room?.contactDisplayName(ownLabel)
                                ?: stringResource(Res.string.home_direct_chat),
                            subtitle = subtitle,
                            onBack = {
                                when {
                                    chatVoice?.roomId == roomId -> onCloseChatVoice()
                                    chatCamera?.roomId == roomId -> onCloseChatCamera()
                                    archivedRoom == null && composerToolsExpanded -> onComposerToolsChange(roomId, false)
                                    archivedHit != null -> archivedHit = null
                                    historySearch.target != null -> historySearch.exit()
                                    else -> onCloseRoom()
                                }
                            },
                            leadingContent = room?.let { contact ->
                                {
                                    val openProfile = moments?.takeIf { contact.group == null && archivedRoom == null }?.let { home ->
                                        { home.action(MomentsAction.Open(MomentsRoute.Profile(if (contact.isSelf) ownId else contact.peerId))) }
                                    }
                                    PresenceAvatar(chatPresence, inset = 4.dp, statusLabel = subtitle) {
                                        ChatProfileAvatar(openGroupDetails ?: openProfile, groupDetailsLabel.takeIf { contact.group != null }) {
                                            ConversationAvatar(contact, ownLabel, avatar.location, size = 36.dp)
                                        }
                                    }
                                }
                            },
                            trailingContent = if (showOptions) {
                                {
                                    ConversationOptionsButton {
                                        focus.clearFocus(force = true)
                                        keyboard?.hide()
                                        showRoomOptions = true
                                    }
                                }
                            } else null,
                        )
                    }
                    route == HomeRoute.ADD_CONTACT -> AppTopBar(stringResource(Res.string.home_add_contact), onBack = { onRouteChange(HomeRoute.TABS) })
                    route == HomeRoute.CONTACT_REQUESTS -> AppTopBar(stringResource(Res.string.contact_requests_title),
                        onBack = { onRouteChange(HomeRoute.TABS) })
                    route == HomeRoute.CONTACT_UPDATES -> AppTopBar(stringResource(Res.string.contact_updates_title),
                        onBack = { onRouteChange(HomeRoute.TABS) })
                    route == HomeRoute.CREATE_GROUP -> AppTopBar(stringResource(Res.string.group_create), onBack = { onRouteChange(HomeRoute.TABS) })
                    route == HomeRoute.APPEARANCE -> AppTopBar(stringResource(Res.string.home_appearance), onBack = { onRouteChange(HomeRoute.TABS) })
                    route == HomeRoute.PERMISSIONS -> AppTopBar(stringResource(Res.string.permissions_title), onBack = { onRouteChange(route.parent()) })
                    route == HomeRoute.NOTIFICATIONS -> AppTopBar(stringResource(Res.string.notifications_title), onBack = { onRouteChange(route.parent()) })
                    route == HomeRoute.AI_SETTINGS -> AppTopBar(stringResource(Res.string.ai_settings_title), onBack = { onRouteChange(HomeRoute.TABS) })
                    route == HomeRoute.PRIVACY_SETTINGS -> AppTopBar(stringResource(Res.string.privacy_settings_title), onBack = { onRouteChange(route.parent()) })
                    route.isChatStorage -> AppTopBar(
                        stringResource(when (route) {
                            HomeRoute.CHAT_MIGRATION -> Res.string.mt_title
                            HomeRoute.CHAT_STORAGE_LOCAL -> Res.string.chat_storage_local
                            else -> Res.string.chat_storage_cloud
                        }),
                        onBack = { onRouteChange(route.parent()) },
                    )
                    route == HomeRoute.OTHER_SETTINGS -> AppTopBar(stringResource(Res.string.web_other),
                        onBack = { onRouteChange(route.parent()) })
                    route == HomeRoute.CHAT_SETTINGS -> AppTopBar(stringResource(Res.string.chat_settings_title), onBack = { onRouteChange(route.parent()) })
                    route == HomeRoute.PROFILE_DETAILS -> AppTopBar(
                        stringResource(Res.string.profile_details), onBack = { onRouteChange(HomeRoute.TABS) },
                        trailingContent = { FriendScanButton { if (activeForeground) scanningFriend = true } },
                    )
                    route == HomeRoute.ACCOUNT_SWITCHER -> AppTopBar(
                        stringResource(Res.string.account_switch_title), onBack = { onRouteChange(route.parent()) },
                    )
                    route == HomeRoute.EDIT_NICKNAME -> AppTopBar(stringResource(Res.string.nickname_edit), onBack = { onRouteChange(HomeRoute.PROFILE_DETAILS) })
                    route == HomeRoute.EDIT_AVATAR -> AppTopBar(stringResource(Res.string.avatar_title), onBack = { onRouteChange(HomeRoute.PROFILE_DETAILS) })
                    route == HomeRoute.VERIFIED_EMAIL -> AppTopBar(stringResource(Res.string.friend_email_title), onBack = { onRouteChange(route.parent()) })
                    route == HomeRoute.DEVICES -> AppTopBar(stringResource(Res.string.devices_manage), onBack = { onRouteChange(route.parent()) })
                    route == HomeRoute.AUTHENTICATOR -> AppTopBar(
                        stringResource(Res.string.totp_title), onBack = { onRouteChange(HomeRoute.DEVICES) },
                    )
                    route == HomeRoute.TRUSTED_APPROVAL -> AppTopBar(
                        stringResource(Res.string.trusted_approval_title), onBack = { onRouteChange(route.parent()) },
                    )
                    route == HomeRoute.ADMIN || route == HomeRoute.ADMIN_SECTION -> AppTopBar(
                        stringResource(administration?.state?.section?.title
                            ?.takeIf { route == HomeRoute.ADMIN_SECTION } ?: Res.string.admin_title),
                        onBack = { onRouteChange(route.parent()) },
                    )
                    route == HomeRoute.APP_UPDATES && appUpdates != null && aboutInfo != null -> AppTopBar(
                        stringResource(Res.string.app_update_title), onBack = { onRouteChange(route.parent()) },
                        trailingContent = {
                            UpdateMenuButton(activeForeground && !choosingSource) { choice ->
                                when (choice) {
                                    UpdatePanel.HISTORY -> onRouteChange(HomeRoute.APP_UPDATE_HISTORY)
                                    UpdatePanel.SOURCE -> choosingSource = true
                                }
                            }
                        },
                    )
                    route.aboutTitle != null -> AppTopBar(
                        stringResource(checkNotNull(route.aboutTitle)), onBack = { onRouteChange(route.parent()) },
                    )
                    else -> AppTopBar(
                        title = stringResource(tab.titleRes),
                        trailingContent = if (tab == HomeTab.CONTACTS) ({
                            SettingsIconButton(SettingsIcon.ADD, stringResource(Res.string.home_add)) {
                                if (onCreateGroup == null && groupDirectory == null) addContact() else showContactActions = true
                            }
                        }) else null,
                    )
                }
            },
            bottomBar = {
                if (!useRail && roomId == null && route == HomeRoute.TABS) {
                    AppNavigationBar(
                        selected = tab,
                        badges = badges,
                        onSelect = selectFromDock,
                    )
                }
            },
        ) { insets ->
            if (route == HomeRoute.PROFILE_DETAILS) key(ownId) {
                val myUid = visibleAccountNumber(ownId)
                if (scanningFriend) {
                    FriendScanPage(myUid != null, onDismiss = { scanningFriend = false },
                        onMyCode = { scanningFriend = false; myFriendCard = true },
                        onResult = { uid -> scanningFriend = false; scannedFriend = uid })
                }
                if (myUid != null) FriendQrCard(myUid, myFriendCard) { myFriendCard = false }
                val found = scannedFriend
                if (found != null) {
                    val existing = chat.rooms.firstOrNull { it.group == null && it.membership == DirectMembership.JOINED &&
                        visibleAccountNumber(it.peerId) == found }
                    val action = if (existing != null || found == myUid) Res.string.friend_scan_chat else Res.string.friend_scan_add
                    RinloDialog(show = true, title = stringResource(Res.string.friend_scan_found),
                        summary = stringResource(Res.string.moments_profile_account, found), onDismiss = { scannedFriend = null }) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (features.chat || existing == null && found != myUid) RinloDialogAction(stringResource(action), {
                                if (activeForeground && !chat.busy && scannedFriend == found) {
                                    scannedFriend = null
                                    onRouteChange(HomeRoute.TABS)
                                    if (existing != null) openRoom(existing.id) else onRequestContact(found)
                                }
                            }, primary = true, enabled = activeForeground && !chat.busy, modifier = Modifier.fillMaxWidth())
                            RinloDialogAction(stringResource(Res.string.nickname_cancel), { scannedFriend = null },
                                modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
            if (canCall && room != null) {
                val live = if ((chooseCall || groupSetup != null) && room.group != null && groupCalls != null)
                    groupCalls.banners.collectAsState().value[room.id] else null
                if (live != null && groupCalls != null) {
                    val dismiss = { chooseCall = false; groupSetup = null }
                    RinloDialog(true, onDismiss = dismiss, translucentGlass = true,
                        placement = DialogPlacement.Bottom, dismissOnOutside = false) {
                        GroupCallBanner(live, ownId) {
                            dismiss()
                            groupCalls.join(room.id, live.id)
                        }
                        RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss, modifier = Modifier.fillMaxWidth())
                    }
                } else {
                    ChatCallChooser(chooseCall, onDismiss = { chooseCall = false }) { video ->
                        if (chooseCall) {
                            chooseCall = false
                            if (room.group == null) onStartCall?.invoke(room, video) else groupSetup = video
                        }
                    }
                    if (groupCalls != null && room.group != null && groupSetup != null) {
                        val roster = groupRoster?.takeIf { it.roomId == room.id }
                        val video = groupSetup == true
                        GroupCallSetup(true, room.id, roster, ownId, video, onDismiss = { groupSetup = null }) { open, invite, ids ->
                            groupSetup = null
                            groupCalls.start(room, video, open, invite, ids, roster)
                        }
                    }
                }
            }
            if (previewGroup && room?.group != null && room.membership == DirectMembership.JOINED &&
                groupDirectory != null && activeForeground && route == HomeRoute.TABS) {
                GroupProfilePreview(groupDirectory, room, openMembers) { previewGroup = false }
            }
            if (room?.membership == DirectMembership.JOINED && (onSetRoomOption != null || changeLocalHistory != null)) {
                val dismiss = { showRoomOptions = false }
                key(ownId, room.id) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalCoverPickerVisibility provides coverPickerVisibility) {
                        ConversationOptionsDialog(
                            show = showRoomOptions && route == HomeRoute.TABS,
                            settings = ConversationSettings(
                                room = room,
                                removeContact = onRemoveContact?.takeIf { !room.isSelf && room.group == null && room.peerId != ownId }
                                    ?.let { remove -> { remove(room.id, room.peerId) } },
                                ownId = ownId,
                                busy = chat.busy || sendingRoom != null || !activeForeground,
                                updating = chat.roomOptionsUpdating,
                                failed = chat.roomOptionsFailed,
                                onProfile = moments?.let { home ->
                                    { userId ->
                                        dismiss()
                                        home.action(MomentsAction.Open(MomentsRoute.Profile(userId)))
                                    }
                                },
                                historyFiltersAvailable = historyLookup != null,
                                onBeforeJoin = if (room.group != null && historyLookup?.groupHistory != null) ({
                                    dismiss()
                                    onComposerToolsChange(room.id, false)
                                    historySearch.exit()
                                    historySearchOpen = false
                                    groupVisit = GroupHistoryVisit()
                                }) else null,
                                onSearch = if (searchHistory != null && activeForeground) ({ query ->
                                    dismiss()
                                    onComposerToolsChange(room.id, false)
                                    keyboard?.hide()
                                    focus.clearFocus(force = true)
                                    onTypingActivity(room.id, false)
                                    historySearch.initial = query
                                    historySearch.exit()
                                    historySearchOpen = true
                                }) else null,
                                onChange = onSetRoomOption?.let { update ->
                                    { option, enabled -> update(room.id, option, enabled) }
                                },
                                styles = conversationStyles,
                                hasLocalHistory = room.preview != null || room.lastActivityAt != null ||
                                    (showRoomOptions && chat.timeline.messages.any { it.eventId != null }),
                                changeLocalHistory = if (changeLocalHistory == null) null else { restore ->
                                    val changed = changeLocalHistory(room.id, restore)
                                    if (changed) {
                                        historySearch.exit()
                                        historySearchOpen = false
                                        if (!restore) {
                                            reading?.reply?.value = null
                                            if (readingSession.selected === reading) readingSession.clear()
                                            if (chatPhotoViewerRoom == room.id) chatPhotoViewerRoom = null
                                            onMessageSelectionChange?.invoke(room.id, emptyMap())
                                            onComposerToolsChange(room.id, false)
                                            historyRevisions[room.id] = (historyRevisions[room.id] ?: 0) + 1
                                        }
                                    }
                                    changed
                                },
                            ),
                            ownLabel = ownLabel,
                            ownAvatar = avatar.location,
                            onCreateGroup = if (onCreateGroup != null && room.group == null && !room.isSelf) ({
                                dismiss()
                                onRouteChange(HomeRoute.CREATE_GROUP)
                            }) else null,
                            group = groupRoster?.takeIf { it.roomId == room.id },
                            directory = groupDirectory,
                            moderation = groupModeration,
                            rooms = rooms,
                            onAction = onChangeGroup?.let { action ->
                                { change ->
                                    dismiss()
                                    action(room.id, change)
                                }
                            },
                            onPickAvatar = onPickGroupAvatar?.let { pick -> { id -> dismiss(); pick(id) } },
                            onRemoveAvatar = onRemoveGroupAvatar?.let { remove -> { id -> dismiss(); remove(id) } },
                            onDismiss = dismiss,
                        )
                    }
                }
            }
            val layoutDirection = LocalLayoutDirection.current
            val showPageOperation = chat.busy && sendingRoom == null &&
                (route != HomeRoute.TABS || room?.membership != DirectMembership.JOINED)
            val alertVisible = showPageOperation
            val topPadding = if (alertVisible) 0.dp else insets.calculateTopPadding()
            val floatingDock = !useRail && roomId == null && route == HomeRoute.TABS &&
                appearance.navigationStyle == RinloNavigationStyle.GLASS
            // Draw the scrolling viewport behind the dock. Reserve clearance only after the last item.
            val dockClearance = if (floatingDock) insets.calculateBottomPadding() else 0.dp
            val shareDestinations by remember(chat.rooms) {
                val rooms = chat.rooms
                lazy(LazyThreadSafetyMode.NONE) { rooms.availableDestinations() }
            }
            Column(
                Modifier.fillMaxSize()
                    .background(colors.background)
                    .padding(
                        start = insets.calculateStartPadding(layoutDirection),
                        end = insets.calculateEndPadding(layoutDirection),
                        bottom = if (floatingDock) 0.dp else insets.calculateBottomPadding(),
                    )
                    .consumeWindowInsets(insets)
                    .imePadding(),
            ) {
                if (alertVisible) Spacer(Modifier.height(insets.calculateTopPadding()))
                chat.error?.let { error -> ChatError(error, onDismissError) }
                if (showPageOperation) AppProgress(Modifier.fillMaxWidth())
                val roomList: @Composable (HomeTab, Dp, Boolean) -> Unit = { listTab, bottomPadding, leaving ->
                    val inboxActive = route == HomeRoute.TABS && roomId == null && tab == HomeTab.MESSAGES
                    val recoveryVisible = historyPromptCurrent != null &&
                        rememberExitValue(ownId, inboxActive.takeUnless { leaving }) == true
                    when (listTab) {
                        HomeTab.MESSAGES -> MessageList(
                            banners = inboxBanners,
                            ownId = ownId,
                            canSearchHistory = inboxLookup != null,
                            history = inboxHistory,
                            pane = roomId != null,
                            onSearch = {
                                focus.clearFocus(force = true)
                                keyboard?.hide()
                                inboxSearch = true
                            },
                            onBack = closeInboxSearch,
                            onHistoryHit = { selection ->
                                if (activeForeground && !leaving && inboxSearch && inboxHistory?.canOpen(selection) == true) {
                                    selectedHit = selection
                                    openRoom(selection.hit.roomId)
                                }
                            },
                            rows = messages,
                            directory = chat.directory,
                            revealHidden = revealHidden,
                            toggleHidden = { revealHidden = !revealHidden },
                            state = messagesListState,
                            onTransferHistory = onRestoreChatHistory?.let { restore ->
                                { if (inboxActive && historyPromptCurrent?.invoke() == true) restore() }
                            },
                            onRestoreHistoryPhrase = onRestoreHistoryPhrase?.let { restore ->
                                { if (inboxActive && historyPromptCurrent?.invoke() == true) restore() }
                            },
                            // Keep the card's height until the list exits, but never allow
                            // an outgoing page to navigate or start a key transfer.
                            onHistoryRecovery = historyPromptCurrent?.takeIf { recoveryVisible }?.let { isCurrent ->
                                { if (inboxActive && isCurrent()) onRouteChange(HomeRoute.DEVICES) }
                            },
                            onOpen = openRoom,
                            ownLabel = ownLabel,
                            ownAvatar = avatar.location,
                            unreadRooms = unreadChatRooms,
                            topPadding = topPadding,
                            bottomPadding = bottomPadding,
                            presence = presence,
                            onVisibleEncryptedPreviews = onVisibleEncryptedPreviews.takeIf {
                                activeForeground && !leaving && (inboxActive || showConversationList && tab == HomeTab.MESSAGES)
                            },
                            presenceActive = activeForeground && route == HomeRoute.TABS && tab == HomeTab.MESSAGES &&
                                (roomId == null || showConversationList),
                        )
                        HomeTab.CONTACTS -> ContactList(
                            ownId = ownId,
                            rows = contacts,
                            directory = chat.directory,
                            incomingRequestCount = incomingRequestCount + applications.rooms.size,
                            unreadUpdates = unreadContactUpdates,
                            reviews = reviews,
                            canRefresh = !leaving && canRefreshApplications && route == HomeRoute.TABS &&
                                tab == HomeTab.CONTACTS,
                            presence = presence,
                            presenceActive = activeForeground && route == HomeRoute.TABS && tab == HomeTab.CONTACTS &&
                                (roomId == null || showConversationList),
                            state = contactsListState,
                            onOpen = openRoom,
                            onAdd = addContact,
                            onOpenInbox = { destination ->
                                focus.clearFocus(force = true)
                                keyboard?.hide()
                                if (roomId != null) onCloseRoom()
                                requestedGroupTab = null
                                requestedUpdate = null
                                onRouteChange(destination)
                            },
                            ownLabel = ownLabel,
                            ownAvatar = avatar.location,
                            topPadding = topPadding,
                            bottomPadding = bottomPadding,
                        )
                        HomeTab.MOMENTS, HomeTab.PROFILE -> Unit
                    }
                }
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    if (showConversationList) {
                        PageTransition(
                            targetState = tab,
                            modifier = Modifier.width(conversationListWidth).fillMaxHeight(),
                            direction = { from, to -> to.ordinal.compareTo(from.ordinal) },
                        ) { shownTab -> roomList(shownTab, dockClearance, shownTab != tab) }
                        Box(Modifier.width(1.dp).fillMaxHeight().padding(top = topPadding).background(colors.divider))
                    }
                    PageTransition(
                        // On tablets only the left pane changes between the two lists.
                        targetState = if (showConversationList && page.tab != null) page.copy(tab = null) else page,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        sharedElements = true,
                        direction = { from, to ->
                            when {
                                from.tab != null && to.tab != null -> to.tab.ordinal.compareTo(from.tab.ordinal)
                                from.route == HomeRoute.MOMENTS && to.route == HomeRoute.MOMENTS ->
                                    to.momentsDepth.compareTo(from.momentsDepth)
                                to.route != from.route && to.route == from.route.parent() -> -1
                                to.route == HomeRoute.TABS && to.roomId == null && from.roomId != null -> -1
                                else -> 1
                            }
                        },
                    ) { shown ->
                        if (shown.tab != null && shown.tab !in tabs || shown.roomId != null && !features.chat ||
                            !features.allows(shown.route, shown.momentsRoute)) return@PageTransition
                        // A leaving tab must not lose its dock clearance while it is still on screen.
                        // Otherwise the last row jumps as the dock is removed before the page has faded out.
                        val shownDockClearance = rememberExitValue(ownId, dockClearance.takeIf { shown == page }) ?: 0.dp
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            val maxPageWidth = if (showConversationList) 960.dp else 720.dp
                            Box(
                                Modifier.then(if (useRail) Modifier.widthIn(max = maxPageWidth) else Modifier)
                                    .fillMaxSize()
                                    .padding(top = if (shown.roomId != null) topPadding else 0.dp),
                            ) {
                                val shownRoom = rememberRoom(rooms, shown.roomId)
                                val contextRoom = rememberRoom(rooms, shown.contextRoomId)
                                when {
                                    shownRoom != null -> key(ownId, shownRoom.id, historyRevisions[shownRoom.id]) {
                                        // Retain the outgoing surface briefly without ever borrowing another room's timeline.
                                        var lastTimeline by remember(shownRoom.id) { mutableStateOf(DirectTimeline()) }
                                        val showingActiveRoom = shownRoom.id == roomId
                                        val shownTimeline = if (showingActiveRoom) chat.timeline else lastTimeline
                                        val timeline = shownTimeline.takeIf { it.archivedThrough == shownRoom.archivedThrough }
                                            ?: DirectTimeline(loadingHistory = true)
                                        if (showingActiveRoom) SideEffect { lastTimeline = chat.timeline }
                                        ChatRoomScreen(
                                            reading = reading?.takeIf { showingActiveRoom },
                                            room = if (shownRoom.isSelf) shownRoom.copy(label = ownLabel) else shownRoom,
                                            timeline = timeline,
                                            restoreHistory = onRestoreChatHistory?.takeIf { showingActiveRoom },
                                            busy = chat.busy || sendingRoom != null || !showingActiveRoom,
                                            composerToolsExpanded = showingActiveRoom && composerToolsExpanded,
                                            onComposerToolsChange = { open ->
                                                if (showingActiveRoom) onComposerToolsChange(shownRoom.id, open)
                                            },
                                            selectedMessageTimes = selectedMessageTimes.takeIf { showingActiveRoom }.orEmpty(),
                                            onMessageSelectionChange = onMessageSelectionChange?.takeIf { showingActiveRoom }?.let { change ->
                                                { times -> change(shownRoom.id, times) }
                                            },
                                            observeMessageRecallSelection = observeMessageRecallSelection?.takeIf { showingActiveRoom }?.let { observe ->
                                                { eventIds -> observe(shownRoom.id, eventIds) }
                                            },
                                            onRecallSelectedMessages = onRecallSelectedMessages?.takeIf { showingActiveRoom }?.let { recall ->
                                                { eventIds -> recall(shownRoom.id, eventIds) }
                                            },
                                            readDraft = { drafts[shownRoom.id].orEmpty() },
                                            onCopyChatText = onCopyChatText,
                                            onDraftChange = { text ->
                                                if (text.isBlank()) aiDrafts.remove(shownRoom.id)
                                                if (text.isEmpty()) drafts.remove(shownRoom.id) else drafts[shownRoom.id] = text
                                            },
                                            loadNotoEmoji = loadNotoEmoji,
                                            onSendNotoEmoji = onSendNotoEmoji?.let { send ->
                                                { code, replyTo, animated ->
                                                    if (sendingRoom != null || !showingActiveRoom || route != HomeRoute.TABS) false
                                                    else {
                                                        sendingRoom = shownRoom.id
                                                        try {
                                                            send(shownRoom.id, code, replyTo, animated)
                                                        } finally {
                                                            sendingRoom = null
                                                        }
                                                    }
                                                }
                                            },
                                            onSend = { replyTo, originalQuality ->
                                                val outgoing = drafts[shownRoom.id].orEmpty()
                                                val hasImage = chat.imageDraft?.roomId == shownRoom.id
                                                val hasFile = chatFileDraft?.roomId == shownRoom.id
                                                if ((outgoing.isNotBlank() || hasImage || hasFile) && sendingRoom == null) {
                                                    sendingRoom = shownRoom.id
                                                    try {
                                                        val generated = outgoing.isNotBlank() && aiDrafts[shownRoom.id] == true
                                                        val send = if (generated) onSendAiDraft else onSend
                                                        val accepted = send?.invoke(shownRoom.id, outgoing, replyTo, originalQuality) == true
                                                        if (accepted && drafts[shownRoom.id] == outgoing &&
                                                            generated == (aiDrafts[shownRoom.id] == true)
                                                        ) {
                                                            drafts.remove(shownRoom.id)
                                                            aiDrafts.remove(shownRoom.id)
                                                        }
                                                        accepted
                                                    } finally {
                                                        sendingRoom = null
                                                    }
                                                } else false
                                            },
                                            onAccept = { onAcceptContact(shownRoom.id) },
                                            onDecline = { onDeclineContact(shownRoom.id) },
                                            onMoveHistory = { onMoveHistory(shownRoom.id, it) },
                                            onTimelineViewport = { onTimelineViewport(shownRoom.id, it) },
                                            modifier = Modifier.fillMaxSize().background(
                                                (conversationStyles?.get(shownRoom.id)?.backdrop ?: ChatBackdrop.DEFAULT).surfaceColor(),
                                            ),
                                            activeForeground = showingActiveRoom && route == HomeRoute.TABS && activeForeground,
                                            onTypingActivity = { typing -> onTypingActivity(shownRoom.id, typing) },
                                            onRead = { event -> onRead(shownRoom.id, event) },
                                            historyReconnect = chat.historyReconnect,
                                            onChooseImage = onChooseChatImage?.let { choose -> { choose(shownRoom.id) } },
                                            onOpenCamera = onOpenChatCamera?.let { open ->
                                                {
                                                    focus.clearFocus(force = true)
                                                    keyboard?.hide()
                                                    open(shownRoom.id)
                                                }
                                            },
                                            onOpenLocation = onOpenChatLocation?.let { open ->
                                                {
                                                    focus.clearFocus(force = true)
                                                    keyboard?.hide()
                                                    open(shownRoom.id)
                                                }
                                            },
                                            onViewLocation = onViewChatLocation?.takeIf { showingActiveRoom && route == HomeRoute.TABS },
                                            onReceiveImage = onReceiveChatImage?.let { receive -> { uri -> receive(shownRoom.id, uri) } },
                                            onOpenVoice = onOpenChatVoice?.let { open ->
                                                {
                                                    focus.clearFocus(force = true)
                                                    keyboard?.hide()
                                                    open(shownRoom.id)
                                                }
                                            },
                                            inlineVoice = inlineVoice?.takeIf { showingActiveRoom },
                                            voiceTranscripts = voiceTranscripts?.takeIf { showingActiveRoom },
                                            chatVoice = chatVoice?.takeIf { showingActiveRoom && it.roomId == shownRoom.id },
                                            chatVoiceActions = chatVoiceActions,
                                            onCloseVoice = onCloseChatVoice,
                                            chatCamera = chatCamera?.takeIf { showingActiveRoom && it.roomId == shownRoom.id },
                                            onCapturePhoto = onCaptureChatPhoto,
                                            onRetryCameraPhoto = onSendChatPhoto,
                                            onCloseCamera = onCloseChatCamera,
                                            imageDraft = chat.imageDraft?.takeIf { it.roomId == shownRoom.id },
                                            loadDraftImage = { id -> draftChatImage(shownRoom.id, id) },
                                            onClearDraftImage = { onClearChatImage(shownRoom.id) },
                                            loadImage = { eventId, preview -> loadChatImage(shownRoom.id, eventId, preview) },
                                            shareTargets = shareDestinations,
                                            contactCards = contactCards?.takeIf { showingActiveRoom && route == HomeRoute.TABS },
                                            onForwardMessage = onForwardChatMessage?.takeIf { showingActiveRoom }?.let { forward ->
                                                { operation, eventId, target -> forward(operation, shownRoom.id, eventId, target) }
                                            },
                                            onForwardMerged = onForwardMergedMessages?.takeIf { showingActiveRoom }?.let { forward ->
                                                { operation, eventIds, target -> forward(operation, shownRoom.id, eventIds, target) }
                                            },
                                            onOpenForwardedRecord = onOpenForwardedRecord?.takeIf { showingActiveRoom }?.let { open ->
                                                { eventId -> open(shownRoom.id, eventId) }
                                            },
                                            onExportImage = onExportChatImage?.let { export ->
                                                { eventId, external -> export(shownRoom.id, eventId, external) }
                                            },
                                            onOpenMomentsPost = moments?.takeIf { features.moments && showingActiveRoom }?.let { home ->
                                                { id -> home.action(MomentsAction.Open(MomentsRoute.Post(id))) }
                                            },
                                            onOpenMomentsMedia = moments?.takeIf { features.moments }?.let { home ->
                                                { link ->
                                                    val media = when (link.kind) {
                                                        MomentsMediaLink.Kind.PHOTO -> null
                                                        MomentsMediaLink.Kind.GIF -> MomentsMediaReference(
                                                            link.id, MomentsMediaKind.GIF, link.kind.mimeType)
                                                        MomentsMediaLink.Kind.VIDEO -> MomentsMediaReference(
                                                            link.id, MomentsMediaKind.VIDEO, link.kind.mimeType)
                                                    }
                                                    home.action(MomentsAction.Open(MomentsRoute.Photo(link.id, media = media)))
                                                }
                                            },
                                            ownAvatar = avatar.location,
                                            ownDisplayName = ownLabel,
                                            onOpenSenderProfile = moments?.takeIf { showingActiveRoom }?.let { home ->
                                                { userId -> home.action(MomentsAction.Open(MomentsRoute.Profile(userId))) }
                                            },
                                            onPhotoViewerVisibilityChange = if (showingActiveRoom) { visible ->
                                                if (visible) chatPhotoViewerRoom = shownRoom.id
                                                else if (chatPhotoViewerRoom == shownRoom.id) chatPhotoViewerRoom = null
                                            } else null,
                                            composerAccessory = chatAiAccessory?.takeIf { shownRoom.group == null }?.let { accessory ->
                                                {
                                                    accessory(shownRoom.id) { text ->
                                                        if (text.isNotBlank()) {
                                                            val existing = drafts[shownRoom.id].orEmpty()
                                                            drafts[shownRoom.id] = if (existing.isBlank()) text else "$existing\n$text"
                                                            aiDrafts[shownRoom.id] = true
                                                        }
                                                    }
                                                }
                                            },
                                            onChooseFile = onChooseChatFile?.let { choose -> { choose(shownRoom.id) } },
                                            groupFilePolicy = groupModeration?.files,
                                            archivedSearch = archivedSearch,
                                            onUploadGroupDocument = onUploadGroupDocument,
                                            onChooseVideo = onChooseChatVideo?.let { choose -> { choose(shownRoom.id) } },
                                            roomCalls = groupCalls?.takeIf { showingActiveRoom && shownRoom.group != null },
                                            groupBanner = if (showingActiveRoom && shownRoom.group != null && groupCalls != null) ({
                                                val info = groupCalls.banners.collectAsState().value[shownRoom.id]
                                                if (info != null) GroupCallBanner(info, ownId) {
                                                    groupCalls.join(shownRoom.id, info.id)
                                                }
                                            }) else null,
                                            onOpenCalls = if (canCall && showingActiveRoom) ({
                                                onComposerToolsChange(shownRoom.id, false)
                                                keyboard?.hide()
                                                focus.clearFocus(force = true)
                                                onTypingActivity(shownRoom.id, false)
                                                chooseCall = true
                                            }) else null,
                                            fileDraft = chatFileDraft?.takeIf { it.roomId == shownRoom.id },
                                            onReviewChatMedia = onReviewChatMedia,
                                            visualOwner = ownId,
                                            loadInlineFile = loadInlineFile,
                                            coverKey = coverKey,
                                            fileProgress = chatFileProgress?.takeIf { it.roomId == shownRoom.id },
                                            attachmentUploads = chatAttachmentUploads,
                                            onQueuedAttachmentAction = onQueuedChatAttachmentAction?.let { action ->
                                                { messageId, value -> action(shownRoom.id, messageId, value) }
                                            },
                                            onClearFile = { onClearChatFile(shownRoom.id) },
                                            onReportMessage = onReportMessage?.takeIf { showingActiveRoom }?.let { report ->
                                                { event, category -> report(shownRoom.id, event, category) }
                                            },
                                            onRecallMessage = onRecallMessage?.let { recall -> { event -> recall(shownRoom.id, event) } },
                                            redactionRevision = chat.redactionRevision,
                                            lastRedactedEventId = chat.lastRedactedEventId,
                                            onOpenFile = onOpenChatFile?.let { open ->
                                                { eventId, action -> open(shownRoom.id, eventId, action) }
                                            },
                                            groupRoster = groupRoster?.takeIf { it.roomId == shownRoom.id },
                                            historySearch = historySearch.takeIf { showingActiveRoom },
                                            historySearchOpen = showingActiveRoom && historySearchOpen,
                                            archivedHit = archivedHit.takeIf { showingActiveRoom },
                                            onDismissArchivedHit = { if (showingActiveRoom) archivedHit = null },
                                            beforeJoin = historyLookup?.groupHistory?.takeIf {
                                                showingActiveRoom && shownRoom.group != null && archivedRoom == null
                                            },
                                            beforeJoinVisit = groupVisit.takeIf { showingActiveRoom },
                                            openBeforeJoin = { if (showingActiveRoom) groupVisit = it },
                                            onDismissHistorySearch = { if (showingActiveRoom) historySearchOpen = false },
                                            historyFiltersAvailable = historyLookup != null,
                                            historyThumbnail = historyLookup?.let { lookup ->
                                                { message -> lookup.cachedThumbnail(shownRoom.id, message) }
                                            },
                                            onSearchHistory = searchHistory?.let { search ->
                                                { query, after -> search(shownRoom.id, query, after) }
                                            },
                                        )
                                    }
                                    shown.roomId != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        AppText(stringResource(Res.string.home_loading_chat), color = colors.muted)
                                    }
                                    shown.route == HomeRoute.ADD_CONTACT -> AddContact(chat.busy, onRequestContact, topPadding = topPadding)
                                    shown.route == HomeRoute.CONTACT_REQUESTS -> key(ownId, requestVisit) {
                                        ContactRequestsPage(
                                            chat.rooms, ownLabel, avatar.location, chat.busy, onAcceptContact, onDeclineContact, topPadding,
                                            onRefreshInvitation.takeIf { activeForeground && route == HomeRoute.CONTACT_REQUESTS },
                                            applications = applications.rooms,
                                            reviewSnapshot = if (shown == page) applications.receipt else null,
                                            onReviewsViewed = applications.onViewed,
                                            initialGroups = requestedGroupTab,
                                            reviewGroup = { if (reviewingRequests && activeForeground) reviewingGroup = it },
                                            refreshingGroups = reviews.requested,
                                            groupRefreshFailed = reviews.failed,
                                            refreshGroups = if (canRefreshApplications && reviewingRequests) reviews::refresh else null,
                                        )
                                    }
                                    shown.route == HomeRoute.CONTACT_UPDATES -> key(
                                        ownId, requestedUpdate, requestedUpdate != null && contactUpdates.isEmpty(),
                                    ) {
                                        ContactUpdatesPage(
                                            contactUpdates, chat.rooms, ownId, topPadding,
                                            initialUpdate = requestedUpdate,
                                            active = activeForeground && shown == page,
                                            onRead = onReadContactUpdates,
                                            openRoom = openRoom,
                                            openProfile = moments?.let { home ->
                                                { user -> home.action(MomentsAction.Open(MomentsRoute.Profile(user))) }
                                            },
                                        )
                                    }
                                    shown.route == HomeRoute.CREATE_GROUP && onCreateGroup != null -> {
                                        rememberExitValue(ownId, groupDraft.takeIf { creatingGroup })?.let { draft ->
                                            GroupCreationPage(shareDestinations, chat.busy, { title, peers ->
                                                if (creatingGroup) onCreateGroup(title, peers)
                                            }, topPadding, ownId, chat.directory, draft)
                                        }
                                    }
                                    shown.route == HomeRoute.GROUP_MEMBERS ->
                                        GroupMembersPage(
                                            groupRoster?.takeIf { it.roomId == shown.contextRoomId }, contextRoom, chat.busy,
                                            onPickGroupAvatar, onRemoveGroupAvatar, topPadding,
                                        )
                                    shown.route == HomeRoute.CHAT_LOCATION && contextRoom != null &&
                                        contextRoom.id == roomId && (route != shown.route || shown == page) -> {
                                        val live = chatLocation?.takeIf { shown == page && it.state.roomId == contextRoom.id }
                                        rememberExitValue(ownId, live?.state)?.let { state ->
                                            ChatLocationPage(
                                                live ?: ChatLocationActions(state, {}, { _, _ -> }, {}),
                                                if (contextRoom.isSelf) ownLabel else contextRoom.label, topPadding,
                                            )
                                        }
                                    }
                                    shown.route == HomeRoute.SHARE_TARGETS && (route != shown.route || shown == page) -> {
                                        val live = chatShareTargets?.takeIf { shown == page && it.requestId == shown.shareRequestId }
                                        rememberExitValue(ownId, live)?.let { state ->
                                            ChatShareTargetsPage(
                                                state,
                                                if (state.forwarding) shareDestinations else chat.rooms,
                                                { ids -> if (live != null) onConfirmChatShare(ids) },
                                                { if (live != null) onCancelChatShare() },
                                                topPadding,
                                            )
                                        }
                                    }
                                    shown.route == HomeRoute.APPEARANCE -> AppearancePage(
                                        appearance, wallpaperAvailable, onAppearanceChange, language, onLanguageChange, topPadding = topPadding,
                                    )
                                    shown.route == HomeRoute.PRIVACY_SETTINGS -> PrivacySettingsPage(
                                        appearance.privacy, topPadding, ownId = ownId, rooms = rooms, styles = conversationStyles,
                                        discovery = contactDiscovery?.let { service -> { DiscoverySettings(service, ownId) } },
                                    ) { onAppearanceChange(appearance.copy(privacy = it)) }
                                    shown.route == HomeRoute.OTHER_SETTINGS -> OtherSettingsPage(topPadding, appearance.webDestination) {
                                        if (shown == page) onAppearanceChange(appearance.copy(webDestination = it))
                                    }
                                    shown.route == HomeRoute.CHAT_SETTINGS -> ChatSettingsPage(
                                        settings = appearance.chat,
                                        topPadding = topPadding,
                                        listState = chatSettingsList,
                                        migrationAvailable = chatStorage?.migration != null,
                                        openStorage = if (chatStorage == null) null else { destination ->
                                            if (shown == page) onRouteChange(destination)
                                        },
                                        onChange = { onAppearanceChange(appearance.copy(chat = it)) },
                                    )
                                    shown.route == HomeRoute.CHAT_STORAGE_LOCAL -> chatStorage?.let {
                                        LocalChatStoragePage(it, topPadding, active = shown == page && activeForeground)
                                    }
                                    shown.route == HomeRoute.CHAT_MIGRATION -> chatStorage?.migration?.let {
                                        LocalMigrationPage(it, topPadding, shown == page, activeForeground,
                                            onRestoreChatHistory, onRestoreHistoryPhrase)
                                    }
                                    shown.route == HomeRoute.CHAT_STORAGE_CLOUD -> chatStorage?.let {
                                        CloudChatStoragePage(
                                            it, topPadding, active = shown == page && activeForeground,
                                            onTransfer = onRestoreChatHistory, onUsePhrase = onRestoreHistoryPhrase,
                                        )
                                    }
                                    shown.route == HomeRoute.NOTIFICATIONS && notificationActions != null ->
                                        NotificationSettingsPage(notificationActions, topPadding)
                                    shown.route == HomeRoute.PERMISSIONS && permissionActions != null -> PermissionsPage(
                                        permissionActions, notificationActions?.preferences,
                                        onNotifications = { onRouteChange(HomeRoute.NOTIFICATIONS) }, topPadding = topPadding,
                                    )
                                    shown.route == HomeRoute.AI_SETTINGS && aiSettings != null ->
                                        AiSettingsPage(aiSettings, onAiSettings, topPadding = topPadding,
                                            agent = agent?.takeIf { shown == page && route == HomeRoute.AI_SETTINGS && activeForeground },
                                            harness = harness?.takeIf { shown == page && route == HomeRoute.AI_SETTINGS && activeForeground })
                                    shown.route == HomeRoute.MOMENTS && moments != null && shown.momentsRoute != null ->
                                        // The same post can be on screen twice at different back stack depths.
                                        momentsPages.SaveableStateProvider("${shown.momentsDepth}:${shown.momentsRoute.pageStateKey()}") {
                                            val friendRoom = moments.state.profileChatRoom(ownId, rooms)?.takeIf { features.chat }
                                            val createSelf = onRequestSelfChat?.takeIf {
                                                features.chat && ownId.isNotBlank() && moments.state.ownUserId == ownId &&
                                                    moments.state.route == MomentsRoute.Profile(ownId) &&
                                                    moments.state.profile?.user?.userId == ownId
                                            }
                                            val profile = moments.state.profile?.user
                                            val share = profileCards?.takeIf {
                                                features.chat && ownId.isNotBlank() && it.ownerId == ownId &&
                                                    shown == page && moments.state.ownUserId == ownId &&
                                                    profile != null && profile.userId.isNotBlank() &&
                                                    shown.momentsRoute == MomentsRoute.Profile(profile.userId) &&
                                                    moments.state.route == shown.momentsRoute &&
                                                    (it.administrator || (profile.userId != ownId && friendRoom != null)) &&
                                                    it.isCurrent()
                                            }
                                            val card = if (share == null || profile == null) null else
                                                io.github.kangqiovo.rinlo.chat.DirectContactCard(
                                                    profile.userId, profile.nickname, profile.avatarUrl,
                                                )
                                            var selecting by remember(ownId, card, share?.administrator) { mutableStateOf(false) }
                                            if (selecting && card != null && share != null) {
                                                key(ownId, card, share.administrator) {
                                                    ShareToChatsPage(
                                                        rooms = rooms,
                                                        title = stringResource(Res.string.chat_card_send),
                                                        card = card,
                                                        isCurrent = share.isCurrent,
                                                        enqueue = { destination -> share.send(destination, card) },
                                                        onBack = { selecting = false },
                                                    )
                                                }
                                            }
                                            RetainedMomentsPage(shown.momentsRoute, moments, topPadding, ownNickname = nickname.value,
                                                presence = presence, visible = shown == page, foreground = activeForeground,
                                                onCopyAccount = onCopyAccount,
                                                onMediaPublish = {
                                                    // The editor can come from a profile in a conversation.
                                                    // Returning to TABS alone would hide upload progress behind that room.
                                                    selectedTab = HomeTab.MOMENTS
                                                    if (roomId != null) onCloseRoom()
                                                },
                                                onShareContact = if (card == null) null else ({
                                                    if (activeForeground && share?.isCurrent?.invoke() == true) selecting = true
                                                }),
                                                onMessageContact = if (friendRoom == null && createSelf == null) null else ({
                                                    if (shown == page && activeForeground && !chat.busy) {
                                                        if (friendRoom != null) openRoom(friendRoom.id) else {
                                                            if (roomId != null) onCloseRoom()
                                                            createSelf?.invoke(ownId)
                                                        }
                                                        onRouteChange(HomeRoute.TABS)
                                                        selectedTab = HomeTab.MESSAGES
                                                        if (features.moments) moments.action(MomentsAction.Open(MomentsRoute.Feed))
                                                    }
                                                }))
                                        }
                                    shown.route == HomeRoute.APP_UPDATES && appUpdates != null && aboutInfo != null ->
                                        AppUpdatePage(appUpdates, aboutInfo, topPadding, choosingSource) { choosingSource = false }
                                    shown.route == HomeRoute.APP_UPDATE_HISTORY && appUpdates != null && aboutInfo != null ->
                                        ReleaseHistory(appUpdates, aboutInfo, topPadding) { onRouteChange(HomeRoute.APP_UPDATES) }
                                    shown.route.aboutTitle != null && aboutInfo != null ->
                                        AboutPage(shown.route, aboutInfo, onRouteChange, aboutLogo, topPadding = topPadding, updates = appUpdates)
                                    shown.route == HomeRoute.AUTHENTICATOR && authenticatorActions != null ->
                                        AuthenticatorPage(
                                            authenticatorActions,
                                            accountId = ownId.removePrefix("@").substringBefore(':'),
                                            clearEntryGeneration = authenticatorClearEntryGeneration,
                                            topPadding = topPadding,
                                        )
                                    shown.route == HomeRoute.TRUSTED_APPROVAL ->
                                        TrustedApprovalSettingsPage(topPadding, trustedApprovalSettings)
                                    shown.route == HomeRoute.ADMIN && currentAdmin != null -> AdminMenu(topPadding, currentAdmin.state) { section ->
                                        currentAdmin.actions.load(section, 1, "", false, AdminAccountFilter.ALL)
                                        onRouteChange(HomeRoute.ADMIN_SECTION)
                                    }
                                    shown.route == HomeRoute.ADMIN_SECTION && currentAdmin != null &&
                                        shown.adminSection == currentAdmin.state.section -> AdminPage(
                                            currentAdmin, topPadding, foreground = activeForeground && shown == page,
                                        )
                                    shown.route == HomeRoute.EDIT_NICKNAME && onSaveNickname != null -> key(ownId) {
                                        // Keep even the field's internal text state out of Android saved state.
                                        CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                                            NicknameEditor(
                                                profile = nickname,
                                                draft = nicknameDraft,
                                                onSave = onSaveNickname,
                                                onClose = { onRouteChange(HomeRoute.PROFILE_DETAILS) },
                                                topPadding = topPadding,
                                            )
                                        }
                                    }
                                    shown.route == HomeRoute.EDIT_AVATAR && onChooseAvatar != null -> AvatarEditor(
                                        label = accountDisplayName(nickname.value, ownId),
                                        state = avatar,
                                        onChoose = onChooseAvatar,
                                        onRemove = onRemoveAvatar,
                                        onReload = onRefreshAvatar,
                                        topPadding = topPadding,
                                    )
                                    shown.route == HomeRoute.PROFILE_DETAILS -> ProfileDetailsPage(
                                        ownId = ownId, topPadding = topPadding, nickname = nickname, avatar = avatar,
                                        presenceStatus = presence?.statuses?.get(ownId),
                                        onEditAvatar = onChooseAvatar?.let { { onRouteChange(HomeRoute.EDIT_AVATAR) } },
                                        onEditNickname = onSaveNickname?.let { { onRouteChange(HomeRoute.EDIT_NICKNAME) } },
                                        onCopyAccount = onCopyAccount,
                                        onBindEmail = verifiedEmailActions?.let { { onRouteChange(HomeRoute.VERIFIED_EMAIL) } },
                                        legacyEmail = legacyEmail,
                                        onManageDevices = if (onRefreshDevices == null || onRevokeDevice == null) null else {
                                            { onRouteChange(HomeRoute.DEVICES) }
                                        },
                                        onSignOut = onSignOut,
                                        signOutFailed = signOutFailed,
                                        onSwitchAccount = onSelectSavedAccount?.let { { onRouteChange(HomeRoute.ACCOUNT_SWITCHER) } },
                                        isAdministrator = administration?.state?.administratorId == ownId,
                                        accountDeletion = accountDeletion,
                                        onPublicProfile = moments?.let { home ->
                                            { home.action(MomentsAction.Open(MomentsRoute.Profile(ownId))) }
                                        },
                                    )
                                    shown.route == HomeRoute.ACCOUNT_SWITCHER && onSelectSavedAccount != null && onAddStoredAccount != null ->
                                        AccountSwitchPage(
                                            accounts = switchableAccounts,
                                            activeUserId = ownId,
                                            busy = false,
                                            onSwitch = onSelectSavedAccount,
                                            onAdd = onAddStoredAccount,
                                            topPadding = topPadding,
                                            switchFailed = accountSwitchFailed,
                                        )
                                    shown.route == HomeRoute.VERIFIED_EMAIL && verifiedEmailActions != null ->
                                        key(ownId, verifiedEmailActions) {
                                            VerifiedEmailPage(verifiedEmailActions, topPadding = topPadding, legacy = legacyEmail)
                                        }
                                    shown.route == HomeRoute.DEVICES && onRefreshDevices != null && onRevokeDevice != null -> DevicesPage(
                                        state = devices,
                                        password = devicePassword,
                                        onPasswordChange = onDevicePasswordChange,
                                        onRefresh = { onRefreshDevices(true) },
                                        onRevoke = onRevokeDevice,
                                        onDismissRevokeIssue = onDismissRevokeIssue,
                                        currentDeviceSecurity = currentDeviceSecurity,
                                        topPadding = topPadding,
                                    )
                                    shown.route == HomeRoute.TABS && shown.tab == null ->
                                        Box(Modifier.fillMaxSize().padding(top = topPadding), contentAlignment = Alignment.Center) {
                                            AppText(stringResource(Res.string.tablet_select_conversation), color = colors.muted)
                                        }
                                    shown.tab != null -> tabState.SaveableStateProvider(shown.tab.name) {
                                        when (shown.tab) {
                                            HomeTab.MESSAGES, HomeTab.CONTACTS ->
                                                if (!showConversationList) roomList(shown.tab, shownDockClearance, shown != page)
                                            HomeTab.MOMENTS -> if (moments != null) {
                                                RetainedMomentsPage(MomentsRoute.Feed, moments, topPadding, shownDockClearance, feedListState = feedScroll, ownNickname = nickname.value,
                                                    presence = presence, visible = shown == page, foreground = activeForeground)
                                                if (shown == page && jump?.isActive == true && moments.state.feed.loading &&
                                                    moments.state.feed.items.isNotEmpty()) {
                                                    Row(Modifier.fillMaxWidth().padding(top = topPadding).background(colors.background)
                                                        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        AppProgress(Modifier.weight(1f))
                                                        AppButton(stringResource(Res.string.nickname_cancel), { jump?.cancel() },
                                                            primary = false, compact = true)
                                                    }
                                                }
                                            }
                                            HomeTab.PROFILE -> HomeProfileMenu(
                                                ownId = ownId,
                                                topPadding = topPadding,
                                                bottomPadding = shownDockClearance,
                                                onAppearance = { onRouteChange(HomeRoute.APPEARANCE) },
                                                onDiagnostics = onDiagnostics,
                                                nickname = nickname,
                                                avatar = avatar,
                                                onViewProfile = { onRouteChange(HomeRoute.PROFILE_DETAILS) },
                                                onPermissions = permissionActions?.let { { onRouteChange(HomeRoute.PERMISSIONS) } },
                                                onAiSettings = aiSettings?.let { { onRouteChange(HomeRoute.AI_SETTINGS) } },
                                                onChatSettings = { onRouteChange(HomeRoute.CHAT_SETTINGS) },
                                                onOtherSettings = { onRouteChange(HomeRoute.OTHER_SETTINGS) },
                                                onPrivacySettings = { onRouteChange(HomeRoute.PRIVACY_SETTINGS) },
                                                presenceStatus = presence?.statuses?.get(ownId),
                                                onPendingApproval = onPendingApproval,
                                                onAdministration = currentAdmin?.let { { onRouteChange(HomeRoute.ADMIN) } },
                                                pendingAppeals = verifiedAdmin?.state?.pendingAppeals,
                                                updateAvailable = appUpdates?.state?.candidate != null,
                                                onAbout = if (aboutInfo == null) null else {
                                                    { onRouteChange(HomeRoute.ABOUT) }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (groupDirectory != null && contactGroup != null) {
                rooms.firstOrNull { it.id == contactGroup && it.group != null && it.membership == DirectMembership.JOINED }
                    ?.let { GroupProfilePreview(groupDirectory, it, onMembers = null) { contactGroup = null } }
            }
            if (groupDirectory != null && activeForeground && route == HomeRoute.TABS && tab == HomeTab.CONTACTS) {
                if (addingGroup) AddGroupDialog(groupDirectory, chat.rooms, !chat.busy, { addingGroup = false }) { selected ->
                    if (!chat.busy) openRoom(selected.id)
                }
            }
            if (groupDirectory != null && activeForeground && reviewingRequests) {
                reviewingGroup?.let { id ->
                    val selected = applications.rooms.firstOrNull { it.id == id }
                    if (selected != null) GroupProfileDialog(groupDirectory, selected) { reviewingGroup = null }
                    else LaunchedEffect(id) { reviewingGroup = null }
                }
            }
            RinloDialog(
                placement = DialogPlacement.Bottom,
                show = showContactActions && route == HomeRoute.TABS,
                onDismiss = { showContactActions = false }, title = stringResource(Res.string.contact_actions_title)) {
                RinloDialogAction(stringResource(Res.string.home_add_contact), {
                    showContactActions = false
                    addContact()
                }, primary = true, modifier = Modifier.fillMaxWidth())
                if (groupDirectory != null) RinloDialogAction(stringResource(Res.string.group_add_by_number), {
                    showContactActions = false
                    addingGroup = true
                }, modifier = Modifier.fillMaxWidth())
                if (onCreateGroup != null) RinloDialogAction(stringResource(Res.string.group_create), {
                    showContactActions = false
                    createGroup()
                }, modifier = Modifier.fillMaxWidth())
                RinloDialogAction(stringResource(Res.string.nickname_cancel), { showContactActions = false },
                    modifier = Modifier.fillMaxWidth())
            }
            modalContent(chatPhotoViewerRoom != null && chatPhotoViewerRoom == roomId)
            if (activeForeground) verifiedAdmin?.state?.waiting?.let { AdminWaitingDialog(it) }
        }
    }
}

private val HomeRoute.aboutTitle: StringResource?
    get() = when (this) {
        HomeRoute.ABOUT -> Res.string.about_title
        HomeRoute.APP_CREDITS -> Res.string.about_acknowledgements
        HomeRoute.APP_PRIVACY -> Res.string.about_security
        HomeRoute.APP_AUTHOR -> Res.string.about_author
        HomeRoute.APP_UPDATES -> Res.string.app_update_title
        HomeRoute.APP_UPDATE_HISTORY -> Res.string.app_update_history
        else -> null
    }

/** Scoped to this composition (one page visit). Retain only UI data, never commands or media. */
@Composable
private fun <T : Any> rememberExitValue(owner: String, current: T?): T? {
    var previous by remember(owner) { mutableStateOf<T?>(null) }
    if (current != null) SideEffect { previous = current }
    return current ?: previous
}

private class RoomListState(val scroll: LazyListState, query: MutableState<String>) {
    var query by query
    var order by mutableStateOf(ContactOrder.RECENT)
    var initialized by mutableStateOf(false)
}

@Composable
private fun rememberRoom(rooms: List<DirectRoom>, roomId: String?): DirectRoom? =
    if (roomId == null) null else remember(rooms, roomId) { rooms.firstOrNull { it.id == roomId } }

// Self presence is published locally, independently of viewport lookups for other users.
private fun DirectRoom.rowPresence(ownId: String, presence: RinloPresenceActions?): RinloPresenceStatus? {
    if (membership != DirectMembership.JOINED || group != null) return null
    return presence?.statuses?.get(if (isSelf) ownId else peerId)
}

private class MessageRows(
    rooms: List<DirectRoom>, state: RoomListState, ownLabel: String,
    val styles: ConversationStyles?, revealHidden: Boolean, val callStarts: Map<String, Long>,
) {
    private val recent by lazy {
        rooms.filter { it.membership == DirectMembership.JOINED || it.membership == DirectMembership.ARCHIVED }
    }
    val conversations by derivedStateOf { orderedConversations(recent, callStarts, styles) }
    val searchable by derivedStateOf {
        conversations.filter { it.inSearchScope() && (revealHidden || styles?.get(it.id)?.hidden != true) }
    }

    fun movePins(ids: List<String>) {
        // Invisible pinned rows keep their absolute places when the hidden folder is closed.
        val visible = filtered.takeWhile { it.pinned }.map { it.id }
        if (ids.size != visible.size || ids.toSet() != visible.toSet()) return
        val moved = ids.toSet()
        val replacement = ids.iterator()
        styles?.setPinnedOrder(conversations.takeWhile { it.pinned }.map { room ->
            if (room.id in moved) replacement.next() else room.id
        })
    }
    val hidden by derivedStateOf {
        if (styles == null) emptyList() else conversations.filter {
            it.membership == DirectMembership.JOINED && styles[it.id].hidden
        }
    }
    val filtered by derivedStateOf {
        val excluded = if (revealHidden) emptySet() else hidden.mapTo(hashSetOf(), DirectRoom::id)
        val visible = if (excluded.isEmpty()) conversations else conversations.filterNot { it.id in excluded }
        visible.matchingRooms(state.query, ownLabel, styles)
    }
    val presenceUsers by derivedStateOf {
        filtered.asSequence().filter { it.group == null && !it.isSelf && it.membership == DirectMembership.JOINED }
            .associate { it.id to it.peerId }
    }
}

private fun DirectRoom.isFavorite(styles: ConversationStyles?): Boolean =
    membership == DirectMembership.JOINED && group == null && !isSelf && styles?.get(id)?.favorite == true

private class ContactRows(
    rooms: List<DirectRoom>, state: RoomListState, ownLabel: String, val styles: ConversationStyles?,
) {
    val active by lazy {
        // The same friend can have multiple joined rooms after simultaneous requests.
        // Keep the newest contact entry. All rooms are still available on the Messages tab.
        rooms.filter { it.membership == DirectMembership.JOINED }
            .distinctBy { if (it.group == null) it.peerId else it.id }
    }
    private val ordered by derivedStateOf {
        active.inContactOrder(state.order, ownLabel, styles)
    }
    val visible by derivedStateOf { ordered.matchingRooms(state.query, ownLabel, styles) }
    private val contacts by derivedStateOf { visible.filter { it.group == null } }
    val groupedContacts by derivedStateOf { contacts.partition { it.isFavorite(styles) } }
    val groups by derivedStateOf { visible.filter { it.group != null } }
    val presenceUsers by derivedStateOf { contacts.filterNot { it.isSelf }.associate { it.id to it.peerId } }
    val sameNames by lazy {
        active.asSequence().filter { it.group == null }
            .groupingBy { it.contactDisplayName(ownLabel).lowercase() }.eachCount()
    }
}

private suspend fun LazyListState.toggleFeedEdge(current: () -> MomentsHome?, canPublish: () -> Boolean) {
    if (canScrollBackward) {
        if (firstVisibleItemIndex > 40) scrollToItem(3)
        animateScrollToItem(0)
        return
    }
    val home = current() ?: return
    val load = home.loadFeedEnd
    val expected = if (load != null) load() ?: return else home.state.feed.items.size
    if (expected == 0) return
    // StateFlow delivery, composition and LazyColumn measurement are separate steps.
    // Don't scroll to the old footer while the full result is still being measured.
    val ready = withTimeoutOrNull(4_000) {
        snapshotFlow {
            val state = current()?.state
            state != null && state.route == MomentsRoute.Feed && state.ownUserId == home.state.ownUserId &&
                !state.feed.loading && !state.feed.hasMore && state.feed.items.size == expected &&
                layoutInfo.totalItemsCount == expected + 1 + (if (canPublish() && state.publication != null) 1 else 0)
        }.first { it }
    }
    if (ready != true) return
    // A one-post last page replaces the load-more row without changing the
    // item count. Wait for its height before deciding a short feed cannot scroll.
    withFrameNanos { }
    if (current()?.state?.feed?.items?.size != expected) return
    val last = layoutInfo.totalItemsCount - 1
    if (last < 0 || !canScrollForward) return
    // Skip composing intermediate media cards on long jumps.
    if (last > 40) scrollToItem(last - 3)
    animateScrollToItem(last)
    // A tall final post on a short screen can extend past the viewport even at its start.
    // Include the bottom clearance for the floating compose button and dock.
    val info = layoutInfo
    val row = info.visibleItemsInfo.lastOrNull()?.takeIf { it.index == last && last == info.totalItemsCount - 1 } ?: return
    val remaining = row.offset + row.size + info.afterContentPadding - info.viewportEndOffset
    if (remaining > 0 && canScrollForward) animateScrollBy(remaining.toFloat())
}

/** Keep the departing body matched to its own route while the controller loads the next one. */
@Composable
private fun RetainedMomentsPage(
    route: MomentsRoute,
    home: MomentsHome,
    topPadding: Dp,
    bottomPadding: Dp = 0.dp,
    feedListState: LazyListState = rememberLazyListState(),
    ownNickname: String?,
    presence: RinloPresenceActions?,
    visible: Boolean,
    foreground: Boolean,
    onCopyAccount: ((String) -> Unit)? = null,
    onMediaPublish: (() -> Unit)? = null,
    onMessageContact: (() -> Unit)? = null,
    onShareContact: (() -> Unit)? = null,
) {
    var previous by remember(home.state.ownUserId, route) { mutableStateOf<MomentsUiState?>(null) }
    val current = home.state.takeIf { it.route.navigationIdentity() == route }
    if (current != null) SideEffect { previous = current }
    val shown = current ?: previous ?: return
    val preview: (@Composable (MomentsMediaReference) -> Unit)? = when {
        visible -> home.mediaPreview
        home.mediaPreview != null -> { _ -> }
        else -> null
    }
    MomentsPage(
        shown.copy(canModeratePosts = visible && home.state.canModeratePosts),
        { action ->
            if (visible && current != null) {
                home.action(action)
                if (action == MomentsAction.Publish && shown.route is MomentsRoute.Compose &&
                    shown.postDraft.localMedia.isNotEmpty()) onMediaPublish?.invoke()
            }
        }, home.loadImage, topPadding, bottomPadding,
        feedListState = feedListState,
        presence = presence, presenceActive = visible && foreground,
        mediaPreview = preview, onExternalShare = home.onExternalShare.takeIf { visible },
        loadBanner = home.loadBanner.takeIf { visible && current != null },
        onSharePost = home.onSharePost.takeIf { visible },
        locate = home.locate.takeIf { visible && current != null },
        ownNickname = ownNickname,
        postingActive = visible && foreground && current != null,
        onCopyAccount = onCopyAccount?.let { copy -> { uid -> if (visible) copy(uid) } },
        onMessageContact = onMessageContact.takeIf { visible && current != null },
        onShareContact = onShareContact.takeIf { visible && current != null },
    )
}

/** A group can carry the same peer or nickname. Only open an existing direct room
 * confirmed by both the profile directory and the current account's chat list. */
private fun MomentsUiState.profileChatRoom(owner: String, rooms: List<DirectRoom>): DirectRoom? {
    val peer = (route as? MomentsRoute.Profile)?.userId ?: return null
    if (owner.isBlank() || ownUserId != owner || peer.isBlank() || profile?.user?.userId != peer) return null
    // The contacts directory intentionally excludes the owner's private room.
    if (peer == owner) return rooms.firstOrNull {
        it.peerId == owner && it.isSelf && it.group == null && it.membership == DirectMembership.JOINED
    }
    if (directContactStates[peer] != DirectMembership.JOINED) return null
    return rooms.firstOrNull {
        it.peerId == peer && !it.isSelf && it.group == null && it.membership == DirectMembership.JOINED
    }
}

// Swiping within an attachment group must not start a second outer page transition.
private fun MomentsRoute.navigationIdentity(): MomentsRoute {
    if (this is MomentsRoute.Search) return copy(query = "")
    if (this !is MomentsRoute.Photo || gallery.size < 2) return this
    val first = gallery.first()
    return if (imageId == first.id) this else copy(imageId = first.id, media = first)
}

private fun MomentsRoute.pageStateKey(): String = when (this) {
    MomentsRoute.Feed -> "feed"
    MomentsRoute.Activity -> "activity"
    is MomentsRoute.Compose -> "compose:${repost?.id.orEmpty()}"
    is MomentsRoute.Audience -> "audience:$postId"
    is MomentsRoute.Post -> "post:$id"
    is MomentsRoute.Comment -> "comment:$postId:$commentId"
    is MomentsRoute.Profile -> "profile:$userId"
    is MomentsRoute.Search -> "profile-search:$userId"
    is MomentsRoute.Photo -> "photo:$imageId"
    is MomentsRoute.Share -> "share:$imageId"
}

@Composable
private fun rememberRoomListState(foregroundVisit: Any? = null): RoomListState {
    val scroll = rememberLazyListState()
    val query = if (foregroundVisit == null) rememberSaveable { mutableStateOf("") }
        else remember(foregroundVisit) { mutableStateOf("") }
    return remember(scroll, query) { RoomListState(scroll, query) }
}

private fun List<DirectRoom>.matchingRooms(query: String, selfLabel: String, styles: ConversationStyles?): List<DirectRoom> {
    val needle = query.trim()
    if (needle.isEmpty()) return this
    return filter { room ->
        room.label.contains(needle, ignoreCase = true) || room.peerId.contains(needle, ignoreCase = true) ||
            room.group != null && styles?.get(room.id)?.groupAlias?.contains(needle, ignoreCase = true) == true ||
            room.localFriendAlias(styles).contains(needle, ignoreCase = true) ||
            room.isSelf && selfLabel.contains(needle, ignoreCase = true)
    }
}

@Composable
internal fun DirectoryStatus(directory: RoomDirectory) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (directory == RoomDirectory.READING) AppProgress(Modifier.fillMaxWidth())
        AppText(stringResource(if (directory == RoomDirectory.READING) Res.string.home_loading_chat
            else Res.string.home_directory_unavailable))
    }
}

// The measured rows carry only a type marker. No second room index or scan of a long inbox on scroll.
private object LockedPreviewRow

@Composable
private fun MessageList(
    banners: List<ManagedAnnouncement>,
    ownId: String,
    canSearchHistory: Boolean, history: InboxHistoryState?,
    pane: Boolean, onSearch: () -> Unit, onBack: () -> Unit,
    onHistoryHit: (InboxSelection) -> Unit,
    directory: RoomDirectory,
    rows: MessageRows, state: RoomListState, onOpen: (String) -> Unit,
    revealHidden: Boolean, toggleHidden: () -> Unit,
    ownLabel: String, ownAvatar: String?, unreadRooms: Map<String, Int>,
    topPadding: Dp, bottomPadding: Dp,
    presence: RinloPresenceActions?, presenceActive: Boolean,
    onVisibleEncryptedPreviews: ((Any, Set<String>) -> Unit)?,
    onHistoryRecovery: (() -> Unit)?,
    onTransferHistory: (() -> Unit)?,
    onRestoreHistoryPhrase: (() -> Unit)?,
) {
    val activity = key(ownId) { rememberInboxActivity(banners) }
    if (history != null) {
        Box(Modifier.fillMaxSize().padding(top = topPadding, bottom = bottomPadding)) {
            InboxHistory(history, ownLabel, rows.styles, state.query, { state.query = it },
                active = presenceActive, backInPane = pane, onBack = onBack, onOpen = onHistoryHit)
        }
    } else if (rows.conversations.isEmpty()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding),
        ) {
            if (banners.isNotEmpty()) item("inbox-banners") {
                InboxBannerStrip(banners, activity, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
            }
            if (onHistoryRecovery != null) item("historyRecovery") {
                Box(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp)) {
                    HistoryRecoveryCard(onHistoryRecovery, onTransferHistory, onRestoreHistoryPhrase)
                }
            }
            if (directory != RoomDirectory.READY) item("loading") { DirectoryStatus(directory) }
            else item("empty") {
                EmptyState(
                    icon = HomeTab.MESSAGES.icon,
                    title = stringResource(Res.string.home_no_conversations),
                    detail = stringResource(Res.string.chat_messages_empty_tip),
                )
            }
        }
    } else {
        val colors = LocalRinloColors.current
        val filtered = rows.filtered
        val reorderPinned: ((List<String>) -> Unit)? =
            if (rows.styles != null && state.query.isBlank() && filtered.getOrNull(1)?.pinned == true) rows::movePins else null
        val presenceUsers = rows.presenceUsers
        val drag = rememberPinnedDrag(state.scroll, filtered, reorderPinned)
        val displayed = remember(filtered, drag, drag?.order) { drag?.display(filtered) ?: filtered }
        ReportPresenceViewport(presence, presenceActive, state.scroll, presenceUsers, topPadding, bottomPadding)
        if (onVisibleEncryptedPreviews != null && !LocalRinloAppearance.current.privacy.hideListPreviews && drag?.active == null) {
            ReportVisibleRows(ownId, state.scroll, topPadding, bottomPadding, onVisibleEncryptedPreviews, settledOnly = true) { id, row ->
                id.takeIf { row.contentType === LockedPreviewRow && rows.styles?.get(id)?.privatePreview != true }
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().pinnedReorder(drag),
            state = state.scroll,
            contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = bottomPadding + 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (LocalRinloAppearance.current.compact) 6.dp else 10.dp),
        ) {
            item("search") {
                AppSearchField(state.query, { if (it.length <= 4096) state.query = it },
                    stringResource(if (canSearchHistory) Res.string.inbox_search_hint else Res.string.home_search_conversations),
                    modifier = Modifier.fillMaxWidth(), onSubmit = onSearch.takeIf { canSearchHistory && state.query.isNotBlank() })
            }
            if (state.query.isBlank() && banners.isNotEmpty()) item("inbox-banners") {
                InboxBannerStrip(banners, activity)
            }
            if (canSearchHistory && state.query.isNotBlank()) item("search-history") {
                AppCard(Modifier.fillMaxWidth()) {
                    SettingsRow(title = stringResource(Res.string.inbox_search_title), icon = SettingsIcon.SEARCH, onClick = onSearch)
                }
            }
            if (onHistoryRecovery != null) item("historyRecovery") {
                HistoryRecoveryCard(onHistoryRecovery, onTransferHistory, onRestoreHistoryPhrase)
            }
            if (rows.hidden.isNotEmpty()) item("hidden") {
                val unread = chatBadgeTotal(rows.hidden, unreadRooms)
                SettingsGroup {
                    SettingsRow(
                        title = stringResource(if (revealHidden) Res.string.room_hidden_close else Res.string.room_hidden_folder),
                        icon = SettingsIcon.ROOMS,
                        value = if (unread > 0) stringResource(Res.string.room_hidden_unread, unread) else rows.hidden.size.toString(),
                        showArrow = false,
                        onClick = toggleHidden,
                    )
                }
            }
            items(displayed, key = { it.id }, contentType = { room ->
                if (room.membership == DirectMembership.JOINED && !room.localHistoryCleared && !room.previewPending &&
                    room.preview?.status == DirectMessageStatus.ENCRYPTED
                ) LockedPreviewRow else null
            }) { room ->
                val status = room.rowPresence(ownId, presence)
                DraggablePinnedRow(room, drag) {
                    ConversationRoomRow(room, ownLabel, ownAvatar, room.rowUnreadCount(unreadRooms),
                        onClick = { onOpen(room.id) }, presence = status, style = rows.styles?.get(room.id),
                        groupStartedAt = rows.callStarts[room.id].takeIf { room.group != null && room.membership == DirectMembership.JOINED },
                        friendAlias = room.localFriendAlias(rows.styles))
                }
            }
            if (filtered.isEmpty() && (rows.hidden.isEmpty() || state.query.isNotBlank())) {
                item("empty") {
                    AppText(stringResource(Res.string.home_no_matching_conversations), modifier = Modifier.padding(20.dp), color = colors.muted)
                }
            }
        }
    }
}

private class ApplicationInbox {
    var revision by mutableStateOf(0L)
    var requested by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var pending by mutableStateOf(emptySet<String>())

    fun refresh() {
        if (!requested) requestSnapshot()
    }

    // A request already in flight can predate the application behind this tap.
    fun requestSnapshot() {
        failed = false
        requested = true
        revision++
    }
}

private data class GroupApplicationRows(
    val rooms: List<DirectRoom>,
    val receipt: GroupInboxSnapshot?,
    val onViewed: (GroupInboxSnapshot) -> Unit,
)

@Composable
private fun rememberGroupApplications(
    state: ApplicationInbox, directory: GroupDirectory?, rooms: List<DirectRoom>, visible: Boolean, contacts: Boolean,
    canAcknowledge: Boolean, onViewed: (GroupInboxSnapshot) -> Unit,
): GroupApplicationRows {
    val managed = remember(rooms) {
        rooms.filter { it.membership == DirectMembership.JOINED &&
            (it.group?.role == GroupRole.OWNER || it.group?.role == GroupRole.ADMIN) }
    }
    val delegated = remember(managed) {
        managed.filter { it.group?.role == GroupRole.ADMIN }.mapTo(mutableSetOf()) { it.id }
    }
    val owned = remember(managed) {
        managed.filter { it.group?.role == GroupRole.OWNER }.mapTo(mutableSetOf()) { it.id }
    }
    val hasRooms = managed.isNotEmpty()
    // Keep the badge while refreshing, but never acknowledge a previous session,
    // a stale permission projection or a failed lookup as a visit to Group Requests.
    var receipt by remember(state, visible, contacts, delegated, owned, state.revision) {
        mutableStateOf<GroupInboxSnapshot?>(null)
    }
    LaunchedEffect(state, visible, contacts, delegated, owned, state.revision) {
        if (directory == null || !hasRooms || !visible) {
            state.requested = false
            if (!hasRooms) state.pending = emptySet()
            return@LaunchedEffect
        }
        if (!contacts) delay(3_000)
        var backoff = 15_000L
        while (isActive) {
            var retry = false
            try {
                val fresh = directory.inboxSnapshot(delegated)
                ensureActive()
                val allowed = fresh.rooms.filterTo(mutableSetOf()) { it in owned || it in delegated }
                state.pending = allowed
                receipt = if (allowed.isEmpty()) null else GroupInboxSnapshot(allowed, fresh.revisions.filterKeys { it in allowed })
                state.failed = false
                backoff = 15_000L
            } catch (error: io.github.kangqiovo.rinlo.chat.GroupDirectoryException) {
                ensureActive()
                receipt = null
                if (error.reason == io.github.kangqiovo.rinlo.chat.GroupDirectoryError.NOT_FOUND ||
                    error.reason == io.github.kangqiovo.rinlo.chat.GroupDirectoryError.FORBIDDEN
                ) state.pending = emptySet()
                if (state.requested) state.failed = true
                retry = true
                if (error.reason == io.github.kangqiovo.rinlo.chat.GroupDirectoryError.LIMITED) backoff = 60_000L
            }
            state.requested = false
            // One group count per room. Keep other tabs current without fetching profiles or extending search.
            delay(when {
                retry -> backoff.also { backoff = (backoff * 2).coerceAtMost(120_000) }
                !contacts -> 90_000L
                state.pending.isNotEmpty() -> 12_000L
                else -> 30_000L
            })
        }
    }
    val rows = remember(managed, state.pending) { managed.filter { it.id in state.pending } }
    return GroupApplicationRows(rows, receipt.takeIf { canAcknowledge && !state.requested }, onViewed)
}

@Composable
private fun ContactList(
    ownId: String,
    directory: RoomDirectory,
    rows: ContactRows, state: RoomListState, onOpen: (String) -> Unit, onAdd: () -> Unit,
    incomingRequestCount: Int,
    unreadUpdates: Int,
    reviews: ApplicationInbox,
    canRefresh: Boolean,
    presence: RinloPresenceActions?, presenceActive: Boolean,
    onOpenInbox: (HomeRoute) -> Unit,
    ownLabel: String, ownAvatar: String?,
    topPadding: Dp, bottomPadding: Dp,
) {
    val colors = LocalRinloColors.current
    val preferred = rows.styles?.contactOrder ?: ContactOrder.RECENT
    LaunchedEffect(state, rows.styles, preferred) {
        if (!state.initialized || rows.styles != null) {
            state.order = preferred
            state.initialized = true
        }
    }
    val (favorites, contacts) = rows.groupedContacts
    val groups = rows.groups
    val sameNames = rows.sameNames
    ReportPresenceViewport(presence, presenceActive, state.scroll, rows.presenceUsers, topPadding, bottomPadding)
    if (reviews.failed && canRefresh && !reviews.requested) {
        OperationIssueDialog(stringResource(Res.string.group_requests_refresh_failed), retry = { reviews.refresh() })
    }
    AppPullToRefresh(reviews.requested, {
        if (canRefresh) reviews.refresh()
    }, Modifier.fillMaxSize(), topPadding, canRefresh = canRefresh) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state.scroll,
            contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = bottomPadding + 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (LocalRinloAppearance.current.compact) 6.dp else 10.dp),
        ) {
            item("contact-inboxes") {
                AppCard(Modifier.fillMaxWidth()) {
                    SettingsRow(
                        title = stringResource(Res.string.contact_requests_title),
                        icon = SettingsIcon.INVITES,
                        trailing = if (incomingRequestCount > 0) ({
                            Box(Modifier.padding(end = 8.dp)) { ContactRequestBadge(incomingRequestCount) }
                        }) else null,
                        onClick = { onOpenInbox(HomeRoute.CONTACT_REQUESTS) },
                    )
                    SettingsRow(
                        title = stringResource(Res.string.contact_updates_title),
                        icon = SettingsIcon.NOTIFICATIONS,
                        trailing = if (unreadUpdates > 0) ({
                            ContactUpdateBadge(unreadUpdates)
                        }) else null,
                        onClick = { onOpenInbox(HomeRoute.CONTACT_UPDATES) },
                    )
                }
            }
            if (rows.active.isNotEmpty() || state.query.isNotBlank()) {
                item("search") {
                    AppSearchField(state.query, { state.query = it }, stringResource(Res.string.home_search_contacts), modifier = Modifier.fillMaxWidth())
                }
            }
            if (rows.active.size > 1) item("contact-order") {
                AppCard(Modifier.fillMaxWidth()) {
                    SettingsChoice(
                        stringResource(Res.string.contacts_sort), SettingsIcon.RANK,
                        listOf(stringResource(Res.string.contacts_recent), stringResource(Res.string.contacts_oldest),
                            stringResource(Res.string.contacts_name_asc), stringResource(Res.string.contacts_name_desc)),
                        state.order.ordinal,
                    ) { index ->
                        val order = ContactOrder.entries[index]
                        state.order = order
                        rows.styles?.setContactOrder(order)
                    }
                }
            }
            fun friends(key: String, entries: List<DirectRoom>, favorite: Boolean) {
                if (entries.isEmpty()) return
                item(key) {
                    AppSectionTitle(stringResource(if (favorite) Res.string.room_favorite else Res.string.tab_contacts))
                }
                items(entries, key = { it.id }) { room ->
                    ContactRoomRow(room, ownLabel, ownAvatar,
                        presence = room.rowPresence(ownId, presence),
                        friendAlias = room.localFriendAlias(rows.styles),
                        showAccountNumber = (sameNames[room.contactDisplayName(ownLabel).lowercase()] ?: 0) > 1,
                        onClick = { onOpen(room.id) })
                }
            }
            friends("favorites", favorites, true)
            friends("contacts", contacts, false)
            if (groups.isNotEmpty()) {
                item("groups") { AppSectionTitle(stringResource(Res.string.group_chats)) }
                items(groups, key = { it.id }) { room ->
                    val alias = rows.styles?.get(room.id)?.groupAlias.orEmpty()
                    ContactRoomRow(if (alias.isBlank()) room else room.copy(label = alias), ownLabel, ownAvatar,
                        onClick = { onOpen(room.id) })
                }
            }
            if (rows.active.isEmpty() && directory != RoomDirectory.READY) {
                item("loading") { DirectoryStatus(directory) }
            } else if (rows.visible.isEmpty()) {
                item("empty") {
                    if (state.query.isBlank()) {
                        EmptyState(HomeTab.CONTACTS.icon, stringResource(Res.string.home_no_contacts), stringResource(Res.string.friend_contact_hint), stringResource(Res.string.home_add_contact), onAdd)
                    } else {
                        AppText(stringResource(Res.string.home_no_matching_contacts), modifier = Modifier.padding(20.dp), color = colors.muted)
                    }
                }
            }
            if (directory == RoomDirectory.READY || rows.active.isNotEmpty()) {
                item("contact-totals") {
                    val count = rows.visible.count { it.group == null && !it.isSelf }
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        AppText(
                            stringResource(if (state.query.isBlank()) Res.string.contacts_total else Res.string.contacts_matches,
                                count, groups.size),
                            style = RinloType.detail, color = colors.muted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddContact(busy: Boolean, onRequestContact: (String) -> Unit, topPadding: Dp) {
    val colors = LocalRinloColors.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var contact by remember { mutableStateOf("") }
    var attempted by remember { mutableStateOf(false) }
    val identifier = normalizeContactIdentifier(contact)
    val invalidAccount = attempted && identifier == null
    val addContact: () -> Unit = {
        if (!busy) {
            attempted = true
            if (identifier != null) {
                focus.clearFocus()
                keyboard?.hide()
                onRequestContact(identifier)
            }
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topPadding + 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            AppText(stringResource(Res.string.friend_contact_hint), style = RinloType.section, modifier = Modifier.semantics { heading() })
        }
        item {
            AppField(
                value = contact,
                onValueChange = {
                    if (it.length <= 254) {
                        contact = it
                        attempted = false
                    }
                },
                label = stringResource(Res.string.friend_contact_label),
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                helper = stringResource(if (invalidAccount) Res.string.friend_contact_invalid else Res.string.friend_contact_example),
                invalid = invalidAccount,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { addContact() }),
            )
        }
        item {
            AppButton(
                label = stringResource(if (busy) Res.string.home_adding_contact else Res.string.home_add),
                onClick = addContact,
                enabled = !busy && contact.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            AppText(stringResource(Res.string.home_invitation_help), style = RinloType.detail, color = colors.muted)
        }
    }
}

@Composable
private fun NicknameEditor(
    profile: NicknameProfile, draft: NicknameDraft, onSave: (String) -> Unit, onClose: () -> Unit, topPadding: Dp,
) {
    val input = draft.text ?: profile.value.orEmpty()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val save = {
        if (!profile.saving && input.isNotBlank()) {
            focus.clearFocus()
            keyboard?.hide()
            if (profile.loaded && input == profile.value) {
                onClose()
            } else {
                draft.submittedFrom = profile
                onSave(input)
            }
        }
    }
    val submitted = draft.submittedFrom
    LaunchedEffect(submitted, profile) {
        if (submitted != null && profile !== submitted && !profile.saving && profile.loaded &&
            profile.issue == null && profile.pending == null) onClose()
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = topPadding + 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppField(
            value = input,
            onValueChange = { draft.edit(it, profile.value.orEmpty()) },
            label = stringResource(Res.string.nickname),
            modifier = Modifier.fillMaxWidth(),
            enabled = !profile.saving,
            helper = stringResource(Res.string.nickname_hint),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
        )
        profile.issue?.takeIf { submitted != null && it != NicknameIssue.LoadUnavailable }?.let { issue ->
            AppText(
                text = stringResource(issue.resource()),
                color = LocalRinloColors.current.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        AppButton(
            label = stringResource(if (profile.saving) Res.string.nickname_saving else Res.string.nickname_save),
            onClick = save,
            enabled = !profile.saving && input.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        )
        AppButton(
            label = stringResource(Res.string.nickname_cancel),
            onClick = onClose,
            enabled = !profile.saving,
            primary = false,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun NicknameIssue.resource(): StringResource = when (this) {
    NicknameIssue.Invalid -> Res.string.auth_nickname_invalid
    NicknameIssue.Reserved -> Res.string.auth_nickname_reserved
    NicknameIssue.LoadUnavailable -> Res.string.nickname_unknown
    NicknameIssue.SaveUnavailable -> Res.string.nickname_save_failed
}

@Composable
internal fun EmptyState(icon: ImageVector, title: String, detail: String, action: String? = null, onAction: (() -> Unit)? = null) {
    val colors = LocalRinloColors.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(64.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            AppIcon(icon, modifier = Modifier.size(30.dp), tint = colors.onPrimaryContainer)
        }
        AppText(title, style = RinloType.title)
        AppText(detail, style = RinloType.body, color = colors.muted)
        if (action != null && onAction != null) AppButton(action, onAction, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun ChatError(reason: DirectChatFailureReason, onDismiss: () -> Unit) {
    val text = when (reason) {
        DirectChatFailureReason.INVALID_CONTACT -> stringResource(Res.string.friend_contact_invalid)
        DirectChatFailureReason.CONTACT_NOT_FOUND -> stringResource(Res.string.friend_contact_unknown)
        DirectChatFailureReason.CONTACT_LOOKUP_RATE_LIMITED -> stringResource(Res.string.friend_contact_rate_limited)
        DirectChatFailureReason.INVALID_MESSAGE -> stringResource(Res.string.chat_invalid_message)
        DirectChatFailureReason.INVITE_REQUIRED -> stringResource(Res.string.chat_invite_required)
        DirectChatFailureReason.CHAT_NOT_READY -> stringResource(Res.string.chat_not_ready)
        DirectChatFailureReason.SESSION_UNAVAILABLE -> stringResource(Res.string.chat_session_unavailable)
        DirectChatFailureReason.UNSUPPORTED_ENCRYPTION -> stringResource(Res.string.chat_encryption_unknown)
        DirectChatFailureReason.RECALL_EXPIRED -> stringResource(Res.string.chat_recall_expired)
        DirectChatFailureReason.RECALL_UNAVAILABLE -> stringResource(Res.string.chat_recall_unavailable)
        else -> stringResource(Res.string.chat_generic_error)
    }
    OperationIssueDialog(text, onDismiss = onDismiss)
}
