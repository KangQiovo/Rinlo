package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.model.UserId
import io.github.kangqiovo.rinlo.admin.AdminPage
import io.github.kangqiovo.rinlo.admin.AdminUser
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.*

/** Picker labels stay on the sender's device. Only [card] is included in the encrypted message. */
data class ShareableCard(
    val card: DirectContactCard,
    val contact: Boolean,
    val test: Boolean,
    val banned: Boolean,
) {
    override fun toString() = "ShareableCard(redacted)"
}

// Even 24 maximum-size Matrix identifiers fit the discovery endpoint's 8 KiB request limit.
private const val CardBatchSize = 24

private fun String.isCardTarget(owner: UserId): Boolean =
    startsWith('@') && !startsWith("@conduit:") && length <= 255 && all { it in '!'..'~' } &&
        UserId.isValid(this) && UserId(this).domain == owner.domain

internal fun JsonObject.contactCardResults(expected: Collection<String>, domain: String): List<DirectContactCard> {
    check(keys == setOf("cards"))
    val remaining = expected.toMutableSet()
    val cards = getValue("cards").jsonArray
    check(cards.size <= remaining.size && remaining.size <= CardBatchSize)
    return cards.map { item ->
        val row = item.jsonObject
        check(row.keys == setOf("userId", "nickname", "avatarUrl"))
        fun text(key: String): String = row.getValue(key).jsonPrimitive.also { check(it.isString) }.content
        val id = text("userId")
        check(remaining.remove(id))
        val avatar = if (row.getValue("avatarUrl") == JsonNull) null else text("avatarUrl")
        DirectContactCard(id, text("nickname"), avatar).also { check(it.isValidCard(domain)) }
    }
}

private suspend fun MatrixClientServerApiBaseClient.cardBatch(
    targets: List<String>, directory: Boolean,
): JsonObject = baseClient.preparePost("/_rinlo/client/v1/contacts/discovery") {
    attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
    accept(ContentType.Application.Json)
    contentType(ContentType.Application.Json)
    retry { maxRetries = 0 }
    timeout { requestTimeoutMillis = 12_000 }
    setBody(buildJsonObject {
        put("cards", JsonArray(targets.map { JsonPrimitive(it) }))
        if (directory) put("directory", true)
    }.toString())
}.execute { response ->
    response.requireGatewayJson()
    response.body<JsonObject>()
}

internal suspend fun collectShareableCards(
    owner: UserId,
    contacts: Set<String>,
    directory: (suspend (Int) -> AdminPage<AdminUser>)?,
    fetch: suspend (List<String>) -> JsonObject,
): List<ShareableCard> {
    val candidates = contacts.filterTo(linkedSetOf()) { it != owner.full && it.isCardTarget(owner) }
    val accounts = mutableMapOf<String, AdminUser>()
    if (directory != null) {
        var page = 1
        while (true) {
            val result = directory(page)
            check(result.page == page)
            val previous = accounts.size
            for (row in result.items) accounts[row.userId] = row
            if (!result.hasNext) break
            check(accounts.size > previous)
            page++
        }
        accounts.keys.filterTo(candidates) { it.isCardTarget(owner) }
    }
    return candidates.chunked(CardBatchSize).flatMap { batch ->
        fetch(batch).contactCardResults(batch, owner.domain).map { card ->
            val account = accounts[card.userId]
            ShareableCard(
                card, card.userId in contacts && card.userId != owner.full,
                test = account?.testAccount == true,
                banned = account?.locked == true || account?.deactivated == true,
            )
        }
    }
}

internal suspend fun MatrixClient.shareableCards(
    contacts: Set<String>, administrator: Boolean,
): List<ShareableCard> {
    val admin = if (administrator) RinloAdminApi(api.baseClient, userId.full) else null
    return try {
        suspend fun accounts(page: Int) = checkNotNull(admin).users(page, "")
        collectShareableCards(userId, contacts, if (administrator) ::accounts else null) { batch ->
            api.baseClient.cardBatch(batch, administrator)
        }
    } finally {
        admin?.finish()
    }
}

// Permissions, names and avatars can all change between selection and dispatch.
// Do not use a partial response or caller-provided labels to fill a missing card.
internal suspend fun resolveContactCards(
    owner: UserId, userIds: Set<String>, fetch: suspend (List<String>) -> JsonObject,
): Map<String, DirectContactCard>? {
    if (userIds.isEmpty() || userIds.any { !it.isCardTarget(owner) }) return null
    val current = mutableMapOf<String, DirectContactCard>()
    for (batch in userIds.chunked(CardBatchSize)) {
        val cards = fetch(batch).contactCardResults(batch, owner.domain)
        if (cards.size != batch.size) return null
        cards.associateByTo(current) { it.userId }
    }
    return current
}

internal suspend fun MatrixClient.authorizedContactCards(userIds: Set<String>): Map<String, DirectContactCard>? =
    resolveContactCards(userId, userIds) { batch -> api.baseClient.cardBatch(batch, directory = false) }
