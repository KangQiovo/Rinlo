package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

private val announcementIdentifier = Regex("[0-9]{1,19}")

// A page can include both the HTML source and its Markdown fallback, plus JSON escaping.
internal const val AnnouncementResponseLimit = 5 * MaxAnnouncementBytes

private const val MinCachedBodyBytes = 32 * 1024
// The gateway accepts four revision hints. Keep the previous worst case of two HTML
// sources and two Markdown fallbacks, even when more single-format articles fit.
private const val MaxCachedBodyBytes = 4 * MaxAnnouncementBytes
private const val MaxBodyHints = 4
private val cacheableRevision = Regex("[1-9][0-9]{0,17}:[1-9][0-9]{0,15}")

internal class AnnouncementBody(val markdown: String, val html: String?) {
    private fun size(text: String): Int {
        check(text.length <= MaxAnnouncementBytes)
        return text.encodeToByteArray(throwOnInvalidSequence = true).size.also { check(it <= MaxAnnouncementBytes) }
    }
    val bytes = size(markdown) + (html?.let { size(it) } ?: 0)
}

/** One SDK owner, serialized by its announcementMutex. Never cache audience, timing or presentation. */
internal class AnnouncementBodyCache {
    var snapshot: Map<String, AnnouncementBody> = emptyMap()
        private set

    fun clear() { snapshot = emptyMap() }

    fun replacePage(cursor: String?, next: String?, received: Map<String, AnnouncementBody>) {
        // Cursor pages contain increasing IDs. Drop withdrawn or superseded bodies in the
        // refreshed interval, preserving entries belonging to other pages of this poll.
        val first = cursor?.toLong() ?: 0L
        val last = next?.toLong() ?: Long.MAX_VALUE
        val others = snapshot.filterKeys {
            val id = it.substringBefore(':').toLong()
            id <= first || id > last
        }
        val candidates = (others + received).entries
            .filter { it.value.bytes >= MinCachedBodyBytes && it.key.matches(cacheableRevision) }
            .sortedByDescending { it.value.bytes }
        snapshot = buildMap {
            var remaining = MaxCachedBodyBytes
            for ((revision, body) in candidates) {
                if (size == MaxBodyHints) break
                if (body.bytes > remaining) continue
                put(revision, body)
                remaining -= body.bytes
            }
        }
    }
}

internal fun JsonObject.announcementBody(key: String, known: Map<String, AnnouncementBody>): AnnouncementBody {
    if (get("bodyUnchanged")?.jsonPrimitive?.let { !it.isString && it.booleanOrNull == true } == true) {
        check("html" !in this && "markdown" !in this)
        return checkNotNull(known[key])
    }
    fun text(name: String) = getValue(name).jsonPrimitive.let { check(it.isString); it.content }
    return AnnouncementBody(text("markdown"), get("html")?.takeUnless { it is JsonNull }
        ?.let { text("html").ifEmpty { null } })
}

internal data class AnnouncementDisplay(val mode: String, val seconds: Int, val opacity: Int)

/** Apply the same wire rules to the inbox, admin list, preview and save receipt. */
internal fun JsonObject.announcementDisplay(): AnnouncementDisplay {
    val mode = get("displayMode")?.jsonPrimitive?.let { check(it.isString); it.content } ?: "dialog"
    if (mode == "dialog" || mode == "banner") return AnnouncementDisplay(mode, 15, 100)
    check(mode == "page")
    fun bounded(name: String, range: IntRange, default: Int): Int {
        val value = get(name)?.jsonPrimitive ?: return default
        check(!value.isString)
        return value.content.toInt().also { check(it in range) }
    }
    return AnnouncementDisplay(mode, bounded("pageSeconds", 1..300, 15), bounded("pageOpacity", 10..100, 100))
}

