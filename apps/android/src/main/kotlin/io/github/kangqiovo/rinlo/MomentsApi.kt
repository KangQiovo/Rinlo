package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.chat.MomentsPostLink
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.MomentUploadControl
import io.github.kangqiovo.rinlo.session.MomentsResponse
import io.github.kangqiovo.rinlo.session.validatedClientVersion
import io.github.kangqiovo.rinlo.session.momentsMediaByteLimit
import io.github.kangqiovo.rinlo.ui.*
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class MomentsRequestFailure(
    val issue: MomentsIssue,
    val retryable: Boolean = issue == MomentsIssue.UNAVAILABLE,
    val status: Int? = null,
) : Exception("Moments request failed")

internal data class MomentsResults<T>(val values: List<T>, val cursor: String?)

internal const val PresenceLookupBatchSize = 16

// Debug is already a separate channel. A numbered RC on the release build type must
// keep its suffix, including when a developer builds that candidate with Debug enabled.
internal fun displayBuildVersion(name: String, type: String): String? = validatedClientVersion(
    when (type) {
        "debug" -> name.removeSuffix("-debug")
        "beta" -> name.removeSuffix("-beta")
        else -> name
    }
)
internal val localClientVersion = displayBuildVersion(BuildConfig.VERSION_NAME, BuildConfig.BUILD_TYPE)
internal val localClientChannel = presenceBuildChannel(BuildConfig.BUILD_TYPE)

internal fun presenceBuildChannel(buildType: String): String? =
    buildType.takeIf { it == "release" || it == "debug" || it == "beta" }

internal data class PresenceClientLease(val client: PresenceClient, val until: Long)

internal fun JSONObject.presenceClients(until: Long?): List<PresenceClientLease> {
    val clients = optJSONArray("clients") ?: return emptyList()
    if (until == null) return emptyList()
    return buildList {
        for (index in 0 until clients.length()) {
            val item = clients.optJSONObject(index) ?: continue
            val end = item.positiveTimestamp("leaseUntil")?.takeIf { it <= until } ?: continue
            val platform = PresencePlatform.entries.firstOrNull {
                it.name.equals(item.optString("platform"), ignoreCase = true)
            } ?: continue
            val channel = presenceBuildChannel(item.optString("channel")).takeIf { platform == PresencePlatform.ANDROID }
            val model = (item.opt("modelName") as? String)?.trim()?.takeIf { value ->
                value.length in 1..96 && !value.equals("unknown", true) &&
                    value.none { it.isISOControl() || it.category == CharCategory.FORMAT }
            }
            val network = PresenceNetwork.read(item.opt("networkType") as? String, item.opt("carrierName") as? String)
            val version = if (platform == PresencePlatform.ANDROID)
                validatedClientVersion(item.opt("version") as? String) else null
            add(PresenceClientLease(PresenceClient(platform, channel, model, network?.type, network?.carrier, version), end))
        }
    }
}

internal data class MomentsPresenceObservation(
    val status: RinloPresenceStatus,
    val leaseUntil: Long?,
    val vpnLeaseUntil: Long?,
    val aiLeaseUntil: Long?,
    val clients: List<PresenceClientLease> = emptyList(),
)

internal data class MomentsPresenceBatch(
    val statuses: Map<String, MomentsPresenceObservation>,
    val serverNow: Long?,
)

// This response can only prompt a fresh, authenticated profile read. Never apply it as user input.
internal class OwnProfileHint(private val display: String, private val pending: Boolean) {
    fun needsRead(profile: NicknameProfile): Boolean =
        !profile.saving && (pending || !profile.loaded || profile.value != display)
}

internal fun JSONObject.ownProfileHint(): OwnProfileHint? {
    val hint = optJSONObject("ownProfile") ?: return null
    val display = (hint.opt("nickname") as? String)?.takeIf { it.isNotBlank() } ?: return null
    return OwnProfileHint(display, hint.opt("pending") as? Boolean ?: return null)
}

/** Only this owner's sequential heartbeat writer can change the protocol fallback.
 * Older gateways may reject new fields during a rolling deployment. */
