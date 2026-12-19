package io.github.kangqiovo.rinlo

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.key
import androidx.lifecycle.lifecycleScope
import io.github.kangqiovo.rinlo.ui.CallAction
import io.github.kangqiovo.rinlo.ui.RinloCallPage
import io.github.kangqiovo.rinlo.ui.RinloNavigationStyle
import io.github.kangqiovo.rinlo.ui.RinloTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A private, notification-only task. MainActivity and chat content stay behind the keyguard. */
class RinloIncomingCallActivity : ComponentActivity() {
    private var visible: IncomingAlert? = null
    private var expiry: Job? = null
    private var resolving = false
    private var answerOnFocus = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!show(intent, savedInstanceState == null)) return
        lifecycleScope.launch {
            IncomingAlert.changes.collect {
                val alert = visible ?: return@collect
                val next = alert.replacement()
                if (next != null && !isFinishing) {
                    // The display may already be on, so the system need not launch another
                    // full-screen intent. Replace the surface without carrying over a decision.
                    render(Intent(this@RinloIncomingCallActivity, RinloIncomingCallActivity::class.java)
                        .setIdentifier(next.key).setAction(ShowCall), next, false)
                } else if (IncomingAlert.pending(applicationContext, alert.key) == null) finish()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent, true)
    }

    private fun show(request: Intent?, allowAction: Boolean): Boolean {
        val alert = request?.identifier?.let { IncomingAlert.pending(applicationContext, it) }
        if (request == null || alert == null || request.action !in setOf(ShowCall, AnswerCall, DeclineCall)) {
            if (visible == null) finish()
            return false
        }
        if (request.action != ShowCall || visible?.key != alert.key) render(request, alert, allowAction)
        return true
    }

    private fun render(request: Intent, alert: IncomingAlert, allowAction: Boolean) {
        setIntent(request)
        visible = alert
        resolving = false
        answerOnFocus = allowAction && request.action == AnswerCall
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        expiry?.cancel()
        expiry = lifecycleScope.launch {
            delay((alert.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            if (visible === alert && alert.replacement() == null) finish()
        }
        if (allowAction && request.action == DeclineCall) {
            decline(alert)
            return
        }
        val appearance = AppearancePreferences(this).read()
        val title = getString(if (alert.video) R.string.rtc_video else R.string.rtc_voice)
        val status = getString(if (alert.video) R.string.rtc_ringing_video else R.string.rtc_ringing_voice)
        setContent {
            key(alert.key) {
                RinloTheme(appearance) {
                    RinloCallPage(
                        name = "Rinlo", peerId = alert.key, title = title, status = status,
                        glassEnabled = appearance.navigationStyle == RinloNavigationStyle.GLASS,
                        poorNetwork = false, remotePaused = false, ringing = true, ended = false,
                        interactive = true, video = alert.video, muted = false, speaker = false,
                        camera = false, switchable = false, preview = null, remote = null,
                        action = {
                            if (visible === alert) when (it) {
                                CallAction.ANSWER -> answer(alert)
                                CallAction.DECLINE -> decline(alert)
                                CallAction.MINIMIZE -> finish()
                                else -> Unit
                            }
                        },
                    )
                    SecondaryAnnouncementWindow(appearance.webDestination)
                }
            }
        }
        if (answerOnFocus && hasWindowFocus()) answer(alert)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && answerOnFocus) visible?.let(::answer)
    }

    private fun current(alert: IncomingAlert): Boolean {
        if (isFinishing || isDestroyed || visible !== alert) return false
        if (IncomingAlert.pending(applicationContext, alert.key) != null) return true
        if (alert.replacement() == null) finish()
        return false
    }

    private fun answer(alert: IncomingAlert) {
        answerOnFocus = false
        if (resolving || !current(alert)) return
        resolving = true
        val guard = getSystemService(KeyguardManager::class.java)
        if (guard?.isKeyguardLocked != true) return enterCall(alert)
        // Only the explicit answer action can ask for unlock. Timed-out and replaced
        // calls are rechecked after the system authentication UI returns.
        guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { enterCall(alert) }
            override fun onDismissError() { if (visible === alert) resolving = false }
            override fun onDismissCancelled() { if (visible === alert) resolving = false }
        })
    }

    private fun enterCall(alert: IncomingAlert) {
        if (!current(alert)) return
        val active = RinloCallService.active
        if (active != null && active.incomingKey != alert.key) return finish()
        try {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: RuntimeException) {
            resolving = false
            return
        }
        if (active == null) IncomingAlert.waitForController(alert) else active.answer()
        finish()
    }

    private fun decline(alert: IncomingAlert) {
        if (resolving || !current(alert)) return
        resolving = true
        val active = RinloCallService.active
        if (active != null) {
            if (active.incomingKey == alert.key) active.decline()
            finish()
            return
        }
        lifecycleScope.launch {
            try {
                alert.declineCold(applicationContext)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // If offline, still silence this invitation locally until its original expiry.
            }
            if (visible !== alert || isFinishing || isDestroyed) return@launch
            if (RinloCallService.active?.incomingKey == alert.key) RinloCallService.active?.decline()
            if (current(alert)) clearColdCall(applicationContext, alert.key)
            if (visible === alert && alert.replacement() == null) finish()
        }
    }
}
