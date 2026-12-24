package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.ble.*
import com.beamjason.xiaorichang.core.WaterProfile
import com.beamjason.xiaorichang.net.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WaterNextUseTest {
    private val profile=WaterProfile("fixture","fixture","student","school","11223344","fixture",1,1)
    private val idle=byteArrayOf(0x55,0x11,0x22,0x33,0x44)+ByteArray(15)
    private val ack=byteArrayOf(0xAA.toByte())+ByteArray(8)
    private class Store:WaterSessionPersistence {
        var current:ShowerSession?=null;val history=mutableListOf<ShowerSession>();var failArchive=false;var failSave=false
        override fun load()=current
        override fun save(session:ShowerSession){check(!failSave);current=session}
        override fun archive(session:ShowerSession){check(!failArchive);if(session !in history)history+=session}
        override fun loadArchive()=history.toList()
    }
    private inner class Radio:WaterTransport {
        var identity=idle;val writes=mutableListOf<ByteArray>();var disconnects=0;var replies=mutableListOf<ByteArray>()
        override suspend fun connect(deviceName:String,expectedAddress:String?)="radio"
        override suspend fun connectVerified(deviceName:String,machineId:String,preferredAddress:String?,onProbe:(String)->Unit)=VerifiedWaterTarget("radio",identity)
        override suspend fun scanCandidates(name:String)=emptyList<BleCandidate>()
        override suspend fun exchange(bytes:ByteArray):ByteArray{writes+=bytes;return if(replies.isEmpty())ack else replies.removeAt(0)}
        override fun disconnect(){disconnects++}
    }
    private class Service(val store:Store):WaterService {
        var calls=0;var settlements=0;var rejected=false
        override suspend fun authorize(profile:WaterProfile,frame:ByteArray):WaterAuthorization {
            calls++;assertFalse(store.history.isEmpty());assertEquals(ShowerStage.AUTHORIZATION_PENDING,store.current?.stage)
            check(!rejected){"学校仍有未完成热水订单"}
            return WaterAuthorization(profile.machineId,ByteArray(15),"00112233")
        }
        override suspend fun settle(profile:WaterProfile,frame:ByteArray):WaterReceipt{settlements++;return WaterReceipt(1)}
    }
    @Test fun nextUsePreservesAllPendingStagesAndSurvivesRestart()=runBlocking {
        for(stage in ShowerStage.entries.filter{it!=ShowerStage.SETTLED}) {
            val s=Store();val r=Radio();val p=Service(s)
            val old=ShowerSession(stage,profile.machineId,"radio",authorizationId="AABBCCDD",stateReviewRequired=true,startedAt=123)
            s.current=old;val c=WaterController(r,p,s);c.startNext(profile)
            assertEquals(listOf(old),s.history);assertEquals(ShowerStage.ACTIVE,s.current?.stage)
            assertEquals(1,p.calls);assertEquals(0,p.settlements);assertEquals(listOf(15),r.writes.map{it.size})
            val reopened=WaterController(r,p,s);assertEquals(listOf(old),reopened.archivedSessions)
        }
    }
    @Test fun occupiedOrWrongDeviceDoesNotArchiveAuthorizeOrClose()=runBlocking {
        for(frame in listOf(byteArrayOf(0xA5.toByte()),byteArrayOf(0x55)+ByteArray(19))) {
            val s=Store();val r=Radio();val p=Service(s);val old=ShowerSession(ShowerStage.CLOSE_WRITE_PENDING,profile.machineId,"radio")
            s.current=old;r.identity=frame;val c=WaterController(r,p,s)
            assertTrue(runCatching{c.startNext(profile)}.isFailure)
            assertEquals(if(frame.contentEquals(byteArrayOf(0xA5.toByte())))old.copy(waitingForRelease=true)else old,s.current);assertTrue(s.history.isEmpty());assertEquals(0,p.calls);assertEquals(0,p.settlements);assertTrue(r.writes.isEmpty())
        }
    }
    @Test fun storageFailureCannotLosePreviousRecordOrSendAuthorization()=runBlocking {
        for(archiveFailure in listOf(true,false)) {
            val s=Store();val r=Radio();val p=Service(s);val old=ShowerSession(ShowerStage.SETTLEMENT_PENDING,profile.machineId,"radio")
            s.current=old;s.failArchive=archiveFailure;s.failSave=!archiveFailure;val c=WaterController(r,p,s)
            assertTrue(runCatching{c.startNext(profile)}.isFailure);assertTrue(c.blocked);assertEquals(old,s.current);assertEquals(0,p.calls)
            if(!archiveFailure)assertEquals(listOf(old),s.history)
        }
    }
    @Test fun schoolRejectionKeepsHistoryWithoutWritingAuthorization()=runBlocking {
        val s=Store();val r=Radio();val p=Service(s);val old=ShowerSession(ShowerStage.ACTIVE,profile.machineId,"radio")
        s.current=old;p.rejected=true;val c=WaterController(r,p,s)
        assertTrue(runCatching{c.startNext(profile)}.isFailure)
        assertEquals(listOf(old),s.history);assertEquals(ShowerStage.AUTHORIZATION_PENDING,s.current?.stage)
        assertTrue(r.writes.isEmpty());assertEquals(1,p.calls);assertEquals(0,p.settlements)
    }
    @Test fun laterUsersActiveReplyCannotRestoreOldOwnership()=runBlocking {
        val s=Store();val r=Radio();val p=Service(s)
        s.current=ShowerSession(ShowerStage.ACTIVE,profile.machineId,"radio",authorizationId="00112233",stateReviewRequired=true)
        val c=WaterController(r,p,s);r.replies+=byteArrayOf(0xA5.toByte())
        assertTrue(c.review(profile));assertTrue(c.session!!.stateReviewRequired)
        assertTrue(runCatching{c.finish(profile)}.isFailure);assertEquals(0,p.settlements);assertEquals(1,r.writes.size)
    }
    @Test fun busyWaitPersistsAndReviewDisconnects()=runBlocking {
        val s=Store();val r=Radio();val p=Service(s)
        s.current=ShowerSession(ShowerStage.ACTIVE,profile.machineId,"radio",authorizationId="00112233")
        r.identity=byteArrayOf(0xA5.toByte());val c=WaterController(r,p,s)
        assertTrue(runCatching{c.startNext(profile)}.isFailure);assertTrue(s.current!!.waitingForRelease)
        val reopened=WaterController(r,p,s);r.replies+=byteArrayOf(0xA5.toByte())
        assertTrue(reopened.review(profile));assertTrue(r.disconnects>=2)
        assertTrue(runCatching{reopened.finish(profile)}.isFailure);assertEquals(0,p.settlements)
        assertTrue(ShowerSession.read(s.current!!.json()).waitingForRelease)
    }
    @Test fun officialUnfinishedOrderHasDistinctMessage() {
        val failure=runCatching{WaterProvider.decodeResponse("""{"code":4060,"data":{}}""".toByteArray())}.exceptionOrNull()
        assertTrue(failure?.message?.contains("学校仍有未完成热水订单")==true)
        assertTrue(runCatching{WaterProvider.decodeResponse("""{"code":true,"data":{}}""".toByteArray())}.isFailure)
    }
    @Test fun manualSettleHandlesSelfClosedMeterSavedConsumptionAndRefusesActive()=runBlocking {
        // 1) Self-closed meter returns idle 0x55 frame -> persists consumption and settles
        val s1=Store();val r1=Radio();val p1=Service(s1)
        s1.current=ShowerSession(ShowerStage.ACTIVE,profile.machineId,"radio",authorizationId="00112233",stateReviewRequired=true)
        r1.replies+=idle
        val c1=WaterController(r1,p1,s1)
        val receipt1=c1.manualSettle(profile)
        assertEquals(1L,receipt1.payFen);assertEquals(ShowerStage.SETTLED,s1.current?.stage);assertFalse(s1.current!!.stateReviewRequired)
        assertEquals(1,p1.settlements);assertEquals(1,r1.writes.size)

        // 2) Active meter (0xA5) is refused without sending close or settle
        val s2=Store();val r2=Radio();val p2=Service(s2)
        s2.current=ShowerSession(ShowerStage.ACTIVE,profile.machineId,"radio",authorizationId="00112233",stateReviewRequired=true)
        r2.replies+=byteArrayOf(0xA5.toByte())
        val c2=WaterController(r2,p2,s2)
        assertTrue(runCatching{c2.manualSettle(profile)}.isFailure)
        assertEquals(0,p2.settlements);assertEquals(ShowerStage.ACTIVE,s2.current?.stage)

        // 3) Saved SETTLEMENT_PENDING consumption retries without touching Bluetooth
        val s3=Store();val r3=Radio();val p3=Service(s3)
        val encoded=java.util.Base64.getEncoder().encodeToString(idle)
        s3.current=ShowerSession(ShowerStage.SETTLEMENT_PENDING,profile.machineId,"radio",consumption=encoded)
        val c3=WaterController(r3,p3,s3)
        val receipt3=c3.manualSettle(profile)
        assertEquals(1L,receipt3.payFen);assertEquals(ShowerStage.SETTLED,s3.current?.stage)
        assertTrue(r3.writes.isEmpty());assertEquals(1,p3.settlements)

        // 4) markManuallyClosed archives old record and clears stuck lock without fabricating server settlement
        val s4=Store();val r4=Radio();val p4=Service(s4)
        val old=ShowerSession(ShowerStage.ACTIVE,profile.machineId,"radio",stateReviewRequired=true)
        s4.current=old
        val c4=WaterController(r4,p4,s4)
        assertTrue(c4.markManuallyClosed())
        assertEquals(listOf(old),s4.history);assertEquals(ShowerStage.SETTLED,s4.current?.stage);assertNull(s4.current?.payFen);assertTrue(s4.current!!.manuallyClosed)
        assertFalse(c4.markManuallyClosed())
    }
}
