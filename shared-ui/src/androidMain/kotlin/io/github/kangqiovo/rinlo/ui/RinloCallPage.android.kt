package io.github.kangqiovo.rinlo.ui

import android.view.WindowInsetsController
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import top.yukonga.miuix.kmp.basic.Scaffold
import io.github.kangqiovo.rinlo.ui.resources.rtc_to_video
import io.github.kangqiovo.rinlo.ui.resources.rtc_to_voice
import io.github.kangqiovo.rinlo.ui.resources.rtc_mode_invite
import io.github.kangqiovo.rinlo.ui.resources.rtc_mode_wait
import io.github.kangqiovo.rinlo.ui.resources.rtc_mode_failed
import io.github.kangqiovo.rinlo.ui.resources.rtc_mode_cancel
import io.github.kangqiovo.rinlo.ui.resources.rtc_mode_accept
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.DialogWindowProvider
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.rtc_minimize
import io.github.kangqiovo.rinlo.ui.resources.rtc_lock
import io.github.kangqiovo.rinlo.ui.resources.rtc_unlock
import io.github.kangqiovo.rinlo.ui.resources.rtc_show_controls
import io.github.kangqiovo.rinlo.ui.resources.rtc_hide_controls
import io.github.kangqiovo.rinlo.ui.resources.rtc_full_screen
import io.github.kangqiovo.rinlo.ui.resources.rtc_swap_view
import io.github.kangqiovo.rinlo.ui.resources.rtc_connection_weak
import io.github.kangqiovo.rinlo.ui.resources.rtc_camera_on
import io.github.kangqiovo.rinlo.ui.resources.rtc_camera_off
import io.github.kangqiovo.rinlo.ui.resources.rtc_remote_paused
import io.github.kangqiovo.rinlo.ui.resources.rtc_answer
import io.github.kangqiovo.rinlo.ui.resources.rtc_camera
import io.github.kangqiovo.rinlo.ui.resources.rtc_close
import io.github.kangqiovo.rinlo.ui.resources.rtc_decline
import io.github.kangqiovo.rinlo.ui.resources.rtc_hangup
import io.github.kangqiovo.rinlo.ui.resources.rtc_mic
import io.github.kangqiovo.rinlo.ui.resources.rtc_muted
import io.github.kangqiovo.rinlo.ui.resources.rtc_state_muted
import io.github.kangqiovo.rinlo.ui.resources.rtc_secure
import io.github.kangqiovo.rinlo.ui.resources.rtc_speaker
import io.github.kangqiovo.rinlo.ui.resources.rtc_switch
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbar
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbarDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.glassSurface
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.LockScreen
import top.yukonga.miuix.kmp.icon.symbol.Unlock
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.icon.symbol.SmallWindow
import top.yukonga.miuix.kmp.icon.symbol.MyDevice
import top.yukonga.miuix.kmp.icon.symbol.MicSlash
import top.yukonga.miuix.kmp.icon.symbol.Phone
import top.yukonga.miuix.kmp.icon.symbol.Replace
import top.yukonga.miuix.kmp.icon.symbol.Video
import top.yukonga.miuix.kmp.icon.symbol.VolumeUp
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

enum class CallAction { DECLINE, ANSWER, HANG_UP, SPEAKER, MIC, CAMERA, FLIP, CLOSE, MINIMIZE }

/** The call host keeps this position while its full-screen dialog is removed. */
class CallPreviewPosition internal constructor(x: Float = 1f, y: Float = .20f) {
    internal var x by mutableFloatStateOf(x)
    internal var y by mutableFloatStateOf(y)

    internal companion object {
        val saver = listSaver<CallPreviewPosition, Float>(
            save = { listOf(it.x, it.y) },
            restore = { CallPreviewPosition(it[0], it[1]) },
        )
    }
}

@Composable
fun rememberCallPreviewPosition(callId: String) =
    rememberSaveable(callId, saver = CallPreviewPosition.saver) { CallPreviewPosition() }

