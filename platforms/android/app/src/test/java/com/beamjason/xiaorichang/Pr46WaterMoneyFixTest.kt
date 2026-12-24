package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.ble.BleCandidate
import com.beamjason.xiaorichang.ble.ShowerSession
import com.beamjason.xiaorichang.ble.ShowerStage
import com.beamjason.xiaorichang.ble.VerifiedWaterTarget
import com.beamjason.xiaorichang.ble.WaterController
import com.beamjason.xiaorichang.ble.WaterSessionPersistence
import com.beamjason.xiaorichang.ble.WaterTransport
import com.beamjason.xiaorichang.core.AmmeterProtocol
import com.beamjason.xiaorichang.core.WaterProfile
import com.beamjason.xiaorichang.data.CampusUiState
import com.beamjason.xiaorichang.data.CloudWaterUiState
import com.beamjason.xiaorichang.data.CredentialStore
import com.beamjason.xiaorichang.data.RenewOutcome
import com.beamjason.xiaorichang.data.SchoolSessionRenewer
import com.beamjason.xiaorichang.data.ThemeLock
import com.beamjason.xiaorichang.data.WaterSettings
import com.beamjason.xiaorichang.data.exportPersonalWaterConfig
import com.beamjason.xiaorichang.data.mergePersonalWaterBackup
import com.beamjason.xiaorichang.net.CampusClient
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.CheckoutRecord
import com.beamjason.xiaorichang.net.CheckoutStage
import com.beamjason.xiaorichang.net.CloudWaterGateway
import com.beamjason.xiaorichang.net.CloudWaterStatus
import com.beamjason.xiaorichang.net.PortalClient
import com.beamjason.xiaorichang.net.PortalToken
import com.beamjason.xiaorichang.net.RawHttpResponse
import com.beamjason.xiaorichang.net.RawHttpTransport
import com.beamjason.xiaorichang.net.SchoolAccount
import com.beamjason.xiaorichang.net.WaterAuthorization
import com.beamjason.xiaorichang.net.WaterReceipt
import com.beamjason.xiaorichang.net.WaterService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Pr46WaterMoneyFixTest {
    private val profile = WaterProfile("fixture", "fixture", "student", "school", "11223344", "fixture", 1, 1)
    private val idle = byteArrayOf(0x55, 0x11, 0x22, 0x33, 0x44) + ByteArray(15)
    private val ack = byteArrayOf(0xAA.toByte()) + ByteArray(8)

    private class MemoryStore : WaterSessionPersistence {
        var current: ShowerSession? = null
        val history = mutableListOf<ShowerSession>()
        override fun load() = current
        override fun save(session: ShowerSession) { current = session }
        override fun archive(session: ShowerSession) { if (session !in history) history += session }
        override fun loadArchive() = history.toList()
    }

    private inner class FakeTransport : WaterTransport {
        var identity = idle
        val writes = mutableListOf<ByteArray>()
        val replies = mutableListOf<ByteArray>()
        var connects = 0
        override suspend fun connect(deviceName: String, expectedAddress: String?): String {
            connects++
            return "radio"
        }
        override suspend fun connectVerified(
            deviceName: String,
            machineId: String,
            preferredAddress: String?,
            onProbe: (String) -> Unit
        ) = VerifiedWaterTarget("radio", identity)
        override suspend fun scanCandidates(name: String) = emptyList<BleCandidate>()
        override suspend fun exchange(bytes: ByteArray): ByteArray {
            writes += bytes
            return if (replies.isEmpty()) ack else replies.removeAt(0)
        }
        override fun disconnect() {}
    }

    private class FakeService : WaterService {
        var settlements = 0
        override suspend fun authorize(profile: WaterProfile, frame: ByteArray) =
            WaterAuthorization(profile.machineId, ByteArray(15), "00112233")
        override suspend fun settle(profile: WaterProfile, frame: ByteArray): WaterReceipt {
            settlements++
            return WaterReceipt(250)
        }
    }

    private class MemoryCredentialStore : CredentialStore {
        private val map = linkedMapOf<String, ByteArray>()
        override fun get(name: String): ByteArray? = map[name]?.copyOf()
        override fun put(name: String, clearText: ByteArray) { map[name] = clearText.copyOf() }
        override fun remove(name: String) { map.remove(name) }
    }

    @Test
    fun markManuallyClosedBlocksNormalActiveShowerAndPersistsManuallyClosedFlag() = runBlocking {
        // 1) Unflagged normal ACTIVE shower cannot be manually dismissed
        val sActive = MemoryStore()
        val normalActive = ShowerSession(ShowerStage.ACTIVE, profile.machineId, "radio", authorizationId = "00112233")
        sActive.current = normalActive
        val cActive = WaterController(FakeTransport(), FakeService(), sActive)
        val blocked = runCatching { cActive.markManuallyClosed() }
        assertTrue(blocked.isFailure)
        assertEquals(normalActive, sActive.current)
        assertTrue(sActive.history.isEmpty())

        // 2) Flagged or non-ACTIVE unresolved session closes with manuallyClosed = true and archives old record
        val sFlagged = MemoryStore()
        val flagged = ShowerSession(ShowerStage.ACTIVE, profile.machineId, "radio", stateReviewRequired = true)
        sFlagged.current = flagged
        val cFlagged = WaterController(FakeTransport(), FakeService(), sFlagged)
        assertTrue(cFlagged.markManuallyClosed())
        val closed = sFlagged.current!!
        assertEquals(ShowerStage.SETTLED, closed.stage)
        assertNull(closed.payFen)
        assertTrue(closed.manuallyClosed)
        assertEquals(listOf(flagged), sFlagged.history)

        // JSON round-trip preserves manuallyClosed and legacy JSON defaults to false
        assertTrue(ShowerSession.read(closed.json()).manuallyClosed)
        val legacyJson = closed.json().apply { remove("manuallyClosed") }
        assertFalse(ShowerSession.read(legacyJson).manuallyClosed)

        // 3) No-op on already settled or null session returns false
        assertFalse(cFlagged.markManuallyClosed())
        val cEmpty = WaterController(FakeTransport(), FakeService(), MemoryStore())
        assertFalse(cEmpty.markManuallyClosed())
    }

    @Test
    fun manualSettleBlocksWaitingForReleaseOnBleReadButAllowsSavedConsumptionRetry() = runBlocking {
        // 1) waitingForRelease == true blocks BLE read in manualSettle
        val s1 = MemoryStore()
        val t1 = FakeTransport().apply { replies += idle }
        val p1 = FakeService()
        s1.current = ShowerSession(
            ShowerStage.ACTIVE,
            profile.machineId,
            "radio",
            authorizationId = "00112233",
            waitingForRelease = true
        )
        val c1 = WaterController(t1, p1, s1)
        val err = runCatching { c1.manualSettle(profile) }.exceptionOrNull()
        assertTrue(err is IllegalStateException)
        assertEquals(0, t1.connects)
        assertTrue(t1.writes.isEmpty())
        assertEquals(0, p1.settlements)

        // 2) Saved SETTLEMENT_PENDING consumption still retries without BLE even if waitingForRelease is true
        val s2 = MemoryStore()
        val t2 = FakeTransport()
        val p2 = FakeService()
        s2.current = ShowerSession(
            ShowerStage.SETTLEMENT_PENDING,
            profile.machineId,
            "radio",
            consumption = WaterController.encodeFrameBase64(idle),
            waitingForRelease = true
        )
        val c2 = WaterController(t2, p2, s2)
        val receipt = c2.manualSettle(profile)
        assertEquals(250L, receipt.payFen)
        assertEquals(0, t2.connects)
        assertEquals(1, p2.settlements)
        assertEquals(ShowerStage.SETTLED, s2.current?.stage)
        assertFalse(s2.current!!.manuallyClosed)

        // 3) 0xA5 reply gives stage-accurate error without telling user to tap 「结束并结算」
        val s3 = MemoryStore()
        val t3 = FakeTransport().apply { replies += byteArrayOf(0xA5.toByte()) }
        val p3 = FakeService()
        s3.current = ShowerSession(ShowerStage.CLOSE_WRITE_PENDING, profile.machineId, "radio")
        val c3 = WaterController(t3, p3, s3)
        val activeErr = runCatching { c3.manualSettle(profile) }.exceptionOrNull()
        assertTrue(activeErr?.message?.contains("水控当前仍在使用中") == true)
        assertFalse(activeErr?.message?.contains("结束并结算") == true)
        assertEquals(0, p3.settlements)
    }

    @Test
    fun decodeFrameBase64EnforcesStrictPaddingAndRoundTrips() {
        for (len in listOf(1, 2, 3, 4, 20)) {
            val raw = ByteArray(len) { (it * 37 + 11).toByte() }
            val encoded = WaterController.encodeFrameBase64(raw)
            assertArrayEquals(raw, WaterController.decodeFrameBase64(encoded))
        }
        val malformed = listOf("", "AAA", "AA=A", "AA==AAAA", "AAA=AAAA", "=AAA", "A=AA", "====")
        for (bad in malformed) {
            assertTrue("Expected failure for '$bad'", runCatching { WaterController.decodeFrameBase64(bad) }.isFailure)
        }
    }

    @Test
    fun themeLockEvaluatesCloudWaterActiveAndUiStateCloudFlags() {
        val settled = ShowerSession(ShowerStage.SETTLED, "m1", "aa:bb")
        val doneOrder = CheckoutRecord("u1", "d1", 1, "标准洗", 300, stage = CheckoutStage.COMPLETED)
        val openOrder = CheckoutRecord("u1", "d1", 1, "标准洗", 300, stage = CheckoutStage.CREATED)

        assertNull(ThemeLock.evaluate(settled, doneOrder, cloudWaterActive = false))
        assertEquals(ThemeLock.SHOWER, ThemeLock.evaluate(settled, doneOrder, cloudWaterActive = true))
        assertEquals(ThemeLock.SHOWER, ThemeLock.evaluate(null, null, cloudWaterActive = true))
        assertEquals(ThemeLock.SHOWER_AND_LAUNDRY, ThemeLock.evaluate(settled, openOrder, cloudWaterActive = true))

        val cloudWater = WaterSettings(cloudGateway = CloudWaterGateway.GD.code, cloudDeviceCode = "M001")
        val unconfirmed = CampusUiState(water = cloudWater, cloudWater = CloudWaterUiState(statusUnconfirmed = true))
        assertTrue(unconfirmed.cloudWaterNeedsCheck)
        assertTrue(unconfirmed.activeCloudWater)

        val restoredClock = CampusUiState(water = cloudWater, cloudWater = CloudWaterUiState(startedAt = 1234L, status = null))
        assertTrue(restoredClock.cloudWaterNeedsCheck)
        assertTrue(restoredClock.activeCloudWater)

        val confirmedUsing = CampusUiState(water = cloudWater, cloudWater = CloudWaterUiState(status = CloudWaterStatus.BUSY))
        assertFalse(confirmedUsing.cloudWaterNeedsCheck)
        assertTrue(confirmedUsing.activeCloudWater)

        val clearedAfterManualConfirm = CampusUiState(
            water = cloudWater,
            cloudWater = CloudWaterUiState(status = null, statusUnconfirmed = false, startedAt = null, lastCheckedAt = 0L)
        )
        assertFalse(clearedAfterManualConfirm.cloudWaterNeedsCheck)
        assertFalse(clearedAfterManualConfirm.activeCloudWater)
    }

    @Test
    fun bleMeterNamePreservedAcrossTicketExchangeAndRenewalAndPauseSavedAccountWorks() = runTest {
        val prev = CampusConfig(
            syscustid = "sys_1",
            token = "tok_old",
            areaCode = "450010",
            custid = "cust_1",
            cardUnionId = "union_1",
            dorm = "12栋304",
            buildingId = AmmeterProtocol.BLE_BUILDING_ID,
            meterId = "AA:BB:CC:DD:EE:FF",
            bleMeterName = "12304"
        )
        val sameCardClient = CampusClient { path, _ ->
            if (path.startsWith("/ykt-mini/verify/csalogintoken/")) {
                JSONObject().put("isbind", 1).put("syscustid", "sys_1").put("token", "tok_new")
            } else {
                JSONArray().put(JSONObject().put("custid", "cust_1").put("custunionid", "union_1").put("syscustid", "sys_1"))
            }
        }
        val renewedSame = sameCardClient.exchangeTicket("ST-1", "450010", previous = prev)
        assertEquals("12304", renewedSame.bleMeterName)
        assertEquals(AmmeterProtocol.BLE_BUILDING_ID, renewedSame.buildingId)

        val differentCardClient = CampusClient { path, _ ->
            if (path.startsWith("/ykt-mini/verify/csalogintoken/")) {
                JSONObject().put("isbind", 1).put("syscustid", "sys_2").put("token", "tok_2")
            } else {
                JSONArray().put(JSONObject().put("custid", "cust_2").put("custunionid", "union_2").put("syscustid", "sys_2"))
            }
        }
        val otherCard = differentCardClient.exchangeTicket("ST-2", "450010", previous = prev)
        assertEquals("", otherCard.bleMeterName)
        assertEquals("", otherCard.buildingId)

        // SchoolSessionRenewer preserves bleMeterName on renewal and supports pauseSavedAccount
        val now = 1_700_000_000_000L
        val store = MemoryCredentialStore()
        store.put(
            SchoolSessionRenewer.KEY_ACCOUNT,
            SchoolAccount("20240001", password = "pw", paused = false, unansweredAtMs = now).json().toString().toByteArray()
        )
        store.put(
            SchoolSessionRenewer.KEY_PORTAL_TOKEN,
            PortalToken("tok", expiresAtMs = now + 3_600_000L).json().toString().toByteArray()
        )
        val portal = PortalClient(RawHttpTransport {
            RawHttpResponse(200, emptyMap(), """{"code":0,"data":{"pcUrl":"https://ecykt.gdbtu.edu.cn/ykt-view/?ticket=ST-9&areacode=450010"}}""".toByteArray())
        })
        val renewer = SchoolSessionRenewer(store, portalClient = portal, campusClient = sameCardClient, nowMs = { now })
        var current = prev
        val outcome = renewer.renewSession(prev, { current }) { current = it }
        assertTrue(outcome is RenewOutcome.Renewed)
        assertEquals("12304", current.bleMeterName)

        // pauseSavedAccount ignores mismatched expectedAccount and pauses matching account
        val untouched = renewer.pauseSavedAccount(expectedAccount = "99999999")
        assertFalse(untouched!!.paused)
        val paused = renewer.pauseSavedAccount(expectedAccount = "20240001")
        assertTrue(paused!!.paused)
        assertNull(paused.unansweredAtMs)
        assertTrue(renewer.savedAccount()!!.paused)
    }

    @Test
    fun personalWaterBackupOmitsPlatformSecretsAndRoundTripsWithBundledPlatform() {
        val platform = WaterSettings(
            secret = "private-platform-secret",
            sid = "private-platform-sid",
            bleName = "fixture-ble",
            typeId = 1,
            version = 1
        )
        val full = platform.copy(
            studentId = "fixture-student",
            schoolId = "fixture-school",
            machineId = "aabbccdd",
            address = "AA:BB:CC:DD:EE:FF",
            serverMac = "11:22:33:44:55:66",
            room = "2栋504",
            cloudGateway = CloudWaterGateway.GD.code,
            cloudDeviceCode = "M001",
            cloudDeviceName = "测试水表"
        )

        val exportedText = exportPersonalWaterConfig(full)
        assertFalse(exportedText.contains("private-platform-secret"))
        assertFalse(exportedText.contains("private-platform-sid"))
        assertFalse(exportedText.contains("AA:BB:CC:DD:EE:FF"))
        assertFalse(exportedText.contains("11:22:33:44:55:66"))
        assertFalse(exportedText.contains("M001"))

        val waterObj = JSONObject(exportedText).getJSONObject("water")
        assertEquals("fixture-student", waterObj.getString("studentId"))
        assertEquals("fixture-school", waterObj.getString("schoolId"))
        assertEquals("AABBCCDD", waterObj.getString("machineId"))
        assertEquals("2栋504", waterObj.getString("room"))
        assertFalse(waterObj.has("secret"))
        assertFalse(waterObj.has("sid"))

        val parsed = WaterSettings.read(waterObj)
        assertFalse(parsed.hasPlatform)
        val restored = mergePersonalWaterBackup(parsed, platform)
        assertTrue(restored.configured)
        assertEquals("private-platform-secret", restored.secret)
        assertEquals("private-platform-sid", restored.sid)
        assertEquals("fixture-student", restored.studentId)
        assertEquals("AABBCCDD", restored.machineId)
        assertEquals("2栋504", restored.room)
        assertNull(restored.address)

        // Incomplete room-only binding cannot be exported as a personal backup.
        val roomOnly = platform.copy(studentId = "", schoolId = "fixture-school", machineId = "AABBCCDD", room = "2栋504")
        assertTrue(roomOnly.bleRoomBound)
        assertFalse(roomOnly.configured)
        assertTrue(runCatching { exportPersonalWaterConfig(roomOnly) }.isFailure)

        // Legacy access session is neither bleRoomBound nor exportable.
        val accessSession = com.beamjason.xiaorichang.net.WaterAccessSession(
            token = "A".repeat(43),
            campusOwner = "owner",
            expiresAt = System.currentTimeMillis() + 3_600_000L,
            studentId = "fixture-student",
            schoolId = "fixture-school",
            bleName = "fixture-ble",
            typeId = 1,
            version = 1
        )
        val legacyAccess = WaterSettings(
            bleName = "fixture-ble",
            typeId = 1,
            version = 1,
            studentId = "fixture-student",
            schoolId = "fixture-school",
            machineId = "AABBCCDD",
            access = accessSession
        )
        assertFalse(legacyAccess.bleRoomBound)
        assertTrue(runCatching { exportPersonalWaterConfig(legacyAccess) }.isFailure)
    }
}
