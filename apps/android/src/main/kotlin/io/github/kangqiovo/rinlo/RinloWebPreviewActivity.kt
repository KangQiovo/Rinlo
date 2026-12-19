package io.github.kangqiovo.rinlo

import android.annotation.SuppressLint
import android.app.Application
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.kangqiovo.rinlo.ui.BrowserAgent
import io.github.kangqiovo.rinlo.ui.ChatWebPreview
import io.github.kangqiovo.rinlo.ui.validCustomAgent
import io.github.kangqiovo.rinlo.ui.RinloNavigationStyle
import io.github.kangqiovo.rinlo.ui.RinloPrivacySettings
import io.github.kangqiovo.rinlo.ui.RinloTheme
import io.github.kangqiovo.rinlo.ui.rinloPageBackground
import java.io.DataInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.LocalResourceReader
import org.jetbrains.compose.resources.ResourceReader
import org.json.JSONObject

// The Compose resources ContentProvider only runs in the main process. Use this APK's own
// generated resources without creating any account, Firebase or chat providers here.
@OptIn(ExperimentalResourceApi::class)
private class PreviewResources(private val assets: AssetManager) : ResourceReader {
    override suspend fun read(path: String) = assets.open(path).use { it.readBytes() }
    override suspend fun readPart(path: String, offset: Long, size: Long): ByteArray =
        DataInputStream(assets.open(path)).use { input ->
            val start = Math.toIntExact(offset)
            check(input.skipBytes(start) == start)
            ByteArray(Math.toIntExact(size)).also { input.readFully(it) }
        }
    override fun getUri(path: String) = "file:///android_asset/$path"
}

/** Separate manifest entry, process and WebView data directory. Only the Harness starts sign-in. */
class RinloHarnessWebActivity : RinloWebPreviewActivity()

open class RinloWebPreviewActivity : ComponentActivity() {
    private val login get() = this is RinloHarnessWebActivity
    private lateinit var surface: WebPreviewSurface
    private var browser: PreviewWebView? = null
    private var compatibilityRendering by mutableStateOf(false)
    private var renderingChosen = false
    private var address by mutableStateOf("")
    private var loading by mutableStateOf(true)
    private var failed by mutableStateOf(false)
    private var selectedAgent by mutableStateOf(BrowserAgent.ANDROID_PHONE)
    private var customAgent by mutableStateOf("")
    private val agentSettings by lazy { BrowserAgentSettings(this, login) }
    private var systemAgent = ""
    private lateinit var currentPage: Uri
    private var diagnostic = false
    private var ready = false
    private var readable = false
    private var exchanging = false
    private var timeout: Job? = null
    private var loadId = 0L
    private var paintRequested = -1L
    private val navigation = BrowserNavigation()

    @OptIn(ExperimentalResourceApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val process = if (login) ":web_signin" else ":web_preview"
        val entry = intent.previewEntry(login)
        val page = if (login) entry else entry?.let(::securePreviewPage)
        if (entry == null || page == null || Application.getProcessName() != packageName + process) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setRecentsScreenshotEnabled(false)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        diagnostic = !login && intent.isDiagnosticPreview()
        selectedAgent = agentSettings.agent
        customAgent = agentSettings.custom
        setPage(page)
        val resources = PreviewResources(assets)
        val appearance = AppearancePreferences(this).read().copy(
            navigationStyle = RinloNavigationStyle.GLASS,
            privacy = RinloPrivacySettings(blockCapture = true, hideRecents = true),
        )
        // A managed document can arrive before the browser's first frame. Select
        // this process's profile before either viewer can initialize WebView.
        val canShowDocument = isolatedProfile
        surface = WebPreviewSurface(this)
        setContentView(surface)
        surface.controls.setContent {
            CompositionLocalProvider(LocalResourceReader provides resources) {
                RinloTheme(appearance) {
                    val lightToolbar = rinloPageBackground().luminance() > .5f
                    SideEffect {
                        WindowCompat.getInsetsController(window, window.decorView)
                            .isAppearanceLightStatusBars = lightToolbar
                    }
                    BackHandler { goBackOrClose() }
                    ChatWebPreview(
                        address = address, loading = loading, failed = failed,
                        login = login, upgraded = entry.scheme == "http", diagnostic = diagnostic,
                        selectedAgent = selectedAgent, customAgent = customAgent,
                        onBack = ::goBackOrClose, onRetry = ::refresh, onRefresh = ::refresh,
                        onOpenExternal = ::openExternal,
                        onNavigate = ::navigate, onAgent = ::chooseAgent,
                        compatibilityRendering = compatibilityRendering,
                        onToggleRendering = { renderingChosen = true; toggleRendering() },
                    ) { covered -> surface.PageSlot(covered) }
                    SecondaryAnnouncementWindow(appearance.webDestination, canShowDocument)
                }
            }
            // Paint the shell before paying WebView's cold start cost in this isolated process.
            LaunchedEffect(Unit) {
                withFrameNanos { }
                if (browser == null && !failed) openPage()
            }
        }
    }

