package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.announcement_go_to_end
import io.github.kangqiovo.rinlo.ui.resources.announcement_page_remaining
import io.github.kangqiovo.rinlo.ui.resources.chat_return_to_top
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

/** The host owns the timer. Updating it must never restart the body, scroll position or fireworks. */
@Composable
fun AnnouncementDisplayPage(
    announcement: ManagedAnnouncement,
    canClose: Boolean,
    pageRemainingSeconds: Int,
    onClose: () -> Unit,
) = key(announcement.id, announcement.revision) {
    val colors = LocalRinloColors.current
    val opacity = announcement.pageOpacity.coerceIn(10, 100) / 100f
    val duration = announcement.pageSeconds.coerceIn(1, 300)
    val remaining = pageRemainingSeconds.coerceIn(0, duration)
    val motion = pageMotionAllowed()
    val reader = rememberLazyListState()
    val documentJump = remember { mutableStateOf<DocumentJump?>(null) }
    AnnouncementPageLayer(translucent = opacity < 1f, background = {
        // A hit target behind the reader covers every empty part of the window.
        // Keeping it out of the reader's parent chain leaves scroll and links alone.
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
            lerp(colors.background, colors.primary, .12f).copy(alpha = opacity),
            colors.background.copy(alpha = opacity),
            lerp(colors.background, colors.panel, .6f).copy(alpha = opacity),
        ))).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
        })
        if (announcement.newYear2027 && motion) NewYearFireworks(minOf(announcement.newYearSeconds, duration))
    }) {
        Column(
            Modifier.safeDrawingPadding().widthIn(max = 720.dp).fillMaxSize()
                .padding(horizontal = 22.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Canvas(Modifier.size(20.dp)) {
                    val stroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(colors.content.copy(alpha = .14f), style = stroke)
                    if (remaining > 0) drawArc(colors.primary, -90f, 360f * remaining / duration,
                        useCenter = false, style = stroke)
                }
                AppText(
                    stringResource(Res.string.announcement_page_remaining, remaining),
                    Modifier.weight(1f), style = RinloType.detail, color = colors.content,
                )
                ArticleNavigation(reader, documentJump.value)
                if (canClose) AnnouncementPageClose(onClose)
            }
            AnnouncementContent(announcement.markdown, announcement.html, Modifier.weight(1f).fillMaxWidth(),
                reader, onJump = { documentJump.value = it }) {
                Column(Modifier.fillMaxWidth().padding(bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    if (announcement.newYear2027) AppText(announcement.newYearText, style = RinloType.title, color = colors.primary)
                    AppText(announcement.title, Modifier.semantics { heading() }, style = RinloType.display,
                        color = colors.content)
                    Spacer(Modifier.size(38.dp, 4.dp).background(colors.primary, CircleShape))
                }
            }
        }
    }
}

@Composable
private fun ArticleNavigation(reader: LazyListState, document: DocumentJump?) {
    // Skip the title and short announcements. Keep both controls outside the text viewport.
    val show by remember(reader) {
        derivedStateOf {
            reader.layoutInfo.totalItemsCount >= 4 && (reader.canScrollForward || reader.canScrollBackward)
        }
    }
    if (!show && document == null) return
    val scope = rememberCoroutineScope()
    val up = document?.up ?: !reader.canScrollForward
    val label = stringResource(if (up) Res.string.chat_return_to_top else Res.string.announcement_go_to_end)
    ChatHistoryArrow(up, label) {
        if (document != null) document.jump() else scope.launch {
            if (up) reader.scrollToItem(0) else reader.jumpToArticleEnd()
        }
    }
}

private suspend fun LazyListState.jumpToArticleEnd() {
    val last = layoutInfo.totalItemsCount - 1
    if (last < 0) return
    scrollToItem(last)
    // A single text block can be taller than the viewport. The last Markdown
    // blocks may also finish parsing after the first layout. A drag or another
    // jump cancels this default-priority scroll immediately.
    scroll {
        withTimeoutOrNull(1_200L) {
            snapshotFlow {
                val info = layoutInfo
                val tail = info.visibleItemsInfo.lastOrNull()
                if (tail?.index == last) tail.offset + tail.size + info.afterContentPadding - info.viewportEndOffset
                else 0
            }.collect { overflow -> if (overflow > 0) scrollBy(overflow.toFloat()) }
        }
    }
}

@Composable
internal expect fun AnnouncementPageLayer(
    translucent: Boolean,
    background: @Composable () -> Unit,
    content: @Composable () -> Unit,
)

@Composable
internal expect fun AnnouncementPageClose(onClose: () -> Unit)
