package io.github.kangqiovo.rinlo

import android.content.Context
import io.github.kangqiovo.rinlo.chat.AutoReplyPrefix
import io.github.kangqiovo.rinlo.ui.RinloAction
import io.github.kangqiovo.rinlo.ui.AiAssistAction
import io.github.kangqiovo.rinlo.ui.AiAssistMode
import io.github.kangqiovo.rinlo.ui.AiAssistResult
import io.github.kangqiovo.rinlo.ui.AiAssistUiState
import io.github.kangqiovo.rinlo.ui.AiBalance as BalanceUi
import io.github.kangqiovo.rinlo.ui.AiConfiguration
import io.github.kangqiovo.rinlo.ui.AiConfigurationEdit
import io.github.kangqiovo.rinlo.ui.AiIssue
import io.github.kangqiovo.rinlo.ui.AiModel
import io.github.kangqiovo.rinlo.ui.AiOperation
import io.github.kangqiovo.rinlo.ui.AiProtocol as ProtocolUi
import io.github.kangqiovo.rinlo.ui.AiSettingsAction
import io.github.kangqiovo.rinlo.ui.AiSettingsUiState
import io.github.kangqiovo.rinlo.ui.AiSource
import io.github.kangqiovo.rinlo.ui.AiStrength
import io.github.kangqiovo.rinlo.ui.AiUsage as UsageUi
import io.github.kangqiovo.rinlo.ui.AiUsageDay
import io.github.kangqiovo.rinlo.ui.AiUsageModel
import io.github.kangqiovo.rinlo.ui.AiUsageTotals
import java.math.BigDecimal
import java.net.URI
import java.security.MessageDigest
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

