package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource

/** The Android host supplies the chat player, including audio focus and pause-on-background. */
val LocalMomentsDraftVideo = staticCompositionLocalOf<(@Composable (String, String) -> Unit)?> { null }

internal class DraftCover(val image: ImageBitmap?)
@Composable internal expect fun rememberDraftCover(item: MomentsLocalMedia): DraftCover?
@Composable internal expect fun DraftRemoveButton(label: String, onRemove: () -> Unit)
@Composable internal expect fun DraftPhotoPreview(item: MomentsLocalMedia)
@Composable internal expect fun DraftPhotoEditor(item: MomentsLocalMedia, onApply: (PhotoCropRegion?) -> Unit, back: () -> Unit)

private fun List<String>.moved(from: Int, to: Int): List<String> =
    if (from == to) this else toMutableList().apply { add(to, removeAt(from)) }

// A drag belongs to the grid, never to a thumbnail that is changing rows. Only a
// change of destination invalidates the order. Pointer samples update one layer.
internal class DraftDrag(
    val start: Int, private val grab: Offset, private val columns: Int, private val last: Int,
    private val step: Float, private val direction: Float, private val slop: Float,
) {
    var destination by mutableIntStateOf(start)
        private set
    var position by mutableStateOf(origin(start))
        private set
    var travelled = false
        private set
    var finger = grab
        private set
    private fun origin(index: Int) = Offset(index % columns * step, index / columns * step)

    fun move(point: Offset) {
        if (!travelled && (point - grab).getDistanceSquared() <= slop * slop) return
        travelled = true
        finger = point
        val dx = (point.x - grab.x) * direction
        val dy = point.y - grab.y
        val base = origin(start)
        val x = (base.x + dx).coerceIn(0f, (columns - 1) * step)
        val y = (base.y + dy).coerceIn(0f, (last / columns) * step)
        position = Offset(x, y)
        // A small dead band keeps two neighbouring slots from trading places on a boundary.
        fun slot(v: Float, previous: Int) =
            if (kotlin.math.abs(v - previous * step) <= step * .55f) previous else (v / step).roundToInt()
        val column = slot(x, destination % columns)
        val row = slot(y, destination / columns)
        destination = (row * columns + column).coerceAtMost(last)
    }
}

internal class DraftViewport(private val list: LazyListState) {
    var viewport: LayoutCoordinates? = null
    var grid: LayoutCoordinates? = null

    // Limit scrolling to the hidden part of this grid, even with an IME or in landscape.
    internal suspend fun scroll(drag: DraftDrag, edge: Float, speed: Float) {
        var lastFrame = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val distance = speed * (now - lastFrame).coerceIn(0L, 32_000_000L) / 1_000_000_000f
            lastFrame = now
            if (!drag.travelled) continue
            val coordinates = grid?.takeIf { it.isAttached } ?: return
            val window = viewport?.takeIf { it.isAttached } ?: return
            val top = window.localPositionOf(coordinates, Offset.Zero).y
            val layout = list.layoutInfo
            val first = layout.beforeContentPadding - top
            val end = window.size.height - layout.afterContentPadding - top
            val margin = minOf(edge, (end - first) / 3f)
            if (margin <= 0f) continue
            val finger = drag.finger
            val step = when {
                finger.y < first + margin && first > 0f && list.canScrollBackward ->
                    -minOf(first, distance * ((first + margin - finger.y) / margin).coerceAtMost(1f))
                finger.y > end - margin && end < coordinates.size.height && list.canScrollForward ->
                    minOf(coordinates.size.height - end, distance * ((finger.y - end + margin) / margin).coerceAtMost(1f))
                else -> continue
            }
            val consumed = list.scrollBy(step)
            if (consumed != 0f && drag.finger == finger) drag.move(finger.copy(y = finger.y + consumed))
        }
    }
}

