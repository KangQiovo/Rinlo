package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.kangqiovo.rinlo.chat.DirectRoom
import kotlin.math.abs
import kotlinx.coroutines.isActive

/** Only the temporary permutation lives here. Membership/order changes invalidate an in-flight drag. */
internal class PinnedConversationDrag(
    private val list: LazyListState,
    private val pins: List<String>,
    private val save: (List<String>) -> Unit,
) {
    private val positions = pins.withIndex().associate { it.value to it.index }
    var order by mutableStateOf(pins)
        private set
    var active by mutableStateOf<String?>(null)
        private set
    private var fingerY by mutableFloatStateOf(0f)
    private var grabOffset = 0f
    private var moved = false

    fun display(rooms: List<DirectRoom>): List<DirectRoom> {
        if (order == pins) return rooms
        // A pinned prefix only. Avoid copying the entire history at each slot crossing.
        val permutation = order.map { positions.getValue(it) }
        return object : AbstractList<DirectRoom>() {
            override val size get() = rooms.size
            override fun get(index: Int) = rooms[permutation.getOrElse(index) { index }]
        }
    }

    fun hit(y: Float): String? = with(list.layoutInfo) {
        val offset = y + viewportStartOffset
        visibleItemsInfo.firstOrNull { offset >= it.offset && offset < it.offset + it.size }?.key
            ?.let { it as? String }?.takeIf { it in positions }
    }

    fun start(id: String, y: Float): Boolean {
        val layout = list.layoutInfo
        if (list.isScrollInProgress || hit(y) != id) return false
        val row = layout.visibleItemsInfo.firstOrNull { it.key == id } ?: return false
        fingerY = y
        grabOffset = y + layout.viewportStartOffset - row.offset
        active = id
        return true
    }

    private fun LazyListLayoutInfo.top(height: Int): Float {
        val first = visibleItemsInfo.firstOrNull { it.key == order.first() }
        val last = visibleItemsInfo.firstOrNull { it.key == order.last() }
        val low = first?.offset ?: viewportStartOffset
        val high = if (last == null) viewportEndOffset else last.offset + last.size
        return (fingerY + viewportStartOffset - grabOffset).coerceIn(low.toFloat(), maxOf(low, high - height).toFloat())
    }

    fun translation(id: String): Float = with(list.layoutInfo) {
        val row = visibleItemsInfo.firstOrNull { it.key == id } ?: return 0f
        top(row.size) - row.offset
    }

    fun move(y: Float, slop: Float) {
        if (!moved && abs(y - fingerY) < slop) return
        moved = true
        fingerY = y
        swap()
    }

    private fun swap() {
        val id = active ?: return
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo
        val row = visible.firstOrNull { it.key == id } ?: return
        val top = layout.top(row.size)
        val down = top > row.offset
        val target = (if (down) visible.lastOrNull {
            it.index > row.index && it.key in positions.keys && it.offset + it.size / 2f < top + row.size
        } else visible.firstOrNull {
            it.index < row.index && it.key in positions.keys && it.offset + it.size / 2f > top
        }) ?: return
        val from = order.indexOf(id)
        val to = order.indexOf(target.key as? String ?: return)
        // Ignore obsolete positions while the lazy list measures the previous permutation.
        if (from < 0 || to < 0 || (to > from) != down) return
        if (minOf(target.index, row.index) <= list.firstVisibleItemIndex) {
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        order = order.toMutableList().apply { add(to, removeAt(from)) }
    }

    suspend fun frame(edge: Float, distance: Float) {
        if (!moved || active == null) return
        swap()
        val layout = list.layoutInfo
        val bottom = layout.viewportEndOffset - layout.afterContentPadding
        val y = fingerY + layout.viewportStartOffset
        val margin = minOf(edge, bottom / 3f)
        if (margin <= 0f) return
        val speed = when {
            y < margin -> (y - margin) / margin
            y > bottom - margin -> (y - bottom + margin) / margin
            else -> return
        }.coerceIn(-1f, 1f)
        val boundary = if (speed < 0) order.first() else order.last()
        val end = layout.visibleItemsInfo.firstOrNull { it.key == boundary }
        val step = speed * distance
        val scroll = when {
            end == null -> step
            speed < 0 -> maxOf(step, minOf(0, end.offset).toFloat())
            else -> minOf(step, maxOf(0, end.offset + end.size - bottom).toFloat())
        }
        if (scroll != 0f) list.scrollBy(scroll)
    }

    fun finish(commit: Boolean) {
        val result = order
        active = null
        moved = false
        order = pins
        if (commit && result != pins) save(result)
    }
}

@Composable
internal fun rememberPinnedDrag(
    list: LazyListState, rooms: List<DirectRoom>, onCommit: ((List<String>) -> Unit)?,
): PinnedConversationDrag? {
    if (onCommit == null) return null
    val pins = remember(rooms) { rooms.takeWhile { it.pinned }.map { it.id } }
    if (pins.size < 2) return null
    val save by rememberUpdatedState(onCommit)
    val drag = remember(list, pins) { PinnedConversationDrag(list, pins) { save(it) } }
    val density = LocalDensity.current
    LaunchedEffect(drag, drag.active, density) {
        if (drag.active == null) return@LaunchedEffect
        val edge = with(density) { 56.dp.toPx() }
        val speed = with(density) { 720.dp.toPx() }
        var previous = withFrameNanos { it }
        while (isActive && drag.active != null) {
            val now = withFrameNanos { it }
            drag.frame(edge, speed * (now - previous).coerceIn(0L, 32_000_000L) / 1_000_000_000f)
            previous = now
        }
    }
    return drag
}

// Own the gesture on the list so that moving/recycling individual rows cannot interrupt the hold.
@Composable
internal fun Modifier.pinnedReorder(drag: PinnedConversationDrag?): Modifier {
    if (drag == null) return this
    val haptic = LocalHapticFeedback.current
    return pointerInput(drag) {
        val inset = 16.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.position.x !in inset..(size.width - inset)) return@awaitEachGesture
            val id = drag.hit(down.position.y) ?: return@awaitEachGesture
            val hold = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            if (hold.id != down.id || !drag.start(id, hold.position.y)) return@awaitEachGesture
            var commit = false
            try {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val touch = event.changes.singleOrNull() ?: break
                    if (touch.id != down.id || touch.isConsumed) break
                    touch.consume()
                    if (!touch.pressed) {
                        commit = true
                        break
                    }
                    drag.move(touch.position.y, viewConfiguration.touchSlop / 2)
                }
            } finally {
                drag.finish(commit)
            }
        }
    }
}

@Composable
internal fun LazyItemScope.DraggablePinnedRow(
    room: DirectRoom, drag: PinnedConversationDrag?, content: @Composable () -> Unit,
) {
    if (drag == null || !room.pinned) return content()
    val modifier = if (drag.active == room.id) {
        Modifier.zIndex(1f).graphicsLayer {
            translationY = drag.translation(room.id)
            shape = RoundedCornerShape(20.dp)
            shadowElevation = 6.dp.toPx()
        }
    } else {
        Modifier.animateItem(fadeInSpec = null, placementSpec = tween(165), fadeOutSpec = null)
    }
    Box(modifier) { content() }
}
