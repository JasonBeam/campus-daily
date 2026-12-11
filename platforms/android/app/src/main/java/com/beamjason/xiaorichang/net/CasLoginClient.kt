package com.beamjason.xiaorichang.net

import com.beamjason.xiaorichang.core.WaterProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

internal fun JSONObject.jsonText(key: String): String =
    when (val raw = opt(key)) {
        null, JSONObject.NULL -> ""
        is String -> raw
        is Number -> raw.toString()
        else -> ""
    }

object SchoolEndpoints {
    const val CAS_HOST = "cas.gdbtu.edu.cn"
    const val PORTAL_HOST = "portal.gdbtu.edu.cn"
    const val ECYKT_HOST = "ecykt.gdbtu.edu.cn"
    const val DEFAULT_AREACODE = "450010"
    const val ECYKT_VERSION = "v1.1.55"
    const val ECYKT_APP_ID = "wx7077a0b57d156efe"
    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    const val CAS_SERVICE =
        "https://portal.gdbtu.edu.cn/?path=https%3A%2F%2Fportal.gdbtu.edu.cn%2Fmain.html%23%2FStudent"
    val casLoginUrl: String
        get() = "https://$CAS_HOST/cas/login?service=${WaterProtocol.encodeForm(CAS_SERVICE)}"
    val casPublicKeyUrl: String
        get() = "https://$CAS_HOST/cas/jwt/publicKey"
    const val CAS_SITE_URL = "https://$CAS_HOST/cas/login"
}

/** Why the school refused a password login without calling credentials wrong. */
enum class SchoolLoginBlock {
    LOCKED,
    CAPTCHA,
    MFA,
    PASSWORD_CHANGE,
    UNKNOWN;

    val needsSchoolSite: Boolean
        get() = this == CAPTCHA || this == MFA || this == PASSWORD_CHANGE

    val userMessage: String
        get() = when (this) {
            LOCKED -> "账号已被临时锁定，请过几分钟再登录"
            CAPTCHA, MFA, PASSWORD_CHANGE -> "学校要求先在官网完成验证或修改密码，完成后返回重新登录"
            UNKNOWN -> "暂时无法直接登录，可稍后重试或使用学校网页登录"
        }
}

sealed class SchoolLoginFailure(message: String) : Exception(message) {
    class WrongCredentials : SchoolLoginFailure("账号或密码不对，再试一次。")
    class CannotLoginDirectly(val block: SchoolLoginBlock) : SchoolLoginFailure(block.userMessage)
    class Offline : SchoolLoginFailure("网络连接失败，请稍后重试")
    class NoAnswer : SchoolLoginFailure("学校登录未收到回复，请稍后重试")
    class CannotSave : SchoolLoginFailure("登录信息没存上，再试一次。")

    val keepsTypedPassword: Boolean
        get() = this is Offline || this is NoAnswer || this is CannotSave
}

/** Portal `X-Id-Token` obtained from CAS login; descriptions never expose secrets. */
data class PortalToken(
    val value: String,
    val expiresAtMs: Long? = null,
    val obtainedAtMs: Long? = null
) {
    fun isUsableAt(nowMs: Long): Boolean {
        if (value.isBlank()) return false
        val exp = expiresAtMs ?: return true
        return exp > nowMs
    }

    fun json(): JSONObject = JSONObject().apply {
        put("value", value)
        if (expiresAtMs != null) put("expiresAtMs", expiresAtMs)
        if (obtainedAtMs != null) put("obtainedAtMs", obtainedAtMs)
    }

    override fun toString(): String = "PortalToken(<redacted>)"

    companion object {
        fun read(j: JSONObject): PortalToken? {
            val value = j.jsonText("value").trim()
            if (value.isEmpty()) return null
            val exp = if (j.has("expiresAtMs") && !j.isNull("expiresAtMs")) j.optLong("expiresAtMs") else null
            val got = if (j.has("obtainedAtMs") && !j.isNull("obtainedAtMs")) j.optLong("obtainedAtMs") else null
            return PortalToken(value, exp, got)
        }
    }
}

