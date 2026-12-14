package io.github.kangqiovo.rinlo

import android.graphics.ImageDecoder
import android.util.LruCache
import io.github.kangqiovo.rinlo.chat.isNotoEmojiCode
import io.github.kangqiovo.rinlo.ui.safeAiLink
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class AiReactionMedia(val bytes: ByteArray, val mimeType: String, val host: String) {
    override fun toString() = "AiReactionMedia(redacted)"
}

private const val MaxPageBytes = 192 * 1024
private const val MaxImageBytes = 6 * 1024 * 1024
private const val MaxRequests = 6
private const val MaxRedirects = 2
private const val MaxCandidates = 3
private val supportedImages = setOf("image/jpeg", "image/png", "image/webp", "image/gif")

// Only public catalog assets live here. The composer and the decoder each own
// their returned copy and may wipe it independently after enqueue or disposal.
private val notoAssets by lazy {
    object : LruCache<String, ByteArray>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
}

private const val NotoBase = "https://fonts.gstatic.com/s/e/notoemoji/latest/"

private fun notoUrl(code: String): String? = if (isNotoEmojiCode(code)) "$NotoBase$code/512.gif" else null

internal suspend fun loadNotoEmoji(code: String): ByteArray? = withContext(Dispatchers.IO) {
    val url = notoUrl(code) ?: return@withContext null
    notoAssets.get(url)?.let { return@withContext it.copyOf() }
    val media = AiReactionMediaLoader(timeoutMs = 4_500L).loadNoto(url) ?: return@withContext null
    notoAssets.put(url, media.bytes.copyOf())
    media.bytes
}

/** This client is independent from both Matrix and the AI provider. Never forward their headers. */
internal val publicMediaClient by lazy {
    OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(AiReactionDns())
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()
}

/** Check the entire answer returned to the socket transport, without a second DNS lookup. */
internal class AiReactionDns(private val resolver: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (!safeAiLink("https://$hostname/")) throw UnknownHostException()
        val addresses = resolver.lookup("$hostname.")
        if (addresses.isEmpty() || !addresses.all { it.isPublicMediaAddress() }) throw UnknownHostException()
        return addresses
    }
}

private fun InetAddress.isPublicMediaAddress(): Boolean {
    if (isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress) return false
    val raw = address
    fun octet(index: Int) = raw[index].toInt() and 0xff
    val a = octet(0)
    val b = octet(1)
    val c = octet(2)
    return when (raw.size) {
        4 -> when (a) {
            0, 10, 127 -> false
            100 -> b !in 64..127
            169 -> b != 254
            172 -> b !in 16..31
            192 -> b != 168 && !(b == 0 && c in setOf(0, 2)) && !(b == 88 && c == 99)
            198 -> b !in 18..19 && !(b == 51 && c == 100)
            203 -> !(b == 0 && c == 113)
            else -> a < 224
        }
        // Only global unicast. Exclude special assignments, documentation and 6to4.
        16 -> a in 0x20..0x3f &&
            !(a == 0x20 && b == 0x01 && (c <= 1 || c == 0x0d && octet(3) == 0xb8)) &&
            !(a == 0x20 && b == 0x02) && !(a == 0x3f && b == 0xff && c < 0x10)
        else -> false
    }
}

private fun mediaUrl(raw: String, base: HttpUrl? = null): HttpUrl? {
    if (raw.isEmpty() || raw.length > 2048 || raw.any {
            it.isWhitespace() || it.isISOControl() || it == '\\' || it.category == CharCategory.FORMAT
        }) return null
    val absolute = when {
        raw.startsWith("//") && base != null -> "https:$raw"
        base == null || ':' in raw.takeWhile { it != '/' && it != '?' && it != '#' } -> raw
        else -> null
    }
    val target = if (absolute != null) {
        if (!safeAiLink(absolute)) return null
        absolute.toHttpUrlOrNull()
    } else base?.resolve(raw)
    if (target == null || !safeAiLink(target.toString()) || target.port != 443 ||
        target.username.isNotEmpty() || target.password.isNotEmpty()
    ) return null
    return target.newBuilder().fragment(null).build()
}

