package io.github.kangqiovo.rinlo.media

import kotlin.math.abs
import kotlin.math.hypot

/** Coordinates are normalized to the upright image after the requested rotation and reflection. */
data class PhotoCropRegion(
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val edits: PhotoEdits = PhotoEdits(),
) {
    init {
        require(left in 0f..1f && top in 0f..1f && right in 0f..1f && bottom in 0f..1f)
        require(left < right && top < bottom)
    }

    val unchanged get() = edits == PhotoEdits() && left < 0.00001f && top < 0.00001f &&
        right > 0.99999f && bottom > 0.99999f

    fun sameArea(other: PhotoCropRegion): Boolean = edits == other.edits &&
        abs(left - other.left) < 0.00001f && abs(top - other.top) < 0.00001f &&
        abs(right - other.right) < 0.00001f && abs(bottom - other.bottom) < 0.00001f
}

/** Rotation is applied before mirroring. The order also defines the export transform. */
data class PhotoEdits(
    val turns: Int = 0,
    val mirrored: Boolean = false,
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val warmth: Int = 0,
) {
    init {
        require(turns in 0..3 && brightness in -100..100 && contrast in -100..100 &&
            saturation in -100..100 && warmth in -100..100)
    }

    val swapsAxes get() = turns % 2 == 1
    fun clockwise() = copy(turns = (turns + if (mirrored) 3 else 1) % 4)

    // One affine RGB transform for both the live Compose canvas and the final Android bitmap.
    fun colorMatrix(): FloatArray? {
        if (brightness == 0 && contrast == 0 && saturation == 0 && warmth == 0) return null
        val gain = 1f + contrast * 0.0075f
        val offset = brightness * 0.8f + 127.5f * (1f - gain)
        val chroma = 1f + saturation / 100f
        val r = (1f - chroma) * 0.2126f * gain
        val g = (1f - chroma) * 0.7152f * gain
        val b = (1f - chroma) * 0.0722f * gain
        val c = chroma * gain
        return floatArrayOf(
            r + c, g, b, 0f, offset + warmth * 0.32f,
            r, g + c, b, 0f, offset,
            r, g, b + c, 0f, offset - warmth * 0.32f,
            0f, 0f, 0f, 1f, 0f,
        )
    }
}

enum class PhotoCropShape(internal val aspect: Float?) {
    Free(null), Avatar(1f), Banner(16f / 7f),
}

data class PhotoCropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    internal fun move(x: Float, y: Float) = PhotoCropRect(left + x, top + y, right + x, bottom + y)
}

enum class PhotoCropHandle { Image, Frame, TopLeft, TopRight, BottomLeft, BottomRight }

