package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import io.ktor.client.call.body
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val GroupWakeBatchSize = 32
private val GroupWakeRoom = Regex("![a-zA-Z0-9_+./=-]+(?::${Regex.escape(RINLO_SERVER_NAME)})?")

/** Inputs are exact device recipients of acknowledged Olm messages, never a user-wide broadcast. */
internal fun groupWakeBatches(
    endpoint: Url, self: UserId, roomId: String, targets: Map<String, Set<String>>,
): Sequence<JsonObject> {
    if (endpoint != Url(RINLO_SERVER_URL) || self.domain != RINLO_SERVER_NAME ||
        roomId.length > 255 || !RoomId.isValid(roomId) || !GroupWakeRoom.matches(roomId)
    ) return emptySequence()
    return targets.asSequence().filter { (user, _) ->
        user.length <= 255 && user != self.full && UserId.isValid(user) && UserId(user).domain == RINLO_SERVER_NAME
    }.flatMap { (user, devices) ->
        devices.asSequence().filter { device ->
            device.length in 1..255 && device.all { it in '!'..'~' && it != '*' }
        }.map { device ->
            buildJsonObject {
                put("userId", user)
                put("deviceId", device)
            }
        }
    }.chunked(GroupWakeBatchSize).map { page ->
        buildJsonObject {
            put("roomId", roomId)
            put("targets", JsonArray(page))
        }
    }
}

internal enum class GroupWakeResult { Accepted, Retry, Rejected }

/** Group hints carry no call data. Coalesce ACKs for the same room/device, send a maximum
 * of 32 per request and give untried devices priority over failed requests. */
internal class GroupWakeRelay(
    private val scope: CoroutineScope,
    private val elapsed: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val post: suspend (String, Map<String, Set<String>>) -> GroupWakeResult,
) {
    private data class Target(val room: String, val user: String, val device: String)
    private data class Hint(val stamp: Long, val retry: Boolean = false)
    private val pending = linkedMapOf<Target, Hint>()
    private val ready = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (signal in ready) {
                delay(350L)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val page = take()
                    if (page.isEmpty()) break
                    val room = page.keys.first().room
                    val targets = page.keys.groupBy { it.user }.mapValues { (_, entries) ->
                        entries.mapTo(mutableSetOf()) { it.device }
                    }
                    val result = try {
                        post(room, targets)
                    } catch (_: Exception) {
                        // A cancelled individual HTTP request must not kill this owner's relay.
                        currentCoroutineContext().ensureActive()
                        GroupWakeResult.Retry
                    }
                    if (result == GroupWakeResult.Retry && page.values.any { !it.retry }) {
                        scope.launch {
                            delay(1_200L)
                            synchronized(pending) {
                                for ((key, hint) in page) if (!hint.retry) pending.putIfAbsent(key, hint.copy(retry = true))
                            }
                            ready.trySend(Unit)
                        }
                    }
                }
            }
        }
    }

    fun offer(room: String, targets: Map<String, Set<String>>) {
        if (targets.isEmpty()) return
        val hint = Hint(elapsed())
        synchronized(pending) {
            for ((user, devices) in targets) for (device in devices) pending[Target(room, user, device)] = hint
        }
        ready.trySend(Unit)
    }

    private fun take(): Map<Target, Hint> = synchronized(pending) {
        val now = elapsed()
        pending.entries.removeAll { now - it.value.stamp >= 35_000L }
        val first = pending.entries.firstOrNull { !it.value.retry } ?: pending.entries.firstOrNull()
            ?: return@synchronized emptyMap()
        val page = pending.entries.asSequence().filter { it.key.room == first.key.room && it.value.retry == first.value.retry }
            .take(GroupWakeBatchSize).associate { it.toPair() }
        for (target in page.keys) pending.remove(target)
        page
    }
}

private fun groupWakeFailure(status: Int) = if (status == 408 || status == 429 || status in 500..599)
    GroupWakeResult.Retry else GroupWakeResult.Rejected

/** A failed sync hint must never cause another sendToDevice or disclose call content to FCM. */
internal suspend fun MatrixClient.wakeGroupPeers(roomId: String, targets: Map<String, Set<String>>): GroupWakeResult {
    val batch = groupWakeBatches(baseUrl, userId, roomId, targets).singleOrNull() ?: return GroupWakeResult.Rejected
    return try {
        api.baseClient.baseClient.preparePost("/_rinlo/client/v1/push/group") {
            attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
            accept(ContentType.Application.Json)
            contentType(ContentType.Application.Json)
            retry { maxRetries = 0 }
            timeout { requestTimeoutMillis = 4_000 }
            setBody(batch.toString())
        }.execute { response ->
            if (response.status.value != 200) groupWakeFailure(response.status.value) else {
                response.requireGatewayJson()
                if (response.body<JsonObject>() == buildJsonObject { put("accepted", true) }) GroupWakeResult.Accepted
                else GroupWakeResult.Rejected
            }
        }
    } catch (failure: ResponseException) {
        groupWakeFailure(failure.response.status.value)
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        GroupWakeResult.Retry
    }
}
