package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

private const val SourcePageSize = 3

/** A single reviewed result. Staging never sends the message. */
class AiMemePreview(
    val host: String,
    val image: @Composable (description: String) -> Unit,
    val stage: suspend () -> Boolean,
)

typealias LoadAiMeme = suspend (AiAssistResult, AiSource) -> AiMemePreview?

@Composable
internal expect fun AiSegmentedTabs(tabs: List<String>, secondSelected: Boolean, onSelect: (Boolean) -> Unit)

@Composable
internal expect fun AiAssistSurface(expanded: Boolean, content: @Composable () -> Unit)

@Composable
internal expect fun AiAssistHeader(
    modifier: Modifier, expanded: Boolean, summary: String,
    toggle: () -> Unit, stop: (() -> Unit)?,
)

/** Handle a pull only after the inner editor has actually reached its top.
 * Never consume the timeline, attachment tray, horizontal tabs or voice recorder gestures. */
private class AssistPull(private val threshold: Float, private val fold: () -> Unit) : NestedScrollConnection {
    var distance = 0f

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || consumed.y != 0f || available.y < 0f) distance = 0f
        if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
        distance += available.y
        if (distance >= threshold) {
            distance = 0f
            fold()
        }
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        val pulling = distance > 0f
        distance = 0f
        return if (pulling && available.y > 0f) Velocity(0f, available.y) else Velocity.Zero
    }
}

private data class AutomaticApproval(
    val endpoint: String,
    val revision: Long,
    val model: String,
    val strength: AiStrength,
)

