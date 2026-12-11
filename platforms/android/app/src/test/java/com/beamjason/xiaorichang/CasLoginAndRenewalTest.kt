package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.CredentialStore
import com.beamjason.xiaorichang.data.RenewOutcome
import com.beamjason.xiaorichang.data.SchoolSessionRenewer
import com.beamjason.xiaorichang.net.CampusClient
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.CasLoginClient
import com.beamjason.xiaorichang.net.CasPage
import com.beamjason.xiaorichang.net.CasPassword
import com.beamjason.xiaorichang.net.CasTicketClaims
import com.beamjason.xiaorichang.net.PortalClient
import com.beamjason.xiaorichang.net.PureBase64
import com.beamjason.xiaorichang.net.RawHttpResponse
import com.beamjason.xiaorichang.net.RawHttpTransport
import com.beamjason.xiaorichang.net.SchoolAccount
import com.beamjason.xiaorichang.net.SchoolLoginBlock
import com.beamjason.xiaorichang.net.SchoolLoginFailure
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import javax.crypto.Cipher

class CasLoginAndRenewalTest {
    private class MemoryCredentialStore : CredentialStore {
        private val map = linkedMapOf<String, ByteArray>()
        override fun get(name: String): ByteArray? = map[name]?.copyOf()
        override fun put(name: String, clearText: ByteArray) { map[name] = clearText.copyOf() }
        override fun remove(name: String) { map.remove(name) }
    }

    private fun makeJwt(payloadJson: String): String {
        val header = PureBase64.encode("""{"alg":"none"}""".toByteArray()).trimEnd('=').replace('+', '-').replace('/', '_')
        val body = PureBase64.encode(payloadJson.toByteArray()).trimEnd('=').replace('+', '-').replace('/', '_')
        return "$header.$body.sig"
    }

    private fun generateRsaPem(): Pair<java.security.PrivateKey, String> {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val kp = kpg.generateKeyPair()
        val b64 = PureBase64.encode(kp.public.encoded)
        val pem = "-----BEGIN PUBLIC KEY-----\n$b64\n-----END PUBLIC KEY-----"
        return kp.private to pem
    }

    @Test
    fun casPageParsesExecutionAndErrorsAndClassifiesAccurately() {
        val html = """
            <html><body>
            <form id="fm1" action="/cas/login">
              <input type="hidden" name="execution" value="e1s1_token_abc123" />
            </form>
            </body></html>
        """.trimIndent().toByteArray()
        assertEquals("e1s1_token_abc123", CasPage.execution(html))

        val wrongHtml = """<script>var errors = ["账号或密码错误，连续输错5次将锁定"];</script>""".toByteArray()
        assertTrue(CasPage.classify(CasPage.errors(wrongHtml)) is SchoolLoginFailure.WrongCredentials)

        val lockedHtml = """<div id="msg" class="errors"><span>账号已被锁定，请15分钟后再试</span></div>""".toByteArray()
        val locked = CasPage.classify(CasPage.errors(lockedHtml)) as SchoolLoginFailure.CannotLoginDirectly
        assertEquals(SchoolLoginBlock.LOCKED, locked.block)
        assertFalse(locked.block.needsSchoolSite)

        val captchaHtml = """<div class="alert alert-danger">请输入验证码</div>""".toByteArray()
        val captcha = CasPage.classify(CasPage.errors(captchaHtml)) as SchoolLoginFailure.CannotLoginDirectly
        assertEquals(SchoolLoginBlock.CAPTCHA, captcha.block)
        assertTrue(captcha.block.needsSchoolSite)

        val mfaHtml = """<span id="errormsg">需要短信验证码完成二次验证</span>""".toByteArray()
        val mfa = CasPage.classify(CasPage.errors(mfaHtml)) as SchoolLoginFailure.CannotLoginDirectly
        assertEquals(SchoolLoginBlock.MFA, mfa.block)
        assertTrue(mfa.block.needsSchoolSite)

        val changePwdHtml = """<div id="password.errors">首次登录请先修改密码</div>""".toByteArray()
        val changePwd = CasPage.classify(CasPage.errors(changePwdHtml)) as SchoolLoginFailure.CannotLoginDirectly
        assertEquals(SchoolLoginBlock.PASSWORD_CHANGE, changePwd.block)
        assertTrue(changePwd.block.needsSchoolSite)
    }

