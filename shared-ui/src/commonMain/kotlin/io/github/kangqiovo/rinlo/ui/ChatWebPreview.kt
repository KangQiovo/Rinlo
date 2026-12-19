package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.chatWebLinkRanges
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** Parsing is strictly local. The platform receives only the URL explicitly tapped. */
class ChatWebBrowser(
    val allowed: (String) -> Boolean,
    val openBanner: ((id: String, revision: Long, url: String) -> Unit)? = null,
    val open: (String) -> Unit,
)
val LocalChatWebBrowser = staticCompositionLocalOf<ChatWebBrowser?> { null }

@Composable
internal fun linkedChatText(
    text: String,
    query: String = "",
    onAccent: Boolean = false,
    linkEnd: Int = text.length,
): AnnotatedString {
    val highlighted = highlightedHistoryText(text, query, onAccent)
    val browser = LocalChatWebBrowser.current ?: return highlighted
    val accent = LocalRinloColors.current.primary
    val ranges = remember(text, browser, linkEnd) { chatWebLinkRanges(text.substring(0, linkEnd), browser.allowed) }
    if (ranges.isEmpty()) return highlighted
    return remember(highlighted, ranges, browser, accent, onAccent) {
        fun styles(color: Color) = TextLinkStyles(
            style = SpanStyle(color = color, textDecoration = TextDecoration.Underline),
            pressedStyle = SpanStyle(background = accent.copy(alpha = 0.18f)),
        )
        val inherited = styles(Color.Unspecified)
        val tinted = styles(accent)
        buildAnnotatedString {
            append(highlighted)
            for (range in ranges) {
                val preserveInk = onAccent || highlighted.spanStyles.any { it.start <= range.last && it.end > range.first }
                val destination = text.substring(range)
                val link = LinkAnnotation.Clickable("web-" + range.first, if (preserveInk) inherited else tinted) {
                    browser.open(destination)
                }
                addLink(link, range.first, range.last + 1)
            }
        }
    }
}

@Composable
fun ChatWebPreview(
    address: String,
    loading: Boolean,
    failed: Boolean,
    login: Boolean,
    upgraded: Boolean,
    diagnostic: Boolean,
    selectedAgent: BrowserAgent,
    customAgent: String,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onNavigate: (String) -> Boolean,
    onOpenExternal: () -> Boolean,
    onAgent: (BrowserAgent, String) -> Unit,
    compatibilityRendering: Boolean = false,
    onToggleRendering: (() -> Unit)? = null,
    content: @Composable (covered: Boolean) -> Unit,
) {
    val editable = diagnostic && !login
    val focus = LocalFocusManager.current
    // Keep drafts transient. A redirect must neither overwrite an edit nor save URLs into instance state.
    var draft by remember(editable) { mutableStateOf<String?>(null) }
    var editingAddress by remember { mutableStateOf(false) }
    var missingBrowser by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    fun submit() {
        focus.clearFocus()
        if (onNavigate(draft ?: address)) draft = null else invalid = true
    }
    WebPreviewFrame(
        loading = loading && !failed,
        onBack = onBack,
        onRefresh = { draft = null; onRefresh() },
        onChooseAgent = { choosing = true },
        onOpenExternal = { missingBrowser = !onOpenExternal() },
        compatibilityRendering = compatibilityRendering,
        onToggleRendering = onToggleRendering,
        onGo = if (editable && editingAddress) ::submit else null,
        addressBar = {
            if (editable) {
                DiagnosticAddressField(draft ?: address, { draft = it }, { editingAddress = it }, ::submit)
            } else {
                WebAddress(address, login, upgraded)
            }
        },
    ) { menuOpen ->
        // Never move the native view between branches during loading, redirects or error recovery.
        Box(Modifier.fillMaxSize().then(if (failed) Modifier.clearAndSetSemantics {} else Modifier)) {
            content(menuOpen || choosing || invalid || failed || missingBrowser)
        }
        if (failed) WebPreviewError(onRetry)
        if (missingBrowser) OperationIssueDialog(
            stringResource(Res.string.chat_web_missing_browser), onDismiss = { missingBrowser = false },
        )
        if (invalid) OperationIssueDialog(
            stringResource(Res.string.chat_web_invalid_address), onDismiss = { invalid = false },
        )
        WebAgentDialog(
            show = choosing, selected = selectedAgent, custom = customAgent,
            onDismiss = { choosing = false },
            onChoose = { agent, value ->
                draft = null
                choosing = false
                onAgent(agent, value)
            },
        )
    }
}

@Composable
private fun WebAddress(address: String, login: Boolean, upgraded: Boolean) {
    val colors = LocalRinloColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (login || upgraded) AppText(
            stringResource(if (login) Res.string.chat_web_sign_in else Res.string.chat_web_upgraded),
            style = RinloType.caption, color = colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        key(address) {
            val scroll = rememberScrollState()
            val pixelsPerSecond = with(LocalDensity.current) { 36.dp.toPx() }
            LaunchedEffect(scroll, login) {
                if (login) return@LaunchedEffect
                delay(1800)
                val end = scroll.maxValue
                if (scroll.value != 0 || scroll.isScrollInProgress || end <= 0 || end == Int.MAX_VALUE) return@LaunchedEffect
                // One slow pass. A touch drag interrupts animateScrollTo and takes over for the rest of this URL.
                val duration = (end / pixelsPerSecond * 1000).toInt().coerceAtLeast(300)
                scroll.animateScrollTo(end, tween(duration, easing = LinearEasing))
                delay(1600)
                if (scroll.value == end && !scroll.isScrollInProgress) scroll.animateScrollTo(0)
            }
            AppText(
                address, Modifier.horizontalScroll(scroll),
                style = RinloType.detail.copy(textDirection = TextDirection.Ltr), color = colors.content, maxLines = 1,
            )
        }
    }
}

@Composable
private fun WebPreviewError(onRetry: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(LocalRinloColors.current.background)
            .pointerInput(Unit) {
                // A tap on the error surface must not reach a link underneath.
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AppText(stringResource(Res.string.chat_web_failed), style = RinloType.detail.copy(textAlign = TextAlign.Center))
            RinloDialogAction(stringResource(Res.string.host_retry), onRetry, primary = true, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal expect fun DiagnosticAddressField(
    value: String, onChange: (String) -> Unit, onEditing: (Boolean) -> Unit, onGo: () -> Unit,
)

@Composable
internal expect fun WebPreviewFrame(
    loading: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onChooseAgent: () -> Unit,
    onOpenExternal: () -> Unit,
    compatibilityRendering: Boolean,
    onToggleRendering: (() -> Unit)?,
    onGo: (() -> Unit)?,
    addressBar: @Composable () -> Unit,
    content: @Composable (menuOpen: Boolean) -> Unit,
)
