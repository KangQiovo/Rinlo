package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

internal fun AiProtocol.label() = when (this) {
    AiProtocol.OPENAI_CHAT -> Res.string.ai_protocol_chat
    AiProtocol.OPENAI_RESPONSES -> Res.string.ai_protocol_responses
    AiProtocol.ANTHROPIC -> Res.string.ai_protocol_anthropic
}

internal fun AiStrength.label() = when (this) {
    AiStrength.QUICK -> Res.string.ai_strength_quick
    AiStrength.BALANCED -> Res.string.ai_strength_balanced
    AiStrength.DEEP -> Res.string.ai_strength_deep
}

internal fun AiAssistMode.label() = when (this) {
    AiAssistMode.TEXT -> Res.string.ai_mode_text
    AiAssistMode.WEB -> Res.string.ai_mode_web
    AiAssistMode.MEME -> Res.string.ai_mode_meme
}

internal fun AiOperation.completedLabel() = when (this) {
    AiOperation.SAVE -> Res.string.ai_saved
    AiOperation.LIST_MODELS -> Res.string.ai_models_loaded
    AiOperation.TEST -> Res.string.ai_test_success
    AiOperation.USAGE, AiOperation.REFRESH -> Res.string.ai_usage_updated
}

@Composable
internal fun AiIssueText(issue: AiIssue) {
    AppText(
        stringResource(
            when (issue) {
                AiIssue.INVALID_CONFIGURATION -> Res.string.ai_invalid_configuration
                AiIssue.UNAUTHORIZED -> Res.string.ai_unauthorized
                AiIssue.UNAVAILABLE -> Res.string.ai_unavailable
                AiIssue.INCOMPATIBLE -> Res.string.ai_incompatible
                AiIssue.INVALID_PROMPT -> Res.string.ai_invalid_prompt
            },
        ),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = LocalRinloColors.current.error,
        style = RinloType.detail,
    )
}
