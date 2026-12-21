package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.PendingCloudWaterStatus
import com.beamjason.xiaorichang.data.WaterSettings
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.CampusServiceRejectedException
import com.beamjason.xiaorichang.net.CampusSessionExpiredException
import com.beamjason.xiaorichang.net.CloudWaterBilling
import com.beamjason.xiaorichang.net.CloudWaterClient
import com.beamjason.xiaorichang.net.CloudWaterGateway
import com.beamjason.xiaorichang.net.CloudWaterProtocol
import com.beamjason.xiaorichang.net.CloudWaterStatus
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CloudWaterClientTest {
    private val sampleConfig = CampusConfig(
        syscustid = "SYS_TEST_01",
        token = "TOK_TEST_01",
        areaCode = "450010",
        custid = "CUST_TEST_01",
        timestamp = "1700000000"
    )

    @Test
    fun extractDeviceCodeStripsCliImPrefixAndRejectsControlChars() {
        assertEquals("DEV_A01", CloudWaterProtocol.extractDeviceCode("  https://cli.imDEV_A01  "))
        assertEquals("/DEV_A02", CloudWaterProtocol.extractDeviceCode("http://cli.im/DEV_A02"))
        assertEquals("DEV_A03", CloudWaterProtocol.extractDeviceCode("DEV_A03"))
        try {
            CloudWaterProtocol.extractDeviceCode("   ")
            fail("expected blank code to fail")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            CloudWaterProtocol.extractDeviceCode("DEV\n01")
            fail("expected control char to fail")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun queryBindingParsesBoundAndUnboundResponses() = runBlocking {
        val boundClient = CloudWaterClient(requester = { path, body, _ ->
            assertEquals("/ykt-mini/api/water/getCustDevBind", path)
            assertEquals("SYS_TEST_01", body.getString("syscustid"))
            assertEquals("CUST_TEST_01", body.getString("custid"))
            JSONObject()
                .put("code", 0)
                .put("data", JSONObject().put("isbind", "1").put("gateway", "4").put("devno", "DEV_GD_01"))
        })
        val binding = boundClient.queryBinding(sampleConfig)
        assertTrue(binding.bound)
        assertEquals(CloudWaterGateway.GD, binding.gateway)
        assertEquals("DEV_GD_01", binding.deviceCode)

        val unboundClient = CloudWaterClient(requester = { _, _, _ ->
            JSONObject().put("code", 0).put("data", JSONObject().put("isbind", "0"))
        })
        assertFalse(unboundClient.queryBinding(sampleConfig).bound)
    }

    @Test
    fun bindAndCheckFollowsServerGatewayRedirect() = runBlocking {
        val calls = mutableListOf<String>()
        val client = CloudWaterClient(requester = { path, body, _ ->
            calls += "$path:${body.optString("gateway")}:${body.optString("devno")}:${body.optString("device_code")}"
            when (path) {
                "/ykt-mini/api/water/bindDev" -> {
                    if (body.getString("gateway") == "4") {
                        JSONObject().put("code", 0).put("data", 2)
                    } else {
                        JSONObject().put("code", 0).put("data", 2)
                    }
                }
                "/ykt-mini/api/water/kaswater/check" -> JSONObject()
                    .put("code", 0)
                    .put(
                        "data",
                        JSONObject()
                            .put("device_code", "DEV_KBS_09")
                            .put("devname", "浴室A")
                            .put("device_status", "free")
                    )
                else -> error("unexpected path $path")
            }
        })
        val outcome = client.bindAndCheck(sampleConfig, "https://cli.imDEV_KBS_09")
        assertEquals(CloudWaterGateway.KBSA, outcome.gateway)
        assertEquals("DEV_KBS_09", outcome.deviceCode)
        assertEquals("浴室A", outcome.deviceName)
        assertEquals(CloudWaterStatus.FREE, outcome.status)
        assertTrue(calls.any { it.startsWith("/ykt-mini/api/water/kaswater/check") })
    }

    @Test
    fun checkBillingHandlesWeChatAutoDebitStatesAndCampusFreeze() = runBlocking {
        // Signed & no unpaid orders
        val readyClient = CloudWaterClient(requester = { path, _, _ ->
            when (path) {
                "/ykt-mini/api/water/gdwater/getWaterMoney" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("freeze", -1).put("busicode", "WATER_01"))
                "/ykt-mini/api/sign/wxschoolsign/getstatus" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("isSign", 1))
                "/ykt-mini/api/sign/wxschoolsign/errOrder" ->
                    JSONObject().put("code", 0).put("data", JSONArray())
                else -> error("unexpected $path")
            }
        })
        val ready = readyClient.checkBilling(sampleConfig, CloudWaterGateway.GD) as CloudWaterBilling.WeChatAutoDebit
        assertTrue(ready.ready)
        assertEquals("WATER_01", ready.busicode)

        // Signed with 1 unpaid failed debit order
        val unpaidClient = CloudWaterClient(requester = { path, _, _ ->
            when (path) {
                "/ykt-mini/api/water/gdwater/getWaterMoney" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("freeze", -1).put("busicode", "WATER_01"))
                "/ykt-mini/api/sign/wxschoolsign/getstatus" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("isSign", 1))
                "/ykt-mini/api/sign/wxschoolsign/errOrder" ->
                    JSONObject().put("code", 0).put("data", JSONArray().put(JSONObject().put("orderid", "E1")))
                else -> error("unexpected $path")
            }
        })
        val unpaid = unpaidClient.checkBilling(sampleConfig, CloudWaterGateway.GD) as CloudWaterBilling.WeChatAutoDebit
        assertTrue(unpaid.signed)
        assertEquals(1, unpaid.unpaidOrderCount)
        assertFalse(unpaid.ready)

        // Campus card balance freeze mode
        val balanceClient = CloudWaterClient(requester = { path, _, _ ->
            when (path) {
                "/ykt-mini/api/water/kaswater/getWaterMoney" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("freeze", 5.0).put("busicode", "WATER_02"))
                "/ykt-mini/scanpay/getUserBalance" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("balance", "12.50"))
                else -> error("unexpected $path")
            }
        })
        val bal = balanceClient.checkBilling(sampleConfig, CloudWaterGateway.KBSA) as CloudWaterBilling.CampusBalance
        assertTrue(bal.sufficient)
        assertEquals("12.50", bal.balanceYuan)
    }

    @Test
    fun gdWaterOpenAndClosePollUntilTargetWorkstate() = runBlocking {
        var checkCount = 0
        val client = CloudWaterClient(
            requester = { path, _, _ ->
                when (path) {
                    "/ykt-mini/api/water/gdwater/open" -> JSONObject().put("code", 0).put("data", "ok")
                    "/ykt-mini/api/water/gdwater/close" -> JSONObject().put("code", 0).put("data", "ok")
                    "/ykt-mini/api/water/gdwater/check" -> {
                        checkCount += 1
                        val work = when (checkCount) {
                            1 -> "0" // first poll after open still free
                            2 -> "1" // second poll confirms busy
                            3 -> "1" // immediate check after close still busy
                            else -> "0" // next poll confirms free
                        }
                        JSONObject().put(
                            "code",
                            0
                        ).put(
                            "data",
                            JSONObject()
                                .put("imei", "GD_MTR_01")
                                .put("devname", "热水表1")
                                .put("onlinestate", "1")
                                .put("workstate", work)
                        )
                    }
                    else -> error("unexpected $path")
                }
            },
            sleeper = {}
        )
        val opened = client.openWater(sampleConfig, CloudWaterGateway.GD, "GD_MTR_01")
        assertEquals(CloudWaterStatus.BUSY, opened.status)
        val closed = client.closeWater(sampleConfig, CloudWaterGateway.GD, "GD_MTR_01")
        assertEquals(CloudWaterStatus.FREE, closed.status)
    }

    @Test
    fun kbsaOpenRetriesUntilBusy() = runBlocking {
        var openCalls = 0
        var checkCalls = 0
        val client = CloudWaterClient(
            requester = { path, _, _ ->
                when (path) {
                    "/ykt-mini/api/water/kaswater/open" -> {
                        openCalls += 1
                        JSONObject().put("code", 0).put("data", "ok")
                    }
                    "/ykt-mini/api/water/kaswater/check" -> {
                        checkCalls += 1
                        JSONObject().put(
                            "code",
                            0
                        ).put(
                            "data",
                            JSONObject()
                                .put("device_code", "KBS_01")
                                .put("device_status", if (checkCalls < 2) "free" else "busy")
                        )
                    }
                    else -> error("unexpected $path")
                }
            },
            sleeper = {}
        )
        val opened = client.openWater(sampleConfig, CloudWaterGateway.KBSA, "KBS_01")
        assertEquals(CloudWaterStatus.BUSY, opened.status)
        assertEquals(2, openCalls)
    }

    @Test
    fun devPlatOpenAndCloseSendRecycleFlagAndReadTimeFirst() = runBlocking {
        val sequence = mutableListOf<String>()
        var openAttempt = 0
        var readTimeAttempt = 0
        var closeAttempt = 0
        val client = CloudWaterClient(
            requester = { path, body, _ ->
                sequence += "$path:r=${body.optInt("recycle", 0)}"
                when (path) {
                    "/ykt-mini/api/water/devplat/bd/open" -> {
                        openAttempt += 1
                        JSONObject().put("code", 0).put("data", JSONObject().put("searchState", if (openAttempt == 1) 1 else 2))
                    }
                    "/ykt-mini/api/water/devplat/bd/readTime" -> {
                        readTimeAttempt += 1
                        JSONObject().put("code", 0).put("data", JSONObject().put("searchState", if (readTimeAttempt == 1) 1 else 2))
                    }
                    "/ykt-mini/api/water/devplat/bd/close" -> {
                        closeAttempt += 1
                        JSONObject().put("code", 0).put("data", JSONObject().put("searchState", if (closeAttempt == 1) 1 else 2))
                    }
                    else -> error("unexpected $path")
                }
            },
            sleeper = {}
        )
        val opened = client.openWater(sampleConfig, CloudWaterGateway.DEVPLAT, "DP_01")
        assertEquals(CloudWaterStatus.BUSY, opened.status)
        val closed = client.closeWater(sampleConfig, CloudWaterGateway.DEVPLAT, "DP_01")
        assertEquals(CloudWaterStatus.FREE, closed.status)
        assertEquals(
            listOf(
                "/ykt-mini/api/water/devplat/bd/open:r=0",
                "/ykt-mini/api/water/devplat/bd/open:r=1",
                "/ykt-mini/api/water/devplat/bd/readTime:r=0",
                "/ykt-mini/api/water/devplat/bd/readTime:r=1",
                "/ykt-mini/api/water/devplat/bd/close:r=0",
                "/ykt-mini/api/water/devplat/bd/close:r=1"
            ),
            sequence
        )
    }

    @Test
    fun sessionExpiryDuringGdConfirmationRenewsAndOnlyReadsStatus() = runBlocking {
        for (close in listOf(false, true)) {
            val command = if (close) "close" else "open"
            val expected = if (close) CloudWaterStatus.FREE else CloudWaterStatus.BUSY
            val calls = mutableListOf<Pair<String, String>>()
            val client = CloudWaterClient(
                requester = { path, body, _ ->
                    val endpoint = path.substringAfterLast('/')
                    val token = body.getString("acc_token")
                    calls += endpoint to token
                    when {
                        endpoint == command -> JSONObject().put("code", 0)
                        endpoint == "check" && token == sampleConfig.token -> JSONObject().put("code", -1)
                        endpoint == "check" -> JSONObject().put("code", 0).put(
                            "data",
                            JSONObject().put("onlinestate", "1").put("workstate", if (close) "0" else "1")
                        )
                        else -> error("Unexpected endpoint: $endpoint")
                    }
                },
                sleeper = {}
            )

            val result = client.operateWithSessionRecovery(
                sampleConfig, CloudWaterGateway.GD, "GD_TEST", close, onProgress = {}
            ) { sampleConfig.copy(token = "RENEWED_TEST") }

            assertEquals(expected, result.status)
            assertEquals(
                listOf(command to sampleConfig.token, "check" to sampleConfig.token, "check" to "RENEWED_TEST"),
                calls
            )
        }
    }

    @Test
    fun sessionExpiryDuringDevPlatClosePollDoesNotRestartSettlement() = runBlocking {
        val calls = mutableListOf<Pair<String, Int>>()
        val client = CloudWaterClient(
            requester = { path, body, _ ->
                val endpoint = path.substringAfterLast('/')
                val recycle = body.optInt("recycle")
                calls += endpoint to recycle
                when (endpoint) {
                    "readTime" -> JSONObject().put("code", 0).put("data", JSONObject().put("searchState", 2))
                    "close" -> if (recycle == 0) {
                        JSONObject().put("code", 0).put("data", JSONObject().put("searchState", 1))
                    } else {
                        JSONObject().put("code", -1)
                    }
                    "getstatus" -> {
                        assertEquals("RENEWED_TEST", body.getString("acc_token"))
                        JSONObject().put("code", 0).put("data", 2)
                    }
                    else -> error("Unexpected endpoint: $endpoint")
                }
            },
            sleeper = {}
        )

        val result = client.operateWithSessionRecovery(
            sampleConfig, CloudWaterGateway.DEVPLAT, "DP_TEST", close = true, onProgress = {}
        ) { sampleConfig.copy(token = "RENEWED_TEST") }

        assertEquals(CloudWaterStatus.BUSY, result.status)
        assertEquals(listOf("readTime" to 0, "close" to 0, "close" to 1, "getstatus" to 0), calls)
    }

    @Test
    fun failedRenewalDoesNotReissueCommand() = runBlocking {
        val calls = mutableListOf<String>()
        val client = CloudWaterClient(
            requester = { path, _, _ ->
                calls += path.substringAfterLast('/')
                JSONObject().put("code", -1)
            }
        )

        try {
            client.operateWithSessionRecovery(
                sampleConfig, CloudWaterGateway.KBSA, "KBS_TEST", close = false, onProgress = {}
            ) { throw it }
            fail("Expected CampusSessionExpiredException")
        } catch (_: CampusSessionExpiredException) {
            assertEquals(listOf("open"), calls)
        }
    }

    @Test
    fun sessionExpiryCodeMinusOneThrowsSessionExpiredException() = runBlocking {
        val client = CloudWaterClient(requester = { _, _, _ ->
            JSONObject().put("code", -1).put("msg", "token expired")
        })
        try {
            client.queryBinding(sampleConfig)
            fail("expected CampusSessionExpiredException")
        } catch (_: CampusSessionExpiredException) {
            // expected
        }
    }

    @Test
    fun nonZeroEnvelopeOnErrOrderAndDevPlatStatusRejectsInsteadOfSilentSuccess() = runBlocking {
        val errOrderRejected = CloudWaterClient(requester = { path, _, _ ->
            when (path) {
                "/ykt-mini/api/water/gdwater/getWaterMoney" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("freeze", -1).put("busicode", "WATER_01"))
                "/ykt-mini/api/sign/wxschoolsign/getstatus" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("isSign", 1))
                "/ykt-mini/api/sign/wxschoolsign/errOrder" ->
                    JSONObject().put("code", 1).put("msg", "代扣账单服务繁忙")
                else -> error("unexpected $path")
            }
        })
        try {
            errOrderRejected.checkBilling(sampleConfig, CloudWaterGateway.GD)
            fail("expected CampusServiceRejectedException on errOrder failure")
        } catch (e: CampusServiceRejectedException) {
            assertEquals("代扣账单服务繁忙", e.message)
        }

        val devPlatRejected = CloudWaterClient(requester = { _, _, _ ->
            JSONObject().put("code", 1).put("msg", "设备编号不存在")
        })
        try {
            devPlatRejected.checkStatus(sampleConfig, CloudWaterGateway.DEVPLAT, "DP_BAD")
            fail("expected CampusServiceRejectedException on devplat/getstatus failure")
        } catch (e: CampusServiceRejectedException) {
            assertEquals("设备编号不存在", e.message)
        }
    }

    @Test
    fun waterSettingsPersistsCloudWaterFieldsCleanly() {
        val saved = WaterSettings(
            cloudGateway = "4",
            cloudDeviceCode = "DEV_GD_99",
            cloudDeviceName = "测试热水表"
        )
        assertTrue(saved.isCloudWater)
        assertTrue(saved.anyWaterConfigured)
        assertEquals(CloudWaterGateway.GD, saved.cloudGatewayEnum)

        val restored = WaterSettings.read(saved.json())
        assertEquals(saved, restored)
        assertTrue(restored.isCloudWater)
    }

    @Test
    fun pendingStatusRestoresOriginalBindingAfterSettingsRefresh() {
        val config = sampleConfig.copy(cardUnionId = "UNION_TEST")
        val pending = PendingCloudWaterStatus(config, CloudWaterGateway.GD, "GD_TEST")
        val restored = PendingCloudWaterStatus.read(JSONObject(pending.json().toString()))
        val refreshed = config.copy(token = "RENEWED_TEST", syscustid = "RENEWED_SYS")
        val stale = WaterSettings(cloudGateway = "2", cloudDeviceCode = "OLD_TEST", cloudDeviceName = "旧表")

        assertTrue(restored.belongsTo(refreshed))
        assertFalse(restored.belongsTo(refreshed.copy(cardUnionId = "OTHER_TEST")))
        val meter = restored.binding(stale)
        assertEquals(CloudWaterGateway.GD, meter.cloudGatewayEnum)
        assertEquals("GD_TEST", meter.cloudDeviceCode)
        assertEquals("", meter.cloudDeviceName)
    }

    @Test
    fun pendingStatusReadHandlesJsonNullAndRejectsBlankAccount() {
        val withNullUnion = JSONObject()
            .put("area", "450010")
            .put("account", "SYS_TEST_01")
            .put("cardUnion", JSONObject.NULL)
            .put("gateway", "4")
            .put("deviceCode", "GD_TEST")
        val restored = PendingCloudWaterStatus.read(withNullUnion)
        assertTrue(restored.belongsTo(sampleConfig))
        assertFalse(restored.belongsTo(sampleConfig.copy(syscustid = "OTHER", cardUnionId = "null")))

        val blankAccount = JSONObject()
            .put("area", "450010")
            .put("account", "   ")
            .put("gateway", "4")
            .put("deviceCode", "GD_TEST")
        try {
            PendingCloudWaterStatus.read(blankAccount)
            fail("expected blank account to fail")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun checkBillingRejectsMissingOrNonFiniteFreezeAndNonFiniteBalance() = runBlocking {
        for (badFreeze in listOf("", "NaN", "Infinity")) {
            val client = CloudWaterClient(requester = { _, _, _ ->
                JSONObject().put("code", 0).put("data", JSONObject().put("freeze", badFreeze).put("busicode", "W1"))
            })
            try {
                client.checkBilling(sampleConfig, CloudWaterGateway.GD)
                fail("expected bad freeze '$badFreeze' to fail closed")
            } catch (_: IllegalStateException) {
                // expected
            }
        }

        val infBalanceClient = CloudWaterClient(requester = { path, _, _ ->
            when (path) {
                "/ykt-mini/api/water/gdwater/getWaterMoney" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("freeze", 5.0).put("busicode", "W1"))
                "/ykt-mini/scanpay/getUserBalance" ->
                    JSONObject().put("code", 0).put("data", JSONObject().put("balance", "Infinity"))
                else -> error("unexpected $path")
            }
        })
        val bal = infBalanceClient.checkBilling(sampleConfig, CloudWaterGateway.GD) as CloudWaterBilling.CampusBalance
        assertFalse(bal.sufficient)
    }

    @Test
    fun queryBindingAndCheckStatusSanitizeServerCodeAndName() = runBlocking {
        val badBindingClient = CloudWaterClient(requester = { _, _, _ ->
            JSONObject().put("code", 0).put(
                "data",
                JSONObject().put("isbind", "1").put("gateway", "4").put("devno", "DEV\nBAD")
            )
        })
        val badBinding = badBindingClient.queryBinding(sampleConfig)
        assertFalse(badBinding.bound)
        assertEquals("", badBinding.deviceCode)

        val longName = "浴室\u0007" + "A".repeat(80)
        val checkClient = CloudWaterClient(requester = { _, _, _ ->
            JSONObject().put("code", 0).put(
                "data",
                JSONObject()
                    .put("imei", "IMEI\nINVALID")
                    .put("devname", longName)
                    .put("onlinestate", "1")
                    .put("workstate", "0")
            )
        })
        val checked = checkClient.checkStatus(sampleConfig, CloudWaterGateway.GD, "CLEAN_CODE_01")
        assertEquals("CLEAN_CODE_01", checked.deviceCode)
        assertEquals(64, checked.deviceName.length)
        assertTrue(checked.deviceName.none(Char::isISOControl))
    }
}
