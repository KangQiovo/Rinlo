package io.github.kangqiovo.rinlo.ui

import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.size
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ArrowDown
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbar
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbarDefaults
import top.yukonga.miuix.kmp.material.GlassDefaults

private enum class ChatLayer { Editor, History, Recording }

// Observe the history only. Never intercept a long press, a bubble tap or the tray's scroll.
private class HistoryActivity : NestedScrollConnection {
    // Null keeps the controls alive while a pointer is down, including during a long press.
    val touched = MutableStateFlow<Long?>(0L)

    // Only actual movement towards older messages counts. A tap, a new arrival,
    // or programmatic positioning after a search must not summon a jump button.
    private var olderDistance = 0f
    var seekingOlder by mutableStateOf(false)
        private set
    var viewportHeight = Float.MAX_VALUE

    fun resetSeek() {
        olderDistance = 0f
        seekingOlder = false
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y < 0f) resetSeek()
        if (consumed.y > 0f && (source == NestedScrollSource.UserInput || olderDistance > 0f)) {
            olderDistance += consumed.y
            if (olderDistance >= viewportHeight) seekingOlder = true
        }
        if (consumed.y != 0f && touched.value != null) touched.value = SystemClock.uptimeMillis()
        return Offset.Zero
    }
}

@Composable
private fun HistoryArrows(
    motion: HistoryActivity,
    clearance: Dp,
    topLoadsOlder: Boolean,
    top: (@Composable () -> Unit)?,
    bottom: (@Composable () -> Unit)?,
) {
    if (top == null && bottom == null) {
        LaunchedEffect(motion) { motion.resetSeek() }
        return
    }
    val context = LocalContext.current
    val access = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var exploring by remember(access) { mutableStateOf(access?.isTouchExplorationEnabled == true) }
    DisposableEffect(access) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
        access?.addTouchExplorationStateChangeListener(listener)
        onDispose { access?.removeTouchExplorationStateChangeListener(listener) }
    }

    // A first scrollable page, a jump or an arrival that opens a new direction gets a
    // fresh interval. Ordinary message/time recompositions must not restart the timer.
    var awake by remember { mutableStateOf(true) }
    LaunchedEffect(motion, exploring, top != null, bottom != null, topLoadsOlder) {
        if (topLoadsOlder) motion.resetSeek()
        if (exploring) return@LaunchedEffect
        val timeout = access?.getRecommendedTimeoutMillis(3_200,
            AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_ICONS) ?: 3_200
        motion.touched.collectLatest { time ->
            awake = true
            if (time != null) {
                delay(timeout.toLong())
                motion.resetSeek()
                awake = false
            }
        }
    }

    // Remove faded controls from hit testing and semantics, rather than leaving an
    // invisible 48 dp target over a message. The list viewport never changes size.
    Box(Modifier.fillMaxSize()) {
        if (top != null) {
            AnimatedVisibility(exploring || (awake && (topLoadsOlder || motion.seekingOlder)),
                Modifier.align(Alignment.TopCenter).padding(top = 4.dp),
                enter = fadeIn(tween(120)), exit = fadeOut(tween(200))) { top() }
        }
        if (bottom != null) {
            AnimatedVisibility(awake || exploring, Modifier.align(Alignment.BottomCenter).padding(bottom = clearance + 4.dp),
                enter = fadeIn(tween(120)), exit = fadeOut(tween(200))) { bottom() }
        }
    }
}

