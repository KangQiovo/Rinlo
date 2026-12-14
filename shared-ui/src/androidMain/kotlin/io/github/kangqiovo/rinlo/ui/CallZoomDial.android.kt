package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.rtc_zoom
import io.github.kangqiovo.rinlo.ui.resources.rtc_zoom_dial
import io.github.kangqiovo.rinlo.ui.resources.rtc_zoom_digital
import io.github.kangqiovo.rinlo.ui.resources.rtc_zoom_native
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ArrowDown
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

/** Only the active capture session may advertise lens stops or accept changes. */
data class CallZoom(
    val minRatio: Float, val maxRatio: Float, val ratio: Float,
    val nativeStops: List<Float>, val cameraId: String,
    val activeNativeRatio: Float? = null, val focalLengthMm: Float? = null,
    val captureSession: Long = 0L, val requestedRatio: Float? = null, val digital: Boolean = false,
) {
    internal val adjustable get() = minRatio > 0f && maxRatio.isFinite() && ratio.isFinite() &&
        log2(minRatio) < log2(maxRatio)
    internal val identity get() = ZoomIdentity(cameraId, captureSession, digital)
}

internal data class ZoomIdentity(val cameraId: String, val session: Long, val digital: Boolean)

private fun Float.zoomNumber(): String {
    val hundredths = (this * 100f).roundToInt()
    val int = hundredths / 100
    val fraction = hundredths % 100
    return when {
        fraction == 0 -> int.toString()
        fraction % 10 == 0 -> "$int.${fraction / 10}"
        else -> "$int.${fraction / 10}${fraction % 10}"
    }
}

private fun Float.zoomLabel() = zoomNumber() + "×"

// The finger drives the wheel. A capture result may be several camera frames behind.
// Wait only for the final request, with a bounded fallback to the last measured value.
private class ZoomTracking(val source: State<CallZoom?>, val lens: CallZoom) {
    class Request(val ratio: Float, val before: CallZoom?)
    var pending by mutableStateOf<Request?>(null)
    var preview by mutableFloatStateOf(Float.NaN)
    val current: Float get() = if (preview.isFinite()) preview
        else (source.value?.ratio ?: lens.ratio).coerceIn(lens.minRatio, lens.maxRatio)

    fun reset() {
        preview = Float.NaN
        pending = null
    }

    fun apply(ratio: Float, final: Boolean, change: (CallZoom, Float) -> Unit) {
        val live = source.value?.takeIf { it.identity == lens.identity && it.adjustable } ?: return
        // A camera can change its range without replacing the session. A retiring
        // wheel must never send its last gesture to the replacement range.
        if (live.minRatio != lens.minRatio || live.maxRatio != lens.maxRatio || ratio !in live.minRatio..live.maxRatio) return
        val changed = preview != ratio
        preview = ratio
        // Crossing back to the starting tick can leave an older frame at exactly
        // this ratio. It can't acknowledge a request we haven't sent yet.
        pending = if (final) Request(ratio, live.takeIf { changed }) else null
        if (changed) change(live, ratio)
    }
}

@Composable
private fun AwaitZoomResult(tracking: ZoomTracking) {
    val request = tracking.pending ?: return
    LaunchedEffect(request) {
        // Leave room for the camera's 1.2 s fallback plus the next encoded frame.
        withTimeoutOrNull(1_600L) {
            snapshotFlow { tracking.source.value }.first { frame ->
                frame == null || frame.identity != tracking.lens.identity ||
                    (frame !== request.before && abs(frame.ratio - request.ratio) <= .05f &&
                        abs((frame.requestedRatio ?: frame.ratio) - request.ratio) <= request.ratio * 0.00001f)
            }
        }
        if (tracking.pending === request) tracking.reset()
    }
}

