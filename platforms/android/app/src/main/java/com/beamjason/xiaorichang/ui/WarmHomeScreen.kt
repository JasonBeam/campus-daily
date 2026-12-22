package com.beamjason.xiaorichang.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamjason.xiaorichang.data.CampusUiState
import com.beamjason.xiaorichang.data.CardDayItem
import com.beamjason.xiaorichang.data.CardFlow
import com.beamjason.xiaorichang.data.CardRecordKind
import com.beamjason.xiaorichang.data.SchoolCalendar
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable
internal fun WarmHomeScreen(
    state: CampusUiState,
    padding: PaddingValues,
    navigate: (String) -> Unit,
    refresh: () -> Unit,
    openShower: (Boolean) -> Unit,
    showSetupBanner: Boolean = false,
    onDismissSetupBanner: () -> Unit = {}
) {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(60_000L - value % 60_000L)
        }
    }
    val refreshing = state.busy.any { it == "card" || it == "power" || it == "orderRefresh" } ||
        state.cardRecords.loading
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val divider = if (dark) Color.White.copy(alpha = .09f) else Color.Black.copy(alpha = .08f)
    val date = SchoolCalendar.dayTitle(now)
    val dorm = state.campus.dorm.ifBlank { state.water.room }
    val dateDetail = listOfNotNull(SchoolCalendar.weekday(now), dorm.takeIf(String::isNotBlank)).joinToString(" · ")
    val recent = remember(state.campus.configured, state.cardRecords.days, now) {
        warmRecentRecords(state, now)
    }

    RefreshablePage(
        isRefreshing = refreshing,
        onRefresh = refresh,
        padding = padding,
        spacing = 0.dp,
        top = 10.dp
    ) {
        WarmHomeDate(date, dateDetail, dark) { navigate("settings") }
        Spacer(Modifier.height(28.dp))
        WarmHomeBalances(state, now, divider, navigate)
        WarmHomeUpdate(state)
        if (showSetupBanner && state.setupCount < 2) {
            Spacer(Modifier.height(14.dp))
            WarmSetupBanner(state.setupCount, ink, muted, divider, { navigate("setup") }, onDismissSetupBanner)
        }
        Spacer(Modifier.height(28.dp))
        WarmHomeShower(state, openShower)
        if (state.account != null || state.unresolvedLaundry) {
            Spacer(Modifier.height(27.dp))
            NativeText("洗衣", Modifier.padding(horizontal = 4.dp), fontSize = 13.sp, color = muted)
            Row(
                Modifier.fillMaxWidth()
                    .clickable(role = Role.Button) {
                        navigate(if (state.washers.isEmpty() && !state.unresolvedLaundry) "washerSetup" else "laundry")
                    }
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 4.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(CampusSymbols.Washer, null, Modifier.size(23.dp), tint = muted)
                Spacer(Modifier.width(12.dp))
                NativeText(state.washer?.let { "${it.number} 号机" } ?: "洗衣机", Modifier.weight(1f), color = ink)
                Icon(CampusSymbols.ChevronForward, null, Modifier.size(16.dp), tint = muted)
            }
            HorizontalDivider(Modifier.padding(horizontal = 4.dp), thickness = .5.dp, color = divider)
        }
        if (state.campus.configured) {
            Spacer(Modifier.height(21.dp))
            WarmHomeRecents(state, recent, now, divider) { navigate("cardRecords") }
        }
    }
}

@Composable
private fun WarmSetupBanner(
    setupCount: Int,
    ink: Color,
    muted: Color,
    divider: Color,
    onOpen: () -> Unit,
    onDismiss: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
            .border(0.8.dp, divider, androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            NativeText("继续完成设置（$setupCount/2）", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = ink)
            Text("学校账号与宿舍水控，洗衣机可稍后添加", fontSize = 11.5.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
            Icon(Icons.Outlined.Close, "隐藏提示", Modifier.size(16.dp), tint = muted)
        }
    }
}

