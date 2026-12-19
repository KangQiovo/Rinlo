package io.github.kangqiovo.rinlo

import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Parcel
import android.os.Parcelable
import android.os.PowerManager
import android.os.RemoteException
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.ui.TopAnnouncementWindow
import io.github.kangqiovo.rinlo.ui.BrowserChoiceDialog
import io.github.kangqiovo.rinlo.ui.ChatWebBrowser
import io.github.kangqiovo.rinlo.ui.LocalChatWebBrowser
import io.github.kangqiovo.rinlo.ui.WebDestination
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.chat_web_failed
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Only MainActivity owns a login. A preview must never restore a second Matrix session. */
internal object AnnouncementWindows {
    val owner = MutableStateFlow<LoginViewModel?>(null)
    val secondaryVisible = MutableStateFlow(false)
}

private const val WATCH = 1
private const val UNWATCH = 2
private const val CLOSE = 3
private const val SHOW = 4
private const val TICK = 5

// Bind only while a secondary window is resumed. The native controls in the isolated
// browser processes receive presentation data, never the login, credentials or a JS bridge.
class AnnouncementWindowService : Service() {
    private val scope = MainScope()
    private val windows = mutableMapOf<IBinder, Messenger>()
    private var version = 0
    private var current: AnnouncementNotice? = null
    private val endpoint by lazy {
        Messenger(Handler(Looper.getMainLooper()) { message ->
            val client = message.replyTo ?: return@Handler true
            when (message.what) {
                WATCH -> {
                    windows[client.binder] = client
                    publish(client)
                }
                UNWATCH -> windows.remove(client.binder)
                CLOSE -> {
                    val owner = AnnouncementWindows.owner.value
                    val namespace = owner?.state?.value?.ownerNamespace
                    val visible = current
                    if (owner != null && namespace != null && visible != null && visible.canClose &&
                        message.arg1 == version && windows.containsKey(client.binder) &&
                        owner.ownsAnnouncement(namespace, visible)
                    ) owner.dismissAnnouncement(namespace, visible.announcement)
                }
            }
            AnnouncementWindows.secondaryVisible.value = windows.isNotEmpty()
            true
        })
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            AnnouncementWindows.owner.collectLatest { model ->
                display(null)
                if (model != null) {
                    combine(model.state, model.activeAnnouncement) { state, notice ->
                        notice?.takeIf { state.phase == LoginPhase.Ready && state.ownerNamespace != null }
                    }.collect { if (it !== current) display(it) }
                }
            }
        }
    }

    private fun display(notice: AnnouncementNotice?) {
        // Countdown ticks must not invalidate a close that is already in flight.
        val tick = current != null && notice != null && current?.announcement == notice.announcement &&
            current?.canClose == notice.canClose && current?.fullScreen == notice.fullScreen
        if (!tick) version++
        current = notice
        windows.values.toList().forEach { publish(it, tick) }
        AnnouncementWindows.secondaryVisible.value = windows.isNotEmpty()
    }

    private fun publish(client: Messenger, tick: Boolean = false) {
        val snapshot = current
        val frame = Message.obtain(null, SHOW, version, 0)
        val owner = AnnouncementWindows.owner.value
        val namespace = owner?.state?.value?.ownerNamespace
        if (owner != null && namespace != null && snapshot != null && owner.ownsAnnouncement(namespace, snapshot)) {
            if (tick) {
                frame.what = TICK
                frame.arg2 = snapshot.pageRemainingSeconds
            } else frame.data = snapshot.windowContent()
        }
        try {
            client.send(frame)
        } catch (_: RemoteException) {
            windows.remove(client.binder)
        }
    }

    override fun onBind(intent: Intent): IBinder = endpoint.binder

    override fun onUnbind(intent: Intent): Boolean {
        windows.clear()
        AnnouncementWindows.secondaryVisible.value = false
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

// writeBlob uses shared memory for large bodies. A UTF-8 article up to 1 MiB
// cannot safely travel as an inline UTF-16 String in a Binder transaction.
internal class WindowArticle(val text: String, val html: String?) : Parcelable {
    override fun describeContents() = Parcelable.CONTENTS_FILE_DESCRIPTOR
    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeBlob(text.encodeToByteArray())
        dest.writeBlob(html?.encodeToByteArray())
    }
    companion object CREATOR : Parcelable.Creator<WindowArticle> {
        override fun createFromParcel(source: Parcel) = WindowArticle(
            source.readBlob()?.decodeToString().orEmpty(), source.readBlob()?.decodeToString(),
        )
        override fun newArray(size: Int) = arrayOfNulls<WindowArticle>(size)
    }
}

internal fun AnnouncementNotice.windowContent() = Bundle().apply {
    putString("id", announcement.id)
    putLong("revision", announcement.revision)
    putString("title", announcement.title)
    putParcelable("article", WindowArticle(announcement.markdown, announcement.html))
    putLong("start", announcement.startAt)
    putLong("end", announcement.endAt)
    announcement.closeAfter?.let { putLong("closeAfter", it) }
    putBoolean("newYear", announcement.newYear2027)
    putString("newYearText", announcement.newYearText)
    putInt("seconds", announcement.newYearSeconds)
    putString("mode", announcement.displayMode)
    putInt("pageSeconds", announcement.pageSeconds)
    putInt("pageOpacity", announcement.pageOpacity)
    putInt("pageRemaining", pageRemainingSeconds)
    putBoolean("close", canClose)
    putBoolean("full", fullScreen)
}

