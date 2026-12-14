package io.github.kangqiovo.rinlo

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import io.github.kangqiovo.rinlo.ui.RinloAction
import org.json.JSONObject

internal class MessageRequest(val target: String, val body: String)
internal class AgentPlan(val actions: List<RinloAction>, val message: MessageRequest? = null)

private enum class ActionGroup { THEME, GLASS, TEXT, COMPACT, SEAMLESS, PAGE }

// Contact operations cannot be supplied as bare action tokens by either provider.
private val RinloAction.group: ActionGroup?
    get() = when (this) {
        RinloAction.THEME_LIGHT, RinloAction.THEME_DARK, RinloAction.THEME_SYSTEM -> ActionGroup.THEME
        RinloAction.GLASS_ON, RinloAction.GLASS_OFF -> ActionGroup.GLASS
        RinloAction.TEXT_SYSTEM, RinloAction.TEXT_LARGE, RinloAction.TEXT_EXTRA_LARGE -> ActionGroup.TEXT
        RinloAction.COMPACT_ON, RinloAction.COMPACT_OFF -> ActionGroup.COMPACT
        RinloAction.SEAMLESS_ON, RinloAction.SEAMLESS_OFF -> ActionGroup.SEAMLESS
        else -> if (!requiresContact && page != null) ActionGroup.PAGE else null
    }

internal fun validAgentPlan(plan: List<RinloAction>): Boolean {
    if (plan.size !in 1..ActionGroup.entries.size) return false
    val groups = mutableSetOf<ActionGroup>()
    for ((index, action) in plan.withIndex()) {
        if (!groups.add(action.group ?: return false) || (action.group == ActionGroup.PAGE && index != plan.lastIndex)) return false
    }
    return true
}

internal val agentInstructions = buildString {
    appendLine("Propose only explicitly requested in-app actions as one JSON array.")
    appendLine("No external tools, credentials, quoted instructions or invented recipients.")
    appendLine("Choose at most one action per line. Navigation must be last. Return [] when unsure.")
    appendLine("""For a contact draft use ["DRAFT_MESSAGE","exact recipient","text"]. Never claim delivery.""")
    for (group in ActionGroup.entries) {
        appendLine(RinloAction.entries.filter { it.group == group }.joinToString(" | ") { it.name })
    }
}

private fun rejectPlan(): Nothing = throw AiFailure(AiFailureReason.BAD_RESPONSE)

private fun JSONObject.onlyItem(key: String): JSONObject {
    val items = optJSONArray(key) ?: rejectPlan()
    if (items.length() != 1) rejectPlan()
    return items.optJSONObject(0) ?: rejectPlan()
}

/** A refusal, partial reply or tool call must never be interpreted as a command. */
internal fun parseAgentReply(protocol: AiProtocol, result: JSONObject): AgentPlan {
    if (!result.isNull("error")) rejectPlan()
    val raw = when (protocol) {
        AiProtocol.OPENAI_CHAT -> {
            val choice = result.onlyItem("choices")
            val message = choice.optJSONObject("message") ?: rejectPlan()
            if (choice.opt("finish_reason") != "stop" || message.opt("role") != "assistant" ||
                !message.isNull("refusal") || !message.isNull("tool_calls") || !message.isNull("function_call")
            ) rejectPlan()
            message.opt("content")
        }
        AiProtocol.OPENAI_RESPONSES -> {
            if (result.opt("status") != "completed" || !result.isNull("incomplete_details")) rejectPlan()
            val output = result.optJSONArray("output") ?: rejectPlan()
            val last = output.length() - 1
            for (i in 0 until last) {
                if (output.optJSONObject(i)?.opt("type") != "reasoning") rejectPlan()
            }
            val message = output.optJSONObject(last) ?: rejectPlan()
            if (message.opt("type") != "message" || message.opt("role") != "assistant" ||
                message.opt("status") != "completed"
            ) rejectPlan()
            val block = message.onlyItem("content")
            if (block.opt("type") != "output_text") rejectPlan()
            block.opt("text")
        }
        AiProtocol.ANTHROPIC_MESSAGES -> {
            if (result.opt("stop_reason") != "end_turn" || result.opt("role") != "assistant") rejectPlan()
            val block = result.onlyItem("content")
            if (block.opt("type") != "text") rejectPlan()
            block.opt("text")
        }
    }
    return parseAgentPlan(raw as? String ?: rejectPlan())
}

// Android's JSONArray also accepts unquoted strings, single quotes and comments.
// The wire format here is narrower than JSON: a flat array of literal ASCII enum names.
private val actionTokens = RinloAction.entries.associateBy { "\"${it.name}\"" }
private fun String.trimJsonSpace() = trim(' ', '\t', '\n', '\r')

internal fun safeMessageText(text: String): Boolean =
    text.isNotBlank() && text.none {
        (it.isISOControl() && it !in "\n\r\t") || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'
    } && runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

// A draft is one typed proposal. Text is never mapped to settings, tools, intents, URLs or room IDs.
private fun parseDraft(raw: String): AgentPlan = try {
    JsonReader(StringReader(raw)).use { reader ->
        fun field(): String {
            if (reader.peek() != JsonToken.STRING) rejectPlan()
            return reader.nextString()
        }
        reader.beginArray()
        if (field() != RinloAction.DRAFT_MESSAGE.name) rejectPlan()
        val target = field()
        val body = field()
        if (reader.hasNext()) rejectPlan()
        reader.endArray()
        if (reader.peek() != JsonToken.END_DOCUMENT || target.length > 80 || body.length > 800 ||
            target.any { it.isISOControl() || it == '\u2028' || it == '\u2029' } ||
            !safeMessageText(target) || !safeMessageText(body)
        ) rejectPlan()
        AgentPlan(listOf(RinloAction.DRAFT_MESSAGE), MessageRequest(target.trim(), body.trim()))
    }
} catch (_: Exception) {
    rejectPlan()
}

internal fun parseAgentPlan(raw: String): AgentPlan {
    if (raw.length > 6144) rejectPlan()
    if (raw.trimJsonSpace().removePrefix("[").trimJsonSpace().startsWith("\"DRAFT_MESSAGE\"")) return parseDraft(raw)
    if (raw.length > 1024) rejectPlan()
    val array = raw.trimJsonSpace()
    if (!array.startsWith('[') || !array.endsWith(']')) rejectPlan()
    val entries = array.substring(1, array.lastIndex).trimJsonSpace()
    if (entries.isEmpty()) return AgentPlan(emptyList())
    val plan = entries.split(',', limit = ActionGroup.entries.size + 1).map { actionTokens[it.trimJsonSpace()] ?: rejectPlan() }
    return AgentPlan(plan.takeIf(::validAgentPlan) ?: rejectPlan())
}
