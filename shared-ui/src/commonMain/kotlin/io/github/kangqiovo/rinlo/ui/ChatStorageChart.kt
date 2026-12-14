package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import io.github.kangqiovo.rinlo.chat.ChatStoragePreview
import io.github.kangqiovo.rinlo.chat.CloudStorageUsage
import io.github.kangqiovo.rinlo.chat.LocalStorageUsage
import io.github.kangqiovo.rinlo.chat.RinloDownloadUsage
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

private class StorageSegment(val label: String, val bytes: Long?, val color: Color)

private fun usageShare(rinlo: Long, total: Long): String {
    val tenths = (rinlo.toDouble() / total * 1000).roundToInt()
    return when {
        rinlo > 0 && tenths == 0 -> "<0.1%"
        rinlo < total && tenths == 1000 -> ">99.9%"
        tenths % 10 == 0 -> "${tenths / 10}%"
        else -> "${tenths / 10}.${tenths % 10}%"
    }
}

@Composable
internal fun ChatStorageChart(
    usage: LocalStorageUsage?,
    scanning: Boolean,
    preview: ChatStoragePreview?,
    focused: Boolean,
    readDownloads: suspend () -> RinloDownloadUsage?,
) {
    var details by remember { mutableStateOf(false) }
    var downloads by remember { mutableStateOf<RinloDownloadUsage?>(null) }
    // Sample the download directories only on demand, then follow the existing volume clock.
    // Reuse the account preview: a chart switch must never replace a pending cleanup ticket.
    LaunchedEffect(details, focused, usage) {
        if (!details || !focused || usage == null) return@LaunchedEffect
        downloads = try {
            withTimeoutOrNull(5_000L) { readDownloads() }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }
    val colors = LocalRinloColors.current
    val dark = colors.background.luminance() < 0.4f
    val toggleLabel = stringResource(if (details) Res.string.chat_storage_show_device else Res.string.chat_storage_show_app)
    val toggle: () -> Unit = { if (usage != null && focused) details = !details }
    val device = listOf(
        StorageSegment("Rinlo", usage?.rinlo, Color(0xFF3787FF)),
        StorageSegment(stringResource(Res.string.chat_storage_apps), usage?.otherApps, Color(0xFF9964F6)),
        StorageSegment(stringResource(Res.string.chat_storage_remaining), usage?.systemAndFiles,
            if (dark) Color(0xFFA7BAD5) else Color(0xFFBDCAE0)),
        StorageSegment(stringResource(Res.string.chat_storage_free), usage?.available,
            if (dark) Color(0xFF434653) else Color.White),
    )
    val sizes = usage?.rinloUsage(preview, downloads)
    val app = listOf(
        StorageSegment("Rinlo", sizes?.installation, Color(0xFF3787FF)),
        StorageSegment(stringResource(Res.string.chat_storage_agent), sizes?.agent, Color(0xFF9964F6)),
        StorageSegment(stringResource(Res.string.chat_storage_chats), sizes?.chats, Color(0xFF18B6AE)),
        StorageSegment(stringResource(Res.string.chat_storage_received), sizes?.attachments, Color(0xFFFFAB40)),
        StorageSegment(stringResource(Res.string.chat_storage_updates), sizes?.updates, Color(0xFFEB6A9F)),
        StorageSegment(stringResource(Res.string.chat_storage_temporary), sizes?.temporary, Color(0xFF70C24A)),
        StorageSegment(stringResource(Res.string.chat_storage_other), sizes?.other, Color(0xFF8799B8)),
    )
    // Retain an angle per color through mode changes, even on rapid taps during the transition.
    val arcs = device + app
    val total = if (details) usage?.rinlo else usage?.total
    val fontScale = LocalDensity.current.fontScale
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        StorageRing(arcs, total, selected = { (it >= device.size) == details }) {
            if (usage == null) {
                if (scanning) AppProgress() else AppText("—", style = RinloType.title)
                return@StorageRing
            }
            // Keep the amount and caption within the cutout even at large accessibility scales.
            val scale = (maxWidth.value / 268f) / fontScale.coerceAtLeast(1f)
            val amount = formatAdminBytes(usage.rinlo)
            val amountSize = minOf(30f, 268f / amount.length) * scale
            Column(Modifier.fillMaxWidth(.74f), horizontalAlignment = Alignment.CenterHorizontally) {
                AppText(amount, style = RinloType.display.copy(fontSize = amountSize.sp,
                    lineHeight = (amountSize * 1.25f).sp), maxLines = 1)
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(enabled = focused, role = Role.Button, onClickLabel = toggleLabel, onClick = toggle),
                    contentAlignment = Alignment.Center) {
                    AppText(if (details) stringResource(Res.string.chat_storage_app_total)
                        else stringResource(Res.string.chat_storage_share, usageShare(usage.rinlo, usage.total)),
                        style = RinloType.detail.copy(fontSize = (14f * scale).sp, lineHeight = (18f * scale).sp,
                            textAlign = TextAlign.Center), color = colors.muted)
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 6.dp).animateContentSize(tween(250))) {
            val columns = if (maxWidth.value < 270f * fontScale) 1 else 2
            val segments = if (details) app else device
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                segments.chunked(columns).forEach { line ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        line.forEach { segment ->
                            val first = segment === segments.first()
                            val size = segment.bytes?.let(::formatAdminBytes) ?: "—"
                            val summary = if (first && details) stringResource(Res.string.chat_storage_install, size) else size
                            val action = if (first) Modifier
                                .clickable(enabled = usage != null && focused, role = Role.Button,
                                    onClickLabel = toggleLabel, onClick = toggle)
                                .semantics {
                                    contentDescription = segment.label
                                    stateDescription = summary
                                } else Modifier.semantics(mergeDescendants = true) {}
                            Row(Modifier.weight(1f).heightIn(min = 48.dp).then(action),
                                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(10.dp).background(segment.color, CircleShape)
                                    .border(.5.dp, colors.divider, CircleShape))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        AppText(segment.label, style = RinloType.detail)
                                        if (first) PresenceChevron(details)
                                    }
                                    AppText(summary, style = RinloType.caption, color = colors.muted)
                                }
                            }
                        }
                    }
                }
                if (details) AppText(stringResource(Res.string.chat_storage_app_scope),
                    style = RinloType.caption, color = colors.muted)
            }
        }
    }
}

