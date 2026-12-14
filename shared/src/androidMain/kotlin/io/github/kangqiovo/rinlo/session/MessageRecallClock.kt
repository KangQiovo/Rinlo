package io.github.kangqiovo.rinlo.session

import android.os.SystemClock
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Per SDK owner. No time probes, message IDs, login data or persistent device clock offsets. */
internal class MessageRecallClock(
    private val wall: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) {
    private data class Sample(val server: Long, val received: Long, val localOffset: Long)

    private val sample = MutableStateFlow<Sample?>(null)
    internal val callDate = MutableStateFlow<AuthenticatedCallDate?>(null)
    @Volatile internal var syncHeadersAt: Long? = null
        private set

    // Reproject active menus and timelines only when the display clock actually needs correction.
    val offsets = sample.map { it?.localOffset }.distinctUntilChanged()

    fun transport(endpoint: Url) = createClientPlugin("RinloMessageRecallClock") {
        onResponse { response ->
            val origin = response.call.request.url
            if (origin.protocol != endpoint.protocol || origin.host != endpoint.host || origin.port != endpoint.port ||
                response.status.value !in 200..299 || !origin.encodedPath.startsWith("/_matrix/client/")
            ) return@onResponse
            val authorized = response.call.request.headers.contains(HttpHeaders.Authorization)
            val sync = origin.encodedPath == "/_matrix/client/v3/sync" || origin.encodedPath == "/_matrix/client/r0/sync"
            val age = response.headers[HttpHeaders.Age]
            observe(response.headers[HttpHeaders.Date], response.responseTime.timestamp - response.requestTime.timestamp,
                age, authorized, sync)
        }
    }

    @Synchronized
    fun observe(
        date: String?, exchangeMillis: Long, age: String? = null, authenticated: Boolean = false, sync: Boolean = false,
    ) {
        // Timestamp the authenticated sync headers before SDK persistence/decryption work.
        if (sync) syncHeadersAt = if (authenticated && (age == null || age == "0")) elapsed() else null
        // A long-poll's Date can be the start of the wait. Only short, fresh responses qualify.
        if (date == null || date.length > 64 || exchangeMillis !in 0L..1_500L || age != null && age != "0") return
        val server = try {
            ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (_: DateTimeParseException) {
            return
        }
        if (server <= 0) return
        val now = elapsed()
        if (authenticated) callDate.value = AuthenticatedCallDate(server, now, exchangeMillis + 999L)
        val offset = wall() - server
        val prior = sample.value
        // HTTP dates have one-second precision. Quantization noise must not invalidate all rows.
        if (prior != null && abs(prior.localOffset - offset) < 1_000L &&
            abs(server - prior.server - (now - prior.received)) < 1_000L
        ) return
        sample.value = Sample(server, now, offset)
    }

    /** Only the UI deadline is projected onto the device clock. Keep sentAt in server time. */
    fun localDeadline(sentAt: Long): Long? {
        if (sentAt !in 1L..(Long.MAX_VALUE - RECALL_WINDOW_MS)) return null
        // Do not hide the request just because a fast device opened a session before its first sample.
        val offset = sample.value?.localOffset ?: return Long.MAX_VALUE
        val end = sentAt + RECALL_WINDOW_MS
        if (offset > 0 && end > Long.MAX_VALUE - offset) return null
        return (end + offset).coerceAtLeast(0L)
    }

    /** Device wall-clock edits cannot stop a valid batch. The gateway has the final say. */
    fun expired(sentAt: Long): Boolean {
        val anchor = sample.value ?: return false
        val elapsedSince = elapsed() - anchor.received
        if (elapsedSince < 0) return false
        return anchor.server + elapsedSince - sentAt >= RECALL_WINDOW_MS
    }
}
