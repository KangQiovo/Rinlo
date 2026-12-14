package io.github.kangqiovo.rinlo

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import io.github.kangqiovo.rinlo.session.ChatImageLimit
import io.github.kangqiovo.rinlo.media.isPickedMotionPhoto
import io.github.kangqiovo.rinlo.media.readPickedMotionPhoto
import io.github.kangqiovo.rinlo.ui.ChatCameraIssue
import io.github.kangqiovo.rinlo.ui.ChatCameraPhase
import io.github.kangqiovo.rinlo.ui.ChatCameraUiState
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChatCameraProvider : FileProvider()

internal object ChatCameraPicture : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: Context, input: Uri): Intent = super.createIntent(context, input).apply {
        clipData = ClipData.newRawUri("Rinlo", input)
        addFlags(CameraUriFlags)
    }
}

/** The activity result and the captured file belong to one authenticated room. Main-thread state only. */
internal class ChatCameraCapture(
    private val context: Context,
    private val scope: CoroutineScope,
    private val canUseRoom: (LoginSessionOwner, String) -> Boolean,
    private val sendImage: suspend (String, ByteArray) -> Boolean,
) {
    private val mutableState = MutableStateFlow<ChatCameraUiState?>(null)
    val state = mutableState.asStateFlow()
    private val directory = File(context.cacheDir, "chat-camera")
    private var target: CameraTarget? = null
    private var pending: CameraPhoto? = null
    private var photo: CameraPhoto? = null
    private var work: Job? = null

    init {
        if (CameraCacheSwept.compareAndSet(false, true)) {
            // A recreated process cannot authorize a capture left by its old session.
            directory.listFiles()?.filter { CameraFileName.matches(it.name) }?.forEach { previous ->
                runCatching { cameraUri(previous) }.getOrNull()?.let(::revoke)
                previous.delete()
            }
        }
    }

    fun open(owner: LoginSessionOwner, roomId: String): Boolean {
        if (pending != null || !canUseRoom(owner, roomId)) return false
        close()
        target = CameraTarget(owner, roomId)
        mutableState.value = ChatCameraUiState(roomId)
        return true
    }

    fun beginCapture(): Uri? {
        val destination = target ?: return null
        if (pending != null || !allowed(destination) || mutableState.value?.phase !in CaptureReadyPhases) return null
        photo?.let(::discard)
        photo = null
        val file = File(directory, "camera-${UUID.randomUUID()}.jpg")
        var created = false
        return try {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException()
            created = file.createNewFile()
            if (!created) throw IOException()
            val uri = cameraUri(file)
            pending = CameraPhoto(destination, file, uri)
            mutableState.value = ChatCameraUiState(destination.roomId, ChatCameraPhase.CAPTURING)
            uri
        } catch (_: IOException) {
            if (created) file.delete()
            showIssue(destination, ChatCameraIssue.CAMERA_UNAVAILABLE)
            null
        } catch (_: IllegalArgumentException) {
            if (created) file.delete()
            showIssue(destination, ChatCameraIssue.CAMERA_UNAVAILABLE)
            null
        } catch (_: SecurityException) {
            if (created) file.delete()
            showIssue(destination, ChatCameraIssue.CAMERA_UNAVAILABLE)
            null
        }
    }

    fun onCaptureResult(taken: Boolean, unavailable: Boolean = false) {
        val request = pending ?: return
        pending = null
        revoke(request.uri)
        if (!allowed(request.target)) {
            request.file.delete()
            if (target === request.target) close()
            return
        }
        if (!taken) {
            request.file.delete()
            showIssue(request.target, ChatCameraIssue.CAMERA_UNAVAILABLE.takeIf { unavailable })
            return
        }
        photo = request
        mutableState.value = ChatCameraUiState(request.target.roomId, ChatCameraPhase.PREPARING)
        work = scope.launch {
            val bytes = request.file.length()
            // Some system cameras return an Ultra HDR still plus a movie in the same output URI.
            // Resolve the image budget after stripping vendor padding, just like the photo picker.
            val supported = bytes in 1L..ChatImageLimit.toLong() ||
                bytes > ChatImageLimit && isPickedMotionPhoto(context, request.uri)
            val preview = if (supported) readPreview(request.file) else null
            if (photo !== request) {
                request.file.delete()
                return@launch
            }
            if (!allowed(request.target)) {
                close()
                return@launch
            }
            if (preview == null) {
                request.file.delete()
                photo = null
                showIssue(request.target, if (bytes > ChatImageLimit) ChatCameraIssue.PHOTO_TOO_LARGE else ChatCameraIssue.PHOTO_UNAVAILABLE)
            } else {
                mutableState.value = ChatCameraUiState(request.target.roomId, ChatCameraPhase.REVIEW, preview)
                // A successful TakePicture result is the confirmation in the system camera.
                sendConfirmedPhoto()
            }
        }
    }

    fun retrySend() {
        if (mutableState.value?.issue == ChatCameraIssue.SEND_FAILED) sendConfirmedPhoto()
    }

    private fun sendConfirmedPhoto() {
        val request = photo ?: return
        val current = mutableState.value?.takeIf { it.phase == ChatCameraPhase.REVIEW } ?: return
        if (!allowed(request.target)) return
        mutableState.value = current.copy(phase = ChatCameraPhase.SENDING, issue = null)
        work = scope.launch {
            val bytes = readPickedMotionPhoto(context, request.uri, null)
            val sent = try {
                bytes != null && allowed(request.target) && photo === request && sendImage(request.target.roomId, bytes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally {
                bytes?.fill(0)
            }
            if (photo !== request) return@launch
            if (!allowed(request.target)) {
                close()
                return@launch
            }
            if (sent) {
                discard(request)
                photo = null
                target = null
                mutableState.value = null
            } else {
                mutableState.value = current.copy(issue = ChatCameraIssue.SEND_FAILED)
            }
        }
    }

    fun close() {
        target = null
        work?.cancel()
        work = null
        photo?.let(::discard)
        photo = null
        // Keep the outstanding activity-result slot until its callback. A late result must never
        // consume the file belonging to a second capture in a different conversation.
        pending?.let(::discard)
        mutableState.value = null
    }

    private fun allowed(destination: CameraTarget): Boolean =
        target === destination && canUseRoom(destination.owner, destination.roomId)

    private fun showIssue(destination: CameraTarget, issue: ChatCameraIssue?) {
        if (allowed(destination)) mutableState.value = ChatCameraUiState(destination.roomId, issue = issue)
    }

    private fun cameraUri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.chat-camera", file)

    private fun discard(request: CameraPhoto) {
        revoke(request.uri)
        request.file.delete()
    }

    private fun revoke(uri: Uri) {
        try {
            context.revokeUriPermission(uri, CameraUriFlags)
        } catch (_: SecurityException) {
            // The grant may already have expired when the camera finished.
        }
    }
}

private suspend fun readPreview(file: File) = withContext(Dispatchers.IO) {
    try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            require(!info.isAnimated && width > 0 && height > 0 && width.toLong() * height <= 100_000_000L)
            val scale = minOf(1f, 1440f / maxOf(width, height))
            decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
        }.asImageBitmap()
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

private class CameraTarget(val owner: LoginSessionOwner, val roomId: String)
private data class CameraPhoto(val target: CameraTarget, val file: File, val uri: Uri)

private const val CameraUriFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
private val CaptureReadyPhases = setOf(ChatCameraPhase.READY, ChatCameraPhase.REVIEW)
private val CameraCacheSwept = AtomicBoolean()
private val CameraFileName = Regex("camera-[0-9a-f-]{36}\\.jpg")
