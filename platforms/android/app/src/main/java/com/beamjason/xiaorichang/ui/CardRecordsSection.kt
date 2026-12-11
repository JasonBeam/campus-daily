package com.beamjason.xiaorichang.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamjason.xiaorichang.data.*
import kotlin.math.abs

@Composable
fun CardRecordsSection(
    configured: Boolean,
    state: CardRecordsUiState,
    onLogin: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onSelectSpan: (SpendSpan) -> Unit,
    onToggleCategory: (CardRecordKind) -> Unit
) {
    if (!configured) {
        Group {
            NativeText("校园卡消费账单与统计", style = MaterialTheme.typography.titleMedium)
            Hint("登录学校账号后，可查看按日分组的消费流水与 7 天 / 30 天 / 本学期消费统计。")
            TextButton(onClick = onLogin) { NativeText("连接学校账号") }
        }
        return
    }

    // 1. 消费统计卡片
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        NativeText(
            "消费统计",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = onRefresh, enabled = !state.loading && !state.statsLoading) {
            NativeText(if (state.loading || state.statsLoading) "更新中…" else "刷新")
        }
    }
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SpendSpanSelector(selected = state.span, onSelect = onSelectSpan)
            val stats = state.stats
            when {
                stats == null && (state.loading || state.statsLoading) -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 22.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Hint("正在汇总${state.span.label}消费记录…")
                    }
                }
                stats == null && state.error != null -> {
                    Hint(state.error, true)
                    TextButton(onClick = onRefresh) { NativeText("重试") }
                }
                stats == null -> {
                    Hint("点击刷新读取校园卡消费统计。")
                }
                else -> {
                    SpendStatsContent(
                        stats = stats,
                        statsLoading = state.statsLoading,
                        onToggleCategory = onToggleCategory
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(18.dp))

    // 2. 校园卡按日账单
    NativeText(
        "校园卡账单",
        modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    when {
        state.loading && state.days.isEmpty() -> {
            Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surface) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Hint("正在读取校园卡消费记录…")
                }
            }
        }
        state.error != null && state.days.isEmpty() -> {
            Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Hint(state.error, true)
                    TextButton(onClick = onRefresh) { NativeText("重新加载") }
                }
            }
        }
        state.hasLoaded && state.days.isEmpty() -> {
            Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.fillMaxWidth().padding(20.dp)) {
                    NativeText("暂无消费记录", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Hint("近期未查询到校园卡消费或充值流水。")
                }
            }
        }
        else -> {
            if (state.error != null) {
                PaddingHint(state.error, error = true)
            }
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                state.days.forEach { day ->
                    CardDayGroup(day)
                }
            }
            Spacer(Modifier.height(14.dp))
            when {
                state.loadingMore -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Hint("正在加载更早记录…")
                    }
                }
                !state.reachedEnd && state.hasLoaded -> {
                    OutlinedButton(
                        onClick = onLoadMore,
                        enabled = !state.loading && !state.statsLoading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        NativeText("加载更早记录")
                    }
                }
                state.reachedEnd && state.days.isNotEmpty() -> {
                    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                        Hint("已显示全部可查记录")
                    }
                }
            }
        }
    }
}

@Composable
private fun PaddingHint(text: String, error: Boolean = false) {
    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Hint(text, error)
    }
}

