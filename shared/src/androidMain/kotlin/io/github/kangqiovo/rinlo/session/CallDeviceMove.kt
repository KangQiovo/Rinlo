package io.github.kangqiovo.rinlo.session

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Ephemeral Olm control plane. Identity is always taken from the outer sender keys, never this payload. */
enum class MoveStep { REQUEST, ACCEPT, PREPARE, READY, START, OFFER, ANSWER, ICE, CONNECTED, COMMIT, CANCEL }

data class CallDeviceMove(
    val step: MoveStep, val call: String, val nonce: String, val group: Boolean, val video: Boolean,
    val device: String = "", val tag: String = "", val elapsedMs: Long = 0, val muted: Boolean = false,
    val payload: GroupSignal? = null, val camera: Boolean = false,
) {
    override fun toString() = "CallDeviceMove($step)"

    fun encode() = buildJsonObject {
        put("v", 1)
        put("step", step.name)
        put("call", call)
        put("nonce", nonce)
        put("group", group)
        put("video", video)
        if (device.isNotEmpty()) put("device", device)
        if (tag.isNotEmpty()) put("tag", tag)
        if (elapsedMs > 0) put("elapsed", elapsedMs)
        if (muted) put("muted", true)
        if (camera) put("camera", true)
        payload?.let { put("payload", Json.parseToJsonElement(it.encode())) }
    }.toString()

    fun sameMove(other: CallDeviceMove) = call == other.call && nonce == other.nonce &&
        group == other.group && video == other.video && camera == other.camera

    companion object {
        private fun String.uuid() = length == 36 && UUID.fromString(this).toString() == this
        fun decode(raw: String): CallDeviceMove? = try {
            require(raw.length in 1..GroupSignalMaxBytes && raw.encodeToByteArray().size <= GroupSignalMaxBytes)
            val data = Json.parseToJsonElement(raw).jsonObject
            fun field(k: String) = data.getValue(k).jsonPrimitive.also { require(it.isString) }.content
            fun flag(k: String) = data.getValue(k).jsonPrimitive.also { require(!it.isString) }.content.toBooleanStrict()
            require(data.getValue("v").toString() == "1")
            val step = MoveStep.valueOf(field("step"))
            val call = field("call").also { require(it.uuid()) }
            val nonce = field("nonce").also { require(it.uuid() && it != call) }
            val group = flag("group")
            val video = flag("video")
            val camera = "camera" in data && flag("camera")
            require(video || !camera)
            val device = if ("device" in data) field("device").also {
                require(it.length in 1..255 && it.isNotBlank() && it != "*" && it.none(Char::isISOControl))
            } else ""
            val tag = if ("tag" in data) field("tag").also { require(it.uuid() && it != nonce) } else ""
            val elapsed = data["elapsed"]?.toString()?.toLong()?.also { require(it in 0..Long.MAX_VALUE / 2) } ?: 0L
            val payload = data["payload"]?.let { requireNotNull(GroupSignal.decode(it.toString())) }
            if (payload != null) require(payload.call == call)
            when (step) {
                MoveStep.PREPARE -> require(device.isNotEmpty() && (!group || tag.isNotEmpty()) && payload == null)
                MoveStep.START -> if (group) {
                    require(payload != null && payload.kind == GroupSignalKind.STATE && payload.video == video &&
                        payload.started && payload.seats.size > 1 && payload.seats.size == payload.participantCount &&
                        payload.waiting == null && payload.ringSeconds == 0 && !payload.invitedRecipient)
                } else require(device.isNotEmpty() && payload == null)
                MoveStep.ICE, MoveStep.OFFER, MoveStep.ANSWER -> {
                    require(!group && payload != null && payload.kind.name == step.name &&
                        payload.link == nonce && payload.tag == nonce && payload.to == nonce)
                    if (step != MoveStep.ICE) require(payload.sdp.validSdp() && payload.sdp.isVideoCallInvite() == video)
                }
                else -> require(payload == null)
            }
            CallDeviceMove(step, call, nonce, group, video, device, tag, elapsed,
                "muted" in data && flag("muted"), payload, camera)
        } catch (_: Exception) { null }
    }
}

data class CallDeviceDelivery(val packet: GroupPacket, val data: CallDeviceMove) {
    override fun toString() = "CallDeviceDelivery(${data.step})"
}
