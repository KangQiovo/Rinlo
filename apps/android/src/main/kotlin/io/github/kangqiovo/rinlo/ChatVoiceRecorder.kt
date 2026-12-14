package io.github.kangqiovo.rinlo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ChatVoiceStart { Started, PermissionDenied, Unavailable, Busy }

internal sealed interface ChatVoiceRecordingState {
    data object Idle : ChatVoiceRecordingState
    data object Preparing : ChatVoiceRecordingState
    data class Recording(val elapsedMs: Long, val waveform: List<Float>) : ChatVoiceRecordingState
    data object Finishing : ChatVoiceRecordingState
}

internal class ChatVoiceClip(val file: File, val durationMs: Long, val details: ChatFileDetails) : AutoCloseable {
    override fun close() { file.delete() }
    override fun toString() = "ChatVoiceClip()"
}

internal sealed interface ChatVoiceRecordingResult {
    /** The caller owns the clip and closes it after choosing to send or discard it. */
    data class Recorded(val clip: ChatVoiceClip, val reachedLimit: Boolean) : ChatVoiceRecordingResult
    data object TooShort : ChatVoiceRecordingResult
    data object Cancelled : ChatVoiceRecordingResult
    data object Interrupted : ChatVoiceRecordingResult
    data object Failed : ChatVoiceRecordingResult
}

/** Owned by the signed-in foreground UI flow. No work begins until an explicit start call. */
internal class ChatVoiceRecorder(context: Context, ownerScope: CoroutineScope) : AutoCloseable {
    private val app = context.applicationContext
    private val scope = CoroutineScope(ownerScope.coroutineContext + Dispatchers.Main.immediate)
    private val directory = File(app.cacheDir, "rinlo-chat-voice")
    private val mutableState = MutableStateFlow<ChatVoiceRecordingState>(ChatVoiceRecordingState.Idle)
    val state = mutableState.asStateFlow()
    private var current: Attempt? = null
    private var closed = false

    @MainThread
    fun start(
        eligible: () -> Boolean,
        onFinished: (ChatVoiceRecordingResult) -> Unit,
    ): ChatVoiceStart {
        checkMainThread()
        if (closed || !scope.isActive || !runCatching(eligible).getOrDefault(false)) return ChatVoiceStart.Unavailable
        if (!hasPermission()) return ChatVoiceStart.PermissionDenied
        if (current != null || !microphone.compareAndSet(false, true)) return ChatVoiceStart.Busy
        val attempt = Attempt(eligible, onFinished)
        current = attempt
        mutableState.value = ChatVoiceRecordingState.Preparing
        scope.launch(start = CoroutineStart.UNDISPATCHED) { record(attempt) }
        return ChatVoiceStart.Started
    }

    @MainThread
    fun stop() = request(End.Stop)

    @MainThread
    fun cancel() = request(End.Cancel)

    @MainThread
    override fun close() {
        checkMainThread()
        closed = true
        request(End.Cancel)
    }

    private fun request(end: End) {
        checkMainThread()
        if (current?.end?.complete(end) == true) mutableState.value = ChatVoiceRecordingState.Finishing
    }