internal class PresenceHeartbeat(
    private val clock: () -> Long = android.os.SystemClock::elapsedRealtime,
) {
    private var legacyUntil = 0L

    suspend fun write(status: ForegroundPresence, send: suspend (JSONObject) -> JSONObject): JSONObject {
        fun payload(extended: Boolean) = JSONObject().apply {
            put("online", status.online)
            if (status.online) {
                if (status.vpnInChat) put("vpnInChat", true)
                if (status.idle) put("idle", true)
                localClientChannel?.let { put("channel", it) }
                if (extended) {
                    localClientVersion?.let { put("version", it) }
                    put("shortLease", true)
                    status.network?.let { network ->
                        put("networkType", network.type)
                        network.carrier?.let { put("carrierName", it) }
                    }
                }
            }
        }
        if (!status.online || clock() < legacyUntil) return send(payload(false))
        return try {
            send(payload(true))
        } catch (error: MomentsRequestFailure) {
            if (error.status != 400) throw error
            send(payload(false)).also { legacyUntil = clock() + 300_000L }
        }
    }
}

internal class MomentsApi(private val session: AndroidMatrixSession) {
    private val heartbeat = PresenceHeartbeat()

    suspend fun publishOrigin(ownerId: String): MomentsPublishOrigin {
        val response = json(listOf("publish-region"))
        return MomentsPublishOrigin(ownerId, (response.opt("publishRegion") as? String).asMomentsRegion(),
            vpn = response.opt("publishVpn") == true)
    }

    suspend fun feed(
        author: String? = null, cursor: String? = null, viewerId: String? = null,
    ): MomentsResults<MomentsPost> {
        val query = buildMap {
            if (author != null) put("author", author)
            if (cursor != null) put("cursor", cursor)
        }
        val ownProfile = author?.takeIf { it.isNotBlank() && it == viewerId }
        return json(listOf("feed"), query).page { it.feedPost(ownProfile) }
    }

    suspend fun search(route: MomentsRoute.Search, cursor: String?): MomentsResults<MomentsPost> {
        val body = JSONObject().put("author", route.userId).put("q", route.query)
        if (cursor != null) body.put("cursor", cursor)
        return json(listOf("search"), payload = body).searchedPosts(route.userId)
    }

    suspend fun post(id: String): MomentsPost = json(listOf("posts", id)).post().also {
        if (it.id != id) throw MomentsRequestFailure(MomentsIssue.ACCESS)
    }

    /** No bearer capability is sent in the message. Older gateways only support read-time checks. */
    suspend fun authorizePostReference(id: String, recipient: String? = null) {
        val snapshot = json(listOf("posts", id))
        if (snapshot.getString("id") != id) throw MomentsRequestFailure(MomentsIssue.ACCESS)
        if (recipient == null) return
        if (snapshot.opt("canCheckShare") == true) {
            val result = json(listOf("posts", id, "share"), payload = JSONObject().put("userId", recipient))
            if (result.getString("id") != id) throw MomentsRequestFailure(MomentsIssue.ACCESS)
        } else if (snapshot.optString("visibility") == "selected" && snapshot.has("selectedUsers") &&
            snapshot.post().selectedUsers.let { it.isNotEmpty() && recipient !in it }
        ) throw MomentsRequestFailure(MomentsIssue.ACCESS)
    }

    suspend fun authorizePostExport(post: MomentsPost): String? {
        val result = json(listOf("posts", post.id), mapOf("export" to "1"))
        val media = result.getJSONArray("mediaIds")
        check(post.mayRequestPostShare && result.getString("id") == post.id &&
            result.getString("text") == post.text && result.location() == post.location &&
            media.length() == post.attachments.size && post.attachments.withIndex().all { (index, attachment) ->
                media.getString(index) == attachment.id
            })
        return result.optString("public_url").takeIf {
            it.startsWith("https://" + io.github.kangqiovo.rinlo.session.RINLO_SERVER_NAME + "/moments/share/") &&
                it.substringAfter("/moments/share/").matches(Regex("[A-Za-z0-9_-]{43}"))
        }
    }

    suspend fun comments(postId: String, cursor: String? = null, replyTo: String? = null): MomentsResults<MomentsComment> =
        json(listOf("posts", postId, "comments"), cursorQuery(cursor) +
            replyTo?.let { mapOf("replyTo" to it) }.orEmpty()).page(JSONObject::comment)

    suspend fun comment(postId: String, id: String): MomentsComment =
        json(listOf("posts", postId, "comments", id)).comment()

    suspend fun profile(userId: String): MomentsProfile =
        json(listOf("profiles", userId)).momentsProfile()