/** The frame and image use the same viewport coordinates for rendering and export. */
class PhotoCropWindow private constructor(
    private val imageWidth: Int,
    private val imageHeight: Int,
    private val viewportWidth: Float,
    private val viewportHeight: Float,
    private val shape: PhotoCropShape,
    val imageBounds: PhotoCropRect,
    val frame: PhotoCropRect,
    val edits: PhotoEdits = PhotoEdits(),
) {
    fun selection() = PhotoCropRegion(
        ((frame.left - imageBounds.left) / imageBounds.width).coerceIn(0f, 1f),
        ((frame.top - imageBounds.top) / imageBounds.height).coerceIn(0f, 1f),
        ((frame.right - imageBounds.left) / imageBounds.width).coerceIn(0f, 1f),
        ((frame.bottom - imageBounds.top) / imageBounds.height).coerceIn(0f, 1f),
        edits,
    )

    fun withTone(next: PhotoEdits): PhotoCropWindow {
        require(next.turns == edits.turns && next.mirrored == edits.mirrored)
        return update(edits = next)
    }

    fun mirror(): PhotoCropWindow {
        fun PhotoCropRect.flipped() = PhotoCropRect(viewportWidth - right, top, viewportWidth - left, bottom)
        return update(imageBounds.flipped(), frame.flipped(), edits.copy(mirrored = !edits.mirrored))
    }

    fun rotateClockwise(): PhotoCropWindow {
        val upright = fit(imageHeight, imageWidth, viewportWidth, viewportHeight, shape)
        val next = edits.clockwise()
        // A cover has a fixed landscape ratio in every orientation.
        if (shape == PhotoCropShape.Banner) return upright.update(edits = next)
        val region = selection()
        val image = upright.imageBounds
        return upright.update(frame = PhotoCropRect(
            image.left + (1f - region.bottom) * image.width,
            image.top + region.left * image.height,
            image.left + (1f - region.top) * image.width,
            image.top + region.right * image.height,
        ), edits = next)
    }

    fun hit(x: Float, y: Float, radius: Float): PhotoCropHandle {
        val corner = listOf(
            Triple(PhotoCropHandle.TopLeft, frame.left, frame.top),
            Triple(PhotoCropHandle.TopRight, frame.right, frame.top),
            Triple(PhotoCropHandle.BottomLeft, frame.left, frame.bottom),
            Triple(PhotoCropHandle.BottomRight, frame.right, frame.bottom),
        ).minBy { (_, left, top) -> hypot(x - left, y - top) }
        return when {
            hypot(x - corner.second, y - corner.third) <= radius -> corner.first
            x in frame.left..frame.right && y in frame.top..frame.bottom -> PhotoCropHandle.Frame
            else -> PhotoCropHandle.Image
        }
    }

    fun reflow(width: Float, height: Float): PhotoCropWindow {
        require(width > 0f && height > 0f && width.isFinite() && height.isFinite())
        val scale = minOf(width / viewportWidth, height / viewportHeight)
        val x = (width - viewportWidth * scale) / 2f
        val y = (height - viewportHeight * scale) / 2f
        fun PhotoCropRect.fit() =
            PhotoCropRect(x + left * scale, y + top * scale, x + right * scale, y + bottom * scale)
        return PhotoCropWindow(imageWidth, imageHeight, width, height, shape, imageBounds.fit(), frame.fit(), edits)
    }

    fun drag(handle: PhotoCropHandle, x: Float, y: Float, minimumSide: Float = 28f): PhotoCropWindow {
        if (!x.isFinite() || !y.isFinite() || minimumSide <= 0f) return this
        val bounds = PhotoCropRect(
            maxOf(0f, imageBounds.left), maxOf(0f, imageBounds.top),
            minOf(viewportWidth, imageBounds.right), minOf(viewportHeight, imageBounds.bottom),
        )
        return when (handle) {
            PhotoCropHandle.Image -> transform(1f, frame.centerX, frame.centerY, x, y)
            PhotoCropHandle.Frame -> update(frame = frame.move(
                clamp(x, bounds.left - frame.left, bounds.right - frame.right),
                clamp(y, bounds.top - frame.top, bounds.bottom - frame.bottom),
            ))
            else -> update(frame = resizeCorner(handle, x, y, minimumSide, bounds))
        }
    }

    private fun resizeCorner(
        handle: PhotoCropHandle, x: Float, y: Float, minimumSide: Float, bounds: PhotoCropRect,
    ): PhotoCropRect {
        val fromLeft = handle == PhotoCropHandle.TopLeft || handle == PhotoCropHandle.BottomLeft
        val fromTop = handle == PhotoCropHandle.TopLeft || handle == PhotoCropHandle.TopRight
        val anchorX = if (fromLeft) frame.right else frame.left
        val anchorY = if (fromTop) frame.bottom else frame.top
        val limitX = if (fromLeft) anchorX - bounds.left else bounds.right - anchorX
        val limitY = if (fromTop) anchorY - bounds.top else bounds.bottom - anchorY
        val wantX = frame.width + if (fromLeft) -x else x
        val wantY = frame.height + if (fromTop) -y else y
        val ratio = shape.aspect
        val (width, height) = if (ratio == null) {
            clamp(wantX, minOf(minimumSide, limitX), limitX) to
                clamp(wantY, minOf(minimumSide, limitY), limitY)
        } else {
            val limitHeight = minOf(limitY, limitX / ratio)
            val wantedHeight = (wantX * ratio + wantY) / (ratio * ratio + 1f)
            val fixedHeight = clamp(wantedHeight, minOf(minimumSide, limitHeight), limitHeight)
            ratio * fixedHeight to fixedHeight
        }
        val left = if (fromLeft) anchorX - width else anchorX
        val top = if (fromTop) anchorY - height else anchorY
        return PhotoCropRect(left, top, left + width, top + height)
    }

    fun transform(factor: Float, focalX: Float, focalY: Float, panX: Float = 0f, panY: Float = 0f): PhotoCropWindow {
        if (factor <= 0f || !factor.isFinite() || !focalX.isFinite() || !focalY.isFinite() ||
            !panX.isFinite() || !panY.isFinite()
        ) return this
        val currentScale = imageBounds.width / imageWidth
        val minimumScale = maxOf(frame.width / imageWidth, frame.height / imageHeight)
        val maximumScale = maxOf(minimumScale, minOf(viewportWidth / imageWidth, viewportHeight / imageHeight) * 8f)
        val scale = clamp(currentScale * factor, minimumScale, maximumScale)
        val relativeScale = scale / currentScale
        val width = imageWidth * scale
        val height = imageHeight * scale
        val left = clamp(focalX + panX - (focalX - imageBounds.left) * relativeScale, frame.right - width, frame.left)
        val top = clamp(focalY + panY - (focalY - imageBounds.top) * relativeScale, frame.bottom - height, frame.top)
        return update(image = PhotoCropRect(left, top, left + width, top + height))
    }

    private fun update(
        image: PhotoCropRect = imageBounds, frame: PhotoCropRect = this.frame, edits: PhotoEdits = this.edits,
    ) = PhotoCropWindow(imageWidth, imageHeight, viewportWidth, viewportHeight, shape, image, frame, edits)

    companion object {
        fun restore(imageWidth: Int, imageHeight: Int, width: Float, height: Float,
                    shape: PhotoCropShape, region: PhotoCropRegion?): PhotoCropWindow {
            if (region == null) return fit(imageWidth, imageHeight, width, height, shape)
            val rotated = region.edits.swapsAxes
            val start = fit(if (rotated) imageHeight else imageWidth, if (rotated) imageWidth else imageHeight,
                width, height, shape)
            val image = start.imageBounds
            val frame = PhotoCropRect(
                image.left + region.left * image.width, image.top + region.top * image.height,
                image.left + region.right * image.width, image.top + region.bottom * image.height,
            )
            return start.update(frame = frame, edits = region.edits)
        }

        fun fit(imageWidth: Int, imageHeight: Int, width: Float, height: Float, shape: PhotoCropShape): PhotoCropWindow {
            require(imageWidth > 0 && imageHeight > 0 && width > 0f && height > 0f && width.isFinite() && height.isFinite())
            val scale = minOf(width / imageWidth, height / imageHeight)
            val image = centered(width / 2f, height / 2f, imageWidth * scale, imageHeight * scale)
            val frame = shape.aspect?.let { ratio ->
                val frameWidth = minOf(image.width, image.height * ratio)
                centered(image.centerX, image.centerY, frameWidth, frameWidth / ratio)
            } ?: image
            return PhotoCropWindow(imageWidth, imageHeight, width, height, shape, image, frame)
        }

        private fun centered(x: Float, y: Float, width: Float, height: Float) =
            PhotoCropRect(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f)
    }
}

private fun clamp(value: Float, lower: Float, upper: Float) = value.coerceIn(lower, maxOf(lower, upper))
