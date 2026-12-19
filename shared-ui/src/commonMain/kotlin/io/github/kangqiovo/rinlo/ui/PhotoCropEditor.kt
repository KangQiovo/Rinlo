package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.media.PhotoCropShape
import io.github.kangqiovo.rinlo.media.PhotoCropWindow
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

/** Edits one upright bitmap. Only confirmation returns a selection to the caller. */
@Composable
fun PhotoCropEditor(
    image: ImageBitmap,
    shape: PhotoCropShape,
    onUsePhoto: (PhotoCropRegion) -> Unit,
    onBack: () -> Unit,
    busy: Boolean = false,
    modifier: Modifier = Modifier,
    initialWindow: PhotoCropWindow? = null,
    onSkipCrop: (() -> Unit)? = null,
    onWindowChanged: (PhotoCropWindow) -> Unit = {},
    onPreview: () -> Unit = {},
    startEditing: Boolean = false,
    initialRegion: PhotoCropRegion? = null,
    useLabel: String? = null,
    previewMotion: (suspend () -> ByteArray?)? = null,
) {
    var viewport by remember(image, shape) { mutableStateOf(IntSize.Zero) }
    var window by remember(image, shape) { mutableStateOf(initialWindow) }
    var editing by remember(image, shape) { mutableStateOf(startEditing || initialWindow != null) }
    var discard by remember(image, shape) { mutableStateOf(false) }
    SideEffect { if (editing) window?.let(onWindowChanged) }
    val density = LocalDensity.current
    val handleRadius = with(density) { 30.dp.toPx() }
    val minimumSide = with(density) { 40.dp.toPx() }
    val description = stringResource(if (editing) Res.string.photo_crop_instructions else Res.string.photo_preview_title)
    val colors = LocalRinloColors.current

    fun initialFit(size: IntSize, region: PhotoCropRegion? = initialRegion) =
        PhotoCropWindow.restore(image.width, image.height, size.width.toFloat(), size.height.toFloat(), shape, region)

    fun leaveEditor() {
        discard = false
        if (startEditing) onBack()
        else {
            editing = false
            if (viewport.width > 0 && viewport.height > 0) window = initialFit(viewport)
            onPreview()
        }
    }

    fun back() {
        if (busy || discard) return
        if (!editing) onBack()
        else if (window != null && viewport.width > 0 && viewport.height > 0 &&
            window?.selection()?.sameArea(initialFit(viewport).selection()) == false) discard = true
        else leaveEditor()
    }

    val filter = remember(window?.edits) {
        window?.edits?.colorMatrix()?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
    }
    PhotoEditorFrame(
        onBack = ::back,
        useLabel = useLabel,
        onUse = {
            window?.selection()?.let { region ->
                if (!busy && !discard) {
                    if (region.unchanged && onSkipCrop != null) onSkipCrop() else onUsePhoto(region)
                }
            }
        },
        enabled = window != null && !busy && !discard,
        editing = editing,
        busy = busy,
        onEdit = if (editing) null else ({ editing = true }),
        onReset = if (!editing) null else ({
            if (viewport.width > 0 && viewport.height > 0) window = initialFit(viewport, null)
        }),
        tools = if (!editing) null else ({ PhotoEditTools(window) { window = it } }),
    ) {
        val editorBack = if (editing) {
            rememberPageDialogBack(predictive = false, canDismiss = !busy) {
                if (discard) discard = false else back()
            }
        } else Modifier
        val canvas = modifier.fillMaxSize().then(editorBack).clipToBounds().background(colors.panel)
                .onSizeChanged { size ->
                    if (size.width > 0 && size.height > 0 && size != viewport) {
                        window = if (!editing) initialFit(size)
                        else window?.reflow(size.width.toFloat(), size.height.toFloat()) ?: initialFit(size)
                        viewport = size
                    }
                }
                .semantics { contentDescription = description }
        if (!editing) {
            // Looking closer must never modify the crop or the region returned by “Use”.
            ZoomableMedia(image, image.width.toFloat() / image.height, canvas, motion = previewMotion) {
                Canvas(Modifier.fillMaxSize()) {
                    window?.let { drawCropPhoto(image, it, shape, false, filter) }
                }
            }
            return@PhotoEditorFrame
        }
        Canvas(
            canvas.pointerInput(image, shape, busy, handleRadius, minimumSide) {
                    if (busy) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val handle = window?.hit(down.position.x, down.position.y, handleRadius) ?: return@awaitEachGesture
                        var movement = Offset.Zero
                        var dragged = false
                        var pinching = false
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.any { it.isConsumed }) break
                            val active = event.changes.filter { it.pressed }
                            if (active.size >= 2) {
                                pinching = true
                                if (active.count { it.previousPressed } >= 2) {
                                    val center = event.calculateCentroid(useCurrent = false)
                                    val pan = event.calculatePan()
                                    window = window?.transform(event.calculateZoom(), center.x, center.y, pan.x, pan.y)
                                    active.forEach { it.consume() }
                                }
                            } else if (!pinching) {
                                val finger = active.firstOrNull { it.id == down.id }
                                if (finger != null) {
                                    val change = finger.positionChange()
                                    movement = if (dragged) change else movement + change
                                    if (dragged || movement.getDistance() > viewConfiguration.touchSlop) {
                                        dragged = true
                                        window = window?.drag(handle, movement.x, movement.y, minimumSide)
                                        finger.consume()
                                    }
                                }
                            }
                        } while (active.isNotEmpty())
                    }
                },
        ) {
            window?.let { drawCropPhoto(image, it, shape, editing, filter) }
        }
        if (discard) PhotoDiscardDialog(discard = ::leaveEditor, resume = { discard = false })
    }
}

private fun DrawScope.drawCropPhoto(
    image: ImageBitmap,
    window: PhotoCropWindow,
    shape: PhotoCropShape,
    editing: Boolean,
    filter: ColorFilter?,
) {
    val photo = window.imageBounds
    val frame = window.frame
    val edits = window.edits
    val w = if (edits.swapsAxes) image.height else image.width
    val h = if (edits.swapsAxes) image.width else image.height
    withTransform({
        translate(photo.centerX, photo.centerY)
        scale(if (edits.mirrored) -photo.width / w else photo.width / w, photo.height / h, pivot = Offset.Zero)
        rotate(edits.turns * 90f, pivot = Offset.Zero)
        translate(-image.width * 0.5f, -image.height * 0.5f)
    }) { drawImage(image, colorFilter = filter) }
    if (!editing && shape == PhotoCropShape.Free) return
    val selection = Rect(frame.left, frame.top, frame.right, frame.bottom)
    val outside = Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(Rect(Offset.Zero, size))
        if (shape == PhotoCropShape.Avatar) addOval(selection) else addRect(selection)
    }
    drawPath(outside, Color.Black.copy(alpha = 0.58f))
    if (!editing) return
    drawRect(Color.White, selection.topLeft, selection.size, style = Stroke(1.dp.toPx()))
    for (part in 1..2) {
        val x = frame.left + frame.width * part / 3f
        val y = frame.top + frame.height * part / 3f
        val grid = Color.White.copy(alpha = 0.5f)
        drawLine(grid, Offset(x, frame.top), Offset(x, frame.bottom), 1.dp.toPx())
        drawLine(grid, Offset(frame.left, y), Offset(frame.right, y), 1.dp.toPx())
    }
    val grip = 4.dp.toPx()
    for (x in listOf(frame.left, frame.right)) {
        for (y in listOf(frame.top, frame.bottom)) {
            drawCircle(Color.White, grip, Offset(x, y))
        }
    }
}