    suspend fun saveProfile(draft: MomentsProfileDraft): MomentsProfile {
        val bio = normalizeMomentsProfileBio(draft.bio) ?: throw MomentsRequestFailure(MomentsIssue.INVALID)
        return json(listOf("profiles", "me", "details"), payload = JSONObject()
            .put("bio", bio.takeIf(String::isNotEmpty) ?: JSONObject.NULL)
            .put("gender", draft.gender?.wireValue ?: JSONObject.NULL)).momentsProfile()
    }

    suspend fun openingActivity(): Pair<MomentsResults<MomentsActivity>, RinloNoticeCounts> =
        MomentsActivityApi { _, _, _ -> session.openingMomentsActivity() }.page(null)

    suspend fun activity(cursor: String? = null): Pair<MomentsResults<MomentsActivity>, RinloNoticeCounts> =
        activityInbox.page(cursor)

    private val activityInbox = MomentsActivityApi { segments, query, body ->
        session.momentsRequest(segments, query, jsonBody = body)
    }

    suspend fun counts(): RinloNoticeCounts = activityInbox.counts()

    // Selection can include the entire directory. Build and encode the array and
    // read the acknowledgement off the UI thread for both create and edit.
    private suspend fun submitAudience(path: List<String>, draft: MomentsDraft, fields: JSONObject.() -> Unit): JSONObject {
        return withContext(Dispatchers.Default) {
            val payload = JSONObject().apply(fields)
            payload.put("visibility", draft.visibility.name.lowercase())
            val selected = JSONArray()
            if (draft.visibility == MomentsVisibility.SELECTED) {
                for (user in draft.selectedUsers) selected.put(user)
            }
            json(path, payload = payload.put("selectedUsers", selected))
        }
    }

    suspend fun reviewPublication(txnId: String, owner: String, repostId: String?): DraftReview {
        val result = try {
            json(listOf("posts", "review"), payload = JSONObject().put("clientTxnId", txnId))
        } catch (failure: MomentsRequestFailure) {
            if (failure.status != 404) throw failure
            // Old gateways cannot stop an in-flight POST. Keep the original transaction
            // and require a separate manual check if the read-only lookup is inconclusive.
            return if (publicationConfirmed(txnId, owner, repostId)) DraftReview.PUBLISHED else DraftReview.LEGACY
        }
        return result.draftReview(txnId, owner, repostId)
    }

    suspend fun publicationConfirmed(txnId: String, owner: String, repostId: String?): Boolean {
        val receipt = try {
            json(listOf("posts", "receipt"), payload = JSONObject().put("clientTxnId", txnId))
        } catch (failure: MomentsRequestFailure) {
            // An older gateway still deduplicates the POST by transaction.
            if (failure.status == 404) return false
            throw failure
        }
        return receipt.confirmsPublication(txnId, owner, repostId)
    }

    suspend fun publish(draft: MomentsDraft, repost: MomentsReference?, txnId: String, owner: String) {
        submitAudience(listOf("posts"), draft) {
            if (localClientVersion != null && localClientChannel != null) {
                put("clientVersion", localClientVersion)
                put("clientChannel", localClientChannel)
            }
            put("text", draft.text)
            setDraftAttachments(draft)
            draft.location?.let { point ->
                put("location", JSONObject().put("latitude", point.latitude).put("longitude", point.longitude))
            }
            if (repost != null) put("repostId", repost.id)
            put("clientTxnId", txnId)
        }.requirePublishedPost(owner, repost?.id)
    }

    suspend fun reply(postId: String, draft: MomentsDraft, txnId: String) {
        json(listOf("posts", postId, "comments"), payload = JSONObject().apply {
            put("text", draft.text)
            setDraftAttachments(draft)
            draft.replyTo?.let { put("replyTo", it.id) }
            put("clientTxnId", txnId)
        })
    }

    suspend fun like(postId: String, liked: Boolean) {
        json(listOf("posts", postId, "like"), payload = JSONObject().put("liked", liked))
    }

    suspend fun visibility(postId: String, draft: MomentsDraft) {
        submitAudience(listOf("posts", postId, "visibility"), draft) {}
    }

    suspend fun deletePost(postId: String) {
        json(listOf("posts", postId, "delete"), payload = JSONObject()).requirePostDeletion()
    }

