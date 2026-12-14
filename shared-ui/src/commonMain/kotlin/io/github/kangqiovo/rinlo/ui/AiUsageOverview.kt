package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.math.ceil
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AiUsageOverview(usage: AiUsage, balance: AiBalance) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    SettingsGroup(stringResource(Res.string.ai_usage)) {
        val hasRequests = usage.totals.requests > 0L
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val balanceText = when (balance) {
                AiBalance.NotConfigured -> stringResource(Res.string.ai_balance_not_configured)
                AiBalance.Disabled -> stringResource(Res.string.ai_balance_disabled)
                AiBalance.Unsaved -> stringResource(Res.string.ai_balance_unsaved)
                AiBalance.NotQueried -> stringResource(Res.string.ai_balance_pull)
                AiBalance.Loading -> stringResource(Res.string.ai_balance_loading)
                AiBalance.Unavailable -> stringResource(Res.string.ai_balance_unavailable)
                is AiBalance.Amount -> listOf(balance.amount, balance.currency).filter(String::isNotBlank).joinToString(" ")
            }
            if (hasRequests) {
                AiSummary(usage.totals, balanceText, balance is AiBalance.Amount)
                AppText(stringResource(Res.string.ai_usage_scope),
                    style = RinloType.caption, color = LocalRinloColors.current.muted)
            } else {
                AiFigure(stringResource(Res.string.ai_balance), balanceText, balance is AiBalance.Amount)
                AppText(stringResource(Res.string.ai_usage_no_data), color = LocalRinloColors.current.muted)
            }
        }
        if (hasRequests) {
            val days = usage.lastSevenDays.takeLast(7)
            if (days.any { it.totals.requests > 0 }) AiUsageChart(days)
            else AppText(stringResource(Res.string.ai_week_empty), Modifier.padding(horizontal = 16.dp),
                style = RinloType.detail, color = LocalRinloColors.current.muted)
            SettingsRow(stringResource(Res.string.ai_usage_detail), onClick = { showDetails = true })
        }
    }
    RinloDialog(
        placement = DialogPlacement.Bottom,
        show = showDetails,
        onDismiss = { showDetails = false },
        title = stringResource(Res.string.ai_usage_detail),
    ) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item("all") { AiUsageDetailsRow(stringResource(Res.string.ai_usage_lifetime), usage.totals) }
            if (usage.lastSevenDays.isNotEmpty()) item("days") {
                AppSectionTitle(stringResource(Res.string.ai_usage_by_day))
            }
            items(usage.lastSevenDays) { day -> AiUsageDetailsRow(day.label, day.totals) }
            if (usage.byModel.isNotEmpty()) item("models") {
                AppSectionTitle(stringResource(Res.string.ai_usage_by_model))
            }
            items(usage.byModel, key = { "model:${it.modelId}" }) { model ->
                AiUsageDetailsRow(model.modelId, model.totals)
            }
        }
        RinloDialogAction(
            stringResource(Res.string.ai_done),
            onClick = { showDetails = false },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AiUsageDetailsRow(label: String, totals: AiUsageTotals) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        AppText(label, style = RinloType.section)
        AiTotals(totals)
    }
}

@Composable
private fun AiTotals(totals: AiUsageTotals) {
    AiMetricRow(stringResource(Res.string.ai_usage_requests), totals.requests.toString())
    if (totals.requests == 0L) return
    val missing = stringResource(Res.string.ai_usage_not_reported)
    AiMetricRow(stringResource(Res.string.ai_usage_input), totals.reportedInput?.toString() ?: missing)
    AiMetricRow(stringResource(Res.string.ai_usage_output), totals.reportedOutput?.toString() ?: missing)
    if (totals.missingTokens) {
        AppText(stringResource(Res.string.ai_usage_token_coverage, totals.tokenReportedRequests, totals.requests),
            style = RinloType.caption, color = LocalRinloColors.current.muted)
    }
    AiMetricRow(stringResource(Res.string.ai_usage_web), totals.webSearches.toString())
    AiMetricRow(stringResource(Res.string.ai_usage_cost), totals.estimatedUsd ?: stringResource(Res.string.ai_usage_unpriced))
    if (totals.partialEstimate) {
        AppText(stringResource(Res.string.ai_usage_price_coverage, totals.pricedRequests, totals.requests),
            style = RinloType.caption, color = LocalRinloColors.current.muted)
    }
}

@Composable
internal fun AiMetricRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AppText(label, Modifier.weight(1f), style = RinloType.detail, color = LocalRinloColors.current.muted)
        AppText(value, Modifier.weight(1f), style = RinloType.detail.copy(textAlign = TextAlign.End))
    }
}

