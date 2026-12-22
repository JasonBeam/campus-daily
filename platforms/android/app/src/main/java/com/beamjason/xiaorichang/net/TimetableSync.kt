package com.beamjason.xiaorichang.net

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.ConsoleMessage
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

internal enum class TimetableRequest(val title: String, val asset: String) {
    COURSES("课表", "TimetableReport.js"), EXAMS("考表", "TimetableExamReport.js");

    companion object {
        fun read(value: String?) = entries.firstOrNull { it.name == value } ?: COURSES
    }
}

internal object TimetableSync {
    private const val VPN_HOST = "vpn.gdbtu.edu.cn"
    private const val CAS_HOST = "cas.gdbtu.edu.cn"
    private const val ACADEMIC_ORIGIN = "https://$VPN_HOST/https/77726476706e69737468656265737421f7e44b8b247e6f547c1c9ce29d51367b5c4e"
    private val hosts = setOf(VPN_HOST, CAS_HOST, "gsjwc.gdbtu.edu.cn", "gsjw.gdbtu.edu.cn")
    private val proxyCasLogin = Regex("/https/[a-fA-F0-9]+/cas/login/?")

    internal fun schoolUrl(uri: Uri): Boolean = uri.scheme == "https" && uri.host in hosts &&
        uri.encodedUserInfo == null && (uri.port == -1 || uri.port == 443)

    private fun canFill(uri: Uri): Boolean {
        if (!schoolUrl(uri)) return false
        val path = uri.path.orEmpty()
        return when (uri.host) {
            CAS_HOST -> path.trimEnd('/') == "/cas/login"
            VPN_HOST -> proxyCasLogin.matches(path) || !path.startsWith("/https/") && !path.startsWith("/http/")
            else -> false
        }
    }

    suspend fun sync(context: Context, saved: SchoolAccount, request: TimetableRequest, isolated: Boolean = false, onProgress: (String) -> Unit): Result<JSONObject> {
        val password = saved.password?.takeIf(String::isNotEmpty)
            ?: return failure("请先登录学校账号并勾选保存在本机")
        val (login, report) = withContext(Dispatchers.IO) {
            context.assets.open("TimetableLogin.js").bufferedReader().use { it.readText() } to
                context.assets.open(request.asset).bufferedReader().use { it.readText() }
        }
        return withContext(Dispatchers.Main) {
            val web = WebView(context)
            try {
                val cookies = CookieManager.getInstance()
                if (isolated) {
                    suspendCancellableCoroutine { pending ->
                        cookies.removeAllCookies { if (pending.isActive) pending.resume(Unit) }
                    }
                } else {
                    clearVpnCookies(cookies)
                }
                var error: String? = null
                var unauthorizedAt = 0L
                web.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        unauthorizedAt = 0L
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame || schoolUrl(request.url)) return false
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
                }
                web.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean = true
                }
                web.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    if (isolated) cacheMode = WebSettings.LOAD_NO_CACHE
                    userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                }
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
                            "rejected" -> return@withTimeoutOrNull failure("学校拒绝了登录，请检查账号状态和本机保存的密码")
                            "login" -> {
                                if (submitted) {
                                    if (android.os.SystemClock.elapsedRealtime() - submissionTime > 15_000) {
                                        return@withTimeoutOrNull failure("学校未确认自动登录，请检查账号状态后重试")
                                    }
                                    continue
                                }
                                val result = web.query("$form(${JSONObject.quote(saved.account)},${JSONObject.quote(password)})")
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
                        val vpnPortal = uri.host == VPN_HOST && !path.startsWith("/https/") && !path.startsWith("/http/")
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
                        val payload = web.query(report)?.takeIf(String::isNotEmpty)?.let { JSONObject(it) } ?: continue
                        when (payload.optString("stage")) {
                            "timetable" -> onProgress("正在读取本学期课表")
                            "exams" -> onProgress("正在读取本学期考试安排")
                            "examError" -> return@withTimeoutOrNull failure("未能完整读取考试轮次，已保留本机考表")
                            "examReport" -> {
                                val snapshot = withContext(Dispatchers.Default) { ExamReportParser.read(payload, System.currentTimeMillis()) }
                                return@withTimeoutOrNull snapshot?.let { Result.success(it.json()) }
                                    ?: failure("教务返回的考表格式有变动，已保留本机考表")
                            }
                            "report" -> {
                                val snapshot = withContext(Dispatchers.Default) { TimetableParser.read(payload, System.currentTimeMillis()) }
                                return@withTimeoutOrNull snapshot?.let { Result.success(it.json()) }
                                    ?: failure("教务返回的课表格式有变动，未覆盖本机课表")
                            }
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    failure("课表同步未完成")
                } ?: failure("教务响应超时，请稍后再试")
            } finally {
                web.stopLoading()
                if (isolated) {
                    // Only this process uses the timetable WebView directory.
                    web.clearHistory()
                    web.clearCache(true)
                    WebStorage.getInstance().deleteAllData()
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                }
                web.destroy()
            }
        }
    }

    private fun failure(reason: String): Result<JSONObject> = Result.failure(IllegalStateException(reason))

    private suspend fun clearVpnCookies(cookies: CookieManager) {
        val url = "https://$VPN_HOST/"
        val names = cookies.getCookie(url).orEmpty().split(';').mapNotNull { pair ->
            pair.substringBefore('=', "").trim().takeIf { it.matches(Regex("[A-Za-z0-9_.-]+")) }
        }
        for (name in names) {
            suspendCancellableCoroutine { pending ->
                cookies.setCookie(url, "$name=; Max-Age=0; Path=/; Secure") { if (pending.isActive) pending.resume(Unit) }
            }
        }
    }

    private suspend fun WebView.query(script: String): String? = suspendCancellableCoroutine { pending ->
        evaluateJavascript(script) { raw ->
            if (pending.isActive) pending.resume(runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull())
        }
    }
}
