package com.beamjason.xiaorichang.data

import android.content.Context
import com.beamjason.xiaorichang.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class UpdateState(
    val enabled: Boolean = true,
    val checking: Boolean = false,
    val message: String = "联网检查正式版与内测通道，可选择直接下载安装。",
    val url: String? = null,
    val prompt: Boolean = false,
    val failed: Boolean = false,
    // 自托管更新：可直接下载安装的新版本信息（仅当自托管 manifest 比本地新且带 APK 直链时存在）
    val packageUrl: String? = null,
    val packageSha256: String? = null,
    val packageSize: Long = 0,
    val latestCode: Int = 0,
    // 下载状态机
    val downloading: Boolean = false,
    val progress: Int = 0,
    val downloadError: String? = null,
    val readyToInstall: Boolean = false
)

data class AndroidRelease(val tag: String, val url: String, val code: Int, val json: String)

/**
 * 自托管更新清单，形如：
 * {
 *   "versionCode": 32,
 *   "versionName": "0.3.0-alpha30",
 *   "tag_name": "v0.3.0-alpha30",          // 可选，兼容 GitHub 风格
 *   "apk_url": "https://[DOMAIN]/campus-daily/CampusDaily-0.3.0-alpha30-code32-release.apk",
 *   "sha256": "…64 hex…",                   // 可选但强烈建议
 *   "size": 12345678                         // 可选，字节
 * }
 * 也接受包一层 "release" / "android" 的写法。
 */
data class SelfHostedRelease(
    val versionCode: Int,
    val versionName: String,
    val tag: String,
    val apkUrl: String,
    val sha256: String?,
    val size: Long,
    val json: String
)

fun readSelfHostedRelease(root: JSONObject, expectedHost: String? = null): SelfHostedRelease {
    val obj = root.optJSONObject("release") ?: root.optJSONObject("android") ?: root
    val code = obj.optInt("versionCode", obj.optInt("version_code", 0))
    require(code > 0) { "自托管清单缺少有效 versionCode" }
    val apk = obj.optString("apk_url", obj.optString("apkUrl", "")).trim()
    val u = URI(apk)
    require(u.scheme == "https" && u.host != null && u.userInfo == null && u.port == -1 && u.fragment == null) { "APK 地址必须是标准 https 地址" }
    if (expectedHost != null) {
        require(u.host.equals(expectedHost, ignoreCase = true)) { "APK 下载域名与更新源不一致" }
    }
    require(apk.substringBefore('?').endsWith(".apk", ignoreCase = true)) { "APK 地址需指向 .apk 文件" }
    val sha = obj.optString("sha256", "").trim().lowercase().takeIf { it.matches(Regex("[0-9a-f]{64}")) }
        ?: error("自托管清单缺少有效 sha256")
    val size = obj.optLong("size", obj.optLong("bytes", 0)).coerceAtLeast(0)
    val name = obj.optString("versionName", obj.optString("version_name", "v$code")).ifBlank { "v$code" }
    val tag = obj.optString("tag_name", obj.optString("tag", "v$name")).ifBlank { "v$name" }
    return SelfHostedRelease(code, name, tag, apk, sha, size, root.toString())
}

/**
 * 自托管更新源。与 GitHub 通道完全独立：它优先返回可直接安装的 APK，
 * 失败时返回 null，由调用方决定是否回退到仅提示的 GitHub 通道。
 */