@Composable
private fun AiSummary(totals: AiUsageTotals, balance: String, hasBalance: Boolean) {
    val estimated = totals.estimatedUsd
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val measurer = rememberTextMeasurer()
        val cost = estimated ?: stringResource(Res.string.ai_usage_unpriced)
        val costLabel = stringResource(Res.string.ai_lifetime_cost)
        val balanceLabel = stringResource(Res.string.ai_balance)
        val slot = (constraints.maxWidth - with(LocalDensity.current) { 12.dp.roundToPx() }) / 2
        fun fits(value: String, number: Boolean) =
            measurer.measure(value, style = if (number) RinloType.title else RinloType.detail, softWrap = false).size.width <= slot
        val sideBySide = maxWidth >= 252.dp * LocalDensity.current.fontScale &&
            fits(cost, estimated != null) && fits(balance, hasBalance)
        if (sideBySide) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AiFigure(balanceLabel, balance, hasBalance, Modifier.weight(1f))
                AiFigure(costLabel, cost, estimated != null, Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AiFigure(balanceLabel, balance, hasBalance)
                AiFigure(costLabel, cost, estimated != null)
            }
        }
    }
    AppText(stringResource(Res.string.ai_lifetime_activity, totals.requests, totals.webSearches),
        style = RinloType.detail)
    if (totals.partialEstimate) {
        AppText(stringResource(Res.string.ai_usage_price_coverage, totals.pricedRequests, totals.requests),
            style = RinloType.caption, color = LocalRinloColors.current.muted)
    }
}

@Composable
private fun AiFigure(label: String, value: String, numeric: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        AppText(label, style = RinloType.caption, color = LocalRinloColors.current.muted)
        AppText(value, style = if (numeric) RinloType.title else RinloType.detail)
    }
}

@Composable
private fun AiUsageChart(days: List<AiUsageDay>) {
    val colors = LocalRinloColors.current
    val hasTokens = days.any { it.totals.hasInput || it.totals.hasOutput }
    var requests by rememberSaveable(hasTokens) { mutableStateOf(!hasTokens) }
    var date by rememberSaveable(days.last().label) {
        mutableStateOf(days.last { it.totals.requests > 0 }.label)
    }
    val selected = days.firstOrNull { it.label == date } ?: days.last()
    val output = lerp(colors.primary, colors.panel, 0.53f)
    val tabs = listOf(stringResource(Res.string.ai_chart_tokens), stringResource(Res.string.ai_usage_requests))
    if (hasTokens) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 210.dp * LocalDensity.current.fontScale) {
                AiSegmentedTabs(tabs, requests) { requests = it }
            } else {
                AppSwitchItem(stringResource(Res.string.ai_chart_show_requests), "", requests) { requests = it }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AppText(stringResource(if (requests) Res.string.ai_week_requests else Res.string.ai_usage_chart),
            style = RinloType.section)
        val max = days.maxOf { it.totals.magnitude(requests) }
        // Keep a real zero baseline. A provider that returns all zeroes still has valid data.
        val ceiling = chartCeiling(max)
        val missing = stringResource(Res.string.ai_usage_not_reported)
        val descriptions = days.map { day ->
            val t = day.totals
            if (requests) stringResource(Res.string.ai_request_day_value, day.label, t.requests)
            else stringResource(Res.string.ai_usage_day_value, day.label, t.reportedInput?.toString() ?: missing,
                t.reportedOutput?.toString() ?: missing) + if (t.missingTokens) " " +
                stringResource(Res.string.ai_usage_token_coverage, t.tokenReportedRequests, t.requests) else ""
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale
            val vertical = maxWidth >= 244.dp * scale
            @Composable
            fun Bar(day: AiUsageDay, description: String, modifier: Modifier) {
                val t = day.totals
                val picked = day == selected
                val label = day.label.takeLast(2)
                val partial = !requests && t.missingTokens
                val cut = if (requests) t.requests else t.inputTokens
                val bar = modifier.clip(RoundedCornerShape(9.dp))
                    .background(if (picked) colors.primary.copy(alpha = 0.11f) else Color.Transparent)
                    .selectable(picked, role = Role.RadioButton, onClick = { date = day.label })
                    .semantics { contentDescription = description }
                val graph = Modifier.drawBehind {
                    val extent = if (vertical) size.height else size.width
                    val total = (extent * (t.magnitude(requests) / ceiling)).toFloat()
                    val first = (extent * (cut.toDouble() / ceiling)).toFloat()
                    val thickness = if (vertical) minOf(size.width * .57f, 32.dp.toPx()) else 12.dp.toPx()
                    if (total > 0f) {
                        val position = if (vertical) Offset((size.width - thickness) / 2f, size.height - total)
                            else Offset(0f, (size.height - thickness) / 2f)
                        val rect = if (vertical) Size(thickness, total) else Size(total, thickness)
                        val radius = CornerRadius(minOf(5.dp.toPx(), total / 2f))
                        drawRoundRect(output, position, rect, radius)
                        clipRect(top = if (vertical) size.height - first else 0f,
                            right = if (vertical) size.width else first) {
                            drawRoundRect(colors.primary, position, rect, radius)
                        }
                    }
                }
                val axis = if (partial) "$label*" else label
                if (vertical) {
                    Column(bar.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.fillMaxWidth().height(118.dp).then(graph))
                        AppText(axis, Modifier.clearAndSetSemantics {}, style = RinloType.caption,
                            color = if (picked) colors.content else colors.muted)
                    }
                } else {
                    Row(bar.heightIn(min = 48.dp).padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppText(axis, Modifier.width(26.dp * scale).clearAndSetSemantics {}, style = RinloType.caption)
                        Box(Modifier.weight(1f).height(20.dp).then(graph))
                    }
                }
            }
            if (vertical) {
                Row(Modifier.fillMaxWidth().selectableGroup()) {
                    Column(Modifier.padding(end = 6.dp).height(134.dp).clearAndSetSemantics {},
                        verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
                        AppText(tick(ceiling), style = RinloType.caption, color = colors.muted)
                        if (ceiling > 1.0) AppText(tick(ceiling / 2), style = RinloType.caption, color = colors.muted)
                        AppText("0", style = RinloType.caption, color = colors.muted)
                    }
                    Row(Modifier.weight(1f).drawBehind {
                        val top = 8.dp.toPx()
                        fun line(y: Float) = drawLine(colors.divider, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                        line(top)
                        if (ceiling > 1.0) line(top + 59.dp.toPx())
                        line(top + 118.dp.toPx())
                    }) {
                        // Metric changes also replace the accessible graph. A date remains selected
                        // across both graphs, but a request count must never announce token counts.
                        days.forEachIndexed { i, day ->
                            key(requests, day.label) { Bar(day, descriptions[i], Modifier.weight(1f)) }
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth().selectableGroup()) {
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp + 26.dp * scale, end = 6.dp)
                        .clearAndSetSemantics {}, horizontalArrangement = Arrangement.SpaceBetween) {
                        AppText("0", style = RinloType.caption, color = colors.muted)
                        AppText(tick(ceiling), style = RinloType.caption, color = colors.muted)
                    }
                    days.forEachIndexed { i, day ->
                        key(requests, day.label) { Bar(day, descriptions[i], Modifier.fillMaxWidth()) }
                    }
                }
            }
        }
        AiSelectedDay(selected, requests, output)
        if (!requests && days.any { it.totals.missingTokens }) {
            AppText(stringResource(Res.string.ai_usage_partial_day), style = RinloType.caption, color = colors.muted)
        } else if (!hasTokens) {
            AppText(stringResource(Res.string.ai_chart_missing), style = RinloType.caption, color = colors.muted)
        }
    }
}

