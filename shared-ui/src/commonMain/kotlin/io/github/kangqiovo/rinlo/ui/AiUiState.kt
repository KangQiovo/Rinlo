package io.github.kangqiovo.rinlo.ui

enum class AiProtocol { OPENAI_CHAT, OPENAI_RESPONSES, ANTHROPIC }
enum class AiStrength { QUICK, BALANCED, DEEP }
enum class AiAssistMode { TEXT, WEB, MEME }
enum class AiOperation { SAVE, LIST_MODELS, TEST, USAGE, REFRESH }
enum class AiIssue { INVALID_CONFIGURATION, UNAUTHORIZED, UNAVAILABLE, INCOMPATIBLE, INVALID_PROMPT }

const val AI_PROMPT_LIMIT = 6_000
const val AI_HEADER_LIMIT = 16

data class AiModel(val id: String, val label: String = id)

data class AiConfiguration(
    val protocol: AiProtocol = AiProtocol.OPENAI_CHAT,
    val endpoint: String = "",
    val modelId: String = "",
    val keyConfigured: Boolean = false,
    val headerNames: List<String> = emptyList(),
    val balancePath: String = "",
    val inputPriceUsd: String = "",
    val outputPriceUsd: String = "",
    val allowWeb: Boolean = false,
    val allowMeme: Boolean = false,
)

data class AiRequestHeader(val name: String = "", val value: String = "") {
    override fun toString() = "AiRequestHeader(redacted)"
}

data class AiConfigurationEdit(
    val configuration: AiConfiguration,
    // Null keeps the saved key. An explicit empty string clears it.
    val apiKey: String? = null,
    // Null keeps the saved headers. An explicit empty list clears them.
    val headers: List<AiRequestHeader>? = null,
) {
    override fun toString() = "AiConfigurationEdit(redacted)"
}

data class AiUsageTotals(
    val requests: Long = 0L,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val webSearches: Long = 0L,
    val estimatedUsd: String? = null,
    val tokenReportedRequests: Long = 0L,
    val pricedRequests: Long = 0L,
    val hasInput: Boolean = tokenReportedRequests > 0L || inputTokens > 0L,
    val hasOutput: Boolean = tokenReportedRequests > 0L || outputTokens > 0L,
) {
    val reportedInput: Long? get() = inputTokens.takeIf { hasInput || requests == 0L }
    val reportedOutput: Long? get() = outputTokens.takeIf { hasOutput || requests == 0L }
    val missingTokens: Boolean get() = tokenReportedRequests < requests
    val partialEstimate: Boolean get() = pricedRequests > 0L && pricedRequests < requests
}

data class AiUsageDay(val label: String, val totals: AiUsageTotals)
data class AiUsageModel(val modelId: String, val totals: AiUsageTotals)

data class AiUsage(
    val totals: AiUsageTotals = AiUsageTotals(),
    val lastSevenDays: List<AiUsageDay> = emptyList(),
    val byModel: List<AiUsageModel> = emptyList(),
)

sealed interface AiBalance {
    data object NotConfigured : AiBalance
    data object Disabled : AiBalance
    data object Unsaved : AiBalance
    data object NotQueried : AiBalance
    data object Loading : AiBalance
    data object Unavailable : AiBalance
    data class Amount(val amount: String, val currency: String = "") : AiBalance
}

data class AiSettingsUiState(
    val enabled: Boolean = false,
    val configuration: AiConfiguration = AiConfiguration(),
    val models: List<AiModel> = emptyList(),
    val usage: AiUsage = AiUsage(),
    val balance: AiBalance = AiBalance.NotQueried,
    val busy: AiOperation? = null,
    val completed: AiOperation? = null,
    val issue: AiIssue? = null,
) {
    fun visibleBalance(pendingEdit: Boolean): AiBalance = when {
        pendingEdit -> AiBalance.Unsaved
        configuration.balancePath.isBlank() -> AiBalance.NotConfigured
        !enabled -> AiBalance.Disabled
        else -> balance
    }
}

sealed interface AiSettingsAction {
    data class SetEnabled(val enabled: Boolean) : AiSettingsAction
    data class Save(val edit: AiConfigurationEdit) : AiSettingsAction
    data object ListModels : AiSettingsAction
    data object Test : AiSettingsAction
    data class RefreshUsage(val includeBalance: Boolean) : AiSettingsAction
}

data class AiSource(val title: String, val url: String) {
    override fun toString() = "AiSource(redacted)"
}

/** A first pass for displaying citations. In-app image loading also checks each redirect and address. */
fun safeAiLink(raw: String): Boolean {
    if (raw.length > 2_048 || !raw.startsWith("https://", ignoreCase = true) ||
        raw.any { it.isWhitespace() || it.isISOControl() || it == '\\' || it.category == CharCategory.FORMAT }
    ) return false
    val authority = raw.drop(8).takeWhile { it != '/' && it != '?' && it != '#' }
    val host = authority.removeSuffix(":443")
    if (host.length !in 3..253 || host.any { it !in 'a'..'z' && it !in 'A'..'Z' && it !in '0'..'9' && it !in ".-" }) {
        return false
    }
    val labels = host.lowercase().split('.')
    if (labels.size < 2 || labels.any { it.length !in 1..63 || it.startsWith('-') || it.endsWith('-') }) return false
    val suffix = labels.last()
    return suffix.length >= 2 && suffix.all { it in 'a'..'z' } &&
        suffix !in setOf("localhost", "local", "localdomain", "internal", "lan", "home", "arpa", "onion")
}

data class AiAssistResult(
    val text: String = "",
    val sources: List<AiSource> = emptyList(),
    val mode: AiAssistMode = AiAssistMode.TEXT,
) {
    override fun toString() = "AiAssistResult(redacted)"
}

data class AiAssistRequest(
    val prompt: String,
    val modelId: String,
    val strength: AiStrength,
    val mode: AiAssistMode,
) {
    override fun toString() = "AiAssistRequest(redacted)"
}

data class AiAssistUiState(
    val masterEnabled: Boolean = false,
    val roomEnabled: Boolean = false,
    val autoEnabled: Boolean = false,
    val configured: Boolean = false,
    // Display a configured hostname or endpoint without credentials or query values.
    val endpoint: String = "",
    val providerRevision: Long = 0L,
    val models: List<AiModel> = emptyList(),
    val modelId: String = "",
    val strength: AiStrength = AiStrength.BALANCED,
    val allowedModes: Set<AiAssistMode> = setOf(AiAssistMode.TEXT),
    val busy: Boolean = false,
    val result: AiAssistResult? = null,
    val issue: AiIssue? = null,
    val autoStarting: Boolean = false,
    val autoIssue: AiIssue? = null,
    val autoRunningElsewhere: Boolean = false,
    val selectionRevision: Long = 0L,
)

sealed interface AiAssistAction {
    data class SetRoomEnabled(val enabled: Boolean) : AiAssistAction
    data class SetAutomatic(val enabled: Boolean) : AiAssistAction
    data class SelectModel(val modelId: String) : AiAssistAction
    data class SelectStrength(val strength: AiStrength) : AiAssistAction
    data class Submit(val request: AiAssistRequest, val endpoint: String, val providerRevision: Long) : AiAssistAction {
        override fun toString() = "Submit(redacted)"
    }
}