@Composable
private fun WarmHomeDate(date: String, detail: String, dark: Boolean, settings: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 48.dp).align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            NativeText(
                date,
                Modifier.semantics { heading() },
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Text(
                detail,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(
            onClick = settings,
            modifier = Modifier.align(Alignment.CenterEnd).offset(x = 16.dp)
        ) {
            Icon(Icons.Filled.Tune, "设置", tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun WarmHomeBalances(state: CampusUiState, now: Long, divider: Color, navigate: (String) -> Unit) {
    val card = warmCardFigure(state, now)
    val power = warmPowerFigure(state, now)
    val powerTitle = if (state.campus.isBleAmmeter) "电费余额" else "电量"
    val powerRoute = when {
        state.campus.isBleAmmeter -> "powerSetup"
        !state.campus.configured -> "login"
        state.campus.meterId.isBlank() -> "powerSetup"
        else -> "recharge"
    }
    val cardAction = { navigate(if (state.campus.configured) "recharge" else "login") }
    val powerAction = { navigate(powerRoute) }

    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        if (maxWidth < 290.dp || LocalDensity.current.fontScale >= 1.5f) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                WarmBalanceColumn("校园卡", Icons.Outlined.CreditCard, card, Modifier.fillMaxWidth(), cardAction)
                HorizontalDivider(thickness = .5.dp, color = divider)
                WarmBalanceColumn(powerTitle, Icons.Outlined.Bolt, power, Modifier.fillMaxWidth(), powerAction)
            }
        } else {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                WarmBalanceColumn("校园卡", Icons.Outlined.CreditCard, card, Modifier.weight(1f).padding(end = 12.dp), cardAction)
                VerticalDivider(Modifier.fillMaxHeight(), thickness = .5.dp, color = divider)
                WarmBalanceColumn(powerTitle, Icons.Outlined.Bolt, power, Modifier.weight(1f).padding(start = 18.dp), powerAction)
            }
        }
    }
}

@Composable
private fun WarmBalanceColumn(
    label: String,
    icon: ImageVector,
    figure: WarmHomeFigure,
    modifier: Modifier,
    action: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val muted = colors.onSurfaceVariant
    val valueColor = when {
        figure.value == null -> muted
        figure.low -> if (dark) Color(0xFFFF453A) else Color(0xFFE5332A)
        else -> colors.onSurface
    }
    Column(modifier.clickable(role = Role.Button, onClick = action)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(icon, null, Modifier.size(17.dp), tint = muted)
            NativeText(label, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = muted)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                figure.value ?: "—",
                modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
                style = MaterialTheme.typography.headlineLarge.copy(
                    color = valueColor,
                    fontSize = 40.sp,
                    lineHeight = 48.sp,
                    letterSpacing = (-1).sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = 40.sp)
            )
            if (figure.value != null && figure.unit != null) {
                NativeText(figure.unit, Modifier.alignByBaseline(), fontSize = 17.sp, color = muted)
            }
        }
        figure.detail?.let { detail ->
            val color = if (!figure.low) muted else if (dark) Color(0xFFFF453A) else Color(0xFFC62A22)
            NativeText(detail, Modifier.padding(top = 5.dp), fontSize = 13.sp, lineHeight = 17.sp, color = color)
        }
    }
}

@Composable
private fun WarmHomeUpdate(state: CampusUiState) {
    if (!state.campus.configured && !state.campus.isBleAmmeter) return
    val lastRead = maxOf(state.cache.cardAt, state.cache.powerAt)
    val error = state.cardError ?: state.powerError
    val label = when {
        "card" in state.busy || "power" in state.busy -> "正在更新…"
        error != null && lastRead > 0 -> "更新未完成 · ${SchoolCalendar.clock(lastRead)} 的数据"
        error != null -> error
        lastRead > 0 -> "${SchoolCalendar.clock(lastRead)} 更新"
        else -> return
    }
    NativeText(
        label,
        Modifier.padding(start = 4.dp, end = 4.dp, top = 16.dp),
        fontSize = 13.sp,
        lineHeight = 17.sp,
        color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else LocalCampusTokens.current.notice
    )
}

