package io.github.kangqiovo.rinlo.session

import android.Manifest
import android.app.LocaleManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import de.connect2x.lognity.api.backend.Backend
import de.connect2x.lognity.api.logger.NoopLogger
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Request

// The monitor receives a start and a Boolean outcome only. Nothing from the request,
// its URL, the response, or the exception is retained or passed across this boundary.
private val networkSample = AtomicReference<(() -> (Boolean) -> Unit)?>(null)

fun observeSessionNetwork(onStart: () -> (Boolean) -> Unit): AutoCloseable {
    networkSample.set(onStart)
    return AutoCloseable { networkSample.compareAndSet(onStart, null) }
}

internal fun sampleShortSessionRequest(method: String, path: String): Boolean = when (method) {
    "GET" -> path == "/_matrix/client/v3/account/whoami" || path == "/_matrix/client/v3/devices" ||
        path.startsWith("/_matrix/client/v3/profile/") || path == "/_rinlo/client/v1/moments/activity/count" ||
        path == "/_rinlo/client/v1/moments/activity" || path == "/_rinlo/client/v1/moments/feed"
    "POST" -> path == "/_rinlo/client/v1/moments/presence" || path == "/_rinlo/client/v1/moments/presence/lookup"
    "PUT" -> path.startsWith("/_matrix/client/v3/rooms/") && "/send/m.room.encrypted/" in path
    else -> false
}

internal fun isTransportFailure(error: Throwable): Boolean {
    var cause: Throwable? = error
    repeat(6) {
        val current = cause ?: return false
        when (current) {
            is java.util.concurrent.CancellationException, is javax.net.ssl.SSLException -> return false
            is java.net.SocketTimeoutException, is java.net.ConnectException, is java.net.UnknownHostException,
            is java.net.NoRouteToHostException -> return true
        }
        cause = current.cause
    }
    return false
}

// Diagnostics must never interfere with delivery, including when the UI is being torn down.
private fun ((Boolean) -> Unit)?.report(receivedHeaders: Boolean) {
    try { this?.invoke(receivedHeaders) } catch (_: RuntimeException) { }
}

internal fun checkedSessionEndpoint(value: String): Url {
    try {
        val uri = URI(value)
        require(value == value.trim() && value.none { it.isISOControl() })
        require(uri.scheme == "https" && !uri.host.isNullOrEmpty())
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")
        require(uri.port == -1 || uri.port in 1..65535)
        return Url(value)
    } catch (_: Exception) {
        throw MatrixSessionFailure(SessionStage.INPUT, SessionFailureReason.INVALID_INPUT)
    }
}

/** Only generic OS and hardware labels belong in the device-management display. */
internal fun androidSessionUserAgent(release: String, maker: String, model: String): String {
    fun label(value: String): String = value.asSequence().take(64)
        .map { if (it in ' '..'~' && it != ';' && it != '/') it else ' ' }
        .joinToString("").trim().replace(Regex("\\s+"), " ").ifEmpty { "unknown" }
    return "Rinlo Android; Android ${label(release)}; ${label(maker)}/${label(model)}"
}

private val sessionUserAgent by lazy { androidSessionUserAgent(Build.VERSION.RELEASE, Build.MANUFACTURER, Build.MODEL) }

internal fun HttpClientConfig<*>.sessionTransport() {
    followRedirects = false
    install(ForwardDispatchAuthorization)
    defaultRequest {
        if (!headers.contains(HttpHeaders.UserAgent)) headers.append(HttpHeaders.UserAgent, sessionUserAgent)
    }
}

/** Password login is an explicit user action; a 429 must not replay it after a long hidden wait. */
internal fun HttpClientConfig<*>.passwordLoginTransport() {
    sessionTransport()
    install(HttpRequestRetry) { maxRetries = 0 }
}

private val loginPaths = setOf(
    "/_rinlo/client/v1/login", "/_rinlo/client/v1/register",
    "/_matrix/client/v3/login", "/_matrix/client/v3/register",
    "/_rinlo/client/v1/trusted-device/login/begin", "/_rinlo/client/v1/trusted-device/login/grant",
    "/_rinlo/client/v1/password/recovery/start",
)

