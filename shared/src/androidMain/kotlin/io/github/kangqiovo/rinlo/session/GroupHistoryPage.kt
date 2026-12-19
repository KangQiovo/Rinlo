package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.m.room.RoomMessageEventContent
import de.connect2x.trixnity.core.serialization.createMatrixEventJson
import de.connect2x.trixnity.core.serialization.events.EventContentSerializerMappings
import de.connect2x.trixnity.core.serialization.events.default
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

internal const val HistoryCopyPrefix = "history:"
internal const val HistoryPageCount = 24
private const val PartSize = 20_000
private const val MaxParts = 5
// Matrix encodes required discriminator defaults such as m.text's msgtype.
private val messageJson = createMatrixEventJson(EventContentSerializerMappings.default)

// Only application content travels inside the SDK's Olm channel. No original unsigned
// metadata, sender keys, Matrix session keys or alleged room events are accepted.
internal class HistoryRow(
    val id: String, val sender: String, val time: Long, val content: RoomMessageEventContent,
) {
    fun encode() = buildJsonObject {
        put("id", id)
        put("sender", sender)
        put("time", time)
        put("content", messageJson.encodeToJsonElement(RoomMessageEventContent.serializer(), content))
    }
    override fun toString() = "HistoryRow(redacted)"
}

internal class HistoryPage(
    val rows: List<HistoryRow>, val next: String?, val incomplete: Boolean,
) {
    fun split(request: String): List<String> {
        require(rows.size <= HistoryPageCount)
        val bytes = buildJsonObject {
            put("rows", JsonArray(rows.map { it.encode() }))
            put("next", next.orEmpty())
            put("incomplete", incomplete)
        }.toString().encodeToByteArray()
        require(bytes.size <= MaxParts * PartSize)
        val parts = (bytes.size + PartSize - 1) / PartSize
        return List(parts) { index ->
            val from = index * PartSize
            val part = bytes.copyOfRange(from, minOf(bytes.size, from + PartSize))
            buildJsonObject {
                put("request", request)
                put("index", index)
                put("parts", parts)
                put("data", Base64.getEncoder().encodeToString(part))
            }.toString()
        }
    }
    override fun toString() = "HistoryPage(redacted)"
}

private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.also { require(it.isString) }.content
private fun JsonObject.cursor(key: String) = text(key).takeIf { it.isNotEmpty() }?.also {
    require(it.length <= 255 && EventId.isValid(it))
}

internal class HistoryRequest(val join: String, val after: String?, val id: String = UUID.randomUUID().toString()) {
    fun encode() = buildJsonObject {
        put("request", id)
        put("join", join)
        put("after", after.orEmpty())
    }.toString()
    override fun toString() = "HistoryRequest(redacted)"

    companion object {
        fun read(raw: JsonObject): HistoryRequest {
            require(raw.size == 3)
            val id = raw.text("request")
            require(id.length == 36 && UUID.fromString(id).toString() == id)
            return HistoryRequest(requireNotNull(raw.cursor("join")), raw.cursor("after"), id)
        }
    }
}

/** Reassemble one reply from one verified moderator device, including an unusually large
 * formatted body. Parts can arrive in any order. An incomplete reply never advances a cursor. */
internal class HistoryParts {
    private var total = 0
    private val data = mutableMapOf<Int, ByteArray>()

    fun add(part: JsonObject, request: HistoryRequest, domain: String, before: Long): HistoryPage? {
        require(part.size == 4 && part.text("request") == request.id)
        val count = part.getValue("parts").jsonPrimitive.int
        val index = part.getValue("index").jsonPrimitive.int
        require(count in 1..MaxParts && index in 0 until count && (total == 0 || total == count))
        total = count
        val chunk = Base64.getDecoder().decode(part.text("data"))
        require(chunk.size in 1..PartSize && (index == count - 1 || chunk.size == PartSize))
        val previous = data.putIfAbsent(index, chunk)
        require(previous == null || previous.contentEquals(chunk))
        if (data.size != count) return null
        val bytes = ByteArray(data.values.sumOf { it.size })
        for (position in 0 until count) data.getValue(position).copyInto(bytes, position * PartSize)
        val result = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        val next = result.cursor("next")
        require(result.size == 3 && (next == null || (next != request.after && next != request.join)))
        val seen = mutableSetOf<String>()
        val rows = result.getValue("rows").jsonArray.also { require(it.size <= HistoryPageCount) }.map { item ->
            val entry = item.jsonObject
            val id = requireNotNull(entry.cursor("id"))
            val sender = entry.text("sender")
            val time = entry.getValue("time").jsonPrimitive.long
            require(entry.size == 4 && id != request.after && id != request.join && seen.add(id))
            require(sender.length <= 255 && UserId.isValid(sender) && UserId(sender).domain == domain)
            require(time in 1..before)
            HistoryRow(id, sender, time, messageJson.decodeFromJsonElement(
                RoomMessageEventContent.serializer(), entry.getValue("content"),
            ))
        }
        return HistoryPage(rows, next, result.getValue("incomplete").jsonPrimitive.boolean)
    }
}
