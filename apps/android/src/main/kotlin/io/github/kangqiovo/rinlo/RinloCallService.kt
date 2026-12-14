package io.github.kangqiovo.rinlo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.IBinder
import android.os.SystemClock
import io.github.kangqiovo.rinlo.ui.CallAudioState
import java.util.UUID

/** One unguessable notification identity per call. No signalling data travels through Android intents. */
internal class CallForeground(
    private val app: Context,
    video: Boolean,
    val answer: () -> Unit,
    val stop: () -> Unit,
    val fail: () -> Unit,
    val ready: () -> Unit,
    routeChanged: (CallAudioState) -> Unit,
    val restore: () -> Unit = {},
    val decline: () -> Unit = stop,
    private val privateDetails: () -> Boolean = { false },
) {
    var video = video
        private set
    var service: RinloCallService? = null

    fun changeVideo(enabled: Boolean, since: Long): Boolean {
        if (enabled == video) return true
        val host = service ?: return false
        video = enabled
        return try {
            host.refreshTypes(this, since)
            true
        } catch (_: RuntimeException) {
            if (enabled) video = false else connected(since)
            false
        }
    }

    val token = UUID.randomUUID().toString()
    var displayName: String = ""
    private val notifications = checkNotNull(app.getSystemService(NotificationManager::class.java))
    private val audio = checkNotNull(app.getSystemService(AudioManager::class.java))
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS && RinloCallService.active === this) stop()
        }.build()
    val outputs = CallAudioRouter(app) { state ->
        if (RinloCallService.active === this) routeChanged(state)
    }
    private var previousMode: Int? = null
    private var hasFocus = false
    private var launched = false
    private val incomingId = token.hashCode()
    private var ringingOpen: PendingIntent? = null
    var incomingKey: String? = null
        private set
    // A video room can be joined with the camera off. Camera foreground type still follows capture.
    var roomVideo: Boolean? = null
    private val title get() = app.getString(if (roomVideo ?: video) R.string.rtc_video else R.string.rtc_voice)

    private inline fun bestEffort(action: () -> Unit) {
        try {
            action()
        } catch (_: RuntimeException) {
            // A revoked notification permission or a disconnected headset must not prevent teardown.
        }
    }

    fun ring(
        owner: String, room: String, invitation: RinloCallSignal, remaining: Long, groupTarget: String? = null,
        ownId: String = owner,
    ) {
        if (!app.cachedMemberFeatures(ownId).canCall) return stop()
        RinloCallService.active = this
        val key = incomingAlertKey(owner, room, invitation)
        incomingKey = key
        // Cold start may already have shown the invitation. Honor only the same
        // encrypted invite and never apply a previous tap to another caller.
        if (IncomingAlert.declined(app, key)) return decline()
        if (IncomingAlert.takeAnswer(key)) return answer()
        bestEffort {
            val open = openIntent("show")
            ringingOpen = open
            IncomingAlert(key, invitation.video, SystemClock.elapsedRealtime() + remaining,
                groupTarget = groupTarget, alternateGroupKey = groupTarget?.let {
                    incomingAlertKey(owner, room, invitation.copy(video = !invitation.video))
                })
                .post(app, owner, displayName.takeUnless { privateDetails() }, open, incomingId, "rtc", ownId = ownId)
        }
    }

    fun stopRing() {
        incomingKey = null
        // The unlocked notification body can enter MainActivity directly. Invalidate
        // its handle before Android removes the row. An ongoing call gets a fresh one.
        ringingOpen?.let { open -> bestEffort { open.cancel() } }
        ringingOpen = null
        bestEffort { notifications.cancel("rtc", incomingId) }
        IncomingAlert.changed()
    }

    fun begin(): Boolean {
        stopRing()
        RinloCallService.active = this
        launched = runCatching {
            app.startForegroundService(Intent(app, RinloCallService::class.java)
                .setAction(START).setIdentifier(token)) != null
        }.getOrDefault(false)
        return launched
    }

    fun startAudio() {
        hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        check(hasFocus)
        previousMode = audio.mode
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        outputs.start(video)
    }

    fun connected(since: Long) = bestEffort {
        if (launched && RinloCallService.active === this) notifications.notify(ONGOING_ID, ongoing(since))
    }

    fun ongoing(since: Long = 0L): Notification {
        val connected = since > 0L
        val id = "rinlo.calls.ongoing"
        notifications.createNotificationChannel(NotificationChannel(id, app.getString(R.string.rtc_active_channel),
            NotificationManager.IMPORTANCE_LOW))
        return builder(id).setOngoing(true).setOnlyAlertOnce(true)
            .apply { if (connected) setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - since)) }
            .setShowWhen(connected).setUsesChronometer(connected)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setStyle(Notification.CallStyle.forOngoingCall(person(), endIntent()).setIsVideo(roomVideo ?: video)).build()
    }

    fun finish() {
        if (RinloCallService.active === this) RinloCallService.active = null
        stopRing()
        if (launched) bestEffort { app.stopService(Intent(app, RinloCallService::class.java)) }
        if (hasFocus) bestEffort { audio.abandonAudioFocusRequest(focus) }
        previousMode?.let { mode ->
            outputs.close()
            bestEffort { if (audio.mode == AudioManager.MODE_IN_COMMUNICATION) audio.mode = mode }
        }
    }

    private fun builder(id: String) = Notification.Builder(app, id)
        .setSmallIcon(R.drawable.ic_rinlo_notice)
        .setContentIntent(openIntent("show"))
        .setContentTitle(title)
        .setPublicVersion(Notification.Builder(app, id)
            .setSmallIcon(R.drawable.ic_rinlo_notice).setContentTitle("Rinlo").setContentText(title)
            .setCategory(Notification.CATEGORY_CALL).setVisibility(Notification.VISIBILITY_PUBLIC).build())
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setCategory(Notification.CATEGORY_CALL)

    private fun person() = Person.Builder()
        .setName(displayName.takeUnless { privateDetails() || it.isBlank() } ?: "Rinlo ｜ $title").build()

    fun bringToFront() {
        if (RinloCallService.active === this) {
            restore()
            runCatching {
                app.startActivity(Intent(app, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
    }

    private fun openIntent(action: String) = PendingIntent.getActivity(app, 0,
        Intent(app, MainActivity::class.java).setAction(CALL_ACTION + action)
            .setIdentifier(token).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE)

    private fun endIntent(action: String = STOP) = PendingIntent.getService(app, 0, Intent(app, RinloCallService::class.java)
        .setAction(action).setIdentifier(token), PendingIntent.FLAG_IMMUTABLE)
}

internal class RinloCallService : Service() {
    private var request: CallForeground? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val call = active?.takeIf { !DebugServices.blocked && it.token == intent?.identifier }
        if (call == null || intent?.action != START) {
            // A delayed decline belongs to the ringing state, never to a connected call.
            when (intent?.action) {
                DECLINE -> call?.decline()
                STOP -> call?.stop()
            }
            if (request == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (call === request) return START_NOT_STICKY
        request = call
        try {
            refreshTypes(call, 0L)
            call.service = this
            call.startAudio()
            call.ready()
        } catch (_: RuntimeException) {
            call.fail()
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    fun refreshTypes(call: CallForeground, since: Long) {
        check(active === call && request === call)
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
            (if (call.video) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0)
        startForeground(ONGOING_ID, call.ongoing(since), types)
    }

    override fun onDestroy() {
        request?.service = null
        request?.takeIf { it === active }?.fail()
        request = null
        super.onDestroy()
    }

    companion object {
        internal var active: CallForeground? = null

        fun handleIntent(intent: Intent?) {
            val call = active?.takeIf { !DebugServices.blocked && it.token == intent?.identifier } ?: return
            when (intent?.action) {
                CALL_ACTION + "answer" -> call.answer()
                CALL_ACTION + "show" -> call.restore()
            }
        }
    }
}

private const val CALL_ACTION = "io.github.kangqiovo.rinlo.CALL."
private const val ONGOING_ID = 0x19CA1
private const val START = CALL_ACTION + "start"
private const val STOP = CALL_ACTION + "stop"
private const val DECLINE = CALL_ACTION + "decline"