@Composable
private fun StorageRing(
    arcs: List<StorageSegment>, total: Long?, selected: (Int) -> Boolean,
    content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    val colors = LocalRinloColors.current
    val sweeps = remember(arcs.size) { List(arcs.size) { Animatable(0f) } }
    val target = arcs.mapIndexed { index, segment ->
        if (total == null || total == 0L || segment.bytes == null || !selected(index)) 0f
        else 360f * (segment.bytes.toDouble() / total).toFloat()
    }
    LaunchedEffect(target) {
        sweeps.forEachIndexed { index, angle ->
            if (angle.value != target[index]) launch { angle.animateTo(target[index], tween(540)) }
        }
    }
    BoxWithConstraints(Modifier.widthIn(max = 268.dp).fillMaxWidth().aspectRatio(1f),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = size.minDimension * .087f
            val offset = Offset(stroke / 2, stroke / 2)
            val bounds = Size(size.width - stroke, size.height - stroke)
            val style = Stroke(stroke)
            drawArc(colors.divider, -90f, 360f, false, offset, bounds, style = style)
            var start = -90f
            for ((index, segment) in arcs.withIndex()) {
                val sweep = sweeps[index].value
                if (sweep > 0f) drawArc(segment.color, start, sweep, false, offset, bounds, style = style)
                start += sweep
            }
            drawCircle(colors.divider, size.minDimension / 2 - 0.5f, style = Stroke(1f))
            drawCircle(colors.divider, size.minDimension / 2 - stroke, style = Stroke(1f))
        }
        content()
    }
}

@Composable
internal fun CloudUsageChart(usage: CloudStorageUsage?, scanning: Boolean) {
    val entries = listOf(
        StorageSegment(stringResource(Res.string.cs_media), usage?.momentsBytes, Color(0xFF3787FF)),
        StorageSegment(stringResource(Res.string.cs_auto_size), usage?.automaticBytes, Color(0xFF9964F6)),
        StorageSegment(stringResource(Res.string.cs_manual_size), usage?.manualBytes, Color(0xFF18B6AE)),
    )
    val muted = LocalRinloColors.current.muted
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StorageRing(entries, usage?.totalBytes, selected = { true }) {
            val ringWidth = maxWidth.value
            if (usage == null && scanning) AppProgress()
            else Column(Modifier.fillMaxWidth(.72f), horizontalAlignment = Alignment.CenterHorizontally) {
                val amount = usage?.totalBytes?.let(::formatAdminBytes) ?: "—"
                val scale = (ringWidth / 268f) / LocalDensity.current.fontScale.coerceAtLeast(1f)
                val size = minOf(30f, 268f / amount.length) * scale
                AppText(amount, style = RinloType.display.copy(fontSize = size.sp, lineHeight = (size * 1.25f).sp), maxLines = 1)
                AppText(stringResource(Res.string.cs_usage), color = muted, style = RinloType.detail.copy(
                    fontSize = (14f * scale).sp, lineHeight = (18f * scale).sp, textAlign = TextAlign.Center))
            }
        }
        entries.forEach { segment ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).background(segment.color, CircleShape))
                AppText(segment.label, Modifier.weight(1f), style = RinloType.detail)
                AppText(segment.bytes?.let(::formatAdminBytes)
                    ?: if (scanning) "—" else stringResource(Res.string.cs_unknown),
                    style = RinloType.detail, color = muted)
            }
        }
        AppText(stringResource(Res.string.cs_usage_scope), Modifier.padding(horizontal = 6.dp),
            style = RinloType.caption, color = muted)
    }
}
