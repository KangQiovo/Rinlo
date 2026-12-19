package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.announcement_close
import io.github.kangqiovo.rinlo.ui.resources.announcement_close_after
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    if (announcement.newYear2027 && pageMotionAllowed()) key(announcement.id, announcement.revision) {
        NewYearFireworks(announcement.newYearSeconds)
    }
    RinloDialog(
        show = true,
        placement = DialogPlacement.Center,
        title = announcement.title,
        onDismiss = { if (canClose) onClose() },
        scrollContent = true,
        // The announcement can live in its own Android window. Keep the overlay in that window.
        renderInRootScaffold = false,
    ) {
        key(announcement.id, announcement.revision) {
            if (announcement.newYear2027) AppText(announcement.newYearText, style = RinloType.title, color = LocalRinloColors.current.primary)
            AnnouncementContent(announcement.markdown, announcement.html)
        }
        AnnouncementFooter(announcement, canClose, onClose)
    }
}

internal class DocumentJump(val up: Boolean, val jump: () -> Unit)

@Composable
internal expect fun RichAnnouncementDocument(
    source: String, modifier: Modifier, onJump: (DocumentJump?) -> Unit, onFailed: () -> Unit,
)

private class Article(val parts: List<AnnouncementPart>, val document: String? = null)

@Composable
internal fun AnnouncementContent(
    markdown: String,
    html: String?,
    modifier: Modifier? = null,
    listState: LazyListState? = null,
    onJump: (DocumentJump?) -> Unit = {},
    header: (@Composable () -> Unit)? = null,
) = key(markdown, html) {
    // Dialogs (including the editor preview) have a scrolling parent. The reader
    // needs its own finite viewport, with an optional title that scrolls away.
    val viewport = modifier ?: run {
        val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        Modifier.fillMaxWidth().heightIn(max = height * 0.46f)
    }
    var failed by remember { mutableStateOf(false) }
    val article by produceState<Article?>(null, failed) {
        value = withContext(Dispatchers.Default) {
            if (html != null && requiresRichAnnouncementHtml(html)) {
                when {
                    !failed && validAnnouncementHtml(html) -> Article(emptyList(), html)
                    markdown == html -> Article(richAnnouncementFallback(html).map { AnnouncementPart.Native(it) })
                    else -> Article(announcementMarkdownParts(markdown, coroutineContext))
                }
            } else {
                Article(html?.let { announcementHtmlParts(it, coroutineContext) }?.map { AnnouncementPart.Native(it) }
                    ?: announcementMarkdownParts(markdown, coroutineContext))
            }
        }
    }
    val scroll = listState ?: rememberLazyListState()
    val motion = pageMotionAllowed()
    val enter = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) {
        if (motion) enter.animateTo(1f, tween(240)) else enter.snapTo(1f)
    }
    val document = article?.document
    if (document != null && !failed) {
        BoxWithConstraints(viewport.graphicsLayer { alpha = enter.value }) {
            val maxHeader = maxHeight * .36f
            Column(Modifier.fillMaxWidth()) {
                if (header != null) Column(Modifier.heightIn(max = maxHeader).verticalScroll(rememberScrollState())) {
                    header()
                }
                RichAnnouncementDocument(document, Modifier.fillMaxWidth().weight(1f), onJump) { failed = true }
            }
        }
    } else LazyColumn(viewport
        .graphicsLayer {
            alpha = enter.value
            translationY = 6.dp.toPx() * (1f - alpha)
            compositingStrategy = CompositingStrategy.Offscreen
        }.drawWithContent {
            drawContent()
            // Only fade text that continues past the viewport. Never obscure the close action.
            val edge = minOf(16.dp.toPx(), size.height / 4f)
            if (edge > 0 && scroll.canScrollBackward) {
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), 0f, edge),
                    blendMode = BlendMode.DstIn)
            }
            if (edge > 0 && scroll.canScrollForward) {
                drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), size.height - edge, size.height),
                    blendMode = BlendMode.DstIn)
            }
        }, state = scroll, contentPadding = PaddingValues(vertical = 6.dp, horizontal = 2.dp)) {
        if (header != null) item { header() }
        val body = article?.parts
        if (body == null) {
            item { AppProgress(Modifier.fillMaxWidth()) }
        } else {
            items(body) { part ->
                when (part) {
                    is AnnouncementPart.Native -> AppText(part.text)
                    is AnnouncementPart.Markdown -> MarkdownDocument(part.source, Modifier.heightIn(min = 32.dp))
                }
            }
        }
    }
}

@Composable
internal fun AnnouncementFooter(announcement: ManagedAnnouncement?, canClose: Boolean, onClose: () -> Unit) {
    if (announcement == null || canClose) {
        RinloDialogAction(stringResource(Res.string.announcement_close), onClose, modifier = Modifier.fillMaxWidth())
    } else {
        announcement.closeAfter?.let { time ->
            AppText(stringResource(Res.string.announcement_close_after, formatTimeWithSeconds(time)),
                style = RinloType.detail, color = LocalRinloColors.current.muted)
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