@Composable
private fun SpendSpanSelector(selected: SpendSpan, onSelect: (SpendSpan) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SpendSpan.entries.forEach { span ->
            val active = span == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                    .clickable { onSelect(span) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                NativeText(
                    span.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SpendStatsContent(
    stats: SpendStats,
    statsLoading: Boolean,
    onToggleCategory: (CardRecordKind) -> Unit
) {
    var selectedBarId by remember(stats.span) { mutableStateOf<String?>(null) }
    val selectedBar = stats.bars.firstOrNull { it.id == selectedBarId }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                NativeText(
                    "¥${formatFenYuan(stats.totalFen)}",
                    fontSize = 32.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Hint("日均 ¥${formatFenYuan(stats.dailyAverageFen)}")
                    stats.versusPreviousFen?.let { delta ->
                        val label = when {
                            delta > 0 -> "较上期 +¥${formatFenYuan(delta)}"
                            delta < 0 -> "较上期 -¥${formatFenYuan(abs(delta))}"
                            else -> "与上期持平"
                        }
                        NativeText(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (delta > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            if (statsLoading) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }

        if (stats.coveredFrom != null || stats.unsureDays > 0) {
            val parts = buildList {
                stats.coveredFrom?.let { add("学校记录始于 ${formatShortDay(it)}") }
                if (stats.unsureDays > 0) add("${stats.unsureDays} 天记录可能不完整")
            }
            Hint(parts.joinToString(" · "))
        }

        if (selectedBar != null) {
            val barLabel = formatBarDetailLabel(stats.span, selectedBar)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NativeText(
                        barLabel,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    NativeText(
                        "¥${formatFenYuan(selectedBar.spentFen)}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        SpendBarsChart(
            bars = stats.bars,
            selectedId = selectedBarId,
            onSelect = { id -> selectedBarId = if (selectedBarId == id) null else id }
        )

        if (stats.shares.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                stats.shares.forEach { share ->
                    SpendShareRow(share = share, onToggle = { onToggleCategory(share.kind) })
                }
            }
            Hint("默认不计电费，点击分类可切换是否计入统计。")
        } else if (stats.isEmpty) {
            Hint("${stats.span.label}暂无计入统计的消费。")
        }
    }
}

@Composable
private fun SpendBarsChart(
    bars: List<SpendBar>,
    selectedId: String?,
    onSelect: (String) -> Unit
) {
    if (bars.isEmpty()) return
    val maxFen = maxOf(bars.maxOf { it.spentFen }, 1)
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)
    val zeroBar = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.14f)
    val baseLine = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .pointerInput(bars) {
                    detectTapGestures { offset ->
                        val slot = size.width.toFloat() / bars.size.coerceAtLeast(1)
                        val idx = (offset.x / slot).toInt().coerceIn(0, bars.lastIndex)
                        onSelect(bars[idx].id)
                    }
                }
        ) {
            val count = bars.size
            val slot = size.width / count.coerceAtLeast(1)
            val barWidth = (slot * if (count <= 10) 0.48f else 0.64f).coerceIn(3.dp.toPx(), 24.dp.toPx())
            val chartHeight = size.height - 6.dp.toPx()
            drawLine(
                color = baseLine,
                start = Offset(0f, chartHeight),
                end = Offset(size.width, chartHeight),
                strokeWidth = 1.dp.toPx()
            )
            bars.forEachIndexed { idx, bar ->
                val ratio = if (bar.spentFen > 0) (bar.spentFen.toFloat() / maxFen.toFloat()).coerceIn(0.06f, 1f) else 0f
                val h = if (bar.spentFen > 0) (chartHeight * ratio).coerceAtLeast(4.dp.toPx()) else 2.dp.toPx()
                val left = idx * slot + (slot - barWidth) / 2f
                val top = chartHeight - h
                val active = selectedId == bar.id || (selectedId == null && bar.isCurrent)
                val color = when {
                    bar.spentFen <= 0 -> zeroBar
                    active -> primary
                    else -> muted
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(left, top),
                    size = Size(barWidth, h),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                )
            }
        }

        // 轴标签行
        Row(modifier = Modifier.fillMaxWidth()) {
            if (bars.size <= 7) {
                bars.forEach { bar ->
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        NativeText(
                            bar.axisLabel.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selectedId == bar.id || (selectedId == null && bar.isCurrent))
                                MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            } else {
                val labeled = bars.mapNotNull { b -> b.axisLabel?.let { b.id to it } }
                labeled.forEachIndexed { i, (_, text) ->
                    NativeText(
                        text,
                        modifier = if (i < labeled.lastIndex) Modifier.weight(1f) else Modifier,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun SpendShareRow(share: SpendShare, onToggle: () -> Unit) {
    val alpha = if (share.included) 1f else 0.45f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = kindIcon(share.kind),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)
        )
        NativeText(
            share.kind.title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium.copy(
                textDecoration = if (share.included) TextDecoration.None else TextDecoration.LineThrough
            ),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)
        )
        if (share.included && share.fraction > 0) {
            val pct = (share.fraction * 100).toInt().coerceIn(1, 100)
            NativeText(
                "$pct%",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        NativeText(
            "¥${formatFenYuan(share.spentFen)}",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (share.included) FontWeight.Medium else FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)
        )
        Icon(
            imageVector = if (share.included) Icons.Default.Check else Icons.Outlined.RemoveCircleOutline,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = if (share.included) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        )
    }
}

@Composable
private fun CardDayGroup(day: CardDay) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            NativeText(
                day.title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            day.totalText?.let {
                NativeText(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.fillMaxWidth()) {
                day.items.forEachIndexed { idx, item ->
                    CardRecordRow(item)
                    if (idx < day.items.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 18.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CardRecordRow(item: CardDayItem) {
    val amountText = when (item.flow) {
        CardFlow.MONEY_OUT -> "-¥${formatFenYuan(item.amountFen)}"
        CardFlow.MONEY_IN -> "+¥${formatFenYuan(item.amountFen)}"
        CardFlow.UNKNOWN -> "¥${formatFenYuan(item.amountFen)}"
    }
    val amountColor = when (item.flow) {
        CardFlow.MONEY_IN -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = kindIcon(item.kind),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            NativeText(
                item.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1
            )
            NativeText(
                item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        NativeText(
            amountText,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = amountColor
        )
    }
}

private fun kindIcon(kind: CardRecordKind): ImageVector = when (kind) {
    CardRecordKind.CANTEEN -> Icons.Outlined.Restaurant
    CardRecordKind.SHOWER -> Icons.Outlined.WaterDrop
    CardRecordKind.LAUNDRY -> Icons.Outlined.LocalLaundryService
    CardRecordKind.ELECTRICITY -> Icons.Outlined.Bolt
    CardRecordKind.TOP_UP -> Icons.Outlined.AddCircleOutline
    CardRecordKind.OTHER -> Icons.Outlined.ShoppingBag
}

private fun formatShortDay(yyyyMMdd: String): String {
    val ms = SchoolCalendar.parseDayMillis(yyyyMMdd) ?: return yyyyMMdd
    return SchoolCalendar.dayTitle(ms)
}

private fun formatBarDetailLabel(span: SpendSpan, bar: SpendBar): String {
    val first = formatShortDay(bar.days.first())
    if (span != SpendSpan.TERM || bar.days.size <= 1) return first
    val last = formatShortDay(bar.days.last())
    return "$first – $last"
}
