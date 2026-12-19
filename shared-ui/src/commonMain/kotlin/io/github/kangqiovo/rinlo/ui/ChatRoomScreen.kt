package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.chat.ReportCategory
import io.github.kangqiovo.rinlo.chat.ReportOutcome
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectImageDraft
import io.github.kangqiovo.rinlo.chat.DirectHistoryAction
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.DirectMessage
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.chat.ChatHistoryRow
import io.github.kangqiovo.rinlo.chat.chatReadMarkers
import io.github.kangqiovo.rinlo.chat.chatHistoryRows
import io.github.kangqiovo.rinlo.chat.orderedForwardEvents
import io.github.kangqiovo.rinlo.chat.ChatReadMarkers
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.DirectTimeline
import io.github.kangqiovo.rinlo.chat.ChatHistoryQuery
import io.github.kangqiovo.rinlo.chat.ChatHistorySearchPage
import io.github.kangqiovo.rinlo.chat.GroupRole
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.chat.MessageRecallEntry
import io.github.kangqiovo.rinlo.chat.MessageForwardResult
import io.github.kangqiovo.rinlo.chat.MergedForwardResult
import io.github.kangqiovo.rinlo.chat.MomentsMediaLink
import io.github.kangqiovo.rinlo.chat.MomentsPostLink
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// One counter per scaffold. No window, account or selected room is retained outside the composition.
internal val LocalChatDialogCount = staticCompositionLocalOf<MutableIntState?> { null }

/** Only a short pull at the live edge belongs to the open tray. Forward any excess to history. */
private class TrayDismissScroll : NestedScrollConnection {
    var remaining = 0f

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (remaining <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
        if (available.y < 0f) remaining = 0f
        val consumed = available.y.coerceIn(0f, remaining)
        remaining -= consumed
        return Offset(0f, consumed)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        // Do not release a deferred fling into the list after the tray has disappeared.
        val consume = remaining > 0f
        remaining = 0f
        return if (consume) Velocity(0f, available.y.coerceAtLeast(0f)) else Velocity.Zero
    }
}

// Only a real gesture (including its fling) may prefetch. Layout, incoming messages,
// programmatic jumps and search positioning must never start a chain of page requests.
@Composable
private fun rememberHistoryPaging(
    roomId: String,
    list: LazyListState,
    timeline: DirectTimeline?,
    enabled: Boolean,
    onMove: (DirectHistoryAction) -> Unit,
    onDragStart: () -> Unit = {},
): NestedScrollConnection {
    val window by rememberUpdatedState(timeline?.takeIf { enabled && !it.loadingHistory && !it.historyLoadFailed })
    val move by rememberUpdatedState(onMove)
    val dragStart by rememberUpdatedState(onDragStart)
    val paging = remember(roomId, list) {
        object : NestedScrollConnection {
            private var dragging = false
            private var requested = false
            private var lastDirection: DirectHistoryAction? = null
            private var lastAnchor: String? = null

            fun acknowledge() {
                // One page can contain only non-message events. Allow the next gesture
                // to continue past that page even though the visible edge did not change.
                lastDirection = null
                lastAnchor = null
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!dragging && source == NestedScrollSource.UserInput && consumed.y != 0f) {
                    dragging = true
                    dragStart()
                }
                if (!dragging || requested || consumed.y == 0f) return Offset.Zero
                val page = window ?: return Offset.Zero
                val older = consumed.y > 0f
                if (if (older) !page.canLoadOlder else !page.canLoadNewer) return Offset.Zero
                val layout = list.layoutInfo
                val visible = layout.visibleItemsInfo
                if (visible.isEmpty()) return Offset.Zero
                val remaining = if (older == layout.reverseLayout) {
                    layout.totalItemsCount - visible.last().index - 1
                } else visible.first().index
                if (remaining > 6) return Offset.Zero

                val action = if (older) DirectHistoryAction.OLDER else DirectHistoryAction.NEWER
                val anchor = (if (older) page.messages.firstOrNull() else page.messages.lastOrNull())?.id
                if (action == lastDirection && anchor == lastAnchor) return Offset.Zero
                lastDirection = action
                lastAnchor = anchor
                requested = true
                move(action)
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                dragging = false
                requested = false
                return Velocity.Zero
            }
        }
    }
    if (timeline?.loadingHistory == true) SideEffect { paging.acknowledge() }
    return paging
}

/** LazyList's nearest-key map may not cover a whole inserted page. If the row at
 * the viewport edge went away, use the next surviving bubble at its measured offset. */
private fun LazyListState.retainReadingPosition(rows: List<ChatHistoryRow>) {
    val visible = layoutInfo.visibleItemsInfo
    val first = firstVisibleItemIndex
    for (item in visible) {
        if (item.index < first) continue
        if (rows.getOrNull(item.index)?.key == item.key && item.index == first) return
        if ((item.key as? String)?.startsWith("message:") != true) continue
        val index = rows.indexOfFirst { it.key == item.key }
        if (index < 0) continue
        requestScrollToItem(index, -item.offset)
        return
    }
}

private class HistoryPosition(var rows: List<ChatHistoryRow>, var jump: Long) {
    var restored = false
}

