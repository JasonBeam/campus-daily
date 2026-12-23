package com.beamjason.xiaorichang.net

import android.content.Context
import android.net.Uri
import android.net.http.SslError
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import com.beamjason.xiaorichang.data.ExamReportParser
import com.beamjason.xiaorichang.data.TimetableParser
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI

internal class TimetableCredentialsRejectedException(message: String) : IllegalStateException(message)

internal enum class TimetableRequest(val title: String, val asset: String) {
    COURSES("课表", "TimetableReport.js"), EXAMS("考表", "TimetableExamReport.js");

    companion object {
        fun read(value: String?) = entries.firstOrNull { it.name == value } ?: COURSES
    }
}

internal object TimetableSync {
    private const val VPN_HOST = "vpn.gdbtu.edu.cn"
    private const val CAS_HOST = "cas.gdbtu.edu.cn"
    // WrdVPN AES-128-CFB ("wrdvpnisthebest!") ciphertext for gsjwc.gdbtu.edu.cn and cas.gdbtu.edu.cn.
    private val wrdvpnIvHex = "wrdvpnisthebest!".toByteArray(Charsets.US_ASCII).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    private val ACADEMIC_ORIGIN = "https://$VPN_HOST/https/${wrdvpnIvHex}f7e44b8b247e6f547c1c9ce29d51367b5c4e"
    internal val CAS_PROXY_HEX = "${wrdvpnIvHex}f3f652d220346a446b468ca88d1b203b"
    private val hosts = setOf(VPN_HOST, CAS_HOST, "gsjwc.gdbtu.edu.cn", "gsjw.gdbtu.edu.cn")
    private val proxyCasLogin = Regex("^/https/$CAS_PROXY_HEX/cas/login/?$", RegexOption.IGNORE_CASE)
    private val vpnProxiedPrefix = Regex("^/+(?:https?|wss?)(?:-\\d+)?(?:/|$)", RegexOption.IGNORE_CASE)

    internal fun schoolUrl(scheme: String?, host: String?, encodedUserInfo: String?, port: Int): Boolean =
        scheme.equals("https", ignoreCase = true) &&
            host?.lowercase() in hosts &&
            encodedUserInfo == null &&
            (port == -1 || port == 443)

    internal fun schoolUrl(uri: Uri): Boolean =
        schoolUrl(uri.scheme, uri.host, uri.encodedUserInfo, uri.port)

    internal fun schoolUrl(rawUrl: String): Boolean = runCatching {
        val parsed = URI(rawUrl)
        schoolUrl(parsed.scheme, parsed.host, parsed.rawUserInfo, parsed.port)
    }.getOrDefault(false)

    internal fun canFill(scheme: String?, host: String?, encodedUserInfo: String?, port: Int, path: String?): Boolean {
        if (!schoolUrl(scheme, host, encodedUserInfo, port)) return false
        val normalizedPath = path.orEmpty()
        return when (host?.lowercase()) {
            CAS_HOST -> normalizedPath.trimEnd('/') == "/cas/login"
            VPN_HOST -> proxyCasLogin.matches(normalizedPath) || !vpnProxiedPrefix.containsMatchIn(normalizedPath)
            else -> false
        }
    }

    internal fun canFill(uri: Uri): Boolean =
        canFill(uri.scheme, uri.host, uri.encodedUserInfo, uri.port, uri.path)

    internal fun canFill(rawUrl: String): Boolean = runCatching {
        val parsed = URI(rawUrl)
        canFill(parsed.scheme, parsed.host, parsed.rawUserInfo, parsed.port, parsed.path)
    }.getOrDefault(false)

    internal fun jsQuote(value: String): String = JSONObject.quote(value)
        .replace("\u2028", "\\u2028")
        .replace("\u2029", "\\u2029")

