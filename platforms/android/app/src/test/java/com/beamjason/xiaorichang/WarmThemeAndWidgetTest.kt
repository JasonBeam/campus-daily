package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.ble.ShowerSession
import com.beamjason.xiaorichang.ble.ShowerStage
import com.beamjason.xiaorichang.data.AppTheme
import com.beamjason.xiaorichang.data.BalanceCache
import com.beamjason.xiaorichang.data.ThemeLock
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.CheckoutRecord
import com.beamjason.xiaorichang.net.CheckoutStage
import com.beamjason.xiaorichang.net.PowerMeter
import com.beamjason.xiaorichang.widget.CampusWidgetReader
import com.beamjason.xiaorichang.widget.WidgetFreshness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WarmThemeAndWidgetTest {
    private val signedInCampus = CampusConfig(
        syscustid = "1001",
        token = "tok",
        areaCode = "450010",
        custid = "2001",
        dorm = "99栋991"
    )

    @Test
    fun themeLockBlocksDuringActiveShowerOrUnfinishedLaundry() {
        val settled = ShowerSession(ShowerStage.SETTLED, "m1", "aa:bb")
        val running = ShowerSession(ShowerStage.ACTIVE, "m1", "aa:bb")
        val doneOrder = CheckoutRecord("u1", "d1", 1, "标准洗", 300, stage = CheckoutStage.COMPLETED)
        val openOrder = CheckoutRecord("u1", "d1", 1, "标准洗", 300, stage = CheckoutStage.CREATED)

        assertNull(ThemeLock.evaluate(settled, doneOrder))
        assertEquals(ThemeLock.SHOWER, ThemeLock.evaluate(running, doneOrder))
        assertEquals(ThemeLock.LAUNDRY, ThemeLock.evaluate(settled, openOrder))
        assertEquals(ThemeLock.SHOWER_AND_LAUNDRY, ThemeLock.evaluate(running, openOrder))
    }

    @Test
    fun appThemeDefaultsToClearAndParsesWarm() {
        assertEquals(AppTheme.CLEAR, AppTheme.fromRaw(null))
        assertEquals(AppTheme.WARM, AppTheme.fromRaw("warm"))
    }

    @Test
    fun widgetRelativeTimeFormatsTodayAndYesterday() {
        val now = 1_700_000_000_000L
        assertTrue(CampusWidgetReader.formatRelativeUpdate(now - 60_000L, now).endsWith("更新"))
        assertTrue(CampusWidgetReader.formatRelativeUpdate(now - 86_400_000L, now).startsWith("昨天 "))
        assertEquals("昨天", CampusWidgetReader.formatDayOrClock(now - 86_400_000L, now))
    }

    @Test
    fun widgetSnapshotStatesNeverFirstReadFreshStaleAndExpired() {
        val now = 1_700_000_000_000L
        val never = CampusWidgetReader.buildSnapshot(
            theme = AppTheme.WARM,
            campus = CampusConfig(),
            cache = BalanceCache(),
            sessionExpired = false,
            lastSyncFailed = false,
            hasSavedPassword = false,
            nowMs = now
        )
        assertEquals(WidgetFreshness.NEVER, never.freshness)
        assertFalse(never.showsMediumHairline)

        val firstRead = CampusWidgetReader.buildSnapshot(
            theme = AppTheme.WARM,
            campus = signedInCampus,
            cache = BalanceCache(owner = signedInCampus.owner),
            sessionExpired = false,
            lastSyncFailed = false,
            hasSavedPassword = false,
            nowMs = now
        )
        assertEquals(WidgetFreshness.FIRST_READ, firstRead.freshness)
        assertFalse(firstRead.showsMediumHairline)

        val meter = PowerMeter("m1", "99栋991", "8.5", "23.40", "5.10", "2026-12-19")
        val fresh = CampusWidgetReader.buildSnapshot(
            theme = AppTheme.WARM,
            campus = signedInCampus,
            cache = BalanceCache(
                owner = signedInCampus.owner,
                card = "86.5",
                cardAt = now - 60_000L,
                power = meter,
                powerAt = now - 300_000L
            ),
            sessionExpired = false,
            lastSyncFailed = false,
            hasSavedPassword = false,
            nowMs = now
        )
        assertEquals(WidgetFreshness.FRESH, fresh.freshness)
        assertTrue(fresh.powerLow)
        assertEquals("8.5", fresh.powerNumber)
        assertEquals("86.50", fresh.cardNumber)
        assertEquals("5.1", fresh.dailyAverageText)
        assertEquals("23.40", fresh.powerBalanceText)
        assertTrue(fresh.showsMediumHairline)

        val staleByTime = CampusWidgetReader.buildSnapshot(
            theme = AppTheme.CLEAR,
            campus = signedInCampus,
            cache = BalanceCache(
                owner = signedInCampus.owner,
                card = "86.50",
                cardAt = now - 3 * 3600_000L
            ),
            sessionExpired = false,
            lastSyncFailed = false,
            hasSavedPassword = false,
            nowMs = now
        )
        assertEquals(WidgetFreshness.STALE, staleByTime.freshness)

        val freshWithSavedPassword = CampusWidgetReader.buildSnapshot(
            theme = AppTheme.CLEAR,
            campus = signedInCampus,
            cache = BalanceCache(
                owner = signedInCampus.owner,
                card = "86.50",
                cardAt = now - 3 * 3600_000L
            ),
            sessionExpired = false,
            lastSyncFailed = false,
            hasSavedPassword = true,
            nowMs = now
        )
        assertEquals(WidgetFreshness.FRESH, freshWithSavedPassword.freshness)

        val expired = CampusWidgetReader.buildSnapshot(
            theme = AppTheme.WARM,
            campus = signedInCampus,
            cache = BalanceCache(
                owner = signedInCampus.owner,
                card = "86.50",
                cardAt = now - 60_000L,
                power = meter,
                powerAt = now - 60_000L
            ),
            sessionExpired = true,
            lastSyncFailed = false,
            hasSavedPassword = true,
            nowMs = now
        )
        assertEquals(WidgetFreshness.EXPIRED, expired.freshness)
        assertFalse(expired.powerLow)
    }

    @Test
    fun widgetShownTimestampUsesOldestNonNullTile() {
        val cache = BalanceCache(
            owner = "o1",
            card = "50.00",
            cardAt = 2_000L,
            power = PowerMeter("m1", "101", "20.0", "10.00", null, ""),
            powerAt = 1_000L
        )
        assertEquals(1_000L, CampusWidgetReader.shownUpdatedMs(cache, hasCard = true, hasPower = true))
    }

    @Test
    fun widgetFormatsBleAmmeterAsYuanWithLowBalanceAlert() {
        val now = 1_700_000_000_000L
        val bleCampus = CampusConfig(
            buildingId = com.beamjason.xiaorichang.core.AmmeterProtocol.BLE_BUILDING_ID,
            meterId = "AA:BB:CC:DD:EE:FF",
            bleMeterName = "12304",
            dorm = "12栋304"
        )
        val bleCache = BalanceCache(
            owner = bleCampus.owner,
            power = PowerMeter("AA:BB:CC:DD:EE:FF", "12304", "800007.11", "75.70", null, "0001"),
            powerAt = now - 30_000L
        )
        val okSnap = CampusWidgetReader.buildSnapshot(
            theme = AppTheme.CLEAR,
            campus = bleCampus,
            cache = bleCache,
            sessionExpired = false,
            lastSyncFailed = false,
            hasSavedPassword = false,
            nowMs = now
        )
        assertEquals(WidgetFreshness.FRESH, okSnap.freshness)
        assertEquals("75.70", okSnap.powerNumber)
        assertEquals("元", okSnap.powerUnit)
        assertFalse(okSnap.powerLow)
        assertEquals("12栋304", okSnap.dormLabel)

        val lowSnap = CampusWidgetReader.buildSnapshot(
            theme = AppTheme.CLEAR,
            campus = bleCampus,
            cache = bleCache.copy(power = bleCache.power!!.copy(balance = "8.50")),
            sessionExpired = false,
            lastSyncFailed = false,
            hasSavedPassword = false,
            nowMs = now
        )
        assertEquals("8.50", lowSnap.powerNumber)
        assertTrue(lowSnap.powerLow)
    }
}
