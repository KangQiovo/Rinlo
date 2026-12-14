package io.github.kangqiovo.rinlo.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebMessagePort
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.github.kangqiovo.rinlo.session.SignupTurnstile
import io.github.kangqiovo.rinlo.session.SignupTurnstilePage
import io.github.kangqiovo.rinlo.session.SignupTurnstileResult
import io.github.kangqiovo.rinlo.session.SignupTurnstileResult.Error.Stage

@Composable
internal actual fun SignupTurnstileWidget(
    challenge: SignupTurnstile,
    compact: Boolean,
    dark: Boolean,
    modifier: Modifier,
    onReady: () -> Unit,
    onResult: (SignupTurnstileResult) -> Unit,
) {
    val ready by rememberUpdatedState(onReady)
    val finish by rememberUpdatedState(onResult)
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val page = SignupTurnstilePage(challenge, context.resources.configuration.locales[0], compact, dark)
            TurnstileContainer(context, page, { ready() }, { finish(it) })
        },
        onRelease = { it.release() },
    )
}

private class TurnstileContainer(
    context: Context,
    private val page: SignupTurnstilePage,
    private val ready: () -> Unit,
    private val finish: (SignupTurnstileResult) -> Unit,
) : FrameLayout(context) {
    private var browser: WebView? = null
    private var channel: WebMessagePort? = null
    private var ended = false

    init {
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        isSaveFromParentEnabled = false
        try {
            val view = WebView(context)
            browser = view
            configure(view)
            addView(view, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            view.loadUrl(page.page)
        } catch (_: RuntimeException) {
            post { fail() }
        } catch (_: LinkageError) {
            post { fail() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(view: WebView) {
        WebView.setWebContentsDebuggingEnabled(false)
        view.isSaveEnabled = false
        view.setBackgroundColor(Color.TRANSPARENT)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            allowContentAccess = false
            allowFileAccess = false
            safeBrowsingEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.setDownloadListener { _, _, _, _, _ -> fail() }
        view.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean = true
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame || !page.acceptsResource(request.url)

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                page.intercept(request)

            override fun onPageFinished(view: WebView, url: String) {
                if (view !== browser || channel != null || ended || url != page.page) return
                try {
                    channel = page.openChannel(view) { message ->
                        if (ended || view !== browser) return@openChannel
                        if (message == "ready") ready() else complete(page.result(message))
                    }
                } catch (_: RuntimeException) {
                    fail(Stage.Port)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail(Stage.Page, error.errorCode)
                else if (request.url.path == "/turnstile/v0/api.js") fail(Stage.Script, error.errorCode)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame || request.url.path == "/turnstile/v0/api.js") fail(Stage.Http, response.statusCode)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                fail(Stage.Renderer)
                release()
                return true
            }
        }
    }

    private fun fail(stage: Stage = Stage.Startup, code: Int = 0) = complete(SignupTurnstileResult.Error(stage, code))

    private fun complete(result: SignupTurnstileResult) {
        if (ended) return
        ended = true
        finish(result)
    }

    fun release() {
        ended = true
        channel?.let { runCatching { it.close() } }
        channel = null
        val view = browser ?: return
        browser = null
        removeView(view)
        view.destroy()
    }
}