@Composable
internal actual fun ChatFloatingLayout(
    modifier: Modifier,
    topLoadsOlder: Boolean,
    bottomLoadsNewer: Boolean,
    topNavigation: (@Composable () -> Unit)?,
    bottomNavigation: (@Composable () -> Unit)?,
    messages: @Composable (bottomClearance: Dp) -> Unit,
    accessories: @Composable (viewportHeight: Dp) -> Unit,
    composer: @Composable () -> Unit,
    overlay: (@Composable () -> Unit)?,
) {
    val background = LocalRinloColors.current.background
    // Capture only the messages. Sampling the scaffold would feed the toolbar back into its own glass.
    val backdrop = if (LocalPageBackdrop.current != null) rememberLayerBackdrop(backgroundColor = background) else null
    SubcomposeLayout(modifier) { constraints ->
        // In a short split pane leave one 48 dp line plus the list margins where possible.
        val height = constraints.maxHeight.toDp()
        val limit = minOf(height * 0.84f, height - 64.dp).coerceAtLeast(minOf(100.dp, height))
        val editor = subcompose(ChatLayer.Editor) {
            CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                // Keep the pressed node and its pointer stream alive under the recording overlay.
                Column(Modifier.fillMaxWidth().graphicsLayer { alpha = if (overlay == null) 1f else 0f }) {
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false).padding(horizontal = 14.dp)) {
                        val available = maxHeight
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) { accessories(available) }
                    }
                    composer()
                }
            }
        }.single().measure(constraints.copy(minHeight = 0, maxHeight = limit.roundToPx()))

        // Measure the editor first, but paint it last. Waiting for an onSizeChanged write
        // would leave the list one frame behind every IME, tray or split-window resize.
        val clearance = editor.height.toDp()
        val history = subcompose(ChatLayer.History) {
            val capture = if (backdrop == null) Modifier else Modifier.layerBackdrop(backdrop)
            val motion = remember { HistoryActivity() }
            val visibleHeight = height - clearance
            motion.viewportHeight = (constraints.maxHeight - editor.height).coerceAtLeast(1).toFloat()
            // In a short window the only way to page takes priority over the return shortcut.
            val paging = topLoadsOlder && topNavigation != null
            val bottom = bottomNavigation?.takeIf {
                overlay == null && visibleHeight >= when {
                    bottomLoadsNewer -> if (paging) 104.dp else 52.dp
                    paging -> 176.dp
                    else -> 104.dp
                }
            }
            val top = topNavigation?.takeIf {
                overlay == null && visibleHeight >= when {
                    paging -> 52.dp
                    bottom != null -> 176.dp
                    else -> 104.dp
                }
            }
            Box(Modifier.fillMaxSize().nestedScroll(motion).pointerInput(motion) {
                try {
                    awaitPointerEventScope {
                        while (true) {
                            val down = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                            if (down && motion.touched.value != null) motion.touched.value = null
                            if (!down && motion.touched.value == null) motion.touched.value = SystemClock.uptimeMillis()
                        }
                    }
                } finally {
                    motion.touched.value = SystemClock.uptimeMillis()
                }
            }) {
                // The arrows sample actual scrolling messages, never a spacer or themselves.
                Box(Modifier.fillMaxSize().then(capture).background(background)) { messages(clearance) }
                CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                    HistoryArrows(motion, clearance, topLoadsOlder, top, bottom)
                }
            }
        }.single().measure(constraints)
        val recording = overlay?.let { content ->
            subcompose(ChatLayer.Recording) {
                CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                    Box(Modifier.fillMaxSize()) { content() }
                }
            }.single().measure(constraints)
        }
        layout(history.width, history.height) {
            history.placeRelative(0, 0)
            editor.placeRelative(0, history.height - editor.height)
            recording?.placeRelative(0, 0)
        }
    }
}

@Composable
internal actual fun ComposerSurface(expanded: Boolean, content: @Composable () -> Unit) {
    val colors = LocalRinloColors.current
    val backdrop = LocalPageBackdrop.current
    val radius = 32.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Preserve touch targets when a landscape IME leaves little more than one row.
        val short = maxHeight < 140.dp
        val edge = if (maxWidth < 300.dp) 8.dp else 14.dp
        val frame = Modifier.fillMaxWidth().padding(
            start = edge, end = edge, top = if (short) 2.dp else 8.dp, bottom = if (short) 4.dp else 12.dp,
        )
        if (backdrop == null) {
            val shape = RoundedCornerShape(radius)
            AppSurface(frame.shadow(6.dp, shape), shape, colors.panel, colors.content, content)
        } else {
            val glass = LocalRinloAppearance.current.glass
            val opacity by animateFloatAsState(
                if (expanded) 0.54f else 0.18f, tween(215), label = "composerGlass",
            )
            GlassFloatingToolbar(
                modifier = frame,
                backdrop = backdrop,
                cornerRadius = radius,
                outSidePadding = PaddingValues(0.dp),
                style = GlassDefaults.style(isDark = colors.background.luminance() < 0.5f),
                material = glass.material(DockMaterial, colors.background),
                fill = colors.panel.copy(alpha = opacity),
                stroke = glass.stroke(GlassFloatingToolbarDefaults.stroke()),
            ) { content() }
        }
    }
}

@Composable
internal actual fun ChatHistoryArrow(up: Boolean, label: String, onClick: () -> Unit) {
    RinloFloatingAction(label, 48.dp, onClick, opacity = 0.18f, material = DockMaterial.copy(blurRadius = 9.dp)) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ArrowDown),
            contentDescription = null,
            modifier = Modifier.size(24.dp).rotate(if (up) 180f else 0f),
            tint = LocalRinloColors.current.content,
        )
    }
}
