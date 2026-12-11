package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.CredentialStore
import com.beamjason.xiaorichang.data.RenewOutcome
import com.beamjason.xiaorichang.data.SchoolSessionRenewer
import com.beamjason.xiaorichang.net.CampusClient
import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.CampusServiceRejectedException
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

    @Test
    fun exchangeTicketDoesNotLeakPreviousUnionOrDormAndValidatesAreaAndOwner() = runTest {
        val prev = CampusConfig(
            syscustid = "sys_old",
            token = "tok_old",
            areaCode = "450010",
            custid = "cust_old",
            cardUnionId = "union_old",
            dorm = "17栋928",
            buildingId = "b1",
            meterId = "m1",
            portalDormAddress = "星湖校区-明湖公寓-17栋-928"
        )
        val nullUnionClient = CampusClient { path, _ ->
            when {
                path.startsWith("/ykt-mini/verify/csalogintoken/") -> JSONObject()
                    .put("isbind", 1)
                    .put("syscustid", "sys_new")
                    .put("token", "tok_new")
                path == "/ykt-mini/api/customer/getSysBindCustInfo" -> JSONArray().put(
                    JSONObject()
                        .put("custid", "cust_new")
                        .put("custunionid", JSONObject.NULL)
                        .put("syscustid", "sys_new")
                )
                else -> error("unexpected $path")
            }
        }
        val exchanged = nullUnionClient.exchangeTicket("ST-1", "450010", previous = prev)
        assertEquals("", exchanged.cardUnionId)
        assertEquals("", exchanged.dorm)
        assertEquals("", exchanged.buildingId)
        assertEquals("", exchanged.meterId)
        assertEquals("", exchanged.portalDormAddress)

        // Path traversal areaCode must be rejected
        assertTrue(runCatching { nullUnionClient.exchangeTicket("ST-1", "../bad") }.isFailure)

        // Mismatched card syscustid must be rejected
        val mismatchClient = CampusClient { path, _ ->
            when {
                path.startsWith("/ykt-mini/verify/csalogintoken/") -> JSONObject()
                    .put("isbind", 1).put("syscustid", "sys_a").put("token", "tok_a")
                path == "/ykt-mini/api/customer/getSysBindCustInfo" -> JSONArray().put(
                    JSONObject().put("custid", "cust_b").put("syscustid", "sys_b")
                )
                else -> error("unexpected $path")
            }
        }
        assertTrue(runCatching { mismatchClient.exchangeTicket("ST-1", "450010") }.isFailure)
    }

    @Test
    fun portalJsonNullsAndWebLoginCleanupAndPrePersistAbort() = runTest {
        val nullPortal = PortalClient(RawHttpTransport {
            RawHttpResponse(200, emptyMap(), """{"code":0,"data":{"gydz":null}}""".toByteArray())
        })
        assertNull(nullPortal.dormAddress(com.beamjason.xiaorichang.net.PortalToken("t")))
        assertNull(SchoolAccount.read(JSONObject().put("account", JSONObject.NULL)))

        val (_, pem) = generateRsaPem()
        var now = 1_700_000_000_000L
        val expSec = (now / 1000L) + 3600L
        val idToken = makeJwt("""{"sub":"20240001","exp":$expSec}""")
        val ticket = makeJwt("""{"idToken":"$idToken"}""")
        val casTransport = RawHttpTransport { req ->
            when {
                req.method == "GET" && req.url.contains("/cas/login") -> RawHttpResponse(
                    200, emptyMap(), """<form id="fm1"><input name="execution" value="exec_1" /></form>""".toByteArray()
                )
                req.method == "GET" && req.url.contains("/cas/jwt/publicKey") -> RawHttpResponse(200, emptyMap(), pem.toByteArray())
                else -> RawHttpResponse(302, mapOf("Location" to listOf("https://portal.gdbtu.edu.cn/?ticket=$ticket")), ByteArray(0))
            }
        }
        val portalTransport = RawHttpTransport { req ->
            if (req.url.contains("getMyECard")) {
                RawHttpResponse(200, emptyMap(), """{"code":0,"data":{"pcUrl":"https://ecykt.gdbtu.edu.cn/ykt-view/?ticket=ST-1&areacode=450010"}}""".toByteArray())
            } else {
                RawHttpResponse(200, emptyMap(), """{"code":0,"data":{"gydz":""}}""".toByteArray())
            }
        }
        val campusClient = CampusClient { path, _ ->
            if (path.startsWith("/ykt-mini/verify/csalogintoken/")) {
                JSONObject().put("isbind", 1).put("syscustid", "sys_1").put("token", "tok_1")
            } else {
                JSONArray().put(JSONObject().put("custid", "cust_1").put("custunionid", "u1"))
            }
        }

        val store = MemoryCredentialStore()
        val renewer = SchoolSessionRenewer(store, CasLoginClient(casTransport) { now }, PortalClient(portalTransport), campusClient) { now }

        // If beforePersist aborts (e.g., active transaction lock), neither account nor portal token is persisted
        val aborted = runCatching {
            renewer.loginWithPassword("20240001", "pw", savePassword = true) {
                throw IllegalStateException("active order")
            }
        }
        assertTrue(aborted.isFailure)
        assertNull(renewer.savedAccount())
        assertNull(renewer.savedPortalToken())

        // Passwordless login followed by WebView login must clear stale SchoolAccount label
        renewer.loginWithPassword("20240001", "pw", savePassword = false)
        assertNotNull(renewer.savedAccount())
        assertNull(renewer.savedAccount()!!.password)
        renewer.onWebLoginSuccess()
        assertNull(renewer.savedAccount())
        assertNull(renewer.savedPortalToken())
    }

    @Test
    fun ecyktRejectionDoesNotBurnPasswordAndPrePostCancelLiftsHold() = runTest {
        var now = 1_700_000_000_000L
        val expSec = (now / 1000L) + 3600L
        val idToken = makeJwt("""{"sub":"20240001","exp":$expSec}""")
        var casCalls = 0
        val cancelBeforePostCas = CasLoginClient(RawHttpTransport {
            casCalls++
            throw kotlinx.coroutines.CancellationException("cancelled before password post")
        }) { now }

        val portalAlive = PortalClient(RawHttpTransport {
            RawHttpResponse(200, emptyMap(), """{"code":0,"data":{"pcUrl":"https://ecykt.gdbtu.edu.cn/ykt-view/?ticket=ST-1&areacode=450010"}}""".toByteArray())
        })
        val ecyktRejects = CampusClient { _, _ ->
            throw CampusServiceRejectedException("500", "service rejected")
        }
        val store = MemoryCredentialStore()
        store.put(
            SchoolSessionRenewer.KEY_ACCOUNT,
            SchoolAccount("20240001", password = "pw").json().toString().toByteArray()
        )
        store.put(
            SchoolSessionRenewer.KEY_PORTAL_TOKEN,
            com.beamjason.xiaorichang.net.PortalToken(idToken, expiresAtMs = expSec * 1000L).json().toString().toByteArray()
        )
        val cfg = CampusConfig(syscustid = "s1", token = "t1", areaCode = "450010", custid = "c1", cardUnionId = "u1")

        // 1. Portal token is valid, ecykt rejects exchange -> NeedsLogin WITHOUT spending CAS password
        val renewer1 = SchoolSessionRenewer(store, cancelBeforePostCas, portalAlive, ecyktRejects) { now }
        assertEquals(RenewOutcome.NeedsLogin, renewer1.renewSession(cfg, { cfg }) {})
        assertEquals(0, casCalls)

        // 2. Portal token expired -> CAS cancelled before POST -> CancellationException propagated AND 6h hold lifted
        store.remove(SchoolSessionRenewer.KEY_PORTAL_TOKEN)
        val cancelled = try {
            renewer1.renewSession(cfg, { cfg }) {}
            false
        } catch (_: kotlinx.coroutines.CancellationException) {
            true
        }
        assertTrue(cancelled)
        assertEquals(1, casCalls)
        assertNull(renewer1.savedAccount()!!.unansweredAtMs)
    }
}