    @Test
    fun casPasswordEncryptsWithSpkiPublicKeyAndDecryptsToOriginal() {
        val (privateKey, pem) = generateRsaPem()
        val encrypted = CasPassword.encrypt("P@ssw0rd!中文", pem.toByteArray())
        assertNotNull(encrypted)
        assertTrue(encrypted!!.startsWith("__RSA__"))
        val rawCipher = PureBase64.decode(encrypted.removePrefix("__RSA__"))!!
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.DECRYPT_MODE, privateKey) }
        val plain = cipher.doFinal(rawCipher).toString(Charsets.UTF_8)
        assertEquals("P@ssw0rd!中文", plain)
    }

    @Test
    fun casTicketClaimsDecodesIdTokenAndExp() {
        val inner = makeJwt("""{"sub":"20240001","exp":1893456000}""")
        val ticket = makeJwt("""{"idToken":"$inner","exp":1893450000}""")
        val token = CasTicketClaims.portalToken(ticket, obtainedAtMs = 1_000L)
        assertNotNull(token)
        assertEquals(inner, token!!.value)
        assertEquals(1893456000_000L, token.expiresAtMs)
        assertFalse(token.toString().contains(inner))
    }

    @Test
    fun schoolAccountMaskingHoldAndSaveCheckboxRules() {
        val saved = SchoolAccount("2024001122", password = "secret", paused = false, unansweredAtMs = 10_000L)
        assertEquals("20••••••22", saved.masked)
        assertFalse(saved.toString().contains("secret"))
        assertFalse(saved.toString().contains("2024001122"))

        // Within 6h unanswered hold -> automaticPassword is null
        assertNull(saved.automaticPassword(10_000L + 60_000L))
        assertEquals(SchoolAccount.AutoLogin.PAUSED_NO_ANSWER, saved.autoLogin(10_000L + 60_000L))

        // Past 6h -> resumes automatically
        val afterHold = 10_000L + SchoolAccount.HOLD_AFTER_NO_ANSWER_MS + 1L
        assertEquals("secret", saved.automaticPassword(afterHold))
        assertEquals(SchoolAccount.AutoLogin.ON, saved.autoLogin(afterHold))

        // Clock rolled back significantly -> does not trap auto-login forever
        val rolledBack = 10_000L - 120_000L
        assertFalse(saved.isHolding(rolledBack))
        assertEquals("secret", saved.automaticPassword(rolledBack))

        // Switching typed account away from saved unticks save-password; switching back re-ticks it
        assertTrue(SchoolAccount.savesPasswordByDefault(saved, "2024001122"))
        assertFalse(SchoolAccount.savePasswordAfterEdit(true, "2024001122", "2024999999", saved))
        assertTrue(SchoolAccount.savePasswordAfterEdit(false, "2024999999", "2024001122", saved))
    }

    @Test
    fun fullDirectLoginAndAutomaticRenewalPauseOnRefusal() = runTest {
        val (privateKey, pem) = generateRsaPem()
        var now = 1_700_000_000_000L
        val expSec = (now / 1000L) + 3600L
        val idToken1 = makeJwt("""{"sub":"20240001","exp":$expSec}""")
        val ticket1 = makeJwt("""{"idToken":"$idToken1"}""")

        var casPasswordRefused = false
        var portalExpired = false
        var casCalls = 0
        val casTransport = RawHttpTransport { req ->
            when {
                req.method == "GET" && req.url.contains("/cas/login") -> RawHttpResponse(
                    status = 200,
                    headers = mapOf("Set-Cookie" to listOf("SESSION=abc123; Path=/cas; HttpOnly")),
                    body = """<form id="fm1"><input name="execution" value="exec_1" /></form>""".toByteArray()
                )
                req.method == "GET" && req.url.contains("/cas/jwt/publicKey") -> RawHttpResponse(
                    status = 200,
                    headers = emptyMap(),
                    body = pem.toByteArray()
                )
                req.method == "POST" && req.url.contains("/cas/login") -> {
                    casCalls++
                    assertTrue(req.headers["Cookie"]?.contains("SESSION=abc123") == true)
                    val bodyText = req.body!!.toString(Charsets.UTF_8)
                    assertTrue(bodyText.contains("username=20240001"))
                    val encParam = bodyText.split('&').first { it.startsWith("password=") }.substringAfter("=")
                    val decodedParam = java.net.URLDecoder.decode(encParam, "UTF-8")
                    val rawCipher = PureBase64.decode(decodedParam.removePrefix("__RSA__"))!!
                    val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.DECRYPT_MODE, privateKey) }
                    assertEquals("my-pass", cipher.doFinal(rawCipher).toString(Charsets.UTF_8))

                    if (casPasswordRefused) {
                        RawHttpResponse(
                            status = 401,
                            headers = emptyMap(),
                            body = """<script>var errors = ["账号或密码不正确"];</script>""".toByteArray()
                        )
                    } else {
                        RawHttpResponse(
                            status = 302,
                            headers = mapOf("Location" to listOf("https://portal.gdbtu.edu.cn/?ticket=$ticket1")),
                            body = ByteArray(0)
                        )
                    }
                }
                else -> error("unexpected CAS request ${req.url}")
            }
        }

        val portalTransport = RawHttpTransport { req ->
            if (portalExpired) {
                RawHttpResponse(200, emptyMap(), """{"code":-1001,"message":"expired"}""".toByteArray())
            } else if (req.url.contains("getMyECard")) {
                RawHttpResponse(
                    200,
                    emptyMap(),
                    """{"code":0,"data":{"pcUrl":"https://ecykt.gdbtu.edu.cn/ykt-view/?ticket=ST-999&areacode=450010"}}""".toByteArray()
                )
            } else {
                RawHttpResponse(
                    200,
                    emptyMap(),
                    """{"code":0,"data":{"gydz":"星湖校区-明湖公寓-17栋-928"}}""".toByteArray()
                )
            }
        }

        var exchangeCount = 0
        val campusClient = CampusClient { path, _ ->
            when {
                path.startsWith("/ykt-mini/verify/csalogintoken/") -> {
                    exchangeCount++
                    JSONObject()
                        .put("isbind", 1)
                        .put("syscustid", "sys_$exchangeCount")
                        .put("token", "tok_$exchangeCount")
                }
                path == "/ykt-mini/api/customer/getSysBindCustInfo" -> JSONArray().put(
                    JSONObject().put("custid", "cust_$exchangeCount").put("custunionid", "union_fixed")
                )
                else -> error("unexpected ecykt path $path")
            }
        }

        val store = MemoryCredentialStore()
        val renewer = SchoolSessionRenewer(
            store = store,
            casClient = CasLoginClient(casTransport) { now },
            portalClient = PortalClient(portalTransport),
            campusClient = campusClient,
            nowMs = { now }
        )

        // 1. Direct login with savePassword = true
        val loginResult = renewer.loginWithPassword("20240001", "my-pass", savePassword = true)
        assertEquals("tok_1", loginResult.campus.token)
        assertEquals("union_fixed", loginResult.campus.cardUnionId)
        assertEquals("星湖校区-明湖公寓-17栋-928", loginResult.campus.portalDormAddress)
        assertEquals(1, casCalls)

        // 2. Renewal while portal token is still valid -> exchanges via portal WITHOUT calling CAS again
        var current = loginResult.campus
        val r1 = renewer.renewSession(current, { current }) { current = it }
        assertTrue(r1 is RenewOutcome.Renewed)
        assertEquals("tok_2", current.token)
        assertEquals(1, casCalls)

        // 3. Portal token expires and password is now refused -> pauses auto-login so it never loops
        portalExpired = true
        casPasswordRefused = true
        val r2 = renewer.renewSession(current, { current }) { current = it }
        assertEquals(RenewOutcome.NeedsLogin, r2)
        assertEquals(2, casCalls)
        assertTrue(renewer.savedAccount()!!.paused)

        // 4. Another renewal attempt while paused -> does NOT hit CAS again
        val r3 = renewer.renewSession(current, { current }) { current = it }
        assertEquals(RenewOutcome.NeedsLogin, r3)
        assertEquals(2, casCalls)
    }
}