@Composable
internal fun ChatRoomScreen(
    room: DirectRoom,
    timeline: DirectTimeline,
    busy: Boolean,
    readDraft: () -> String,
    onDraftChange: (String) -> Unit,
    onSend: suspend (replyTo: String?, originalQuality: Boolean) -> Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onMoveHistory: (DirectHistoryAction) -> Unit,
    onTimelineViewport: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    activeForeground: Boolean = false,
    onTypingActivity: (Boolean) -> Unit = {},
    onRead: (String) -> Unit = {},
    historyReconnect: Long = 0,
    composerToolsExpanded: Boolean = false,
    onSendNotoEmoji: (suspend (code: String, replyTo: String?, animated: Boolean) -> Boolean)? = null,
    loadNotoEmoji: (suspend (String) -> ByteArray?)? = null,
    onComposerToolsChange: (Boolean) -> Unit = {},
    onRecallMessage: ((String) -> Unit)? = null,
    onReportMessage: (suspend (String, ReportCategory) -> ReportOutcome)? = null,
    selectedMessageTimes: Map<String, Long> = emptyMap(),
    onMessageSelectionChange: ((Map<String, Long>) -> Unit)? = null,
    observeMessageRecallSelection: ((Set<String>) -> Flow<List<MessageRecallEntry>>)? = null,
    onRecallSelectedMessages: (suspend (Set<String>) -> List<MessageRecallEntry>)? = null,
    redactionRevision: Long = 0,
    lastRedactedEventId: String? = null,
    onChooseImage: (() -> Unit)? = null,
    onOpenCamera: (() -> Unit)? = null,
    onOpenLocation: (() -> Unit)? = null,
    onViewLocation: ((DirectLocation) -> Unit)? = null,
    onReceiveImage: ((contentUri: String) -> Unit)? = null,
    onOpenVoice: (() -> Unit)? = null,
    chatVoice: ChatVoiceUiState? = null,
    inlineVoice: Pair<String, ChatVoicePlayback>? = null,
    voiceTranscripts: ChatVoiceTranscripts? = null,
    chatVoiceActions: ChatVoiceActions? = null,
    onCloseVoice: () -> Unit = {},
    chatCamera: ChatCameraUiState? = null,
    onCapturePhoto: () -> Unit = {},
    onRetryCameraPhoto: () -> Unit = {},
    onCloseCamera: () -> Unit = {},
    imageDraft: DirectImageDraft? = null,
    loadDraftImage: (suspend (draftId: Long) -> ByteArray?)? = null,
    onClearDraftImage: (() -> Unit)? = null,
    loadImage: suspend (eventId: String, preview: Boolean) -> ByteArray? = { _, _ -> null },
    shareTargets: List<DirectRoom> = emptyList(),
    onForwardMessage: (suspend (operationId: String, eventId: String, targetRoomId: String) -> MessageForwardResult)? = null,
    onForwardMerged: (suspend (operationId: String, eventIds: List<String>, targetRoomId: String) -> MergedForwardResult)? = null,
    onOpenForwardedRecord: ((eventId: String) -> Unit)? = null,
    onExportImage: ((eventId: String, external: Boolean) -> Unit)? = null,
    onOpenMomentsMedia: ((MomentsMediaLink) -> Unit)? = null,
    onOpenMomentsPost: ((String) -> Unit)? = null,
    composerAccessory: (@Composable () -> Unit)? = null,
    onChooseFile: (() -> Unit)? = null,
    groupFilePolicy: io.github.kangqiovo.rinlo.chat.GroupFilePolicy? = null,
    archivedSearch: Boolean = false,
    onUploadGroupDocument: (suspend (String, Long) -> Boolean)? = null,
    onChooseVideo: (() -> Unit)? = null,
    groupBanner: (@Composable () -> Unit)? = null,
    roomCalls: GroupCallAccess? = null,
    onOpenCalls: (() -> Unit)? = null,
    fileDraft: ChatFileDraftUiState? = null,
    onReviewChatMedia: ((String, Long) -> Unit)? = null,
    visualOwner: String = "",
    reading: ReadingRoom? = null,
    loadInlineFile: suspend (InlineFileRequest) -> ByteArray? = { null },
    coverKey: ChatCoverKey = { _, _, _, _ -> null },
    fileProgress: ChatFileProgressUiState? = null,
    attachmentUploads: Map<String, ChatFileProgressUiState> = emptyMap(),
    onQueuedAttachmentAction: ((String, ChatAttachmentQueueAction) -> Unit)? = null,
    onClearFile: (() -> Unit)? = null,
    onOpenFile: ((String, ChatFileAction) -> Unit)? = null,
    groupRoster: GroupRoster? = null,
    restoreHistory: (() -> Unit)? = null,
    historySearch: ChatSearchNavigation? = null,
    historySearchOpen: Boolean = false,
    archivedHit: InboxSelection? = null,
    onDismissArchivedHit: () -> Unit = {},
    beforeJoin: GroupHistoryAccess? = null,
    beforeJoinVisit: GroupHistoryVisit? = null,
    openBeforeJoin: (GroupHistoryVisit?) -> Unit = {},
    onDismissHistorySearch: () -> Unit = {},
    onSearchHistory: ((query: ChatHistoryQuery, after: String?) -> Flow<ChatHistorySearchPage>)? = null,
    historyFiltersAvailable: Boolean = false,
    historyThumbnail: (suspend (DirectMessage) -> ByteArray?)? = null,
    ownAvatar: String? = null,
    ownDisplayName: String? = null,
    onOpenSenderProfile: ((String) -> Unit)? = null,
    onPhotoViewerVisibilityChange: ((Boolean) -> Unit)? = null,
    onCopyChatText: ((String) -> Unit)? = null,
    contactCards: ChatContactCards? = null,
) {
    val colors = LocalRinloColors.current
    if (room.membership == DirectMembership.ARCHIVED) {
        key(visualOwner, room.id, room.archivedThrough) {
            val hit = archivedHit?.takeIf { it.hit.roomId == room.id && !it.hit.message.eventId.isNullOrBlank() }
            if (hit != null) {
                ChatSearchBack(activeForeground && (LocalChatDialogCount.current?.intValue ?: 0) == 0, onDismissArchivedHit)
            }
            ArchivedDirectRoom(room, timeline, modifier, onMoveHistory, restoreHistory, activeForeground && !busy,
                visualOwner, onOpenSenderProfile, hit, onDismissArchivedHit)
        }
        return
    }
    if (room.membership != DirectMembership.JOINED) {
        val invited = room.membership == DirectMembership.INVITED
        val groupInvitation = invited && room.group != null
        var confirmDecline by remember(room.id) { mutableStateOf(false) }
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                EmptyState(
                    icon = HomeTab.CONTACTS.icon,
                    title = stringResource(when {
                        groupInvitation -> Res.string.group_invite_title
                        invited -> Res.string.chat_invite_received
                        else -> Res.string.chat_invite_sent
                    }),
                    detail = stringResource(when {
                        groupInvitation -> Res.string.group_invite_summary
                        invited -> Res.string.chat_invite_received_description
                        else -> Res.string.chat_invite_sent_description
                    }),
                )
            }
            if (invited) {
                item {
                    AppButton(stringResource(Res.string.chat_accept_invitation), onAccept, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                }
                item {
                    AppButton(
                        stringResource(Res.string.chat_ignore_invitation),
                        onClick = { confirmDecline = true },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, primary = false,
                    )
                }
            }
        }
        RinloDialog(
            show = invited && confirmDecline,
            onDismiss = { confirmDecline = false },
            title = stringResource(Res.string.chat_ignore_confirm),
            summary = room.label,
        ) {
            RinloDialogAction(
                stringResource(Res.string.chat_ignore_invitation),
                onClick = { confirmDecline = false; onDecline() },
                modifier = Modifier.fillMaxWidth(), enabled = !busy, destructive = true,
            )
            RinloDialogAction(
                stringResource(Res.string.nickname_cancel),
                onClick = { confirmDecline = false },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        return
    }

    // Reverse layout keeps the visible message anchored when older keyed events are inserted.
    val messages = remember(timeline.messages) {
        timeline.messages.filter { it.status != DirectMessageStatus.ENCRYPTED }
    }
    val groupLive = roomCalls?.banners?.collectAsState()
    val markers = remember(timeline.messages, room.group != null) {
        chatReadMarkers(timeline.messages, room.group != null)
    }
    // An unavailable search result has its own status. The original SDK cursor
    // is still usable, including its edge notices and automatic pagination.
    val pageFailed = timeline.historyLoadFailed && timeline.locateRequest == 0L
    val page = if (timeline.historyLoadFailed && !pageFailed) timeline.copy(historyLoadFailed = false) else timeline
    val rows = remember(room.id, timeline.messages, timeline.canLoadOlder, timeline.loadingHistory, pageFailed) {
        chatHistoryRows(page)
    }
    val chatSettings = LocalRinloAppearance.current.chat
    val readTimes = remember(messages, markers) {
        messages.mapNotNull { if (it.id in markers.direct) it.readAt else null }.distinct()
    }
    val readClock = rememberChatReadClock(readTimes, activeForeground && chatSettings.showReadTime)
    val unavailable = timeline.messages.size - messages.size
    // Keep outgoing transition content bound to its own room even after selection changes.
    val viewport = remember(visualOwner, room.id, room.archivedThrough) {
        reading ?: ReadingRoom(room.id, room.archivedThrough)
    }
    val list = remember(viewport) { LazyListState() }
    val searchHit = historySearch?.target
    val locating = searchHit?.phase == SearchTarget.Phase.LOCATING
    val interruptedQuote = searchHit?.phase == SearchTarget.Phase.INTERRUPTED
    val trackingSearch = searchHit != null && !interruptedQuote
    val imageActions = rememberCoroutineScope()
    val historyActions = rememberCoroutineScope()
    // Reverse layout places the live edge at item zero. Wait for layout before offering a page.
    val canGoUp by remember(list) { derivedStateOf { list.canScrollForward } }
    val canGoDown by remember(list) { derivedStateOf { list.canScrollBackward } }
    val atOldest by remember(list) {
        derivedStateOf { !list.canScrollForward && list.layoutInfo.totalItemsCount > 0 }
    }
    val byEvent = remember(messages) {
        messages.mapNotNull { item -> item.eventId?.takeIf { item.groupChange == null }?.let { it to item } }.toMap()
    }
    val currentGroup = groupRoster?.takeIf { room.group != null && it.roomId == room.id }
    val mutedIndividually = currentGroup?.joinedSelf(visualOwner)?.powerLevel == -1L
    val mutedByGroup = mutedIndividually ||
        (currentGroup?.ownRole == GroupRole.MEMBER && currentGroup.membersMuted)
    val receiver = rememberDirectImageReceiver(onReceiveImage.takeUnless { busy || mutedByGroup })
    LaunchedEffect(mutedByGroup) {
        if (mutedByGroup) {
            onComposerToolsChange(false)
            onTypingActivity(false)
        }
    }
    val copyText = onCopyChatText ?: rememberCopyDirectText()
    var composerFocused by remember(room.id) { mutableStateOf(false) }
    var messageActions by remember(visualOwner, room.id) { mutableStateOf<String?>(null) }
    var groupReadersEventId by remember(visualOwner, room.id) { mutableStateOf<String?>(null) }
    var quoteEventId by viewport.reply
    var reportTarget by remember(visualOwner, room.id) { mutableStateOf<String?>(null) }
    var recallConfirmation by remember(visualOwner, room.id) { mutableStateOf<String?>(null) }
    var previewImage by remember(visualOwner, room.id) { mutableStateOf<String?>(null) }
    var forwarding by remember(visualOwner, room.id) { mutableStateOf<ChatForwardSelection?>(null) }
    var emojiSendFailed by remember(visualOwner, room.id) { mutableStateOf(false) }
    var sendingEmoji by remember(visualOwner, room.id) { mutableStateOf(false) }
    var choosingCard by remember(visualOwner, room.id, contactCards?.isAdmin, mutedByGroup) { mutableStateOf(false) }
    var cancellingAttachment by remember(visualOwner, room.id) { mutableStateOf<String?>(null) }
    var retryMessageId by remember(visualOwner, room.id) { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val window = LocalWindowInfo.current
    val keyboardVisible = imeOccupiesSpace()
    val selectedMessageIds = selectedMessageTimes.keys
    val selectingMessages = selectedMessageIds.isNotEmpty()
    val queueAction = onQueuedAttachmentAction?.takeIf { activeForeground && !selectingMessages }
    // Allow the IME to animate out, but a stale inset must not leave an expanded, empty tray.
    // The outer imePadding still reserves space if the keyboard is slow to disappear.
    var imeSettled by remember(room.id, composerToolsExpanded) { mutableStateOf(false) }
    if (composerToolsExpanded && !imeSettled && !composerFocused && activeForeground && window.isWindowFocused &&
        !selectingMessages && !historySearchOpen && chatVoice == null
    ) {
        LaunchedEffect(room.id, keyboardVisible) {
            if (keyboardVisible) {
                delay(300L)
                if (!composerFocused && window.isWindowFocused && ime.getBottom(density) > 0) keyboard?.hide()
            }
            imeSettled = true
        }
    }
    val hasQualityChoice = imageDraft != null || fileDraft?.selectionId != null || fileDraft?.details?.compression != null
    var originalQuality by remember(visualOwner, room.id, imageDraft?.id, fileDraft?.selectionId ?: fileDraft?.revision) {
        mutableStateOf(chatSettings.originalMedia)
    }
    val groupSenderFallback = stringResource(Res.string.group_unknown_sender)
    val me = stringResource(Res.string.tab_profile)
    val byMessageId = remember(messages) { messages.associateBy(DirectMessage::id) }
    fun isRedacted(eventId: String): Boolean = lastRedactedEventId == eventId ||
        byEvent[eventId]?.status == DirectMessageStatus.REDACTED
    // The visible page can change while a reply is being drafted. Keep only the selected ID.
    // The SDK resolves it again and can reject an unavailable target without sending unquoted.
    fun selectedReplyId() = quoteEventId?.takeUnless(::isRedacted)
    val fileOpener = chatFileOpener(
        owner = room.id, inRecord = false,
        details = { id -> byEvent[id]?.file?.takeUnless { isRedacted(id) } },
        open = onOpenFile?.takeUnless { selectingMessages || !activeForeground },
    )
    // Use the existing attachment action sheet only after the exact search hit has
    // become part of this account's visible, non-redacted timeline.
    var pendingDocument by remember(visualOwner, room.id) { mutableStateOf<SearchTarget?>(null) }
    LaunchedEffect(pendingDocument, searchHit, searchHit?.phase, activeForeground, historySearchOpen) {
        val pending = pendingDocument ?: return@LaunchedEffect
        if (searchHit !== pending || !activeForeground || historySearchOpen || pending.phase == SearchTarget.Phase.MISSING) {
            pendingDocument = null
        } else if (pending.phase == SearchTarget.Phase.FOUND) {
            pendingDocument = null
            if (byEvent[pending.eventId]?.file?.isGroupDocument == true) fileOpener?.invoke(pending.eventId)
        }
    }
    fun toggleSelection(eventId: String) {
        if (eventId in selectedMessageIds) {
            onMessageSelectionChange?.invoke(selectedMessageTimes - eventId)
            return
        }
        val source = byEvent[eventId] ?: return
        if (!isRedacted(eventId) && source.call == null &&
            (source.status == DirectMessageStatus.SENT || source.status == DirectMessageStatus.READ)
        ) onMessageSelectionChange?.invoke(selectedMessageTimes + (eventId to source.timestamp))
    }
    fun groupMember(message: DirectMessage) = message.senderId?.let {
        if (room.group == null) null else groupRoster?.joinedMember(room.id, it)
    }
    fun senderName(message: DirectMessage?): String {
        if (message == null) return groupSenderFallback
        val member = groupMember(message)
        if (member != null) return accountDisplayName(member.displayName, member.userId)
        if (message.own) return ownDisplayName?.takeIf(String::isNotBlank) ?: me
        if (room.group == null) return accountDisplayName(room.label, room.peerId)
        return message.senderId?.let { accountDisplayName(message.senderName, it) } ?: groupSenderFallback
    }
    fun bubbleSender(message: DirectMessage?) = when {
        message?.own == true && room.isSelf -> room.label
        message?.own == true && room.group == null -> me
        else -> senderName(message)
    }
    DisposableEffect(room.id, activeForeground, chatSettings.shareTyping) {
        onDispose { if (activeForeground && chatSettings.shareTyping) onTypingActivity(false) }
    }
    LaunchedEffect(redactionRevision, byEvent) {
        if (previewImage?.let { isRedacted(it) || byEvent[it]?.image != true } == true) previewImage = null
        if (quoteEventId?.let(::isRedacted) == true) quoteEventId = null
        if (recallConfirmation?.let(::isRedacted) == true) recallConfirmation = null
        if (reportTarget?.let(::isRedacted) == true) reportTarget = null
    }
    val receiptThreshold = with(LocalDensity.current) { 48.dp.roundToPx() }
    val recording = chatVoice?.takeIf {
        it.mode == ChatVoiceMode.HOLD &&
            (it.phase == ChatVoicePhase.STARTING || it.phase == ChatVoicePhase.RECORDING)
    }
    val dialogs = LocalChatDialogCount.current
    val openQuote: ((DirectMessage) -> Unit)? = if (historySearch != null && activeForeground &&
        !historySearchOpen && !selectingMessages && recording == null
    ) { reply ->
        focus.clearFocus(force = true)
        keyboard?.hide()
        historySearch.openQuote(reply, timeline, onMoveHistory)
    } else null
    DisposableEffect(historySearch, list) {
        onDispose { historySearch?.exit() }
    }
    if (activeForeground && historySearch != null && searchHit != null && !historySearchOpen) {
        ChatSearchBack(
            activeForeground && !selectingMessages && chatVoice == null && !composerToolsExpanded &&
                previewImage == null && (dialogs?.intValue ?: 0) == 0,
            historySearch::exit,
        )
        PositionSearchTarget(historySearch, searchHit, timeline, rows, list, lastRedactedEventId)
    }
    val canRead = activeForeground && !historySearchOpen && !trackingSearch && timeline.atLatest && recording == null &&
        previewImage == null && !selectingMessages
    LaunchedEffect(room.id, canRead, rows, receiptThreshold, dialogs, window, historyReconnect) {
        if (!canRead) return@LaunchedEffect
        snapshotFlow {
            // A covered or passing row must stay readable again for the full dwell time.
            if (!window.isWindowFocused || (dialogs?.intValue ?: 0) != 0 || list.isScrollInProgress) {
                return@snapshotFlow null
            }
            val viewport = list.layoutInfo
            // Use the key as well as the index: a page or a new arrival can replace rows before remeasurement.
            viewport.visibleItemsInfo.asSequence().filter { row ->
                val item = rows.getOrNull(row.index)
                if (item?.incomingEventId == null || item.key != row.key || row.size <= 0) return@filter false
                val visiblePixels = minOf(row.offset + row.size, viewport.viewportEndOffset) -
                    maxOf(row.offset, viewport.viewportStartOffset + viewport.beforeContentPadding)
                visiblePixels >= minOf((row.size + 1) / 2, receiptThreshold)
            }.minByOrNull { it.index }?.let { rows[it.index].incomingEventId }
        }.collectLatest { id ->
            if (id != null) {
                delay(400)
                onRead(id)
            }
        }
    }
    val viewportPage by rememberUpdatedState(timeline)
    val newestKey by rememberUpdatedState(rows.firstOrNull()?.key)
    LaunchedEffect(room.id, activeForeground, trackingSearch, historySearchOpen) {
        if (!activeForeground) return@LaunchedEffect
        snapshotFlow {
            // Item zero of a historical page isn't the live edge. A short final page may
            // fit without scrolling. Wait for its actual keys before rejoining, since a
            // longer page preserves the old first key further up the conversation.
            val page = viewportPage
            when {
                trackingSearch || historySearchOpen || list.firstVisibleItemIndex != 0 ||
                    list.firstVisibleItemScrollOffset != 0 -> false
                page.loadingHistory -> null
                page.canLoadNewer -> false
                !page.atLatest && newestKey != null &&
                    list.layoutInfo.visibleItemsInfo.firstOrNull()?.key != newestKey -> null
                else -> true
            }
        }.filterNotNull().distinctUntilChanged().collect(onTimelineViewport)
    }
    // A jump counter belongs to this list. Do not replay an old jump when the
    // activity restores its saved scroll position after a configuration change.
    val position = remember(list) { HistoryPosition(rows, timeline.latestJump) }
    // Capture only settled layouts and the final frame. Avoid work on every scroll pixel.
    LaunchedEffect(list) {
        snapshotFlow { if (list.isScrollInProgress) null else list.layoutInfo }.filterNotNull().collect {
            if (position.restored) viewport.capture(list, position.jump)
        }
    }
    DisposableEffect(list) {
        onDispose { if (position.restored) viewport.capture(list, position.jump) }
    }
    SideEffect {
        val jump = timeline.latestJump > position.jump && timeline.atLatest && !historySearchOpen && !trackingSearch
        if (!position.restored && !jump && !locating) {
            position.restored = viewport.restore(list, rows, timeline.latestJump)
        } else if (jump) {
            position.restored = true
            list.requestScrollToItem(0)
        } else if (position.rows !== rows && !locating && !list.isScrollInProgress) {
            val follow = !historySearchOpen && !trackingSearch && timeline.atLatest &&
                list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
            if (!follow) list.retainReadingPosition(rows)
            else if (position.rows.firstOrNull()?.key != rows.firstOrNull()?.key) list.requestScrollToItem(0)
        }
        if (locating) position.restored = true
        position.rows = rows
        position.jump = timeline.latestJump
    }

    val setTools by rememberUpdatedState(onComposerToolsChange)
    val toolsOpen by rememberUpdatedState(composerToolsExpanded)
    val liveTimeline by rememberUpdatedState(timeline.atLatest && !historySearchOpen)
    val trayDismiss = remember(room.id) { TrayDismissScroll() }
    val editorFocus = remember(room.id) { FocusRequester() }
    var restoreKeyboard by remember(room.id) { mutableStateOf(false) }
    var voiceRelease by remember(room.id) { mutableStateOf(VoiceRelease.SEND) }
    LaunchedEffect(room.id, chatVoice?.transcript, activeForeground) {
        val text = chatVoice?.transcript?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (!activeForeground || selectingMessages) return@LaunchedEffect
        val draft = readDraft()
        onDraftChange(if (draft.isBlank()) text else draft + " " + text)
        restoreKeyboard = true
        onCloseVoice()
    }
    LaunchedEffect(room.id, restoreKeyboard, chatVoice == null, activeForeground, selectingMessages) {
        if (restoreKeyboard && chatVoice == null && activeForeground && !selectingMessages) {
            restoreKeyboard = false
            editorFocus.requestFocus()
            keyboard?.show()
        }
    }
    val fetchLatest = !timeline.atLatest || pageFailed && messages.isEmpty()
    val loadAtTop = timeline.canLoadOlder && (atOldest || timeline.messages.isEmpty())
    val navigationAllowed = activeForeground && !historySearchOpen && !locating && !selectingMessages && recording == null
    val loadAtBottom = timeline.canLoadNewer && !canGoDown
    val retryNewer = loadAtBottom && pageFailed
    val paging = rememberHistoryPaging(room.id, list, page, navigationAllowed && !busy, onMoveHistory) {
        if (activeForeground && !historySearchOpen) {
            if (locating || interruptedQuote) historySearch?.exit()
            if (pageFailed) onTimelineViewport(!trackingSearch && !timeline.canLoadNewer &&
                list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0)
        }
    }
    val showNavigation = navigationAllowed && !timeline.loadingHistory
    val copySource = beforeJoinVisit?.source
    var copyRetry by remember(copySource) { mutableStateOf(0) }
    val copies = if (beforeJoin != null && room.group != null && activeForeground) {
        key(visualOwner, room.id, copySource, copyRetry) {
            remember { copySource?.open() ?: beforeJoin.observe(room.id) }
                .collectAsState(initial = io.github.kangqiovo.rinlo.chat.GroupHistoryState(loading = true)).value
        }
    } else null
    val showingSearch = beforeJoinVisit != null || historySearchOpen && historySearch != null && onSearchHistory != null
    if (showingSearch) ChatSearchBack(activeForeground && (dialogs?.intValue ?: 0) == 0) {
        focus.clearFocus(force = true)
        keyboard?.hide()
        if (beforeJoinVisit != null) openBeforeJoin(null) else onDismissHistorySearch()
    }
    ChatHistoryPages(modifier, showingSearch, results = {
        if (beforeJoinVisit != null && copies != null && beforeJoin != null) {
            BeforeJoinHistory(copies, beforeJoinVisit, {
                if (copySource == null) beforeJoin.request(room.id) else copyRetry++
            },
                { senderName(it) }, loadImage, onOpenFile, onOpenForwardedRecord)
        } else if (onSearchHistory != null && historySearch != null) key(visualOwner, room.id, historySearch) {
            val documents = room.group != null &&
                historySearch.initial.filter == io.github.kangqiovo.rinlo.chat.ChatHistoryFilter.FILE
            ChatHistorySearchPageContent(
                initial = historySearch.initial.let {
                    if (it.highlightedEvents == null) it else it.copy(highlightedEvents = groupRoster?.highlights.orEmpty())
                },
                search = onSearchHistory,
                filtersAvailable = historyFiltersAvailable,
                cachedThumbnail = historyThumbnail,
                senderName = { message -> senderName(message) },
                redactionRevision = redactionRevision,
                onDismiss = onDismissHistorySearch,
                archivedSearch = archivedSearch,
                documents = if (documents && groupFilePolicy != null) GroupDocumentTools(
                    room.id, groupFilePolicy, groupRoster?.ownRole, fileDraft, fileProgress,
                    onChooseFile?.takeIf { imageDraft == null }, onClearFile, onUploadGroupDocument,
                    enabled = historySearchOpen && activeForeground && !busy && !selectingMessages,
                ) else null,
            ) { result, query ->
                if (historySearchOpen && activeForeground) {
                    focus.clearFocus(force = true)
                    keyboard?.hide()
                    onDismissHistorySearch()
                    if (result.eventId?.startsWith("history:") == true && beforeJoin != null) {
                        openBeforeJoin(GroupHistoryVisit(result.eventId, query))
                    } else historySearch.select(result, query, timeline, onMoveHistory)
                    if (documents) pendingDocument = historySearch.target
                }
            }
        }
    }) {
        groupBanner?.invoke()
        if (searchHit != null && historySearch != null && !historySearchOpen && recording == null) {
            val retry: (() -> Unit)? = if (interruptedQuote && openQuote != null && !busy) {
                {
                    focus.clearFocus(force = true)
                    keyboard?.hide()
                    historySearch.retryQuote(searchHit, onMoveHistory, automatic = false)
                }
            } else null
            if (retry != null && searchHit.resumeOnReconnect) {
                val interruptedAt = remember(searchHit) { historyReconnect }
                LaunchedEffect(searchHit, historyReconnect) {
                    // A late reconnect belongs only to this visible, undisturbed reply.
                    val sourceId = searchHit.lookup?.replySourceId ?: return@LaunchedEffect
                    if (historyReconnect != interruptedAt && byEvent[sourceId]?.replyTo == searchHit.eventId &&
                        !composerFocused && !list.isScrollInProgress && !isRedacted(searchHit.eventId) &&
                        !isRedacted(sourceId)
                    ) historySearch.retryQuote(searchHit, onMoveHistory, automatic = true)
                }
            }
            ChatSearchStatus(searchHit, retry) {
                if (historySearch.target === searchHit) historySearch.exit()
            }
        }
        ChatFloatingLayout(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            topLoadsOlder = loadAtTop,
            bottomLoadsNewer = loadAtBottom,
            topNavigation = if (showNavigation && loadAtTop && !busy) {
                { OlderMessagesArrow(onMoveHistory, pageFailed && !retryNewer) }
            } else if (showNavigation && canGoUp && canGoDown) {
                {
                    ChatHistoryArrow(true, stringResource(Res.string.chat_return_to_top)) {
                        historyActions.launch {
                            list.scrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
                        }
                    }
                }
            } else null,
            bottomNavigation = if (showNavigation && loadAtBottom && !busy && !retryNewer) {
                { NewerMessagesArrow(onMoveHistory) }
            } else if (showNavigation && (!loadAtBottom || retryNewer && !busy) && (fetchLatest || canGoDown)) {
                {
                    ChatHistoryArrow(false, stringResource(Res.string.chat_return_to_latest)) {
                        historySearch?.exit()
                        if (fetchLatest) onMoveHistory(DirectHistoryAction.LATEST)
                        else historyActions.launch { list.animateScrollToItem(0) }
                    }
                }
            } else null,
            messages = { clearance ->
                Box(Modifier.fillMaxSize().nestedScroll(trayDismiss).pointerInput(room.id) {
                    // Stay attached through the collapse animation. Never snap an existing reader
                    // back to the newest message, or interfere with a tap or a long press.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        trayDismiss.remaining = 0f
                        if (!toolsOpen) return@awaitEachGesture
                        val atTail = liveTimeline && list.firstVisibleItemIndex == 0 &&
                            list.firstVisibleItemScrollOffset == 0 && !list.isScrollInProgress
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                            if (!change.pressed || change.id != down.id) break
                            val delta = change.position - down.position
                            if (delta.getDistance() <= viewConfiguration.touchSlop) continue
                            if (toolsOpen && delta.y > kotlin.math.abs(delta.x)) {
                                // One row of movement closes the tray. A continuing drag still
                                // scrolls the same list, with its normal inertia.
                                if (atTail) trayDismiss.remaining = (ComposerButtonSize + 16.dp).toPx()
                                setTools(false)
                            }
                            break
                        }
                    }
                }) {
                    if (messages.isEmpty() && unavailable == 0 && timeline.earlierFolded && !timeline.loadingHistory && !pageFailed) {
                        Box(Modifier.fillMaxSize().padding(horizontal = 24.dp).padding(bottom = clearance),
                            contentAlignment = Alignment.Center) {
                            // An empty archive has no list to scroll once the floating arrow fades.
                            val enabled = showNavigation && loadAtTop && !busy
                            AppText(
                                stringResource(Res.string.archive_older_hint),
                                Modifier.clip(RoundedCornerShape(20.dp)).clickable(
                                    enabled = enabled, role = Role.Button,
                                    onClickLabel = stringResource(Res.string.chat_load_older),
                                ) { onMoveHistory(DirectHistoryAction.OLDER) }.padding(horizontal = 12.dp, vertical = 16.dp),
                                style = RinloType.body.copy(textAlign = TextAlign.Center),
                                color = if (enabled) colors.primary else colors.muted,
                            )
                        }
                    } else if (messages.isEmpty() && unavailable == 0 && !timeline.canLoadOlder && !timeline.loadingHistory &&
                        !pageFailed && timeline.atLatest
                    ) {
                        Box(Modifier.fillMaxSize().padding(bottom = clearance), contentAlignment = Alignment.Center) {
                            if (copies != null && (copies.messages.isNotEmpty() || copies.failed || copies.loading)) {
                                AppButton(stringResource(Res.string.before_join_title), { openBeforeJoin(GroupHistoryVisit()) }, primary = false)
                            } else AppText(stringResource(Res.string.chat_first_message), style = RinloType.body, color = colors.muted)
                        }
                    } else BoxWithConstraints(Modifier.fillMaxSize()) {
                        val bubbleLimit = ((maxWidth - if (selectingMessages) 108.dp else 76.dp) * 0.82f).coerceIn(1.dp, 540.dp)
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().nestedScroll(paging),
                            state = list,
                            reverseLayout = true,
                            // Reserve space only at the old end. The floating control never covers the first
                            // message and its visibility does not change the size of the scrolling viewport.
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp,
                                top = if (timeline.canLoadOlder) 60.dp else 8.dp, bottom = clearance + 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(rows, key = { it.key }, contentType = {
                                when {
                                    it.groupChange != null -> "membership"
                                    it.message == null -> "lock"
                                    else -> "message"
                                }
                            }) { item ->
                                val change = item.groupChange
                                if (change != null) {
                                    ChatMembershipNotice(change, visualOwner, currentGroup?.joinedMember(room.id, change.memberId)?.displayName)
                                    return@items
                                }
                                val message = item.message
                                if (message == null) {
                                    ChatEncryptionNotice()
                                    return@items
                                }
                                if (message.status == DirectMessageStatus.REDACTED) {
                                    val label = redactedMessageLabel(message, senderName(message))
                                    val tombstone: @Composable () -> Unit = { ChatSystemLine(label) }
                                    val eventId = message.eventId
                                    if (eventId != null && eventId in selectedMessageIds) {
                                        SelectableChatMessage(true, !busy, label, { toggleSelection(eventId) }, tombstone)
                                    } else tombstone()
                                    return@items
                                }
                                val quoted = message.replyTo?.let(byEvent::get)
                                val pendingAttachment = message.isQueuedSend && (message.image || message.file != null)
                                val sender = message.senderId
                                val senderLabel = senderName(message)
                                val member = groupMember(message)
                                val senderAvatar = when {
                                    member != null -> member.avatarUrl
                                    message.own -> ownAvatar
                                    room.group == null -> room.peerAvatarUrl
                                    else -> null
                                }
                                val openSender = sender?.takeUnless { selectingMessages }?.let { userId ->
                                    onOpenSenderProfile?.let { open -> { open(userId) } }
                                }
                                val profileAvatar: @Composable () -> Unit = {
                                    ChatProfileAvatar(openSender) {
                                        // A joined member with a cleared avatar must not revive a cached global photo.
                                        IdentityAvatar(senderLabel, size = 32.dp, location = senderAvatar,
                                            lookupUserId = sender.takeIf { member == null })
                                    }
                                }
                                val bubble: @Composable () -> Unit = {
                                    val marked = searchHit?.takeIf {
                                        it.phase == SearchTarget.Phase.FOUND && message.eventId == it.eventId
                                    }
                                    val highlight = if (marked != null && marked.query == null) {
                                        Modifier.background(colors.primary.copy(alpha = 0.12f), PanelShape)
                                    } else Modifier
                                    Row(Modifier.fillMaxWidth().then(highlight), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (!message.own) profileAvatar()
                                        Column(Modifier.weight(1f)) body@{
                                            if (message.call != null) {
                                                ChatCallRecord(
                                                    message, onOpenCalls?.takeIf { activeForeground && !selectingMessages },
                                                    groupSender = if (room.group != null) bubbleSender(message) else null,
                                                    groupLive = groupLive?.value?.get(room.id),
                                                    onReport = message.eventId?.takeIf {
                                                        !message.own && onReportMessage != null && !isRedacted(it)
                                                    }?.let { id -> { reportTarget = id } },
                                                )
                                                return@body
                                            }
                                            MessageBubble(
                                                message, bubbleSender(message), loadImage,
                                                senderRole = member?.role,
                                                visualOwner = visualOwner, roomId = room.id, loadInlineFile = loadInlineFile,
                                                coverKey = coverKey,
                                                quoted = quoted,
                                                quotedSender = bubbleSender(quoted),
                                                openQuote = openQuote,
                                                searchQuery = marked?.query?.text?.takeIf(String::isNotEmpty),
                                                maximumWidth = bubbleLimit,
                                                onImagePreview = { previewImage = it },
                                                onViewLocation = onViewLocation?.takeUnless { selectingMessages },
                                                onOpenRecord = onOpenForwardedRecord?.takeUnless { selectingMessages },
                                                onOpenContactProfile = onOpenSenderProfile?.takeUnless { selectingMessages },
                                                onMessageActions = { if (!selectingMessages) messageActions = message.id },
                                                onOpenMomentsMedia = onOpenMomentsMedia,
                                                onOpenMomentsPost = onOpenMomentsPost,
                                                voicePlayback = inlineVoice?.takeIf { it.first == message.eventId }?.second,
                                                voiceTranscripts = voiceTranscripts?.takeIf {
                                                    activeForeground && message.isSettled && message.file?.isRinloVoiceClip == true &&
                                                        message.eventId?.let(::isRedacted) == false
                                                },
                                                onMediaPreview = message.eventId?.takeIf { id ->
                                                    message.file != null && !isRedacted(id) &&
                                                        activeForeground && !selectingMessages
                                                }?.let { id -> fileOpener?.let { open -> { open(id) } } },
                                                upload = attachmentUploads[message.id]?.takeIf { pendingAttachment && it.roomId == room.id },
                                                onRetryMessage = if (queueAction != null && message.canRetrySend)
                                                    ({ retryMessageId = message.id }) else null,
                                                onCancelAttachment = if (queueAction != null && pendingAttachment)
                                                    ({ cancellingAttachment = message.id }) else null,
                                                readClock = readClock,
                                                markers = markers,
                                                groupConversation = room.group != null,
                                                onOpenGroupReaders = { groupReadersEventId = message.eventId },
                                            )
                                            if (fileProgress?.eventId != null && fileProgress.eventId == message.eventId) {
                                                ChatFileProgress(fileProgress)
                                            }
                                        }
                                        if (message.own) profileAvatar()
                                    }
                                }
                                val eventId = message.eventId?.takeIf {
                                    message.status == DirectMessageStatus.SENT || message.status == DirectMessageStatus.READ
                                }
                                if (selectingMessages && eventId != null && message.call == null) {
                                    val summary = message.forwardedRecordCount?.let { pluralStringResource(Res.plurals.chat_forward_record_count, it, it) }
                                        ?: message.contactCard?.previewLabel()
                                        ?: message.text.takeIf(String::isNotBlank) ?: message.file?.bubbleLabel()
                                        ?: stringResource(if (message.location != null) Res.string.chat_location_title else Res.string.chat_image_attach)
                                    val label = if (chatSettings.showMessageTime) {
                                        "$senderLabel, ${formatMessageTime(message.timestamp)}, $summary"
                                    } else "$senderLabel, $summary"
                                    SelectableChatMessage(eventId in selectedMessageIds, !busy, label, { toggleSelection(eventId) }, bubble)
                                } else bubble()
                            }
                            if (unavailable > 0) {
                                item("encrypted-history") {
                                    LockedHistoryNotice(unavailable, restoreHistory)
                                }
                            }
                            if (copies != null && !timeline.canLoadOlder && (copies.messages.isNotEmpty() || copies.failed)) {
                                item("before-join") {
                                    AppButton(stringResource(Res.string.before_join_title),
                                        { openBeforeJoin(GroupHistoryVisit()) }, Modifier.fillMaxWidth(), primary = false)
                                }
                            }
                        }
                    }
                    // A footer here would resize the reverse list and push its oldest edge
                    // off screen, taking away the very control needed for retry.
                    if (timeline.loadingHistory) {
                        DelayedPageContent { AppProgress(Modifier.align(Alignment.TopCenter).size(56.dp)) }
                    }
                }
            },
            accessories = { available ->
                if (pageFailed && (!loadAtTop || retryNewer)) {
                    // A failed gap can leave a short window with nowhere to scroll. Keep
                    // retry available here and let the floating arrow escape to the live edge.
                    val retry = if (retryNewer && navigationAllowed && !busy) {
                        Modifier.clickable(role = Role.Button, onClickLabel = stringResource(Res.string.chat_load_newer)) {
                            onMoveHistory(DirectHistoryAction.NEWER)
                        }.padding(vertical = 10.dp)
                    } else Modifier
                    AppText(
                        stringResource(Res.string.chat_history_page_failed),
                        modifier = Modifier.then(retry).padding(horizontal = 16.dp, vertical = 4.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        style = RinloType.caption, color = colors.error,
                    )
                }
                if (!selectingMessages) {
                    if (composerAccessory != null) {
                        // Let the AI panel scroll internally and leave room for the attachment below it.
                        Box(Modifier.heightIn(max = maxOf(280.dp, available))) { composerAccessory() }
                    }
                    selectedReplyId()?.let { replyId ->
                        val selected = byEvent[replyId]
                        ComposerPanel(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.weight(1f)) { QuotedMessage(selected, bubbleSender(selected)) }
                                ComposerAction(stringResource(Res.string.nickname_cancel), { quoteEventId = null })
                            }
                        }
                    }
                    if (imageDraft != null || fileDraft != null) {
                        ComposerPanel(Modifier.fillMaxWidth()) {
                            Column {
                                if (imageDraft != null && loadDraftImage != null && onClearDraftImage != null) {
                                    ChatDraftPhoto(imageDraft.id, loadDraftImage, onClearDraftImage, enabled = !busy)
                                }
                                if (fileDraft != null) ChatFileDraftRow(fileDraft, busy, onClearFile, onReviewChatMedia, loadInlineFile)
                                if (hasQualityChoice) {
                                    AppSwitchItem(
                                        title = stringResource(if (imageDraft != null) Res.string.chat_original_photo else Res.string.chat_original_attachment),
                                        summary = stringResource(when {
                                            imageDraft != null -> Res.string.chat_original_photo_detail
                                            fileDraft?.selectionId != null -> Res.string.chat_media_quality
                                            else -> Res.string.chat_original_attachment_detail
                                        }),
                                        checked = originalQuality,
                                        enabled = !busy,
                                        onCheckedChange = { originalQuality = it },
                                    )
                                }
                            }
                        }
                    }
                    if (fileProgress != null && fileProgress.eventId == null) ChatFileProgress(fileProgress)
                    chatCamera?.let { ChatCameraStatus(it, onCapturePhoto, onRetryCameraPhoto, onCloseCamera) }
                }
            },
            composer = {
                if (!selectingMessages && mutedByGroup && chatVoice == null) {
                    ComposerPanel(Modifier.fillMaxWidth()) {
                        AppText(stringResource(if (mutedIndividually) Res.string.group_extra_personally_silenced
                            else Res.string.group_extra_silenced),
                            modifier = Modifier.padding(16.dp), style = RinloType.detail, color = colors.muted)
                    }
                } else if (!selectingMessages) {
                    val submissionEnabled = activeForeground && !busy && chatVoice == null && !mutedByGroup && fileDraft?.unconfirmed != true
                    val hasAttachment = imageDraft != null || fileDraft != null
                    // Keep keystrokes inside the editor slot. The tools only need changes
                    // between empty, whitespace and sendable content.
                    val hasInput by remember(readDraft) { derivedStateOf { readDraft().isNotEmpty() } }
                    val hasText by remember(readDraft) { derivedStateOf { readDraft().isNotBlank() } }
                    // Keyboard, accessibility and the button must share reply, media and AI attribution.
                    val submit: () -> Unit = {
                        if (submissionEnabled) {
                            onComposerToolsChange(false)
                            onTypingActivity(false)
                            val replyId = selectedReplyId()
                            imageActions.launch {
                                if (onSend(replyId, originalQuality && hasQualityChoice) && quoteEventId == replyId) quoteEventId = null
                            }
                        }
                    }
                    val emojiInput = remember(visualOwner, room.id) { ChatEmojiInput() }
                    ChatComposerTools(
                        expanded = composerToolsExpanded,
                        showTray = !keyboardVisible || (imeSettled && !composerFocused),
                        enabled = !busy,
                        canSend = submissionEnabled && (hasAttachment || hasText),
                        onExpandedChange = { expanded ->
                            if (expanded) {
                                focus.clearFocus(force = true)
                                keyboard?.hide()
                                onTypingActivity(false)
                            }
                            onComposerToolsChange(expanded)
                        },
                        onSend = submit,
                        onChooseImage = onChooseImage,
                        onOpenCamera = onOpenCamera,
                        onOpenLocation = onOpenLocation,
                        onChooseVideo = onChooseVideo,
                        onOpenCalls = onOpenCalls,
                        onChooseFile = onChooseFile,
                        emojiInput = emojiInput,
                        emojiAsText = hasAttachment || hasInput,
                        loadNotoEmoji = loadNotoEmoji,
                        onSendNotoEmoji = onSendNotoEmoji?.let { send ->
                            { code, animated ->
                                if (submissionEnabled && !sendingEmoji) {
                                    sendingEmoji = true
                                    val replyId = selectedReplyId()
                                    onTypingActivity(false)
                                    imageActions.launch {
                                        try {
                                            if (send(code, replyId, animated)) {
                                                if (quoteEventId == replyId) quoteEventId = null
                                            } else emojiSendFailed = true
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            emojiSendFailed = true
                                        } finally {
                                            sendingEmoji = false
                                        }
                                    }
                                }
                            }
                        },
                        onChooseContactCard = if (contactCards == null) null else ({
                            if (activeForeground && !busy && !mutedByGroup) {
                                focus.clearFocus(force = true)
                                keyboard?.hide()
                                onTypingActivity(false)
                                choosingCard = true
                            }
                        }),
                        onOpenVoice = onOpenVoice?.let { open ->
                            {
                                focus.clearFocus(force = true)
                                keyboard?.hide()
                                onTypingActivity(false)
                                open()
                            }
                        },
                        voice = chatVoice,
                        voiceActions = chatVoiceActions,
                        onReturnToKeyboard = {
                            restoreKeyboard = true
                            onCloseVoice()
                        },
                        onCloseVoice = onCloseVoice,
                        onVoiceReleaseChange = { voiceRelease = it },
                    ) { editorModifier ->
                        ChatMessageField(
                            emojiInput = emojiInput,
                            session = visualOwner,
                            roomId = room.id,
                            value = readDraft(),
                            submissionEnabled = submissionEnabled,
                            hasAttachment = hasAttachment,
                            onSubmit = submit,
                            onValueChange = { value ->
                                onDraftChange(value)
                                if (chatSettings.shareTyping && activeForeground && composerFocused) onTypingActivity(value.isNotBlank())
                            },
                            label = stringResource(if (imageDraft == null && fileDraft == null) Res.string.chat_message else Res.string.chat_image_caption),
                            modifier = editorModifier,
                            fieldModifier = receiver.focusRequester(editorFocus).onFocusChanged { fieldFocus ->
                                composerFocused = fieldFocus.isFocused
                                if (fieldFocus.isFocused && composerToolsExpanded) onComposerToolsChange(false)
                                if (!fieldFocus.isFocused && activeForeground) onTypingActivity(false)
                            },
                        )
                    }
                }
                ChatBatchRecallControls(room.id, selectedMessageIds, busy,
                    observeMessageRecallSelection.takeIf { forwarding == null }, onRecallSelectedMessages,
                    onClearSelection = { onMessageSelectionChange?.invoke(emptyMap()) },
                    onForward = onForwardMessage?.let {
                        {
                            val selected = orderedForwardEvents(selectedMessageTimes, ::isRedacted)
                            if (selected.isNotEmpty()) forwarding = ChatForwardSelection(selected)
                        }
                    })
            },
            overlay = if (recording == null) null else { { VoiceRecordingOverlay(recording, voiceRelease) } },
        )
    }

    if (emojiSendFailed && activeForeground) {
        RinloDialog(true, { emojiSendFailed = false }, title = stringResource(Res.string.chat_send_failed),
            summary = stringResource(Res.string.emoji_unconfirmed), translucentGlass = true) {
            RinloDialogAction(stringResource(Res.string.cs_ok), { emojiSendFailed = false },
                primary = true, modifier = Modifier.fillMaxWidth())
        }
    }

    // A late receipt, a room switch or another send attempt invalidates an open confirmation.
    val retry = retryMessageId?.let(byMessageId::get)?.takeIf { queueAction != null && it.canRetrySend }
    if (retryMessageId != null && retry == null) SideEffect { retryMessageId = null }
    RinloDialog(
        placement = DialogPlacement.Bottom,
        show = retry != null,
        onDismiss = { retryMessageId = null },
        title = stringResource(Res.string.chat_send_retry_title),
        summary = stringResource(Res.string.chat_send_retry_summary),
    ) {
        RinloDialogAction(
            stringResource(Res.string.chat_send_retry),
            onClick = {
                if (retry != null && retryMessageId == retry.id) {
                    retryMessageId = null
                    queueAction?.invoke(retry.id, ChatAttachmentQueueAction.Retry)
                }
            },
            primary = true,
            modifier = Modifier.fillMaxWidth(),
        )
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { retryMessageId = null },
            modifier = Modifier.fillMaxWidth())
    }
    val cancellation = cancellingAttachment?.let(byMessageId::get)?.takeIf {
        queueAction != null && it.isQueuedSend && (it.image || it.file != null)
    }?.id
    if (cancellingAttachment != null && cancellation == null) SideEffect { cancellingAttachment = null }
    RinloDialog(
        show = cancellation != null,
        onDismiss = { cancellingAttachment = null },
        title = stringResource(Res.string.chat_attachment_cancel),
        summary = stringResource(Res.string.chat_attachment_cancel_message),
    ) {
        RinloDialogAction(stringResource(Res.string.chat_attachment_stop), {
            if (cancellation != null && cancellingAttachment == cancellation) {
                cancellingAttachment = null
                queueAction?.invoke(cancellation, ChatAttachmentQueueAction.Cancel)
            }
        }, destructive = true, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { cancellingAttachment = null },
            modifier = Modifier.fillMaxWidth())
    }
    // The detail list includes all confirmed readers of this event, including those who advanced.
    // Forget the selection if the event disappears or its last reader leaves.
    val rawReaders = groupReadersEventId?.takeIf { room.group != null && !isRedacted(it) }
        ?.let(byEvent::get)?.takeIf { it.own && it.isSettled }?.groupReaders.orEmpty()
    val groupReaders = remember(rawReaders) { rawReaders.distinctBy { it.userId } }
    if (groupReadersEventId != null && groupReaders.isEmpty()) SideEffect { groupReadersEventId = null }
    if (groupReaders.isNotEmpty()) {
        GroupReadDetails(groupReaders, onDismiss = { groupReadersEventId = null })
    }
    val chosen = messageActions?.let(byMessageId::get)?.takeUnless { message ->
        message.groupChange != null || message.status == DirectMessageStatus.REDACTED || message.eventId?.let(::isRedacted) == true
    }
    val canRecallChosen = recallAvailable(chosen?.takeIf { it.own && it.isSettled }?.recallDeadline) && onRecallMessage != null
    val chosenEventId = chosen?.eventId
    RinloDialog(
        placement = DialogPlacement.Bottom,
        show = chosen != null, onDismiss = { messageActions = null },
        title = stringResource(Res.string.chat_message_actions), scrollContent = true) {
        if (chosen != null && chosenEventId != null) {
            RinloDialogAction(stringResource(Res.string.chat_quote_reply), onClick = {
                quoteEventId = chosen.eventId
                messageActions = null
            }, primary = true, modifier = Modifier.fillMaxWidth())
            if (activeForeground && chosen.isSettled && chosen.file?.isRinloVoiceClip == true && voiceTranscripts != null) {
                VoiceTranscriptActions(voiceTranscripts, VoiceTranscriptKey(room.id, chosenEventId), copyText) {
                    messageActions = null
                }
            }
            if (!chosen.own && onReportMessage != null) {
                RinloDialogAction(stringResource(Res.string.chat_report_action), onClick = {
                    reportTarget = chosenEventId
                    messageActions = null
                }, enabled = !busy, modifier = Modifier.fillMaxWidth())
            }
            if (canRecallChosen) RinloDialogAction(stringResource(Res.string.chat_recall_message), onClick = {
                recallConfirmation = chosen.eventId
                messageActions = null
            }, destructive = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
            if (onForwardMessage != null && (chosen.status == DirectMessageStatus.SENT || chosen.status == DirectMessageStatus.READ)) {
                RinloDialogAction(stringResource(Res.string.chat_forward_title), {
                    forwarding = ChatForwardSelection(listOf(chosenEventId))
                    messageActions = null
                }, enabled = !busy, modifier = Modifier.fillMaxWidth())
            }
            if (onMessageSelectionChange != null && (chosen.status == DirectMessageStatus.SENT || chosen.status == DirectMessageStatus.READ)) {
                RinloDialogAction(stringResource(Res.string.chat_select_messages), onClick = {
                    focus.clearFocus(force = true)
                    keyboard?.hide()
                    onTypingActivity(false)
                    messageActions = null
                    toggleSelection(chosenEventId)
                }, enabled = !busy, modifier = Modifier.fillMaxWidth())
            }
        }
        if (chosen != null && chosen.forwardedRecordCount == null && chosen.text.isNotBlank()) {
            RinloDialogAction(stringResource(Res.string.chat_copy_text), onClick = {
                copyText(chosen.text)
                messageActions = null
            }, modifier = Modifier.fillMaxWidth())
        }
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { messageActions = null },
            modifier = Modifier.fillMaxWidth())
    }

    val target = reportTarget?.takeUnless(::isRedacted)
    if (target != null && onReportMessage != null) {
        MessageReportDialog(target, onReportMessage, onDismiss = { reportTarget = null })
    }

    val recallTarget = recallConfirmation?.takeUnless(::isRedacted)?.let(byEvent::get)
        ?.takeIf { it.own && it.isSettled && it.recallDeadline != null && onRecallMessage != null }
    if (recallConfirmation != null && recallTarget == null) SideEffect { recallConfirmation = null }
    val stillReady = recallAvailable(recallTarget?.recallDeadline)
    RinloDialog(show = recallTarget != null, onDismiss = { recallConfirmation = null },
        placement = DialogPlacement.Bottom, dismissOnOutside = false,
        title = stringResource(Res.string.chat_recall_message),
        summary = stringResource(if (stillReady) Res.string.chat_recall_confirm else Res.string.chat_recall_expired)) {
        if (stillReady) RinloDialogAction(stringResource(Res.string.chat_recall_batch_accept), onClick = {
            val id = recallConfirmation
            if (id != null && recallTarget != null && id == recallTarget.eventId && recallStillAllowed(recallTarget.recallDeadline)) {
                recallConfirmation = null
                onRecallMessage?.invoke(id)
            }
        }, destructive = true, enabled = activeForeground && !busy, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(if (stillReady) Res.string.nickname_cancel else Res.string.dismiss), { recallConfirmation = null },
            modifier = Modifier.fillMaxWidth())
    }

    previewImage?.takeUnless(::isRedacted)?.takeIf { byEvent[it]?.image == true }?.let { id ->
        DisposableEffect(room.id, onPhotoViewerVisibilityChange != null) {
            onPhotoViewerVisibilityChange?.invoke(true)
            onDispose { onPhotoViewerVisibilityChange?.invoke(false) }
        }
        ChatImageViewer(id, loadImage, originalPhoto = byEvent[id]?.originalPhoto == true,
            onBack = { previewImage = null }, onForward = onForwardMessage?.let {
            {
                previewImage = null
                forwarding = ChatForwardSelection(listOf(id))
            }
        }, onSaveOriginal = onExportImage?.let { export -> { export(id, false) } },
            onSystemShare = onExportImage?.let { export -> { export(id, true) } })
    }
    if (onForwardMessage != null) {
        ChatForwardDialog(forwarding, shareTargets, activeForeground && !busy, onForwardMessage, onForwardMerged) { completed ->
            forwarding = null
            if (completed) onMessageSelectionChange?.invoke(emptyMap())
        }
    }
    if (choosingCard && contactCards != null && !mutedByGroup) {
        key(visualOwner, room.id, contactCards.isAdmin) {
            ChatContactCardPicker(room, contactCards, enabled = activeForeground && !busy) { choosingCard = false }
        }
    }
}