@Composable
private fun WarmHomeShower(state: CampusUiState, openShower: (Boolean) -> Unit) {
    val action = state.warmShowerAction()
    val startTime = state.warmShowerStartTime()
    val label = when (action) {
        WarmShowerAction.FINISH -> if (startTime != null) "正在洗澡" else "查看本次用水"
        WarmShowerAction.START_NEXT -> "核对上次用水"
        else -> action.label
    }
    WarmShowerPill(
        label = label,
        height = 64.dp,
        labelSize = 18.sp,
        onClick = { openShower(action == WarmShowerAction.START) },
        orange = startTime != null,
        waterIcon = action != WarmShowerAction.SIGN_IN && action != WarmShowerAction.SET_UP,
        startedAt = startTime
    )
}

@Composable
private fun WarmHomeRecents(
    state: CampusUiState,
    recent: List<CardDayItem>,
    now: Long,
    divider: Color,
    openAll: () -> Unit
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = LocalCampusTokens.current.notice
    Column(Modifier.padding(horizontal = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            NativeText("最近", Modifier.weight(1f).semantics { heading() }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = muted)
            Row(
                Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = openAll).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                NativeText("全部", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = accent)
                Icon(CampusSymbols.ChevronForward, null, Modifier.size(16.dp), tint = accent)
            }
        }
        if (recent.isEmpty()) {
            val status = when {
                state.cardRecords.loading -> "正在读取消费记录…"
                state.cardRecords.error != null -> state.cardRecords.error
                state.cardRecords.hasLoaded -> "最近 7 天暂无校园卡记录"
                else -> null
            }
            status?.let { NativeText(it, fontSize = 13.sp, color = muted) }
        }
        recent.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(thickness = .5.dp, color = divider)
            WarmRecentRow(item, now)
        }
    }
}

@Composable
private fun WarmRecentRow(item: CardDayItem, now: Long) {
    val icon = when (item.kind) {
        CardRecordKind.SHOWER -> Icons.Outlined.Shower
        CardRecordKind.CANTEEN -> Icons.Outlined.Restaurant
        CardRecordKind.ELECTRICITY -> Icons.Outlined.Bolt
        CardRecordKind.TOP_UP -> Icons.Outlined.CreditCard
        CardRecordKind.LAUNDRY -> CampusSymbols.Washer
        CardRecordKind.OTHER -> Icons.AutoMirrored.Outlined.ReceiptLong
    }
    val day = when (SchoolCalendar.dayString(item.momentMillis)) {
        SchoolCalendar.dayString(now) -> "今天"
        SchoolCalendar.dayString(SchoolCalendar.addDays(now, -1)) -> "昨天"
        else -> SchoolCalendar.weekday(item.momentMillis)
    }
    val sign = when (item.flow) {
        CardFlow.MONEY_OUT -> "−"
        CardFlow.MONEY_IN -> "+"
        CardFlow.UNKNOWN -> if (item.amountFen < 0) "−" else ""
    }
    val amount = "${sign}¥${moneyFen(abs(item.amountFen.toLong()))}"
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().heightIn(min = 57.dp).padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(33.dp), contentAlignment = Alignment.CenterStart) {
            Icon(icon, null, Modifier.size(23.dp), tint = muted)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (item.kind == CardRecordKind.SHOWER) item.kind.title else item.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            NativeText("$day ${SchoolCalendar.clock(item.momentMillis)}", fontSize = 13.sp, lineHeight = 17.sp, color = muted)
        }
        Spacer(Modifier.width(10.dp))
        NativeText(amount, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}