    suspend fun markActivityRead(target: MomentsReadTarget, onRemoved: (String) -> Unit): RinloNoticeCounts =
        activityInbox.markRead(target, onRemoved)

    suspend fun presence(status: ForegroundPresence): OwnProfileHint? =
        heartbeat.write(status) { json(listOf("presence"), payload = it) }.ownProfileHint()

    suspend fun assistancePresence(active: Boolean) {
        json(listOf("presence", "assistance"), payload = JSONObject().put("active", active))
    }

    suspend fun presenceSharing(): Boolean = json(listOf("presence", "settings")).presenceEnabled()

    suspend fun setPresenceSharing(enabled: Boolean): Boolean =
        json(listOf("presence", "settings"), payload = JSONObject().put("enabled", enabled)).presenceEnabled()

    suspend fun lookupPresence(userIds: Set<String>): MomentsPresenceBatch {
        require(userIds.size in 1..PresenceLookupBatchSize)
        val response = json(listOf("presence", "lookup"), payload = JSONObject().put("userIds", JSONArray(userIds)))
        val statuses = response.getJSONArray("statuses")
        check(statuses.length() <= userIds.size)
        val observations = buildMap {
            val seen = mutableSetOf<String>()
            for (index in 0 until statuses.length()) {
                val entry = statuses.getJSONObject(index)
                val userId = entry.getString("userId")
                check(userId in userIds && seen.add(userId))
                val online = entry.opt("online") as? Boolean ?: continue
                val leaseUntil = entry.positiveTimestamp("leaseUntil")
                if (online && leaseUntil == null) continue
                val vpnLeaseUntil = entry.positiveTimestamp("vpnLeaseUntil")?.takeIf {
                    online && entry.opt("vpnInChat") == true && leaseUntil != null && it <= leaseUntil
                }
                val aiLeaseUntil = entry.positiveTimestamp("aiLeaseUntil")?.takeIf { entry.opt("aiActive") == true }
                put(userId, MomentsPresenceObservation(
                    RinloPresenceStatus(online, entry.positiveTimestamp("lastSeenAt"), vpnInChat = vpnLeaseUntil != null,
                        idle = online && entry.opt("idle") == true, aiActive = aiLeaseUntil != null,
                        restriction = entry.publicAccountRestriction()),
                    leaseUntil, vpnLeaseUntil, aiLeaseUntil, entry.presenceClients(leaseUntil.takeIf { online }),
                ))
            }
        }
        return MomentsPresenceBatch(observations, response.positiveTimestamp("serverNow"))
    }

    suspend fun setBanner(imageId: String?) {
        json(listOf("profiles", "me", "banner"), payload = JSONObject().put("imageId", imageId ?: JSONObject.NULL))
    }

    suspend fun upload(bytes: ByteArray): String = session.momentsRequest(listOf("media"), image = bytes)
        .checked().parseJson().getString("id")

    suspend fun media(id: String, coverOnly: Boolean = false): ByteArray =
        session.momentsRequest(listOf("media", id), download = true, coverOnly = coverOnly).checked()

    suspend fun uploadMedia(
        contentType: String,
        size: Long,
        openSource: () -> InputStream,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        banner: Boolean = false,
    ): MomentsMediaReference {
        val limit = momentsMediaByteLimit(contentType) ?: throw MomentsRequestFailure(MomentsIssue.IMAGE)
        if (size !in 1..limit.toLong()) throw MomentsRequestFailure(MomentsIssue.IMAGE)
        return session.uploadMomentsMedia(contentType, size, openSource, onProgress, banner)
            .checked().parseJson().mediaReference()
            .also { check(it.contentType == contentType && it.size == size) }
    }

    suspend fun downloadMedia(
        attachment: MomentsMediaReference,
        destination: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ) {
        val status = session.downloadMomentsMedia(attachment.id, attachment.contentType, attachment.size, destination, onProgress)
        if (status !in 200..299) throw MomentsRequestFailure(status.momentsIssue())
    }

    suspend fun readVideoRange(media: MomentsMediaReference, offset: Long, size: Int, cover: Boolean = false): ByteArray {
        require(media.kind == MomentsMediaKind.VIDEO && media.contentType == "video/mp4")
        return session.readMomentsVideoRange(media.id, requireNotNull(media.size), offset, size, cover)
    }