    private fun setPage(page: Uri) {
        currentPage = page
        address = browserAddress(page, login)
    }

    private fun openExternal(): Boolean {
        if (exchanging) return true
        val page = intent.externalPreviewPage(login, currentPage) ?: return false
        if (!login) return openMessagePage(page.toString(), internalBrowser = false)
        // Hand the original authorization to the system browser. Only one client should consume it.
        if (!openHarnessPage(page, internalBrowser = false)) return false
        finish()
        return true
    }

    private fun goBackOrClose() {
        val view = browser
        navigation.reset()
        if (view != null && ready && view.canGoBack()) {
            failed = false
            // Back may only change a fragment or an SPA history entry. In that case there
            // is no main-frame load to wait for. onPageStarted handles real navigations.
            surface.showPage(true)
            view.goBack()
        } else finish()
    }

    private fun navigate(raw: String): Boolean {
        if (!diagnostic || login) return false
        val page = diagnosticAddress(raw) ?: return false
        setPage(page)
        loadCurrent()
        return true
    }

    private fun toggleRendering() {
        if (exchanging) return
        compatibilityRendering = !compatibilityRendering
        val view = browser
        if (view == null || failed) {
            openPage(continueVisit = ready)
            return
        }
        // Switch compositors in place. Do not replay a sign-in POST or lose the page's form state.
        view.setLayerType(if (compatibilityRendering) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_NONE, null)
        view.postInvalidateOnAnimation()
        if (loading && paintRequested == loadId) {
            paintRequested = -1L
            view.url?.let { committed(view, it) }
        }
    }

    private fun chooseAgent(agent: BrowserAgent, custom: String) {
        if (agent == BrowserAgent.CUSTOM && !validCustomAgent(custom)) return
        val nextCustom = if (agent == BrowserAgent.CUSTOM) custom.trim() else customAgent
        if (exchanging) return
        if (selectedAgent == agent && customAgent == nextCustom) {
            if (failed) refresh()
            return
        }
        selectedAgent = agent
        customAgent = nextCustom
        agentSettings.save(agent, nextCustom)
        // A UA write on a live WebView can implicitly reload it and race the explicit load.
        // Give the selected agent a fresh renderer while preserving this visit's first-party session.
        openPage(continueVisit = ready)
    }

    private fun handleGrant(raw: String, method: String): Boolean {
        if (!login || method != "GET" || harnessCallback(raw) == null ||
            !allowedPreviewRequest(currentPage.toString(), login = true, mainFrame = true)) return false
        if (exchanging) return true
        val entry = intent.previewEntry(login = true) ?: return true
        exchanging = true
        timeout?.cancel()
        loading = true
        lifecycleScope.launch {
            val client = RinloHarnessClient(applicationContext)
            val accepted = try {
                client.call(JSONObject().put("op", HARNESS_BROWSER_RESULT)
                    .put("entry", entry.toString()).put("result", raw)).optBoolean("accepted")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            } finally {
                client.close()
            }
            exchanging = false
            if (accepted) finish() else showFailure()
        }
        return true
    }

