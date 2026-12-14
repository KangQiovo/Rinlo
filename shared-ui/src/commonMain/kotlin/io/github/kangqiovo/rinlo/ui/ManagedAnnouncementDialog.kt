package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.announcement_close
import io.github.kangqiovo.rinlo.ui.resources.announcement_close_after
import org.jetbrains.compose.resources.stringResource

// Incoming read-only prompts cover the editor. Release focus without touching its draft.
// Recheck when a pending IME animation completes, particularly on Android 13.
@Composable
internal fun DismissUnderlyingKeyboard() {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val open = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(open) {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
}

@Composable
fun ManagedAnnouncementDialog(announcement: ManagedAnnouncement, canClose: Boolean, onClose: () -> Unit) {
    DismissUnderlyingKeyboard()
    RinloDialog(
        show = true,
        placement = DialogPlacement.Center,
        title = announcement.title,
        onDismiss = { if (canClose) onClose() },
        scrollContent = true,
    ) {
        AnnouncementMarkdown(announcement.markdown)
        if (canClose) {
            RinloDialogAction(stringResource(Res.string.announcement_close), onClose, modifier = Modifier.fillMaxWidth())
        } else {
            announcement.closeAfter?.let { time ->
                AppText(stringResource(Res.string.announcement_close_after, formatTimeWithSeconds(time)),
                    style = RinloType.detail, color = LocalRinloColors.current.muted)
            }
        }
    }
}

@Composable
internal fun AnnouncementMarkdown(markdown: String) {
    val blocks = remember(markdown) { markdownPreview(markdown) }
    Column {
        for (block in blocks) {
            val type = when {
                block.heading -> RinloType.section
                block.code -> RinloType.detail.copy(fontFamily = FontFamily.Monospace)
                else -> RinloType.body
            }
            if (block.code) AppText(block.text, style = type)
            else AppText(remember(block.text) { renderInlineMarkdown(block.text) }, style = type)
        }
    }
}

internal val InlineMarkdown = Regex(
    "`([^`]+)`|\\*\\*([^*]+)\\*\\*|\\*([^*]+)\\*|(?<![\\p{L}\\p{N}_])_([^_]+)_(?![\\p{L}\\p{N}_])|~~([^~]+)~~",
)

internal fun inlineMarkdownStyle(component: Int): SpanStyle = when (component) {
    1 -> SpanStyle(fontFamily = FontFamily.Monospace)
    2 -> SpanStyle(fontWeight = FontWeight.Bold)
    5 -> SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough)
    else -> SpanStyle(fontStyle = FontStyle.Italic)
}

internal fun renderInlineMarkdown(text: String) = buildAnnotatedString {
    var from = 0
    for (match in InlineMarkdown.findAll(text)) {
        append(text.substring(from, match.range.first))
        val component = match.groupValues.indices.drop(1).first { match.groups[it] != null }
        withStyle(inlineMarkdownStyle(component)) { append(match.groupValues[component]) }
        from = match.range.last + 1
    }
    append(text.substring(from))
}