internal suspend fun MatrixClientServerApiBaseClient.activeAnnouncementPage(
    cursor: String?, cache: AnnouncementBodyCache? = null, inbox: Boolean = false,
): ManagedAnnouncementPage {
    require(cursor == null || cursor.matches(announcementIdentifier))
    val known = cache?.snapshot.orEmpty()
    return baseClient.prepareGet("/_rinlo/client/v1/announcements") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        timeout { requestTimeoutMillis = 20_000 }
        retry { maxRetries = 0 }
        if (inbox) parameter("placement", "inbox")
        if (cursor != null) parameter("cursor", cursor)
        header("X-Rinlo-Announcement-HTML", "2")
        if (known.isNotEmpty()) header("X-Rinlo-Announcement-Known", known.keys.joinToString(","))
    }.execute { response ->
        response.requireGatewayJson()
        val bytes = response.bodyAsChannel().readRemaining(AnnouncementResponseLimit + 1L).readByteArray()
        val payload = try {
            check(bytes.size in 1..AnnouncementResponseLimit)
            Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        } finally {
            bytes.fill(0)
        }
        val rows = payload.getValue("items") as JsonArray
        val nextCursor = payload["nextCursor"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
        check(nextCursor == null || nextCursor.matches(announcementIdentifier))
        val serverTime = payload.positiveLong("serverTime")
        val nextStartAt = (payload["nextStartAt"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?.takeIf { cursor == null && it > serverTime }
        val received = mutableMapOf<String, AnnouncementBody>()
        ManagedAnnouncementPage(
            items = rows.map { row ->
                val item = row.jsonObject
                val display = item.announcementDisplay()
                check((display.mode == "banner") == inbox)
                fun field(name: String, default: String) = item[name]?.jsonPrimitive
                    ?.let { check(it.isString); it.content } ?: default
                val id = item.getValue("id").jsonPrimitive.content.also { check(it.matches(announcementIdentifier)) }
                val revision = item.positiveLong("revision")
                val key = "$id:$revision"
                val body = item.announcementBody(key, known)
                received[key] = body
                ManagedAnnouncement(
                    id = id,
                    revision = revision,
                    title = item.getValue("title").jsonPrimitive.content,
                    markdown = body.markdown,
                    startAt = item.positiveLong("startAt"),
                    endAt = item.positiveLong("endAt"),
                    closeAfter = item["closeAfter"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content?.toLong(),
                    html = body.html,
                    newYear2027 = (item["newYear2027"] as? JsonPrimitive)
                        ?.takeUnless { it.isString }?.booleanOrNull == true,
                    newYearSeconds = (item["newYearSeconds"] as? JsonPrimitive)?.takeUnless { it.isString }
                        ?.longOrNull?.takeIf { it in 1L..300L }?.toInt() ?: 20,
                    newYearText = (item["newYearText"] as? JsonPrimitive)?.takeIf { it.isString }
                        ?.content?.takeIf(::validFireworkText)?.fireworkCaption() ?: DefaultFireworkText,
                    notifyAt = (item["notifyAt"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull,
                    displayMode = display.mode,
                    pageSeconds = display.seconds,
                    pageOpacity = display.opacity,
                    bannerSubtitle = field("bannerSubtitle", ""),
                    bannerAction = field("bannerAction", "none"),
                    bannerUrl = field("bannerUrl", ""),
                ).also { announcement ->
                    if (inbox) {
                        check(validBannerTitle(announcement.title) && validBannerSubtitle(announcement.bannerSubtitle))
                        check(announcement.closeAfter == null && announcement.notifyAt == null && !announcement.newYear2027)
                        check(when (announcement.bannerAction) {
                            "none", "activity" -> announcement.bannerUrl.isEmpty()
                            "url" -> validBannerUrl(announcement.bannerUrl)
                            else -> false
                        })
                    }
                    check(announcement.endAt > announcement.startAt)
                    check(announcement.closeAfter == null || announcement.closeAfter in announcement.startAt..announcement.endAt)
                    check(display.mode != "page" || announcement.closeAfter == null ||
                        announcement.closeAfter - announcement.startAt <= display.seconds * 1_000L)
                    check(announcement.notifyAt == null || announcement.notifyAt in announcement.startAt until announcement.endAt)
                }
            },
            nextCursor = nextCursor,
            serverTime = serverTime,
            nextStartAt = nextStartAt,
            nextNotifyAt = (payload["nextNotifyAt"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                ?.takeIf { cursor == null && it > serverTime },
        ).also { cache?.replacePage(cursor, nextCursor, received) }
    }
}

private fun JsonObject.positiveLong(key: String): Long = getValue(key).jsonPrimitive.content.toLong().also { check(it > 0) }
