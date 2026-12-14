package io.github.kangqiovo.rinlo

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.kangqiovo.rinlo.ui.ChatVoicePlayback
import io.github.kangqiovo.rinlo.ui.RinloVoicePlaybackControls
import java.io.File

/** Plays only the app's own verified local file descriptor. No URI grant is created. */
internal class ChatVoicePrivatePlayer(
    context: Context,
    private val onState: (ChatVoicePlayback) -> Unit,
) {
    private val manager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var active: Playback? = null

    fun toggle(file: File, speed: Float = 1f, eligible: () -> Boolean) {
        if (active != null) {
            stop()
            return
        }
        val audio = manager
        if (audio == null || !file.isFile || !eligible()) {
            onState(ChatVoicePlayback.FAILED)
            return
        }
        try {
            lateinit var playback: Playback
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener({ change ->
                    if (change < 0 && active === playback) stop()
                }, Handler(Looper.getMainLooper()))
                .build()
            val native = MediaPlayer()
            playback = Playback(native, focus).also { active = it }
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                finish(ChatVoicePlayback.FAILED)
                return
            }
            native.setAudioAttributes(attrs)
            native.setOnPreparedListener {
                if (active === playback) {
                    if (!eligible()) stop()
                    else try {
                        if (speed != 1f) {
                            try {
                                // Prepared players retain this setting across pause/resume.
                                native.playbackParams = android.media.PlaybackParams()
                                    .allowDefaults().setPitch(1f).setSpeed(speed)
                            } catch (_: IllegalArgumentException) {
                                // A device decoder may support normal playback only.
                            }
                        }
                        native.start()
                        onState(ChatVoicePlayback.PLAYING)
                    } catch (_: IllegalStateException) {
                        finish(ChatVoicePlayback.FAILED)
                    }
                }
            }
            native.setOnCompletionListener { if (active === playback) stop() }
            native.setOnErrorListener { _, _, _ ->
                if (active === playback) finish(ChatVoicePlayback.FAILED)
                true
            }
            file.inputStream().use { native.setDataSource(it.fd) }
            native.prepareAsync()
            onState(ChatVoicePlayback.LOADING)
        } catch (_: Exception) {
            finish(ChatVoicePlayback.FAILED)
        }
    }

    fun pauseOrResume(resume: Boolean, eligible: () -> Boolean) {
        val playback = active ?: return
        if (!eligible()) return stop()
        try {
            if (resume) {
                if (manager?.requestAudioFocus(playback.focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    return finish(ChatVoicePlayback.FAILED)
                }
                playback.player.start()
                onState(ChatVoicePlayback.PLAYING)
            } else {
                playback.player.pause()
                manager?.abandonAudioFocusRequest(playback.focus)
                onState(ChatVoicePlayback.PAUSED)
            }
        } catch (_: RuntimeException) {
            finish(ChatVoicePlayback.FAILED)
        }
    }

    fun stop() = finish(ChatVoicePlayback.IDLE)

    private fun finish(next: ChatVoicePlayback) {
        val previous = active
        active = null
        if (previous != null) {
            runCatching { previous.player.release() }.getOrDefault(Unit)
            runCatching<Unit> { manager?.abandonAudioFocusRequest(previous.focus) }.getOrDefault(Unit)
        }
        onState(next)
    }

    private class Playback(val player: MediaPlayer, val focus: AudioFocusRequest)
}

/** Ordinary encrypted AAC files use the same private playback controls after authorized decryption. */
@Composable
internal fun ChatVoiceAttachmentPreview(file: File, foreground: Boolean, onLongPress: (() -> Unit)? = null) {
    val context = LocalContext.current
    var state by remember(file) { mutableStateOf(ChatVoicePlayback.IDLE) }
    val eligible by rememberUpdatedState(foreground)
    val player = remember(file) { ChatVoicePrivatePlayer(context) { state = it } }
    DisposableEffect(player) {
        onDispose { player.stop() }
    }
    LaunchedEffect(foreground) { if (!foreground) player.stop() }
    val showMenu = onLongPress?.let { open ->
        {
            if (state == ChatVoicePlayback.PLAYING || state == ChatVoicePlayback.LOADING) player.stop()
            open()
        }
    }
    Box(Modifier.fillMaxSize().previewMenu(file, showMenu), contentAlignment = Alignment.Center) {
        RinloVoicePlaybackControls(state, enabled = foreground) { player.toggle(file) { eligible } }
    }
}
