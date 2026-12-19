package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.ui.safeAiLink
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal enum class AiProtocol(val requestPath: String, val supportsWebSearch: Boolean) {
    OPENAI_CHAT("/chat/completions", false),
    OPENAI_RESPONSES("/responses", true),
    ANTHROPIC_MESSAGES("/messages", true),
}

internal data class AiConfig(
    val protocol: AiProtocol,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val headers: Map<String, String> = emptyMap(),
    val balancePath: String? = null,
    val inputPricePerMillion: String? = null,
    val outputPricePerMillion: String? = null,
) {
    override fun toString() = "AiConfig(redacted)"
}

internal data class AiUsage(
    val inputTokens: Long?,
    val outputTokens: Long?,
    val webSearchCalls: Long?,
)

internal data class AiCitation(val title: String, val url: String) {
    override fun toString() = "AiCitation(redacted)"
}
internal data class AiBalance(val amount: String, val currency: String?)
internal data class AiAnswer(val text: String, val usage: AiUsage, val citations: List<AiCitation> = emptyList()) {
    override fun toString() = "AiAnswer(redacted)"
}

internal enum class AiRole(val wireName: String) { USER("user"), ASSISTANT("assistant") }

internal enum class AiStrength(val outputTokens: Int) {
    QUICK(128), BALANCED(256), DEEP(512),
}

internal data class AiMessage(val role: AiRole, val text: String) {
    override fun toString() = "AiMessage(role=$role, text=redacted)"
}

internal enum class AiFailureReason {
    INVALID_CONFIG, INVALID_PROMPT, AUTHENTICATION, PAYMENT_REQUIRED, RATE_LIMITED, UNSUPPORTED,
    NETWORK, UNAVAILABLE, BAD_RESPONSE,
}

internal class AiFailure(val reason: AiFailureReason, val usage: AiUsage? = null) :
    Exception("AI request failed: ${reason.name}")

private val headerName = Regex("[!#\$%&'*+.^_`|~0-9A-Za-z-]{1,64}")
private val urlPath = Regex("(/[A-Za-z0-9._~!\$&'()+,;=:@-]+)*/?")
private val pricePattern = Regex("(?:0|[1-9][0-9]{0,7})(?:\\.[0-9]{1,8})?")
private val reservedHeaders = setOf(
    "authorization", "host", "x-api-key", "anthropic-version", "content-type", "content-length",
    "content-encoding", "transfer-encoding", "accept", "accept-encoding", "connection", "cookie",
    "proxy-authorization", "proxy-connection", "te", "trailer", "upgrade", "expect",
    "x-http-method-override", "x-forwarded-host", "user-agent",
)
private const val MAX_PROMPT_BYTES = 48 * 1024
private const val MAX_RESPONSE_BYTES = 512 * 1024
private const val MAX_MODEL_PAGES = 32

internal fun aiPrice(value: String?): BigDecimal? {
    if (value.isNullOrBlank()) return null
    if (!pricePattern.matches(value)) throw AiFailure(AiFailureReason.INVALID_CONFIG)
    return value.toBigDecimal()
}

private fun validModel(value: String): Boolean =
    value.length in 1..256 && value == value.trim() && value.all { it in '!'..'~' }

private fun parseEndpoint(raw: String): URI {
    val uri = try {
        URI(raw)
    } catch (_: URISyntaxException) {
        throw AiFailure(AiFailureReason.INVALID_CONFIG)
    }
    if (raw.length > 1024 || raw != raw.trim() || uri.scheme != "https" || uri.host.isNullOrBlank() ||
        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
        uri.port != -1 && uri.port !in 1..65535 || !safePath(uri.rawPath.orEmpty())
    ) throw AiFailure(AiFailureReason.INVALID_CONFIG)
    return uri
}

private fun safePath(path: String): Boolean = urlPath.matches(path) &&
    path.split('/').none { it == "." || it == ".." }

private fun URI.httpsPort() = if (port == -1) 443 else port

private fun URI.isDeepSeek() = host.equals("api.deepseek.com", ignoreCase = true) && httpsPort() == 443

