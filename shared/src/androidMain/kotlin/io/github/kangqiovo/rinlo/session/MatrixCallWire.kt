package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.model.events.m.call.CallEventContent
import de.connect2x.trixnity.core.model.events.m.call.Purpose
import de.connect2x.trixnity.core.model.events.m.call.StreamMetadata
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

const val RinloInviteLifetimeMillis = 45_000L
internal const val RinloNegotiationLifetimeMillis = 15_000L

// Stay well below the encrypted Matrix event budget even with long relay candidates.
const val RinloIceBatchSize = 8

// Generation zero is the one-off mode negotiation used since 0.2.7. A later
// m.call.negotiate can carry a native ICE restart only for the established peer.
const val RinloIceGenerationPrefix = "a=x-rinlo-ice-generation:"

fun String.rinloIceGeneration(): Int? {
    if (RinloIceGenerationPrefix !in this) return 0
    val marker = lineSequence().filter { it.startsWith(RinloIceGenerationPrefix) }.singleOrNull() ?: return null
    if (lineSequence().takeWhile { !it.startsWith("m=") }.none { it == marker }) return null
    val number = marker.removePrefix(RinloIceGenerationPrefix)
    return number.toIntOrNull()?.takeIf { it > 0 && it.toString() == number }
}

data class RinloIceCandidate(val sdp: String, val line: Int, val mid: String?) {
    fun valid(): Boolean = sdp.validCandidate() && sdp.encodeToByteArray().size <= 2_048 &&
        line in 0..63 && (mid == null || mid.validId())

    override fun toString() = "RinloIceCandidate(redacted)"
}

data class RinloCallSignal(
    val callId: String,
    val type: String,
    val video: Boolean = false,
    val sdp: String? = null,
    val candidate: String? = null,
    val mid: String? = null,
    val line: Int = 0,
    val partyId: String = "",
    val targetPartyId: String? = null,
    val audioMuted: Boolean = false,
    val videoMuted: Boolean = false,
    // Outbound trickle only. Decoding still emits one signal per candidate, as in earlier releases.
    val additionalCandidates: List<RinloIceCandidate> = emptyList(),
) {
    override fun toString(): String = "RinloCallSignal(redacted)"
}

data class RinloCallEnvelope(
    val roomId: String, val peerId: String, val peerName: String, val signal: RinloCallSignal,
    val fromOwnDevice: Boolean = false, val expiresAt: Long = Long.MAX_VALUE,
    val originMillis: Long? = null,
    // Process-local elapsedRealtime deadline. Server timestamps above remain suitable for history.
    val expiresElapsedMillis: Long? = null,
) {
    fun remainingMillis(
        now: Long = System.currentTimeMillis(),
        elapsed: Long = android.os.SystemClock.elapsedRealtime(),
    ): Long = expiresElapsedMillis?.let { it - elapsed } ?: (expiresAt - now)

    override fun toString(): String = "RinloCallEnvelope(redacted)"
}

data class RinloTurn(val uris: List<String>, val username: String, val password: String, val ttl: Long) {
    override fun toString(): String = "RinloTurn(redacted)"
}

private fun String?.validId() = this != null && length in 1..255 && all { it in '!'..'~' }
private fun String?.validCandidate() = this != null && startsWith("candidate:") && length in 12..2048 && none { it.isISOControl() }

private val dataChannel = Regex("m=application [0-9]{1,5} UDP/DTLS/SCTP webrtc-datachannel")

// Keep invitations interoperable. A session-level capability hint does not change the
// initial media set. Only an in-call m.call.negotiate may add the mode data channel.
internal fun String.validSdp(negotiating: Boolean = false): Boolean {
    if (length !in 1..30_000 || encodeToByteArray().size > 30_000 || '\u0000' in this ||
        lineSequence().first() != "v=0" ||
        lineSequence().none { it.startsWith("a=fingerprint:sha-256 ", ignoreCase = true) }
    ) return false
    val generation = rinloIceGeneration() ?: return false
    if (generation > 0 && !negotiating) return false
    val media = lineSequence().filter { it.startsWith("m=") }.take(4).toList()
    if (media.count { it.startsWith("m=audio ") } != 1) return false
    val video = media.count { it.startsWith("m=video ") }
    return if (negotiating) media.size == 3 && video == 1 && media.any(dataChannel::matches)
    else video <= 1 && media.size == 1 + video
}

internal fun String.isVideoCallInvite() = lineSequence().any { it.startsWith("m=video ") }