/** The video render targets belong to the Android call session. The UI can be recreated freely. */
@Composable
fun RinloCallPage(
    name: String, peerId: String, title: String, status: String, glassEnabled: Boolean,
    poorNetwork: Boolean, remotePaused: Boolean,
    ringing: Boolean, ended: Boolean, interactive: Boolean, video: Boolean,
    muted: Boolean, speaker: Boolean, camera: Boolean, switchable: Boolean,
    action: (CallAction) -> Unit,
    preview: (@Composable () -> Unit)?, remote: (@Composable () -> Unit)?,
    connected: Boolean = interactive && !ringing && !ended,
    previewPosition: CallPreviewPosition = rememberCallPreviewPosition(peerId),
    zoom: CallZoom? = null,
    onZoom: (CallZoom, Float) -> Unit = { _, _ -> },
    zoomState: State<CallZoom?>? = null,
    audio: CallAudioState = CallAudioState(),
    onSelectOutput: (CallOutput) -> Unit = {},
    onDismissOutput: () -> Unit = {},
    canSwitchMode: Boolean = false,
    modeInvited: Boolean = false,
    modeWaiting: Boolean = false,
    modeFailed: Boolean = false,
    onSwitchMode: () -> Unit = {},
    onAnswerMode: (Boolean) -> Unit = {},
    moveLabel: String = "", onMoveCall: (() -> Unit)? = null,
) {
    val colors = LocalRinloColors.current
    val backdrop = if (glassEnabled && !ringing) rememberLayerBackdrop(backgroundColor = colors.background) else null
    val canLock = connected && interactive && !ringing && !ended
    val canToggleControls = video && canLock
    var hidden by rememberSaveable(peerId, canToggleControls) { mutableStateOf(false) }
    var locked by rememberSaveable(peerId, canLock) { mutableStateOf(false) }
    var swap by rememberSaveable(peerId) { mutableStateOf(false) }
    val visible = !(canToggleControls && hidden || canLock && locked)
    // Capture results can arrive every frame. Only a change of session or availability
    // affects video layout; the readout and wheel observe the actual ratios themselves.
    val source = zoomState ?: rememberUpdatedState(zoom)
    val identity by remember(source) {
        derivedStateOf(structuralEqualityPolicy()) { source.value?.takeIf { it.adjustable }?.identity }
    }
    val lens = identity?.takeIf { video && camera && interactive && !ringing && !ended }
    var expanded by remember(peerId, lens, visible) { mutableStateOf(false) }
    BackHandler(enabled = expanded) { expanded = false }
    val toggle = { hidden = !hidden }
    BackHandler(enabled = canLock && locked) { }
    CallImmersiveMode(!visible)
    val hero = if (swap && preview != null && remote != null) preview else remote
    val thumbnail = if (swap && preview != null && remote != null) remote else preview
    val actions = when {
        ended -> listOf(CallAction.CLOSE)
        ringing -> listOf(CallAction.DECLINE, CallAction.ANSWER)
        !interactive -> listOf(CallAction.HANG_UP)
        video -> listOf(CallAction.MIC, CallAction.SPEAKER, CallAction.HANG_UP, CallAction.CAMERA, CallAction.FLIP)
        else -> listOf(CallAction.MIC, CallAction.HANG_UP, CallAction.SPEAKER)
    }
    val pickingOutput = audio.choosing && interactive && !ended && !ringing && visible
    val allowTap = canToggleControls && !locked && !pickingOutput
    // Observe only unclaimed taps. Button presses and thumbnail drags belong to their own children.
    val tap = if (allowTap) Modifier.pointerInput(peerId) {
        detectTapGestures(onTap = { toggle() })
    } else Modifier
    Box(Modifier.fillMaxSize().background(colors.background).then(tap)) {
        val capture = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier
        Box(Modifier.fillMaxSize().then(capture).background(colors.background)) {
            val videoAlpha = animateFloatAsState(if (hero == null) 0f else 1f, tween(220))
            if (hero != null) Box(Modifier.fillMaxSize().graphicsLayer { alpha = videoAlpha.value }) { hero() }
            if (remote != null && visible) {
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                    Color.Black.copy(alpha = 0.68f), Color.Transparent, Color.Black.copy(alpha = 0.30f),
                ))))
            }
        }
        if (allowTap) {
            val label = stringResource(if (visible) Res.string.rtc_hide_controls else Res.string.rtc_show_controls)
            Box(Modifier.matchParentSize().labelIconAction(label, true, action = toggle))
        }
        val safe = WindowInsets.safeDrawing.union(WindowInsets.systemBarsIgnoringVisibility)
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(safe).padding(horizontal = 10.dp)) {
            val frameWidth = maxWidth
            val short = maxHeight < 390.dp
            val tiny = maxHeight < 272.dp
            val fg = if (hero == null) colors.content else Color.White
            val sub = if (hero == null) colors.muted else Color.White.copy(alpha = 0.94f)
            // Camera video can be pure white or black independent of the app theme.
            val deck = if (hero == null) colors else colors.copy(
                panel = Color(0xFF15161A), background = Color(0xFF414247),
                content = Color.White, muted = Color(0xFFBCBDC3),
            )
            var toolbarHeight by remember { mutableIntStateOf(0) }
            var zoomHeight by remember(lens) { mutableIntStateOf(0) }
            val dispatch: (CallAction) -> Unit = {
                if (visible) {
                    if (it == CallAction.FLIP || it == CallAction.CAMERA) expanded = false
                    if (it == CallAction.SPEAKER) expanded = false
                    if (!pickingOutput) action(it)
                }
            }
            AnimatedVisibility(visible, enter = fadeIn(tween(160)), exit = fadeOut(tween(100))) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().padding(vertical = if (short) 0.dp else 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            if (interactive && !ended) {
                                val label = stringResource(Res.string.rtc_minimize)
                                val minimize = { dispatch(CallAction.MINIMIZE) }
                                IconButton(onClick = minimize, minWidth = 48.dp, minHeight = 48.dp,
                                    modifier = Modifier.size(48.dp).clip(CircleShape)
                                        .background(if (hero == null) colors.panel.copy(alpha = 0.82f) else Color.Black.copy(alpha = .40f))
                                        .labelIconAction(label, true, action = minimize)) {
                                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.SmallWindow), null, Modifier.size(24.dp), tint = fg)
                                }
                            }
                        }
                        if (onMoveCall != null) {
                            MoveCallButton(moveLabel) { if (visible && !pickingOutput) onMoveCall() }
                        }
                        if (canSwitchMode && canLock && !tiny) {
                            val label = stringResource(if (video) Res.string.rtc_to_voice else Res.string.rtc_to_video)
                            val toggleMode = { if (visible && !pickingOutput) onSwitchMode() }
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                IconButton(onClick = toggleMode, minWidth = 48.dp, minHeight = 48.dp,
                                    modifier = Modifier.clip(CircleShape)
                                        .background(if (hero == null) colors.panel.copy(alpha = .82f) else Color.Black.copy(alpha = .42f))
                                        .labelIconAction(label, true, action = toggleMode)) {
                                    Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(rememberSymbolPainter(if (video) MiuixIcons.Symbol.Phone else MiuixIcons.Symbol.Video),
                                            null, Modifier.size(19.dp), tint = fg)
                                        AppText(if (modeFailed) stringResource(Res.string.rtc_mode_failed) else label,
                                            style = RinloType.detail, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        } else Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(rememberSymbolPainter(MiuixIcons.Symbol.Lock), null, Modifier.size(16.dp), tint = sub)
                            AppText(if (tiny) status else if (ringing) stringResource(Res.string.rtc_secure)
                                else if (frameWidth < 340.dp) title
                                else title + " ｜ " + stringResource(Res.string.rtc_secure),
                                style = RinloType.detail, color = sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (onMoveCall != null && frameWidth >= 370.dp) Spacer(Modifier.size(48.dp))
                        Box(Modifier.size(48.dp)) {
                            if (canLock) CallLockButton(false, hero != null) { if (visible) locked = true }
                        }
                    }
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        // Measure the dock first. The dial fits into whatever space remains, so the
                        // camera and hang-up controls stay put even in landscape or a split screen.
                        val dialHeight = when {
                            lens == null || maxHeight < 48.dp -> 0.dp
                            expanded && maxHeight >= 190.dp -> 100.dp
                            else -> 48.dp
                        }
                        val showAvatar = hero == null && !tiny && maxHeight - dialHeight >= 160.dp && (!short || ringing)
                        Column(
                            Modifier.fillMaxSize().padding(top = if (short) 0.dp else 14.dp, bottom = dialHeight)
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(if (short) 5.dp else 12.dp,
                                if (hero != null) Alignment.Top else Alignment.CenterVertically),
                        ) {
                            if (showAvatar) {
                                IdentityAvatar(name, if (short) 58.dp else 92.dp, lookupUserId = peerId,
                                    modifier = Modifier.padding(bottom = if (short) 0.dp else 6.dp))
                            }
                            AppText(name, style = if (short || hero != null) RinloType.title else
                                RinloType.title.copy(fontSize = 26.sp, lineHeight = 32.sp),
                                color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!tiny) AppText(status, style = RinloType.body.copy(textAlign = TextAlign.Center), color = sub)
                            if (poorNetwork || remotePaused) {
                                AppText(stringResource(if (poorNetwork) Res.string.rtc_connection_weak else Res.string.rtc_remote_paused),
                                    style = RinloType.detail.copy(textAlign = TextAlign.Center), color = sub)
                            }
                        }
                        if (lens != null && dialHeight > 0.dp) key(lens) {
                            CompositionLocalProvider(LocalRinloColors provides deck) {
                                val reserved = with(LocalDensity.current) { dialHeight.roundToPx() }
                                CallZoomDial(
                                    source, lens, backdrop, expanded, compact = maxHeight < 190.dp,
                                    modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged {
                                        // Reserve room up front and release it only once the shrinking
                                        // wheel clears the preview. Don't resize the video every frame.
                                        if (expanded || it.height <= reserved) zoomHeight = reserved
                                    },
                                    toggle = { if (visible) expanded = !expanded },
                                    change = { camera, ratio -> if (visible) onZoom(camera, ratio) },
                                )
                            }
                        }
                    }
                    val dock = Modifier.onSizeChanged { toolbarHeight = it.height }
                        .padding(top = if (!short) 12.dp else if (lens != null) 8.dp else 0.dp,
                            bottom = if (short) 2.dp else 12.dp)
                        .widthIn(max = minOf(458.dp, 84.dp * actions.size + 28.dp))
                    val controls: @Composable () -> Unit = {
                        BoxWithConstraints(Modifier.fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = if (short) 8.dp else 11.dp)) {
                            val rows = if (maxWidth >= 52.dp * actions.size) listOf(actions) else actions.chunked((maxWidth / 52.dp).toInt().coerceAtLeast(1))
                            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                rows.forEach { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                        row.forEach { key ->
                                            CallControl(key, Modifier.weight(1f), muted, camera, speaker, switchable, tiny,
                                                colors = deck, narrow = frameWidth < 320.dp,
                                                output = audio.current.takeUnless { audio.quickToggle }) { dispatch(key) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (ringing) {
                        // Keep these two decisions far apart. The in-call toolbar appears only after answering.
                        Row(Modifier.widthIn(max = 344.dp).fillMaxWidth()
                            .padding(bottom = if (short) 8.dp else 44.dp)) {
                            actions.forEach { key ->
                                CallControl(key, Modifier.weight(1f), muted, camera, speaker, switchable, tiny,
                                    videoAnswer = video) { dispatch(key) }
                            }
                        }
                    } else if (actions.size == 1) {
                        // Keep the preview exclusion area, but only the button itself has a surface.
                        val key = actions.single()
                        CompositionLocalProvider(LocalPageBackdrop provides backdrop, LocalRinloColors provides deck) {
                            CallControl(key, dock.padding(bottom = if (short) 6.dp else 24.dp),
                                muted, camera, speaker, switchable, tiny, standalone = true) { dispatch(key) }
                        }
                    } else CallGlassDeck(dock, backdrop, deck, controls)
                }
            }
            if (thumbnail != null && !ended) {
                val density = LocalDensity.current
                val start = if (visible) with(density) { (if (short) 52.dp else 64.dp).roundToPx() } else 0
                val bottom = if (visible) toolbarHeight + zoomHeight else 0
                val safeHeight = (constraints.maxHeight - start - bottom).coerceAtLeast(0)
                val width = minOf(125.dp, maxWidth * .26f, with(density) { safeHeight.toDp() * .70f })
                if (width >= 48.dp) {
                    val w = with(density) { width.roundToPx() }
                    val h = (w / .72f).roundToInt()
                    val travelX = (constraints.maxWidth - w).coerceAtLeast(0)
                    val travelY = (constraints.maxHeight - h).coerceAtLeast(0)
                    val end = (travelY - bottom).coerceAtLeast(start)
                    val shape = RoundedCornerShape(18.dp)
                    // Anchor to the whole safe viewport. Temporary chrome only clamps the drawn
                    // position so a hidden toolbar never shifts an unobstructed video.
                    val bounds = Modifier.absoluteOffset {
                        IntOffset((travelX * previewPosition.x).roundToInt(),
                            (travelY * previewPosition.y).roundToInt().coerceIn(start, end))
                    }.width(width).aspectRatio(.72f).clip(shape).background(Color.Black)
                        .border(1.dp, Color.White.copy(alpha = .55f), shape)
                    Box(bounds) {
                        thumbnail()
                        if (!locked) {
                            val label = stringResource(Res.string.rtc_swap_view)
                            val move = Modifier.matchParentSize().pointerInput(travelX, travelY, start, end) {
                                detectDragGestures { change, delta ->
                                    change.consume()
                                    if (travelX > 0) previewPosition.x = (previewPosition.x + delta.x / travelX).coerceIn(0f, 1f)
                                    if (travelY > 0) {
                                        val from = (previewPosition.y * travelY).coerceIn(start.toFloat(), end.toFloat())
                                        previewPosition.y = (from + delta.y).coerceIn(start.toFloat(), end.toFloat()) / travelY
                                    }
                                }
                            }
                            if (hero != null) {
                                val swapFeeds = { swap = !swap }
                                Box(move.clickable(role = Role.Button, onClick = swapFeeds)
                                    .labelIconAction(label, true, action = swapFeeds))
                            } else Box(move)
                        }
                    }
                }
            }
            if (locked && canLock) {
                // A quick second tap here must never land on hang-up or the lock button.
                Box(Modifier.align(Alignment.CenterStart)) {
                    CallLockButton(true, hero != null) {
                        locked = false
                        hidden = false
                    }
                }
            }
        }
        if (canSwitchMode && (modeInvited || modeWaiting) && !locked) {
            CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                Scaffold(containerColor = Color.Transparent) {
                    val decline = { onAnswerMode(false) }
                    RinloDialog(true, decline, secure = true,
                        title = stringResource(if (modeInvited) Res.string.rtc_mode_invite else Res.string.rtc_mode_wait),
                        summary = name, scrollContent = true, translucentGlass = glassEnabled) {
                        if (modeInvited) RinloDialogAction(stringResource(Res.string.rtc_mode_accept),
                            { onAnswerMode(true) }, primary = true, modifier = Modifier.fillMaxWidth())
                        RinloDialogAction(stringResource(if (modeInvited) Res.string.rtc_decline else Res.string.rtc_mode_cancel),
                            decline, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        } else if (pickingOutput) {
            CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                CallOutputPicker(audio, onSelectOutput, onDismissOutput)
            }
        }
    }
}

@Composable
private fun CallLockButton(locked: Boolean, onVideo: Boolean, onClick: () -> Unit) {
    val colors = LocalRinloColors.current
    val label = stringResource(if (locked) Res.string.rtc_unlock else Res.string.rtc_lock)
    val symbol = if (locked) MiuixIcons.Symbol.Unlock else MiuixIcons.Symbol.LockScreen
    IconButton(
        onClick = onClick, minWidth = 48.dp, minHeight = 48.dp,
        modifier = Modifier.size(48.dp).clip(CircleShape)
            .background(if (onVideo) Color.Black.copy(alpha = .50f) else colors.panel.copy(alpha = .88f))
            .labelIconAction(label, true, action = onClick),
    ) {
        Icon(rememberSymbolPainter(symbol), null, Modifier.size(24.dp),
            tint = if (onVideo) Color.White else colors.content)
    }
}

/** The secure call dialog owns its bars independently of the activity underneath. */
@Composable
internal fun CallImmersiveMode(hidden: Boolean) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    val controller = window?.insetsController
    if (hidden && controller != null) DisposableEffect(controller) {
        val oldBehavior = controller.systemBarsBehavior
        val bars = android.view.WindowInsets.Type.systemBars()
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(bars)
        onDispose {
            controller.show(bars)
            controller.systemBarsBehavior = oldBehavior
        }
    }
}

@Composable
internal fun CallControl(
    key: CallAction, modifier: Modifier, muted: Boolean, camera: Boolean, speaker: Boolean,
    switchable: Boolean, tiny: Boolean, videoAnswer: Boolean = false,
    colors: RinloColors = LocalRinloColors.current, narrow: Boolean = false,
    standalone: Boolean = false, output: CallOutputKind? = null,
    onClick: () -> Unit,
) {
    val label = stringResource(when (key) {
        CallAction.DECLINE -> Res.string.rtc_decline
        CallAction.ANSWER -> Res.string.rtc_answer
        CallAction.HANG_UP -> Res.string.rtc_hangup
        CallAction.SPEAKER -> output?.label ?: Res.string.rtc_speaker
        CallAction.MIC -> if (muted) Res.string.rtc_muted else Res.string.rtc_mic
        CallAction.CAMERA -> if (camera) Res.string.rtc_camera_off else Res.string.rtc_camera_on
        CallAction.FLIP -> Res.string.rtc_switch
        CallAction.CLOSE -> Res.string.rtc_close
        CallAction.MINIMIZE -> Res.string.rtc_minimize
    })
    val glyph = when (key) {
        CallAction.DECLINE, CallAction.HANG_UP -> MiuixIcons.Symbol.Phone
        CallAction.ANSWER -> if (videoAnswer) MiuixIcons.Symbol.Video else MiuixIcons.Symbol.Phone
        CallAction.SPEAKER -> output?.icon ?: MiuixIcons.Symbol.VolumeUp
        CallAction.MIC -> if (muted) MiuixIcons.Symbol.MicSlash else MiuixIcons.Symbol.Mic
        CallAction.CAMERA -> MiuixIcons.Symbol.Video
        CallAction.FLIP -> MiuixIcons.Symbol.Replace
        CallAction.CLOSE -> MiuixIcons.Symbol.Close1
        CallAction.MINIMIZE -> MiuixIcons.Symbol.SmallWindow
    }
    val enabled = key != CallAction.FLIP || (switchable && camera)
    val selected = when (key) {
        CallAction.SPEAKER -> if (output == null) speaker else output != CallOutputKind.EARPIECE
        CallAction.MIC -> muted
        CallAction.CAMERA -> camera
        else -> null
    }
    val hangup = key == CallAction.DECLINE || key == CallAction.HANG_UP
    val incoming = key == CallAction.DECLINE || key == CallAction.ANSWER
    val large = (incoming || standalone) && !tiny
    val size = if (large) 64.dp else 48.dp
    val accent = key == CallAction.CLOSE || selected == true
    val fill = when {
        hangup -> Color(0xFFC63442)
        key == CallAction.ANSWER -> Color(0xFF107954)
        accent -> colors.primary
        LocalRinloAppearance.current.navigationStyle == RinloNavigationStyle.GLASS ->
            colors.background.copy(alpha = if (colors.content.luminance() > .5f) .48f else .38f)
        else -> colors.background.copy(alpha = .89f)
    }
    val ink = when {
        !enabled -> colors.muted
        hangup || key == CallAction.ANSWER -> Color.White
        accent -> colors.onPrimary
        else -> colors.content
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (large) 9.dp else 4.dp)) {
        val symbol: @Composable () -> Unit = {
            Icon(rememberSymbolPainter(glyph), null, Modifier.size(if (large) 29.dp else 24.dp).graphicsLayer {
                rotationZ = if (hangup) 135f else 0f
            }, tint = ink)
        }
        if (standalone) {
            RinloFloatingAction(label, size, onClick, opacity = .86f,
                tint = fill, showStroke = false, symbol = symbol)
        } else {
            IconButton(
                onClick = onClick, enabled = enabled,
                minWidth = 48.dp, minHeight = 48.dp,
                modifier = Modifier.size(size).clip(CircleShape).background(fill)
                    .labelIconAction(label, enabled, selectedState = selected, action = onClick),
            ) { symbol() }
        }
        if (!tiny) AppText(if (narrow && key == CallAction.CAMERA) stringResource(Res.string.rtc_camera) else label,
            style = when {
                incoming || standalone -> RinloType.detail
                colors.content == Color.White -> RinloType.caption.copy(
                    shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = .68f), blurRadius = 5f))
                else -> RinloType.caption
            },
            color = if (enabled) colors.content else colors.muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Both window managers use the same footprint for their initial placement and drag limits. */
fun miniCallSize(video: Boolean) = if (video) DpSize(88.dp, 116.dp) else DpSize(98.dp, 48.dp)

/** A single restore target. Separate windows can sample only our own surface, never the app below. */
@Composable
fun RinloMiniCall(
    name: String?, status: String, video: Boolean, muted: Boolean, weak: Boolean,
    remote: (@Composable () -> Unit)?, onExpand: () -> Unit,
    modifier: Modifier = Modifier, peerId: String? = null,
) {
    val size = miniCallSize(video)
    val colors = LocalRinloColors.current
    val appearance = LocalRinloAppearance.current
    val shape = if (video) RoundedCornerShape(18.dp) else CircleShape
    val liveVideo = video && remote != null
    val backdrop = if (!liveVideo && appearance.navigationStyle == RinloNavigationStyle.GLASS) {
        rememberLayerBackdrop(backgroundColor = colors.panel)
    } else null
    val glass = if (backdrop == null) Modifier else glassSurface(backdrop, GlassPopupDefaults.visuals(
        material = appearance.glass.material(GlassPopupDefaults.material(), colors.panel),
        stroke = appearance.glass.stroke(GlassPopupDefaults.stroke()),
    ))(shape)
    val restore = stringResource(Res.string.rtc_full_screen)
    val description = listOfNotNull(
        name, status,
        if (muted) stringResource(Res.string.rtc_state_muted) else null,
        if (weak) stringResource(Res.string.rtc_connection_weak) else null,
    ).joinToString(", ")
    val indicator = if (weak) Color(0xFFFFAB30) else colors.muted
    Box(modifier.size(size.width, size.height).clip(shape)
        .border(1.dp, colors.content.copy(alpha = .11f), shape)) {
        val capture = if (backdrop == null) Modifier else Modifier.layerBackdrop(backdrop)
        Box(Modifier.matchParentSize().then(capture).background(colors.panel)) {
            if (liveVideo) remote?.invoke()
        }
        Box(Modifier.fillMaxSize().then(glass).clearAndSetSemantics {}) {
            if (video) {
                if (liveVideo) {
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        0.48f to Color.Transparent, 1f to Color.Black.copy(alpha = .77f),
                    )))
                } else {
                    Box(Modifier.align(Alignment.Center).padding(bottom = 16.dp)) {
                        if (name != null) IdentityAvatar(name, 36.dp, lookupUserId = peerId)
                        else Icon(rememberSymbolPainter(MiuixIcons.Symbol.Video), null, Modifier.size(24.dp), tint = colors.primary)
                    }
                }
                if (weak || muted) Box(Modifier.align(Alignment.TopEnd).padding(8.dp)
                    .size(8.dp).background(indicator, CircleShape).border(1.dp, colors.panel, CircleShape))
                Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 5.dp, vertical = 7.dp)) {
                    MiniCallTime(status, if (liveVideo) Color.White else colors.content, video = true)
                }
            } else {
                Row(Modifier.fillMaxSize().padding(start = 8.dp, end = 7.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                        if (name != null) IdentityAvatar(name, 30.dp, lookupUserId = peerId)
                        else Icon(rememberSymbolPainter(MiuixIcons.Symbol.Phone), null, Modifier.size(20.dp), tint = colors.primary)
                        if (weak || muted) Box(Modifier.align(Alignment.BottomEnd).size(9.dp)
                            .background(indicator, CircleShape).border(1.5.dp, colors.panel, CircleShape))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        MiniCallTime(status, colors.content, video = false)
                    }
                }
            }
        }
        // Keep touches above the Android video texture. The parent drag detector
        // consumes movement after touch slop, cancelling the tap on this surface.
        Box(Modifier.matchParentSize()
            .clickable(role = Role.Button, onClickLabel = restore, onClick = onExpand)
            .semantics { contentDescription = restore; stateDescription = description })
    }
}

