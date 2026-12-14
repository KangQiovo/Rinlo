package io.github.kangqiovo.rinlo.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

@Composable
internal fun FriendQrCamera(
    modifier: Modifier,
    torch: Boolean,
    onTorchAvailable: (Boolean) -> Unit,
    onCode: (String) -> Unit,
    onError: () -> Unit,
) {
    val available by rememberUpdatedState(onTorchAvailable)
    val found by rememberUpdatedState(onCode)
    val failed by rememberUpdatedState(onError)
    AndroidView(
        modifier = modifier,
        factory = { context -> FriendQrPreview(context, { available(it) }, { found(it) }, { failed() }) },
        update = { it.torch = torch },
        onRelease = { it.release() },
    )
}

private class FriendQrPreview(
    context: Context,
    private val onTorchAvailable: (Boolean) -> Unit,
    private val onCode: (String) -> Unit,
    private val onError: () -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var feed: FriendQrFeed? = null
    private var lens: QrLens? = null
    private var appliedRotation = -1
    private var finished = false
    var torch = false
        set(value) {
            if (field != value) feed?.setTorch(value)
            field = value
        }

    init {
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (finished) return
        feed?.close()
        val stream = FriendQrFeed(context.applicationContext, surface, torch,
            ready = { camera ->
                if (!finished && feed != null && surfaceTexture === surface) {
                    lens = camera
                    fitPreview()
                    onTorchAvailable(camera.flash)
                }
            },
            complete = { hit ->
                if (!finished && feed != null && surfaceTexture === surface) {
                    finished = true
                    if (hit == null) onError() else onCode(hit.uid)
                }
            },
        )
        feed = stream
        stream.start()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = fitPreview()

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        // A 180° display rotation leaves the square's layout and configuration unchanged.
        if (display?.rotation != appliedRotation) fitPreview()
    }

    private fun fitPreview() {
        val camera = lens ?: return
        if (width == 0 || height == 0) return
        appliedRotation = display?.rotation ?: Surface.ROTATION_0
        // TextureView already rotates the buffer for the sensor. Undo the view's stretch,
        // rotate for the display and fill around the same centre as the analysis crop.
        val swap = camera.orientation % 180 != 0
        val w = if (swap) camera.size.height else camera.size.width
        val h = if (swap) camera.size.width else camera.size.height
        val turn = appliedRotation % 2 != 0
        val scale = maxOf(width.toFloat() / (if (turn) h else w), height.toFloat() / (if (turn) w else h))
        setTransform(Matrix().apply {
            setScale(w * scale / width, h * scale / height, width / 2f, height / 2f)
            postRotate(-90f * appliedRotation, width / 2f, height / 2f)
        })
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        feed?.close()
        feed = null
        lens = null
        return true
    }

    fun release() {
        finished = true
        surfaceTextureListener = null
        feed?.close()
        feed = null
    }
}