/** Manual browsing is confirmed per citation. Automatic reactions only accept a fixed GIF endpoint. */
internal class AiReactionMediaLoader(
    private val calls: Call.Factory? = null,
    private val timeoutMs: Long = 12_000L,
) {
    suspend fun loadNoto(url: String): AiReactionMedia? = withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.IO) {
            val code = url.removePrefix(NotoBase).substringBefore('/')
            if (url != notoUrl(code)) return@withContext null
            val source = mediaUrl(url) ?: return@withContext null
            MediaScan(calls ?: publicMediaClient).fetch(source, allowPage = false, allowRedirects = false)
                ?.image(requireAnimatedGif = true)
        }
    }

    suspend fun load(url: String): AiReactionMedia? = withTimeoutOrNull(timeoutMs) {
        withContext(Dispatchers.IO) {
            val initial = mediaUrl(url) ?: return@withContext null
            val scan = MediaScan(calls ?: publicMediaClient)
            val first = scan.fetch(initial, allowPage = true) ?: return@withContext null
            if (!first.page) return@withContext first.image()
            val candidates = reactionImages(first.bytes.toString(Charsets.UTF_8), first.url)
            var fallback: AiReactionMedia? = null
            for (candidate in candidates) {
                currentCoroutineContext().ensureActive()
                if (fallback != null && !candidate.gif) break
                val image = scan.fetch(candidate.url, allowPage = false)?.image() ?: continue
                if (image.mimeType == "image/gif") return@withContext image
                if (fallback == null) fallback = image
            }
            fallback
        }
    }
}

private class MediaReply(val url: HttpUrl, val type: String, val bytes: ByteArray, val redirect: String? = null) {
    val page get() = type == "text/html" || type == "application/xhtml+xml"

    fun image(requireAnimatedGif: Boolean = false): AiReactionMedia? = try {
        var detected = ""
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            detected = info.mimeType
            require(detected in supportedImages && (type == detected || type == "application/octet-stream"))
            if (requireAnimatedGif) require(detected == "image/gif" && info.isAnimated)
            val width = info.size.width
            val height = info.size.height
            require(width in 1..4096 && height in 1..4096)
            require(width.toLong() * height <= if (info.isAnimated) 2_000_000L else 8_000_000L)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize((maxOf(width, height) / 128).coerceAtLeast(1))
        }
        bitmap.recycle()
        // Keep the encoded bytes. Turning a GIF into the validation bitmap would discard frames.
        AiReactionMedia(bytes, detected, url.host)
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

private class MediaScan(private val calls: Call.Factory) {
    private val visited = mutableSetOf<HttpUrl>()
    private var remaining = MaxPageBytes + MaxImageBytes

    suspend fun fetch(initial: HttpUrl, allowPage: Boolean, allowRedirects: Boolean = true): MediaReply? {
        var url = initial
        repeat(MaxRedirects + 1) {
            currentCoroutineContext().ensureActive()
            if (remaining <= 0 || visited.size >= MaxRequests || !visited.add(url)) return null
            val reply = get(url, allowPage) ?: return null
            val location = reply.redirect ?: return reply
            if (!allowRedirects) return null
            url = mediaUrl(location, url) ?: return null
        }
        return null
    }

    private suspend fun get(url: HttpUrl, allowPage: Boolean): MediaReply? = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url)
            .header("Accept", "image/gif,image/webp,image/png,image/jpeg" + if (allowPage) ",text/html" else "")
            .header("Accept-Encoding", "identity")
            .get().build()
        val call = calls.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { if (continuation.isActive) readReply(url, it, allowPage) else null }
                } catch (_: IOException) {
                    null
                } catch (_: RuntimeException) {
                    null
                }
                continuation.resume(result)
            }
        })
    }

    private fun readReply(url: HttpUrl, response: Response, allowPage: Boolean): MediaReply? {
        if (response.code in setOf(301, 302, 303, 307, 308)) {
            val location = response.headers.values("Location").singleOrNull() ?: return null
            return MediaReply(url, "", ByteArray(0), location)
        }
        if (response.code != 200 || !response.header("Content-Encoding", "identity").equals("identity", true)) return null
        val declared = response.headers.values("Content-Type").singleOrNull()
            ?.substringBefore(';')?.trim()?.lowercase() ?: return null
        val type = when (declared) {
            "image/jpg", "image/pjpeg" -> "image/jpeg"
            "image/x-png" -> "image/png"
            else -> declared
        }
        val page = type == "text/html" || type == "application/xhtml+xml"
        if (page && !allowPage || !page && type !in supportedImages && type != "application/octet-stream") return null
        val body = response.body
        val limit = minOf(remaining, if (page) MaxPageBytes else MaxImageBytes)
        val length = body.contentLength()
        if (length == 0L || !page && length > limit) return null
        // Stop after a bounded HTML prefix even on a large page. Reject oversized images entirely.
        val bytes = body.byteStream().readNBytes(if (page) limit else limit + 1)
        remaining -= bytes.size
        if (bytes.isEmpty() || bytes.size > limit || !page && length >= 0 && length != bytes.size.toLong()) return null
        return MediaReply(url, type, bytes)
    }
}