@Composable
private fun MiniCallTime(status: String, color: Color, video: Boolean) {
    // Preserve all digits when a call crosses the hour mark, including at large font scales.
    val widthLimit = if (video) 78f else 48f
    val nominal = minOf(14f, widthLimit / (status.length.coerceIn(5, 9) * .56f))
    val textSize = (nominal / LocalDensity.current.fontScale.coerceAtLeast(1f)).sp
    AppText(status, style = RinloType.section.copy(fontSize = textSize, lineHeight = textSize * 1.22f,
        fontFeatureSettings = "tnum"), maxLines = 1, overflow = TextOverflow.Ellipsis, color = color)
}

/** One sampled surface, like the composer. Stacking another opaque panel inside it hides the video. */
@Composable
internal fun CallGlassDeck(
    modifier: Modifier, backdrop: LayerBackdrop?, colors: RinloColors, content: @Composable () -> Unit,
) {
    val radius = 44.dp
    if (backdrop == null) {
        AppSurface(modifier, RoundedCornerShape(radius), colors.panel, colors.content, content)
    } else {
        val glass = LocalRinloAppearance.current.glass
        GlassFloatingToolbar(
            modifier = modifier, backdrop = backdrop, cornerRadius = radius,
            outSidePadding = PaddingValues(0.dp),
            style = GlassDefaults.style(isDark = colors.background.luminance() < 0.5f),
            material = glass.material(DockMaterial, colors.background),
            fill = colors.panel.copy(alpha = .18f),
            stroke = glass.stroke(GlassFloatingToolbarDefaults.stroke()),
        ) { content() }
    }
}

@Composable
internal fun MoveCallButton(label: String, action: () -> Unit) {
    RinloFloatingAction(label, 48.dp, action, opacity = .8f) {
        Icon(rememberSymbolPainter(MiuixIcons.Symbol.MyDevice), null, Modifier.size(23.dp),
            tint = LocalRinloColors.current.content)
    }
}

@Composable
fun CallMoveDialog(title: String, summary: String, positive: String?, cancel: String,
    onConfirm: () -> Unit, onDismiss: () -> Unit) {
    Scaffold(containerColor = Color.Transparent) {
        RinloDialog(true, onDismiss, secure = true, title = title, summary = summary, scrollContent = true,
            translucentGlass = LocalRinloAppearance.current.navigationStyle == RinloNavigationStyle.GLASS) {
            if (positive != null) RinloDialogAction(positive, onConfirm, primary = true, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(cancel, onDismiss, primary = positive == null, modifier = Modifier.fillMaxWidth())
        }
    }
}