private class QrLens(val id: String, info: CameraCharacteristics, val size: Size) {
    val orientation = info[CameraCharacteristics.SENSOR_ORIENTATION] ?: 0
    val flash = info[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true
    val focus = info[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]?.let { modes ->
        listOf(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            .firstOrNull { it in modes }
    }
}

private fun CameraManager.qrLens(): QrLens {
    var fallback: QrLens? = null
    for (id in cameraIdList) {
        val info = getCameraCharacteristics(id)
        val map = info[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP] ?: continue
        val sizes = map.getOutputSizes(ImageFormat.YUV_420_888)?.toSet() ?: continue
        // Identical stream dimensions ensure the square on screen matches the decoded Y plane.
        val size = map.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            .filter { it in sizes && maxOf(it.width, it.height) <= 1920 && minOf(it.width, it.height) <= 1080 }
            .minByOrNull { kotlin.math.abs(maxOf(it.width, it.height) - 1280) +
                kotlin.math.abs(minOf(it.width, it.height) - 720) } ?: continue
        val lens = QrLens(id, info, size)
        if (info[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK) return lens
        if (fallback == null) fallback = lens
    }
    return checkNotNull(fallback)
}

/** All driver work and mutable capture state run on a serial dispatcher. Late open callbacks
 * still have an executor after disposal and immediately close the newly delivered device. */
private class FriendQrFeed(
    private val context: Context,
    private val texture: SurfaceTexture,
    private var torch: Boolean,
    private val ready: (QrLens) -> Unit,
    private val complete: (FriendQrHit?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Dispatchers.IO.limitedParallelism(1).asExecutor()
    private val decoding = Dispatchers.Default.asExecutor()
    private val frameQueued = AtomicBoolean(false)
    private var stopped = false
    private lateinit var lens: QrLens
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var preview: Surface? = null
    private var reader: ImageReader? = null
    private var busy = false
    private var nextScan = 0L
    private val timeout = Runnable { worker.execute { finish(null) } }

    fun start() {
        main.postDelayed(timeout, 10_000L)
        worker.execute {
            guarded {
                val manager = checkNotNull(context.getSystemService(CameraManager::class.java))
                lens = manager.qrLens()
                if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    finish(null)
                    return@guarded
                }
                manager.openCamera(lens.id, worker, deviceCallback)
            }
        }
    }

    private val deviceCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(device: CameraDevice) {
            if (stopped) return device.close()
            camera = device
            guarded {
                val size = lens.size
                texture.setDefaultBufferSize(size.width, size.height)
                val output = Surface(texture).also { preview = it }
                val frames = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
                reader = frames
                // ImageReader requires a Handler. Only queue a signal here, never touch pixels on main.
                frames.setOnImageAvailableListener({
                    if (frameQueued.compareAndSet(false, true)) worker.execute {
                        frameQueued.set(false)
                        guarded { scan(frames) }
                    }
                }, main)
                val outputs = listOf(OutputConfiguration(output), OutputConfiguration(frames.surface))
                device.createCaptureSession(
                    SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, worker, sessionCallback),
                )
            }
        }

        override fun onDisconnected(device: CameraDevice) {
            if (camera !== device) device.close()
            finish(null)
        }

        override fun onError(device: CameraDevice, error: Int) = onDisconnected(device)
    }

    private val sessionCallback = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(configured: CameraCaptureSession) {
            if (stopped) return configured.close()
            session = configured
            guarded {
                repeatPreview()
                main.post { ready(lens) }
            }
        }

        override fun onClosed(closed: CameraCaptureSession) {
            if (session === closed) finish(null)
        }

        override fun onConfigureFailed(configured: CameraCaptureSession) {
            configured.close()
            finish(null)
        }
    }

    fun setTorch(enabled: Boolean) {
        worker.execute {
            guarded {
                torch = enabled
                if (session != null && lens.flash) repeatPreview()
            }
        }
    }

    private fun repeatPreview() {
        val request = checkNotNull(camera).createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(checkNotNull(preview))
            addTarget(checkNotNull(reader).surface)
            lens.focus?.let { set(CaptureRequest.CONTROL_AF_MODE, it) }
            if (lens.flash) {
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.FLASH_MODE, if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            }
        }.build()
        checkNotNull(session).setRepeatingRequest(request, null, main)
    }

    private fun scan(frames: ImageReader) {
        val pixels = frames.acquireLatestImage()?.use { image ->
            val now = SystemClock.elapsedRealtime()
            if (busy || now < nextScan) return
            if (nextScan == 0L) main.removeCallbacks(timeout)
            nextScan = now + 180L
            image.friendQrSquare()
        } ?: return
        busy = true
        decoding.execute {
            val hit = try {
                pixels.decode()
            } catch (_: RuntimeException) {
                null // Malformed finder data in one frame must not kill the camera.
            }
            worker.execute {
                busy = false
                if (hit != null) finish(hit)
            }
        }
    }

    private inline fun guarded(action: () -> Unit) {
        if (stopped) return
        try {
            action()
        } catch (_: Exception) {
            finish(null)
        }
    }

    private fun finish(hit: FriendQrHit?) {
        if (stopped) return
        release()
        main.post { complete(hit) }
    }

    fun close() = worker.execute { release() }

    private fun release() {
        if (stopped) return
        stopped = true
        main.removeCallbacks(timeout)
        runCatching { reader?.setOnImageAvailableListener(null, null) }
        runCatching { session?.close() }
        runCatching { camera?.close() }
        runCatching { reader?.close() }
        runCatching { preview?.release() }
        session = null
        camera = null
        reader = null
        preview = null
    }
}