@Composable
internal fun ChatProfileAvatar(
    onOpen: (() -> Unit)?,
    openLabel: String? = null,
    size: Dp = 44.dp,
    content: @Composable () -> Unit,
) {
    val label = openLabel ?: stringResource(Res.string.moments_profile)
    val modifier = Modifier.size(size).clip(CircleShape)
    Box(
        modifier = if (onOpen == null) modifier else modifier.clickable(onClickLabel = label, role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun NewerMessagesArrow(onMoveHistory: (DirectHistoryAction) -> Unit) {
    ChatHistoryArrow(false, stringResource(Res.string.chat_load_newer)) {
        onMoveHistory(DirectHistoryAction.NEWER)
    }
}

@Composable
private fun OlderMessagesArrow(onMoveHistory: (DirectHistoryAction) -> Unit, failed: Boolean) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        ChatHistoryArrow(true, stringResource(Res.string.chat_load_older)) {
            onMoveHistory(DirectHistoryAction.OLDER)
        }
        if (failed) {
            val detail = stringResource(Res.string.chat_history_page_failed)
            AppText(
                stringResource(Res.string.chat_older_failed),
                Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.5f).padding(start = 32.dp, end = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = detail },
                style = RinloType.caption, color = LocalRinloColors.current.error,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LockedHistoryNotice(count: Int, restore: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AppText(pluralStringResource(Res.plurals.chat_encrypted_history, count, count),
            style = RinloType.caption.copy(textAlign = TextAlign.Center), color = LocalRinloColors.current.muted)
        if (restore != null) AppButton(stringResource(Res.string.history_recovery_title), restore,
            compact = true, primary = false)
    }
}

private enum class ArchivePosition { SEEKING, FOUND, MISSING }

@Composable
private fun ArchivedDirectRoom(
    room: DirectRoom,
    timeline: DirectTimeline,
    modifier: Modifier,
    onMoveHistory: (DirectHistoryAction) -> Unit,
    restoreHistory: (() -> Unit)?,
    pagingEnabled: Boolean,
    viewerId: String,
    onOpenContactProfile: ((String) -> Unit)?,
    selection: InboxSelection?,
    dismissSelection: () -> Unit,
) = BoxWithConstraints(modifier.fillMaxSize()) {
    val colors = LocalRinloColors.current
    val saved = timeline.takeIf { room.archivedThrough != null && room.archivedThrough == it.archivedThrough }
    val messages = saved?.messages.orEmpty().filter { it.status != DirectMessageStatus.ENCRYPTED }
    val unavailable = saved?.messages.orEmpty().size - messages.size
    val peer = accountDisplayName(room.label, room.peerId)
    val bubbleLimit = ((maxWidth - 32.dp) * 0.82f).coerceIn(1.dp, 540.dp)
    val list = rememberLazyListState()
    val target = selection?.hit?.message?.eventId
    val index = if (selection == null || target == null) -1 else messages.indexOfFirst {
        it.eventId == target && selection.query.matches(it)
    }
    val headers = 1 + (if (saved?.canLoadOlder == true) 1 else 0) + (if (unavailable > 0) 1 else 0)
    val edge = saved?.archivedOldest ?: saved?.messages?.firstOrNull()?.id
    val visited = remember(selection) { mutableSetOf<String?>() }
    var position by remember(selection) { mutableStateOf(ArchivePosition.SEEKING) }
    val seeking = selection != null && position == ArchivePosition.SEEKING
    val paging = rememberHistoryPaging(room.id, list, saved, pagingEnabled && !seeking, onMoveHistory) {
        if (seeking) dismissSelection()
    }
    // The hit is a hint, never an anchor or a source of message text. Only walk the
    // existing saved pages, once per advancing edge, including entirely hidden pages.
    LaunchedEffect(selection, pagingEnabled, edge, index, saved?.canLoadOlder, timeline.loadingHistory,
        timeline.historyLoadFailed, saved?.archivedThrough) {
        if (!seeking || !pagingEnabled || timeline.loadingHistory) return@LaunchedEffect
        when {
            index >= 0 -> {
                list.scrollToItem(headers + index)
                position = ArchivePosition.FOUND
            }
            timeline.historyLoadFailed -> position = ArchivePosition.MISSING
            saved == null -> return@LaunchedEffect
            !saved.canLoadOlder || saved.messages.any { it.eventId == target } || !visited.add(edge) ->
                position = ArchivePosition.MISSING
            else -> onMoveHistory(DirectHistoryAction.OLDER)
        }
    }
    // LazyColumn keeps the first visible key in place. At the top of an archive that
    // key can be the fixed notice instead of a message, so anchor to the first bubble.
    val firstId = messages.firstOrNull()?.id
    var previousFirst by remember(room.id, room.archivedThrough) { mutableStateOf(firstId) }
    SideEffect {
        if (!seeking && previousFirst != null && previousFirst != firstId) {
            val visible = list.layoutInfo.visibleItemsInfo
            val anchor = visible.firstOrNull { (it.key as? String)?.startsWith("archive:") == true }
            if (anchor != null && anchor != visible.firstOrNull()) {
                val index = messages.indexOfFirst { "archive:${it.id}" == anchor.key }
                if (index > 0) list.requestScrollToItem(headers + index, -anchor.offset)
            }
        }
        previousFirst = firstId
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().nestedScroll(paging),
        state = list,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item("archive-notice") {
            AppSectionTitle(stringResource(Res.string.chat_archived_title))
            AppText(stringResource(Res.string.chat_archived_detail), style = RinloType.detail, color = colors.muted)
        }
        if (saved?.canLoadOlder == true) item("archive-older") {
            if (saved.loadingHistory || seeking) AppProgress(Modifier.fillMaxWidth().heightIn(min = 48.dp))
            else OlderMessagesArrow(onMoveHistory, saved.historyLoadFailed)
        }
        if (messages.isEmpty() && unavailable == 0 && saved != null) item("archive-empty") {
            AppText(stringResource(Res.string.chat_archived_empty), style = RinloType.detail, color = colors.muted)
        }
        if (unavailable > 0) item("archive-unavailable") {
            LockedHistoryNotice(unavailable, restoreHistory)
        }
        items(messages, key = { "archive:${it.id}" }) { message ->
            val change = message.groupChange
            if (change != null) {
                ChatMembershipNotice(change, viewerId)
            } else if (message.status == DirectMessageStatus.REDACTED) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    AppText(redactedMessageLabel(message, peer), style = RinloType.caption, color = colors.muted)
                }
            } else ArchivedDirectBubble(message, peer, bubbleLimit, onOpenContactProfile,
                selection?.query?.text?.takeIf { message.eventId == target && index >= 0 })
        }
        if (saved?.canLoadNewer == true) item("archive-newer") {
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                if (saved.loadingHistory || seeking) AppProgress(Modifier.size(48.dp))
                else NewerMessagesArrow(onMoveHistory)
            }
        }
    }
    if (selection != null && position != ArchivePosition.FOUND) {
        AppSurface(Modifier.align(Alignment.BottomCenter).padding(16.dp), shape = PanelShape, color = colors.panel) {
            AppText(stringResource(if (seeking) Res.string.history_search_locating else Res.string.history_search_missing),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = RinloType.detail, color = colors.muted)
        }
    }
}

