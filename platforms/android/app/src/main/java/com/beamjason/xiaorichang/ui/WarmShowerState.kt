package com.beamjason.xiaorichang.ui

import com.beamjason.xiaorichang.ble.ShowerStage
import com.beamjason.xiaorichang.data.CampusUiState
import com.beamjason.xiaorichang.net.CloudWaterBilling
import com.beamjason.xiaorichang.net.CloudWaterStatus
import java.util.Locale

internal enum class WarmShowerAction(val label: String) {
    SIGN_IN("登录学校账号"),
    SET_UP("设置宿舍热水"),
    START("开始洗澡"),
    FINISH("结束并结算"),
    CHECK("核对水表状态"),
    START_NEXT("开始下一次洗澡")
}

internal fun CampusUiState.warmCloudNeedsCheck(): Boolean =
    water.isCloudWater &&
        (cloudWater.statusUnconfirmed || cloudWater.startedAt != null && cloudWater.status?.isConfirmed != true)

internal fun CampusUiState.warmShowerAction(): WarmShowerAction {
    if (water.isCloudWater) {
        if (!campus.configured || cloudWater.needsCampusLogin) return WarmShowerAction.SIGN_IN
        if (warmCloudNeedsCheck() || cloudWater.status == CloudWaterStatus.OFFLINE ||
            cloudWater.status == CloudWaterStatus.DEVICE_BUSY
        ) return WarmShowerAction.CHECK
        if (cloudWater.status == CloudWaterStatus.BUSY) return WarmShowerAction.FINISH
        return WarmShowerAction.START
    }
    if (!water.configured && !water.bleRoomBound) return if (campus.configured) WarmShowerAction.SET_UP else WarmShowerAction.SIGN_IN
    if (!campus.configured && (!water.configured || (!allowsDebtShower && !unresolvedWater))) return WarmShowerAction.SIGN_IN
    val session = waterSession
    return when {
        session == null || session.stage == ShowerStage.SETTLED -> WarmShowerAction.START
        !session.stateReviewRequired && !session.waitingForRelease &&
            session.stage in setOf(ShowerStage.ACTIVE, ShowerStage.AUTHORIZATION_WRITE_PENDING) -> WarmShowerAction.FINISH
        else -> WarmShowerAction.START_NEXT
    }
}

internal fun CampusUiState.warmShowerStartTime(): Long? =
    if (water.isCloudWater) {
        cloudWater.startedAt?.takeIf { it > 0 && !cloudWater.statusUnconfirmed && cloudWater.status == CloudWaterStatus.BUSY }
    } else {
        waterSession?.takeIf { it.stage == ShowerStage.ACTIVE && !it.stateReviewRequired && !it.waitingForRelease }
            ?.startedAt?.takeIf { it > 0 }
    }

internal fun CampusUiState.canStartShowerFromHome(): Boolean =
    warmShowerAction() == WarmShowerAction.START && !unresolvedWater && !transactionBusy &&
        !storageIssue && warmShowerBillingIssue() == null

internal fun CampusUiState.warmShowerBillingIssue(): String? {
    if (!water.isCloudWater) return null
    return when (val billing = cloudWater.billing) {
        is CloudWaterBilling.WeChatAutoDebit -> when {
            !billing.signed -> "请先在微信「e广工商大」热水页开通校园代扣。"
            billing.unpaidOrderCount > 0 -> "有 ${billing.unpaidOrderCount} 笔待缴水费，请先在微信补缴。"
            else -> null
        }
        is CloudWaterBilling.CampusBalance -> if (!billing.sufficient) "校园卡余额不足预冻结金额，请先充值。" else null
        null -> null
    }
}

internal fun warmShowerElapsed(startedAt: Long, now: Long): String {
    val seconds = ((now - startedAt) / 1000).coerceAtLeast(0)
    val minutes = seconds / 60
    return if (minutes < 60) String.format(Locale.ROOT, "%02d:%02d", minutes, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d:%02d", minutes / 60, minutes % 60, seconds % 60)
}
