package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSettingsPage(
    state: AiSettingsUiState,
    onAction: (AiSettingsAction) -> Unit,
    topPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
    agent: RinloAgent? = null,
    harness: HarnessAccount? = null,
) {
    val saved = state.configuration
    var draft by remember(saved) { mutableStateOf(saved) }
    var keyInput by remember { mutableStateOf("") }
    var clearKey by remember { mutableStateOf(false) }
    var headers by remember { mutableStateOf<List<AiRequestHeader>?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var pricing by rememberSaveable { mutableStateOf(false) }
    val busy = state.busy != null
    val refreshing = state.busy == AiOperation.REFRESH
    val pendingEdit = draft != saved || keyInput.isNotEmpty() || clearKey || headers != null
    val canCallProvider = state.enabled && !busy && !pendingEdit && saved.endpoint.isNotBlank()
    val headerRows = headers
    val headerNames = headerRows.orEmpty().map { it.name.trim().lowercase() }.filter(String::isNotBlank)
    val endpointChanged = draft.endpoint.trim() != saved.endpoint
    val searchSupported = draft.protocol != AiProtocol.OPENAI_CHAT
    val headersValid = headerRows.orEmpty().size <= AI_HEADER_LIMIT && headerRows.orEmpty().all {
        it.name.isBlank() && it.value.isBlank() || it.name.isNotBlank() && it.value.isNotBlank()
    } && headerNames.distinct().size == headerNames.size
    val endpointValid = draft.endpoint.trim().let { it.startsWith("https://") && it.length in 9..1024 }
    val canSave = !busy && pendingEdit && endpointValid && headersValid
    val chatEnabled = LocalMemberFeatures.current.chat
    LaunchedEffect(state.completed, state.busy) {
        if (state.completed == AiOperation.SAVE && state.busy == null && state.issue == null) {
            keyInput = ""
            clearKey = false
            headers = null
        }
    }

    val settingsItems: LazyListScope.() -> Unit = {
        item("master") {
            AppCard(Modifier.fillMaxWidth()) {
                AppSwitchItem(
                    title = stringResource(Res.string.ai_master_toggle),
                    summary = stringResource(Res.string.ai_master_summary),
                    checked = state.enabled,
                    enabled = !busy || state.enabled,
                    onCheckedChange = { if (!it || !busy) onAction(AiSettingsAction.SetEnabled(it)) },
                )
            }
        }
        if (harness != null) {
            item("harness") { RinloHarnessCard(harness, enabled = state.enabled) }
        }
        if (saved.endpoint.isNotBlank() || state.usage.totals.requests > 0) item("usage") { AiUsageOverview(state.usage, state.visibleBalance(pendingEdit)) }
        if (agent != null && canCallProvider && endpointValid && saved.modelId.isNotBlank()) {
            item("agent") { RinloAgentCard(agent, saved, distinguishService = harness != null) }
        }
        item("service") {
            SettingsGroup(stringResource(Res.string.ai_service_section)) {
                Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val protocols = AiProtocol.entries
                    SettingsChoice(
                        title = stringResource(Res.string.ai_protocol),
                        icon = SettingsIcon.AI,
                        options = protocols.map { stringResource(it.label()) },
                        selectedIndex = draft.protocol.ordinal,
                        onSelect = { index -> if (!busy) protocols.getOrNull(index)?.let { draft = draft.copy(protocol = it) } },
                    )
                    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppField(
                            value = draft.endpoint,
                            onValueChange = { draft = draft.copy(endpoint = it) },
                            label = stringResource(Res.string.ai_endpoint),
                            helper = stringResource(if (endpointChanged && (saved.keyConfigured || saved.headerNames.isNotEmpty()))
                                Res.string.ai_service_changed else Res.string.ai_endpoint_hint),
                            invalid = draft.endpoint.isNotEmpty() && !endpointValid,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                        AppField(
                            value = keyInput,
                            onValueChange = { keyInput = it; clearKey = false },
                            label = stringResource(Res.string.ai_api_key),
                            helper = when {
                                clearKey -> stringResource(Res.string.ai_key_remove_pending)
                                saved.keyConfigured && !endpointChanged -> stringResource(Res.string.ai_key_saved)
                                else -> null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = PasswordVisualTransformation(),
                        )
                        if (saved.keyConfigured) {
                            SettingsRow(
                                title = stringResource(if (clearKey) Res.string.ai_key_keep else Res.string.ai_key_remove),
                                icon = SettingsIcon.RESET, enabled = !busy, destructive = !clearKey, showArrow = false,
                                onClick = { clearKey = !clearKey; keyInput = "" },
                            )
                        }
                        AppField(
                            value = draft.modelId,
                            onValueChange = { draft = draft.copy(modelId = it) },
                            label = stringResource(Res.string.ai_default_model),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                        )
                    }
                    if (!endpointChanged && draft.protocol == saved.protocol && state.models.isNotEmpty()) {
                        AiModelChoice(state.models, draft.modelId) { if (!busy) draft = draft.copy(modelId = it) }
                    }
                }
            }
        }
        item("advanced") {
            SettingsGroup {
                SettingsRow(
                    title = stringResource(Res.string.ai_advanced),
                    icon = SettingsIcon.EDIT,
                    summary = if (!headersValid) stringResource(Res.string.ai_headers_invalid) else null,
                    value = stringResource(if (advanced) Res.string.ai_collapse else Res.string.ai_expand),
                    showArrow = false,
                    onClick = { advanced = !advanced },
                )
                if (advanced) {
                    AiRequestHeaders(
                        savedNames = saved.headerNames,
                        draft = headerRows,
                        enabled = !busy,
                        onChange = { headers = it },
                    )
                }
            }
        }
        if (chatEnabled) item("search") {
            SettingsGroup {
                if (searchSupported) {
                    AppSwitchItem(
                        title = stringResource(Res.string.ai_web_toggle),
                        summary = stringResource(Res.string.ai_optional_search_note),
                        checked = draft.allowWeb,
                        enabled = !busy,
                        onCheckedChange = { draft = draft.copy(allowWeb = it) },
                    )
                } else {
                    SettingsRow(stringResource(Res.string.ai_modes), icon = SettingsIcon.SEARCH,
                        summary = stringResource(Res.string.ai_search_unavailable), showArrow = false)
                }
                AppSwitchItem(
                    title = stringResource(Res.string.ai_meme_toggle),
                    summary = stringResource(Res.string.ai_automatic_gif_note),
                    checked = draft.allowMeme,
                    enabled = !busy,
                    onCheckedChange = { draft = draft.copy(allowMeme = it) },
                )
            }
        }
        item("pricing") {
            SettingsGroup {
                SettingsRow(
                    title = stringResource(Res.string.ai_pricing),
                    icon = SettingsIcon.OVERVIEW,
                    value = stringResource(if (pricing) Res.string.ai_collapse else Res.string.ai_expand),
                    showArrow = false,
                    onClick = { pricing = !pricing },
                )
                if (pricing) Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AppField(
                        value = draft.inputPriceUsd,
                        onValueChange = { draft = draft.copy(inputPriceUsd = it) },
                        label = stringResource(Res.string.ai_price_input),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    AppField(
                        value = draft.outputPriceUsd,
                        onValueChange = { draft = draft.copy(outputPriceUsd = it) },
                        label = stringResource(Res.string.ai_price_output),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    AppField(
                        value = draft.balancePath,
                        onValueChange = { draft = draft.copy(balancePath = it) },
                        label = stringResource(Res.string.ai_balance_path),
                        helper = stringResource(Res.string.ai_balance_path_hint),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                }
            }
        }
        item("actions") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.issue?.let { AiIssueText(it) }
                if (busy && !refreshing) AppProgress(Modifier.fillMaxWidth())
                if (!busy && state.issue == null && !pendingEdit) state.completed?.takeUnless { it == AiOperation.USAGE }?.let { operation ->
                    AppText(
                        stringResource(operation.completedLabel()),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = LocalRinloColors.current.primary,
                    )
                }
                AppButton(
                    stringResource(Res.string.ai_save),
                    onClick = {
                        onAction(
                            AiSettingsAction.Save(
                                AiConfigurationEdit(
                                    configuration = draft.copy(
                                        endpoint = draft.endpoint.trim(), modelId = draft.modelId.trim(),
                                        balancePath = draft.balancePath.trim(), inputPriceUsd = draft.inputPriceUsd.trim(),
                                        outputPriceUsd = draft.outputPriceUsd.trim(),
                                    ),
                                    apiKey = if (clearKey) "" else keyInput.takeIf(String::isNotEmpty),
                                    headers = headers?.filterNot { it.name.isBlank() && it.value.isBlank() },
                                ),
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = canSave,
                )
                if (pendingEdit || !state.enabled) {
                    AppText(
                        stringResource(if (pendingEdit) Res.string.ai_save_first else Res.string.ai_enable_first),
                        style = RinloType.detail,
                        color = LocalRinloColors.current.muted,
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AppButton(
                        stringResource(Res.string.ai_list_models),
                        onClick = { onAction(AiSettingsAction.ListModels) },
                        modifier = Modifier.weight(1f).widthIn(min = 140.dp),
                        enabled = canCallProvider,
                        primary = false,
                        compact = true,
                    )
                    AppButton(
                        stringResource(Res.string.ai_test),
                        onClick = { onAction(AiSettingsAction.Test) },
                        modifier = Modifier.weight(1f).widthIn(min = 140.dp),
                        enabled = canCallProvider && saved.modelId.isNotBlank(),
                        primary = false,
                        compact = true,
                    )
                }
            }
        }
    }
    AppPullToRefresh(
        isRefreshing = refreshing,
        onRefresh = { onAction(AiSettingsAction.RefreshUsage(includeBalance = canCallProvider)) },
        modifier = modifier.fillMaxSize(),
        topContentPadding = topPadding,
        canRefresh = !busy,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 720.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                content = settingsItems,
            )
        }
    }
}

@Composable
private fun AiRequestHeaders(
    savedNames: List<String>,
    draft: List<AiRequestHeader>?,
    enabled: Boolean,
    onChange: (List<AiRequestHeader>?) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (draft == null && savedNames.isNotEmpty()) {
            AppText(stringResource(Res.string.ai_headers_saved), style = RinloType.section)
            savedNames.forEach { name -> AppText(name, style = RinloType.detail) }
        }
        if (draft == null) {
            AppButton(
                stringResource(if (savedNames.isEmpty()) Res.string.ai_add_header else Res.string.ai_headers_replace),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    onChange(savedNames.map { AiRequestHeader(name = it) }.ifEmpty { listOf(AiRequestHeader()) })
                },
                enabled = enabled,
                primary = false,
            )
        } else {
            draft.forEachIndexed { index, row ->
                AppField(
                    row.name, { text -> onChange(draft.mapIndexed { i, it -> if (index == i) it.copy(name = text) else it }) },
                    stringResource(Res.string.ai_header_name),
                    modifier = Modifier.fillMaxWidth(), enabled = enabled,
                )
                AppField(
                    row.value, { text -> onChange(draft.mapIndexed { i, it -> if (index == i) it.copy(value = text) else it }) },
                    stringResource(Res.string.ai_header_value),
                    modifier = Modifier.fillMaxWidth(), enabled = enabled,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(),
                )
                AppButton(
                    stringResource(Res.string.ai_remove_header, index + 1),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onChange(draft.filterIndexed { i, _ -> i != index }) },
                    enabled = enabled,
                    primary = false,
                    compact = true,
                )
            }
            AppButton(
                stringResource(Res.string.ai_add_header),
                modifier = Modifier.fillMaxWidth(),
                onClick = { onChange(draft + AiRequestHeader()) },
                enabled = enabled && draft.size < AI_HEADER_LIMIT,
                primary = false,
                compact = true,
            )
            AppButton(
                stringResource(Res.string.ai_headers_keep),
                modifier = Modifier.fillMaxWidth(),
                onClick = { onChange(null) },
                enabled = enabled,
                primary = false,
                compact = true,
            )
        }
    }
}
