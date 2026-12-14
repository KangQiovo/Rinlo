package org.webrtc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics as Info
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.SystemClock
import android.view.Surface
import io.github.kangqiovo.rinlo.ui.CallZoom
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

/** A camera that can only zoom out still has a useful range. */
internal fun cameraZoomRange(low: Float?, high: Float?): ClosedFloatingPointRange<Float>? {
    if (low == null || high == null || !high.isFinite() || !(low > 0f && low <= 1f && high >= 1f)) return null
    return low..high
}

private fun Info.ratioRange() = get(Info.CONTROL_ZOOM_RATIO_RANGE)?.let { cameraZoomRange(it.lower, it.upper) }

/** A software crop cannot widen a frame. Keep a fixed 1x camera fixed if the driver says so. */
private fun Info.cropLimit(): Float? = ratioRange()?.endInclusive
    ?: get(Info.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)?.takeIf { it.isFinite() && it >= 1f }

internal fun digitalZoomLimit(driverLimit: Float?, width: Int, height: Int): Float {
    val shortEdge = minOf(width, height).toFloat()
    // Only legacy cameras with no usable metadata need a quality floor. Preserve at
    // least 120 source lines there, and at least a complete chroma sample in every case.
    val limit = driverLimit?.takeIf { it.isFinite() && it >= 1f } ?: (shortEdge / 120f)
    return minOf(limit, shortEdge / 2f).coerceAtLeast(1f)
}

/** Both preview and encoder consume the same frame after any fallback zoom. */
internal class RinloCaptureZoom(
    private val downstream: CapturerObserver,
    private val report: (CallZoom?) -> Unit,
) : CapturerObserver by downstream {
    private class Digital(val id: String, val session: Long, val driverLimit: Float?, initial: Float) {
        @Volatile var wanted = initial
        var delivered = Float.NaN
        var deliveredLimit = Float.NaN
    }

    @Volatile private var digital: Digital? = null
    @Volatile private var current = 0L

    fun begin(): Long {
        digital = null
        current = generations.incrementAndGet()
        report(null)
        return current
    }

    fun beginStockCamera(context: Context, name: String) {
        val token = begin()
        val limit = runCatching {
            val manager = checkNotNull(context.getSystemService(CameraManager::class.java))
            val id = if (name in manager.cameraIdList) name else Camera1Enumerator.getCameraIndex(name).toString()
            manager.getCameraCharacteristics(id).cropLimit()
        }.getOrNull()
        useDigital(name, token, limit)
    }

    fun useDigital(id: String, session: Long, limit: Float?, initial: Float = 1f) {
        if (session == current) digital = Digital(id, session, limit, initial.takeIf(Float::isFinite) ?: 1f)
    }

    fun nativeResult(value: CallZoom) {
        if (value.captureSession == current && digital == null) report(value)
    }

    fun requestDigital(id: String, ratio: Float, session: Long?): Boolean {
        val lens = digital ?: return false
        if (ratio.isFinite() && lens.id == id && (session == null || session == lens.session)) {
            lens.wanted = ratio
        }
        return true
    }

    override fun onCapturerStopped() {
        current = 0L
        digital = null
        report(null)
        downstream.onCapturerStopped()
    }

    override fun onFrameCaptured(frame: VideoFrame) {
        val lens = digital
        if (lens == null || lens.session != current) return downstream.onFrameCaptured(frame)
        val source = frame.buffer
        val w = source.width
        val h = source.height
        val limit = digitalZoomLimit(lens.driverLimit, w, h)
        val ratio = lens.wanted.coerceIn(1f, limit)
        if (ratio == 1f) downstream.onFrameCaptured(frame)
        else {
            val view = if (source is TextureBufferImpl) {
                // Normalized texture coordinates keep the existing rotation/mirror transform.
                // WebRTC retains the original texture, with no readback or YUV conversion.
                val transform = Matrix().apply { setScale(1f / ratio, 1f / ratio, .5f, .5f) }
                source.applyTransformMatrix(transform, w, h)
            } else {
                val width = (w / ratio).roundToInt().coerceAtLeast(1)
                val height = (h / ratio).roundToInt().coerceAtLeast(1)
                source.cropAndScale((w - width) / 2, (h - height) / 2, width, height, w, h)
            }
            val output = VideoFrame(view, frame.rotation, frame.timestampNs, frame.rtpTimestamp)
            try { downstream.onFrameCaptured(output) } finally { output.release() }
        }
        if (lens === digital && (lens.delivered != ratio || lens.deliveredLimit != limit)) {
            lens.delivered = ratio
            lens.deliveredLimit = limit
            report(CallZoom(1f, limit, ratio, emptyList(), lens.id, captureSession = lens.session,
                requestedRatio = ratio, digital = true))
        }
    }

    private companion object {
        val generations = AtomicLong()
    }
}