@Composable
internal fun CallZoomDial(
    source: State<CallZoom?>, identity: ZoomIdentity, backdrop: LayerBackdrop?,
    expanded: Boolean, compact: Boolean, modifier: Modifier,
    toggle: () -> Unit, change: (CallZoom, Float) -> Unit,
) {
    // Skip rebuilding the glass and controls on each capture frame.
    val optics by remember(source, identity) {
        derivedStateOf(structuralEqualityPolicy()) {
            source.value?.takeIf { it.identity == identity && it.adjustable }?.copy(ratio = 1f, requestedRatio = null)
        }
    }
    val lens = optics ?: return
    val tracking = remember(source, identity, lens.minRatio, lens.maxRatio) { ZoomTracking(source, lens) }
    AwaitZoomResult(tracking)
    val scale = remember(lens.nativeStops, tracking) { ZoomScale(lens) }
    val colors = LocalRinloColors.current
    val motion = pageMotionAllowed()
    val inset by animateDpAsState(if (expanded) 0.dp else 6.dp, if (motion) tween(190) else snap(),
        label = "Zoom pill inset")
    val latestToggle by rememberUpdatedState(toggle)
    Box(modifier.dialSwipe(expanded) { latestToggle() }, contentAlignment = Alignment.BottomCenter) {
        // Share the dock's live sampling, rounded edge and tint. Keep the full 48dp hit target
        // even when the collapsed capsule is visually smaller.
        Box(Modifier.matchParentSize().pointerInput(Unit) {
            awaitEachGesture { awaitFirstDown().consume() }
        }.padding(vertical = inset)) {
            CallGlassDeck(Modifier.fillMaxSize(), backdrop, colors) { Box(Modifier.fillMaxSize()) }
        }
        AnimatedContent(
            targetState = expanded,
            contentAlignment = Alignment.BottomCenter,
            transitionSpec = {
                val duration = if (motion) 190 else 0
                val enter = fadeIn(tween(duration * 3 / 4, duration / 4)) +
                    slideInVertically(tween(duration)) { if (targetState) it / 3 else -it / 4 }
                val exit = fadeOut(tween(duration * 3 / 4)) +
                    slideOutVertically(tween(duration)) { if (targetState) -it / 4 else it / 3 }
                enter.togetherWith(exit).using(SizeTransform(clip = true) { _, _ -> tween(duration) })
            },
            label = "Call zoom controls",
        ) { open ->
            if (!motion && open != expanded) return@AnimatedContent
            val bounds = if (open) Modifier.widthIn(max = if (compact) 540.dp else 316.dp).fillMaxWidth()
                else Modifier
            val input = if (open == expanded) Modifier else Modifier.clearAndSetSemantics { }.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
            val set: (Float, Boolean) -> Unit = { ratio, final ->
                if (open == expanded) tracking.apply(ratio, final, change)
            }
            Column(bounds.height(if (open && !compact) 100.dp else 48.dp)
                .padding(horizontal = if (open && !compact) 12.dp else 4.dp).then(input),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (open && !compact) ZoomWheel(scale, tracking, set, Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ZoomReadout(lens, tracking, open) { if (open == expanded) toggle() }
                    if (open && compact) ZoomWheel(scale, tracking, set, Modifier.weight(1.4f))
                    if (open) key(scale) {
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.SpaceEvenly) {
                            scale.shortcuts.forEach { ratio ->
                                val chosen by remember(tracking, ratio) {
                                    derivedStateOf { abs(tracking.current - ratio) < .0001f }
                                }
                                val active = ratio in scale.stops &&
                                    lens.activeNativeRatio?.let { abs(it - ratio) < .0001f } == true
                                val select = { set(ratio, true) }
                                IconButton(
                                    onClick = select, minWidth = 48.dp, minHeight = 48.dp,
                                    modifier = Modifier.height(48.dp).clip(CircleShape)
                                        .labelIconAction(ratio.zoomLabel(), true, chosen, select),
                                ) {
                                    Box(Modifier.height(34.dp).widthIn(min = 40.dp)
                                        .then(when {
                                            chosen -> Modifier.background(colors.primary, CircleShape)
                                            active -> Modifier.border(1.dp, zoomAccent(), CircleShape)
                                            else -> Modifier
                                        })
                                        .padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                                        AppText(ratio.zoomLabel(), style = zoomType(), maxLines = 1,
                                            color = if (chosen) colors.onPrimary else colors.content)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun zoomAccent() = LocalRinloColors.current.run {
    if (panel.luminance() < .2f && primary.luminance() < .35f) lerp(primary, content, .42f) else primary
}

@Composable
private fun zoomType() = RinloType.section.copy(
    fontSize = (14f / LocalDensity.current.fontScale.coerceAtLeast(1f)).sp,
    fontFeatureSettings = "tnum",
)

@Composable
private fun ZoomReadout(lens: CallZoom, tracking: ZoomTracking, expanded: Boolean, toggle: () -> Unit) {
    val colors = LocalRinloColors.current
    val label = stringResource(Res.string.rtc_zoom)
    val currentLabel = tracking.current.zoomLabel()
    val active = lens.activeNativeRatio?.takeIf { it > 0 && it.isFinite() }?.zoomLabel()
    val focal = lens.focalLengthMm?.takeIf { it > 0 && it.isFinite() }?.let { it.zoomNumber() + " mm" }
    val native = if (lens.digital) stringResource(Res.string.rtc_zoom_digital)
        else (active ?: focal)?.let { stringResource(Res.string.rtc_zoom_native, it) }
    val description = listOfNotNull(currentLabel, native, focal?.takeIf { active != null },
        "${lens.minRatio.zoomLabel()} – ${lens.maxRatio.zoomLabel()}").joinToString(" | ")
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val style = zoomType()
    val caption = style.copy(fontSize = (11f / scale).sp, lineHeight = (14f / scale).sp)
    IconButton(
        onClick = toggle, minWidth = 68.dp, minHeight = 48.dp,
        modifier = Modifier.height(48.dp).then(if (expanded) Modifier.width(92.dp) else Modifier)
            .clip(CircleShape).clearAndSetSemantics {
                contentDescription = label
                stateDescription = description
                role = Role.Button
                onClick { toggle(); true }
            },
    ) {
        Column(Modifier.padding(horizontal = if (expanded) 4.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                AppText(currentLabel, style = style.copy(lineHeight = (18f / scale).sp), color = colors.content, maxLines = 1)
                if (!expanded && native != null) {
                    AppText(native, style = caption, color = zoomAccent(), maxLines = 1)
                    if (active != null && focal != null)
                        AppText(focal, style = caption, color = colors.muted, maxLines = 1)
                }
                Icon(rememberSymbolPainter(MiuixIcons.Symbol.ArrowDown), null,
                    Modifier.size(13.dp).rotate(if (expanded) 0f else 180f), tint = colors.content)
            }
            if (expanded && native != null)
                AppText(native, style = caption, color = zoomAccent(), maxLines = 1)
        }
    }
}

// Claim a vertical gesture before any button can turn its release into a tap.
// Once horizontal movement wins, the wheel owns the whole gesture, even outside its bounds.
private fun Modifier.dialSwipe(expanded: Boolean, toggle: () -> Unit) = pointerInput(expanded) {
    val threshold = maxOf(viewConfiguration.touchSlop, 24.dp.toPx())
    val horizontalSlop = minOf(viewConfiguration.touchSlop, 2.dp.toPx())
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var vertical = false
        while (true) {
            val point = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
            if (point.id != down.id || point.isConsumed) break
            val delta = point.position - down.position
            if (!vertical) {
                if (abs(delta.x) >= horizontalSlop && abs(delta.x) > abs(delta.y)) break
                vertical = abs(delta.y) >= viewConfiguration.touchSlop
            }
            if (vertical) point.consume()
            if (!point.pressed) {
                if (vertical && (if (expanded) delta.y else -delta.y) >= threshold) toggle()
                break
            }
        }
    }
}

@Composable
private fun ZoomWheel(
    scale: ZoomScale, tracking: ZoomTracking, change: (Float, Boolean) -> Unit, modifier: Modifier,
) {
    val label = stringResource(Res.string.rtc_zoom_dial)
    val colors = LocalRinloColors.current
    val send by rememberUpdatedState(change)
    val accent = zoomAccent()
    Canvas(modifier.height(48.dp).semantics {
        val current = tracking.current
        contentDescription = label
        stateDescription = current.zoomLabel()
        progressBarRangeInfo = ProgressBarRangeInfo(current, scale.min..scale.max)
        setProgress {
            if (!it.isFinite()) false else {
                change(it.coerceIn(scale.min, scale.max), true)
                true
            }
        }
    }.pointerInput(tracking, scale) {
        val slop = minOf(viewConfiguration.touchSlop, 2.dp.toPx())
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val arc = ZoomArc(size.width.toFloat(), 12.dp.toPx(), 20.dp.toPx())
            if (arc.half <= 0f) return@awaitEachGesture
            val center = size.width / 2f
            var value = log2(tracking.current)
            var previous = arc.fraction(down.position.x - center)
            var dragging = false
            try {
                while (true) {
                    val point = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (point.id != down.id || point.isConsumed) break
                    point.consume()
                    val delta = point.position - down.position
                    if (!dragging && abs(delta.x) >= slop && abs(delta.x) > abs(delta.y)) dragging = true
                    if (dragging) {
                        // Reversing at a hard stop immediately moves the scale back.
                        val at = arc.fraction(point.position.x - center)
                        value = (value + (previous - at) * scale.span / 2f).coerceIn(scale.low, scale.high)
                        previous = at
                    }
                    if (!point.pressed) {
                        val target = if (dragging) 0f else down.position.x - center
                        send(scale.nearest(value, target, arc), true)
                        dragging = false
                        break
                    }
                    if (dragging) send(scale.ratioAt(value), false)
                }
            } finally {
                // An interrupted gesture doesn't generate an extra tap or snap on a new lens.
                if (dragging) tracking.reset()
            }
        }
    }) {
        val arc = ZoomArc(size.width, 12.dp.toPx(), 20.dp.toPx())
        if (arc.half <= 0f) return@Canvas
        val origin = Offset(center.x, 10.dp.toPx() + arc.radius)
        val position = log2(tracking.current)
        scale.visible(position, arc) { tick, angle ->
            val direction = Offset(sin(angle), -cos(angle))
            val start = origin + direction * arc.radius
            val length = (if (tick.native) 13.dp else if (tick.major) 10.dp else 5.dp).toPx()
            drawLine(if (tick.native) accent else colors.content.copy(alpha = if (tick.major) .74f else .42f),
                start, start - direction * length, (if (tick.native) 3.dp else 1.5.dp).toPx(), StrokeCap.Round)
        }
        drawLine(accent, Offset(center.x, 5.dp.toPx()), Offset(center.x, 29.dp.toPx()),
            3.dp.toPx(), StrokeCap.Round)
    }
}

private data class ZoomTick(val ratio: Float, val position: Float, val native: Boolean, val major: Boolean)

/** Geometry shared by the renderer, taps and the final drag sample. */
private class ZoomScale(lens: CallZoom) {
    val min = lens.minRatio
    val max = lens.maxRatio
    val low = log2(min)
    val high = log2(max)
    // This is the visible angular window only. Larger camera ranges pan past it.
    val span = minOf(3f, high - low)
    val stops = if (lens.digital) emptyList() else lens.nativeStops.filter { it in min..max }
        .sorted().distinctBy { it.zoomLabel() }
    // Always expose both bounds, including non-native limits. Resolve identical
    // rounded labels to the real endpoint, while only highlighting measured stops.
    val shortcuts = (listOf(min, max) + stops).distinctBy { it.zoomLabel() }.sorted()

    fun ratioAt(position: Float) = when {
        position <= low -> min
        position >= high -> max
        else -> 2f.pow(position).coerceIn(min, max)
    }
    private val ticks = buildList {
        val step = span / 36f
        val special = (stops + listOf(min, max)).distinct().map { ZoomTick(it, log2(it), it in stops, true) }
        addAll(special)
        for (index in ceil(low / step).toInt()..floor(high / step).toInt()) {
            val value = index * step
            // Only suppress visually overlapping marks. Nearby minor ticks remain selectable.
            if (special.none { abs(it.position - value) < step * .25f }) {
                add(ZoomTick(2f.pow(value).coerceIn(min, max), value, false, index % 4 == 0))
            }
        }
    }

    inline fun visible(position: Float, arc: ZoomArc, draw: (ZoomTick, Float) -> Unit) {
        for (tick in ticks) {
            val offset = 2f * (tick.position - position) / span
            if (abs(offset) <= 1.00001f) draw(tick, offset * arc.sweep)
        }
    }

    fun nearest(position: Float, x: Float, arc: ZoomArc): Float {
        var ratio = min
        var distance = Float.POSITIVE_INFINITY
        visible(position, arc) { tick, angle ->
            val delta = abs(x - sin(angle) * arc.radius)
            if (delta < distance) {
                distance = delta
                ratio = tick.ratio
            }
        }
        return ratio
    }
}

private class ZoomArc(width: Float, inset: Float, height: Float) {
    val half = (width * .5f - inset).coerceAtLeast(0f)
    private val rise = minOf(height, half).coerceAtLeast(.01f)
    val radius = (half * half + rise * rise) / (2 * rise)
    val sweep = asin((half / radius).coerceIn(0f, 1f))
    fun fraction(x: Float): Float {
        val bounded = x.coerceIn(-half, half)
        return asin((bounded / radius).coerceIn(-1f, 1f)) / sweep + (x - bounded) / half
    }
}
