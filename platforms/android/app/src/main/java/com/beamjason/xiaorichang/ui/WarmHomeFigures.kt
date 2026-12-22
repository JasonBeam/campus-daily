package com.beamjason.xiaorichang.ui

import com.beamjason.xiaorichang.data.BalanceCache
import com.beamjason.xiaorichang.data.CardDayItem
import com.beamjason.xiaorichang.data.CampusUiState
import com.beamjason.xiaorichang.data.SchoolCalendar
import com.beamjason.xiaorichang.data.formatFenYuan
import java.math.RoundingMode
import kotlin.math.floor

internal data class WarmHomeFigure(
    val value: String? = null,
    val unit: String? = null,
    val detail: String? = null,
    val low: Boolean = false
)

internal fun warmCardFigure(state: CampusUiState, now: Long): WarmHomeFigure {
    if (!state.campus.configured) return WarmHomeFigure(detail = "登录后显示")
    val balance = state.cache.card?.toBigDecimalOrNull()
    val yesterday = SchoolCalendar.dayString(SchoolCalendar.addDays(now, -1))
    val spending = state.cardRecords.yesterdaySpend?.takeIf { it.day == yesterday }?.amountFen
    return WarmHomeFigure(
        value = balance?.let { "¥${it.setScale(2, RoundingMode.HALF_UP).toPlainString()}" },
        detail = spending?.let { if (it == 0) "昨天没花钱" else "昨天花了 ¥${formatFenYuan(it)}" },
        low = balance?.let { it < 20.toBigDecimal() } == true
    )
}

internal fun warmPowerFigure(state: CampusUiState, now: Long): WarmHomeFigure = when {
    state.campus.isBleAmmeter -> {
        val balance = state.cache.power?.balance?.toBigDecimalOrNull()
        val reading = state.cache.power?.remaining?.toBigDecimalOrNull()
        WarmHomeFigure(
            value = balance?.let { "¥${it.setScale(2, RoundingMode.HALF_UP).toPlainString()}" },
            detail = reading?.let { "表计读数 ${it.setScale(1, RoundingMode.HALF_UP).toPlainString()} 度" }
                ?: "蓝牙查电",
            low = balance?.signum() == -1
        )
    }
    !state.campus.configured -> WarmHomeFigure(detail = "登录后显示")
    state.matchingPower && state.campus.meterId.isBlank() -> WarmHomeFigure(detail = "正在找电表…")
    state.campus.meterId.isBlank() -> WarmHomeFigure(detail = "还没找到电表 · 去设置")
    else -> onlinePowerFigure(state.cache, now)
}

private fun onlinePowerFigure(cache: BalanceCache, now: Long): WarmHomeFigure {
    val power = cache.power ?: return WarmHomeFigure()
    val remaining = power.remaining.toBigDecimalOrNull() ?: return WarmHomeFigure()
    // This field holds the school's preUseDay estimate, in days from the reading.
    val daysAtRead = power.yesterday?.toDoubleOrNull()?.takeIf { it > 0 && it <= 365 }
    val end = daysAtRead?.takeIf { remaining.signum() > 0 }?.let {
        val readAt = cache.powerAt.takeIf { it in 1..now } ?: now
        readAt + (it * 86_400_000).toLong()
    }
    val days = end?.let { floor((it - now).coerceAtLeast(0) / 86_400_000.0).toInt() }
    val low = remaining < 10.toBigDecimal() || (days != null && days <= 1)
    val detail = when {
        end == null -> null
        low && end < SchoolCalendar.addDays(now, 1) -> "只够到今晚"
        low && end < SchoolCalendar.addDays(now, 2) -> "只够到明晚"
        else -> "够用约 $days 天"
    }
    return WarmHomeFigure(
        value = remaining.setScale(1, RoundingMode.HALF_UP).toPlainString(),
        unit = "度",
        detail = detail,
        low = low
    )
}

internal fun warmRecentRecords(state: CampusUiState, now: Long): List<CardDayItem> {
    if (!state.campus.configured) return emptyList()
    val firstDay = SchoolCalendar.addDays(now, -6)
    return state.cardRecords.days.asSequence()
        .flatMap { it.items.asSequence() }
        .filter { it.momentMillis in firstDay..now }
        .take(4)
        .toList()
}
