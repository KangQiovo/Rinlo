package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.AdminOverview
import io.github.kangqiovo.rinlo.admin.AdminStorageSample
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import io.github.kangqiovo.rinlo.admin.storageShare
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

internal val AdminOverview.validInventoryStamp: Long?
    get() = matrixMediaSampledAt?.takeIf { it in 1L..8_640_000_000_000_000L &&
        (matrixMediaBytes != null || matrixDatabaseBytes != null) }

/** Capacity and file samples have different clocks and units of accounting. Never add them together. */
@Composable
internal fun AdminStorageChart(overview: AdminOverview?, liveStorage: AdminStorageSample?) {
    val colors = LocalRinloColors.current
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (liveStorage != null) {
            DiskGauge(liveStorage.total, liveStorage.free, liveStorage.used)
            AppText(stringResource(Res.string.storage_live_update, formatAdminTime(liveStorage.sampledAt)),
                style = RinloType.caption, color = colors.muted)
        } else {
            AppText(stringResource(Res.string.admin_storage), style = RinloType.section)
            AppText(stringResource(Res.string.storage_live_unavailable), style = RinloType.detail, color = colors.muted)
        }
        if (overview == null) return@Column
        val sampledAt = overview.validInventoryStamp
        AppText(stringResource(Res.string.storage_chart_compare), style = RinloType.section)
        if (sampledAt != null) {
            val media = overview.matrixMediaBytes?.takeIf { it >= 0 }
            val database = overview.matrixDatabaseBytes?.takeIf { it >= 0 }
            val maxBytes = maxOf(media ?: 0L, database ?: 0L)
            StorageBar(stringResource(Res.string.admin_matrix_media), media, maxBytes, colors.primary)
            StorageBar(stringResource(Res.string.storage_admin_database), database, maxBytes, colors.content)
            AppText(stringResource(Res.string.admin_sampled, formatAdminTime(sampledAt)),
                style = RinloType.caption, color = colors.muted)
        } else {
            AppText(stringResource(Res.string.admin_no_sample), style = RinloType.detail, color = colors.muted)
        }
    }
}

@Composable
private fun DiskGauge(total: Long, free: Long, used: Long) {
    val colors = LocalRinloColors.current
    val scale = LocalDensity.current.fontScale
    val diameter = 92.dp * scale.coerceIn(1f, 1.65f)
    val label = checkNotNull(storageShare(used, total))
    val gauge: @Composable () -> Unit = {
        Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 9.dp.toPx()
                val topLeft = Offset(stroke / 2, stroke / 2)
                val bounds = Size(size.width - stroke, size.height - stroke)
                drawArc(colors.primary.copy(alpha = 0.13f), -90f, 360f, false, topLeft, bounds, style = Stroke(stroke))
                if (used > 0) drawArc(colors.primary, -90f, 360f * (used.toDouble() / total).toFloat(),
                    false, topLeft, bounds, style = Stroke(stroke))
            }
            AppText(label, style = if (scale > 1.4f) RinloType.section else RinloType.title)
        }
    }
    val caption: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AppText(stringResource(Res.string.admin_storage), style = RinloType.section)
            AppText(stringResource(Res.string.storage_admin_used, formatAdminBytes(used)),
                style = RinloType.body, color = colors.primary)
            AppText(stringResource(Res.string.admin_free_bytes, formatAdminBytes(free), formatAdminBytes(total)),
                style = RinloType.detail, color = colors.muted)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        if (maxWidth < diameter + 180.dp * scale) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { gauge(); caption() }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                gauge()
                caption()
            }
        }
    }
}

@Composable
internal fun AdminMediaAgeChart(overview: AdminOverview) {
    val media = overview.matrixMediaBytes?.takeIf { overview.validInventoryStamp != null && it >= 0 }
    val older = overview.matrixMediaOlderThan30DaysBytes?.takeIf { media != null && it in 0L..media }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        StorageBar(stringResource(Res.string.storage_admin_older), older, media ?: 0,
            LocalRinloColors.current.primary, storageShare(older, media))
    }
}

@Composable
private fun StorageBar(label: String, bytes: Long?, maximum: Long, color: Color, share: String? = null) {
    val track = LocalRinloColors.current.content.copy(alpha = 0.08f)
    val value = bytes?.let(::formatAdminBytes) ?: stringResource(Res.string.admin_unknown)
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            AppText(label, modifier = Modifier.widthIn(min = 104.dp).weight(1f, fill = true), style = RinloType.detail)
            AppText(if (share == null) value else "$value  |  $share", style = RinloType.detail)
        }
        if (bytes != null && maximum > 0L) {
            Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                val radius = CornerRadius(size.height / 2)
                drawRoundRect(track, cornerRadius = radius)
                if (bytes > 0L) drawRoundRect(color,
                    size = Size(size.width * (bytes.toDouble() / maximum).toFloat(), size.height), cornerRadius = radius)
            }
        }
    }
}