internal val CallEventContent.liveLifetimeMillis: Long get() = when (this) {
    is CallEventContent.Invite -> minOf(lifetime, RinloInviteLifetimeMillis)
    is CallEventContent.Negotiate -> minOf(lifetime, RinloNegotiationLifetimeMillis)
    else -> 90_000L
}

/** Only Trixnity m.call.* messages are serialized. No SDP/ICE in chat text, push or an offline outbox. */
internal fun RinloCallSignal.toMatrixCall(peer: String): CallEventContent? {
    if (!callId.validId() || !partyId.validId() || (type != "ice" && additionalCandidates.isNotEmpty())) return null
    return when (type) {
        "offer" -> CallEventContent.Invite(
            "1", callId, partyId, peer, RinloInviteLifetimeMillis,
            CallEventContent.Invite.Offer(sdp?.takeIf { it.validSdp() && it.isVideoCallInvite() == video } ?: return null,
                CallEventContent.Invite.OfferType.OFFER), null,
        )
        "answer" -> CallEventContent.Answer(
            "1", callId, partyId, CallEventContent.Answer.Answer(
                sdp?.takeIf { it.validSdp() } ?: return null, CallEventContent.Answer.AnswerType.ANSWER,
            ), null,
        )
        "negotiate_offer", "negotiate_answer" -> CallEventContent.Negotiate(
            "1", callId, partyId, CallEventContent.Negotiate.Description(
                sdp?.takeIf { it.validSdp(negotiating = true) } ?: return null,
                if (type == "negotiate_offer") CallEventContent.Negotiate.DescriptionType.OFFER
                else CallEventContent.Negotiate.DescriptionType.ANSWER,
            ), RinloNegotiationLifetimeMillis, null,
        )
        "ice" -> {
            if (candidate == null || additionalCandidates.size >= RinloIceBatchSize) return null
            val batch = listOf(RinloIceCandidate(candidate, line, mid)) + additionalCandidates
            if (!batch.all(RinloIceCandidate::valid)) return null
            CallEventContent.Candidates("1", callId, partyId, batch.map {
                CallEventContent.Candidates.Candidate(it.sdp, it.line.toLong(), it.mid)
            })
        }
        "select" -> CallEventContent.SelectAnswer("1", callId, partyId, targetPartyId?.takeIf { it.validId() } ?: return null)
        // Publish the initial state of the real stream once, at first media connection.
        // Its homeserver timestamp is shared by the caller, the recipient and history.
        "media_start" -> CallEventContent.SdpStreamMetadataChanged(
            "1", callId, partyId, mapOf("rinlo" to StreamMetadata(
                Purpose.USERMEDIA, audioMuted, videoMuted.takeIf { video },
            )),
        )
        // History only. This marker never authorizes a new endpoint or controls live media.
        "media_move" -> {
            val successor = targetPartyId?.takeIf { it.validId() && it != "*" && it != partyId } ?: return null
            CallEventContent.SdpStreamMetadataChanged("1", callId, partyId,
                mapOf("rinlo.move:$successor" to StreamMetadata(Purpose.USERMEDIA, null, null)))
        }
        "reject" -> CallEventContent.Reject("1", callId, partyId)
        "busy" -> CallEventContent.Hangup("1", callId, partyId, CallEventContent.Hangup.Reason.USER_BUSY)
        "hangup" -> CallEventContent.Hangup("1", callId, partyId, CallEventContent.Hangup.Reason.USER_HANGUP)
        else -> null
    }
}

internal fun CallEventContent.isRinloMediaStart(): Boolean =
    this is CallEventContent.SdpStreamMetadataChanged && sdpStreamMetadata.size == 1 &&
        sdpStreamMetadata["rinlo"]?.purpose == Purpose.USERMEDIA

internal fun CallEventContent.movedTo(): String? {
    if (this !is CallEventContent.SdpStreamMetadataChanged) return null
    val entry = sdpStreamMetadata.entries.singleOrNull() ?: return null
    if (entry.value.purpose != Purpose.USERMEDIA || !entry.key.startsWith("rinlo.move:")) return null
    return entry.key.removePrefix("rinlo.move:").takeIf { it.validId() && it != "*" && it != partyId }
}

