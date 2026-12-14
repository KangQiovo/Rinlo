package io.github.kangqiovo.rinlo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ComposeView
import kotlin.math.roundToInt

/**
 * Chromium draws directly into the Activity, outside the Compose graphics layers used by Miuix.
 * The transparent controls are the last child so a menu, IME or error sheet can cover the page.
 * A transparent Compose root can still consume DOWN. Exclude the page rectangle from chrome
 * hit testing so Android delivers the whole gesture to Chromium, including drags and pinch.
 */
internal class WebPreviewSurface(context: Context) : FrameLayout(context) {
    private val viewport = FrameLayout(context)
    val controls = ComposeView(context)
    private var covered = true
    private val chrome = object : FrameLayout(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && !covered && viewport.isShown &&
                event.x >= viewport.left && event.x < viewport.right &&
                event.y >= viewport.top && event.y < viewport.bottom) return false
            return super.dispatchTouchEvent(event)
        }
    }

    init {
        setBackgroundColor(Color.WHITE)
        addView(viewport, LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
        chrome.addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(chrome, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    @Composable
    fun PageSlot(occluded: Boolean) {
        SideEffect {
            covered = occluded
            viewport.importantForAccessibility = if (occluded) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        Spacer(Modifier.fillMaxSize().onGloballyPositioned { slot ->
            val origin = slot.positionInRoot()
            val left = origin.x.roundToInt()
            val top = origin.y.roundToInt()
            val params = viewport.layoutParams as LayoutParams
            if (params.width != slot.size.width || params.height != slot.size.height ||
                params.leftMargin != left || params.topMargin != top) {
                params.width = slot.size.width
                params.height = slot.size.height
                params.leftMargin = left
                params.topMargin = top
                viewport.layoutParams = params
            }
        })
    }

    fun attach(page: WebView) {
        check(viewport.childCount == 0)
        viewport.addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun detach(page: WebView) = viewport.removeView(page)

    fun showPage(show: Boolean) {
        // Do not expose or focus the document under the retry surface.
        viewport.visibility = if (show) View.VISIBLE else View.INVISIBLE
    }
}

/** A commit means Chromium has produced a frame. Wait until Android has drawn it, too. */
internal class PreviewWebView(context: Context) : WebView(context) {
    private var afterPaint: (() -> Unit)? = null

    init {
        isForceDarkAllowed = false
        setBackgroundColor(Color.WHITE)
        // Responsive pages keep device width. Legacy pages without a viewport tag should fit
        // the entire document for every UA, including Android phones.
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.isAlgorithmicDarkeningAllowed = false
    }

    fun afterNextPaint(action: () -> Unit) {
        afterPaint = action
        postInvalidateOnAnimation()
    }

    fun cancelPaint() {
        afterPaint = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0 || !isShown) return
        val painted = afterPaint ?: return
        afterPaint = null
        post { painted() }
    }
}
