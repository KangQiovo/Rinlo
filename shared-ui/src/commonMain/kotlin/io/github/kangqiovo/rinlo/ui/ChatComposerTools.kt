package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal enum class ComposerSymbol {
    Send, Photo, Camera, Location, Video, File, ContactCard,
    VoiceMode, Call, VoiceClip, Microphone, Keyboard, Emoji,
}

@Composable
internal expect fun ComposerAction(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    primary: Boolean = false, destructive: Boolean = false,
)

/** A passive surface. Gesture owners such as voice recording and emoji stay in the shared UI. */
@Composable
internal expect fun ComposerPanel(
    modifier: Modifier = Modifier, tint: Color = Color.Unspecified, content: @Composable () -> Unit,
)

@Composable
internal expect fun ComposerSearchField(
    value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier,
)

@Composable
internal expect fun ComposerIconButton(symbol: ComposerSymbol, label: String, enabled: Boolean, onClick: () -> Unit)

@Composable
internal expect fun ComposerTrayButton(turn: State<Float>, label: String, enabled: Boolean, onClick: () -> Unit)

@Composable
internal expect fun ComposerToolIcon(symbol: ComposerSymbol, tint: Color = LocalRinloColors.current.primary)

@Composable
internal expect fun ComposerToolTile(
    modifier: Modifier,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
)

@Composable
internal expect fun ChatPendingReceipt(label: String)

@Composable
internal expect fun ChatFailedReceipt(label: String, onClick: (() -> Unit)?)

@Composable
internal expect fun ChatHistoryArrow(up: Boolean, label: String, onClick: () -> Unit)

@Composable
internal expect fun ChatFloatingLayout(
    modifier: Modifier,
    topLoadsOlder: Boolean,
    bottomLoadsNewer: Boolean,
    topNavigation: (@Composable () -> Unit)?,
    bottomNavigation: (@Composable () -> Unit)?,
    messages: @Composable (bottomClearance: Dp) -> Unit,
    accessories: @Composable (viewportHeight: Dp) -> Unit,
    composer: @Composable () -> Unit,
    overlay: (@Composable () -> Unit)?,
)

@Composable
internal expect fun ComposerSurface(expanded: Boolean, content: @Composable () -> Unit)

private data class ComposerTool(val label: StringResource, val symbol: ComposerSymbol, val run: () -> Unit)

// The 40 dp circles have 4 dp of touch padding on each side. Keep the same
// 48 dp hit targets in both input modes without reserving that padding twice.
internal val ComposerButtonSize = 48.dp
internal val ComposerButtonGap = 1.dp
private const val ToolColumns = 3

private class ToolGridSize(captionHeight: Dp, compact: Boolean) {
    val spacing = if (compact) 6.dp else 10.dp
    val edge = if (compact) 2.dp else 6.dp
    val top = if (compact) 6.dp else 12.dp
    val tilePadding = if (compact) 4.dp else 9.dp
    val labelGap = if (compact) 4.dp else 6.dp
    // In a short viewport reserve one line and let an actual second line grow its row.
    val tileHeight = maxOf(ComposerButtonSize, 24.dp + tilePadding * 2 + labelGap + captionHeight * (if (compact) 1 else 2))

    fun height(rows: Int) = if (rows == 0) 0.dp else top + edge + tileHeight * rows + spacing * (rows - 1)
}

@Composable
internal expect fun ChatMessageField(
    emojiInput: ChatEmojiInput,
    session: String,
    roomId: String,
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    fieldModifier: Modifier,
    submissionEnabled: Boolean,
    hasAttachment: Boolean,
    onSubmit: () -> Unit,
)