private class AiEndpoints(config: AiConfig) {
    private val base = parseEndpoint(config.baseUrl)
    private val configuredPath = base.path.trimEnd('/').let { path ->
        when {
            base.isDeepSeek() && config.protocol == AiProtocol.ANTHROPIC_MESSAGES &&
                (path.isEmpty() || path == "/anthropic") -> "/anthropic/v1"
            path.isEmpty() && !base.isDeepSeek() -> "/v1"
            else -> path
        }
    }
    private val currentSuffix = AiProtocol.entries.firstOrNull { configuredPath.endsWith(it.requestPath) }
    private val basePath = currentSuffix?.let { configuredPath.removeSuffix(it.requestPath) } ?: configuredPath
    val generate = path(basePath + config.protocol.requestPath)
    val models = path(if (base.isDeepSeek()) "/models" else "$basePath/models")
    val balance = config.balancePath?.takeIf { it.isNotBlank() }?.let { raw ->
        if (raw.startsWith('/') && raw.length <= 1024 && safePath(raw)) {
            path(raw)
        } else {
            val url = parseEndpoint(raw)
            if (!base.host.equals(url.host, ignoreCase = true) || base.httpsPort() != url.httpsPort()) {
                throw AiFailure(AiFailureReason.INVALID_CONFIG)
            }
            url
        }
    }

    init {
        if (currentSuffix != null && currentSuffix != config.protocol) throw AiFailure(AiFailureReason.INVALID_CONFIG)
    }

    private fun path(value: String): URI = URI("https", null, base.host, base.port, value, null, null)
}

internal fun validateAiConfig(config: AiConfig, requireModel: Boolean = true) {
    AiEndpoints(config)
    if (config.apiKey.length > 4096 || config.apiKey.any { it !in '!'..'~' } ||
        (requireModel || config.model.isNotEmpty()) && !validModel(config.model) ||
        config.headers.size > 16
    ) throw AiFailure(AiFailureReason.INVALID_CONFIG)
    val names = HashSet<String>()
    config.headers.forEach { (name, value) ->
        val canonical = name.lowercase(Locale.ROOT)
        if (!headerName.matches(name) || canonical in reservedHeaders || !names.add(canonical) ||
            value.length > 4096 || value.any { it !in ' '..'~' }
        ) throw AiFailure(AiFailureReason.INVALID_CONFIG)
    }
    aiPrice(config.inputPricePerMillion)
    aiPrice(config.outputPricePerMillion)
}

internal class AiHttpRequest(
    val uri: URI,
    val headers: Map<String, String>,
    val body: ByteArray?,
) {
    override fun toString() = "AiHttpRequest(redacted)"
}

internal data class AiHttpResponse(val status: Int, val body: ByteArray) {
    override fun toString() = "AiHttpResponse(status=$status, body=redacted)"
}

internal fun interface AiTransport {
    suspend fun send(request: AiHttpRequest): AiHttpResponse
}