private class Candidate(val url: HttpUrl, var gif: Boolean)

/** Only inspect explicit page metadata. Ignore executable, literal and commented-out markup. */
private fun reactionImages(html: String, base: HttpUrl): List<Candidate> {
    val candidates = linkedMapOf<HttpUrl, Candidate>()
    var openGraph: Candidate? = null
    var cursor = 0
    while (cursor < html.length && candidates.size < 24) {
        val start = html.indexOf('<', cursor)
        if (start < 0) break
        if (html.startsWith("<!--", start)) {
            val end = html.indexOf("-->", start + 4)
            if (end < 0) break
            cursor = end + 3
            continue
        }
        val end = html.tagEnd(start + 1)
        if (end < 0) break
        cursor = end + 1
        val tag = html.substring(start + 1, end)
        val name = tag.takeWhile { !it.isWhitespace() }.lowercase()
        when (name) {
            "/head", "body" -> break
            "script", "style", "title", "noscript", "template", "textarea" -> {
                val close = html.indexOf("</$name", cursor, ignoreCase = true)
                if (close < 0) break
                cursor = close
                continue
            }
            "meta", "link" -> Unit
            else -> continue
        }
        if (tag.length > 4096) continue
        val attributes = tag.metadataAttributes(name.length)
        val property = (attributes["property"] ?: attributes["name"] ?: attributes["itemprop"])?.lowercase()
        if (name == "meta" && property == "og:image:type") {
            if (attributes["content"].equals("image/gif", true)) openGraph?.gif = true
            continue
        }
        val raw = when {
            name == "link" && attributes["rel"].equals("image_src", true) -> attributes["href"]
            name == "meta" && property in imageProperties -> attributes["content"]
            else -> null
        } ?: continue
        val url = mediaUrl(decodeEntities(raw), base) ?: continue
        val item = candidates.getOrPut(url) {
            Candidate(url, url.encodedPath.endsWith(".gif", true) || url.queryParameter("format").equals("gif", true))
        }
        if (attributes["type"].equals("image/gif", true)) item.gif = true
        if (property?.startsWith("og:image") == true) openGraph = item
    }
    return candidates.values.sortedByDescending { it.gif }.take(MaxCandidates)
}

private val imageProperties = setOf(
    "og:image", "og:image:url", "og:image:secure_url", "twitter:image", "twitter:image:src", "image",
)

private fun String.metadataAttributes(start: Int): Map<String, String> {
    val result = mutableMapOf<String, String>()
    var cursor = start
    while (cursor < length) {
        while (cursor < length && this[cursor].isWhitespace()) cursor++
        val keyStart = cursor
        while (cursor < length && !this[cursor].isWhitespace() && this[cursor] != '=') cursor++
        val key = substring(keyStart, cursor).lowercase()
        while (cursor < length && this[cursor].isWhitespace()) cursor++
        if (getOrNull(cursor) != '=') continue
        cursor++
        while (cursor < length && this[cursor].isWhitespace()) cursor++
        val quote = getOrNull(cursor)?.takeIf { it == '"' || it == '\'' }
        if (quote != null) cursor++
        val valueStart = cursor
        while (cursor < length && (if (quote != null) this[cursor] != quote else !this[cursor].isWhitespace())) cursor++
        result.putIfAbsent(key, substring(valueStart, cursor).trim())
        if (quote != null) cursor++
    }
    return result
}

private fun String.tagEnd(offset: Int): Int {
    var quote: Char? = null
    for (i in offset until length) {
        val ch = this[i]
        if (quote != null) {
            if (ch == quote) quote = null
        } else if (ch == '>') return i
        else if (ch == '"' || ch == '\'') quote = ch
    }
    return -1
}

private val htmlEntity = Regex("""&(?:amp|#(?:[0-9]{1,7}|x[0-9a-f]{1,6}));""", RegexOption.IGNORE_CASE)
private fun decodeEntities(value: String): String = htmlEntity.replace(value) {
    val entity = it.value.substring(1, it.value.lastIndex)
    if (entity.equals("amp", true)) "&" else {
        val code = if (entity.startsWith("#x", true)) entity.drop(2).toInt(16) else entity.drop(1).toInt()
        if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else it.value
    }
}
