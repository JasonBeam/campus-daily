package com.beamjason.xiaorichang.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shower
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamjason.xiaorichang.ble.ShowerStage
import com.beamjason.xiaorichang.data.CampusUiState
import com.beamjason.xiaorichang.data.SchoolCalendar
import com.beamjason.xiaorichang.net.CloudWaterBilling
import com.beamjason.xiaorichang.net.CloudWaterStatus

@Composable
internal fun WarmShowerScreen(
    state: CampusUiState,
    padding: PaddingValues,
    navigate: (String) -> Unit,
    operate: (Boolean) -> Unit,
    inspectBle: () -> Unit,
    reviewBle: () -> Unit,
    manualSettleBle: () -> Unit = {},
    dismissBle: () -> Unit = {},
    refreshCloud: () -> Unit,
    forceCloseCloud: () -> Unit = {},
    confirmStoppedCloud: () -> Unit = {},
    clearCloud: () -> Unit
) {
    val cloud = state.water.isCloudWater
    val session = state.waterSession.takeUnless { cloud }
    val cw = state.cloudWater
    val action = state.warmShowerAction()
    val startedAt = state.warmShowerStartTime()
    val settled = session?.stage == ShowerStage.SETTLED
    val manuallyClosed = settled && session?.manuallyClosed == true
    val using = startedAt != null || cloud && !cw.statusUnconfirmed && cw.status == CloudWaterStatus.BUSY
    val reading = if (cloud) "cloudWater" in state.busy else "water" in state.busy || "verify" in state.busy
    val billingIssue = state.warmShowerBillingIssue()
    val error = if (cloud) cw.error else state.waterError
    val pending = if (cloud) state.warmCloudNeedsCheck() else state.unresolvedWater && !using
    val problem = pending || error != null || billingIssue != null || state.storageIssue
    val room = if (cloud) state.campus.dorm.ifBlank { state.water.cloudDeviceName } else state.water.room.ifBlank { state.campus.dorm }
    val colors = MaterialTheme.colorScheme
    val muted = colors.onSurfaceVariant
    val notice = LocalCampusTokens.current.notice
    val divider = if (colors.background.luminance() < .5f) Color.White.copy(alpha = .09f) else Color.Black.copy(alpha = .08f)
    val finance = session?.takeIf { settled }?.payFen
    val inlineFooter = LocalDensity.current.fontScale >= 1.5f
    var confirmManualSettle by rememberSaveable { mutableStateOf(false) }
    var confirmDismiss by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(pending) {
        if (!pending) {
            confirmManualSettle = false
            confirmDismiss = false
        }
    }
    val hasSavedConsumption = !cloud && session?.stage == ShowerStage.SETTLEMENT_PENDING && !session.consumption.isNullOrBlank()
    val canManualSettleBle = !cloud && session != null && !settled &&
        (hasSavedConsumption || session.stage in setOf(ShowerStage.ACTIVE, ShowerStage.AUTHORIZATION_WRITE_PENDING, ShowerStage.CLOSE_WRITE_PENDING))

    val headline = when {
        reading && cloud -> cw.progress ?: "正在联系水表…"
        reading && "verify" in state.busy -> "正在核对水控…"
        reading -> "正在与水控通信…"
        action == WarmShowerAction.SIGN_IN -> "需要登录学校账号"
        action == WarmShowerAction.SET_UP -> "还没设置热水"
        pending -> "本次用水待核对"
        using -> "正在洗澡"
        manuallyClosed -> "已手动结束"
        settled -> "结算完成"
        cw.status == CloudWaterStatus.OFFLINE && cloud -> "水表离线"
        cw.status == CloudWaterStatus.DEVICE_BUSY && cloud -> "水表有人在用"
        else -> "准备洗澡"
    }
    val description = when {
        state.storageIssue -> "本机加密记录待核对，已暂停操作。"
        error != null -> error
        reading && !cloud -> "请靠近水控，保持蓝牙开启。"
        reading -> null
        pending -> if (cloud) "请查询水表状态，并确认现场是否仍在出水。" else "请核对现场停水情况及校园卡记录。"
        using && cloud -> if (startedAt == null) "水表正在使用，开始时间未知。" else "洗完后点「结束并结算」。"
        using -> "按水控上的出水键就有热水，洗完后点「结束并结算」。"
        action == WarmShowerAction.SIGN_IN -> "登录后可核对学校用水状态。"
        action == WarmShowerAction.SET_UP -> "选择宿舍，再配置蓝牙水控或云端扫码水表。"
        billingIssue != null -> billingIssue
        manuallyClosed -> "已手动结束本次记录，请以校园卡账单为准。"
        settled -> "学校已确认本次费用。"
        cloud && action == WarmShowerAction.CHECK -> "先刷新确认水表状态。"
        cloud -> "开始后由云端水表出水。"
        else -> "站在水控旁边，保持蓝牙开启。"
    }

    val footer: @Composable () -> Unit = {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            WarmShowerPill(
                label = if (settled && action == WarmShowerAction.START) "开始下一次洗澡" else action.label,
                enabled = !state.storageIssue && !state.transactionBusy &&
                    !(action == WarmShowerAction.START && billingIssue != null),
                busy = reading,
                orange = action == WarmShowerAction.FINISH,
                stop = action == WarmShowerAction.FINISH,
                waterIcon = action in setOf(WarmShowerAction.START, WarmShowerAction.START_NEXT, WarmShowerAction.FINISH),
                onClick = {
                    when (action) {
                        WarmShowerAction.SIGN_IN -> navigate("login")
                        WarmShowerAction.SET_UP -> navigate("dorm")
                        WarmShowerAction.CHECK -> refreshCloud()
                        WarmShowerAction.FINISH -> operate(true)
                        WarmShowerAction.START, WarmShowerAction.START_NEXT -> operate(false)
                    }
                }
            )
            val hint = when {
                action == WarmShowerAction.FINISH && !cloud -> "结算完成前，请留在水控附近。"
                action == WarmShowerAction.START_NEXT -> "确认现场已停水后再开始下一次。上一笔费用记录会保留。"
                action == WarmShowerAction.START && !cloud -> "点了开始，再按水控上的出水键。"
                else -> null
            }
            if (hint != null) NativeText(hint, fontSize = 13.sp, color = muted, textAlign = TextAlign.Center)
            if (canManualSettleBle && (pending || hasSavedConsumption)) {
                TextButton(
                    onClick = { if (hasSavedConsumption) manualSettleBle() else confirmManualSettle = true },
                    enabled = !state.storageIssue && !state.transactionBusy
                ) {
                    NativeText(
                        if (hasSavedConsumption) "重试提交结算" else "水表已自关？手动结算本次用水",
                        fontSize = 14.sp,
                        color = notice
                    )
                }
            }
            if (!cloud && pending) {
                TextButton(
                    onClick = { confirmDismiss = true },
                    enabled = !state.storageIssue && !state.transactionBusy
                ) {
                    NativeText("已确认停水，手动结束本次记录", fontSize = 13.sp, color = muted)
                }
            }
            if (cloud && pending) {
                TextButton(
                    onClick = { confirmManualSettle = true },
                    enabled = !state.storageIssue && !state.transactionBusy && state.campus.configured
                ) {
                    NativeText("手动停水并结算", fontSize = 14.sp, color = notice)
                }
                TextButton(
                    onClick = { confirmDismiss = true },
                    enabled = !state.storageIssue && !state.transactionBusy
                ) {
                    NativeText("水表已关？手动结束本次记录", fontSize = 13.sp, color = muted)
                }
            }
        }
    }
    if (confirmManualSettle) {
        AlertDialog(
            onDismissRequest = { confirmManualSettle = false },
            title = { NativeText(if (cloud) "手动停水并结算？" else "手动结算本次用水？") },
            text = {
                NativeText(
                    if (cloud) "将向云端水表发送停水并结算指令，请确认当前是你本人或宿舍内正在使用的水表。"
                    else "将连接本宿舍水控读取当前状态并向学校提交结算；如果水控仍显示「使用中」，将不会误操作。"
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.storageIssue && !state.transactionBusy && (!cloud || state.campus.configured),
                    onClick = {
                        confirmManualSettle = false
                        if (cloud) forceCloseCloud() else manualSettleBle()
                    }
                ) { NativeText("确认结算") }
            },
            dismissButton = { TextButton(onClick = { confirmManualSettle = false }) { NativeText("取消") } }
        )
    }
    if (confirmDismiss) {
        AlertDialog(
            onDismissRequest = { confirmDismiss = false },
            title = { NativeText("手动结束本次记录？") },
            text = {
                NativeText(
                    when {
                        cloud -> "将清除本次待核对状态并回到「准备洗澡」，实际扣费以官方缴费记录为准。"
                        hasSavedConsumption -> "本机已保存本次用水数据，建议优先点「重试提交结算」完成正式结算。如确认要手动结束，旧记录会归档保留，实际扣费以校园卡账单为准。"
                        else -> "旧记录会安全归档保留在历史中，仅解除「核对上次用水」拦截，实际扣费以校园卡账单为准。"
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.storageIssue && !state.transactionBusy,
                    onClick = {
                        confirmDismiss = false
                        if (cloud) confirmStoppedCloud() else dismissBle()
                    }
                ) { NativeText("确认结束") }
            },
            dismissButton = { TextButton(onClick = { confirmDismiss = false }) { NativeText("取消") } }
        )
    }

    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
        Page(modifier = Modifier.weight(1f), spacing = 0.dp, top = 16.dp) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NativeText("宿舍热水", Modifier.weight(1f), color = muted, fontSize = 15.sp)
                if (room.isNotBlank()) NativeText(room, Modifier.weight(1f), color = muted, fontSize = 15.sp, textAlign = TextAlign.End)
            }
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (reading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = muted)
                else Box(Modifier.size(8.dp).background(if (problem) notice else colors.primary, CircleShape))
                NativeText(headline, Modifier.semantics { heading() }, fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold)
            }
            if (startedAt != null) {
                BasicText(
                    warmShowerTimer(startedAt),
                    Modifier.fillMaxWidth().padding(top = 20.dp),
                    style = MaterialTheme.typography.headlineLarge.copy(
                        color = colors.onSurface,
                        fontSize = 80.sp,
                        lineHeight = 92.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                        letterSpacing = (-3).sp,
                        textAlign = TextAlign.Center
                    ),
                    autoSize = TextAutoSize.StepBased(minFontSize = 36.sp, maxFontSize = 80.sp),
                    maxLines = 1
                )
            }
            if (description != null) NativeText(
                description,
                Modifier.padding(top = 8.dp),
                fontSize = 15.sp,
                lineHeight = 21.sp,
                color = if (problem && !reading) notice else muted
            )

            WarmShowerSection("本次费用", divider) {
                if (finance != null && !reading) NativeText("¥${moneyFen(finance)}", fontSize = 44.sp, fontWeight = FontWeight.SemiBold)
                else NativeText(
                    when {
                        cloud -> "停水后在缴费记录查看"
                        manuallyClosed && !reading -> "以校园卡账单为准"
                        settled && !reading -> "金额未返回"
                        else -> "结算后显示"
                    },
                    fontSize = 15.sp,
                    color = muted
                )
            }

            session?.takeIf { settled }?.endedAt?.let { endedAt ->
                WarmShowerSection("最近一次用水", divider) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Shower, null, Modifier.size(23.dp), tint = muted)
                        Column(Modifier.weight(1f)) {
                            NativeText(if (manuallyClosed) "已手动结束" else "已结算", fontSize = 17.sp)
                            val day = warmShowerDayLabel(endedAt)
                            NativeText("$day ${SchoolCalendar.clock(endedAt)}", fontSize = 13.sp, color = muted)
                        }
                        if (finance != null) NativeText("¥${moneyFen(finance)}", fontSize = 17.sp)
                    }
                }
            }
            if (cloud) {
                WarmShowerSection("扣费方式", divider) {
                    val billing = when (cw.billing) {
                        is CloudWaterBilling.WeChatAutoDebit -> "微信校园代扣"
                        is CloudWaterBilling.CampusBalance -> "校园卡余额"
                        null -> "等待核对"
                    }
                    NativeText(billing, fontSize = 15.sp, color = muted)
                }
            }
            if (!cloud && state.pendingWaterHistory > 0) {
                WarmWaterLink("查看校园卡记录 · ${state.pendingWaterHistory} 笔费用待核对") { navigate("cardRecords") }
            }
            Spacer(Modifier.height(18.dp))
            HorizontalDivider(thickness = .5.dp, color = divider)
            WarmWaterControls(state, navigate, inspectBle, reviewBle, refreshCloud, clearCloud, operate,
                canManualSettleBle, hasSavedConsumption, { if (hasSavedConsumption) manualSettleBle() else confirmManualSettle = true })
            if (inlineFooter) footer()
        }
        if (!inlineFooter) Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) { footer() }
    }
}

