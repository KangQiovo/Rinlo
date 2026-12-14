package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.core.AuthRequired
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.github.kangqiovo.rinlo.chat.FeatureRestriction
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import org.json.JSONObject

fun parseMemberFeatures(text: String, expectedUserId: String): MemberFeatures {
    val obj = JSONObject(text)
    require(expectedUserId.isNotBlank() && obj.get("userId") == expectedUserId)
    val revision = obj.get("revision")
    require(revision is Int || revision is Long)
    val version = (revision as Number).toLong()
    require(version >= 0)
    val entries = obj.getJSONObject("restrictions")
    val features = listOf("chat", "moments", "publish", "calls")
    val flags = features.associateWith { obj.get(it) as Boolean }
    val disabled = flags.filterValues { !it }.keys
    require(entries.keys().asSequence().toSet() == disabled)
    val restrictions = disabled.associateWith { name ->
        val value = entries.getJSONObject(name)
        val reason = value.get("reason") as String
        require(reason.codePointCount(0, reason.length) <= 200)
        val until = if (value.isNull("until")) null else {
            val time = value.get("until")
            require(time is Long || time is Int)
            (time as Number).toLong().also { require(it > 0) }
        }
        FeatureRestriction(until, reason)
    }
    return MemberFeatures(expectedUserId, flags.getValue("chat"), flags.getValue("moments"),
        flags.getValue("publish"), flags.getValue("calls"), version, restrictions)
}

internal suspend fun MatrixClientServerApiBaseClient.fetchMemberFeatures(expectedUserId: String): MemberFeatures =
    baseClient.prepareGet("/_rinlo/client/v1/features") {
        attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
        accept(ContentType.Application.Json)
        headers.append("Cache-Control", "no-store")
        retry { maxRetries = 0 }
        timeout { requestTimeoutMillis = 6_000L }
    }.execute { response ->
        response.requireGatewayJson()
        parseMemberFeatures(response.bodyAsText(), expectedUserId)
    }