@Composable
private fun Modifier.draftPosition(
    base: Offset, target: Offset, drag: DraftDrag?, step: Float, rtl: Boolean,
): Modifier {
    val animated = remember(step) { Animatable(base, Offset.VectorConverter) }
    var released by remember(step) { mutableStateOf<DraftDrag?>(null) }
    LaunchedEffect(drag, target, animated) {
        if (drag != null) {
            released = drag
        } else {
            // Settle from the finger's last position, including on ACTION_CANCEL.
            released?.let {
                animated.snapTo(it.position)
                released = null
            }
            if (animated.value != target) animated.animateTo(target, tween(155))
        }
    }
    val scale by animateFloatAsState(if (drag == null) 1f else 1.045f, tween(120), label = "Draft lift")
    return this.zIndex(if (drag != null) 1f else 0f)
        .offset { IntOffset(base.x.roundToInt(), base.y.roundToInt()) }
        .graphicsLayer {
            val here = (drag ?: released)?.position ?: animated.value
            translationX = (here.x - base.x.roundToInt()) * if (rtl) -1f else 1f
            translationY = here.y - base.y.roundToInt()
            scaleX = scale
            scaleY = scale
        }
}

@Composable
internal fun MomentsDraftGrid(
    items: List<MomentsLocalMedia>, target: MomentsPickerTarget, enabled: Boolean, onAction: (MomentsAction) -> Unit,
    viewport: DraftViewport?,
) {
    if (items.isEmpty()) return
    val ids = remember(items) { items.map { it.id } }
    val covers = items.map { item -> key(item) { rememberDraftCover(item) } }
    var preview by remember(ids, enabled) { mutableStateOf<String?>(null) }
    val dispatch by rememberUpdatedState(onAction)
    val haptic = LocalHapticFeedback.current
    val earlier = stringResource(Res.string.moments_draft_earlier)
    val later = stringResource(Res.string.moments_draft_later)
    val colors = LocalRinloColors.current
    if (items.size > 1 && enabled) AppText(stringResource(Res.string.moments_draft_drag),
        style = RinloType.caption, color = colors.muted)
    BoxWithConstraints(Modifier.widthIn(max = 432.dp).fillMaxWidth()) {
        val columns = if (maxWidth < 250.dp) 2 else 3
        val rows = (items.size + columns - 1) / columns
        val gap = 8.dp
        val tile = (maxWidth - gap * (columns - 1)) / columns
        val step = with(LocalDensity.current) { (tile + gap).toPx() }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        var drag by remember(ids, enabled, step, columns, rtl) { mutableStateOf<DraftDrag?>(null) }
        val current = drag
        val destination = current?.destination
        val order = remember(ids, current, destination) {
            if (current == null || destination == null) ids else ids.moved(current.start, destination)
        }
        val density = LocalDensity.current
        LaunchedEffect(current, viewport, density) {
            if (current != null && viewport != null) {
                viewport.scroll(current, with(density) { 44.dp.toPx() }, with(density) { 540.dp.toPx() })
            }
        }
        fun position(index: Int) = Offset(index % columns * step, index / columns * step)
        Box(Modifier.fillMaxWidth().height((tile + gap) * rows - gap)
            .onGloballyPositioned { viewport?.grid = it }
            .pointerInput(ids, enabled, step, columns, rtl) {
                if (!enabled || ids.size < 2 || step <= 0f) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val x = if (rtl) size.width - down.position.x else down.position.x
                    val y = down.position.y
                    if (x < 0f || y < 0f || x % step >= tile.toPx() || y % step >= tile.toPx()) return@awaitEachGesture
                    val start = (y / step).toInt() * columns + (x / step).toInt()
                    if (start !in ids.indices) return@awaitEachGesture
                    val hold = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    if (hold.id != down.id) return@awaitEachGesture
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val gesture = DraftDrag(start, down.position, columns, ids.lastIndex, step, if (rtl) -1f else 1f,
                        viewConfiguration.touchSlop)
                    drag = gesture
                    try {
                        while (true) {
                            val touch = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                            if (touch.id != down.id || touch.isConsumed) break
                            touch.consume()
                            gesture.move(touch.position)
                            if (!touch.pressed) {
                                if (gesture.destination != start) {
                                    dispatch(MomentsAction.ReorderMedia(target, ids.moved(start, gesture.destination)))
                                }
                                break
                            }
                        }
                    } finally {
                        drag = null
                    }
                }
            }) {
            items.forEachIndexed { index, item -> key(item.id) {
                val slot = order.indexOf(item.id)
                val held = current?.takeIf { it.start == index }
                val label = stringResource(Res.string.moments_draft_item, stringResource(item.kind.label()), slot + 1)
                val actions = buildList {
                    if (enabled && index > 0) add(CustomAccessibilityAction(earlier) {
                        dispatch(MomentsAction.ReorderMedia(target, ids.moved(index, index - 1)))
                        true
                    })
                    if (enabled && index < ids.lastIndex) add(CustomAccessibilityAction(later) {
                        dispatch(MomentsAction.ReorderMedia(target, ids.moved(index, index + 1)))
                        true
                    })
                }
                Box(Modifier.size(tile)
                    .draftPosition(position(index), position(slot), held, step, rtl)
                    .clip(RoundedCornerShape(16.dp)).background(colors.panel)) {
                    Box(Modifier.fillMaxSize().clickable(role = Role.Image, enabled = enabled) { preview = item.id }
                        .semantics { contentDescription = label; customActions = actions }, contentAlignment = Alignment.Center) {
                        DraftThumbnail(covers[index], item.kind, fill = true)
                        if (item.motion) MotionBadge(Modifier.align(Alignment.BottomStart).padding(6.dp))
                    }
                    if (enabled) Box(Modifier.align(Alignment.TopEnd)) {
                        DraftRemoveButton(stringResource(Res.string.moments_draft_remove, slot + 1)) {
                            dispatch(MomentsAction.RemoveImage(target, item.id))
                        }
                    }
                }
            } }
        }
    }
    preview?.let { id ->
        val initial = ids.indexOf(id).takeIf { it >= 0 } ?: return@let
        RinloPageDialog(onDismissRequest = { preview = null }) { close ->
            DraftGallery(items, covers, initial, close) { item, crop ->
                if (enabled) dispatch(MomentsAction.EditMedia(target, item.id, crop))
            }
        }
    }
}

