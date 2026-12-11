package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.core.FrameDecoder
import com.beamjason.xiaorichang.data.readSelfHostedRelease
import com.beamjason.xiaorichang.data.validateApkDownloadUrl
import com.beamjason.xiaorichang.net.PaymentPolicy
import com.beamjason.xiaorichang.net.buildSignedWaterCode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigDecimal

class SecurityHardeningTest {
    @Test
    fun buildSignedWaterCodeRejectsSeparatorAndControlInjection() {
        val valid = buildSignedWaterCode(linkedMapOf("schoolid" to "20021", "username" to "alice"))
        assertEquals("schoolid=20021*_username=alice", valid)

        for (bad in listOf("alice*_sid=evil", "alice=1", "alice\nbob")) {
            try {
                buildSignedWaterCode(linkedMapOf("username" to bad))
                fail("Expected IllegalArgumentException for $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun frameDecoderClearsBufferOnUnknownByteSoSubsequentFramesRecover() {
        val decoder = FrameDecoder()
        try {
            decoder.append(byteArrayOf(0x13))
            fail("Expected error on unknown frame prefix")
        } catch (_: IllegalStateException) {
            // expected
        }
        assertFalse(decoder.hasPartialFrame)
        val frames = decoder.append(byteArrayOf(0xA5.toByte()))
        assertEquals(1, frames.size)
        assertEquals(0xA5.toByte(), frames[0][0])
    }

    @Test
    fun selfHostedManifestSanitizesAndBoundsVersionLabels() {
        val longName = "1.0.0\n\r" + "x".repeat(200)
        val json = JSONObject()
            .put("versionCode", 40)
            .put("versionName", longName)
            .put("tag", "v40\t" + "y".repeat(200))
            .put("apk_url", "https://arousx.fun/campus-daily/app.apk")
            .put("sha256", "a".repeat(64))
        val rel = readSelfHostedRelease(json, expectedHost = "arousx.fun")
        assertTrue(rel.versionName.length <= 64)
        assertTrue(rel.tag.length <= 64)
        assertTrue(rel.versionName.none(Char::isISOControl))
        assertTrue(rel.tag.none(Char::isISOControl))

        val nullJson = JSONObject()
            .put("versionCode", 41)
            .put("versionName", JSONObject.NULL)
            .put("tag", JSONObject.NULL)
            .put("apk_url", "https://arousx.fun/campus-daily/app.apk")
            .put("sha256", "a".repeat(64))
        val nullRel = readSelfHostedRelease(nullJson, expectedHost = "arousx.fun")
        assertEquals("v41", nullRel.versionName)
        assertEquals("vv41", nullRel.tag)
    }

    @Test
    fun validateApkDownloadUrlRejectsNonHttpsOrWeirdUrls() {
        validateApkDownloadUrl("https://arousx.fun/campus-daily/app-v33.apk")
        for (bad in listOf(
            "http://arousx.fun/campus-daily/app.apk",
            "https://user@arousx.fun/campus-daily/app.apk",
            "https://arousx.fun:8443/campus-daily/app.apk",
            "https://arousx.fun/campus-daily/app.apk#frag",
            "https://arousx.fun/campus-daily/app.bin"
        )) {
            try {
                validateApkDownloadUrl(bad)
                fail("Expected rejection for $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun validSignedRejectsBlankOrControlOutTradeNo() {
        val ok = "method=alipay.trade.app.pay&sign=abc&biz_content=%7B%22out_trade_no%22%3A%22ORD123%22%2C%22total_amount%22%3A%223.00%22%7D"
        assertTrue(PaymentPolicy.validSigned(ok, BigDecimal("10.00")))

        val blankTrade = "method=alipay.trade.app.pay&sign=abc&biz_content=%7B%22out_trade_no%22%3A%22%20%22%2C%22total_amount%22%3A%223.00%22%7D"
        assertFalse(PaymentPolicy.validSigned(blankTrade, BigDecimal("10.00")))

        val nullTrade = "method=alipay.trade.app.pay&sign=abc&biz_content=%7B%22out_trade_no%22%3Anull%2C%22total_amount%22%3A%223.00%22%7D"
        assertFalse(PaymentPolicy.validSigned(nullTrade, BigDecimal("10.00")))
    }
}