    suspend fun processVideo(
        source: MomentsMediaReference, progress: (Int?) -> Unit,
    ): MomentsMediaReference {
        require(source.kind == MomentsMediaKind.VIDEO && momentsMediaIdPattern.matches(source.id))
        // Network loss after the upload must not force a second 500 MiB transfer.
        return kotlinx.coroutines.withTimeoutOrNull(20 * 60_000L) {
            var failures = 0
            var ready: MomentsMediaReference? = null
            val control = kotlinx.coroutines.currentCoroutineContext()[MomentUploadControl]
            while (ready == null) {
                control?.checkpoint()
                val body = try {
                    json(listOf("media", source.id, "optimize"), payload = JSONObject()).also { failures = 0 }
                } catch (e: MomentsRequestFailure) {
                    if (!e.retryable || ++failures > 3) throw e
                    kotlinx.coroutines.delay(2000L * failures)
                    continue
                }
                control?.checkpoint()
                when (body.getString("status")) {
                    "ready" -> ready = body.getJSONObject("media").mediaReference().also {
                        check(it.kind == MomentsMediaKind.VIDEO && it.id == source.id)
                    }
                    "pending" -> {
                        progress(body.optInt("progress", -1).takeIf { it in 0..99 })
                        kotlinx.coroutines.delay(body.optLong("retryMs", 2500L).coerceIn(1000L, 10000L))
                    }
                    else -> throw MomentsRequestFailure(MomentsIssue.MEDIA)
                }
            }
            ready
        } ?: throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
    }

    suspend fun authorizeShare(id: String, userId: String) {
        val response = json(listOf("media", id, "share"), payload = JSONObject().put("userId", userId))
        check(response.getString("id") == id)
    }

    suspend fun exportMedia(id: String, attachment: MomentsMediaReference?, destination: File): String {
        val exported = session.exportMomentsMedia(id, attachment?.contentType, attachment?.size, destination)
        if (exported.status !in 200..299) throw MomentsRequestFailure(exported.status.momentsIssue())
        confirmMediaExport(id)
        return checkNotNull(exported.mimeType)
    }

    suspend fun confirmMediaExport(id: String) {
        val confirmation = json(listOf("media", id), query = mapOf("export" to "check"))
        check(confirmation.getString("id") == id)
    }

    private suspend fun json(
        segments: List<String>,
        query: Map<String, String> = emptyMap(),
        payload: JSONObject? = null,
    ): JSONObject = session.momentsRequest(segments, query, jsonBody = payload?.toString()).checked().parseJson()
}

internal fun MomentsResponse.checked(): ByteArray {
    if (status in 200..299) return bytes
    val issue = if (contentBlocked) MomentsIssue.CONTENT_BLOCKED else status.momentsIssue()
    bytes.fill(0)
    throw MomentsRequestFailure(issue, status == 408 || status == 429 || status in 500..599, status)
}

private fun Int.momentsIssue() = when (this) {
    403, 404 -> MomentsIssue.ACCESS
    400, 409 -> MomentsIssue.INVALID
    413, 415 -> MomentsIssue.IMAGE
    else -> MomentsIssue.UNAVAILABLE
}

private fun ByteArray.parseJson(): JSONObject = try {
    if (isEmpty()) JSONObject() else JSONObject(toString(Charsets.UTF_8))
} finally {
    fill(0)
}

private fun cursorQuery(cursor: String?) = cursor?.let { mapOf("cursor" to it) }.orEmpty()

private fun JSONObject.optionalString(key: String): String? =
    if (isNull(key)) null else getString(key).takeIf(String::isNotEmpty)

private fun JSONObject.requirePostIdAndAuthor(author: Any?, owner: String) {
    val id = opt("id") as? String
    if (id == null || MomentsPostLink.create(id) == null || owner.isBlank() || author != owner) {
        throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
    }
}

internal fun JSONObject.requirePublishedPost(owner: String, repostId: String?) {
    requirePostIdAndAuthor(optJSONObject("author")?.opt("userId"), owner)
    val matchingSource = if (repostId == null) isNull("repost") else optJSONObject("repost")?.opt("id") == repostId
    if (!matchingSource || (opt("createdAt") as? Number)?.toLong()?.let { it > 0 } != true ||
        opt("text") !is String) throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
}

internal fun JSONObject.draftReview(transaction: String, owner: String, repostId: String?): DraftReview {
    if (length() == 4 && opt("published") == false && opt("retired") == true &&
        opt("clientTxnId") == transaction && opt("authorId") == owner) return DraftReview.EDITABLE
    if (confirmsPublication(transaction, owner, repostId)) return DraftReview.PUBLISHED
    throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
}