/** Saved school account metadata and optional encrypted password for automatic renewal. */
data class SchoolAccount(
    val account: String,
    val password: String? = null,
    val paused: Boolean = false,
    val unansweredAtMs: Long? = null
) {
    enum class AutoLogin {
        OFF,
        ON,
        PAUSED_REFUSED,
        PAUSED_NO_ANSWER;

        val isPaused: Boolean get() = this == PAUSED_REFUSED || this == PAUSED_NO_ANSWER

        val statusLabel: String
            get() = when (this) {
                OFF -> "未开启"
                ON -> "已开启"
                PAUSED_REFUSED -> "已暂停（需重新输入密码）"
                PAUSED_NO_ANSWER -> "暂缓自动登录"
            }
    }

    val usablePassword: String?
        get() = if (paused) null else password?.takeIf { it.isNotEmpty() }

    fun isHolding(nowMs: Long): Boolean {
        if (password.isNullOrEmpty() || paused) return false
        val sentAt = unansweredAtMs ?: return false
        // Guard against clock rollback locking out automatic login indefinitely (allow 60s skew).
        return nowMs >= sentAt - 60_000L && nowMs < sentAt + HOLD_AFTER_NO_ANSWER_MS
    }

    fun automaticPassword(nowMs: Long): String? {
        if (isHolding(nowMs)) return null
        return usablePassword
    }

    fun autoLogin(nowMs: Long): AutoLogin {
        if (password.isNullOrEmpty()) return AutoLogin.OFF
        if (paused) return AutoLogin.PAUSED_REFUSED
        return if (isHolding(nowMs)) AutoLogin.PAUSED_NO_ANSWER else AutoLogin.ON
    }

    /** Masked display string: keeps first 2 and last 2 characters. */
    val masked: String
        get() {
            val trimmed = account.trim()
            if (trimmed.length <= 4) return "•".repeat(maxOf(trimmed.length, 1))
            return trimmed.take(2) + "•".repeat(trimmed.length - 4) + trimmed.takeLast(2)
        }

    fun json(): JSONObject = JSONObject().apply {
        put("account", account)
        if (password != null) put("password", password)
        put("paused", paused)
        if (unansweredAtMs != null) put("unansweredAtMs", unansweredAtMs)
    }

    override fun toString(): String =
        "SchoolAccount(<redacted>, password=${if (password.isNullOrEmpty()) "none" else "saved"}, paused=$paused, unanswered=${unansweredAtMs != null})"

    companion object {
        /** Hold-off after an unanswered automatic login so repeated attempts cannot lock the account. */
        const val HOLD_AFTER_NO_ANSWER_MS: Long = 6L * 3600L * 1000L

        fun savesPasswordByDefault(saved: SchoolAccount?): Boolean = !saved?.password.isNullOrEmpty()

        fun savesPasswordByDefault(saved: SchoolAccount?, typed: String): Boolean {
            if (saved == null || !savesPasswordByDefault(saved)) return false
            return typed.trim() == saved.account
        }

        fun savePasswordAfterEdit(
            ticked: Boolean,
            oldTyped: String,
            newTyped: String,
            saved: SchoolAccount?
        ): Boolean {
            val was = savesPasswordByDefault(saved, oldTyped)
            val now = savesPasswordByDefault(saved, newTyped)
            return if (was == now) ticked else now
        }

        fun read(j: JSONObject): SchoolAccount? {
            val account = j.jsonText("account").trim()
            if (account.isEmpty()) return null
            val password = j.jsonText("password").takeIf { it.isNotEmpty() }
            val paused = j.optBoolean("paused", false)
            val unanswered = if (j.has("unansweredAtMs") && !j.isNull("unansweredAtMs")) j.optLong("unansweredAtMs") else null
            return SchoolAccount(account, password, paused, unanswered)
        }
    }
}

data class RawHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val bodyLimit: Int = 1_048_576
)

