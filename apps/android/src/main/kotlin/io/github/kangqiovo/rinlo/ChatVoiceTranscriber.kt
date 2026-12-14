package io.github.kangqiovo.rinlo

import android.content.Context
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import io.github.kangqiovo.rinlo.ui.VoiceModel
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** File-only recognition. Drafts and verified timeline clips have separate private paths. */
@OptIn(ExperimentalGenAiApi::class)
internal class ChatVoiceTranscriber(context: Context) {
    private val app = context.applicationContext

    /** This method never receives an audio file. A download requires an explicit UI confirmation. */
    suspend fun model(download: Boolean = false): VoiceModel = withRecognizer { recognizer, _ ->
        suspend fun status() = withTimeoutOrNull(ProbeTimeoutMs) { recognizer.checkStatus() }
        when (status()) {
            FeatureStatus.AVAILABLE -> VoiceModel.READY
            FeatureStatus.DOWNLOADABLE -> if (!download) VoiceModel.DOWNLOADABLE else {
                val completed = withTimeoutOrNull(DownloadTimeoutMs) {
                    recognizer.download().first {
                        it is DownloadStatus.DownloadCompleted || it is DownloadStatus.DownloadFailed
                    }
                }
                if (completed is DownloadStatus.DownloadCompleted && status() == FeatureStatus.AVAILABLE)
                    VoiceModel.READY else VoiceModel.FAILED
            }
            FeatureStatus.DOWNLOADING -> VoiceModel.PENDING
            FeatureStatus.UNAVAILABLE -> VoiceModel.UNAVAILABLE
            else -> VoiceModel.FAILED
        }
    } ?: VoiceModel.FAILED

    suspend fun transcribe(file: File): String? = recognition.withLock {
        recognize(file, received = false, progress = null)
    }

    /** The caller may only supply a verified, decrypted Matrix attachment. No media URI is shared. */
    suspend fun received(
        copyVerified: suspend (File) -> Boolean,
        progress: suspend (String) -> Unit,
    ): String? = withContext(Dispatchers.IO) {
        val directory = receivedDirectory()
        check(directory.canonicalFile == directory && (directory.isDirectory || directory.mkdirs()))
        val file = File.createTempFile(ReceivedPrefix, ".m4a", directory)
        try {
            if (withTimeoutOrNull(45_000L) { copyVerified(file) } != true ||
                file.length() !in 1L..MaxVoiceBytes || (readVoiceDuration(file) ?: 0L) !in 1L..242_000L
            ) return@withContext null
            recognition.withLock { recognize(file, received = true, progress) }
        } finally {
            file.delete()
        }
    }

    private fun receivedDirectory() = File(app.cacheDir.canonicalFile, "rinlo-voice-transcripts")

    fun cleanupReceived() {
        val directory = receivedDirectory()
        if (directory.canonicalFile != directory) return
        directory.listFiles()?.forEach { file ->
            if (file.name.startsWith(ReceivedPrefix) && file.extension == "m4a" && file.isFile) file.delete()
        }
    }

    private suspend fun recognize(
        file: File,
        received: Boolean,
        progress: (suspend (String) -> Unit)?,
    ): String? = withRecognizer { recognizer, locale ->
        if (withTimeoutOrNull(ProbeTimeoutMs) { recognizer.checkStatus() } != FeatureStatus.AVAILABLE)
            return@withRecognizer null
        val directory = if (received) receivedDirectory() else File(app.cacheDir, "rinlo-chat-voice")
        val prefix = if (received) ReceivedPrefix else "voice-draft-"
        if (file.parentFile != directory || file.canonicalFile != file.absoluteFile ||
            !file.name.startsWith(prefix) || file.extension != "m4a" || !file.isFile || file.length() == 0L
        ) return@withRecognizer null
        currentCoroutineContext().ensureActive()
        // A microphone intent can silently fall back to recording again on unsupported devices.
        // This API takes an explicit one-shot file and decodes AAC on the device.
        AudioSource.fromFile(file).use { source ->
            val request = speechRecognizerRequest { audioSource = source }
            val transcript = VoiceSegments(space = locale.language != "cmn")
            var finished = false
            try {
                val terminal = withTimeoutOrNull(TranscriptionTimeoutMs) {
                    recognizer.startRecognition(request).first { response ->
                        currentCoroutineContext().ensureActive()
                        when (response) {
                            is SpeechRecognizerResponse.PartialTextResponse -> {
                                progress?.invoke(transcript.preview(response.text))
                                false
                            }
                            is SpeechRecognizerResponse.FinalTextResponse -> {
                                transcript.commit(response.text)
                                progress?.invoke(transcript.text)
                                false
                            }
                            is SpeechRecognizerResponse.ErrorResponse, SpeechRecognizerResponse.CompletedResponse -> true
                            else -> false
                        }
                    }
                }
                finished = terminal == SpeechRecognizerResponse.CompletedResponse
                if (finished) transcript.text.takeIf { it.isNotEmpty() } else null
            } finally {
                if (!finished) withContext(NonCancellable) {
                    // A provider may already have shut down after a terminal error.
                    runCatching { withTimeoutOrNull(StopTimeoutMs) { recognizer.stopRecognition() } }.getOrDefault(Unit)
                }
            }
        }
    }

    private suspend fun <T> withRecognizer(block: suspend (SpeechRecognizer, Locale) -> T?): T? =
        withContext(Dispatchers.IO) {
            try {
                val language = recognitionLocale(app.resources.configuration.locales[0] ?: Locale.getDefault())
                val options = speechRecognizerOptions {
                    locale = language
                    preferredMode = SpeechRecognizerOptions.Mode.MODE_BASIC
                }
                SpeechRecognition.getClient(options).use { recognizer ->
                    currentCoroutineContext().ensureActive()
                    block(recognizer, language)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                // A vendor image may omit parts of the on-device recognition provider.
                null
            } catch (_: Exception) {
                // Never retry online or print draft text, paths or provider diagnostics.
                null
            }
        }

    private fun recognitionLocale(value: Locale): Locale = when (value.language) {
        "zh", "cmn" -> {
            val traditional = value.script == "Hant" ||
                (value.script.isBlank() && value.country in setOf("TW", "HK", "MO"))
            Locale.forLanguageTag(if (traditional) "cmn-Hant-TW" else "cmn-Hans-CN")
        }
        "en" -> Locale.US
        else -> value
    }

    private companion object {
        val recognition = Mutex()
        const val ReceivedPrefix = "voice-received-"
        const val ProbeTimeoutMs = 5_000L
        const val DownloadTimeoutMs = 180_000L
        const val TranscriptionTimeoutMs = 240_000L
        const val StopTimeoutMs = 1_500L
    }
}

internal const val MaxVoiceBytes = 3L * 1024 * 1024

/** Partial hypotheses replace each other, never append them to the final transcript. */
internal class VoiceSegments(private val space: Boolean) {
    var text = ""
        private set

    fun preview(segment: String): String {
        val next = segment.trim()
        return if (space && text.isNotEmpty() && next.isNotEmpty()) "$text $next" else text + next
    }

    fun commit(segment: String) {
        text = preview(segment)
    }
}