internal fun JSONObject.confirmsPublication(transaction: String, owner: String, repostId: String?): Boolean {
    if (opt("published") == false && length() == 1) return false
    requirePostIdAndAuthor(opt("authorId"), owner)
    if (opt("published") != true || opt("clientTxnId") != transaction || !has("repostId") ||
        (if (repostId == null) !isNull("repostId") else opt("repostId") != repostId)) {
        throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
    }
    return true
}

internal fun JSONObject.requirePostDeletion() {
    if (length() != 1 || opt("deleted") != true) throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
}

private fun JSONObject.presenceEnabled(): Boolean =
    (opt("enabled") as? Boolean) ?: throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)

private fun JSONObject.positiveTimestamp(key: String): Long? = when (val value = opt(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}?.takeIf { it > 0 }

/** Regular pages, polls and read acknowledgements all carry the same authoritative totals. */
internal class MomentsActivityApi(
    private val request: suspend (List<String>, Map<String, String>, String?) -> MomentsResponse,
) {
    private suspend fun call(
        path: List<String>, query: Map<String, String> = emptyMap(), payload: JSONObject? = null,
    ): JSONObject {
        val bytes = request(path, query, payload?.toString()).checked()
        val json = try {
            bytes.parseJson()
        } catch (_: JSONException) {
            throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
        }
        // Do not clear every badge on a truncated, empty or contradictory success response.
        fun count(key: String): Long = when (val value = json.opt(key)) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }?.takeIf { it in 0L..Int.MAX_VALUE.toLong() } ?: throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
        val total = count("unreadCount")
        val required = listOf("likeCount", "commentCount", "replyCount", "repostCount")
        val optional = listOf("mentionCount", "moderationCount")
        val sum = required.sumOf(::count) + optional.filter(json::has).sumOf(::count)
        if (total != sum) throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
        return json
    }

    suspend fun page(cursor: String?): Pair<MomentsResults<MomentsActivity>, RinloNoticeCounts> {
        val data = call(listOf("activity"), cursorQuery(cursor))
        // Missing rows or an unknown type are not proof that a deleted boundary has no older items.
        return try {
            data.activityPage().also { (page, _) ->
                if (page.values.any { (it.id.toLongOrNull() ?: 0L) <= 0L }) {
                    throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
                }
            }
        } catch (_: JSONException) {
            throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
        } catch (_: IllegalArgumentException) {
            throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
        }
    }

    suspend fun counts(): RinloNoticeCounts = call(listOf("activity", "count")).activityCounts()

    suspend fun markRead(target: MomentsReadTarget, onRemoved: (String) -> Unit): RinloNoticeCounts {
        val field = if (target.through) "through" else "activityId"
        var marker = target.id
        // A like can disappear between the opening page and this request. Only
        // move backwards, never fetch a fresh first page to redefine the request.
        repeat(2) {
            try {
                return call(listOf("activity", "read"), payload = JSONObject().put(field, marker)).activityCounts()
            } catch (failure: MomentsRequestFailure) {
                if (failure.status != 404) throw failure
                onRemoved(marker)
                if (!target.through) return counts()
                val (older, counts) = page(marker)
                val next = older.values.firstOrNull()?.id ?: return counts
                if (counts.activity == 0) return counts
                if (next.toLongOrNull()?.let { it > 0 && it < marker.toLong() } != true) {
                    throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
                }
                marker = next
            }
        }
        // Under rapid removal the next successful poll retries the original bound.
        throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
    }
}

internal fun JSONObject.activityPage() = page(JSONObject::activity) to activityCounts()

private fun JSONObject.activityCounts() = RinloNoticeCounts(
    likes = optInt("likeCount").coerceAtLeast(0),
    comments = optInt("commentCount").coerceAtLeast(0),
    replies = optInt("replyCount").coerceAtLeast(0),
    reposts = optInt("repostCount").coerceAtLeast(0),
    mentions = optInt("mentionCount", 0).coerceAtLeast(0),
    moderation = optInt("moderationCount", 0).coerceAtLeast(0),
    oldestUnreadActivityId = optionalString("oldestUnreadId")?.toLongOrNull()?.takeIf { it > 0 },
)