@Composable
private fun MessageSenderLabel(sender: String, timestamp: Long, role: GroupRole? = null) {
    val label = if (LocalRinloAppearance.current.chat.showMessageTime) {
        stringResource(Res.string.chat_sender_stamp, sender, formatMessageTime(timestamp))
    } else sender
    if (role == null || role == GroupRole.MEMBER) {
        AppText(label, style = RinloType.caption, color = LocalRinloColors.current.muted)
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            GroupRoleBadge(role)
            AppText(label, modifier = Modifier.weight(1f, fill = false),
                style = RinloType.caption, color = LocalRinloColors.current.muted)
        }
    }
}

@Composable
private fun ArchivedDirectBubble(
    message: DirectMessage, peer: String, bubbleLimit: Dp, onOpenContactProfile: ((String) -> Unit)?,
    selection: String?,
) {
    val colors = LocalRinloColors.current
    val momentsMedia = message.momentsMediaLink()
    val text = when {
        message.image -> stringResource(Res.string.chat_image_attach)
        message.file?.isEmojiMessage == true -> stringResource(Res.string.chat_emoji_preview)
        message.file != null -> stringResource(Res.string.chat_document)
        message.location != null -> stringResource(Res.string.chat_location_title)
        message.forwardedRecordCount != null -> stringResource(Res.string.chat_forward_preview)
        momentsMedia != null -> stringResource(momentsMedia.kind.chatLabel())
        message.momentsPostLink() != null -> stringResource(Res.string.chat_shared_post)
        else -> message.text
    }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.own) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MessageSenderLabel(if (message.own) stringResource(Res.string.tab_profile) else peer, message.timestamp)
        AppSurface(
            modifier = Modifier.widthIn(max = bubbleLimit),
            shape = PanelShape,
            color = if (message.own) colors.primaryContainer else colors.panel,
            contentColor = if (message.own) colors.onPrimaryContainer else colors.content,
        ) {
            val card = message.contactCard
            if (card != null) ContactCardBubble(card, onOpenContactProfile, own = message.own)
            else if (message.file?.isRinloVoiceClip == true) ChatVoiceBubble(message.own)
            else FoldableChatText(text, selection.orEmpty(), message.own, bubblePadding = true,
                style = LocalRinloAppearance.current.chat.textSize.message)
        }
        if (selection != null && (text != message.text || message.contactCard != null || message.file != null)) {
            val excerpt = historySearchExcerpt(message, selection)
            if (excerpt.isNotEmpty()) AppText(highlightedHistoryText(excerpt, selection),
                modifier = Modifier.widthIn(max = bubbleLimit), style = RinloType.detail)
        }
        if (message.aiGenerated) AiReplyDisclosure(Modifier.widthIn(max = bubbleLimit), own = message.own)
    }
}