    private fun refresh() {
        if (exchanging) return
        val view = browser
        if (failed || view == null || !ready) {
            loadCurrent()
            return
        }
        navigation.reset()
        startLoading()
        view.reload()
    }

    private fun loadCurrent() {
        navigation.reset()
        val view = browser
        if (view == null || (!ready && failed)) {
            openPage()
        } else if (ready) {
            failed = false
            startLoading()
            view.loadUrl(currentPage.toString())
        }
    }

    private fun openPage(continueVisit: Boolean = false) {
        disposeBrowser(keepSession = continueVisit)
        failed = false
        startLoading()
        try {
            check(isolatedProfile)
            configureProvider()
            val view = PreviewWebView(this)
            browser = view
            systemAgent = view.settings.userAgentString
            view.configurePreview()
            if (compatibilityRendering) view.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            surface.attach(view)
            // Scrub interrupted sessions once. Refresh and UA switches stay in the
            // current session and must not discard the site's redirect cookies.
            if (continueVisit) {
                ready = true
                loadCurrent()
                return
            }
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies {
                if (browser === view && !failed && !isFinishing && !isDestroyed) {
                    ready = true
                    loadCurrent()
                }
            }
        } catch (_: Exception) {
            showFailure()
        }
    }

    private fun startLoading() {
        loadId++
        browser?.cancelPaint()
        surface.showPage(true)
        loading = true
        timeout?.cancel()
        timeout = lifecycleScope.launch {
            // Switching to the authenticator can suspend Chromium before its first frame.
            // Only time out while the user is actually looking at this screen.
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(if (login) 25_000L else 18_000L)
                if (loading && !exchanging) showFailure()
            }
        }
    }

    private fun committed(view: WebView, url: String) {
        val page = browser ?: return
        if (page !== view || failed || exchanging || !loading || paintRequested == loadId) return
        val active = page.url ?: return
        if (active != url && !sameBrowserDocument(Uri.parse(active), Uri.parse(url))) return
        val serial = loadId
        paintRequested = serial
        fun current() = browser === page && serial == loadId && loading &&
            !failed && !exchanging && !isFinishing && !isDestroyed
        fun awaitDraw() {
            if (!current()) return
            page.afterNextPaint {
                if (!current()) return@afterNextPaint
                if (page.contentHeight <= 0) {
                    page.postDelayed({ awaitDraw() }, 180L)
                    return@afterNextPaint
                }
                readable = true
                timeout?.cancel()
                loading = false
            }
        }
        // onPageFinished alone can arrive before Chromium supplies any pixels. A compositor
        // callback from an old redirect or UA must never clear the current document's timer.
        if (compatibilityRendering) {
            awaitDraw()
        } else {
            page.postVisualStateCallback(serial, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) = awaitDraw()
            })
            // A few providers report a commit but never draw into a hardware surface.
            // Make one in-place attempt before the full timeout, without replaying login.
            page.postDelayed({
                if (current() && !renderingChosen && !compatibilityRendering &&
                    lifecycle.currentState == Lifecycle.State.RESUMED && page.isShown) toggleRendering()
            }, 2_500L)
        }
    }

    private fun showFailure() {
        if (failed) return
        timeout?.cancel()
        loading = false
        failed = true
        surface.showPage(false)
        browser?.cancelPaint()
        browser?.stopLoading()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun WebView.configurePreview() {
        settings.apply {
            // Login and modern sites run their own scripts. There is no bridge to the app.
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            allowContentAccess = false
            allowFileAccess = false
            domStorageEnabled = true
            setGeolocationEnabled(false)
            safeBrowsingEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = if (login) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            userAgentString = browserAgentString(selectedAgent, systemAgent, customAgent)
            setSupportMultipleWindows(false)
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        setDownloadListener { _, _, _, _, _ -> if (browser === this && !readable) showFailure() }
        webChromeClient = object : WebChromeClient() {
            // Do not propagate script diagnostics (including query parameters) to logcat.
            override fun onConsoleMessage(consoleMessage: ConsoleMessage) = true
        }
        webViewClient = object : WebViewClient() {
            private fun allowed(request: WebResourceRequest) =
                allowedPreviewRequest(request.url.toString(), login, request.isForMainFrame)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (browser !== view || failed || exchanging) return true
                if (request.isForMainFrame && handleGrant(request.url.toString(), request.method)) return true
                if (request.isForMainFrame && request.hasGesture()) navigation.reset()
                if (allowed(request)) return false
                // A refused app link or unsupported identity provider must not hide a usable login form.
                if (request.isForMainFrame && !readable) showFailure()
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (allowed(request)) return null
                // Some providers report a redirect only to the interceptor, before rejecting cleartext.
                // Never send the request from Chromium. Recheck the active owner on the main thread.
                if (login && request.isForMainFrame && request.method == "GET") {
                    val raw = request.url.toString()
                    if (harnessCallback(raw) != null) view.post {
                        if (browser === view && !isFinishing && !isDestroyed) handleGrant(raw, "GET")
                    }
                }
                return WebResourceResponse("text/plain", "UTF-8", null)
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (browser !== view || failed || exchanging) return
                if (!allowedPreviewRequest(url, login, mainFrame = true)) {
                    // A GET callback is handled by the request hooks, never by the URL-only callback.
                    if (login && harnessCallback(url) != null) return
                    showFailure()
                    return
                }
                val page = Uri.parse(url)
                if (!navigation.allow(page)) {
                    showFailure()
                    return
                }
                setPage(page)
                startLoading()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (browser === view && !failed && view.url == url &&
                    allowedPreviewRequest(url, login, mainFrame = true)) setPage(Uri.parse(url))
            }

            // Analytics, ads or a slow image must not hold the loading UI over a readable page.
            override fun onPageCommitVisible(view: WebView, url: String) = committed(view, url)
            override fun onPageFinished(view: WebView, url: String) = committed(view, url)

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (browser === view && request.isForMainFrame && handleGrant(request.url.toString(), request.method)) return
                if (browser === view && !exchanging && request.isForMainFrame &&
                    sameBrowserDocument(currentPage, request.url)) showFailure()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                // Keep the site's own verification challenge visible on protected HTTPS pages.
                if (errorResponse.statusCode in setOf(401, 403, 429) &&
                    errorResponse.mimeType?.startsWith("text/html", ignoreCase = true) == true) return
                if (browser === view && !exchanging && request.isForMainFrame &&
                    sameBrowserDocument(currentPage, request.url)) showFailure()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (browser === view) {
                    disposeBrowser(rendererGone = true)
                    showFailure()
                }
                return true
            }
        }
    }

    override fun onPause() {
        browser?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        browser?.onResume()
        browser?.postInvalidateOnAnimation()
    }

    private fun disposeBrowser(rendererGone: Boolean = false, keepSession: Boolean = false) {
        timeout?.cancel()
        val view = browser ?: return
        browser = null
        ready = false
        readable = false
        view.cancelPaint()
        surface.detach(view)
        if (!rendererGone) {
            view.stopLoading()
            view.clearHistory()
            view.clearFormData()
            if (!keepSession) view.clearCache(true)
        }
        view.destroy()
        if (keepSession) return
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().removeAllCookies(null)
    }

    override fun onDestroy() {
        disposeBrowser()
        super.onDestroy()
    }

    private companion object {
        val isolatedProfile by lazy {
            runCatching {
                val login = Application.getProcessName().endsWith(":web_signin")
                WebView.setDataDirectorySuffix(if (login) "rinlo-web-signin" else "rinlo-web-preview")
            }.isSuccess
        }

        // Directory selection happens once per process. A transient provider startup error
        // must still be retryable without killing the app or falling back to a shared store.
        fun configureProvider() {
            WebView.setWebContentsDebuggingEnabled(false)
            // Third-party cookies stay disabled, with separate sign-in and preview stores.
            CookieManager.getInstance().setAcceptCookie(true)
            ServiceWorkerController.getInstance().serviceWorkerWebSettings.apply {
                allowContentAccess = false
                allowFileAccess = false
                blockNetworkLoads = true
            }
        }
    }
}
