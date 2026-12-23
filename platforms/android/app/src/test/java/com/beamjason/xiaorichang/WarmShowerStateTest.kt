package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.ble.ShowerSession
import com.beamjason.xiaorichang.ble.ShowerStage
import com.beamjason.xiaorichang.data.CampusUiState
import com.beamjason.xiaorichang.data.CloudShowerClock
import com.beamjason.xiaorichang.data.CloudWaterUiState
import com.beamjason.xiaorichang.data.PendingCloudWaterStatus
import com.beamjason.xiaorichang.data.WaterSettings
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.CloudWaterBilling
import com.beamjason.xiaorichang.net.CloudWaterGateway
import com.beamjason.xiaorichang.net.CloudWaterStatus
import com.beamjason.xiaorichang.ui.WarmShowerAction
import com.beamjason.xiaorichang.ui.canStartShowerFromHome
import com.beamjason.xiaorichang.ui.warmShowerAction
import com.beamjason.xiaorichang.ui.warmShowerElapsed
import com.beamjason.xiaorichang.ui.warmShowerStartTime
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WarmShowerStateTest {
    private val campus = CampusConfig("SCHOOL_USER", "SCHOOL_SESSION", "SCHOOL_AREA", cardUnionId = "UNION_TEST")
    private val cloud = WaterSettings(cloudGateway = CloudWaterGateway.GD.code, cloudDeviceCode = "DEMO_METER")

    @Test
    fun cloudStartIsOnlyAvailableForAnIdleConfiguredMeter() {
        val ready = CampusUiState(campus = campus, water = cloud)
        assertTrue(ready.canStartShowerFromHome())
        assertFalse(ready.copy(busy = setOf("cloudWater")).canStartShowerFromHome())
        assertFalse(ready.copy(storageIssue = true).canStartShowerFromHome())
        val blocked = ready.copy(cloudWater = CloudWaterUiState(billing = CloudWaterBilling.WeChatAutoDebit(false, 0, "")))
        assertFalse(blocked.canStartShowerFromHome())
        val pending = ready.copy(cloudWater = CloudWaterUiState(statusUnconfirmed = true))
        assertEquals(WarmShowerAction.CHECK, pending.warmShowerAction())
        assertFalse(pending.canStartShowerFromHome())
    }

    @Test
    fun cloudTimerRequiresConfirmedUseAndARealStartTime() {
        val active = CampusUiState(campus = campus, water = cloud,
            cloudWater = CloudWaterUiState(status = CloudWaterStatus.BUSY, startedAt = 1_000))
        assertEquals(1_000L, active.warmShowerStartTime())
        assertFalse(active.canStartShowerFromHome())
        assertNull(active.copy(cloudWater = active.cloudWater.copy(statusUnconfirmed = true)).warmShowerStartTime())
        val restored = active.copy(cloudWater = active.cloudWater.copy(status = null))
        assertNull(restored.warmShowerStartTime())
        assertEquals(WarmShowerAction.CHECK, restored.warmShowerAction())
        assertFalse(restored.canStartShowerFromHome())
        assertNull(active.copy(cloudWater = active.cloudWater.copy(status = CloudWaterStatus.FREE)).warmShowerStartTime())
        assertNull(active.copy(cloudWater = active.cloudWater.copy(startedAt = null)).warmShowerStartTime())
    }

    @Test
    fun bluetoothTimerUsesThePersistedAuthorizationAndHidesUncertainUse() {
        val active = ShowerSession(ShowerStage.ACTIVE, "AABBCCDD", "02:00:00:00:00:01", startedAt = 2_000)
        val state = CampusUiState(waterSession = active)
        assertEquals(2_000L, state.warmShowerStartTime())
        assertNull(state.copy(waterSession = active.copy(stateReviewRequired = true)).warmShowerStartTime())
        assertNull(state.copy(waterSession = active.copy(stage = ShowerStage.AUTHORIZATION_WRITE_PENDING)).warmShowerStartTime())
    }

    @Test
    fun restoredCloudClockFollowsTheAccountAndMeter() {
        val initial = CloudShowerClock(PendingCloudWaterStatus(campus, CloudWaterGateway.GD, "DEMO_METER"), 5_000)
        val restored = CloudShowerClock.read(JSONObject(initial.json().toString()))
        assertEquals(5_000L, restored.startFor(campus.copy(token = "RENEWED_SESSION"), cloud))
        assertNull(restored.startFor(campus, cloud.copy(cloudDeviceCode = "OTHER_METER")))
        assertNull(restored.startFor(campus.copy(syscustid = "OTHER_USER", cardUnionId = ""), cloud))
    }

    @Test
    fun timeContinuesPastAnHourAndClampsFutureStarts() {
        assertEquals("00:00", warmShowerElapsed(5_000, 4_000))
        assertEquals("01:04", warmShowerElapsed(1_000, 65_000))
        assertEquals("1:01:04", warmShowerElapsed(1_000, 3_665_000))
    }

    @Test
    fun bleRoomBoundAllowsWarmStartWhenSignedInAndRequiresSignInOtherwise() {
        val roomOnly = WaterSettings(
            secret = "fixture-secret",
            sid = "fixture-sid",
            studentId = "",
            schoolId = "fixture-school",
            machineId = "AABBCCDD",
            bleName = "fixture-ble",
            typeId = 1,
            version = 1,
            room = "2栋504"
        )
        assertTrue(roomOnly.bleRoomBound)
        assertFalse(roomOnly.configured)
        assertTrue(roomOnly.anyWaterConfigured)

        val signedIn = CampusUiState(campus = campus, water = roomOnly)
        assertEquals(WarmShowerAction.START, signedIn.warmShowerAction())
        assertTrue(signedIn.canStartShowerFromHome())

        // Even with allowsDebtShower enabled, lazy identity completion still requires campus login.
        val signedOutDebt = CampusUiState(campus = CampusConfig(), water = roomOnly, allowsDebtShower = true)
        assertEquals(WarmShowerAction.SIGN_IN, signedOutDebt.warmShowerAction())
        assertFalse(signedOutDebt.canStartShowerFromHome())

        val fullyConfigured = roomOnly.copy(studentId = "fixture-student")
        val signedOutConfiguredDebt = CampusUiState(campus = CampusConfig(), water = fullyConfigured, allowsDebtShower = true)
        assertEquals(WarmShowerAction.START, signedOutConfiguredDebt.warmShowerAction())
    }
}
