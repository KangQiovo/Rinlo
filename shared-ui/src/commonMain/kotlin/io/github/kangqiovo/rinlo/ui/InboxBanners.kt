package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.session.ManagedAnnouncement
import io.github.kangqiovo.rinlo.session.validBannerUrl
import kotlinx.coroutines.delay

@Composable
internal fun InboxBannerCard(
    title: String, subtitle: String, action: String, modifier: Modifier = Modifier, onClick: () -> Unit = {},
) {
    val colors = LocalRinloColors.current
    val shape = RoundedCornerShape(20.dp)
    val tint = colors.primary
    val gradient = Brush.horizontalGradient(listOf(tint.copy(alpha = .14f), tint.copy(alpha = .03f)))
    AppCard(modifier.fillMaxWidth().border(1.dp, tint.copy(alpha = .14f), shape)) {
        SettingsRow(
            title = title,
            summary = subtitle,
            modifier = Modifier.background(gradient, shape),
            icon = if (action == "url") SettingsIcon.EXTERNAL_BROWSER else SettingsIcon.ANNOUNCEMENTS,
            onClick = onClick.takeIf { action == "activity" || action == "url" },
        )
    }
}

@Composable
internal fun InboxBannerStrip(items: List<ManagedAnnouncement>, modifier: Modifier = Modifier) {
    val activity = rememberInboxActivity(items)
    InboxBannerStrip(items, activity, modifier)
}

internal class InboxActivity(val visible: Boolean, val show: (String) -> Unit)

// Keep the reader outside the lazy item. Loading the first conversation can replace the entire list.
@Composable
internal fun rememberInboxActivity(items: List<ManagedAnnouncement>): InboxActivity {
    var opened by remember { mutableStateOf<String?>(null) }
    val article = items.firstOrNull { it.id == opened && it.bannerAction == "activity" }
    LaunchedEffect(article) { if (article == null) opened = null }
    if (article != null) key(article.id, article.revision) {
        RinloPageDialog(onDismissRequest = { opened = null }) { close ->
            AppScaffold(topBar = { AppTopBar(article.title, onBack = close) }) { insets ->
                AnnouncementContent(article.markdown, article.html,
                    modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 18.dp, vertical = 10.dp))
            }
        }
    }
    return remember(article != null) { InboxActivity(article != null) { opened = it } }
}

@Composable
internal fun InboxBannerStrip(items: List<ManagedAnnouncement>, activity: InboxActivity, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    val browser = LocalChatWebBrowser.current
    val pager = rememberPagerState(pageCount = { items.size })
    val motion = pageMotionAllowed()
    val dragging by pager.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(items.size, pager.settledPage, activity.visible, motion, dragging) {
        if (motion && !dragging && items.size > 1 && !activity.visible) {
            delay(8_000L)
            if (pager.isScrollInProgress) return@LaunchedEffect
            val next = pager.settledPage + 1
            if (next < items.size) pager.animateScrollToPage(next) else pager.scrollToPage(0)
        }
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(state = pager, key = { items[it].id }, pageSpacing = 10.dp) { index ->
            val row = items[index]
            val canBrowse = remember(row.bannerUrl, browser) {
                validBannerUrl(row.bannerUrl) && browser?.allowed?.invoke(row.bannerUrl) == true
            }
            val action = if (row.bannerAction == "url" && !canBrowse) "none" else row.bannerAction
            InboxBannerCard(row.title, row.bannerSubtitle, action) {
                when (action) {
                    "activity" -> activity.show(row.id)
                    "url" -> browser?.let {
                        it.openBanner?.invoke(row.id, row.revision, row.bannerUrl) ?: it.open(row.bannerUrl)
                    }
                }
            }
        }
        if (items.size > 1) {
            val visible = pager.currentPage.coerceAtMost(items.lastIndex)
            val start = (visible - 2).coerceIn(0, (items.size - 5).coerceAtLeast(0))
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val colors = LocalRinloColors.current
                for (i in start until minOf(items.size, start + 5)) {
                    Box(Modifier.width(if (i == visible) 14.dp else 5.dp).height(5.dp)
                        .background(if (i == visible) colors.primary else colors.muted.copy(alpha = .32f), CircleShape))
                }
            }
        }
    }
}
