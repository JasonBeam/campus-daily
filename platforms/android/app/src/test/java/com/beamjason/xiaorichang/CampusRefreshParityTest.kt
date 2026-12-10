package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.CampusRefreshSchedule
import com.beamjason.xiaorichang.net.CampusClient
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.applyVerifiedShowerCustId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CampusRefreshParityTest {
    private val config=CampusConfig("fixture-user","fixture-token","fixture-school","fixture-card",buildingId="fixture-building")
    @Test fun failuresAndCancellationDoNotConsumeTheRefreshInterval() {
        var time=10L;val schedule=CampusRefreshSchedule{time}
        assertTrue(schedule.due("card"));assertTrue(schedule.due("card"))
        schedule.succeeded("card");assertFalse(schedule.due("card"));assertTrue(schedule.due("card",true))
        assertTrue(schedule.due("power"));assertTrue(schedule.due("other-card"))
        time+=300_000;assertTrue(schedule.due("card"))
        schedule.succeeded("card");time=0;assertTrue(schedule.due("card"))
        schedule.clear();assertTrue(schedule.due("card"))
    }
    @Test fun cancelledSchoolLoginDoesNotFallBackToAnotherRequest()=runBlocking {
        val paths=mutableListOf<String>()
        val api=CampusClient{path,_->paths+=path;throw CancellationException("fixture cancellation")}
        try{api.balance(config);fail("must propagate cancellation")}catch(_:CancellationException){}
        assertEquals(listOf("/ykt-mini/api/customer/loginBySysId"),paths)
    }
    @Test fun normalBalanceReadStillUsesSavedAccount()=runBlocking {
        val paths=mutableListOf<String>()
        val api=CampusClient{path,body->
            paths+=path;assertEquals(config.token,body.getString("acc_token"))
            if(path.endsWith("loginBySysId"))JSONObject().put("syscustid",config.syscustid) else "12.34"
        }
        assertEquals("12.34",api.balance(config))
        assertEquals(2,paths.size)
    }
    @Test fun showerBalanceChecksSessionAndBalanceTogetherWithoutHomeRefresh()=runBlocking {
        val paths=Collections.synchronizedList(mutableListOf<String>())
        val bothStarted=CountDownLatch(2)
        val api=CampusClient{path,body->
            paths+=path;bothStarted.countDown()
            assertTrue("session and balance reads start together",bothStarted.await(2,TimeUnit.SECONDS))
            when {
                path.endsWith("getSysBindCustInfo") -> JSONArray().put(JSONObject()
                    .put("custid",config.custid).put("syscustid",config.syscustid))
                path.endsWith("getUserBalance") -> "12.34"
                else -> fail("unexpected home refresh request: $path")
            }
        }
        assertEquals("12.34",api.showerBalance(config))
        assertEquals(2,paths.size)
        assertFalse(paths.any { it.endsWith("loginBySysId") || it.endsWith("getRecordList") })
    }
    @Test fun showerBalanceDoesNotAcceptAnotherSingleCard()=runBlocking {
        val api=CampusClient{path,_->
            when {
                path.endsWith("getSysBindCustInfo") -> JSONArray().put(JSONObject()
                    .put("custid","another-card").put("syscustid",config.syscustid))
                path.endsWith("getUserBalance") -> "12.34"
                else -> fail("unexpected home refresh request: $path")
            }
        }
        val failure=runCatching { api.showerBalance(config) }.exceptionOrNull()
        assertEquals("校园卡已变化，请重新登录并核对后再开始洗澡",failure?.message)
    }
    @Test fun showerBalanceAcceptsRotatedCustIdWhenStableUnionIdMatches()=runBlocking {
        val withUnion=config.copy(cardUnionId="union-1")
        val api=CampusClient{path,_->
            when {
                path.endsWith("getSysBindCustInfo") -> JSONArray().put(JSONObject()
                    .put("custid","rotated-custid-ciphertext").put("custunionid","union-1"))
                path.endsWith("getUserBalance") -> "12.34"
                else -> fail("unexpected request: $path")
            }
        }
        assertEquals("12.34",api.showerBalance(withUnion))
    }
    @Test fun showerBalanceRetriesBalanceWithFreshCustIdWhenOldCiphertextFails()=runBlocking {
        val withUnion=config.copy(cardUnionId="union-1")
        val seenCustIds=Collections.synchronizedList(mutableListOf<String>())
        val api=CampusClient{path,body->
            when {
                path.endsWith("getSysBindCustInfo") -> JSONArray().put(JSONObject()
                    .put("custid","rotated-custid-2").put("custunionid","union-1"))
                path.endsWith("getUserBalance") -> {
                    val id=body.getString("custid"); seenCustIds+=id
                    if(id=="rotated-custid-2") "1.83" else error("stale custid")
                }
                else -> fail("unexpected request: $path")
            }
        }
        assertEquals("1.83",api.showerBalance(withUnion))
        assertEquals(listOf(config.custid,"rotated-custid-2"),seenCustIds)
    }
    @Test fun showerBalanceRejectsDifferentUnionId()=runBlocking {
        val withUnion=config.copy(cardUnionId="union-1")
        val api=CampusClient{path,_->
            when {
                path.endsWith("getSysBindCustInfo") -> JSONArray().put(JSONObject()
                    .put("custid",config.custid).put("custunionid","union-other"))
                path.endsWith("getUserBalance") -> "12.34"
                else -> fail("unexpected request: $path")
            }
        }
        val failure=runCatching { api.showerBalance(withUnion) }.exceptionOrNull()
        assertEquals("校园卡已变化，请重新登录并核对后再开始洗澡",failure?.message)
    }
    @Test fun consecutiveShowerBalanceReadsReuseVerifiedFreshCustIdWithoutSecondRetry()=runBlocking {
        val started=config.copy(cardUnionId="union-1")
        val seenCustIds=Collections.synchronizedList(mutableListOf<String>())
        val api=CampusClient{path,body->
            when {
                path.endsWith("getSysBindCustInfo") -> JSONArray().put(JSONObject()
                    .put("custid","rotated-custid-2").put("custunionid","union-1"))
                path.endsWith("getUserBalance") -> {
                    val id=body.getString("custid"); seenCustIds+=id
                    if(id=="rotated-custid-2") "1.83" else error("stale custid")
                }
                else -> fail("unexpected request: $path")
            }
        }
        val first=api.showerBalanceRead(started)
        assertEquals("1.83",first.balance)
        assertEquals("rotated-custid-2",first.freshCustId)
        val updated=applyVerifiedShowerCustId(started,started,first.freshCustId)
        assertEquals("rotated-custid-2",updated.custid)
        seenCustIds.clear()
        val second=api.showerBalanceRead(updated)
        assertEquals("1.83",second.balance)
        assertNull(second.freshCustId)
        assertEquals(listOf("rotated-custid-2"),seenCustIds)
    }
    @Test fun accountChangeRejectsStaleShowerBalanceAndFreshCustIdWriteBack() {
        val started=config.copy(cardUnionId="union-1")
        for(changed in listOf(
            started.copy(token="new-token"),
            started.copy(syscustid="other-owner"),
            started.copy(cardUnionId="union-2")
        )) {
            val err=runCatching { applyVerifiedShowerCustId(changed,started,"rotated-custid-2") }.exceptionOrNull()
            assertEquals("学校账号已变化，请重新核对后再开始洗澡",err?.message)
        }
    }
    @Test fun legacySessionWithoutCardUnionIdAndBalanceErrorBoundariesFailClosed()=runBlocking {
        val legacyExactApi=CampusClient{path,_->
            when {
                path.endsWith("getSysBindCustInfo") -> JSONArray().put(JSONObject()
                    .put("custid",config.custid).put("custunionid","union-1"))
                path.endsWith("getUserBalance") -> "5.00"
                else -> fail("unexpected request: $path")
            }
        }
        val legacyRead=legacyExactApi.showerBalanceRead(config)
        assertEquals("5.00",legacyRead.balance)
        assertNull(legacyRead.freshCustId)

        val malformedApi=CampusClient{path,_->
            when {
                path.endsWith("getSysBindCustInfo") -> JSONArray().put(JSONObject()
                    .put("custid",config.custid).put("custunionid","union-1"))
                path.endsWith("getUserBalance") -> "N/A"
                else -> fail("unexpected request: $path")
            }
        }
        assertTrue(runCatching { malformedApi.showerBalanceRead(config.copy(cardUnionId="union-1")) }.isFailure)

        val networkFailApi=CampusClient{path,_->
            when {
                path.endsWith("getSysBindCustInfo") -> JSONArray().put(JSONObject()
                    .put("custid",config.custid).put("custunionid","union-1"))
                path.endsWith("getUserBalance") -> error("校园服务暂时无法连接")
                else -> fail("unexpected request: $path")
            }
        }
        assertEquals("校园服务暂时无法连接",runCatching { networkFailApi.showerBalanceRead(config.copy(cardUnionId="union-1")) }.exceptionOrNull()?.message)
    }
}