private fun AiUsageTotals.magnitude(requestsOnly: Boolean): Double =
    if (requestsOnly) requests.toDouble() else inputTokens.toDouble() + outputTokens.toDouble()

// Round the axis, never the reported counts. Keep the midpoint representable by its abbreviated label.
private fun chartCeiling(maximum: Double): Double {
    if (maximum <= 1.0) return 1.0
    var step = 2.0
    while (maximum > step * 50) step *= 10.0
    return ceil(maximum / step) * step
}

private fun tick(amount: Double): String {
    val figures = amount.toLong().toString()
    if (figures.length < 5) return figures
    val order = (figures.length - 1) / 3
    val digits = figures.length - order * 3
    val decimal = if (digits < 3 && figures[digits] != '0') "." + figures[digits] else ""
    return figures.take(digits) + decimal + listOf("", "k", "M", "B", "T", "P", "E")[order]
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiSelectedDay(day: AiUsageDay, requests: Boolean, output: Color) {
    val colors = LocalRinloColors.current
    val missing = stringResource(Res.string.ai_usage_not_reported)
    val totals = day.totals
    val firstLabel = stringResource(if (requests) Res.string.ai_usage_requests else Res.string.ai_usage_input)
    val secondLabel = stringResource(if (requests) Res.string.ai_usage_web else Res.string.ai_usage_output)
    val first = if (requests) totals.requests.toString() else totals.reportedInput?.toString() ?: missing
    val second = if (requests) totals.webSearches.toString() else totals.reportedOutput?.toString() ?: missing
    val reading = stringResource(Res.string.ai_chart_selected, day.label, firstLabel, first, secondLabel, second)
    Column(Modifier.fillMaxWidth().background(colors.background, RoundedCornerShape(14.dp))
        .clearAndSetSemantics {
            contentDescription = reading
            liveRegion = LiveRegionMode.Polite
        }.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        AppText(day.label, style = RinloType.detail)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AiChartLegend(firstLabel, first, colors.primary)
            AiChartLegend(secondLabel, second, if (requests) null else output)
        }
    }
}

@Composable
private fun AiChartLegend(label: String, value: String, color: Color?) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (color != null) Box(Modifier.size(8.dp).background(color, CircleShape))
            AppText(label, style = RinloType.caption, color = LocalRinloColors.current.muted)
        }
        AppText(value, style = RinloType.section)
    }
}