private const val LOGIN_VPN_HEADER = "X-Rinlo-Login-VPN"
private const val PUBLISH_POST_PATH = "/_rinlo/client/v1/moments/posts"
private const val PUBLISH_REGION_PATH = "/_rinlo/client/v1/moments/publish-region"
private const val HEARTBEAT_PATH = "/_rinlo/client/v1/moments/presence"
private const val APPROVALS_PATH = "/_rinlo/client/v1/trusted-device/session-pending"
private const val SYSTEM_LANGUAGE = "X-Rinlo-System-Language"

private fun loginRequest(method: String, path: String) = method == "POST" && path in loginPaths
private fun sampleVpnRoute(method: String, path: String) =
    loginRequest(method, path) || (method == "POST" && path == PUBLISH_POST_PATH) ||
        (method == "GET" && (path == PUBLISH_REGION_PATH || path == DIAGNOSTICS_PATH))

// LocaleManager ignores the app's own language override. No fallback to an account, SIM or UI locale.
internal fun Context.primarySystemLocale(): Locale? =
    getSystemService(LocaleManager::class.java)?.systemLocales?.get(0)

private fun Request.withoutSystemLanguage() =
    if (header(SYSTEM_LANGUAGE) == null) this else newBuilder().removeHeader(SYSTEM_LANGUAGE).build()

// These hints are for display only. Refresh after travel or a language change, never send a zone ID,
// full language tag, region, script or a list of the user's languages.
internal fun Request.withLoginZone(readLocale: () -> Locale? = { null }): Request {
    val path = url.encodedPath
    if (!sampleVpnRoute(method, path) && !(method == "POST" && path == HEARTBEAT_PATH) &&
        !(method == "GET" && path == APPROVALS_PATH)) return withoutSystemLanguage()
    val language = if (path != DIAGNOSTICS_PATH && url.isHttps && url.host == RINLO_SERVER_NAME && url.port == 443) {
        try {
            readLocale()?.toLanguageTag()?.substringBefore('-')?.takeIf { code ->
                code.length in 2..3 && code.all { it in 'a'..'z' } &&
                    code !in setOf("und", "mul", "mis", "zxx") && !(code.length == 3 && code in "qaa".."qtz")
            }
        } catch (_: RuntimeException) { null }
    } else null
    val zone = java.util.TimeZone.getDefault()
    val offset = zone.getOffset(System.currentTimeMillis()) / 60_000
    return newBuilder().apply {
        if (offset in -720..840) header("X-Rinlo-UTC-Offset-Minutes", offset.toString())
        if (language == null) removeHeader(SYSTEM_LANGUAGE) else header(SYSTEM_LANGUAGE, language)
        removeHeader("X-Rinlo-Time-Zone")
    }.build()
}

internal fun loginVpnHeader(method: String, path: String, read: () -> Boolean?): String? {
    if (!sampleVpnRoute(method, path)) return null
    if (path == PUBLISH_POST_PATH || path == PUBLISH_REGION_PATH || path == DIAGNOSTICS_PATH) {
        return "1".takeIf { read() == true }
    }
    return when (read()) { true -> "1"; false -> "0"; null -> null }
}

/** The Android network stays in a local OkHttp tag during connection setup. Only a bit goes on the wire. */
internal class LoginRoute(private val network: Any, private val vpn: Boolean) {
    fun confirmedAt(current: LoginRoute?): Boolean? =
        vpn.takeIf { current != null && current.network == network && current.vpn == vpn }
}

internal fun Request.captureLoginRoute(read: () -> LoginRoute?): Request {
    val before = if (sampleVpnRoute(method, url.encodedPath)) read() else null
    if (before == null && header(LOGIN_VPN_HEADER) == null && tag(LoginRoute::class.java) == null) return this
    return newBuilder().removeHeader(LOGIN_VPN_HEADER).tag(LoginRoute::class.java, before).build()
}

internal fun Request.confirmLoginRoute(read: () -> LoginRoute?): Request {
    val before = tag(LoginRoute::class.java) ?: return this
    val value = loginVpnHeader(method, url.encodedPath) { before.confirmedAt(read()) }
    return newBuilder().tag(LoginRoute::class.java, null).apply {
        if (value != null) header(LOGIN_VPN_HEADER, value)
    }.build()
}

