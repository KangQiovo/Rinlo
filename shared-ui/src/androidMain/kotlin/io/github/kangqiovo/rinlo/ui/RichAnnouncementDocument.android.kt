package io.github.kangqiovo.rinlo.ui

import android.graphics.Color
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.viewinterop.AndroidView

// This viewer only receives a validated document. It has no app origin, session
// bridge, JavaScript, file access or network access. Links leave the viewer.
private fun documentPrefix(text: Int, link: Int, motion: Boolean): String {
    fun rgb(value: Int) = "#" + (value and 0xffffff).toString(16).padStart(6, '0')
    return """
        <!doctype html><meta charset="utf-8">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; base-uri 'none'; form-action 'none'; style-src 'unsafe-inline'; img-src data:">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
        body { margin: 6px 2px; color: ${rgb(text)}; line-height: 1.55; overflow-wrap: anywhere; }
        img { max-width: 100%; height: auto; }
        a { color: ${rgb(link)}; }
        pre { white-space: pre-wrap; }
        table { border-collapse: collapse; max-width: 100%; }
        th, td { padding: .35em .55em; border: 1px solid rgba(128,128,128,.5); }
        ${if (!motion) "*,*::before,*::after { animation: none !important; transition: none !important; }" else ""}
        </style>
    """.trimIndent()
}

@Composable
internal actual fun RichAnnouncementDocument(
    source: String, modifier: Modifier, onJump: (DocumentJump?) -> Unit, onFailed: () -> Unit,
) {
    val colors = LocalRinloColors.current
    val motion = pageMotionAllowed()
    val browser by rememberUpdatedState(LocalChatWebBrowser.current)
    val handler by rememberUpdatedState(LocalUriHandler.current)
    val navigation by rememberUpdatedState(onJump)
    val failed by rememberUpdatedState(onFailed)
    val text = colors.content.toArgb()
    val link = colors.primary.toArgb()
    key(source, text, link, motion) {
        AndroidView(modifier = modifier, factory = { context ->
            val host = FrameLayout(context)
            var direction: Boolean? = null
            fun updateArrow(view: WebView) {
                if (view.parent !== host || view.height == 0) return
                val up = when {
                    view.canScrollVertically(1) -> false
                    view.canScrollVertically(-1) -> true
                    else -> null
                }
                if (up == direction) return
                direction = up
                navigation(up?.let { DocumentJump(it) {
                    if (view.parent === host) {
                        if (it) view.pageUp(true) else view.pageDown(true)
                    }
                } })
            }
            fun fallback() {
                host.releaseDocument()
                host.post { failed() }
            }
            try {
                val view = WebView(context)
                host.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                view.setBackgroundColor(Color.TRANSPARENT)
                view.isSaveEnabled = false
                view.settings.apply {
                    javaScriptEnabled = false
                    domStorageEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    setSupportMultipleWindows(false)
                }
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url
                        if (!request.isForMainFrame || !request.hasGesture()) return true
                        if (url.toString().startsWith("about:blank#")) return false
                        if (url.scheme in setOf("http", "https") && !url.host.isNullOrBlank() &&
                            url.userInfo == null) {
                            val target = url.toString()
                            val app = browser
                            runCatching {
                                if (app == null) handler.openUri(target)
                                else if (app.allowed(target)) app.open(target)
                            }
                        }
                        return true
                    }
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        // Chromium represents loadDataWithBaseURL(null, ...) itself as a data:
                        // navigation. Only the validated document and its inline images are local.
                        val url = request.url
                        if (url.scheme == "data" && url.toString().startsWith(
                            if (request.isForMainFrame) "data:text/html" else "data:image/", ignoreCase = true,
                        )) return null
                        if (request.isForMainFrame && url.toString().substringBefore('#') == "about:blank") return null
                        return WebResourceResponse("text/plain", "UTF-8", null)
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) view.post { if (view.parent === host) fallback() }
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        if (view.parent !== host) return
                        view.post { updateArrow(view) }
                        // Chromium can commit the scroll extent after the host's last layout.
                        view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                if (view.parent === host) view.postOnAnimation { updateArrow(view) }
                            }
                        })
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        if (view.parent === host) fallback()
                        return true
                    }
                }
                view.setOnScrollChangeListener { _, _, _, _, _ -> updateArrow(view) }
                view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> view.post { updateArrow(view) } }
                view.loadDataWithBaseURL(null, documentPrefix(text, link, motion) + source.removePrefix("\uFEFF"),
                    "text/html", "UTF-8", null)
            } catch (_: RuntimeException) {
                // WebView can be disabled or updating. Keep the native close controls and text.
                fallback()
            }
            host
        }, onRelease = { host ->
            navigation(null)
            host.releaseDocument()
        })
    }
}

private fun FrameLayout.releaseDocument() {
    val web = getChildAt(0) as? WebView ?: return
    removeView(web)
    web.destroy()
}
