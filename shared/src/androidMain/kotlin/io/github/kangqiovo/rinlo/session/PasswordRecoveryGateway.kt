package io.github.kangqiovo.rinlo.session

import android.content.Context
import android.os.SystemClock
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.content.OutgoingContent
import io.ktor.http.encodedPath
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.writeFully
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val RecoveryPath = "/_rinlo/client/v1/password/recovery"
private const val WireLimit = 8192
private val ChallengeId = Regex("[A-Za-z0-9_-]{16,128}")
private val TrustedChallengeId = Regex("[0-9a-f]{96}")

suspend fun startPasswordRecovery(
    identifier: String, method: PasswordRecoveryMethod, context: Context? = null,
): PasswordRecoveryChallenge {
    val app = context?.applicationContext?.takeIf { method == PasswordRecoveryMethod.TrustedDevice }
    return PasswordRecoveryGateway(engineFactory = { strictSessionEngine(it, context = app) }).start(identifier, method)
}

/** Password recovery deliberately leaves the user signed out. */
suspend fun completePasswordRecovery(challenge: PasswordRecoveryChallenge, code: CharArray, password: CharArray) =
    PasswordRecoveryGateway().complete(challenge, code, password)

internal class PasswordRecoveryGateway(
    private val endpoint: Url = checkedSessionEndpoint(RINLO_SERVER_URL),
    private val engineFactory: (Url) -> HttpClientEngine = { strictSessionEngine(it) },
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) {
    suspend fun start(identifier: String, method: PasswordRecoveryMethod): PasswordRecoveryChallenge {
        val account = normalizePasswordRecoveryIdentifier(identifier, method)
            ?: throw PasswordRecoveryFailure(PasswordRecoveryIssue.Invalid)
        val started = elapsed()
        val reply = recoveryRequest("start", buildJsonObject {
            put("identifier", account)
            put("method", when (method) {
                PasswordRecoveryMethod.Email -> "email"
                PasswordRecoveryMethod.Authenticator -> "authenticator"
                PasswordRecoveryMethod.TrustedDevice -> "trustedDevice"
            })
        })
        val id = (reply["challengeId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val lifetime = (reply["expiresInSeconds"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()
        if (id == null || !ChallengeId.matches(id) || lifetime == null || lifetime !in 1..600 ||
            reply.keys != setOf("challengeId", "expiresInSeconds")) {
            throw PasswordRecoveryFailure(PasswordRecoveryIssue.Unavailable)
        }
        val approval = if (method == PasswordRecoveryMethod.TrustedDevice) {
            if (!TrustedChallengeId.matches(id) || lifetime > TrustedApprovalSeconds) {
                throw PasswordRecoveryFailure(PasswordRecoveryIssue.Unavailable)
            }
            RecoveryApproval(id, TrustedApprovalWindow(TrustedDeviceLease(started, lifetime * 1_000L)))
        } else null
        return PasswordRecoveryChallenge(id, lifetime, approval)
    }

    private inner class RecoveryApproval(
        private val id: String,
        private val window: TrustedApprovalWindow,
    ) : TrustedPasswordRecovery {
        @Volatile private var state = PasswordRecoveryStatus.Waiting

        override fun remainingMillis() = if (state == PasswordRecoveryStatus.Ended) 0L else window.remainingMillis(elapsed())

        fun maySubmit(challenge: String) = challenge == id && state == PasswordRecoveryStatus.Approved && remainingMillis() > 0L

        fun end(): PasswordRecoveryStatus {
            state = PasswordRecoveryStatus.Ended
            return state
        }

        override suspend fun readStatus(): PasswordRecoveryStatus {
            val start = elapsed()
            if (state == PasswordRecoveryStatus.Ended || !window.canCheckStatus(start)) return end()
            val reply = recoveryRequest("status", buildJsonObject { put("challengeId", id) })
            currentCoroutineContext().ensureActive()
            if (state == PasswordRecoveryStatus.Ended) return state
            val remote = (reply["state"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (remote == "approved" && reply.keys == setOf("state", "expiresInMs")) {
                val lifetime = (reply["expiresInMs"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
                if (lifetime == null || lifetime !in 1L..(TrustedApprovalSeconds * 1_000L)) {
                    throw PasswordRecoveryFailure(PasswordRecoveryIssue.Unavailable)
                }
                window.recordCodeLifetime(start, lifetime)
                if (remainingMillis() <= 0L) return end()
                state = PasswordRecoveryStatus.Approved
                return state
            }
            if (reply.keys == setOf("state")) {
                if (remote == "waiting") return PasswordRecoveryStatus.Waiting
                if (remote == "ended") return end()
            }
            throw PasswordRecoveryFailure(PasswordRecoveryIssue.Unavailable)
        }
    }

    suspend fun complete(challenge: PasswordRecoveryChallenge, code: CharArray, password: CharArray) {
        try {
            require(ChallengeId.matches(challenge.id))
            val approval = challenge.trusted as? RecoveryApproval
            if (challenge.trusted != null && approval?.maySubmit(challenge.id) != true) {
                throw PasswordRecoveryFailure(PasswordRecoveryIssue.Ended)
            }
            require(code.size == 6 && code.all { it in '0'..'9' })
            require(Character.codePointCount(password, 0, password.size) in MIN_REGISTRATION_PASSWORD_LENGTH..1024)
            val reply = recoveryRequest("complete", buildJsonObject {
                put("challengeId", challenge.id)
                put("code", code.concatToString())
                put("newPassword", password.concatToString())
            })
            if (reply != buildJsonObject { put("passwordChanged", true) }) {
                throw PasswordRecoveryFailure(PasswordRecoveryIssue.Unavailable)
            }
            approval?.end()
        } finally {
            code.fill('\u0000')
            password.fill('\u0000')
        }
    }

    private suspend fun recoveryRequest(action: String, fields: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val engine = engineFactory(endpoint)
        val payload = fields.toString().encodeToByteArray(throwOnInvalidSequence = true)
        try {
            check(payload.size in 1..WireLimit)
            HttpClient(engine) { passwordLoginTransport() }.use { client ->
                val sent = AtomicBoolean()
                val path = URLBuilder(endpoint).apply { encodedPath = "$RecoveryPath/$action" }.build()
                client.preparePost(path) {
                    accept(ContentType.Application.Json)
                    if (fields["method"] == JsonPrimitive("trustedDevice")) {
                        reportCurrentOffset()
                        headers.append("X-Rinlo-Accept-Approval-Ttl", TrustedApprovalSeconds.toString())
                    }
                    setBody(object : OutgoingContent.WriteChannelContent() {
                        override val contentType = ContentType.Application.Json
                        override val contentLength = payload.size.toLong()
                        override suspend fun writeTo(channel: ByteWriteChannel) {
                            check(sent.compareAndSet(false, true))
                            channel.writeFully(payload)
                        }
                    })
                }.execute { response ->
                    when (response.status) {
                        HttpStatusCode.OK -> {
                            response.requireGatewayJson()
                            val bytes = response.bodyAsChannel().readRemaining(WireLimit.toLong() + 1).readByteArray()
                            try {
                                check(bytes.size in 1..WireLimit)
                                parseTrustedGatewayObject(bytes.decodeToString(throwOnInvalidSequence = true))
                            } finally {
                                bytes.fill(0)
                            }
                        }
                        HttpStatusCode.BadRequest -> throw PasswordRecoveryFailure(PasswordRecoveryIssue.Invalid)
                        HttpStatusCode.TooManyRequests -> throw PasswordRecoveryFailure(PasswordRecoveryIssue.RateLimited)
                        else -> throw PasswordRecoveryFailure(PasswordRecoveryIssue.Unavailable)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: PasswordRecoveryFailure) {
            throw failure
        } catch (_: Exception) {
            throw PasswordRecoveryFailure(PasswordRecoveryIssue.Unavailable)
        } finally {
            payload.fill(0)
            engine.close()
        }
    }
}
