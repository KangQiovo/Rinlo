package io.github.kangqiovo.rinlo

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import org.json.JSONObject

internal const val HARNESS_BROWSER_RESULT = "browser-result"

private val callbackAuthority = Regex("127[.]0[.]0[.]1:[1-9][0-9]{3,4}")

/** Harness registers one ephemeral loopback GET. Never navigate WebView to an HTTP or local origin. */
internal fun harnessCallback(raw: String): Uri? {
    if (raw.length !in 1..8192 || !raw.startsWith("http://127.0.0.1:") || raw.any { it !in '!'..'~' }) return null
    val url = runCatching { URI(raw) }.getOrNull() ?: return null
    if (!callbackAuthority.matches(url.rawAuthority.orEmpty()) || url.port !in 1024..65535 ||
        url.rawPath != "/oauth/callback" || url.rawFragment != null) return null
    val query = url.rawQuery ?: return null
    val uri = Uri.parse(raw)
    if (uri.queryParameterNames != setOf("code", "state") || query.count { it == '&' } != 1) return null
    for (key in listOf("code", "state")) {
        val value = uri.getQueryParameters(key).singleOrNull() ?: return null
        if (value.isBlank() || value.any { it !in '!'..'~' }) return null
    }
    return uri
}

/**
 * The digest-verified, separately downloaded Node runtime listens on a random port. Pin a duplicate of its
 * own socket while delivering the callback. No other process's descriptors or ports are queried.
 */
private fun ownListener(target: InetSocketAddress): ParcelFileDescriptor? {
    val directory = File("/proc/self/fd")
    for (name in directory.list().orEmpty()) {
        val fd = name.toIntOrNull() ?: continue
        val link = runCatching { Os.readlink(File(directory, name).path) }.getOrNull() ?: continue
        if (!link.startsWith("socket:")) continue
        val owned = runCatching { ParcelFileDescriptor.fromFd(fd) }.getOrNull() ?: continue
        if (runCatching { Os.getsockname(owned.fileDescriptor) }.getOrNull() == target) return owned
        owned.close()
    }
    return null
}

/** Called only by the private agent's serial worker. The SDK checks state and completes PKCE itself. */
internal class HarnessBrowserCallback(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var grant: ByteArray? = null
    private fun digest(uri: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
    private var expires = 0L

    fun observe(response: JSONObject) {
        when (response.optString("state")) {
            "browser" -> {
                grant = authorizationPage(response.optString("url"))?.toString()?.let(::digest)
                expires = now() + 300_000L
            }
            "waiting" -> Unit
            else -> grant = null
        }
    }

    fun accept(request: JSONObject): Boolean {
        val active = grant ?: return false
        if (now() >= expires) {
            grant = null
            return false
        }
        if (!MessageDigest.isEqual(active, digest(request.optString("entry")))) return false
        val page = harnessCallback(request.optString("result")) ?: return false
        val address = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), page.port)
        val listener = ownListener(address) ?: return false
        grant = null
        return listener.use {
            // No system proxy, DNS, cookies, HTTP redirect handling, or logging of the authorization URL.
            Socket(Proxy.NO_PROXY).use { socket ->
                socket.connect(address, 2_000)
                socket.soTimeout = 25_000
                val bytes = ("GET /oauth/callback?${page.encodedQuery} HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${page.port}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                try {
                    socket.getOutputStream().write(bytes)
                    // Only the SDK's successful exchange returns its completion redirect.
                    val prefix = "HTTP/1.1 302 ".toByteArray(Charsets.US_ASCII)
                    val stream = socket.getInputStream()
                    prefix.all { stream.read() == it.toInt() }
                } finally {
                    bytes.fill(0)
                }
            }
        }
    }
}