private data class ZoomRequest(val number: Long, val ratio: Float)

/**
 * CameraSession is package-private in webrtc-sdk 150. Keep its capturer (switching, retry,
 * watchdog, texture lifetime) and supply a Camera2 session which owns the repeating request.
 * One Surface feeds both the local sink and the encoder. No second camera or preview-only scale.
 */
internal class RinloCamera2Capturer(
    context: Context,
    name: String,
    events: CameraVideoCapturer.CameraEventsHandler,
    private val outputZoom: RinloCaptureZoom,
) : Camera2Capturer(context, name, events) {
    private val manager = checkNotNull(context.getSystemService(CameraManager::class.java))
    private val fallback = mutableSetOf<String>()
    @Volatile private var active: ZoomSession? = null

    fun zoom(id: String, ratio: Float, captureSession: Long?) {
        val session = active ?: return
        if (ratio.isFinite() && session.id == id && (captureSession == null || session.token == captureSession)) {
            session.request(ratio)
        }
    }

    override fun createCameraSession(
        callback: CameraSession.CreateSessionCallback, events: CameraSession.Events,
        context: Context, helper: SurfaceTextureHelper, id: String, width: Int, height: Int, fps: Int,
    ) {
        val token = outputZoom.begin()
        val info = runCatching { manager.getCameraCharacteristics(id) }.getOrNull()
        val calibration = if (id in fallback) null else runCatching {
            val range = info?.ratioRange() ?: return@runCatching null
            if (range.start == range.endInclusive || CaptureRequest.CONTROL_ZOOM_RATIO !in info.availableCaptureRequestKeys ||
                CaptureResult.CONTROL_ZOOM_RATIO !in info.availableCaptureResultKeys
            ) return@runCatching null
            ZoomSession(id, token, info, range.start, range.endInclusive, context, helper, callback, events)
        }.getOrNull()
        if (calibration == null) {
            outputZoom.useDigital(id, token, runCatching { info?.cropLimit() }.getOrNull())
            super.createCameraSession(callback, events, context, helper, id, width, height, fps)
        } else calibration.open(width, height, fps)
    }

    private inner class ZoomSession(
        val id: String, val token: Long, private val info: Info, private val low: Float, private val high: Float,
        private val context: Context, private val helper: SurfaceTextureHelper,
        private val callback: CameraSession.CreateSessionCallback, private val events: CameraSession.Events,
    ) : CameraSession {
        val handler: Handler = helper.handler
        private val front = info[Info.LENS_FACING] == Info.LENS_FACING_FRONT
        private val orientation = info[Info.SENSOR_ORIENTATION] ?: 0
        private var device: CameraDevice? = null
        private var surface: Surface? = null
        private var session: CameraCaptureSession? = null
        private lateinit var builder: CaptureRequest.Builder
        private var started = false
        private var stopped = false
        private var disabled = false
        @Volatile private var wanted = 1f
        private var submitted = ZoomRequest(0, 1f)
        private var submittedAt = 0L
        private var awaitingSince = 0L
        private var confirmedNumber = 0L
        private var confirmed = Float.NaN
        private var confirmedId: String? = null
        private var confirmedFocal: Float? = null
        private var lenses: List<NativeLens>? = null
        private var primary: NativeLens? = null
        private var presets = listOf(1f)

        @SuppressLint("MissingPermission") // CallForeground is started only after the camera permission grant.
        fun open(width: Int, height: Int, fps: Int) {
            events.onCameraOpening()
            try {
                val sizes = Camera2Enumerator.getSupportedSizes(info)
                val size = CameraEnumerationAndroid.getClosestSupportedSize(sizes, width, height)
                helper.setTextureSize(size.width, size.height)
                val target = Surface(helper.surfaceTexture)
                surface = target
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (stopped) { camera.close(); return }
                        device = camera
                        try {
                            builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                addTarget(target)
                                if (info[Info.CONTROL_AF_AVAILABLE_MODES]?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true)
                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                                val ranges = info[Info.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty()
                                val best = ranges.filter { it.upper >= fps && it.lower <= 30 }
                                    .minByOrNull { abs(it.upper - fps) * 2 + abs(it.lower - fps) }
                                best?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                            }
                            camera.createCaptureSession(SessionConfiguration(
                                SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(target)),
                                { handler.post(it) }, configuration,
                            ))
                        } catch (_: Exception) { fail() }
                    }
                    override fun onDisconnected(camera: CameraDevice) { camera.close(); fail(true) }
                    override fun onError(camera: CameraDevice, error: Int) { camera.close(); fail() }
                    override fun onClosed(camera: CameraDevice) = events.onCameraClosed(this@ZoomSession)
                }, handler)
                handler.postDelayed(timeout, 6_000L)
            } catch (_: Exception) { fail() }
        }

        private val timeout = Runnable { if (!started) fail() }
        private val configuration = object : CameraCaptureSession.StateCallback() {
            override fun onConfigureFailed(session: CameraCaptureSession) = fail()
            override fun onConfigured(configured: CameraCaptureSession) {
                if (stopped) { configured.close(); return }
                session = configured
                try {
                    submit(1f)
                    helper.startListening { frame ->
                        if (stopped) return@startListening
                        val rotation = CameraSession.getDeviceOrientation(context)
                        val adjusted = CameraSession.createTextureBufferWithModifiedTransformMatrix(
                            frame.buffer as TextureBufferImpl, front, -orientation,
                        )
                        val output = VideoFrame(adjusted,
                            (orientation + if (front) rotation else 360 - rotation) % 360, frame.timestampNs)
                        try { events.onFrameCaptured(this@ZoomSession, output) } finally { output.release() }
                        updateZoom()
                    }
                } catch (_: Exception) { fail(); return }
                handler.removeCallbacks(timeout)
                started = true
                active = this@ZoomSession
                callback.onDone(this@ZoomSession)
            }
        }

        // A HAL pipeline commonly lags by several frames. Acknowledge every newer
        // measured request, even when the finger already submitted a later one.
        private val results = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult,
            ) {
                if (disabled || stopped || active !== this@ZoomSession) return
                val target = request.tag as? ZoomRequest ?: return
                if (target.number < confirmedNumber) return
                val measured = result[CaptureResult.CONTROL_ZOOM_RATIO] ?: return
                if (!measured.isFinite() || measured !in low..high) return
                // Automatic lens selection can change after zoom settles (light, focus distance).
                // Never infer the active camera from the requested ratio or nearest preset.
                val physical = result[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]
                val focal = (physical?.let { result.physicalCameraResults[it]?.get(CaptureResult.LENS_FOCAL_LENGTH) }
                    ?: result[CaptureResult.LENS_FOCAL_LENGTH])?.takeIf { it.isFinite() && it > 0f }
                if (target.number > confirmedNumber) {
                    confirmedNumber = target.number
                    awaitingSince = if (target == submitted) 0L else SystemClock.uptimeMillis()
                } else if (measured == confirmed && physical == confirmedId && focal == confirmedFocal) return
                val available = lenses ?: runCatching { cameraLenses(manager, info) }
                    .getOrDefault(emptyList()).also { lenses = it }
                val lens = currentLens(available, physical, focal)
                if (primary == null && lens != null && abs(measured - 1f) < .01f) {
                    primary = lens
                    presets = zoomStops(available, physical, focal, low, high)
                }
                confirmed = measured
                confirmedId = physical
                confirmedFocal = focal
                outputZoom.nativeResult(CallZoom(low, high, measured, presets, id, lens?.relativeTo(primary),
                    lens?.focal ?: focal, captureSession = token, requestedRatio = target.ratio))
            }
        }

        private fun submit(ratio: Float) {
            val target = ZoomRequest(submitted.number + 1, ratio)
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio)
            builder.setTag(target)
            checkNotNull(session).setRepeatingRequest(builder.build(), results, handler)
            submitted = target
            submittedAt = SystemClock.uptimeMillis()
            if (awaitingSince == 0L) awaitingSince = submittedAt
        }

        fun request(ratio: Float) {
            // Latest value wins. No Handler task per pointer sample or delayed final tick.
            wanted = ratio.coerceIn(low, high)
        }

        private fun updateZoom() {
            if (stopped || disabled || active !== this) return
            val now = SystemClock.uptimeMillis()
            val missing = awaitingSince != 0L && now - awaitingSince >= 1_200L
            val ignored = confirmedNumber == submitted.number && now - submittedAt >= 1_200L &&
                abs(confirmed - submitted.ratio) > .05f
            if (!missing && !ignored) {
                val target = wanted
                if (target == submitted.ratio) return
                try {
                    // Apply at most one request per actual camera frame.
                    submit(target)
                    return
                } catch (_: Exception) { /* Fall back without stopping the call. */ }
            }
            disabled = true
            if (submitted.ratio != 1f) {
                try { submit(1f) } catch (_: Exception) { /* Retain the last functioning camera stream. */ }
            }
            outputZoom.useDigital(id, token, high, wanted)
        }

        private fun fail(disconnected: Boolean = false) {
            if (stopped) return
            stop()
            if (!started) {
                fallback.add(id)
                callback.onFailure(if (disconnected) CameraSession.FailureType.DISCONNECTED
                    else CameraSession.FailureType.ERROR, "Camera setup failed")
            } else if (disconnected) events.onCameraDisconnected(this)
            else events.onCameraError(this, "Camera stopped")
        }

        override fun stop() {
            if (stopped) return
            stopped = true
            handler.removeCallbacks(timeout)
            if (active === this) active = null
            if (started) helper.stopListening()
            try { session?.close() } catch (_: IllegalStateException) { /* Already closed by driver. */ }
            try { device?.close() } finally { surface?.release() }
        }
    }
}