data class RawHttpResponse(
    val status: Int,
    val headers: Map<String, List<String>>,
    val body: ByteArray
) {
    fun firstHeader(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    fun allHeaders(name: String): List<String> =
        headers.entries.filter { it.key.equals(name, ignoreCase = true) }.flatMap { it.value }
}

fun interface RawHttpTransport {
    suspend fun send(request: RawHttpRequest): RawHttpResponse
}

object DefaultRawHttpTransport : RawHttpTransport {
    override suspend fun send(request: RawHttpRequest): RawHttpResponse = withContext(Dispatchers.IO) {
        val conn = (URL(request.url).openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = request.method
            connectTimeout = 12_000
            readTimeout = 18_000
            request.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (request.body != null) doOutput = true
        }
        try {
            request.body?.let { payload -> conn.outputStream.use { it.write(payload) } }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val bytes = stream?.use { readLimited(it, request.bodyLimit) } ?: ByteArray(0)
            val hdrs = linkedMapOf<String, List<String>>()
            conn.headerFields.forEach { (k, v) -> if (k != null && v != null) hdrs[k] = v }
            RawHttpResponse(code, hdrs, bytes)
        } finally {
            conn.disconnect()
        }
    }

    private fun readLimited(input: java.io.InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > limit) throw IOException("response too large")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

/**
 * Direct school CAS password login (without WebView):
 * 1. GET /cas/login?service=... -> collect CAS cookie and form `execution`
 * 2. GET /cas/jwt/publicKey -> RSA public key PEM
 * 3. POST /cas/login?service=... with `"__RSA__" + base64(PKCS#1 v1.5(password))`
 *    (redirects disabled) -> extract `ticket` JWT from `Location`, decode `idToken`.
 */
open class CasLoginClient(
    private val transport: RawHttpTransport = DefaultRawHttpTransport,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    open suspend fun login(account: String, password: String, visitorId: String): PortalToken {
        val jar = CasCookieJar()
        val loginUrl = SchoolEndpoints.casLoginUrl

        val page = send(
            RawHttpRequest(
                method = "GET",
                url = loginUrl,
                headers = mapOf("Accept" to "text/html", "User-Agent" to SchoolEndpoints.DEFAULT_USER_AGENT),
                bodyLimit = 2 * 1024 * 1024
            ),
            jar = jar,
            carriesPassword = false
        )
        if (page.status in 500..599) throw SchoolLoginFailure.Offline()
        val execution = if (page.status == 200) CasPage.execution(page.body) else null
        if (execution == null) throw SchoolLoginFailure.CannotLoginDirectly(SchoolLoginBlock.UNKNOWN)

        val keyResp = send(
            RawHttpRequest(
                method = "GET",
                url = SchoolEndpoints.casPublicKeyUrl,
                headers = mapOf("User-Agent" to SchoolEndpoints.DEFAULT_USER_AGENT)
            ),
            jar = jar,
            carriesPassword = false
        )
        if (keyResp.status in 500..599) throw SchoolLoginFailure.Offline()
        val encrypted = if (keyResp.status == 200) CasPassword.encrypt(password, keyResp.body) else null
        if (encrypted == null) throw SchoolLoginFailure.CannotLoginDirectly(SchoolLoginBlock.UNKNOWN)

        val fields = listOf(
            "username" to account,
            "password" to encrypted,
            "captcha" to "",
            "currentMenu" to "1",
            "failN" to "0",
            "mfaState" to "",
            "execution" to execution,
            "_eventId" to "submit",
            "geolocation" to "",
            "fpVisitorId" to visitorId,
            "trustAgent" to "",
            "submit1" to "Login1"
        )
        val encodedBody = fields.joinToString("&") { (k, v) ->
            "${WaterProtocol.encodeForm(k)}=${WaterProtocol.encodeForm(v)}"
        }

        val post = send(
            RawHttpRequest(
                method = "POST",
                url = loginUrl,
                headers = mapOf(
                    "Content-Type" to "application/x-www-form-urlencoded",
                    "Accept" to "text/html",
                    "Origin" to "https://${SchoolEndpoints.CAS_HOST}",
                    "User-Agent" to SchoolEndpoints.DEFAULT_USER_AGENT
                ),
                body = encodedBody.toByteArray(Charsets.UTF_8),
                bodyLimit = 2 * 1024 * 1024
            ),
            jar = jar,
            carriesPassword = true
        )

        return when (post.status) {
            302, 303 -> {
                val location = post.firstHeader("Location")?.trim()
                val uri = location?.let { runCatching { URI(it) }.getOrNull() }
                if (uri == null || !uri.scheme.equals("https", ignoreCase = true) ||
                    !uri.host.equals(SchoolEndpoints.PORTAL_HOST, ignoreCase = true)
                ) {
                    throw SchoolLoginFailure.CannotLoginDirectly(SchoolLoginBlock.UNKNOWN)
                }
                val ticket = CasTicket.extract(location)
                    ?: throw SchoolLoginFailure.CannotLoginDirectly(SchoolLoginBlock.UNKNOWN)
                val token = CasTicketClaims.portalToken(ticket, obtainedAtMs = nowMs())
                    ?: throw SchoolLoginFailure.CannotLoginDirectly(SchoolLoginBlock.UNKNOWN)
                val exp = token.expiresAtMs
                if (exp != null && exp <= nowMs()) {
                    throw SchoolLoginFailure.CannotLoginDirectly(SchoolLoginBlock.UNKNOWN)
                }
                token
            }
            200, 401 -> throw CasPage.classify(CasPage.errors(post.body))
            in 500..599 -> throw SchoolLoginFailure.NoAnswer()
            else -> throw SchoolLoginFailure.CannotLoginDirectly(SchoolLoginBlock.UNKNOWN)
        }
    }

    private suspend fun send(
        request: RawHttpRequest,
        jar: CasCookieJar,
        carriesPassword: Boolean
    ): RawHttpResponse {
        val headers = LinkedHashMap(request.headers)
        jar.header()?.let { headers["Cookie"] = it }
        val response = try {
            transport.send(request.copy(headers = headers))
        } catch (e: CancellationException) {
            if (carriesPassword) throw SchoolLoginFailure.NoAnswer()
            throw e
        } catch (e: SocketTimeoutException) {
            throw if (carriesPassword) SchoolLoginFailure.NoAnswer() else SchoolLoginFailure.Offline()
        } catch (e: SSLException) {
            throw if (carriesPassword) SchoolLoginFailure.NoAnswer() else SchoolLoginFailure.Offline()
        } catch (e: IOException) {
            throw if (carriesPassword) SchoolLoginFailure.NoAnswer() else SchoolLoginFailure.Offline()
        } catch (_: Exception) {
            throw if (carriesPassword) SchoolLoginFailure.NoAnswer() else SchoolLoginFailure.Offline()
        }
        jar.take(response, request.url)
        return response
    }
}

/** Single-login in-memory cookie jar scoped strictly to `cas.gdbtu.edu.cn`. */
internal class CasCookieJar {
    private val cookies = linkedMapOf<String, String>()

    fun header(): String? =
        if (cookies.isEmpty()) null else cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    fun take(response: RawHttpResponse, requestUrl: String) {
        val host = runCatching { URI(requestUrl).host }.getOrNull() ?: return
        if (!host.equals(SchoolEndpoints.CAS_HOST, ignoreCase = true)) return
        for (setCookie in response.allHeaders("Set-Cookie")) {
            val pair = setCookie.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val name = pair.substring(0, eq).trim()
            val value = pair.substring(eq + 1).trim()
            if (name.isNotEmpty()) {
                if (value.isEmpty()) cookies.remove(name) else cookies[name] = value
            }
        }
    }
}

/** CAS HTML form & refusal classifier mirroring iOS `CASPage`. */
internal object CasPage {
    fun execution(body: ByteArray): String? {
        val html = body.toString(Charsets.UTF_8)
        val formIdx = html.indexOf("id=\"fm1\"")
        if (formIdx < 0) return null
        val nameIdx = html.indexOf("name=\"execution\"", startIndex = formIdx + 8)
        if (nameIdx < 0) return null
        val windowEnd = minOf(html.length, nameIdx + 16 + 16 * 1024)
        val tag = html.substring(nameIdx + 16, windowEnd)
        val openIdx = tag.indexOf("value=\"")
        if (openIdx < 0) return null
        val valueStart = openIdx + 7
        val closeIdx = tag.indexOf('"', startIndex = valueStart)
        if (closeIdx <= valueStart) return null
        val value = tag.substring(valueStart, closeIdx)
        return if (value.isNotEmpty() && value.length < 16 * 1024) value else null
    }

    fun errors(body: ByteArray): List<String>? {
        val html = body.toString(Charsets.UTF_8)
        return scriptErrors(html) ?: markupErrors(html)
    }

    private val scriptErrorsStart = Regex("""var\s+errors\s*=\s*\[""")

    private fun scriptErrors(html: String): List<String>? {
        val match = scriptErrorsStart.find(html) ?: return null
        val arrayStart = match.range.last
        var depth = 0
        var inString = false
        var escaped = false
        var end = -1
        for (i in arrayStart until html.length) {
            val c = html[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '[', '{' -> depth++
                ']', '}' -> {
                    depth--
                    if (depth == 0) {
                        end = i
                        break
                    }
                }
            }
        }
        if (depth != 0 || end < 0 || html[end] != ']') return null
        val literal = html.substring(arrayStart, end + 1)
        val parsed = runCatching { JSONTokener(literal).nextValue() }.getOrNull() ?: return null
        val out = mutableListOf<String>()
        fun collect(v: Any?) {
            when (v) {
                is String -> out.add(v)
                is JSONArray -> for (i in 0 until v.length()) collect(v.opt(i))
                is JSONObject -> {
                    val keys = mutableListOf<String>()
                    val it = v.keys()
                    while (it.hasNext()) keys.add(it.next())
                    keys.sorted().forEach { collect(v.opt(it)) }
                }
            }
        }
        collect(parsed)
        return out
    }

    private val openTagRegex = Regex("""<([A-Za-z][A-Za-z0-9]*)\b([^>]*)>""")
    private val ignoredTags = setOf("script", "style", "input", "meta", "link")

    fun markupErrors(html: String): List<String>? {
        val texts = mutableListOf<String>()
        var searchFrom = 0
        while (searchFrom < html.length) {
            val m = openTagRegex.find(html, searchFrom) ?: break
            searchFrom = m.range.last + 1
            val name = m.groupValues[1].lowercase()
            val attrs = m.groupValues[2]
            if (name in ignoredTags || !isErrorElement(attrs)) continue
            val close = closingTag(name, html, searchFrom) ?: continue
            val text = visibleText(html.substring(searchFrom, close))
            if (text.isNotEmpty()) texts.add(text)
            searchFrom = close
        }
        return if (texts.isEmpty()) null else texts
    }

    private fun attribute(name: String, attributes: String): String? {
        val m = Regex("""\b$name\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(attributes)
        return m?.groupValues?.getOrNull(1)
    }

    private fun isErrorElement(attributes: String): Boolean {
        val classes = (attribute("class", attributes) ?: "").lowercase().split(Regex("\\s+"))
        if ("errors" in classes || "alert-danger" in classes) return true
        val id = (attribute("id", attributes) ?: "").lowercase()
        return id == "errormsg" || id.endsWith("errors")
    }

    private fun closingTag(name: String, html: String, from: Int): Int? {
        val regex = Regex("""<(/?)$name\b[^>]*>""", RegexOption.IGNORE_CASE)
        var depth = 1
        for (m in regex.findAll(html, from)) {
            val closing = m.groupValues[1].isNotEmpty()
            val selfClosing = m.value.endsWith("/>")
            if (closing) depth-- else if (!selfClosing) depth++
            if (depth == 0) return m.range.first
        }
        return null
    }

    private val scriptBlock = Regex("""(?is)<script\b.*?</script>""")
    private val styleBlock = Regex("""(?is)<style\b.*?</style>""")
    private val commentBlock = Regex("""(?s)<!--.*?-->""")
    private val anyTag = Regex("""<[^>]*>""")

    fun visibleText(html: String): String {
        var s = html
        s = scriptBlock.replace(s, " ")
        s = styleBlock.replace(s, " ")
        s = commentBlock.replace(s, " ")
        s = anyTag.replace(s, " ")
        s = s.replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
        return s.trim().replace(Regex("\\s+"), " ")
    }

    private val blockers = listOf(
        "验证码", "captcha", "已锁定", "已被锁定", "已冻结", "已被冻结",
        "安全验证", "二次", "频繁", "次数过多", "is locked", "has been locked", "account locked"
    )
    private val wrongWords = listOf(
        "账号或密码", "用户名或密码", "帐号或密码", "账号或者密码", "用户名或者密码", "帐号或者密码",
        "密码错误", "密码不正确", "账号不存在", "用户不存在", "invalid credentials", "bad credentials"
    )
    private val softBlockers = listOf("锁定", "冻结", "异常", "短信", "手机", "邮箱", "lock")
    private val vagueWrongWords = listOf("认证失败", "登录失败")

    private val lockWords = listOf("锁定", "冻结", "次数过多", "is locked", "has been locked", "account locked")
    private val passwordChangeWords = listOf(
        "修改密码", "更改密码", "重置密码", "密码已过期", "密码过期",
        "弱密码", "初始密码", "激活", "change your password", "password expired"
    )
    private val mfaWords = listOf("二次", "安全验证", "短信", "手机", "邮箱", "多因素", "动态码", "mfa")
    private val captchaWords = listOf("验证码", "captcha")

    fun classify(errors: List<String>?): SchoolLoginFailure {
        val text = (errors ?: emptyList()).joinToString(" ")
        if (text.isEmpty()) return SchoolLoginFailure.CannotLoginDirectly(SchoolLoginBlock.UNKNOWN)
        fun has(words: List<String>) = words.any { text.contains(it, ignoreCase = true) }
        return when {
            has(blockers) -> SchoolLoginFailure.CannotLoginDirectly(block(errors))
            has(wrongWords) -> SchoolLoginFailure.WrongCredentials()
            has(softBlockers) -> SchoolLoginFailure.CannotLoginDirectly(block(errors))
            has(vagueWrongWords) -> SchoolLoginFailure.WrongCredentials()
            else -> SchoolLoginFailure.CannotLoginDirectly(block(errors))
        }
    }

    fun block(errors: List<String>?): SchoolLoginBlock {
        val text = (errors ?: emptyList()).joinToString(" ")
        fun has(words: List<String>) = words.any { text.contains(it, ignoreCase = true) }
        return when {
            has(lockWords) -> SchoolLoginBlock.LOCKED
            has(passwordChangeWords) -> SchoolLoginBlock.PASSWORD_CHANGE
            has(mfaWords) -> SchoolLoginBlock.MFA
            has(captchaWords) -> SchoolLoginBlock.CAPTCHA
            else -> SchoolLoginBlock.UNKNOWN
        }
    }
}

/** RSA PKCS#1 v1.5 password encryption: `"__RSA__" + base64(ciphertext)`. */
internal object CasPassword {
    private val rsaAlgId = byteArrayOf(
        0x30, 0x0D,
        0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x01,
        0x05, 0x00
    )

    fun encrypt(password: String, publicKeyPem: ByteArray): String? {
        val pemText = publicKeyPem.toString(Charsets.UTF_8)
        val der = decodePemDer(pemText) ?: return null
        val publicKey = parseRsaPublicKey(der) ?: return null
        val cipher = runCatching {
            Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.ENCRYPT_MODE, publicKey) }
        }.getOrNull() ?: return null
        val sealed = runCatching { cipher.doFinal(password.toByteArray(Charsets.UTF_8)) }.getOrNull() ?: return null
        return "__RSA__" + PureBase64.encode(sealed)
    }

    private fun decodePemDer(text: String): ByteArray? {
        val body = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("-----") }
            .joinToString("")
            .filterNot { it.isWhitespace() }
        if (body.isEmpty()) return null
        return PureBase64.decode(body)
    }

    private fun parseRsaPublicKey(der: ByteArray): PublicKey? {
        val factory = KeyFactory.getInstance("RSA")
        runCatching { return factory.generatePublic(X509EncodedKeySpec(der)) }
        // Fallback: wrap raw PKCS#1 RSAPublicKey into SubjectPublicKeyInfo (X.509)
        if (der.isEmpty() || der[0] != 0x30.toByte()) return null
        val bitString = derTag(0x03, byteArrayOf(0x00) + der)
        val spki = derTag(0x30, rsaAlgId + bitString)
        return runCatching { factory.generatePublic(X509EncodedKeySpec(spki)) }.getOrNull()
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val len = content.size
        val lenBytes = when {
            len < 0x80 -> byteArrayOf(len.toByte())
            len <= 0xFF -> byteArrayOf(0x81.toByte(), len.toByte())
            len <= 0xFFFF -> byteArrayOf(0x82.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte())
            else -> byteArrayOf(
                0x83.toByte(),
                (len shr 16).toByte(),
                ((len shr 8) and 0xFF).toByte(),
                (len and 0xFF).toByte()
            )
        }
        return byteArrayOf(tag.toByte()) + lenBytes + content
    }
}

internal object CasTicket {
    fun extract(url: String): String? = queryParam(url, "ticket")?.takeIf { it.isNotEmpty() }

    fun queryParam(url: String, key: String): String? {
        val rawQuery = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val name = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrNull() ?: continue
            if (name == key) {
                return runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrNull()
            }
        }
        return null
    }
}

/** Local JWT payload decoder for CAS ticket -> PortalToken (`idToken` + `exp`). */
internal object CasTicketClaims {
    fun portalToken(ticket: String, obtainedAtMs: Long? = null): PortalToken? {
        val claims = payload(ticket) ?: return null
        val idToken = claims.jsonText("idToken").takeIf { it.isNotEmpty() } ?: return null
        val expSec = readExpSeconds(payload(idToken)) ?: readExpSeconds(claims)
        return PortalToken(
            value = idToken,
            expiresAtMs = expSec?.times(1000L),
            obtainedAtMs = obtainedAtMs
        )
    }

    private fun readExpSeconds(obj: JSONObject?): Long? {
        if (obj == null || !obj.has("exp") || obj.isNull("exp")) return null
        return when (val v = obj.opt("exp")) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull()
            else -> null
        }
    }

    fun payload(jwt: String): JSONObject? {
        val parts = jwt.split('.')
        if (parts.size != 3) return null
        val b64 = parts[1].replace('-', '+').replace('_', '/')
        val bytes = PureBase64.decode(b64) ?: return null
        return runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }.getOrNull()
    }
}

/** Pure-Kotlin Base64 encoder/decoder safe for both Android API 23+ and JVM unit tests. */
internal object PureBase64 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val DECODE_TABLE = IntArray(128) { -1 }.apply {
        ALPHABET.forEachIndexed { idx, c -> this[c.code] = idx }
    }

    fun encode(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val has1 = i + 1 < data.size
            val has2 = i + 2 < data.size
            val b1 = if (has1) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) data[i + 2].toInt() and 0xFF else 0
            sb.append(ALPHABET[(b0 shr 2) and 0x3F])
            sb.append(ALPHABET[((b0 shl 4) or (b1 shr 4)) and 0x3F])
            sb.append(if (has1) ALPHABET[((b1 shl 2) or (b2 shr 6)) and 0x3F] else '=')
            sb.append(if (has2) ALPHABET[b2 and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun decode(input: String): ByteArray? {
        val clean = input.filterNot { it.isWhitespace() }
        if (clean.isEmpty()) return ByteArray(0)
        val padded = when (clean.length % 4) {
            0 -> clean
            2 -> "$clean=="
            3 -> "$clean="
            else -> return null
        }
        val out = ByteArrayOutputStream(padded.length * 3 / 4)
        var i = 0
        while (i < padded.length) {
            val c0 = padded[i]; val c1 = padded[i + 1]; val c2 = padded[i + 2]; val c3 = padded[i + 3]
            val v0 = if (c0.code < 128) DECODE_TABLE[c0.code] else -1
            val v1 = if (c1.code < 128) DECODE_TABLE[c1.code] else -1
            if (v0 < 0 || v1 < 0) return null
            val v2 = if (c2 == '=') -2 else if (c2.code < 128) DECODE_TABLE[c2.code] else -1
            val v3 = if (c3 == '=') -2 else if (c3.code < 128) DECODE_TABLE[c3.code] else -1
            if (v2 == -1 || v3 == -1) return null
            if (v2 == -2 && v3 != -2) return null
            out.write(((v0 shl 2) or (v1 shr 4)) and 0xFF)
            if (v2 != -2) out.write(((v1 shl 4) or (v2 shr 2)) and 0xFF)
            if (v3 != -2) out.write(((v2 shl 6) or v3) and 0xFF)
            i += 4
        }
        return out.toByteArray()
    }
}