internal fun Bundle.windowNotice(): AnnouncementNotice? {
    classLoader = WindowArticle::class.java.classLoader
    val id = getString("id") ?: return null
    val article = getParcelable("article", WindowArticle::class.java) ?: return null
    return AnnouncementNotice(
        ManagedAnnouncement(
            id, getLong("revision"), getString("title").orEmpty(), article.text,
            getLong("start"), getLong("end"), getLong("closeAfter").takeIf { containsKey("closeAfter") },
            article.html, getBoolean("newYear"),
            newYearSeconds = getInt("seconds", 20),
            newYearText = getString("newYearText") ?: io.github.kangqiovo.rinlo.session.DefaultFireworkText,
            displayMode = if (getString("mode") == "page") "page" else "dialog",
            pageSeconds = getInt("pageSeconds", 15).coerceIn(1, 300),
            pageOpacity = getInt("pageOpacity", 100).coerceIn(10, 100),
        ),
        getBoolean("close"), getBoolean("full"), getInt("pageRemaining").coerceIn(0, 300),
    )
}

private class WindowConnection(private val context: Context) : ServiceConnection {
    var notice by mutableStateOf<AnnouncementNotice?>(null)
        private set
    private var version = 0
    private var remote: Messenger? = null
    private var bound = false
    private val incoming = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (bound && remote != null && unlocked()) {
            if (message.what == SHOW) {
                version = message.arg1
                notice = message.peekData()?.windowNotice()
            } else if (message.what == TICK && version == message.arg1) {
                notice = notice?.copy(pageRemainingSeconds = message.arg2.coerceIn(0, 300))
            }
        }
        true
    })

    private fun unlocked(): Boolean {
        val lock = context.getSystemService(KeyguardManager::class.java) ?: return false
        return !lock.isDeviceLocked && !lock.isKeyguardLocked &&
            context.getSystemService(PowerManager::class.java)?.isInteractive == true
    }

    fun start() {
        if (bound || !unlocked()) return
        bound = context.bindService(
            Intent(context, AnnouncementWindowService::class.java), this, Context.BIND_AUTO_CREATE,
        )
    }

    fun stop() {
        if (bound) {
            bound = false
            send(UNWATCH)
            context.unbindService(this)
        }
        clear()
    }

    fun dismiss(expected: AnnouncementNotice) {
        if (notice?.announcement == expected.announcement && notice?.canClose == true && unlocked()) send(CLOSE)
    }

    private fun send(action: Int) {
        try {
            remote?.send(Message.obtain(null, action, version, 0).apply { replyTo = incoming })
        } catch (_: RemoteException) {
            clear()
        }
    }

    private fun clear() {
        remote = null
        version = 0
        notice = null
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (!bound) return
        remote = Messenger(service)
        send(WATCH)
    }

    override fun onServiceDisconnected(name: ComponentName) = clear()
}

@Composable
internal fun SecondaryAnnouncementWindow(destination: WebDestination, canShowDocument: Boolean = true) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = remember(context, lifecycle) { WindowConnection(context) }
    DisposableEffect(window) {
        val lockEvents = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) window.stop()
                else if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) window.start()
            }
        }
        context.registerReceiver(lockEvents, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
        }, Context.RECEIVER_NOT_EXPORTED)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> window.start()
                Lifecycle.Event.ON_PAUSE -> window.stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            context.unregisterReceiver(lockEvents)
            lifecycle.removeObserver(observer)
            window.stop()
        }
    }
    window.notice?.let { item ->
        val notice = if (canShowDocument) item else item.copy(announcement = item.announcement.copy(html = null))
        RoutedAnnouncementWindow(notice, destination) { window.dismiss(item) }
    }
}

/** Present the choice above the notice, including when it covers a secondary activity.
 * An internal link must not open another copy of a still-locked notice over the destination. */
@Composable
internal fun RoutedAnnouncementWindow(item: AnnouncementNotice, destination: WebDestination, onClose: () -> Unit) {
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val close by rememberUpdatedState(onClose)
    val choice = remember(item.announcement.id, item.announcement.revision, item.canClose) { WebPageChoice() }
    val error = stringResource(Res.string.chat_web_failed)
    val browser = remember(choice, destination, activity, lifecycle, error) {
        ChatWebBrowser(allowed = { messageWebPage(it) != null }) { url ->
            val host = messageWebPage(url)?.host
            if (host != null && activity != null) {
                choice.request(destination, host, false) { internal ->
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        if (activity.openMessagePage(url, internal)) {
                            if (item.canClose) close()
                        } else Toast.makeText(activity, error, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalChatWebBrowser provides browser) {
        TopAnnouncementWindow(item.announcement, item.canClose, item.fullScreen, item.pageRemainingSeconds, onClose)
        choice.pending?.let { request ->
            BrowserChoiceDialog(request.host, false, { choice.resolve(request, null) }) { choice.resolve(request, it) }
        }
    }
}
