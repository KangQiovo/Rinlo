package io.github.kangqiovo.rinlo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kangqiovo.rinlo.chat.GroupCallInfo
import io.github.kangqiovo.rinlo.chat.GroupMember
import io.github.kangqiovo.rinlo.chat.GroupRoster
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.LockScreen
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.icon.symbol.MicSlash
import top.yukonga.miuix.kmp.icon.symbol.Waiting
import top.yukonga.miuix.kmp.icon.symbol.Phone
import top.yukonga.miuix.kmp.icon.symbol.SmallWindow
import top.yukonga.miuix.kmp.icon.symbol.Unlock
import top.yukonga.miuix.kmp.icon.symbol.Video
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

sealed interface GroupCallAction {
    data object Minimize : GroupCallAction
    data object Mute : GroupCallAction
    data object Camera : GroupCallAction
    data object Flip : GroupCallAction
    data object End : GroupCallAction
    data object LeaveKeepingCall : GroupCallAction
    data object Mode : GroupCallAction
    data object Audio : GroupCallAction
    data object DismissAudio : GroupCallAction
    data class Select(val output: CallOutput) : GroupCallAction {
        override fun toString() = "Select(${output.kind})"
    }
    data class Invite(val ids: Set<String>) : GroupCallAction {
        override fun toString() = "Invite(count=${ids.size})"
    }
}