@Composable
fun AiAssistPanel(
    state: AiAssistUiState,
    onAction: (AiAssistAction) -> Unit,
    onInsertDraft: (String) -> Unit,
    autoEligible: Boolean = false,
    modifier: Modifier = Modifier,
    onChooseMemeImage: (() -> Unit)? = null,
    onChooseMemeGif: (() -> Unit)? = null,
    loadMeme: LoadAiMeme? = null,
) {
    if (!state.masterEnabled) return
    val running = state.autoEnabled || state.autoStarting
    val keyboard = LocalSoftwareKeyboardController.current
    var expanded by remember { mutableStateOf(false) }
    var prompt by remember(state.roomEnabled, state.providerRevision) { mutableStateOf("") }
    var mode by remember(state.roomEnabled, state.providerRevision) { mutableStateOf(AiAssistMode.TEXT) }
    var pending by remember(state.roomEnabled, state.providerRevision) { mutableStateOf<AiAssistAction.Submit?>(null) }
    var approval by remember(state.roomEnabled, state.providerRevision, autoEligible, running, state.autoRunningElsewhere) {
        mutableStateOf<AutomaticApproval?>(null)
    }
    // Selecting the automatic tab only opens its controls. Only the separate consent dialog starts delivery.
    var preferAutomatic by remember(state.roomEnabled, state.providerRevision) {
        mutableStateOf(running || state.autoIssue != null)
    }
    val automatic = running || (autoEligible && preferAutomatic)
    val issue = if (automatic) state.autoIssue else state.issue
    val modes = AiAssistMode.entries.filter(state.allowedModes::contains)
    val requestMode = mode.takeIf(modes::contains) ?: AiAssistMode.TEXT
    val ready = state.roomEnabled && state.configured && !state.busy &&
        state.modelId.isNotBlank() && state.endpoint.isNotBlank()
    val colors = LocalRinloColors.current
    val summary = when {
        state.autoStarting -> Res.string.ai_auto_starting
        state.autoEnabled && issue != null -> Res.string.ai_auto_error
        state.autoEnabled -> Res.string.ai_auto_active
        !state.configured -> Res.string.ai_needs_config
        !state.roomEnabled -> Res.string.ai_room_off
        state.modelId.isBlank() -> Res.string.ai_needs_model
        automatic && state.autoRunningElsewhere -> Res.string.ai_auto_elsewhere
        issue != null -> Res.string.ai_request_failed
        automatic -> Res.string.ai_auto_stopped
        state.busy -> Res.string.ai_requesting
        state.result != null -> Res.string.ai_result_ready
        else -> Res.string.ai_manual_mode
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // The keyboard and the draft/attachment rows still need room below this accessory.
        val heightLimit = if (constraints.hasBoundedHeight) minOf(360.dp, maxHeight * 0.48f) else 360.dp
        val focus = LocalFocusManager.current
        var insideEditor by remember { mutableStateOf(false) }
        val fold by rememberUpdatedState {
            if (insideEditor) {
                focus.clearFocus(force = true)
                keyboard?.hide()
            }
            expanded = false
        }
        val threshold = with(LocalDensity.current) { 32.dp.toPx() }
        val pull = remember(threshold, expanded) { AssistPull(threshold) { fold() } }
        val seamless = LocalRinloAppearance.current.pageMotion == RinloPageMotion.SEAMLESS
        AiAssistSurface(expanded) {
            Column {
                AiAssistHeader(
                    modifier = Modifier.draggable(
                        state = rememberDraggableState { pull.distance += it },
                        orientation = Orientation.Vertical,
                        onDragStarted = { pull.distance = 0f },
                        onDragStopped = { velocity ->
                            val travel = pull.distance
                            pull.distance = 0f
                            if (expanded && (travel >= threshold || travel > 0 && velocity >= threshold * 18)) fold()
                            else if (!expanded && (travel <= -threshold || travel < 0 && velocity <= -threshold * 18)) expanded = true
                        },
                    ),
                    expanded = expanded,
                    summary = stringResource(summary),
                    toggle = { if (expanded) fold() else expanded = true },
                    stop = if (running) ({ onAction(AiAssistAction.SetAutomatic(false)) }) else null,
                )
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically(tween(if (seamless) 250 else 165), expandFrom = Alignment.Top) +
                        fadeIn(tween(140)),
                    exit = shrinkVertically(tween(if (seamless) 215 else 150), shrinkTowards = Alignment.Top) +
                        fadeOut(tween(110)),
                ) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = heightLimit)
                            .nestedScroll(pull).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AppSwitchItem(
                            title = stringResource(Res.string.ai_room_toggle),
                            summary = "",
                            checked = state.roomEnabled,
                            enabled = state.configured || state.roomEnabled,
                            onCheckedChange = { onAction(AiAssistAction.SetRoomEnabled(it)) },
                        )
                        if (state.roomEnabled && state.configured) {
                            if (autoEligible) {
                                AiSegmentedTabs(
                                    listOf(stringResource(Res.string.ai_manual_mode), stringResource(Res.string.ai_auto_toggle)),
                                    automatic,
                                ) { selectAutomatic ->
                                    if (selectAutomatic != automatic && (!state.busy || running)) {
                                        keyboard?.hide()
                                        pending = null
                                        approval = null
                                        preferAutomatic = selectAutomatic
                                        if (!selectAutomatic && (running || state.autoIssue != null)) {
                                            onAction(AiAssistAction.SetAutomatic(false))
                                        }
                                    }
                                }
                            }
                            AiAssistChoices(state, if (automatic) emptyList() else modes, requestMode, onAction) { mode = it }
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (automatic && state.autoRunningElsewhere) {
                                    AppText(stringResource(Res.string.ai_auto_switch_chat), color = colors.muted, style = RinloType.detail)
                                } else if (automatic && issue == AiIssue.UNAVAILABLE && !running) {
                                    AppText(stringResource(Res.string.ai_auto_check),
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                        color = colors.error, style = RinloType.detail)
                                } else if (issue != null) AiIssueText(issue)
                                if (state.modelId.isBlank()) {
                                    AppText(stringResource(Res.string.ai_needs_model), color = colors.muted, style = RinloType.detail)
                                } else if (automatic) {
                                    AppText(stringResource(Res.string.ai_auto_limits), style = RinloType.detail, color = colors.muted)
                                    if (state.autoStarting) AppProgress(Modifier.fillMaxWidth())
                                    if (!running && autoEligible) {
                                        ComposerAction(
                                            stringResource(Res.string.ai_auto_start), primary = true,
                                            onClick = {
                                                approval = AutomaticApproval(state.endpoint, state.providerRevision, state.modelId, state.strength)
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                            enabled = ready && !state.autoRunningElsewhere,
                                        )
                                    }
                                } else {
                                    if (state.busy) AppProgress(Modifier.fillMaxWidth())
                                    state.result?.let { result ->
                                        fun pickMedia(choose: () -> Unit) {
                                            keyboard?.hide()
                                            expanded = false
                                            choose()
                                        }
                                        AiAssistAnswer(
                                            result,
                                            onChooseImage = onChooseMemeImage?.let { choose -> { pickMedia(choose) } },
                                            onChooseGif = onChooseMemeGif?.let { choose -> { pickMedia(choose) } },
                                            loadMeme = loadMeme.takeIf { AiAssistMode.MEME in modes },
                                            onStaged = { expanded = false },
                                        ) { text ->
                                            onInsertDraft(text)
                                            expanded = false
                                        }
                                    }
                                    AppField(
                                        value = prompt,
                                        fieldModifier = Modifier.onFocusChanged { insideEditor = it.hasFocus },
                                        onValueChange = { prompt = it },
                                        label = stringResource(Res.string.ai_prompt),
                                        cornerRadius = 22.dp,
                                        helper = stringResource(if (prompt.length > AI_PROMPT_LIMIT)
                                            Res.string.ai_invalid_prompt else Res.string.ai_conversation_note),
                                        invalid = prompt.length > AI_PROMPT_LIMIT,
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !state.busy,
                                        maxLines = 5,
                                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                    )
                                    ComposerAction(
                                        stringResource(Res.string.ai_review), primary = true,
                                        onClick = {
                                            keyboard?.hide()
                                            pending = AiAssistAction.Submit(
                                                AiAssistRequest(prompt, state.modelId, state.strength, requestMode),
                                                state.endpoint, state.providerRevision,
                                            )
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = ready && prompt.isNotBlank() && prompt.length <= AI_PROMPT_LIMIT && requestMode in modes,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    val review = pending
    RinloDialog(
        show = !automatic && review != null,
        onDismiss = { pending = null },
        secure = true,
        scrollContent = true,
        title = stringResource(Res.string.ai_review),
    ) {
        if (review != null) {
            AppText(stringResource(Res.string.ai_request_dest), style = RinloType.section)
            SelectionContainer { AppText(review.endpoint, style = RinloType.detail) }
            AiMetricRow(stringResource(Res.string.ai_model), review.request.modelId)
            AiMetricRow(stringResource(Res.string.ai_strength), stringResource(review.request.strength.label()))
            AiMetricRow(stringResource(Res.string.ai_mode), stringResource(review.request.mode.label()))
            AppText(stringResource(Res.string.ai_request_text), style = RinloType.section)
            SelectionContainer { AppText(review.request.prompt) }
            RinloDialogAction(
                stringResource(Res.string.ai_send_request),
                onClick = {
                    pending = null
                    onAction(review)
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !automatic && ready && state.endpoint == review.endpoint &&
                    state.providerRevision == review.providerRevision && state.modelId == review.request.modelId &&
                    state.strength == review.request.strength && review.request.mode in modes,
                primary = true,
            )
        }
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { pending = null }, modifier = Modifier.fillMaxWidth())
    }
    val target = approval
    RinloDialog(
        show = autoEligible && automatic && !running && !state.autoRunningElsewhere && target != null,
        onDismiss = { approval = null },
        secure = true,
        scrollContent = true,
        title = stringResource(Res.string.ai_auto_confirm),
    ) {
        if (target != null) {
            AppText(stringResource(Res.string.ai_auto_consent), style = RinloType.detail)
            AppText(stringResource(Res.string.ai_request_dest), style = RinloType.section)
            SelectionContainer { AppText(target.endpoint, style = RinloType.detail) }
            AiMetricRow(stringResource(Res.string.ai_model), target.model)
            AiMetricRow(stringResource(Res.string.ai_strength), stringResource(target.strength.label()))
            RinloDialogAction(
                stringResource(Res.string.ai_auto_start),
                onClick = {
                    approval = null
                    onAction(AiAssistAction.SetAutomatic(true))
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = autoEligible && automatic && !running && !state.autoRunningElsewhere && ready &&
                    target.endpoint == state.endpoint && target.revision == state.providerRevision &&
                    target.model == state.modelId && target.strength == state.strength,
                primary = true,
            )
        }
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { approval = null }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun AiModelChoice(
    models: List<AiModel>,
    modelId: String,
    onSelect: (String) -> Unit,
) {
    if (models.isEmpty() && modelId.isBlank()) return
    val current = models.indexOfFirst { it.id == modelId }
    val labels = models.map { it.label.ifBlank { it.id } }
    val options = if (current >= 0) labels else listOf(modelId.ifBlank { stringResource(Res.string.ai_pick_model) }) + labels
    SettingsChoice(
        title = stringResource(Res.string.ai_model),
        icon = SettingsIcon.AI,
        options = options,
        selectedIndex = current.coerceAtLeast(0),
        onSelect = { index ->
            models.getOrNull(if (current >= 0) index else index - 1)?.let { onSelect(it.id) }
        },
    )
}

@Composable
private fun AiAssistChoices(
    state: AiAssistUiState,
    modes: List<AiAssistMode>,
    mode: AiAssistMode,
    onAction: (AiAssistAction) -> Unit,
    onSelectMode: (AiAssistMode) -> Unit,
) {
    AiModelChoice(state.models, state.modelId) { id ->
        if (!state.busy && id != state.modelId) onAction(AiAssistAction.SelectModel(id))
    }
    SettingsChoice(
        title = stringResource(Res.string.ai_strength),
        icon = SettingsIcon.EDIT,
        options = AiStrength.entries.map { stringResource(it.label()) },
        selectedIndex = state.strength.ordinal,
        onSelect = { index ->
            if (!state.busy && index != state.strength.ordinal) AiStrength.entries.getOrNull(index)?.let {
                onAction(AiAssistAction.SelectStrength(it))
            }
        },
    )
    if (modes.size > 1) {
        SettingsChoice(
            title = stringResource(Res.string.ai_mode),
            icon = SettingsIcon.SEARCH,
            options = modes.map { stringResource(it.label()) },
            selectedIndex = modes.indexOf(mode),
            onSelect = { index -> if (!state.busy) modes.getOrNull(index)?.let(onSelectMode) },
        )
    }
}

@Composable
private fun AiAssistAnswer(
    result: AiAssistResult,
    onChooseImage: (() -> Unit)?,
    onChooseGif: (() -> Unit)?,
    loadMeme: LoadAiMeme?,
    onStaged: () -> Unit,
    onInsertDraft: (String) -> Unit,
) {
    val links = LocalUriHandler.current
    val keyboard = LocalSoftwareKeyboardController.current
    var pendingLink by remember(result) { mutableStateOf<AiSource?>(null) }
    var confirmingLink by remember(result) { mutableStateOf(false) }
    var previewRequested by remember(result) { mutableStateOf(false) }
    var linkError by remember(result) { mutableStateOf(false) }
    var sourceLimit by remember(result) { mutableStateOf(SourcePageSize) }
    val sources = remember(result) { result.sources.filter { safeAiLink(it.url) }.distinctBy(AiSource::url) }
    val meme = result.mode == AiAssistMode.MEME
    if (result.text.isNotBlank()) {
        AppText(stringResource(Res.string.ai_result), style = RinloType.section)
        SelectionContainer {
            AppText(result.text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        ComposerAction(
            stringResource(Res.string.ai_insert_draft),
            onClick = { onInsertDraft(result.text) },
            modifier = Modifier.fillMaxWidth(),
            primary = false,
        )
    }
    if (sources.isNotEmpty()) {
        AppSectionTitle(stringResource(if (meme) Res.string.ai_meme_sources else Res.string.ai_sources))
        sources.take(sourceLimit).forEach { source ->
            SettingsRow(
                title = source.title.ifBlank { source.url },
                summary = source.url.drop(8).takeWhile { it != '/' && it != '?' && it != '#' },
                icon = SettingsIcon.SEARCH,
                onClick = {
                    keyboard?.hide()
                    pendingLink = source
                    previewRequested = false
                    confirmingLink = true
                    linkError = false
                },
            )
        }
        if (sourceLimit < sources.size) {
            ComposerAction(
                stringResource(Res.string.ai_more_sources),
                onClick = { sourceLimit += SourcePageSize },
                modifier = Modifier.fillMaxWidth(),
                primary = false,
            )
        }
        if (meme && (onChooseImage != null || onChooseGif != null)) {
            AppText(stringResource(Res.string.ai_meme_picker_note), style = RinloType.detail, color = LocalRinloColors.current.muted)
            if (onChooseImage != null) {
                SettingsRow(
                    title = stringResource(Res.string.ai_meme_choose_image),
                    leading = { ComposerToolIcon(ComposerSymbol.Photo) },
                    onClick = onChooseImage,
                )
            }
            if (onChooseGif != null) {
                SettingsRow(
                    title = stringResource(Res.string.ai_meme_choose_gif),
                    leading = { ComposerToolIcon(ComposerSymbol.Video) },
                    onClick = onChooseGif,
                )
            }
        }
    }
    if (linkError) {
        AppText(
            stringResource(Res.string.ai_link_error),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = LocalRinloColors.current.error,
        )
    }
    RinloDialog(
        show = confirmingLink && pendingLink != null,
        onDismiss = { confirmingLink = false },
        secure = true,
        scrollContent = true,
        title = stringResource(if (meme) Res.string.ai_meme_preview else Res.string.ai_open_source),
    ) {
        val source = pendingLink
        val canPreview = meme && loadMeme != null && source != null
        if (canPreview && previewRequested && confirmingLink) {
            key(result, source) {
                MemePreviewContent(
                    load = { requireNotNull(loadMeme)(result, requireNotNull(source)) },
                    onStaged = {
                        confirmingLink = false
                        onStaged()
                    },
                    onBack = { previewRequested = false },
                )
            }
        } else {
            AppText(
                stringResource(if (canPreview) Res.string.ai_meme_privacy else Res.string.ai_external_preview_note),
                style = RinloType.detail,
            )
            SelectionContainer { AppText(source?.url.orEmpty(), style = RinloType.detail) }
            if (canPreview) {
                RinloDialogAction(
                    stringResource(Res.string.ai_meme_load),
                    onClick = { previewRequested = true },
                    modifier = Modifier.fillMaxWidth(),
                    primary = true,
                )
            }
            RinloDialogAction(
                stringResource(Res.string.ai_open_source),
                onClick = {
                    confirmingLink = false
                    pendingLink?.url?.takeIf(::safeAiLink)?.let { uri ->
                        linkError = runCatching { links.openUri(uri) }.isFailure
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                primary = !canPreview,
            )
            RinloDialogAction(
                stringResource(Res.string.ai_insert_source),
                onClick = {
                    confirmingLink = false
                    pendingLink?.url?.takeIf(::safeAiLink)?.let(onInsertDraft)
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        RinloDialogAction(
            stringResource(Res.string.nickname_cancel),
            onClick = { confirmingLink = false },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun MemePreviewContent(load: suspend () -> AiMemePreview?, onStaged: () -> Unit, onBack: () -> Unit) {
    var preview by remember { mutableStateOf<AiMemePreview?>(null) }
    var loading by remember { mutableStateOf(true) }
    var staging by remember { mutableStateOf(false) }
    var stageFailed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        preview = load()
        loading = false
    }
    val ready = preview
    when {
        loading -> AppProgress(Modifier.fillMaxWidth())
        ready == null -> AppText(
            stringResource(Res.string.ai_meme_failed),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = LocalRinloColors.current.error,
        )
        else -> {
            ready.image(stringResource(Res.string.ai_meme_preview))
            AppText(ready.host, style = RinloType.detail, color = LocalRinloColors.current.muted)
            if (stageFailed) {
                AppText(
                    stringResource(Res.string.ai_meme_draft_failed),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = LocalRinloColors.current.error,
                )
            }
            RinloDialogAction(
                stringResource(Res.string.ai_meme_stage),
                onClick = { staging = true },
                primary = true,
                enabled = !staging,
                modifier = Modifier.fillMaxWidth(),
            )
            if (staging) LaunchedEffect(ready) {
                if (ready.stage()) onStaged() else {
                    stageFailed = true
                    staging = false
                }
            }
        }
    }
    RinloDialogAction(
        stringResource(Res.string.ai_meme_back),
        onClick = onBack,
        enabled = !staging,
        modifier = Modifier.fillMaxWidth(),
    )
}