// Deliberately outside the content surface and copy/long-press target. A one-word
// reply stays compact even if the disclosure wraps at large font sizes.
@Composable
internal fun AiReplyDisclosure(modifier: Modifier = Modifier, own: Boolean = false) {
    AppText(
        stringResource(Res.string.ai_reply_disclosure),
        modifier = modifier,
        style = RinloType.caption.copy(textAlign = if (own) TextAlign.End else TextAlign.Start),
        color = LocalRinloColors.current.muted,
    )
}

@Composable
private fun ChatEncryptionNotice() {
    Row(
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 9.dp, bottom = 1.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatEncryptionIcon(Modifier.size(14.dp))
        AppText(stringResource(Res.string.chat_encrypted), style = RinloType.caption, color = LocalRinloColors.current.muted)
    }
}

private val DirectMessage.isQueuedSend: Boolean
    get() = own && eventId == null && id.startsWith("txn:") && id.length > 4 &&
        (status == DirectMessageStatus.SENDING || status == DirectMessageStatus.FAILED)

private val DirectMessage.canRetrySend: Boolean
    get() = isQueuedSend && status == DirectMessageStatus.FAILED

private val DirectMessage.isSettled: Boolean
    get() = status == DirectMessageStatus.SENT || status == DirectMessageStatus.READ

