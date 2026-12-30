package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.net.isUjingChallengeMessage
import com.beamjason.xiaorichang.net.parseUjingLoginAccount
import com.beamjason.xiaorichang.net.validateUjingEnvelope
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UjingLoginTest {
    private val sampleToken = "fixture.payload.signature-value-12345"

    @Test
    fun envelopeAcceptsIntegerAndStringZeroCode() {
        val intRoot = JSONObject().put("code", 0).put("data", JSONObject())
        val strRoot = JSONObject().put("code", "0").put("data", JSONObject())
        assertSame(intRoot, validateUjingEnvelope(intRoot, isLogin = true))
        assertSame(strRoot, validateUjingEnvelope(strRoot, isLogin = true))
    }

    @Test
    fun envelopeMaps401And403ToSessionExpired() {
        for (code in listOf(401, 403)) {
            val root = JSONObject().put("code", code).put("message", "unauthorized")
            val err = runCatching { validateUjingEnvelope(root) }.exceptionOrNull()
            assertEquals("U净登录已失效，请重新登录", err?.message)
        }
    }

    @Test
    fun envelopeMapsLoginChallengeKeywordsToOfficialVerificationHint() {
        assertTrue(isUjingChallengeMessage("需要完成滑块验证"))
        assertTrue(isUjingChallengeMessage("风控拦截"))
        assertTrue(isUjingChallengeMessage("Captcha Required"))
        assertFalse(isUjingChallengeMessage("验证码错误"))

        val root = JSONObject().put("code", 1002).put("message", "触发风控，请先完成滑块验证")
        val err = runCatching {
            validateUjingEnvelope(root, isLogin = true, defaultError = "U净未接受登录，请核对验证码")
        }.exceptionOrNull()
        assertEquals("先在 U净 App 里验证一下，验证完再回来", err?.message)
    }

    @Test
    fun envelopeSurfacesSafeServerMessageInsteadOfGenericFallback() {
        val msgRoot = JSONObject().put("code", 1001).put("message", "验证码已过期")
        val msgErr = runCatching {
            validateUjingEnvelope(msgRoot, isLogin = true, defaultError = "U净未接受登录，请核对验证码")
        }.exceptionOrNull()
        assertEquals("验证码已过期", msgErr?.message)

        val altRoot = JSONObject().put("code", 1001).put("msg", "验证码错误")
        val altErr = runCatching {
            validateUjingEnvelope(altRoot, isLogin = true, defaultError = "U净未接受登录，请核对验证码")
        }.exceptionOrNull()
        assertEquals("验证码错误", altErr?.message)
    }

    @Test
    fun envelopeFallsBackToContextualDefaultWhenMessageUnsafeOrBlank() {
        val defaultMsg = "U净未接受登录，请核对验证码"
        val unsafeCases = listOf(
            JSONObject().put("code", 500),
            JSONObject().put("code", 500).put("message", "   "),
            JSONObject().put("code", 500).put("message", "see https://internal.example/err"),
            JSONObject().put("code", 500).put("message", "invalid token format")
        )
        unsafeCases.forEach { root ->
            val err = runCatching {
                validateUjingEnvelope(root, isLogin = true, defaultError = defaultMsg)
            }.exceptionOrNull()
            assertEquals(defaultMsg, err?.message)
        }
    }

    @Test
    fun parseLoginAccountAcceptsMatchingNumericIdsAndOptionalJwtClaim() {
        val data = JSONObject()
            .put("isTempToken", false)
            .put("token", sampleToken)
            .put("id", 4201)
            .put("userId", "8802")

        val matched = parseUjingLoginAccount(data, "demo-client", "CampusDailyTest") {
            JSONObject().put("appUserId", "4201")
        }
        assertEquals("4201", matched.id)
        assertEquals("8802", matched.businessUserId)
        assertEquals(sampleToken, matched.token)

        val withoutClaim = parseUjingLoginAccount(data, "demo-client", "CampusDailyTest") {
            JSONObject()
        }
        assertEquals("4201", withoutClaim.id)

        val nonJwt = parseUjingLoginAccount(data, "demo-client", "CampusDailyTest") {
            error("not a jwt")
        }
        assertEquals("4201", nonJwt.id)
    }

    @Test
    fun parseLoginAccountRejectsTempTokenAndMismatchedClaim() {
        val tempData = JSONObject()
            .put("isTempToken", true)
            .put("token", sampleToken)
            .put("id", "4201")
            .put("userId", "8802")
        val tempErr = runCatching {
            parseUjingLoginAccount(tempData, "demo-client", "CampusDailyTest") { JSONObject() }
        }.exceptionOrNull()
        assertEquals("先在 U净 App 里验证一下，验证完再回来", tempErr?.message)

        val mismatchData = JSONObject()
            .put("isTempToken", false)
            .put("token", sampleToken)
            .put("id", "4201")
            .put("userId", "8802")
        val mismatchErr = runCatching {
            parseUjingLoginAccount(mismatchData, "demo-client", "CampusDailyTest") {
                JSONObject().put("appUserId", "9999")
            }
        }.exceptionOrNull()
        assertEquals("U净账号标识不匹配", mismatchErr?.message)
    }
}
