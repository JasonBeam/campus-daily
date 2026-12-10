package com.beamjason.xiaorichang.data

import java.math.BigDecimal

internal object ShowerBalanceGate {
    fun requirePositive(value:String,allowsDebt:Boolean=false) {
        if(allowsDebt)return
        val amount=try { BigDecimal(value.trim()) } catch(_:Exception) { error("校园卡余额格式异常，请重新查询后再开始洗澡") }
        require(amount>BigDecimal.ZERO) { "校园卡余额不足，请充值后再开始洗澡" }
    }
}