@Composable
internal fun ChatComposerTools(
    expanded: Boolean,
    showTray: Boolean,
    enabled: Boolean,
    canSend: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSend: () -> Unit,
    onChooseImage: (() -> Unit)?,
    onOpenCamera: (() -> Unit)?,
    onOpenLocation: (() -> Unit)?,
    onChooseVideo: (() -> Unit)?,
    onOpenCalls: (() -> Unit)?,
    onChooseFile: (() -> Unit)?,
    onChooseContactCard: (() -> Unit)?,
    emojiInput: ChatEmojiInput,
    loadNotoEmoji: (suspend (String) -> ByteArray?)?,
    onSendNotoEmoji: ((String, Boolean) -> Unit)?,
    emojiAsText: Boolean,
    onOpenVoice: (() -> Unit)?,
    voice: ChatVoiceUiState?,
    voiceActions: ChatVoiceActions?,
    onReturnToKeyboard: () -> Unit,
    onCloseVoice: () -> Unit,
    onVoiceReleaseChange: (VoiceRelease) -> Unit,
    editor: @Composable (Modifier) -> Unit,
) {
    val tools = buildList {
        when {
            onChooseImage != null && onChooseVideo != null ->
                add(ComposerTool(Res.string.chat_tool_media, ComposerSymbol.Photo, onChooseImage))
            onChooseImage != null -> add(ComposerTool(Res.string.chat_tool_photos, ComposerSymbol.Photo, onChooseImage))
            onChooseVideo != null -> add(ComposerTool(Res.string.chat_tool_video, ComposerSymbol.Video, onChooseVideo))
        }
        if (onOpenCamera != null) add(ComposerTool(Res.string.chat_camera_capture, ComposerSymbol.Camera, onOpenCamera))
        if (onOpenCalls != null) add(ComposerTool(Res.string.chat_tool_calls, ComposerSymbol.Call, onOpenCalls))
        if (onOpenLocation != null) add(ComposerTool(Res.string.chat_location_title, ComposerSymbol.Location, onOpenLocation))
        if (onChooseFile != null) add(ComposerTool(Res.string.chat_tool_files, ComposerSymbol.File, onChooseFile))
        if (onChooseContactCard != null) add(ComposerTool(Res.string.chat_contact_card, ComposerSymbol.ContactCard, onChooseContactCard))
    }
    val seamless = LocalRinloAppearance.current.seamlessNavigation
    val prefs = LocalRinloAppearance.current.chat
    val showSendButton = !prefs.enterToSend
    val showVoice = voice != null && voiceActions != null
    // One tray owner so scrolling, Back, the IME and voice mode dismiss either panel.
    var emojiRequested by remember(emojiInput) { mutableStateOf(false) }
    val emojiOpen = emojiRequested && expanded && !showVoice && onSendNotoEmoji != null
    if (emojiRequested && !emojiOpen) SideEffect { emojiRequested = false }
    val showEmoji = emojiOpen && showTray
    val showTools = !emojiOpen && !showVoice && expanded && showTray && tools.isNotEmpty()
    // The button can move between voice and keyboard rows, or be remeasured as the IME leaves.
    // Keep one reversible animation above both rows, independent of the tray's visibility delay.
    val open = expanded && !showVoice && !emojiOpen
    val turn = animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = tween(if (seamless) 285 else 210),
        label = "composerToolsTurn",
    )
    val toggleButton: @Composable (Boolean) -> Unit = { available ->
        ComposerTrayButton(
            turn = turn,
            label = stringResource(if (open) Res.string.chat_tools_collapse else Res.string.chat_tools_expand),
            enabled = available || open,
        ) {
            emojiRequested = false
            if (showVoice) onCloseVoice()
            onExpandedChange(!open)
        }
    }
    // Keep a single live editor or press target. An outgoing copy could steal focus or begin a second recording.
    val voiceProgress = animateFloatAsState(
        targetValue = if (showVoice) 1f else 0f,
        animationSpec = tween(if (seamless) 220 else 145),
        label = "composerMode",
    )
    ComposerSurface(expanded = expanded || voice != null && voice.phase != ChatVoicePhase.READY) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            val density = LocalDensity.current
            val gap = ComposerButtonGap
            val leading = if (onOpenVoice != null) ComposerButtonSize + gap else 0.dp
            val toggle = if (tools.isNotEmpty()) ComposerButtonSize + gap else 0.dp
            val send = if (showSendButton) ComposerButtonSize + gap else 0.dp
            val emoji = if (onSendNotoEmoji != null) ComposerButtonSize + gap else 0.dp
            val trailing = toggle + emoji + if (canSend) send else 0.dp
            val scrollButtons = maxWidth < leading + trailing
            val editorType = prefs.textSize.message
            val minimumEditor = 36.dp + with(density) { editorType.fontSize.toDp() } * 3
            // Include Send before the first keystroke: typing must not move the editor to a different row.
            val stacked = maxWidth < leading + toggle + emoji + send + minimumEditor
            val controlsBelow = if (stacked) ComposerButtonSize + 4.dp else 0.dp
            val preferredBar = controlsBelow + maxOf(52.dp, 28.dp + with(density) { editorType.lineHeight.toDp() })
            // A landscape IME can leave just one line between the title and keyboard.
            // Give up padding before clipping the field outline or the 48 dp actions.
            val inset = ((maxHeight - preferredBar) / 2).coerceIn(0.dp, 6.dp)
            val available = maxHeight - inset * 2
            val minimumBar = if (!stacked && !showTools) minOf(preferredBar, available) else preferredBar
            val caption = with(density) { RinloType.caption.lineHeight.toDp() }
            val rows = (tools.size + ToolColumns - 1) / ToolColumns
            val regular = ToolGridSize(caption, compact = false)
            val grid = if (available < minimumBar + regular.height(rows)) ToolGridSize(caption, compact = true) else regular
            // On very short windows the whole composer can scroll. Do not steal recording drag gestures.
            val emojiHeight = (available - minimumBar).coerceIn(160.dp, 300.dp)
            val required = if (showEmoji) emojiHeight else grid.height(if (showTools) 1 else 0)
            val scrollTogether = !showVoice && available < minimumBar + required
            val scroll = if (scrollTogether) Modifier.verticalScroll(rememberScrollState()) else Modifier
            val trayHeight = if (showEmoji) emojiHeight else grid.height(if (showTools) rows else 0)
            val barHeight = if (showVoice) available else maxOf(minimumBar, available - trayHeight)
            Column(Modifier.fillMaxWidth().padding(vertical = inset).then(scroll)) {
                Box(
                    Modifier.fillMaxWidth().heightIn(max = barHeight).animateContentSize(tween(195), alignment = Alignment.BottomCenter)
                        .graphicsLayer {
                            val remaining = if (showVoice) 1f - voiceProgress.value else voiceProgress.value
                            alpha = 1f - 0.65f * remaining
                            if (seamless) {
                                translationY = (if (showVoice) 7.dp else (-7).dp).toPx() * remaining
                                scaleX = 1f - 0.025f * remaining
                                scaleY = scaleX
                            }
                        },
                ) {
                    if (voice != null && voiceActions != null) {
                        val hold = voice.microphoneGranted && when (voice.phase) {
                            ChatVoicePhase.READY -> true
                            ChatVoicePhase.STARTING, ChatVoicePhase.RECORDING, ChatVoicePhase.FINISHING ->
                                voice.mode == ChatVoiceMode.HOLD
                            else -> false
                        }
                        // Do not put the press target inside a scroll container. Upward drags belong to recording.
                        val voiceScroll = if (hold) Modifier else Modifier.heightIn(max = minOf(320.dp, barHeight))
                            .verticalScroll(rememberScrollState())
                        Column(Modifier.fillMaxWidth().then(voiceScroll)) {
                            ChatVoiceControls(voice, voiceActions, onReturnToKeyboard, onVoiceReleaseChange, toggleButton)
                        }
                    } else {
                        // One stable field even across folding, window resizing and IME inset changes.
                        editor(Modifier.align(Alignment.Center).fillMaxWidth().padding(
                            start = if (stacked) 0.dp else leading,
                            end = if (stacked) 0.dp else trailing,
                            bottom = controlsBelow,
                        ))
                        val overflow = if (scrollButtons) Modifier.horizontalScroll(rememberScrollState()) else Modifier
                        Row(
                            Modifier.align(if (stacked) Alignment.BottomCenter else Alignment.Center).fillMaxWidth().then(overflow),
                            horizontalArrangement = Arrangement.spacedBy(gap),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (onOpenVoice != null) ComposerIconButton(
                                ComposerSymbol.VoiceMode, stringResource(Res.string.chat_voice_title), enabled,
                            ) {
                                onExpandedChange(false)
                                onOpenVoice()
                            }
                            if (!scrollButtons) Spacer(Modifier.weight(1f))
                            if (showSendButton && canSend) ComposerIconButton(ComposerSymbol.Send, stringResource(Res.string.chat_send), true, onSend)
                            if (onSendNotoEmoji != null) ComposerIconButton(
                                ComposerSymbol.Emoji,
                                stringResource(if (emojiOpen) Res.string.emoji_collapse else Res.string.emoji_open),
                                enabled || emojiOpen,
                            ) {
                                emojiRequested = !emojiOpen
                                onExpandedChange(!emojiOpen)
                            }
                            if (tools.isNotEmpty()) toggleButton(enabled)
                        }
                    }
                }
                AnimatedVisibility(
                    visible = showTools || showEmoji,
                    enter = expandVertically(tween(if (seamless) 275 else 180), expandFrom = Alignment.Top) +
                        fadeIn(tween(145, delayMillis = 45)),
                    exit = shrinkVertically(tween(if (seamless) 235 else 160), shrinkTowards = Alignment.Top) +
                        fadeOut(tween(145)),
                ) {
                    // During the exit transition keep the outgoing panel in place with its
                    // interactions disabled, so a closing emoji grid never flashes the tools.
                    var lastWasEmoji by remember { mutableStateOf(showEmoji) }
                    if ((showEmoji || showTools) && lastWasEmoji != showEmoji) {
                        SideEffect { lastWasEmoji = showEmoji }
                    }
                    if ((showEmoji || !showTools && lastWasEmoji) && onSendNotoEmoji != null) {
                        NotoEmojiPicker(
                            height = emojiHeight, enabled = enabled && showEmoji,
                            load = loadNotoEmoji, send = onSendNotoEmoji, input = emojiInput, asText = emojiAsText,
                        )
                    } else ComposerToolGrid(tools, enabled, grid) { tool ->
                        if (!showTools) return@ComposerToolGrid
                        onExpandedChange(false)
                        tool.run()
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerToolGrid(
    tools: List<ComposerTool>, enabled: Boolean, size: ToolGridSize, onChoose: (ComposerTool) -> Unit,
) {
    val colors = LocalRinloColors.current
    val spacing = size.spacing
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = size.edge, end = size.edge, top = size.top, bottom = size.edge)) {
        val minimumWidth = ComposerButtonSize * ToolColumns + spacing * (ToolColumns - 1)
        val horizontal = if (maxWidth < minimumWidth) Modifier.horizontalScroll(rememberScrollState()) else Modifier
        // A tiny window already scrolls the entire composer. Never nest an unbounded vertical scroller.
        val vertical = if (constraints.hasBoundedHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(
            horizontal.width(maxOf(minimumWidth, maxWidth)).then(vertical),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            // Give rounding pixels to individual columns instead of wrapping the last tile to a new line.
            tools.chunked(ToolColumns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    row.forEach { tool ->
                        val label = stringResource(tool.label)
                        ComposerToolTile(
                            Modifier.weight(1f).heightIn(min = size.tileHeight),
                            label, enabled, onClick = { onChoose(tool) },
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = size.tilePadding),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(size.labelGap, Alignment.CenterVertically),
                            ) {
                                ComposerToolIcon(tool.symbol, tint = if (enabled) colors.primary else colors.muted)
                                AppText(
                                    label, style = RinloType.caption.copy(textAlign = TextAlign.Center),
                                    color = if (enabled) colors.content else colors.muted,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (row.size == 1) repeat(ToolColumns - 1) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
