package io.github.kangqiovo.rinlo

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.github.kangqiovo.rinlo.ui.RinloAppearance
import io.github.kangqiovo.rinlo.ui.RinloTheme
import io.github.kangqiovo.rinlo.ui.miniCallSize
import kotlin.math.roundToInt

/**
 * A call-scoped, non-focusable window. No other application UI, receiver, or Activity is kept
 * alive by the overlay. Lack of permission leaves the foreground call and its notification intact.
 */
internal class RinloCallOverlay private constructor(
    private val context: Context,
    private val controller: RinloCallController,
    private val id: String,
    private val appearance: RinloAppearance,
) : SavedStateRegistryOwner {
    override val lifecycle = LifecycleRegistry(this)
    private val state = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = state.savedStateRegistry
    private val windows = checkNotNull(context.getSystemService(WindowManager::class.java))
    private val screen = checkNotNull(context.getSystemService(PowerManager::class.java))
    private val keyguard = checkNotNull(context.getSystemService(KeyguardManager::class.java))
    private var registered = false
    private var attached = false
    private val video = controller.state.value?.video == true
    private val position = if (video) MiniCallPosition.video(context) else MiniCallPosition.voice(external = true)
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        setFitInsetsTypes(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        title = "Rinlo"
    }
    private val root = ComposeView(context)
    // A rotation can change the display even if the overlay's own width and height stay fixed.
    private val windowEvents = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            root.post { move(Offset.Zero) }
        }
        override fun onLowMemory() = Unit
    }
    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            visibility(intent.action != Intent.ACTION_SCREEN_OFF)
        }
    }

    private fun visibility(allow: Boolean) {
        root.visibility = if (allow && screen.isInteractive && !keyguard.isKeyguardLocked &&
            controller.state.value?.let { it.id == id && it.canOverlay } == true &&
            Settings.canDrawOverlays(context)) View.VISIBLE else View.INVISIBLE
    }

    private fun place(delta: Offset = Offset.Zero) {
        val bounds = windows.currentWindowMetrics
        val density = context.resources.displayMetrics.density
        val bars = bounds.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val edge = (8 * density).roundToInt()
        val size = miniCallSize(video)
        val w = root.width.takeIf { it > 0 } ?: (size.width.value * density).roundToInt()
        val h = root.height.takeIf { it > 0 } ?: (size.height.value * density).roundToInt()
        val dx = (bounds.bounds.width() - bars.left - bars.right - w - 2 * edge).coerceAtLeast(0)
        val dy = (bounds.bounds.height() - bars.top - bars.bottom - h - 2 * edge).coerceAtLeast(0)
        if (delta != Offset.Zero) position.drag(delta, dx, dy)
        val offset = position.offset(dx, dy)
        val x = edge + offset.x
        val y = edge + offset.y
        if (params.x == x && params.y == y) return
        params.x = x
        params.y = y
        if (attached) windows.updateViewLayout(root, params)
    }

    private fun move(offset: Offset) {
        if (attached) runCatching { place(offset) }.onFailure { close() }
    }

    private fun attach() {
        state.performAttach()
        state.performRestore(null)
        lifecycle.currentState = Lifecycle.State.CREATED
        root.setViewTreeLifecycleOwner(this)
        root.setViewTreeSavedStateRegistryOwner(this)
        root.setContent {
            val ui = controller.state.collectAsState().value
            if (ui != null && ui.id == id && ui.canOverlay) {
                RinloTheme(appearance) {
                    MiniSurface(ui, external = true, onExpand = { controller.restoreFromOverlay(id) },
                        position = position, move = ::move)
                }
            }
        }
        context.registerReceiver(screenEvents, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, Context.RECEIVER_NOT_EXPORTED)
        registered = true
        context.registerComponentCallbacks(windowEvents)
        visibility(true)
        place()
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> move(Offset.Zero) }
        windows.addView(root, params)
        attached = true
        lifecycle.currentState = Lifecycle.State.RESUMED
    }

    fun close() {
        if (registered) {
            runCatching { context.unregisterReceiver(screenEvents) }
            runCatching { context.unregisterComponentCallbacks(windowEvents) }
        }
        registered = false
        if (attached) runCatching { windows.removeViewImmediate(root) }
        attached = false
        root.disposeComposition()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED)) lifecycle.currentState = Lifecycle.State.DESTROYED
    }

    companion object {
        fun open(app: Context, controller: RinloCallController, id: String, appearance: RinloAppearance): RinloCallOverlay? =
            runCatching {
                if (controller.state.value?.let { it.id == id && it.canOverlay } != true ||
                    !Settings.canDrawOverlays(app)) return null
                val display = app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
                val window = app.createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                val overlay = RinloCallOverlay(window, controller, id, appearance)
                try {
                    overlay.attach()
                    overlay
                } catch (error: RuntimeException) {
                    overlay.close()
                    null
                }
            }.getOrNull()
    }
}