suspend fun loadSelfHostedUpdate(manifestUrl: String, fetch: suspend (String) -> ByteArray): SelfHostedRelease? {
    kotlinx.coroutines.currentCoroutineContext().ensureActive()
    return try {
        val manifestHost = URI(manifestUrl).host
        require(!manifestHost.isNullOrBlank())
        val bytes = fetch(manifestUrl)
        require(bytes.size <= 524288)
        readSelfHostedRelease(JSONObject(bytes.toString(Charsets.UTF_8)), expectedHost = manifestHost)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

suspend fun loadAndroidUpdate(fetch: suspend (String) -> ByteArray): AndroidRelease {
    val sources = listOf("https://api.github.com/repos/JasonBeam/campus-daily/releases/latest", "https://jasonbeam.github.io/campus-daily/updates.json")
    var failure: Exception = IllegalStateException("更新服务不可用")
    for (source in sources) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        try {
            val bytes = fetch(source); require(bytes.size <= 524288)
            return readAndroidRelease(JSONObject(bytes.toString(Charsets.UTF_8)))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        }
    }
    throw failure
}

fun readAndroidRelease(root: JSONObject): AndroidRelease {
    require(!root.optBoolean("draft") && !root.optBoolean("prerelease"))
    val tag = root.getString("tag_name"); require(tag.matches(Regex("v[0-9]+\\.[0-9]+\\.[0-9]+")))
    val url = root.getString("html_url"); val u = URI(url)
    require(u.scheme == "https" && u.host == "github.com" && u.userInfo == null && u.port == -1 && u.query == null && u.fragment == null && u.path == "/JasonBeam/campus-daily/releases/tag/$tag")
    val assets = root.getJSONArray("assets"); val pattern = Regex("CampusDaily-.+-code([0-9]+)-(debug|release)\\.apk")
    val code = (0 until assets.length()).mapNotNull { pattern.matchEntire(assets.getJSONObject(it).optString("name"))?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull() ?: 0
    require(code > 0)
    return AndroidRelease(tag, url, code, root.toString())
}

class AppUpdates(context: Context) {
    private val prefs = context.getSharedPreferences("app.updates", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(UpdateState(enabled = prefs.getBoolean("enabled", true)))
    val state = mutable.asStateFlow()
    private var lastSuccess = 0L
    private var lastFailure = 0L
    init {
        val cached = runCatching { readAndroidRelease(JSONObject(prefs.getString("cached", null) ?: error("no cache"))) }.getOrNull()
        if (cached != null) mutable.update { it.copy(url = if (cached.code > BuildConfig.VERSION_CODE) cached.url else null, message = "上次更新信息已保留，联网检查后确认最新版本。") }
    }
    fun setEnabled(value: Boolean) { prefs.edit().putBoolean("enabled", value).apply(); mutable.update { it.copy(enabled = value, prompt = false) } }
    fun dismiss() { mutable.update { it.copy(prompt = false) } }

    // 下载状态回调由 UI 层注入（实际下载在 ApkInstaller 中做，避免数据层持有 Activity）
    fun markDownloading() { mutable.update { it.copy(downloading = true, progress = 0, downloadError = null, readyToInstall = false) } }
    fun updateProgress(pct: Int) { mutable.update { it.copy(progress = pct.coerceIn(0, 100)) } }
    fun markDownloadFailed(reason: String) { mutable.update { it.copy(downloading = false, downloadError = reason, progress = 0) } }
    fun markReadyToInstall() { mutable.update { it.copy(downloading = false, progress = 100, readyToInstall = true, downloadError = null) } }

    suspend fun check(manual: Boolean = false) {
        val now = System.currentTimeMillis()
        if (mutable.value.checking || !manual && (!mutable.value.enabled || now - lastSuccess < 21_600_000 || now - lastFailure < 60_000)) return
        mutable.update { it.copy(checking = true, failed = false, downloadError = null) }
        try {
            // 先尝试自托管通道（可直接下载安装），成功后比对版本号。
            val selfHosted = withContext(Dispatchers.IO) {
                loadSelfHostedUpdate(SELF_HOSTED_MANIFEST) { source -> httpGet(source) }
            }
            if (selfHosted != null) {
                lastSuccess = now; lastFailure = 0
                val newer = selfHosted.versionCode > BuildConfig.VERSION_CODE
                val identity = "selfhost:${selfHosted.tag}:${selfHosted.versionCode}"
                val prompt = newer && !manual && prefs.getString("prompt", null) != identity
                if (prompt) prefs.edit().putString("prompt", identity).apply()
                prefs.edit().putLong("checkedAt", now).apply()
                mutable.update {
                    it.copy(
                        checking = false,
                        url = if (newer) selfHosted.apkUrl else null,
                        packageUrl = if (newer) selfHosted.apkUrl else null,
                        packageSha256 = selfHosted.sha256,
                        packageSize = selfHosted.size,
                        latestCode = selfHosted.versionCode,
                        prompt = prompt,
                        message = if (newer) "发现 ${selfHosted.versionName}（版本号 ${selfHosted.versionCode}），可直接下载安装。" else "当前已是最新版本。"
                    )
                }
                return
            }
            // 自托管不可用时回退到 GitHub 提示通道（只提示，不自动安装）。
            val release = withContext(Dispatchers.IO) { loadAndroidUpdate { source -> httpGet(source) } }
            lastSuccess = now; lastFailure = 0
            prefs.edit().putString("cached", release.json).putLong("checkedAt", now).apply()
            val newer = release.code > BuildConfig.VERSION_CODE; val identity = "${release.tag}:${release.code}"
            val prompt = newer && !manual && prefs.getString("prompt", null) != identity
            if (prompt) prefs.edit().putString("prompt", identity).apply()
            mutable.update {
                it.copy(
                    checking = false,
                    url = if (newer) release.url else null,
                    packageUrl = null,
                    packageSha256 = null,
                    packageSize = 0,
                    latestCode = release.code,
                    prompt = prompt,
                    message = if (newer) "发现 ${release.tag}，可查看更新说明与安装包。" else "当前已是最新正式版或更新的测试版本。"
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            mutable.update { it.copy(checking = false) }; throw e
        } catch (_: Exception) {
            lastFailure = now
            val checked = prefs.getLong("checkedAt", 0)
            val detail = if (checked > 0) "；已保留上次（${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(checked))}）的结果" else ""
            mutable.update { it.copy(checking = false, failed = true, message = "暂时连不上更新服务$detail，可直接打开下载页查看版本。") }
        }
    }

    private fun httpGet(source: String): ByteArray {
        val c = URL(source).openConnection() as HttpsURLConnection
        c.instanceFollowRedirects = false; c.connectTimeout = 5_000; c.readTimeout = 5_000
        c.setRequestProperty("Accept", "application/json, application/vnd.github+json")
        c.setRequestProperty("User-Agent", "CampusDaily")
        try { kotlin.check(c.responseCode == 200); return c.inputStream.use { it.readBytesLimited() } } finally { c.disconnect() }
    }

    private fun java.io.InputStream.readBytesLimited(): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
        while (true) { val n = read(buffer); if (n < 0) break; kotlin.check(out.size() + n <= 524288); out.write(buffer, 0, n) }
        return out.toByteArray()
    }

    companion object {
        // 自托管更新清单地址。发布方只改这一处域名/路径即可切换。
        const val SELF_HOSTED_MANIFEST = "https://arousx.fun/campus-daily/update.json"
    }
}
