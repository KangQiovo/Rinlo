package io.github.kangqiovo.rinlo

import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class ModeStep { IDLE, ASK_CAMERA, WAIT_PEER, INVITED, ACCEPT_CAMERA, WAIT_START }

internal data class ModeUi(
    val ready: Boolean = false,
    val step: ModeStep = ModeStep.IDLE,
    val token: String = "",
    val failed: Boolean = false,
) {
    val permission get() = token.takeIf { step == ModeStep.ASK_CAMERA || step == ModeStep.ACCEPT_CAMERA }
}

/** One exchange per connected, authenticated WebRTC peer. All callbacks run on Main.
 * No new Matrix invite, audio renegotiation, or camera access from a remote request alone. */
internal class CallModeExchange(
    private val scope: CoroutineScope,
    private val canUpgrade: () -> Boolean,
    private val isVideo: () -> Boolean,
    private val send: (String) -> Boolean,
    private val setVideo: (Boolean) -> Boolean,
    private val publish: (ModeUi) -> Unit,
    private val timeoutMillis: Long = 25_000L,
) {
    private var timer: Job? = null
    private var state = ModeUi()
    private var closed = false
    private var startedToken: String? = null

    private fun show(next: ModeUi) {
        state = next
        publish(next)
    }

    fun ready(enabled: Boolean) {
        if (closed || state.ready == enabled) return
        timer?.cancel()
        show(ModeUi(ready = enabled))
    }

    private fun begin(step: ModeStep, token: String) {
        timer?.cancel()
        show(ModeUi(true, step, token))
        timer = scope.launch {
            delay(timeoutMillis)
            if (state.token == token) cancel(token, failed = true)
        }
    }

    fun toggle() {
        if (closed || !state.ready || state.step != ModeStep.IDLE) return
        if (isVideo()) {
            voice()
        } else if (canUpgrade()) {
            begin(ModeStep.ASK_CAMERA, UUID.randomUUID().toString())
        }
    }

    fun accept(token: String) {
        if (closed || state.step != ModeStep.INVITED || state.token != token) return
        if (!canUpgrade()) return cancel(token)
        show(state.copy(step = ModeStep.ACCEPT_CAMERA))
    }

    fun permission(token: String, allowed: Boolean) {
        if (closed || state.permission != token) return
        if (!allowed || !canUpgrade()) return cancel(token, failed = true)
        val asking = state.step == ModeStep.ASK_CAMERA
        show(state.copy(step = if (asking) ModeStep.WAIT_PEER else ModeStep.WAIT_START))
        if (!send((if (asking) "ask:" else "accept:") + token)) cancel(token, failed = true)
    }

    fun receive(line: String) {
        if (closed || !state.ready) return
        if (line == "voice") {
            startedToken = null
            reset()
            if (isVideo()) setVideo(false)
            return
        }
        val token = line.substringAfter(':', "")
        if (token.length != 36 || runCatching { UUID.fromString(token).toString() }.getOrNull() != token) return
        when (line.substringBefore(':')) {
            "ask" -> {
                if (token == state.token) return
                if (!canUpgrade() || isVideo() || state.step != ModeStep.IDLE) send("cancel:" + token)
                else begin(ModeStep.INVITED, token)
            }
            "cancel" -> when {
                state.token == token -> reset(failed = true)
                // The partner can background or time out just after sending accept, before our start.
                startedToken == token -> voice(failed = true)
            }
            "accept", "start" -> {
                val sender = line.startsWith("accept:")
                if (token != state.token ||
                    state.step != (if (sender) ModeStep.WAIT_PEER else ModeStep.WAIT_START)) return
                if (!canUpgrade()) return cancel(token, failed = true)
                if (sender && !send("start:" + token)) return cancel(token, failed = true)
                startedToken = token
                reset()
                if (!setVideo(true)) voice(failed = true)
            }
        }
    }

    fun cancel(token: String = state.token, failed: Boolean = false) {
        if (closed || token.isEmpty() || token != state.token) return
        val announce = state.step != ModeStep.ASK_CAMERA
        reset(failed)
        if (announce) send("cancel:" + token)
    }

    fun voice(failed: Boolean = false) {
        if (closed) return
        startedToken = null
        reset(failed)
        setVideo(false)
        send("voice")
    }

    private fun reset(failed: Boolean = false) {
        timer?.cancel()
        show(ModeUi(ready = state.ready, failed = failed))
        if (failed) timer = scope.launch {
            delay(3_000)
            if (state.failed) show(state.copy(failed = false))
        }
    }

    fun close() {
        closed = true
        timer?.cancel()
    }
}
