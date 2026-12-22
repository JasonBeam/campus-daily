package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.BalanceCache
import com.beamjason.xiaorichang.data.CampusUiState
import com.beamjason.xiaorichang.data.CardDaySpend
import com.beamjason.xiaorichang.data.CardDays
import com.beamjason.xiaorichang.data.CardHistory
import com.beamjason.xiaorichang.data.CardRecordPage
import com.beamjason.xiaorichang.data.CardRecordsUiState
import com.beamjason.xiaorichang.data.SchoolCalendar
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.PowerMeter
import com.beamjason.xiaorichang.ui.warmCardFigure
import com.beamjason.xiaorichang.ui.warmPowerFigure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WarmHomeFiguresTest {
    private val now = SchoolCalendar.dateMillis(2026, 11, 20, 12)
    private val loggedIn = CampusConfig("DEMO", "DEMO_SESSION", "DEMO_AREA", meterId = "DEMO_METER")

    @Test
    fun yesterdaySpendingRequiresCompleteCoverage() {
        val history = CardHistory(now)
        assertNull(CardDays.yesterdaySpend(history, now))
        history.receive(CardRecordPage(0, emptyList()), requireNotNull(history.nextQuery))
        val day = SchoolCalendar.dayString(SchoolCalendar.addDays(now, -1))
        assertEquals(CardDaySpend(day, 0), CardDays.yesterdaySpend(history, now))
        assertNull(CardDays.yesterdaySpend(history, SchoolCalendar.addDays(now, 2)))
    }

    @Test
    fun lowCardBalanceUsesRealSpendingForTheSchoolDay() {
        val day = SchoolCalendar.dayString(SchoolCalendar.addDays(now, -1))
        val state = CampusUiState(
            campus = loggedIn,
            cache = BalanceCache(card = "-18.42"),
            cardRecords = CardRecordsUiState(yesterdaySpend = CardDaySpend(day, 0))
        )
        val figure = warmCardFigure(state, now)
        assertEquals("¥-18.42", figure.value)
        assertTrue(figure.low)
        assertEquals("昨天没花钱", figure.detail)
        assertNull(warmCardFigure(state, SchoolCalendar.addDays(now, 1)).detail)
        assertNull(warmCardFigure(state.copy(campus = CampusConfig()), now).value)
    }

    @Test
    fun electricityEstimateAgesFromTheReadingAndOmitsInvalidValues() {
        val meter = PowerMeter("DEMO_METER", "示例", "47.7", "18.00", "4.2", "")
        val reading = CampusUiState(campus = loggedIn, cache = BalanceCache(power = meter, powerAt = now))
        val current = warmPowerFigure(reading, now)
        assertEquals("47.7", current.value)
        assertEquals("度", current.unit)
        assertEquals("够用约 4 天", current.detail)
        assertFalse(current.low)
        assertEquals("够用约 2 天", warmPowerFigure(reading, now + 2 * 86_400_000L).detail)
        assertNull(warmPowerFigure(reading.copy(cache = reading.cache.copy(power = meter.copy(yesterday = "999"))), now).detail)
    }
}