internal fun CallEventContent.decodeCall(
    recipient: String, own: Boolean, localParty: String, timestamp: Long, now: Long,
    includeEndReceipt: Boolean = false,
): List<RinloCallSignal> {
    val party = partyId ?: return emptyList()
    if (version != "1" || !party.validId() || !callId.validId() ||
        timestamp !in (now - 90_000L)..(now + 15_000L) || relatesTo != null
    ) return emptyList()
    val base = RinloCallSignal(callId, "", partyId = party)
    // Own echoes may align clocks only. Never treat one as an inbound invitation or decision.
    if (includeEndReceipt && own && party == localParty && this is CallEventContent.Hangup &&
        reason == CallEventContent.Hangup.Reason.USER_HANGUP
    ) return listOf(base.copy(type = "end_receipt"))
    if (isRinloMediaStart()) return if (own && party != localParty) emptyList()
        else listOf(base.copy(type = "media_start"))
    if (own && (party == localParty ||
        this !is CallEventContent.Answer && this !is CallEventContent.Hangup && this !is CallEventContent.Reject)
    ) return emptyList()
    return when (this) {
        is CallEventContent.Invite -> {
            if (lifetime <= 0 || timestamp + liveLifetimeMillis <= now ||
                invitee != null && invitee != recipient || !offer.sdp.validSdp()
            ) return emptyList()
            listOf(base.copy(type = "offer", video = offer.sdp.isVideoCallInvite(), sdp = offer.sdp))
        }
        is CallEventContent.Answer -> if (answer.sdp.validSdp())
            listOf(base.copy(type = "answer", video = answer.sdp.isVideoCallInvite(), sdp = answer.sdp)) else emptyList()
        is CallEventContent.Negotiate -> {
            if (lifetime <= 0 || timestamp + liveLifetimeMillis <= now ||
                !description.sdp.validSdp(negotiating = true)
            ) return emptyList()
            val type = when (description.type) {
                CallEventContent.Negotiate.DescriptionType.OFFER -> "negotiate_offer"
                CallEventContent.Negotiate.DescriptionType.ANSWER -> "negotiate_answer"
            }
            // A reserved video transceiver says nothing about users enabling their cameras.
            listOf(base.copy(type = type, sdp = description.sdp))
        }
        is CallEventContent.Candidates -> {
            if (candidates.size !in 1..128) return emptyList()
            candidates.mapNotNull {
                val index = it.sdpMLineIndex ?: it.sdpMid?.toLongOrNull() ?: return@mapNotNull null
                if (index !in 0..63 || !it.candidate.validCandidate() || it.sdpMid != null && !it.sdpMid.validId()) null
                else base.copy(type = "ice", candidate = it.candidate, mid = it.sdpMid, line = index.toInt())
            }
        }
        is CallEventContent.SelectAnswer -> if (selectedPartyId.validId())
            listOf(base.copy(type = "select", targetPartyId = selectedPartyId)) else emptyList()
        is CallEventContent.Reject -> listOf(base.copy(type = "reject"))
        is CallEventContent.Hangup -> listOf(base.copy(type = if (reason == CallEventContent.Hangup.Reason.USER_BUSY) "busy" else "hangup"))
        else -> emptyList()
    }
}

/** Short-lived TURN credentials stay in this signed-in process. Never accept arbitrary relay hosts. */
internal suspend fun MatrixClientServerApiBaseClient.requestCallTurn(): RinloTurn? =
    baseClient.prepareGet("/_rinlo/client/v1/calls/turn") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 5_000 }
        accept(ContentType.Application.Json)
    }.execute { response ->
        if (response.status.value != 200) return@execute null
        val bytes = response.bodyAsChannel().readRemaining(8193L).readByteArray()
        try {
            if (bytes.size > 8192) null else decodeCallTurn(bytes.decodeToString(throwOnInvalidSequence = true))
        } finally { bytes.fill(0) }
    }

internal fun decodeCallTurn(payload: String): RinloTurn? {
    val doc = try { Json.parseToJsonElement(payload) as? JsonObject } catch (_: IllegalArgumentException) { null } ?: return null
    val uris = doc["uris"] as? JsonArray ?: return null
    val urls = uris.map {
        val uri = (it as? JsonPrimitive)?.content ?: return null
        if (uri !in setOf("turn:$RINLO_SERVER_NAME:3478?transport=udp", "turn:$RINLO_SERVER_NAME:3478?transport=tcp")) return null
        uri
    }.distinct()
    if (urls.isEmpty()) return null
    fun secret(name: String) = (doc[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.validId() }
    val ttl = (doc["ttl"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 60..86_400L } ?: return null
    return RinloTurn(urls, secret("username") ?: return null, secret("password") ?: return null, ttl)
}
