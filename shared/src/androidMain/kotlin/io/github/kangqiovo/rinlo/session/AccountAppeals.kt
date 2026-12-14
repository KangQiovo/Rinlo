package io.github.kangqiovo.rinlo.session

import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.io.readByteArray
import kotlinx.serialization.json.*

enum class AppealIssue { INVALID, DUPLICATE, SLOW, UNAVAILABLE }
class AppealFailure(val issue: AppealIssue) : Exception()

/** No session or account token. The separate, one-use email challenge authorizes only an appeal. */
object AccountAppeals {
    suspend fun sendCode(address: String): String {
        val response = request("start", buildJsonObject { put("email", address.trim()) })
        val challenge = response.getValue("challenge").jsonPrimitive
        check(challenge.isString && challenge.content.matches(Regex("[A-Za-z0-9_-]{43}")))
        check(response.getValue("expiresInSeconds").jsonPrimitive.int == 300)
        return challenge.content
    }

    suspend fun submit(challenge: String, code: String, message: String, jpeg: ByteArray?) {
        require(jpeg == null || jpeg.size in 1..262144)
        val response = request("submit", buildJsonObject {
            put("challenge", challenge)
            put("code", code)
            put("text", message.trim())
            jpeg?.let { put("jpeg", java.util.Base64.getEncoder().encodeToString(it)) }
        })
        check(response["status"] == JsonPrimitive("pending") &&
            response.getValue("id").jsonPrimitive.content.matches(Regex("[a-f0-9]{32}")))
    }

    private suspend fun request(action: String, fields: JsonObject) = withContext(Dispatchers.IO) {
        val endpoint = checkedSessionEndpoint(RINLO_SERVER_URL)
        val payload = fields.toString().encodeToByteArray(throwOnInvalidSequence = true)
        val engine = strictSessionEngine(endpoint)
        try {
            check(payload.size in 1..368640)
            HttpClient(engine) { passwordLoginTransport() }.use { client ->
                val path = URLBuilder(endpoint).apply { encodedPath = "/_rinlo/client/v1/account-appeals/$action" }.build()
                val sent = AtomicBoolean()
                client.preparePost(path) {
                    accept(ContentType.Application.Json)
                    setBody(object : OutgoingContent.WriteChannelContent() {
                        override val contentLength = payload.size.toLong()
                        override val contentType = ContentType.Application.Json
                        override suspend fun writeTo(channel: ByteWriteChannel) {
                            check(sent.compareAndSet(false, true))
                            channel.writeFully(payload)
                        }
                    })
                }.execute { response ->
                    when (response.status.value) {
                        200 -> {
                            response.requireGatewayJson()
                            val bytes = response.bodyAsChannel().readRemaining(4097L).readByteArray()
                            try {
                                check(bytes.size in 1..4096)
                                parseTrustedGatewayObject(bytes.decodeToString(throwOnInvalidSequence = true))
                            } finally { bytes.fill(0) }
                        }
                        409 -> throw AppealFailure(AppealIssue.DUPLICATE)
                        400, 413 -> throw AppealFailure(AppealIssue.INVALID)
                        429 -> throw AppealFailure(AppealIssue.SLOW)
                        else -> throw AppealFailure(AppealIssue.UNAVAILABLE)
                    }
                }
            }
        } finally {
            payload.fill(0)
            engine.close()
        }
    }
}