    suspend fun sync(
        context: Context,
        saved: SchoolAccount,
        request: TimetableRequest,
        isolated: Boolean = false,
        onProgress: (String) -> Unit
    ): Result<JSONObject> {
        val password = saved.password?.takeIf(String::isNotEmpty)
            ?: return failure("请先登录学校账号并勾选保存在本机")
        val (login, report) = withContext(Dispatchers.IO) {
            context.assets.open("TimetableLogin.js").bufferedReader().use { it.readText() } to
                context.assets.open(request.asset).bufferedReader().use { it.readText() }
        }
        return withContext(Dispatchers.Main) {
            val web = WebView(context)
            val cookies = CookieManager.getInstance()
            try {
                // Always start from a clean WebView session (both isolated API 28+ and legacy API < 28)
                // so no previous account cookies or storage can leak across runs.
                clearAllCookies(cookies)
                WebStorage.getInstance().deleteAllData()
                web.clearCache(true)

                var error: String? = null
                var unauthorizedAt = 0L
                web.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        unauthorizedAt = 0L
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) {
                            return !(request.url.toString() == "about:blank" || schoolUrl(request.url))
                        }
                        if (schoolUrl(request.url)) return false
                        error = "学校登录跳转到了未识别的页面"
                        return true
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (!request.isForMainFrame) return
                        if (response.statusCode == 401 && canFill(request.url)) {
                            // WebVPN can return its sign-in page with a 401 status before redirection or sign-in.
                            unauthorizedAt = android.os.SystemClock.elapsedRealtime()
                        } else {
                            error = "学校服务暂不可用（HTTP ${response.statusCode}）"
                        }
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                        if (request.isForMainFrame) error = "连接教务失败，请检查网络后再试"
                    }

                    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, sslError: SslError) {
                        handler.cancel()
                        error = "学校服务安全证书校验失败，已停止连接"
                    }
                }
                web.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean = true
                }
                web.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    setSupportMultipleWindows(false)
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                }
                cookies.setAcceptThirdPartyCookies(web, false)
                web.layout(0, 0, 1280, 900)
                web.loadUrl("https://$VPN_HOST/")
                val form = "((savedUsername, savedPassword) => {$login})"

                withTimeoutOrNull(if (request == TimetableRequest.EXAMS) 100_000 else 75_000) {
                    var submitted = false
                    var enteredAcademic = false
                    var submissionTime = 0L
                    var sharedPortalWaits = 0
                    while (true) {
                        delay(850)
                        error?.let { return@withTimeoutOrNull failure(it) }
                        val uri = web.url?.let(Uri::parse)?.takeIf(::schoolUrl) ?: continue
                        val loginStage = if (canFill(uri)) web.query("$form()") else "other"
                        when (loginStage) {
                            "verification" -> return@withTimeoutOrNull failure("学校要求额外验证，请先在学校官网登录处理后重试")
                            "rejected" -> return@withTimeoutOrNull Result.failure(
                                TimetableCredentialsRejectedException("学校拒绝了登录，请检查账号状态和本机保存的密码")
                            )
                            "login" -> {
                                if (submitted) {
                                    if (android.os.SystemClock.elapsedRealtime() - submissionTime > 15_000) {
                                        return@withTimeoutOrNull failure("学校未确认自动登录，请检查账号状态后重试")
                                    }
                                    continue
                                }
                                if (web.url?.let(Uri::parse)?.let(::canFill) != true) continue
                                val result = web.query("$form(${jsQuote(saved.account)},${jsQuote(password)})")
                                if (result != "submitted") return@withTimeoutOrNull failure("学校登录表单有变动，请稍后重试")
                                submitted = true
                                submissionTime = android.os.SystemClock.elapsedRealtime()
                                onProgress("正在登录学校统一身份认证")
                                continue
                            }
                        }
                        if (unauthorizedAt != 0L && android.os.SystemClock.elapsedRealtime() - unauthorizedAt > 12_000) {
                            return@withTimeoutOrNull failure("学校 WebVPN 未提供可用的登录页（HTTP 401）")
                        }
                        val path = uri.path.orEmpty()
                        val vpnPortal = uri.host == VPN_HOST && !vpnProxiedPrefix.containsMatchIn(path)
                        if (!submitted) {
                            // A shared WebView profile can contain another account's session. Require this run's login.
                            if (!isolated && vpnPortal && ++sharedPortalWaits >= 12) {
                                return@withTimeoutOrNull failure("当前教务会话未重新验证，请退出学校 WebVPN 后重试")
                            }
                            continue
                        }
                        if (!enteredAcademic && vpnPortal) {
                            enteredAcademic = true
                            onProgress("正在进入教务系统")
                            web.loadUrl("$ACADEMIC_ORIGIN/caslogin")
                            continue
                        }
                        if (!uri.toString().startsWith("$ACADEMIC_ORIGIN/")) continue
                        val payload = web.query(report)?.takeIf(String::isNotEmpty)?.let { raw ->
                            runCatching { JSONObject(raw) }.getOrNull()
                        } ?: continue
                        when (payload.optString("stage")) {
                            "timetable" -> onProgress("正在读取本学期课表")
                            "exams" -> onProgress("正在读取本学期考试安排")
                            "examError" -> return@withTimeoutOrNull failure("未能完整读取考试轮次，已保留本机考表")
                            "examReport" -> {
                                val snapshot = withContext(Dispatchers.Default) {
                                    runCatching { ExamReportParser.read(payload, System.currentTimeMillis()) }.getOrNull()
                                }
                                return@withTimeoutOrNull snapshot?.let { Result.success(it.json()) }
                                    ?: failure("教务返回的考表格式有变动，已保留本机考表")
                            }
                            "report" -> {
                                val snapshot = withContext(Dispatchers.Default) {
                                    runCatching { TimetableParser.read(payload, System.currentTimeMillis()) }.getOrNull()
                                }
                                return@withTimeoutOrNull snapshot?.let { Result.success(it.json()) }
                                    ?: failure("教务返回的课表格式有变动，未覆盖本机课表")
                            }
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    failure("课表同步未完成")
                } ?: failure("教务响应超时，请稍后再试")
            } finally {
                withContext(NonCancellable) {
                    web.stopLoading()
                    web.webViewClient = WebViewClient()
                    web.clearHistory()
                    web.clearCache(true)
                    WebStorage.getInstance().deleteAllData()
                    clearAllCookies(cookies)
                    web.destroy()
                }
            }
        }
    }

    private fun failure(reason: String): Result<JSONObject> = Result.failure(IllegalStateException(reason))

    private suspend fun clearAllCookies(cookies: CookieManager) {
        withTimeoutOrNull(3_000L) {
            suspendCancellableCoroutine { pending ->
                cookies.removeAllCookies { if (pending.isActive) pending.resume(Unit) }
            }
        }
        cookies.flush()
    }

    private suspend fun WebView.query(script: String): String? = suspendCancellableCoroutine { pending ->
        evaluateJavascript(script) { raw ->
            if (pending.isActive) pending.resume(runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull())
        }
    }
}