@Composable
private fun DraftThumbnail(cover: DraftCover?, kind: MomentsMediaKind, fill: Boolean) {
    if (cover == null) {
        DelayedPageContent { AppProgress(Modifier.size(26.dp)) }
        return
    }
    if (cover.image != null) Image(cover.image, null, Modifier.fillMaxSize(),
        contentScale = if (fill) ContentScale.Crop else ContentScale.Fit)
    if (cover.image == null || kind != MomentsMediaKind.IMAGE) {
        val colors = LocalRinloColors.current
        AppSurface(shape = RoundedCornerShape(12.dp), color = colors.panel.copy(alpha = 0.91f)) {
            AppText(stringResource(kind.label()), Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                style = RinloType.caption, color = colors.content)
        }
    }
}

@Composable
private fun DraftGallery(
    items: List<MomentsLocalMedia>, covers: List<DraftCover?>, initial: Int, close: () -> Unit,
    edit: (MomentsLocalMedia, PhotoCropRegion?) -> Unit,
) {
    // A fresh preview must never restore the previous dialog's last swiped page.
    val pager = remember(initial, items.size) { PagerState(initial, pageCount = { items.size }) }
    val current = items[pager.currentPage]
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        DraftPhotoEditor(current, { crop ->
            edit(current, crop)
            editing = false
        }, back = { editing = false })
        return
    }
    val canEdit = current.kind == MomentsMediaKind.IMAGE && !current.motion
    RinloFrame(
        title = stringResource(Res.string.chat_media_index, pager.currentPage + 1, items.size), onBack = close,
        actionLabel = if (canEdit) stringResource(Res.string.photo_preview_edit) else null,
        onAction = if (canEdit) ({ if (!pager.isScrollInProgress) editing = true }) else null,
    ) { top ->
        HorizontalPager(pager, Modifier.fillMaxSize().padding(top = top), key = { items[it].id }) { index ->
            val item = items[index]
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (pager.settledPage != index || pager.currentPage != index) {
                    DraftThumbnail(covers[index], item.kind, fill = false)
                } else if (item.kind == MomentsMediaKind.VIDEO) {
                    val video = LocalMomentsDraftVideo.current
                    if (video != null) video(item.uri, stringResource(item.kind.label()))
                    else AppText(stringResource(Res.string.file_preview_failed))
                } else key(item) { DraftPhotoPreview(item) }
            }
        }
    }
}
