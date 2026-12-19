package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val PushCursor = Regex("[A-Za-z0-9_.:~-]{1,128}")
private const val SignalByteLimit = 1024

/** A hint to refresh the indicated sources. The cursor is opaque and scoped to this account. */
data class RinloPushSignal(val cursor: String, val matrix: Boolean, val moments: Boolean, val contentChanged: Boolean = false) {
    init { require(PushCursor.matches(cursor)) }
    override fun toString() = "RinloPushSignal(redacted)"
}

/** Empty cursor calibrates immediately. Otherwise the server can hold a single request for 20 s. */
internal suspend fun MatrixClientServerApiBaseClient.waitForRinloPush(cursor: String): RinloPushSignal =
    withGatewayErrors(SessionStage.SYNC_START) {
        require(cursor.isEmpty() || PushCursor.matches(cursor))
        // A rolled-back gateway cannot consume a new content-aware cursor. Recalibrate
        // only for that explicit rejection. Preserve the cursor across transport failures.
        try {
            waitOnce(cursor)
        } catch (e: Exception) {
            val badCursor = when (e) {
                is MatrixServerException -> e.statusCode.value == 400
                is ResponseException -> e.response.status.value == 400
                else -> e is InvalidWaitCursor
            }
            if (!badCursor || cursor.isEmpty()) throw e
            waitOnce("")
        }
    }

private class InvalidWaitCursor : Exception()

private suspend fun MatrixClientServerApiBaseClient.waitOnce(cursor: String): RinloPushSignal =
    baseClient.preparePost("/_rinlo/client/v1/push/wait") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        header("X-Rinlo-Announcement-Banners", "1")
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 30_000L; socketTimeoutMillis = 30_000L }
        setBody(buildJsonObject { put("cursor", cursor) }.toString())
    }.execute { response ->
        if (response.status.value == 400) throw InvalidWaitCursor()
        response.requireGatewayJson()
        val bytes = response.bodyAsChannel().readRemaining(SignalByteLimit + 1L).readByteArray()
        try {
            check(bytes.size in 1..SignalByteLimit)
            val data = parseTrustedGatewayObject(bytes.decodeToString(throwOnInvalidSequence = true))
            val original = setOf("cursor", "matrix", "moments")
            check(data.keys == original || data.keys == original + "contentChanged")
            val changed = data["contentChanged"]?.let { check(it is JsonPrimitive && !it.isString); it.boolean } ?: false
            val next = data.getValue("cursor") as JsonPrimitive
            val matrix = data.getValue("matrix") as JsonPrimitive
            val moments = data.getValue("moments") as JsonPrimitive
            check(next.isString && !matrix.isString && !moments.isString)
            RinloPushSignal(next.content, matrix.boolean, moments.boolean, changed)
        } finally {
            bytes.fill(0)
        }
    }