@Composable
private fun WarmShowerSection(title: String, divider: Color, content: @Composable ColumnScope.() -> Unit) {
    Spacer(Modifier.height(22.dp))
    HorizontalDivider(thickness = .5.dp, color = divider)
    NativeText(title, Modifier.padding(top = 16.dp, bottom = 8.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(content = content)
}

@Composable
private fun WarmWaterControls(
    state: CampusUiState,
    navigate: (String) -> Unit,
    inspectBle: () -> Unit,
    reviewBle: () -> Unit,
    refreshCloud: () -> Unit,
    clearCloud: () -> Unit,
    operate: (Boolean) -> Unit,
    canManualSettleBle: Boolean,
    hasSavedConsumption: Boolean,
    onManualSettleBle: () -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val cloud = state.water.isCloudWater
    val enabled = !state.transactionBusy && !state.storageIssue
    WarmWaterLink("核对水控，看看水控信息") { expanded = !expanded }
    if (!expanded) return
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    if (cloud) {
        WarmWaterLink("刷新水表状态", enabled && state.campus.configured, refreshCloud)
        NativeText("水表编号 ${state.water.cloudDeviceCode}", fontSize = 13.sp, color = muted)
        if (state.cloudWater.lastCheckedAt > 0) {
            NativeText("上次核对 ${clockSeconds(state.cloudWater.lastCheckedAt)}", fontSize = 13.sp, color = muted)
        }
        if (!state.warmCloudNeedsCheck() && state.cloudWater.status != CloudWaterStatus.BUSY) {
            WarmWaterLink("更换云端水表", enabled) { navigate("dorm") }
            WarmWaterLink("切换热水类型", enabled, clearCloud)
            if (state.campus.configured) {
                WarmWaterLink("水表已在出水？尝试停水", enabled) { operate(true) }
            }
        }
    } else {
        val stage = state.waterSession?.stage
        if (stage in setOf(ShowerStage.ACTIVE, ShowerStage.AUTHORIZATION_WRITE_PENDING, ShowerStage.CLOSE_WRITE_PENDING)) {
            WarmWaterLink("只读检查本次水控状态", enabled, reviewBle)
        }
        if (state.water.configured || state.water.bleRoomBound) {
            WarmWaterLink("扫描并核对本宿舍水控", enabled && !state.unresolvedWater, inspectBle)
            NativeText("水控编号 ${state.water.machineId}", fontSize = 13.sp, color = muted)
            state.waterInspection?.let { NativeText(it, fontSize = 13.sp, color = muted) }
        }
        if (state.warmShowerAction() == WarmShowerAction.FINISH) {
            WarmWaterLink("已按机身键停水？开始下一次洗澡", enabled) { operate(false) }
        }
        if (canManualSettleBle) {
            WarmWaterLink(if (hasSavedConsumption) "重试提交结算" else "水表已自关？手动结算", enabled, onManualSettleBle)
        }
        if (!state.unresolvedWater) WarmWaterLink("配置宿舍与水控", enabled) { navigate("dorm") }
    }
}

@Composable
private fun WarmWaterLink(title: String, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = if (enabled) LocalCampusTokens.current.notice else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        NativeText(title, Modifier.weight(1f, fill = false), fontSize = 15.sp, color = tint)
        Icon(CampusSymbols.ChevronForward, null, Modifier.size(15.dp), tint = tint)
    }
}

private fun warmShowerDayLabel(endedAt: Long): String {
    val now = System.currentTimeMillis()
    val day = SchoolCalendar.dayString(endedAt)
    return when (day) {
        SchoolCalendar.dayString(now) -> "今天"
        SchoolCalendar.dayString(SchoolCalendar.addDays(now, -1)) -> "昨天"
        else -> SchoolCalendar.dayTitle(endedAt)
    }
}