internal class AiController(
    context: Context, private val scope: CoroutineScope, private val gateway: AiGateway = AiGateway(),
) {
    private val context = context.applicationContext
    private val policy = this.context.getSharedPreferences("rinlo-ai-preferences", Context.MODE_PRIVATE)
    val harness = RinloHarnessAccount(this.context, scope)
    private val mutableSettings = MutableStateFlow(AiSettingsUiState())
    val settings = mutableSettings.asStateFlow()
    private val mutableRooms = MutableStateFlow<Map<String, AiAssistUiState>>(emptyMap())
    val rooms = mutableRooms.asStateFlow()
    private var account: Account? = null
    private var configuration: AiConfig? = null
    private var providerRevision = 0L
    private var settingsJob: Job? = null
    private val assistJobs = mutableMapOf<String, Job>()

    private data class Account(val id: String, val store: AiStorage)

    private fun accountId(userId: String) = MessageDigest.getInstance("SHA-256").digest(userId.encodeToByteArray())
        .take(16).joinToString("") { "%02x".format(it) }

    fun attach(userId: String) {
        val id = accountId(userId)
        if (account?.id == id) return
        detach()
        val target = Account(id, AiStorage(context, "rinlo-ai-$id"))
        account = target
        runSettings(AiOperation.USAGE) { owner ->
            val saved = owner.store.readConfig()
            val usage = owner.store.summary().toUi()
            if (account === owner) {
                configuration = saved
                providerRevision++
                mutableSettings.value = AiSettingsUiState(
                    enabled = policy.getBoolean("$id.master", false),
                    configuration = saved?.toUi(
                        allowWeb = policy.getBoolean("$id.web", false),
                        allowMeme = policy.getBoolean("$id.meme", false),
                    ) ?: AiConfiguration(),
                    models = saved?.model?.takeIf(String::isNotBlank)?.let { listOf(AiModel(it)) }.orEmpty(),
                    usage = usage,
                    busy = AiOperation.USAGE,
                )
            }
        }
    }

    fun detach() {
        harness.close()
        settingsJob?.cancel()
        cancelAssists()
        account = null
        configuration = null
        mutableSettings.value = AiSettingsUiState()
        mutableRooms.value = emptyMap()
    }

    private fun cancelAssists() {
        val jobs = assistJobs.values.toList()
        assistJobs.clear()
        jobs.forEach { it.cancel() }
        if (jobs.isNotEmpty()) mutableRooms.update { rooms ->
            rooms.mapValues { (_, room) -> if (room.busy) room.copy(busy = false) else room }
        }
    }

    fun settingsAction(action: AiSettingsAction) {
        val owner = account ?: return
        when (action) {
            is AiSettingsAction.SetEnabled -> {
                policy.edit().putBoolean("${owner.id}.master", action.enabled).apply()
                if (!action.enabled) {
                    cancelAssists()
                    harness.close()
                }
                mutableSettings.update { it.copy(enabled = action.enabled, balance = BalanceUi.NotQueried) }
                mutableRooms.update { rooms ->
                    rooms.mapValues { (_, state) ->
                        state.copy(
                            masterEnabled = action.enabled, roomEnabled = state.roomEnabled && action.enabled,
                            busy = false, result = null, issue = null, autoIssue = null,
                        )
                    }
                }
            }
            is AiSettingsAction.Save -> runSettings(AiOperation.SAVE) { save(it, action.edit) }
            AiSettingsAction.ListModels -> runSettings(AiOperation.LIST_MODELS) {
                val config = configuration ?: throw AiFailure(AiFailureReason.INVALID_CONFIG)
                val ids = gateway.listModels(config)
                val models = (ids + config.model).filter(String::isNotBlank).distinct().map(::AiModel)
                if (account === it) {
                    mutableSettings.update { state -> state.copy(models = models) }
                    // Discovery can omit a model the user selected. It must not
                    // redirect an approved conversation or invalidate its draft.
                    mutableRooms.update { rooms ->
                        rooms.mapValues { (_, room) ->
                            room.copy(models = models, modelId = room.modelId.ifBlank { models.firstOrNull()?.id.orEmpty() })
                        }
                    }
                }
            }
            AiSettingsAction.Test -> runSettings(AiOperation.TEST) { owner ->
                val config = configuration ?: throw AiFailure(AiFailureReason.INVALID_CONFIG)
                withRecordedUsage({ record(owner, config, it) }) { gateway.test(config) }
            }
            is AiSettingsAction.RefreshUsage -> runSettings(AiOperation.REFRESH) { current ->
                mutableSettings.update { it.copy(balance = BalanceUi.NotQueried) }
                val usage = current.store.summary().toUi()
                if (account !== current) return@runSettings
                mutableSettings.update { it.copy(usage = usage) }
                val config = configuration?.takeIf { action.includeBalance && mutableSettings.value.enabled }
                    ?: return@runSettings
                gateway.refreshBalance(config) { balance ->
                    if (account === current && configuration === config && mutableSettings.value.enabled) {
                        mutableSettings.update { it.copy(balance = balance) }
                    }
                }
            }
        }
    }

    private suspend fun save(owner: Account, edit: AiConfigurationEdit) {
        val desired = edit.configuration
        val existing = configuration
        val sameOrigin = existing?.baseUrl?.let(::httpsOrigin) == httpsOrigin(desired.endpoint)
        val protocol = when (desired.protocol) {
            ProtocolUi.OPENAI_CHAT -> AiProtocol.OPENAI_CHAT
            ProtocolUi.OPENAI_RESPONSES -> AiProtocol.OPENAI_RESPONSES
            ProtocolUi.ANTHROPIC -> AiProtocol.ANTHROPIC_MESSAGES
        }
        val value = AiConfig(
            protocol = protocol,
            baseUrl = desired.endpoint.trim(),
            apiKey = edit.apiKey?.trim() ?: existing?.apiKey?.takeIf { sameOrigin }.orEmpty(),
            model = desired.modelId.trim(),
            headers = edit.headers?.associate { it.name.trim() to it.value }
                ?: existing?.headers?.takeIf { sameOrigin }.orEmpty(),
            balancePath = desired.balancePath.trim().takeIf(String::isNotEmpty),
            inputPricePerMillion = desired.inputPriceUsd.trim().takeIf(String::isNotEmpty),
            outputPricePerMillion = desired.outputPriceUsd.trim().takeIf(String::isNotEmpty),
        )
        validateAiConfig(value, requireModel = false)
        cancelAssists()
        owner.store.writeConfig(value)
        if (account !== owner) return
        policy.edit().putBoolean("${owner.id}.web", desired.allowWeb)
            .putBoolean("${owner.id}.meme", desired.allowMeme).apply()
        configuration = value
        providerRevision++
        mutableSettings.update {
            it.copy(
                configuration = value.toUi(desired.allowWeb, desired.allowMeme),
                balance = BalanceUi.NotQueried,
                models = savedModelChoices(existing, value, it.models),
            )
        }
        refreshRooms()
    }

    fun agentSession(
        userId: String,
        useAccount: Boolean,
        current: () -> Boolean,
        commit: (List<RinloAction>) -> Boolean,
        outbox: AgentOutbox,
    ): RinloAgentSession? {
        val owner = account?.takeIf { it.id == accountId(userId) } ?: return null
        if (useAccount) return harness.agentSession(
            current = { current() && account === owner && settings.value.enabled },
            record = { model, usage ->
                val entry = AiConfig(AiProtocol.ANTHROPIC_MESSAGES, "https://api.deepseek.com", "", "Harness/$model")
                if (account === owner) record(owner, entry, usage)
            },
            commit = commit, outbox = outbox,
        )
        val revision = providerRevision
        val saved = configuration ?: return null
        if (saved.model.isBlank()) return null
        return RinloAgentSession(
            current = {
                current() && account === owner && providerRevision == revision &&
                    configuration === saved && settings.value.enabled && settings.value.busy == null
            },
            propose = { command ->
                val (actions, usage) = gateway.planActions(saved, command)
                if (account === owner) record(owner, saved, usage)
                actions
            },
            commit = commit, outbox = outbox,
        )
    }

    fun room(roomId: String): AiAssistUiState = mutableRooms.value[roomId] ?: roomBase()

    fun assistAction(roomId: String, action: AiAssistAction) {
        val owner = account ?: return
        val state = room(roomId)
        if (!state.masterEnabled || !state.configured) return
        when (action) {
            is AiAssistAction.SetRoomEnabled -> {
                if (action.enabled == state.roomEnabled) return
                if (!action.enabled) assistJobs.remove(roomId)?.cancel()
                setRoom(roomId, state.copy(roomEnabled = action.enabled, busy = false, result = null,
                    issue = null, autoIssue = null))
            }
            is AiAssistAction.SelectModel -> if (state.models.any { it.id == action.modelId }) {
                setRoom(roomId, state.selectReplyStyle(modelId = action.modelId))
            }
            is AiAssistAction.SelectStrength -> setRoom(roomId, state.selectReplyStyle(strength = action.strength))
            is AiAssistAction.SetAutomatic -> Unit
            is AiAssistAction.Submit -> {
                val request = action.request
                val configured = configuration ?: return
                if (!state.roomEnabled || roomId in assistJobs || settings.value.busy == AiOperation.SAVE ||
                    request.modelId != state.modelId || request.strength != state.strength ||
                    request.mode !in state.allowedModes || request.prompt.isBlank() || request.prompt.length > 6_000
                ) return
                val config = configured.copy(model = request.modelId)
                val revision = providerRevision
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    val mine = coroutineContext.job
                    fun current() = mutableRooms.value[roomId]?.takeIf {
                        account === owner && assistJobs[roomId] === mine && mine.isActive &&
                            it.masterEnabled && it.roomEnabled && it.providerRevision == revision &&
                            it.selectionRevision == state.selectionRevision
                    }
                    try {
                        val suggestion = withRecordedUsage({ record(owner, config, it) }) {
                            gateway.generateApproved(config, revision, action)
                        }
                        current()?.let { active ->
                            val result = suggestion.resultFor(request.mode)
                            setRoom(roomId, active.copy(
                                result = result,
                                issue = AiIssue.UNAVAILABLE.takeIf { result == null },
                            ))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        current()?.let { setRoom(roomId, it.copy(issue = failure.uiIssue())) }
                    } finally {
                        if (assistJobs[roomId] === mine) {
                            assistJobs.remove(roomId)
                            setRoom(roomId, room(roomId).copy(busy = false))
                        }
                    }
                }
                assistJobs[roomId] = job
                setRoom(roomId, state.copy(busy = true, result = null, issue = null))
                job.start()
            }
        }
    }

    fun canRunAutomatically(roomId: String): Boolean = room(roomId).let {
        mutableSettings.value.busy != AiOperation.SAVE && it.masterEnabled && it.roomEnabled &&
            it.configured && it.modelId.isNotBlank()
    }

    // Curated GIFs are fetched by the app and require no provider-side search capability.
    fun allowsAutomaticReactions(): Boolean = mutableSettings.value.configuration.allowMeme

    fun automaticStatus(roomId: String, issue: AiIssue?) {
        val current = room(roomId)
        if (current.autoIssue != issue) setRoom(roomId, current.copy(autoIssue = issue))
    }

    suspend fun automaticDraft(roomId: String, incoming: String): AutoReplyDraft? {
        if (!canRunAutomatically(roomId)) return null
        val owner = account ?: return null
        val current = room(roomId)
        val config = configuration?.copy(model = current.modelId) ?: return null
        return gateway.draftForSelection(config, current, incoming,
            record = { record(owner, config, it) },
            // The SDK also calls this on IO. Only read thread-safe StateFlows here. Detach clears
            // rooms and every new account or configuration increments providerRevision.
            current = {
                mutableRooms.value[roomId]?.takeIf {
                    it.masterEnabled && it.roomEnabled && it.configured && mutableSettings.value.busy != AiOperation.SAVE
                }
            },
        )
    }

    private fun roomBase(): AiAssistUiState {
        val saved = configuration
        val settings = mutableSettings.value
        val modes = buildSet {
            add(AiAssistMode.TEXT)
            if (saved?.protocol?.supportsWebSearch == true) {
                if (settings.configuration.allowWeb) add(AiAssistMode.WEB)
                if (settings.configuration.allowMeme) add(AiAssistMode.MEME)
            }
        }
        val model = saved?.model.orEmpty().ifBlank { settings.models.firstOrNull()?.id.orEmpty() }
        return AiAssistUiState(
            masterEnabled = settings.enabled,
            configured = saved != null,
            endpoint = saved?.baseUrl.orEmpty(),
            providerRevision = providerRevision,
            models = settings.models,
            modelId = model,
            allowedModes = modes,
        )
    }

    private fun refreshRooms() {
        val base = roomBase()
        mutableRooms.update { it.mapValues { (_, room) ->
            val selected = room.modelId.takeIf { id -> base.models.any { it.id == id } } ?: base.modelId
            base.copy(
                roomEnabled = base.masterEnabled && room.roomEnabled,
                modelId = selected,
                strength = room.strength,
                selectionRevision = room.selectionRevision + if (selected == room.modelId) 0L else 1L,
            )
        } }
    }

    private fun setRoom(roomId: String, state: AiAssistUiState) = mutableRooms.update { it + (roomId to state) }

    private fun runSettings(operation: AiOperation, block: suspend (Account) -> Unit) {
        val owner = account ?: return
        if (settingsJob?.isActive == true) return
        mutableSettings.update { it.copy(busy = operation, issue = null, completed = null) }
        settingsJob = scope.launch {
            try {
                block(owner)
                if (account === owner) mutableSettings.update { it.copy(completed = operation) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (account === owner) mutableSettings.update { it.copy(issue = failure.uiIssue()) }
            } finally {
                if (account === owner) mutableSettings.update { it.copy(busy = null) }
            }
        }
    }

    private suspend fun record(owner: Account, config: AiConfig, usage: AiUsage) {
        owner.store.record(config, usage)
        val summary = owner.store.summary().toUi()
        if (account === owner) mutableSettings.update {
            // Independent rooms can resume in a different order after reading the ledger.
            if (summary.totals.requests < it.usage.totals.requests) it else it.copy(usage = summary)
        }
    }
}

internal suspend fun AiGateway.refreshBalance(config: AiConfig, update: (BalanceUi) -> Unit) {
    if (config.balancePath.isNullOrBlank()) return update(BalanceUi.NotConfigured)
    update(BalanceUi.Loading)
    val value = try {
        queryBalance(config) ?: throw AiFailure(AiFailureReason.UNSUPPORTED)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        update(BalanceUi.Unavailable)
        throw failure
    }
    update(BalanceUi.Amount(value.amount, value.currency.orEmpty()))
}

internal fun AiAssistUiState.selectReplyStyle(
    modelId: String = this.modelId, strength: AiStrength = this.strength,
): AiAssistUiState = if (modelId == this.modelId && strength == this.strength) this else copy(
    modelId = modelId, strength = strength, selectionRevision = selectionRevision + 1,
    result = null, issue = null, autoIssue = null,
)

private suspend fun withRecordedUsage(record: suspend (AiUsage) -> Unit, request: suspend () -> AiAnswer): AiAnswer {
    val answer = try {
        request()
    } catch (failure: AiFailure) {
        failure.usage?.let { record(it) }
        throw failure
    }
    record(answer.usage)
    return answer
}

/** Keep billed usage, but discard a draft if its selection changed even briefly during the request. */
internal suspend fun AiGateway.draftForSelection(
    config: AiConfig, selection: AiAssistUiState, incoming: String,
    record: suspend (AiUsage) -> Unit, current: () -> AiAssistUiState?,
): AutoReplyDraft {
    val answer = withRecordedUsage(record) { generateAutomaticReply(config, selection.strength, incoming) }
    val (body, reaction) = automaticChatContent(answer.text)
    return AutoReplyDraft(body, reaction) {
        val latest = current()
        latest != null && latest.providerRevision == selection.providerRevision &&
            latest.selectionRevision == selection.selectionRevision &&
            latest.modelId == selection.modelId && latest.strength == selection.strength
    }
}

// Only the small fixed reaction vocabulary can be passed to the separate image fetcher.
private val automaticControl = Regex("""\[REACTION:[^\]\r\n]{0,80}\]""", RegexOption.IGNORE_CASE)
private val allowedReaction = Regex("""\[REACTION:(smile|laugh|cheer|hug|thanks|wow)\]$""")

internal fun automaticChatContent(raw: String): Pair<String, String?> {
    val text = raw.trim().removePrefix(AutoReplyPrefix).trim()
    val body = automaticControl.replace(text, "").trim()
    if (body.length > 1_000) return "" to null
    return body to allowedReaction.find(text)?.groupValues?.get(1)?.takeIf { body.isNotBlank() }
}

/** Automatic mode sends just the current turn to the approved provider, without history or web tools. */
internal suspend fun AiGateway.generateAutomaticReply(config: AiConfig, strength: AiStrength, incoming: String): AiAnswer {
    return generate(
        config, incoming.take(AUTO_TURN_MAX_LENGTH), purpose = AiPurpose.AUTOMATIC,
        strength = io.github.kangqiovo.rinlo.AiStrength.valueOf(strength.name),
    )
}

/** A reviewed draft is authorized for exactly the provider configuration that was displayed. */
internal suspend fun AiGateway.generateApproved(
    config: AiConfig, revision: Long, approval: AiAssistAction.Submit,
): AiAnswer {
    val request = approval.request
    if (approval.endpoint != config.baseUrl || approval.providerRevision != revision || request.modelId != config.model) {
        throw AiFailure(AiFailureReason.INVALID_CONFIG)
    }
    return generate(
        config, request.prompt, webSearch = request.mode != AiAssistMode.TEXT,
        purpose = when (request.mode) {
            AiAssistMode.TEXT -> AiPurpose.DRAFT
            AiAssistMode.WEB -> AiPurpose.WEB
            AiAssistMode.MEME -> AiPurpose.REACTION
        },
        strength = io.github.kangqiovo.rinlo.AiStrength.valueOf(request.strength.name),
    )
}

internal fun AiAnswer.displayableFor(mode: AiAssistMode): Boolean =
    mode == AiAssistMode.TEXT || (usage.webSearchCalls ?: 0L) > 0L && citations.isNotEmpty()

internal fun AiAnswer.resultFor(mode: AiAssistMode): AiAssistResult? {
    if (!displayableFor(mode)) return null
    val body = text.trim().removePrefix(AutoReplyPrefix).trim()
    if (body.isEmpty() || body.length > 4_000 || body == AutoReplyPrefix.trimEnd()) return null
    return AiAssistResult(
        text = body,
        sources = if (mode == AiAssistMode.TEXT) emptyList() else citations.map { AiSource(it.title, it.url) },
        mode = mode,
    )
}

internal fun Exception.uiIssue(): AiIssue = when ((this as? AiFailure)?.reason) {
    AiFailureReason.INVALID_CONFIG -> AiIssue.INVALID_CONFIGURATION
    AiFailureReason.AUTHENTICATION -> AiIssue.UNAUTHORIZED
    AiFailureReason.UNSUPPORTED -> AiIssue.INCOMPATIBLE
    AiFailureReason.INVALID_PROMPT -> AiIssue.INVALID_PROMPT
    else -> AiIssue.UNAVAILABLE
}

internal fun savedModelChoices(previous: AiConfig?, saved: AiConfig, discovered: List<AiModel>): List<AiModel> {
    val sameProvider = previous != null && previous.protocol == saved.protocol &&
        previous.baseUrl.trimEnd('/') == saved.baseUrl.trimEnd('/') &&
        previous.apiKey == saved.apiKey && previous.headers == saved.headers
    val choices = if (sameProvider) discovered else emptyList()
    if (saved.model.isBlank() || choices.any { it.id == saved.model }) return choices
    return choices + AiModel(saved.model)
}

private fun httpsOrigin(raw: String): String? = runCatching {
    val uri = URI(raw.trim())
    if (uri.scheme != "https" || uri.host == null) null else
        URI("https", null, uri.host.lowercase(), uri.port.takeUnless { it == 443 } ?: -1, null, null, null).toString()
}.getOrNull()

private fun AiConfig.toUi(allowWeb: Boolean, allowMeme: Boolean) = AiConfiguration(
    protocol = when (protocol) {
        AiProtocol.OPENAI_CHAT -> ProtocolUi.OPENAI_CHAT
        AiProtocol.OPENAI_RESPONSES -> ProtocolUi.OPENAI_RESPONSES
        AiProtocol.ANTHROPIC_MESSAGES -> ProtocolUi.ANTHROPIC
    },
    endpoint = baseUrl, modelId = model, keyConfigured = apiKey.isNotEmpty(),
    headerNames = headers.keys.sorted(), balancePath = balancePath.orEmpty(),
    inputPriceUsd = inputPricePerMillion.orEmpty(), outputPriceUsd = outputPricePerMillion.orEmpty(),
    allowWeb = allowWeb, allowMeme = allowMeme,
)

internal fun AiUsageSummary.toUi(): UsageUi {
    fun totals(rows: List<AiModelUsage>): AiUsageTotals {
        val prices = rows.mapNotNull { it.estimatedCost?.toBigDecimalOrNull() }
        return AiUsageTotals(
            requests = rows.sumOf(AiModelUsage::requests), inputTokens = rows.sumOf(AiModelUsage::inputTokens),
            outputTokens = rows.sumOf(AiModelUsage::outputTokens), webSearches = rows.sumOf(AiModelUsage::webSearchCalls),
            estimatedUsd = prices.takeIf { it.isNotEmpty() }?.fold(BigDecimal.ZERO, BigDecimal::add)?.toPlainString(),
            tokenReportedRequests = rows.sumOf(AiModelUsage::tokenReportedRequests),
            pricedRequests = rows.sumOf(AiModelUsage::pricedRequests),
            hasInput = rows.any(AiModelUsage::hasInput),
            hasOutput = rows.any(AiModelUsage::hasOutput),
        )
    }
    val days = byModel.groupBy(AiModelUsage::date)
    val today = LocalDate.now()
    return UsageUi(
        AiUsageTotals(totalRequests, inputTokens, outputTokens, webSearchCalls, estimatedCost,
            tokenReportedRequests, pricedRequests, byModel.any(AiModelUsage::hasInput), byModel.any(AiModelUsage::hasOutput)),
        (6 downTo 0).map { today.minusDays(it.toLong()).toString() }.map { AiUsageDay(it, totals(days[it].orEmpty())) },
        byModel.groupBy(AiModelUsage::model).map { AiUsageModel(it.key, totals(it.value)) }.sortedByDescending { it.totals.requests },
    )
}