@Composable
private fun ChatBubbleBackground(own: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val colors = LocalRinloColors.current
    AppSurface(
        modifier = modifier,
        shape = PanelShape,
        color = if (own) colors.primaryContainer else colors.panel,
        contentColor = if (own) colors.onPrimaryContainer else colors.content,
        content = content,
    )
}

@Composable
private fun MessageBubbleSurface(
    message: DirectMessage,
    bubbleWidth: Modifier,
    borderless: Boolean,
    onRetryMessage: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val bubble: @Composable () -> Unit = {
        // The thumbnail clips itself. A rounded parent would cut into the caption below it.
        if (borderless) Box(bubbleWidth) { content() }
        else ChatBubbleBackground(message.own, bubbleWidth, content)
    }
    if (message.own && message.status == DirectMessageStatus.FAILED) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChatFailedReceipt(
                stringResource(if (onRetryMessage != null) Res.string.chat_send_retry_label else Res.string.chat_send_failed),
                onRetryMessage,
            )
            bubble()
        }
    } else bubble()
}

@Composable
private fun MessageBubble(
    message: DirectMessage,
    sender: String,
    loadImage: suspend (String, Boolean) -> ByteArray?,
    senderRole: GroupRole?,
    visualOwner: String,
    roomId: String,
    loadInlineFile: suspend (InlineFileRequest) -> ByteArray?,
    coverKey: ChatCoverKey,
    quoted: DirectMessage?,
    quotedSender: String,
    openQuote: ((DirectMessage) -> Unit)?,
    searchQuery: String?,
    maximumWidth: Dp,
    onImagePreview: (String) -> Unit,
    onViewLocation: ((DirectLocation) -> Unit)?,
    onOpenRecord: ((String) -> Unit)?,
    onOpenContactProfile: ((String) -> Unit)?,
    onMessageActions: () -> Unit,
    onOpenMomentsMedia: ((MomentsMediaLink) -> Unit)?,
    onOpenMomentsPost: ((String) -> Unit)?,
    voicePlayback: ChatVoicePlayback?,
    voiceTranscripts: ChatVoiceTranscripts?,
    onMediaPreview: (() -> Unit)?,
    upload: ChatFileProgressUiState?,
    onRetryMessage: (() -> Unit)?,
    onCancelAttachment: (() -> Unit)?,
    readClock: State<Long>,
    markers: ChatReadMarkers,
    groupConversation: Boolean,
    onOpenGroupReaders: () -> Unit,
) {
    if (message.status == DirectMessageStatus.ENCRYPTED) return
    val colors = LocalRinloColors.current
    val messageActionsLabel = stringResource(Res.string.chat_message_actions)
    val imageEventId = message.eventId
    val file = message.file
    val location = message.location
    val recordCount = message.forwardedRecordCount
    val card = message.contactCard
    val momentsMedia = message.momentsMediaLink()
    val sharedPost = message.momentsPostLink()
    val visual = (message.image && imageEventId != null) || file?.visualMedia == true
    val borderless = visual && message.replyTo == null
    val inline = if (file?.visualMedia == true) InlineFileRequest(roomId, imageEventId, message.id) else null
    val bubbleWidth = when {
        visual -> Modifier.widthIn(max = minOf(maximumWidth, 300.dp))
        file != null && !file.isRinloVoiceClip -> Modifier.width(minOf(maximumWidth, 320.dp))
        else -> Modifier.widthIn(max = maximumWidth)
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.own) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (message.groupAnnouncement) {
            AppText(stringResource(Res.string.group_extra_bulletin),
                style = RinloType.caption, color = LocalRinloColors.current.primary)
        }
        MessageSenderLabel(sender, message.timestamp, senderRole)
        MessageBubbleSurface(message, bubbleWidth, borderless, onRetryMessage) {
            Column(horizontalAlignment = if (borderless && message.own) Alignment.End else Alignment.Start) {
                if (message.replyTo != null) {
                    Box(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
                        QuotedMessage(quoted, quotedSender,
                            onOpen = openQuote?.let { open -> { open(message) } },
                            onLongClick = onMessageActions.takeIf { message.eventId != null })
                    }
                }
                when {
                    card != null -> ContactCardBubble(card, onOpenContactProfile,
                        onMessageActions.takeIf { message.eventId != null },
                        own = message.own, query = searchQuery)
                    recordCount != null -> Row(
                        Modifier.combinedClickable(
                            role = Role.Button,
                            onClick = { message.eventId?.let { onOpenRecord?.invoke(it) } },
                            onLongClickLabel = messageActionsLabel,
                            onLongClick = onMessageActions,
                        ).padding(horizontal = 13.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ComposerToolIcon(ComposerSymbol.File, if (message.own) colors.onPrimaryContainer else colors.primary)
                        Column {
                            AppText(stringResource(Res.string.chat_forward_preview), style = RinloType.detail)
                            AppText(pluralStringResource(Res.plurals.chat_forward_record_count, recordCount, recordCount),
                                style = RinloType.caption)
                        }
                    }
                    location != null -> Column(
                        Modifier.then(if (onViewLocation == null) Modifier else Modifier.combinedClickable(
                            onClick = { onViewLocation(location) }, onLongClickLabel = messageActionsLabel,
                            onLongClick = onMessageActions,
                        )).padding(horizontal = 13.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ComposerToolIcon(ComposerSymbol.Location)
                            AppText(stringResource(Res.string.chat_location_title), style = RinloType.detail)
                        }
                        LocationCoordinates(location)
                        if (onViewLocation != null) AppText(stringResource(Res.string.chat_location_open_map),
                            style = RinloType.caption, color = colors.primary)
                    }
                    file?.isRinloVoiceClip == true -> ChatVoiceBubble(
                        message.own,
                        playback = voicePlayback ?: ChatVoicePlayback.IDLE,
                        onPlay = onMediaPreview,
                        onMessageActions = onMessageActions.takeIf { message.eventId != null },
                    )
                    file != null -> ChatFileRow(
                        file,
                        highlightedName = searchQuery?.takeIf {
                            !file.visualMedia && file.name.contains(it, ignoreCase = true)
                        }?.let { highlightedHistoryText(file.name, it, onAccent = message.own) },
                        onClick = onMediaPreview,
                        onMessageActions = onMessageActions.takeIf { message.eventId != null },
                        visualKey = inline?.let { request ->
                            ChatVisualIdentity(visualOwner, request, imageEventId?.let { coverKey(roomId, it, file, null) })
                        },
                        load = inline?.let { request -> { loadInlineFile(request) } },
                    )
                    message.image && imageEventId != null -> key(visualOwner, roomId, imageEventId) {
                        ChatImageThumbnail(
                            imageEventId, loadImage,
                            thumbnailRatio = message.thumbnailRatio,
                            motion = message.motionPhoto,
                            awaitingEcho = message.own && message.id.startsWith("txn:"),
                            onPreview = { onImagePreview(imageEventId) },
                            onMessageActions = onMessageActions,
                        )
                    }
                    message.image -> AppText(
                        stringResource(Res.string.chat_image_attach),
                        style = RinloType.detail,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                    )
                    (sharedPost != null || momentsMedia != null) && !LocalMemberFeatures.current.moments -> AppText(
                        stringResource(Res.string.chat_shared_post),
                        style = RinloType.detail,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                    )
                    sharedPost != null -> AppText(
                        stringResource(Res.string.chat_shared_post),
                        modifier = Modifier.combinedClickable(
                            role = Role.Button, onClickLabel = stringResource(Res.string.moments_post),
                            onClick = { onOpenMomentsPost?.invoke(sharedPost.id) },
                            onLongClickLabel = messageActionsLabel, onLongClick = onMessageActions,
                        ).padding(horizontal = 14.dp, vertical = 13.dp),
                        color = if (message.own) colors.onPrimaryContainer else colors.primary,
                    )
                    momentsMedia != null && onOpenMomentsMedia != null -> AppText(
                        stringResource(
                            if (momentsMedia.kind == MomentsMediaLink.Kind.PHOTO) Res.string.chat_image_open
                            else momentsMedia.kind.chatLabel(),
                        ), color = colors.primary,
                        modifier = Modifier.combinedClickable(
                            role = Role.Button, onClick = { onOpenMomentsMedia(momentsMedia) },
                            onLongClickLabel = messageActionsLabel, onLongClick = onMessageActions,
                        ).padding(horizontal = 13.dp, vertical = 10.dp),
                    )
                    else -> FoldableChatText(message.text, searchQuery.orEmpty(), message.own,
                        style = LocalRinloAppearance.current.chat.textSize.message,
                        onActions = onMessageActions, bubblePadding = true)
                }
                if (searchQuery != null && file != null && !file.isEmojiMessage && (file.visualMedia || file.isRinloVoiceClip) &&
                    file.name != message.text && file.name.contains(searchQuery, ignoreCase = true)
                ) {
                    AppText(highlightedHistoryText(file.name, searchQuery, onAccent = message.own && !borderless),
                        modifier = Modifier.padding(horizontal = if (borderless) 0.dp else 12.dp, vertical = 4.dp),
                        style = RinloType.detail)
                }
                if ((message.image || file != null) && message.text.isNotBlank()) {
                    val text: @Composable () -> Unit = {
                        FoldableChatText(message.text, searchQuery.orEmpty(), message.own,
                            modifier = if (borderless) Modifier else Modifier.fillMaxWidth(),
                            style = LocalRinloAppearance.current.chat.textSize.message,
                            onActions = onMessageActions, bubblePadding = true)
                    }
                    if (borderless) ChatBubbleBackground(message.own, Modifier.padding(top = 4.dp), text)
                    else text()
                }
            }
        }
        if (voiceTranscripts != null && imageEventId != null) {
            VoiceTranscriptRow(
                voiceTranscripts, VoiceTranscriptKey(roomId, imageEventId), incoming = !message.own,
                onMessageActions = onMessageActions, modifier = Modifier.widthIn(max = maximumWidth),
            )
        }
        if (message.aiGenerated) AiReplyDisclosure(Modifier.widthIn(max = maximumWidth), own = message.own)
        if (message.own) {
            when (message.status) {
                DirectMessageStatus.SENDING -> {
                    if (upload != null) {
                        ChatFileProgress(upload, Modifier.width(minOf(maximumWidth, 220.dp)), uploading = true)
                    }
                    ChatPendingReceipt(stringResource(Res.string.chat_sending))
                }
                DirectMessageStatus.FAILED -> Unit // The action is beside the failed bubble.
                DirectMessageStatus.SENT, DirectMessageStatus.READ -> if (groupConversation) {
                    GroupReadAvatars(markers.group[message.id].orEmpty(), onOpenGroupReaders)
                } else if (message.status != DirectMessageStatus.READ || message.id in markers.direct) {
                    DirectReceipt(message.status == DirectMessageStatus.READ,
                        message.readAt?.takeIf { it >= message.timestamp }, readClock)
                }
                DirectMessageStatus.ENCRYPTED, DirectMessageStatus.REDACTED -> Unit
            }
            if (onCancelAttachment != null &&
                (message.status == DirectMessageStatus.SENDING || message.status == DirectMessageStatus.FAILED)
            ) {
                AppButton(stringResource(Res.string.chat_attachment_cancel), onCancelAttachment, primary = false, compact = true)
            }
        }
    }
}