/** Shared by login snapshots and live chat. Missing or contradictory capabilities are unknown. */
fun reportedLoginVpn(vpn: Boolean, nonVpn: Boolean): Boolean? = vpn.takeIf { vpn != nonVpn }

/** A suspended network or a captive portal is not evidence of the route carrying this request. */
fun NetworkCapabilities.supportsRinloTraffic(): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED) &&
        !hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)

/** A point-in-time report for this app's default route. No inference from a missing capability. */
private fun Context.loginRoute(): LoginRoute? {
    if (checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED) return null
    return try {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return null
        val network = manager.activeNetwork ?: return null
        val caps = manager.getNetworkCapabilities(network) ?: return null
        if (!caps.supportsRinloTraffic() || network != manager.activeNetwork) return null
        reportedLoginVpn(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))?.let { LoginRoute(network, it) }
    } catch (_: RuntimeException) { null }
}

internal fun sessionEngineFactory(context: Context): (Url) -> HttpClientEngine {
    val app = context.applicationContext
    return { strictSessionEngine(it, context = app) }
}

/** System trust and hostname verification are retained; no test CA is built into this factory. */
internal fun strictSessionEngine(
    endpoint: Url, events: okhttp3.EventListener = okhttp3.EventListener.NONE, context: Context? = null,
    addingAlias: Boolean = false,
): HttpClientEngine = OkHttp.create {
    val loginContext = context?.applicationContext?.takeIf { endpoint == Url(RINLO_SERVER_URL) }
    config {
        eventListener(events)
        followRedirects(false)
        followSslRedirects(false)
        cache(null)
        connectTimeout(15, TimeUnit.SECONDS)
        readTimeout(90, TimeUnit.SECONDS)
        // Also protects resume: stored authentication must never send to another origin.
        addInterceptor { chain ->
            requireSilentSdkLogging()
            val url = chain.request().url
            if (url.scheme != "https" || url.host != endpoint.host || url.port != endpoint.port) {
                throw IOException("Session transport rejected origin")
            }
            val original = chain.request().withLoginInstallation(addingAlias) {
                if (loginContext != null) loginInstallationMarker() else null
            }.captureLoginRoute { loginContext?.loginRoute() }
            val request = if (endpoint == Url(RINLO_SERVER_URL)) {
                original.withLoginZone { loginContext?.primarySystemLocale() }
            } else original.withoutSystemLanguage()
            val outgoing = if (request.header(HttpHeaders.UserAgent) != null) request else
                request.newBuilder().header(HttpHeaders.UserAgent, sessionUserAgent).build()
            val begin = networkSample.get()?.takeIf {
                loginContext != null && sampleShortSessionRequest(request.method, url.encodedPath)
            }
            val finish = try { begin?.invoke() } catch (_: RuntimeException) { null }
            try {
                // Stop timing on receipt of HTTP headers, including non-2xx statuses.
                chain.proceed(outgoing).also { finish.report(true) }
            } catch (error: IOException) {
                if (!chain.call().isCanceled() && isTransportFailure(error)) finish.report(false)
                throw error
            }
        }
        if (endpoint == Url(RINLO_SERVER_URL)) {
            addInterceptor { chain -> DebugChannelTransport.intercept(chain) }
        }
        // DNS, TLS or a retry can straddle a network change. Recheck just before each exchange.
        addNetworkInterceptor { chain ->
            chain.proceed(chain.request().confirmLoginRoute { loginContext?.loginRoute() })
        }
    }
}

/**
 * Lognity 2.2.0 defaults to its no-output backend. No logging backend is installed by Rinlo.
 * Fail closed if the application replaces it; changing defaults cannot mute already-created loggers.
 */
internal fun requireSilentSdkLogging() {
    if (Backend.createLogger(null) {} !== NoopLogger) {
        throw MatrixSessionFailure(SessionStage.LOGGING, SessionFailureReason.LOGGING_NOT_DISABLED)
    }
}
