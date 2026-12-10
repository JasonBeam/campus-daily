package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.ShowerBalanceGate
import org.junit.Assert.assertEquals
import org.junit.Test

class ShowerBalanceGateTest {
    @Test fun positiveBalanceMayStart() {
        ShowerBalanceGate.requirePositive("0.01")
        ShowerBalanceGate.requirePositive(" 12.34 ")
    }

    @Test fun zeroAndNegativeBalancesAreRefused() {
        for(value in listOf("0","0.00","-0.01","-12.34")) {
            val failure=runCatching { ShowerBalanceGate.requirePositive(value) }.exceptionOrNull()
            assertEquals("校园卡余额不足，请充值后再开始洗澡",failure?.message)
        }
    }

    @Test fun unreadableBalanceIsRefused() {
        val failure=runCatching { ShowerBalanceGate.requirePositive("not-a-balance") }.exceptionOrNull()
        assertEquals("校园卡余额格式异常，请重新查询后再开始洗澡",failure?.message)
    }

    @Test fun debtOverrideAllowsZeroNegativeAndUnreadableBalances() {
        for(value in listOf("0","0.00","-0.01","-12.34","not-a-balance")) {
            ShowerBalanceGate.requirePositive(value,allowsDebt=true)
        }
    }
}