    private suspend fun record(attempt: Attempt) {
        var output: File? = null
        var recorder: MediaRecorder? = null
        var monitor: AudioManager.AudioRecordingCallback? = null
        var ready = false
        var result: ChatVoiceRecordingResult = ChatVoiceRecordingResult.Failed
        try {
            val active = withContext(Dispatchers.IO) {
                check(directory.isDirectory || directory.mkdirs())
                removeAbandonedFiles()
                check(directory.usableSpace >= 2 * MaxBytes)
                val file = File.createTempFile(FilePrefix, ".m4a", directory).also { output = it }
                MediaRecorder(app).also { media ->
                    recorder = media
                    media.setOnErrorListener { _, _, _ -> onNativeEnd(attempt) }
                    media.setOnInfoListener { _, what, _ ->
                        if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                            what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                        ) onNativeEnd(attempt)
                    }
                    media.setAudioSource(MediaRecorder.AudioSource.MIC)
                    media.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    media.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    media.setAudioChannels(1)
                    media.setAudioSamplingRate(44_100)
                    media.setAudioEncodingBitRate(64_000)
                    media.setMaxDuration((MaxDurationMs + NativeStopGraceMs).toInt())
                    media.setMaxFileSize(MaxBytes)
                    media.setOutputFile(file.absolutePath)
                    media.prepare()
                }
            }
            if (!isEligible(attempt)) attempt.end.complete(End.Interrupt)
            if (attempt.end.isCompleted) {
                result = unfinishedResult(attempt.end.await())
                return
            }
            val callback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                    if (attempt.started && runCatching { active.activeRecordingConfiguration?.isClientSilenced == true }
                            .getOrDefault(false)
                    ) onNativeEnd(attempt)
                }
            }
            monitor = callback
            active.registerAudioRecordingCallback(app.mainExecutor, callback)
            // Start and UI stop/cancel are serialized on Main after preparation completes.
            active.start()
            attempt.started = true
            val startedAt = SystemClock.elapsedRealtime()
            val end = awaitFinish(attempt, startedAt, active)
            mutableState.value = ChatVoiceRecordingState.Finishing
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            if (!isEligible(attempt)) {
                result = ChatVoiceRecordingResult.Interrupted
                return
            }
            if (end != End.Stop && end != End.Limit || elapsed < MinDurationMs) {
                result = unfinishedResult(end)
                return
            }
            val file = checkNotNull(output)
            val clip = withContext(Dispatchers.IO) {
                active.stop()
                val bytes = file.length()
                val duration = if (bytes in 1..MaxBytes) readVoiceDuration(file) else null
                when {
                    duration == null -> ChatVoiceRecordingResult.Failed
                    duration < MinDurationMs -> ChatVoiceRecordingResult.TooShort
                    duration > MaxDurationMs + NativeStopGraceMs -> ChatVoiceRecordingResult.Failed
                    else -> ChatVoiceRecordingResult.Recorded(
                        ChatVoiceClip(file, duration, ChatFileDetails("voice.m4a", "audio/mp4", bytes)),
                        reachedLimit = end == End.Limit,
                    )
                }
            }
            result = if (isEligible(attempt)) clip else ChatVoiceRecordingResult.Interrupted
            ready = result is ChatVoiceRecordingResult.Recorded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            result = if (attempt.end.isCompleted) when (val end = attempt.end.await()) {
                End.Cancel, End.Interrupt -> unfinishedResult(end)
                else -> ChatVoiceRecordingResult.Failed
            } else ChatVoiceRecordingResult.Failed
        } finally {
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) {
                    val native = recorder
                    if (native != null) {
                        monitor?.let { runCatching { native.unregisterAudioRecordingCallback(it) }.getOrDefault(Unit) }
                        runCatching { native.release() }.getOrDefault(Unit)
                    }
                    if (!ready) runCatching<Unit> { output?.delete() }.getOrDefault(Unit)
                }
                current = null
                microphone.set(false)
                mutableState.value = ChatVoiceRecordingState.Idle
                val clip = (result as? ChatVoiceRecordingResult.Recorded)?.clip
                val canDeliverClip = isEligible(attempt)
                if (clip != null && !canDeliverClip) {
                    clip.close()
                    result = ChatVoiceRecordingResult.Interrupted
                }
                if (!closed && scope.isActive) {
                    runCatching { attempt.onFinished(result) }.onFailure { clip?.close() }
                } else clip?.close()
            }
        }
    }

    private suspend fun awaitFinish(attempt: Attempt, startedAt: Long, recorder: MediaRecorder): End {
        // Sample only the active encoder. Retain a short rolling envelope, never audio samples.
        val envelope = ArrayDeque<Float>(24)
        while (!attempt.end.isCompleted) {
            if (!isEligible(attempt)) return End.Interrupt
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            if (elapsed >= MaxDurationMs) return End.Limit
            val peak = runCatching { recorder.maxAmplitude }.getOrDefault(0).coerceIn(0, 32767)
            if (envelope.size == 24) envelope.removeFirst()
            envelope.addLast(kotlin.math.sqrt(peak / 32767f))
            mutableState.value = ChatVoiceRecordingState.Recording(elapsed, envelope.toList())
            withTimeoutOrNull((MaxDurationMs - elapsed).coerceAtMost(100)) { attempt.end.await() }?.let { return it }
        }
        return attempt.end.await()
    }

    private fun onNativeEnd(attempt: Attempt) {
        app.mainExecutor.execute {
            if (current === attempt) request(End.Interrupt)
        }
    }

    private fun hasPermission(): Boolean = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun isEligible(attempt: Attempt): Boolean =
        !closed && scope.isActive && hasPermission() && runCatching(attempt.eligible).getOrDefault(false)

    private fun removeAbandonedFiles() {
        if (!swept) {
            directory.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith(FilePrefix) && file.extension == "m4a") file.delete()
            }
            swept = true
        }
    }

    private class Attempt(val eligible: () -> Boolean, val onFinished: (ChatVoiceRecordingResult) -> Unit) {
        val end = CompletableDeferred<End>()
        var started = false
    }

    private enum class End { Stop, Cancel, Limit, Interrupt }

    private fun unfinishedResult(end: End): ChatVoiceRecordingResult = when (end) {
        End.Stop, End.Limit -> ChatVoiceRecordingResult.TooShort
        End.Cancel -> ChatVoiceRecordingResult.Cancelled
        End.Interrupt -> ChatVoiceRecordingResult.Interrupted
    }

    private companion object {
        const val FilePrefix = "voice-draft-"
        const val MinDurationMs = 350L
        const val MaxDurationMs = 240_000L
        const val NativeStopGraceMs = 2_000L
        const val MaxBytes = 3L * 1024 * 1024
        val microphone = AtomicBoolean(false)
        var swept = false
    }
}

private fun checkMainThread() = check(Looper.myLooper() == Looper.getMainLooper())

internal fun readVoiceDuration(file: File): Long? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        if (extractor.trackCount != 1) return null
        val format = extractor.getTrackFormat(0)
        if (format.getString(MediaFormat.KEY_MIME) != MediaFormat.MIMETYPE_AUDIO_AAC ||
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0) != 1
        ) return null
        extractor.selectTrack(0)
        if (extractor.sampleSize <= 0) return null
        return MediaMetadataRetriever().use { metadata ->
            metadata.setDataSource(file.absolutePath)
            metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        }
    } finally {
        extractor.release()
    }
}