private inline fun <T> JSONArray.mapObjects(convert: (JSONObject) -> T): List<T> =
    List(length()) { convert(getJSONObject(it)) }

private inline fun <T> JSONObject.page(convert: (JSONObject) -> T): MomentsResults<T> =
    MomentsResults(getJSONArray("items").mapObjects(convert), optionalString("nextCursor"))

internal fun JSONObject.searchedPosts(author: String): MomentsResults<MomentsPost> =
    page { entry ->
        if (entry.optBoolean("deletionOnly")) throw MomentsRequestFailure(MomentsIssue.ACCESS)
        entry.post().also { if (it.author.userId != author) throw MomentsRequestFailure(MomentsIssue.ACCESS) }
    }

private val momentsMediaIdPattern = Regex("[a-f0-9]{32}")

private fun JSONObject.setDraftAttachments(draft: MomentsDraft) {
    check(draft.localMedia.isEmpty())
    val ids = if (draft.media.isEmpty()) draft.imageIds else draft.media.map(MomentsMediaReference::id)
    if (ids.size > MOMENTS_ATTACHMENT_LIMIT || ids.distinct().size != ids.size || !ids.all(momentsMediaIdPattern::matches)) {
        throw MomentsRequestFailure(MomentsIssue.INVALID)
    }
    if (draft.media.isNotEmpty() && draft.imageIds.isNotEmpty()) {
        val stillIds = draft.media.filter { it.kind == MomentsMediaKind.IMAGE }.map(MomentsMediaReference::id)
        if (draft.imageIds != stillIds) throw MomentsRequestFailure(MomentsIssue.INVALID)
    }
    put(if (draft.media.isNotEmpty()) "mediaIds" else "imageIds", JSONArray(ids))
}

private fun JSONObject.imageIds(): List<String> = optJSONArray("imageIds")?.let { images ->
    check(images.length() <= MOMENTS_ATTACHMENT_LIMIT)
    List(images.length()) { images.getString(it) }
}.orEmpty()

private fun JSONObject.mediaReferences(): List<MomentsMediaReference> = optJSONArray("media")?.let { attachments ->
    check(attachments.length() <= MOMENTS_ATTACHMENT_LIMIT)
    attachments.mapObjects(JSONObject::mediaReference).also { items ->
        check(items.map(MomentsMediaReference::id).distinct().size == items.size)
    }
}.orEmpty()

private fun JSONObject.mediaReference(): MomentsMediaReference {
    val id = getString("id")
    val kind = MomentsMediaKind.entries.firstOrNull { it.wireValue == getString("kind") }
        ?: throw MomentsRequestFailure(MomentsIssue.IMAGE)
    val contentType = getString("contentType")
    val motion = contentType == "image/jpeg" && optBoolean("motion", false)
    val limit = if (contentType == "image/jpeg" && !motion)
        io.github.kangqiovo.rinlo.session.MOMENTS_MEDIA_LIMIT_BYTES else momentsMediaByteLimit(contentType)
    val expectedKind = when (contentType) {
        "image/gif" -> MomentsMediaKind.GIF
        "video/mp4" -> MomentsMediaKind.VIDEO
        else -> MomentsMediaKind.IMAGE
    }
    val width = getInt("width")
    val height = getInt("height")
    val size = getLong("size")
    check(momentsMediaIdPattern.matches(id) && expectedKind == kind && limit != null && size in 1..limit.toLong())
    check(width > 0 && height > 0)
    return MomentsMediaReference(id, kind, contentType, width, height, size,
        motion = motion)
}

private fun JSONObject.identity() = MomentsIdentity(
    userId = getString("userId"), nickname = optString("nickname"),
    avatarUrl = optionalString("avatarUrl"),
    restriction = publicAccountRestriction(),
)

private fun JSONObject.publicAccountRestriction(): PublicAccountRestriction? {
    val deactivated = when (opt("accountStatus")) {
        "locked" -> false
        "deactivated" -> true
        else -> return null
    }
    fun timestamp(key: String) = positiveTimestamp(key)?.takeIf { it < 8_640_000_000_000_000L }
    val since = timestamp("restrictedAt")
    val until = timestamp("restrictedUntil")?.takeIf { !deactivated && (since == null || it > since) }
    return PublicAccountRestriction(deactivated, since, until)
}