private object HttpsAiTransport : AiTransport {
    override suspend fun send(request: AiHttpRequest): AiHttpResponse = suspendCancellableCoroutine { continuation ->
        val connection = try {
            request.uri.toURL().openConnection() as HttpsURLConnection
        } catch (_: IOException) {
            continuation.resumeWithException(AiFailure(AiFailureReason.NETWORK))
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation { connection.disconnect() }
        Dispatchers.IO.dispatch(continuation.context) {
            try {
                if (!continuation.isActive) return@dispatch
                continuation.resume(exchange(connection, request))
            } catch (failure: AiFailure) {
                continuation.resumeWithException(failure)
            } catch (_: IOException) {
                continuation.resumeWithException(AiFailure(AiFailureReason.NETWORK))
            } catch (_: RuntimeException) {
                continuation.resumeWithException(AiFailure(AiFailureReason.NETWORK))
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun exchange(connection: HttpsURLConnection, request: AiHttpRequest): AiHttpResponse {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 12_000
        connection.readTimeout = 45_000
        connection.requestMethod = if (request.body == null) "GET" else "POST"
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("Connection", "close")
        for ((name, value) in request.headers) connection.setRequestProperty(name, value)
        request.body?.let { body ->
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            // Fixed-length streaming prevents credential challenges or redirects from replaying a POST.
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
        }
        val status = connection.responseCode
        if (status !in 200..299) return AiHttpResponse(status, byteArrayOf())
        val size = connection.contentLengthLong
        if (size > MAX_RESPONSE_BYTES) throw AiFailure(AiFailureReason.BAD_RESPONSE)
        val output = ByteArrayOutputStream(if (size > 0) size.toInt() else 4096)
        connection.inputStream.use { input ->
            val buffer = ByteArray(8192)
            try {
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) throw AiFailure(AiFailureReason.BAD_RESPONSE)
                    output.write(buffer, 0, count)
                }
            } finally {
                buffer.fill(0)
            }
        }
        return AiHttpResponse(status, output.toByteArray())
    }
}

internal class AiGateway(private val transport: AiTransport = HttpsAiTransport) {
    suspend fun listModels(config: AiConfig): List<String> {
        validateAiConfig(config, requireModel = false)
        val endpoint = AiEndpoints(config).models
        val items = LinkedHashSet<String>()
        val seenCursors = HashSet<String>()
        var cursor: String? = null
        repeat(MAX_MODEL_PAGES) {
            val target = cursor?.let { URI.create("$endpoint?limit=100&after_id=${uriQuery(it)}") } ?: endpoint
            val result = perform(config, target)
            val data = result.optJSONArray("data") ?: badResponse()
            data.objects().mapNotNull { it.string("id")?.takeIf(::validModel) }.forEach(items::add)
            if (!result.optBoolean("has_more")) return items.toList()
            val next = result.string("last_id")?.takeIf(::validModel) ?: badResponse()
            if (!seenCursors.add(next)) badResponse()
            cursor = next
        }
        return badResponse()
    }

    suspend fun test(config: AiConfig): AiAnswer =
        generateChecked(
            config, listOf(AiMessage(AiRole.USER, "Reply with OK.")),
            purpose = AiPurpose.CHECK, strength = AiStrength.QUICK,
        )

    suspend fun generate(
        config: AiConfig, prompt: String, webSearch: Boolean = false, strength: AiStrength = AiStrength.BALANCED,
        purpose: AiPurpose = if (webSearch) AiPurpose.WEB else AiPurpose.DRAFT,
    ): AiAnswer {
        if (webSearch != purpose.search || purpose == AiPurpose.CHECK) throw AiFailure(AiFailureReason.INVALID_PROMPT)
        return generateChecked(config, listOf(AiMessage(AiRole.USER, prompt)), purpose, strength)
    }

    suspend fun generate(
        config: AiConfig, messages: List<AiMessage>, webSearch: Boolean = false, strength: AiStrength = AiStrength.BALANCED,
    ): AiAnswer = generateChecked(config, messages, if (webSearch) AiPurpose.WEB else AiPurpose.DRAFT, strength)

    /** Only an explicit command from the Agent card enters this path. No room history or tools. */
    suspend fun planActions(config: AiConfig, command: String): Pair<AgentPlan, AiUsage> {
        if (command.isBlank() || command.length > 500) throw AiFailure(AiFailureReason.INVALID_PROMPT)
        validateAiConfig(config)
        val result = complete(
            config, listOf(AiMessage(AiRole.USER, command)), agentInstructions,
            outputTokens = 512, webSearch = false,
        )
        val plan = parseAgentReply(config.protocol, result)
        val usage = result.optJSONObject("usage")
        val chat = config.protocol == AiProtocol.OPENAI_CHAT
        return plan to AiUsage(
            usage?.tokenCount(if (chat) "prompt_tokens" else "input_tokens"),
            usage?.tokenCount(if (chat) "completion_tokens" else "output_tokens"),
            null,
        )
    }

    private suspend fun generateChecked(
        config: AiConfig,
        messages: List<AiMessage>,
        purpose: AiPurpose,
        strength: AiStrength,
    ): AiAnswer {
        validateAiConfig(config)
        val webSearch = purpose.search
        val outputTokens = if (purpose == AiPurpose.CHECK) 64 else strength.outputTokens
        val instructions = RinloReplyPolicy.instructions(purpose, strength)
        if (messages.firstOrNull()?.role != AiRole.USER || messages.last().role != AiRole.USER ||
            messages.any { it.text.isBlank() || it.text.length > MAX_PROMPT_BYTES } ||
            messages.sumOf { it.text.encodeToByteArray().size.toLong() } > MAX_PROMPT_BYTES
        ) throw AiFailure(AiFailureReason.INVALID_PROMPT)
        if (webSearch && !config.protocol.supportsWebSearch) throw AiFailure(AiFailureReason.UNSUPPORTED)
        val result = complete(config, messages, instructions, outputTokens, webSearch)
        val answer = when (config.protocol) {
            AiProtocol.OPENAI_CHAT -> chatAnswer(result)
            AiProtocol.OPENAI_RESPONSES -> responsesAnswer(result, webSearch)
            AiProtocol.ANTHROPIC_MESSAGES -> anthropicAnswer(result, webSearch)
        }
        if (RinloReplyPolicy.echoed(instructions, answer)) badResponse(answer.usage)
        return answer
    }

    private suspend fun complete(
        config: AiConfig, messages: List<AiMessage>, instructions: String, outputTokens: Int, webSearch: Boolean,
    ): JSONObject {
        val endpoint = AiEndpoints(config).generate
        val deepSeek = endpoint.isDeepSeek()
        val input = JSONArray().also { items ->
            if (config.protocol == AiProtocol.OPENAI_CHAT) {
                items.put(JSONObject().put("role", "system").put("content", instructions))
            }
            messages.forEach { item ->
                items.put(JSONObject().put("role", item.role.wireName).put("content", item.text))
            }
        }
        val body = JSONObject().put("model", config.model).put("stream", false)
        if (!deepSeek && config.protocol != AiProtocol.ANTHROPIC_MESSAGES) body.put("store", false)
        // Keep short DeepSeek commands and connection tests within their output budget.
        if (deepSeek && outputTokens <= 512) {
            if (config.protocol == AiProtocol.OPENAI_RESPONSES) body.put("reasoning", JSONObject().put("effort", "none"))
            else body.put("thinking", JSONObject().put("type", "disabled"))
        }
        when (config.protocol) {
            AiProtocol.OPENAI_CHAT -> body.put("messages", input)
                .put(if (deepSeek) "max_tokens" else "max_completion_tokens", outputTokens)
            AiProtocol.OPENAI_RESPONSES -> {
                body.put("input", input).put("max_output_tokens", outputTokens)
                body.put("instructions", instructions)
                if (webSearch) {
                    body.put("tools", JSONArray().put(JSONObject().put("type", "web_search")
                        .put("search_context_size", "low")))
                    body.put("max_tool_calls", 1)
                }
            }
            AiProtocol.ANTHROPIC_MESSAGES -> {
                body.put("messages", input).put("max_tokens", outputTokens)
                body.put("system", instructions)
                if (webSearch) {
                    body.put("tools", JSONArray().put(JSONObject().put("type", "web_search_20250305")
                        .put("name", "web_search").put("max_uses", 1)))
                }
            }
        }
        return perform(config, endpoint, body)
    }

    suspend fun queryBalance(config: AiConfig): AiBalance? {
        validateAiConfig(config, requireModel = false)
        val endpoint = AiEndpoints(config).balance ?: return null
        val value = perform(config, endpoint)
        val data = value.optJSONObject("data") ?: value
        val detail = data.optJSONArray("balance_infos")?.let {
            if (it.length() != 1) badResponse() else it.optJSONObject(0) ?: badResponse()
        } ?: data
        val amount = sequenceOf("balance", "remaining", "amount", "total_balance", "limit_remaining").mapNotNull { key ->
            detail.opt(key)?.takeIf { it is String || it is Number }?.toString()?.take(40)?.toBigDecimalOrNull()
        }.firstOrNull { it.precision() <= 20 && it.scale() in -12..12 } ?: badResponse()
        val currency = detail.string("currency")?.takeIf { it.matches(Regex("[A-Za-z]{3}")) }?.uppercase(Locale.ROOT)
        return AiBalance(amount.toPlainString(), currency)
    }

    private suspend fun perform(config: AiConfig, uri: URI, payload: JSONObject? = null): JSONObject {
        val headers = LinkedHashMap(config.headers)
        if (config.protocol == AiProtocol.ANTHROPIC_MESSAGES && !(uri.isDeepSeek() && uri.path == "/models")) {
            if (config.apiKey.isNotEmpty()) headers["x-api-key"] = config.apiKey
            headers["anthropic-version"] = "2023-06-01"
        } else if (config.apiKey.isNotEmpty()) {
            headers["Authorization"] = "Bearer ${config.apiKey}"
        }
        val body = payload?.toString()?.encodeToByteArray()
        val response = try {
            withTimeoutOrNull(60_000) { transport.send(AiHttpRequest(uri, headers, body)) }
                ?: throw AiFailure(AiFailureReason.NETWORK)
        } finally {
            body?.fill(0)
        }
        try {
            val reason = when (response.status) {
                in 200..299 -> null
                400, 404, 405, 422 -> AiFailureReason.UNSUPPORTED
                401, 403 -> AiFailureReason.AUTHENTICATION
                402 -> AiFailureReason.PAYMENT_REQUIRED
                429 -> AiFailureReason.RATE_LIMITED
                else -> AiFailureReason.UNAVAILABLE
            }
            if (reason != null) throw AiFailure(reason)
            if (response.body.isEmpty() || response.body.size > MAX_RESPONSE_BYTES) badResponse()
            return try {
                JSONObject(response.body.decodeToString(throwOnInvalidSequence = true))
            } catch (_: JSONException) {
                badResponse()
            } catch (_: java.nio.charset.CharacterCodingException) {
                badResponse()
            }
        } finally {
            response.body.fill(0)
        }
    }
}

private fun uriQuery(value: String): String = java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

private fun JSONObject.string(name: String): String? = opt(name) as? String
private fun JSONObject.tokenCount(field: String): Long? = (opt(field) as? Number)?.toString()?.toLongOrNull()
    ?.takeIf { it in 0..1_000_000_000L }
private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else List(length()) { optJSONObject(it) }.filterNotNull()
private fun badResponse(usage: AiUsage? = null): Nothing = throw AiFailure(AiFailureReason.BAD_RESPONSE, usage)

// Some compatible providers omit completion markers. When supplied, the
// protocol must confirm completion before any text becomes a chat draft.
private fun JSONObject.completed(field: String, vararg terminal: String): Boolean =
    !has(field) || string(field)?.let { it in terminal } == true

private fun citation(value: JSONObject): AiCitation? {
    val raw = value.string("url")?.takeIf(::safeAiLink) ?: return null
    val uri = try {
        URI(raw)
    } catch (_: URISyntaxException) {
        return null
    }
    if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.rawUserInfo != null) return null
    val title = value.string("title").orEmpty().filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.take(200)
    return AiCitation(title.ifBlank { uri.host }, raw)
}

private fun answer(parts: List<String>, usage: AiUsage, citations: List<AiCitation> = emptyList()): AiAnswer {
    val text = parts.joinToString("\n").takeIf { it.isNotBlank() } ?: badResponse(usage)
    return AiAnswer(text, usage, citations.distinctBy(AiCitation::url))
}

private fun chatAnswer(result: JSONObject): AiAnswer {
    val usage = result.optJSONObject("usage")
    val billed = AiUsage(usage?.tokenCount("prompt_tokens"), usage?.tokenCount("completion_tokens"), null)
    val choice = result.optJSONArray("choices")?.optJSONObject(0) ?: badResponse(billed)
    val message = choice.optJSONObject("message") ?: badResponse(billed)
    if (!choice.completed("finish_reason", "stop") || !message.isNull("refusal") || !result.isNull("error")) {
        badResponse(billed)
    }
    return answer(listOfNotNull(message.string("content")), billed)
}

private fun responsesAnswer(result: JSONObject, webSearch: Boolean): AiAnswer {
    val output = result.optJSONArray("output").objects()
    val usage = result.optJSONObject("usage")
    val webCalls = if (webSearch) output.count { it.string("type") == "web_search_call" }.toLong() else null
    val billed = AiUsage(usage?.tokenCount("input_tokens"), usage?.tokenCount("output_tokens"), webCalls)
    val visible = output.filter { it.string("type") == "message" }.flatMap { it.optJSONArray("content").objects() }
    if (!result.completed("status", "completed") || !result.isNull("incomplete_details") || !result.isNull("error") ||
        output.any { !it.completed("status", "completed") || it.string("type") == "refusal" } ||
        visible.any { it.string("type") == "refusal" }
    ) badResponse(billed)
    val text = visible.filter { it.string("type") == "output_text" }.mapNotNull { it.string("text") }
        .ifEmpty { listOfNotNull(result.string("output_text")) }
    val citations = visible.flatMap { it.optJSONArray("annotations").objects() }
        .filter { it.string("type") == "url_citation" }.mapNotNull(::citation)
    return answer(text, billed, citations)
}

private fun anthropicAnswer(result: JSONObject, webSearch: Boolean): AiAnswer {
    val content = result.optJSONArray("content").objects()
    val blocks = content.filter { it.string("type") == "text" }
    val citations = blocks.flatMap { it.optJSONArray("citations").objects() }
        .filter { it.string("type") == "web_search_result_location" }.mapNotNull(::citation)
    val usage = result.optJSONObject("usage")
    val webCalls = if (webSearch) {
        usage?.optJSONObject("server_tool_use")?.tokenCount("web_search_requests") ?:
            content.count { it.string("type") == "server_tool_use" && it.string("name") == "web_search" }.toLong()
    } else null
    val billed = AiUsage(usage?.tokenCount("input_tokens"), usage?.tokenCount("output_tokens"), webCalls)
    if (!result.completed("stop_reason", "end_turn", "stop_sequence") || !result.isNull("error") ||
        content.any { it.string("type") == "refusal" }
    ) badResponse(billed)
    return answer(blocks.mapNotNull { it.string("text") }, billed, citations)
}
