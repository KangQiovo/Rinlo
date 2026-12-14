package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Interceptor
import okhttp3.Response
import org.json.JSONObject

/** Installed only by the Debug application, only on the authenticated Rinlo origin.
 * A policy denial must never reach the SDK as expired credentials. Keep the encrypted store intact.
 */
object DebugChannelTransport {
    private val inFlight = ConcurrentHashMap.newKeySet<okhttp3.Call>()
    private data class Hooks(val blocked: () -> Boolean, val denied: (String) -> Unit)
    @Volatile private var hooks: Hooks? = null

    fun install(blocked: () -> Boolean, denied: (String) -> Unit) {
        hooks = Hooks(blocked, denied)
    }

    fun cancelOrdinaryRequests() = inFlight.forEach { it.cancel() }

    internal fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val policy = hooks ?: return chain.proceed(original)
        val request = original.newBuilder().header("X-Rinlo-Channel", "debug").build()
        if ((request.method == "GET" && request.url.encodedPath == PolicyPath)) return chain.proceed(request)
        val call = chain.call()
        inFlight.add(call)
        try {
            if (policy.blocked()) throw IOException("Debug service paused")
            val response = chain.proceed(request)
            if (response.code == 403) {
                val body = runCatching { response.peekBody(8192).string() }.getOrNull()
                if (body != null && runCatching { JSONObject(body).optString("errcode") }.getOrNull() ==
                    "M_RINLO_DEBUG_DISABLED") {
                    response.close()
                    policy.denied(body)
                    throw IOException("Debug service paused")
                }
            }
            if (policy.blocked()) {
                response.close()
                throw IOException("Debug service paused")
            }
            return response
        } finally {
            inFlight.remove(call)
        }
    }
}

private const val PolicyPath = "/_rinlo/client/v1/debug-policy"

// Let the Matrix API attach its own credential. The app gets just the bounded policy document.
internal suspend fun MatrixClientServerApiBaseClient.debugAvailability(): String =
    baseClient.prepareGet(PolicyPath) {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 6_000 }
    }.execute { response ->
        response.requireGatewayJson()
        check(response.status.value == 200)
        val payload = response.bodyAsChannel().readRemaining(8193L).readByteArray()
        check(payload.size <= 8192)
        payload.decodeToString(throwOnInvalidSequence = true)
    }

internal suspend fun MatrixClientServerApiBaseClient.debugRuntimeArchive(
    path: String, size: Long, offset: Long, receive: suspend (java.io.InputStream, Long) -> Unit,
) {
    throw IOException("Optional runtime unavailable")
}