// Isolate the relative-time clock from the message body, media and gesture handlers.
@Composable
private fun DirectReceipt(read: Boolean, readAt: Long?, readClock: State<Long>) {
    val colors = LocalRinloColors.current
    val status = stringResource(if (read) Res.string.chat_receipt_read else Res.string.chat_receipt_sent)
    val readWhen = if (read && readAt != null && LocalRinloAppearance.current.chat.showReadTime) {
        chatReadTime(readAt, readClock.value)
    } else null
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        AppIcon(
            if (read) DoubleCheck else SingleCheck,
            Modifier.size(16.dp).then(
                if (readWhen == null) Modifier.semantics { contentDescription = status } else Modifier,
            ),
            tint = if (read) colors.primary else colors.muted,
        )
        if (readWhen != null) {
            AppText(readWhen, style = RinloType.caption, color = colors.muted, maxLines = 1)
        }
    }
}

@Composable
private fun QuotedMessage(
    quoted: DirectMessage?, sender: String, onOpen: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null,
) {
    val colors = LocalRinloColors.current
    val size = LocalRinloAppearance.current.chat.textSize
    val action = if (onOpen == null) Modifier else Modifier.clip(PanelShape).combinedClickable(
        role = Role.Button, onClickLabel = stringResource(Res.string.chat_quote_open), onClick = onOpen,
        onLongClick = onLongClick, onLongClickLabel = stringResource(Res.string.chat_message_actions),
    )
    Column(Modifier.background(colors.background, PanelShape).then(action).padding(horizontal = 9.dp, vertical = 5.dp)) {
        if (quoted?.status == DirectMessageStatus.REDACTED) {
            AppText(redactedMessageLabel(quoted), style = size.attribution, color = colors.muted)
        } else if (quoted == null) {
            AppText(stringResource(if (onOpen != null) Res.string.chat_quote_open else Res.string.chat_quote_unavailable),
                style = size.attribution, color = if (onOpen != null) colors.primary else colors.muted)
        } else {
            AppText(sender, style = size.attribution, color = colors.primary)
            val momentsMedia = quoted.momentsMediaLink()
            val card = quoted.contactCard
            val summary = when {
                card != null -> card.previewLabel()
                momentsMedia != null -> stringResource(momentsMedia.kind.chatLabel())
                quoted.forwardedRecordCount != null -> stringResource(Res.string.chat_forward_preview)
                quoted.momentsPostLink() != null -> stringResource(Res.string.chat_shared_post)
                else -> quoted.text.ifBlank {
                    quoted.file?.bubbleLabel() ?: stringResource(if (quoted.location != null) Res.string.chat_location_title else Res.string.chat_image_attach)
                }
            }
            // A link in this excerpt must not intercept a tap meant for the original.
            AppText(summary, style = size.quote, color = colors.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (quoted.aiGenerated) AiReplyDisclosure()
        }
    }
}

// Generated text must stay text even if it resembles the private format for a media share.
internal fun DirectMessage.momentsPostLink(): MomentsPostLink? =
    if (aiGenerated || contactCard != null || image || file != null || location != null || forwardedRecordCount != null ||
        status == DirectMessageStatus.REDACTED || status == DirectMessageStatus.ENCRYPTED
    ) null else MomentsPostLink.parse(text)

internal fun DirectMessage.momentsMediaLink(): MomentsMediaLink? =
    if (aiGenerated || contactCard != null) null else MomentsMediaLink.parse(text)

internal fun MomentsMediaLink.Kind.chatLabel() = when (this) {
    MomentsMediaLink.Kind.PHOTO -> Res.string.chat_image_attach
    MomentsMediaLink.Kind.GIF -> Res.string.moments_media_gif
    MomentsMediaLink.Kind.VIDEO -> Res.string.moments_media_video
}

internal val SingleCheck = checkIcon("Sent", "M5 12 L10 17 L20 7")
private val DoubleCheck = checkIcon("Read", "M2 12 L7 17 L17 7 M10 15 L12 17 L22 7")

private fun checkIcon(name: String, path: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }.build()
