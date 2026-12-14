package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind
import io.ktor.client.call.body
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.*

internal class AdminUpdatePage(val rows: List<ContactUpdate>, val before: Long?)

internal fun JsonObject.adminUpdatePage(owner: String, before: Long?): AdminUpdatePage {
    val updates = getValue("updates").jsonArray
    check(updates.size <= 50)
    var prior = before
    fun JsonObject.number(key: String): Long = getValue(key).jsonPrimitive.let {
        check(!it.isString && it.long > 0)
        it.long
    }
    fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.let {
        check(it.isString && it.content.length in 1..255 && it.content.none(Char::isISOControl))
        it.content
    }
    val entries = updates.map { element ->
        val item = element.jsonObject
        val id = item.number("id")
        check(prior?.let { id < it } != false)
        prior = id
        val kind = when (item.text("type")) {
            "site_admin_granted" -> ContactUpdateKind.APP_ADMIN_GRANTED
            "site_admin_revoked" -> ContactUpdateKind.APP_ADMIN_REVOKED
            else -> error("Unexpected authority update")
        }
        val actor = item.text("actorId")
        check(actor.startsWith("@") && actor.substringAfter(':', "") == owner.substringAfter(':'))
        ContactUpdate("app-admin-$id", kind, "", null, actor, item.text("actorName"), owner, "",
            item.number("createdAt"), unread = true)
    }
    val next = if (getValue("nextBefore") == JsonNull) null else number("nextBefore")
    check(next == null || entries.isNotEmpty() && next == prior)
    return AdminUpdatePage(entries, next)
}

// Stream each page into the encrypted journal. A cancelled page can never advance past a gap.
internal suspend fun collectAdminUpdates(
    known: Set<String>, fetch: suspend (Long?) -> AdminUpdatePage, write: (List<ContactUpdate>) -> Boolean,
) {
    var before: Long? = null
    while (true) {
        val page = fetch(before)
        check(write(page.rows))
        // A contiguous prefix starting at 1 has already reached the beginning of the account journal.
        if (page.rows.any { it.id in known }) return
        before = page.before ?: return
    }
}

internal suspend fun MatrixClientServerApiBaseClient.loadAdminUpdates(owner: String, before: Long?): AdminUpdatePage =
    baseClient.preparePost("/_rinlo/client/v1/contacts/discovery") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        contentType(ContentType.Application.Json)
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 4_000 }
        setBody(buildJsonObject {
            put("updates", true)
            if (before != null) put("before", before)
        }.toString())
    }.execute { response ->
        response.requireGatewayJson()
        response.body<JsonObject>().adminUpdatePage(owner, before)
    }