/** Hosted by the secure call window. A mode change never activates a participant's camera. */
@Composable
fun GroupCallPage(
    info: GroupCallInfo, roster: GroupRoster?, ownId: String, name: String,
    audio: CallAudioState, muted: Boolean, camera: Boolean, canFlip: Boolean,
    connected: Set<String>, poor: Set<String>, error: String?,
    zoomState: State<CallZoom?>? = null, onZoom: (CallZoom, Float) -> Unit = { _, _ -> },
    videoUsers: Set<String> = connected,
    canKeepCall: Boolean = false, transferring: Boolean = false,
    moveLabel: String = "", onMoveCall: (() -> Unit)? = null,
    onAction: (GroupCallAction) -> Unit, videoTile: @Composable (String, Boolean) -> Unit,
) {
    val colors = LocalRinloColors.current
    val backdrop = if (LocalRinloAppearance.current.navigationStyle == RinloNavigationStyle.GLASS)
        rememberLayerBackdrop(backgroundColor = colors.background) else null
    val host = ownId == info.hostId
    val members = roster?.takeIf { it.roomId == info.roomId && it.joinedSelf(ownId) != null }
    val invitable = remember(members, ownId, info.participants, info.invited) {
        members?.let { it.invitable(ownId) - info.participants.toSet() - info.invited }
    }
    val canInvite = !transferring && !info.joining && !info.participatingElsewhere && (host || info.allowInvites)
    var inviting by remember(info.id, ownId, canInvite) { mutableStateOf(false) }
    var ending by remember(info.id, ownId, host, transferring, info.participantCount > 1) { mutableStateOf(false) }
    var locked by rememberSaveable(info.id, ownId, info.video) { mutableStateOf(false) }
    var hidden by rememberSaveable(info.id, ownId, info.video) { mutableStateOf(false) }
    var focus by rememberSaveable(info.id, ownId) { mutableStateOf<String?>(null) }
    val selected = focus?.takeIf { it in info.participants }
    LaunchedEffect(focus, selected) {
        if (focus != null && selected == null) { focus = null; hidden = false }
    }
    val visible = transferring || (!locked && (!info.video || !hidden))
    val dialog = inviting || ending || audio.choosing
    val allowTap = info.video && !locked && !dialog && !transferring
    val lens by remember(zoomState, info.video, camera, visible, transferring) {
        derivedStateOf(structuralEqualityPolicy()) {
            zoomState?.value?.takeIf { info.video && camera && visible && !transferring && it.adjustable }?.identity
        }
    }
    var expanded by remember(info.id, lens, dialog) { mutableStateOf(false) }
    fun restoreGallery() {
        focus = null
        hidden = false
        expanded = false
    }
    CallImmersiveMode(!visible)
    BackHandler(enabled = !dialog) {
        if (!locked) {
            when {
                selected != null -> restoreGallery()
                hidden -> hidden = false
                expanded -> expanded = false
                else -> onAction(GroupCallAction.Minimize)
            }
        }
    }
    val toggle = { hidden = !hidden }
    val tap = if (allowTap) Modifier.pointerInput(info.id, ownId) {
        detectTapGestures(onTap = { toggle() })
    } else Modifier
    val safe = WindowInsets.safeDrawing.union(WindowInsets.systemBarsIgnoringVisibility)
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).windowInsetsPadding(safe).then(tap)) {
        val short = maxHeight < 380.dp
        val tiny = short || maxWidth < 320.dp
        val density = LocalDensity.current
        var toolbarHeight by remember { mutableStateOf(64.dp) }
        var dockHeight by remember { mutableStateOf(96.dp) }
        val available = maxHeight - toolbarHeight - dockHeight
        val compactZoom = available < 220.dp
        val zoomHeight = when {
            lens == null || available < 80.dp -> 0.dp
            expanded && !compactZoom -> 100.dp
            else -> 48.dp
        }
        val capture = if (backdrop == null) Modifier else Modifier.layerBackdrop(backdrop)
        // A full-screen accessibility sibling would occlude every video tile. Offer the
        // chrome toggle on the parent without merging or clearing participant semantics.
        val controlsLabel = if (allowTap) stringResource(
            if (hidden) Res.string.rtc_show_controls else Res.string.rtc_hide_controls,
        ) else null
        val galleryAction = if (controlsLabel != null && selected == null) {
            Modifier.semantics {
                contentDescription = controlsLabel
                onClick(label = controlsLabel) { toggle(); true }
            }
        } else Modifier
        Box(Modifier.fillMaxSize().then(capture).background(colors.background).then(galleryAction)) {
            GroupGallery(
                info, members, ownId, muted, camera, connected, poor, videoUsers,
                top = if (visible) toolbarHeight else 0.dp,
                bottom = if (visible) dockHeight + zoomHeight else 0.dp,
                selected = selected, allowFocus = !locked && !dialog && !transferring,
                controlsLabel = controlsLabel,
                onTileTap = { id ->
                    if (info.video && selected == id) {
                        toggle()
                    } else {
                        focus = id.takeUnless { it == selected }
                        expanded = false
                        hidden = info.video && focus != null
                    }
                },
                videoTile = videoTile,
            )
            if (visible) {
                // Keep names legible as a long grid scrolls under the header.
                Box(Modifier.fillMaxWidth().height(toolbarHeight + 8.dp).background(Brush.verticalGradient(
                    0f to colors.background, .86f to colors.background.copy(alpha = .94f), 1f to Color.Transparent)))
            }
        }
        CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
            AnimatedVisibility(visible, enter = fadeIn(tween(160)), exit = fadeOut(tween(100))) {
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    GroupCallHeader(
                        Modifier.onSizeChanged { toolbarHeight = with(density) { it.height.toDp() } },
                        info = info, name = name, host = host, short = short, error = error, audioFailed = audio.failed, transferring = transferring,
                        canInvite = canInvite && !invitable.isNullOrEmpty(),
                        moveLabel = moveLabel, onMoveCall = onMoveCall?.takeIf { !dialog && !transferring },
                        onMinimize = { if (visible && !dialog) onAction(GroupCallAction.Minimize) },
                        onMode = { if (visible && !dialog && host && !transferring) onAction(GroupCallAction.Mode) },
                        onInvite = { if (visible && !dialog) inviting = true },
                    )
                    Spacer(Modifier.weight(1f))
                    val identity = lens
                    if (identity != null && zoomState != null && zoomHeight > 0.dp) key(identity) {
                        CallZoomDial(zoomState, identity, backdrop, expanded, compactZoom, Modifier,
                            toggle = { if (visible && !dialog) expanded = !expanded },
                            change = { source, ratio -> if (visible && !dialog) onZoom(source, ratio) })
                    }
                    GroupCallDock(
                        modifier = Modifier.onSizeChanged { dockHeight = with(density) { it.height.toDp() } }
                            .padding(vertical = if (short) 2.dp else 10.dp),
                        video = info.video, tiny = tiny, backdrop = backdrop,
                        muted = muted, camera = camera, canFlip = canFlip, audio = audio,
                    ) { action ->
                        if (visible && !dialog) {
                            if (action == GroupCallAction.End && host && info.participantCount > 1) {
                                if (!transferring) ending = true
                            }
                            else onAction(action)
                        }
                    }
                }
            }
            // Anchor both controls to the safe video viewport, not the varying height
            // between the toolbar and the camera dial. Only unlock survives locking.
            if (info.video && visible && !transferring && selected != null) {
                Box(Modifier.align(Alignment.CenterStart).padding(horizontal = 10.dp)) {
                    RinloFloatingAction(stringResource(Res.string.group_stage_restore), 48.dp,
                        { if (!dialog) restoreGallery() }, opacity = .74f) {
                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Back), null, Modifier.size(24.dp), tint = colors.content)
                    }
                }
            }
            if (info.video && !transferring && (visible || locked)) {
                Box(Modifier.align(Alignment.CenterEnd).padding(horizontal = 10.dp)) {
                    val label = stringResource(if (locked) Res.string.rtc_unlock else Res.string.rtc_lock)
                    RinloFloatingAction(label, 48.dp, { if (!dialog) locked = !locked }, opacity = .74f) {
                        Icon(rememberSymbolPainter(if (locked) MiuixIcons.Symbol.Unlock else MiuixIcons.Symbol.LockScreen),
                            null, Modifier.size(22.dp), tint = colors.content)
                    }
                }
            }
            when {
                audio.choosing -> CallOutputPicker(audio,
                    select = { onAction(GroupCallAction.Select(it)) },
                    dismiss = { onAction(GroupCallAction.DismissAudio) })
                inviting -> Scaffold(containerColor = Color.Transparent) {
                    RinloDialog(show = true, onDismiss = { inviting = false },
                        placement = DialogPlacement.Bottom, dismissOnOutside = false,
                        title = stringResource(Res.string.group_call_invite), scrollContent = true, translucentGlass = true) {
                        GroupCallPicker(invitable, emptySet(), stringResource(Res.string.group_call_invite),
                            requireChoice = true) { selection ->
                            inviting = false
                            if (canInvite && selection.isNotEmpty()) onAction(GroupCallAction.Invite(selection))
                        }
                        RinloDialogAction(stringResource(Res.string.nickname_cancel), { inviting = false },
                            modifier = Modifier.fillMaxWidth())
                    }
                }
                ending -> Scaffold(containerColor = Color.Transparent) {
                    RinloDialog(show = true, onDismiss = { ending = false },
                        placement = DialogPlacement.Bottom, dismissOnOutside = false,
                        title = stringResource(if (canKeepCall) Res.string.group_keep_title else Res.string.group_call_end_title),
                        scrollContent = true, translucentGlass = true) {
                        if (canKeepCall) {
                            AppText(stringResource(Res.string.group_keep_note), style = RinloType.detail, color = colors.muted,
                                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp))
                            RinloDialogAction(stringResource(Res.string.group_keep_leave), {
                                ending = false
                                onAction(GroupCallAction.LeaveKeepingCall)
                            }, modifier = Modifier.fillMaxWidth())
                        }
                        RinloDialogAction(stringResource(if (canKeepCall) Res.string.group_keep_all else Res.string.group_call_end), {
                            ending = false
                            onAction(GroupCallAction.End)
                        }, destructive = true, modifier = Modifier.fillMaxWidth())
                        RinloDialogAction(stringResource(Res.string.nickname_cancel), { ending = false },
                            modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupCallHeader(
    modifier: Modifier, info: GroupCallInfo, name: String, host: Boolean, short: Boolean, error: String?,
    audioFailed: Boolean, transferring: Boolean, canInvite: Boolean, onMinimize: () -> Unit, onMode: () -> Unit,
    onInvite: () -> Unit, moveLabel: String, onMoveCall: (() -> Unit)?,
) {
    val colors = LocalRinloColors.current
    val waiting = info.aloneSecondsLeft
    val notice = when {
        transferring -> stringResource(Res.string.group_keep_busy)
        !error.isNullOrBlank() -> error
        audioFailed -> stringResource(Res.string.rtc_audio_failed)
        info.joining -> stringResource(Res.string.group_call_joining)
        waiting != null -> stringResource(Res.string.group_call_wait, waiting)
        else -> null
    }
    val fallback = stringResource(if (info.video) Res.string.group_call_video else Res.string.group_call_voice)
    val canSwitch = host && !info.joining && !transferring
    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical = if (short) 2.dp else 6.dp)) {
        // Mirror the wider control cluster on both sides of the title. Extra actions
        // move below it on narrow screens instead of shifting or covering the name.
        val showModeText = maxWidth >= 276.dp
        val modeLimit = if (canInvite) 336.dp else 232.dp
        val inlineLabel = maxWidth >= modeLimit + 228.dp
        val modeInline = canSwitch && (inlineLabel || short && maxWidth >= modeLimit)
        val side = maxOf(if (onMoveCall == null) 48.dp else 100.dp, 48.dp + (if (modeInline && canInvite) 52.dp else 0.dp) +
            (if (modeInline && inlineLabel) 114.dp else 0.dp))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.width(side), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RinloFloatingAction(stringResource(Res.string.rtc_minimize), 48.dp, onMinimize, opacity = .74f) {
                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.SmallWindow), null, Modifier.size(22.dp), tint = colors.content)
                    }
                    if (onMoveCall != null) MoveCallButton(moveLabel, onMoveCall)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    AppText(name.ifBlank { fallback }, style = RinloType.section, color = colors.content,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    AppText(groupCallDuration(info), style = RinloType.caption.copy(fontFeatureSettings = "tnum"),
                        color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(Modifier.width(side), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (modeInline) GroupCallModeSwitch(info.video, inlineLabel, onMode)
                    if (canInvite) {
                        RinloFloatingAction(stringResource(Res.string.group_call_invite), 48.dp, onInvite, opacity = .74f) {
                            Icon(rememberSymbolPainter(MiuixIcons.Symbol.Add), null, Modifier.size(22.dp), tint = colors.content)
                        }
                    }
                }
            }
            if (canSwitch && !modeInline) GroupCallModeSwitch(info.video, showModeText, onMode)
            if (notice != null) {
                AppText(notice, Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    style = RinloType.detail.copy(textAlign = TextAlign.Center),
                    color = if (!error.isNullOrBlank() || audioFailed) colors.error else colors.muted,
                    maxLines = if (short) 1 else 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun GroupCallModeSwitch(video: Boolean, showText: Boolean, onMode: () -> Unit) {
    val colors = LocalRinloColors.current
    val label = stringResource(if (video) Res.string.rtc_to_voice else Res.string.rtc_to_video)
    IconButton(onClick = onMode, minWidth = 48.dp, minHeight = 48.dp,
        modifier = Modifier.widthIn(max = 162.dp).clip(CircleShape).background(colors.primaryContainer)
            .labelIconAction(label, true, action = onMode)) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(rememberSymbolPainter(if (video) MiuixIcons.Symbol.Phone else MiuixIcons.Symbol.Video),
                null, Modifier.size(20.dp), tint = colors.onPrimaryContainer)
            if (showText) AppText(label, style = RinloType.detail, color = colors.onPrimaryContainer,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun GroupCallDock(
    modifier: Modifier, video: Boolean, tiny: Boolean, backdrop: LayerBackdrop?,
    muted: Boolean, camera: Boolean, canFlip: Boolean, audio: CallAudioState, onAction: (GroupCallAction) -> Unit,
) {
    val actions = remember(video) {
        buildList<Pair<CallAction, GroupCallAction>> {
            add(CallAction.MIC to GroupCallAction.Mute)
            if (video) add(CallAction.SPEAKER to GroupCallAction.Audio)
            add(CallAction.HANG_UP to GroupCallAction.End)
            if (video) {
                add(CallAction.CAMERA to GroupCallAction.Camera)
                add(CallAction.FLIP to GroupCallAction.Flip)
            } else add(CallAction.SPEAKER to GroupCallAction.Audio)
        }
    }
    CallGlassDeck(modifier.widthIn(max = 84.dp * actions.size + 28.dp), backdrop, LocalRinloColors.current) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = if (tiny) 8.dp else 11.dp)) {
            val rows = actions.chunked((maxWidth / 52.dp).toInt().coerceAtLeast(1))
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { (key, action) ->
                            CallControl(key, Modifier.weight(1f), muted, camera, audio.current == CallOutputKind.SPEAKER,
                                canFlip, tiny, output = audio.current.takeUnless { audio.quickToggle }) { onAction(action) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupGallery(
    info: GroupCallInfo, roster: GroupRoster?, ownId: String, muted: Boolean, camera: Boolean,
    connected: Set<String>, poor: Set<String>, videoUsers: Set<String>, top: Dp, bottom: Dp,
    selected: String?, allowFocus: Boolean, controlsLabel: String?, onTileTap: (String) -> Unit,
    videoTile: @Composable (String, Boolean) -> Unit,
) {
    val ids = remember(info.participants, selected) { selected?.let { listOf(it) } ?: info.participants.distinct() }
    if (ids.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
        val gap = 8.dp
        // Do not resize a focused camera surface every time the controls appear.
        // The toolbar and dock overlay it, while names and mic badges avoid both.
        val focusedVideo = info.video && selected != null
        val paddingTop = if (focusedVideo) 0.dp else top
        val paddingBottom = if (focusedVideo) 0.dp else bottom
        val height = (maxHeight - paddingTop - paddingBottom - gap * 2).coerceAtLeast(1.dp)
        val columns = when {
            info.video && ids.size == 2 && height > maxWidth -> 1
            else -> (maxWidth / 145.dp).toInt().coerceIn(1, ids.size)
        }
        val rows = (ids.size + columns - 1) / columns
        val minTileHeight = if (info.video) 144.dp else 134.dp
        val maxTileHeight = if (info.video || selected != null) maxOf(height, minTileHeight) else 210.dp
        val cellHeight = ((height - gap * (rows - 1)) / rows).coerceIn(minTileHeight, maxTileHeight)
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns), modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
            contentPadding = PaddingValues(top = paddingTop + gap, bottom = paddingBottom + gap),
        ) {
            items(ids, key = { it }) { id ->
                val self = id == ownId
                val showVideo = info.video && (if (self) camera else id in videoUsers && id in connected)
                val status = when {
                    id in poor -> stringResource(Res.string.rtc_connection_weak)
                    !self && id !in connected -> stringResource(Res.string.group_call_connecting)
                    else -> null
                }
                GroupParticipant(
                    Modifier.fillMaxWidth().height(cellHeight), id, roster?.joinedMember(info.roomId, id),
                    host = id == info.hostId, status = status, showVideo = showVideo,
                    self = self, focused = id == selected, allowFocus = allowFocus, onTileTap = onTileTap,
                    controlsLabel = controlsLabel.takeIf { focusedVideo },
                    overlayTop = if (focusedVideo) top else 0.dp,
                    overlayBottom = if (focusedVideo) bottom else 0.dp,
                    microphoneMuted = when {
                        self -> muted.takeIf { info.microphoneMuted.containsKey(id) }
                        id !in connected -> null
                        else -> info.microphoneMuted[id]
                    }, videoTile = videoTile,
                )
            }
        }
    }
}

@Composable
private fun GroupParticipant(
    modifier: Modifier, id: String, member: GroupMember?, host: Boolean,
    status: String?, showVideo: Boolean, microphoneMuted: Boolean?,
    self: Boolean, focused: Boolean, allowFocus: Boolean, onTileTap: (String) -> Unit,
    controlsLabel: String?, overlayTop: Dp, overlayBottom: Dp,
    videoTile: @Composable (String, Boolean) -> Unit,
) {
    val colors = LocalRinloColors.current
    val name = accountDisplayName(member?.displayName, id)
    val caption = if (host) "${stringResource(Res.string.group_call_host)}  |  $name" else name
    val action = controlsLabel ?: stringResource(if (focused) Res.string.group_stage_restore else Res.string.group_stage_focus)
    val click by rememberUpdatedState { onTileTap(id) }
    // Do not merge children: the microphone and weak-link labels must stay independently readable.
    val focusAction = if (allowFocus) Modifier.semantics {
        if (controlsLabel != null) contentDescription = controlsLabel
        onClick(label = action) { click(); true }
    }.pointerInput(id, focused) { detectTapGestures(onTap = { click() }) } else Modifier
    Box(modifier.clip(RoundedCornerShape(26.dp)).background(colors.panel).then(focusAction)) {
        Box(Modifier.fillMaxSize().padding(top = overlayTop, bottom = overlayBottom + if (status == null) 24.dp else 42.dp),
            contentAlignment = Alignment.Center) {
            IdentityAvatar(name, size = if (focused) 112.dp else 64.dp, location = member?.avatarUrl)
        }
        if (showVideo) {
            Box(Modifier.matchParentSize().background(Color.Black)) { videoTile(id, focused) }
        }
        // In a two-row grid, the right-side lock can cover the next tile's top-right badge.
        ParticipantMicrophone(Modifier.align(Alignment.TopStart).padding(top = overlayTop).padding(8.dp), name, microphoneMuted)
        val shade = if (showVideo) Modifier.background(Brush.verticalGradient(
            listOf(Color.Transparent, Color.Black.copy(alpha = .74f)))) else Modifier
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = overlayBottom).then(shade)
            .padding(start = 10.dp, end = 10.dp, top = 20.dp, bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                AppText(caption, modifier = Modifier.weight(1f, fill = false), style = RinloType.detail,
                    color = if (showVideo) Color.White else colors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (self) AppText(stringResource(Res.string.tab_profile), modifier = Modifier
                    .background(colors.primaryContainer, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
                    style = RinloType.caption.copy(fontSize = 10.sp, lineHeight = 12.sp),
                    color = colors.onPrimaryContainer, maxLines = 1)
            }
            if (status != null) {
                AppText(status, style = RinloType.caption, color = if (showVideo) Color.White else colors.muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ParticipantMicrophone(modifier: Modifier, name: String, muted: Boolean?) {
    val label = stringResource(when (muted) {
        true -> Res.string.group_call_mic_off
        false -> Res.string.group_call_mic_on
        null -> Res.string.group_call_mic_unknown
    })
    val symbol = when (muted) {
        true -> MiuixIcons.Symbol.MicSlash
        false -> MiuixIcons.Symbol.Mic
        null -> MiuixIcons.Symbol.Waiting
    }
    val surface = when (muted) {
        true -> Color(0xFFC23243)
        false -> Color(0xFF097552)
        null -> Color(0xFF494D58)
    }
    // The state is never inferred from silence. A pending peer stays neutral.
    Box(modifier.size(26.dp).background(surface, CircleShape), contentAlignment = Alignment.Center) {
        Icon(rememberSymbolPainter(symbol), "$name | $label", Modifier.size(16.dp), tint = Color.White)
    }
}