internal fun JSONObject.momentsProfile(): MomentsProfile {
    val bannerId = optionalString("bannerImageId")
    val media = optJSONObject("bannerMedia")?.mediaReference()
    check(media == null || media.id == bannerId && media.kind != MomentsMediaKind.VIDEO)
    return MomentsProfile(
        user = identity(),
        bannerImageId = bannerId,
        bio = (opt("bio") as? String)?.let(::normalizeMomentsProfileBio)?.takeIf(String::isNotEmpty),
        gender = (opt("gender") as? String)?.let { value -> MomentsProfileGender.entries.find { it.wireValue == value } },
        bannerMedia = media,
    )
}

private fun JSONObject.reference() = MomentsReference(getString("id"), getJSONObject("author").identity())

private fun JSONObject.location(): DirectLocation? = optJSONObject("location")?.let {
    DirectLocation.manual(it.optString("latitude"), it.optString("longitude"))
}

private fun JSONObject.mentionNames(): Map<String, String> {
    val names = optJSONObject("mentionNames") ?: return emptyMap()
    return buildMap {
        for (user in names.keys()) {
            val nickname = names.opt(user) as? String ?: continue
            if (nickname.isNotBlank()) put(user, nickname)
        }
    }
}

internal fun JSONObject.feedPost(ownProfile: String?): MomentsPost {
    if (!has("deletionOnly")) return post()
    if (ownProfile.isNullOrBlank() || opt("deletionOnly") != true || length() != 4) {
        throw MomentsRequestFailure(MomentsIssue.ACCESS)
    }
    val author = getJSONObject("author").identity()
    val id = opt("id") as? String
    val createdAt = positiveTimestamp("createdAt")
    if (author.userId != ownProfile || id == null || id.toLongOrNull()?.takeIf { it > 0 }?.toString() != id ||
        createdAt == null
    ) throw MomentsRequestFailure(MomentsIssue.ACCESS)
    return MomentsPost(id, author, text = "", createdAt = createdAt, userAgent = "", deletionOnly = true)
}

private fun JSONObject.post() = MomentsPost(
    id = getString("id"),
    author = getJSONObject("author").identity(),
    text = getString("text"),
    createdAt = getLong("createdAt"),
    userAgent = optString("userAgent"),
    modelName = optionalString("modelName"),
    publishRegion = (opt("publishRegion") as? String).asMomentsRegion(),
    publishVpn = opt("publishVpn") == true,
    clientVersion = validatedClientVersion(opt("clientVersion") as? String),
    clientChannel = presenceBuildChannel(optString("clientChannel")),
    visibility = MomentsVisibility.valueOf(getString("visibility").uppercase()),
    imageIds = imageIds(),
    liked = optBoolean("liked"),
    likeCount = optInt("likeCount"),
    commentCount = optInt("commentCount"),
    repost = optJSONObject("repost")?.reference(),
    selectedUsers = optJSONArray("selectedUsers")?.let { users ->
        List(users.length()) { users.getString(it) }.toSet()
    }.orEmpty(),
    media = mediaReferences(),
    location = location(),
    mentionNames = mentionNames(),
)

private fun JSONObject.comment() = MomentsComment(
    id = getString("id"), author = getJSONObject("author").identity(), text = getString("text"),
    createdAt = getLong("createdAt"), imageIds = imageIds(), replyTo = optJSONObject("replyTo")?.reference(),
    media = mediaReferences(),
    mentionNames = mentionNames(),
)

private fun JSONObject.activity(): MomentsActivity {
    val kind = MomentsActivityKind.valueOf(getString("kind").uppercase())
    if (kind == MomentsActivityKind.MODERATION) {
        // Never convert a JSON null into a literal "null" route or import a deleted post's metadata.
        require(get("actor") === JSONObject.NULL && get("postId") === JSONObject.NULL &&
            get("commentId") === JSONObject.NULL && get("id") is String && get("read") is Boolean)
        return MomentsActivity(
            id = getString("id"), kind = kind, actor = null, postId = null,
            createdAt = requireNotNull(positiveTimestamp("createdAt")), read = getBoolean("read"),
        )
    }
    return MomentsActivity(
        id = getString("id"), kind = kind, actor = getJSONObject("actor").identity(),
        postId = requireNotNull(optionalString("postId")), commentId = optionalString("commentId"),
        createdAt = getLong("createdAt"), read = optBoolean("read"),
    )
}