// Compare angles of view, not raw millimetres across differently sized sensors.
// With no reliable match for the active 1x lens, avoid inventing telephoto presets.
private fun cameraLenses(manager: CameraManager, info: Info): List<NativeLens> {
    val sensors = info.physicalCameraIds.associateWith { id ->
        runCatching { manager.getCameraCharacteristics(id) }.getOrNull()
    }
    val lenses = if (sensors.isEmpty()) mapOf("" to info) else sensors
    return lenses.flatMap { (id, lens) ->
        val width = lens?.get(Info.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: return@flatMap emptyList()
        if (width <= 0f || !width.isFinite()) return@flatMap emptyList()
        (lens[Info.LENS_INFO_AVAILABLE_FOCAL_LENGTHS] ?: floatArrayOf()).filter { it > 0f && it.isFinite() }
            .map { NativeLens(id, it, width) }
    }
}

internal data class NativeLens(val id: String, val focal: Float, val width: Float) {
    fun relativeTo(main: NativeLens?): Float? = main?.let { focal * it.width / (it.focal * width) }
        ?.takeIf { it.isFinite() && it > 0f }
}

internal fun currentLens(lenses: List<NativeLens>, activeId: String?, focal: Float?): NativeLens? {
    val active = lenses.filter { activeId == null || it.id.isEmpty() || it.id == activeId }
    if (activeId != null || active.singleOrNull()?.id == "") active.singleOrNull()?.let { return it }
    return active.singleOrNull { focal != null && abs(it.focal - focal) < .01f }
}

internal fun zoomStops(lenses: List<NativeLens>, activeId: String?, focal: Float?, low: Float, high: Float): List<Float> {
    val main = currentLens(lenses, activeId, focal) ?: return listOf(1f)
    return (listOf(1f) + lenses.mapNotNull { it.relativeTo(main) }
        .filter { it.isFinite() && it in low..high && abs(it - 1f) > .03f })
        .distinctBy { (it * 100 + .5f).toInt() }.sorted()
}
