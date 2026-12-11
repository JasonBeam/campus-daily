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
    // 自托管更新：可直接下载安装的新版本信息（仅当自托管 manifest 比本地新且不落后于 GitHub 时存在）
    val packageUrl: String? = null,
    val packageSha256: String? = null,
    val packageSize: Long = 0,
    val latestCode: Int = 0,
    // 下载状态机：与已落盘安装包的 versionCode + sha256 强绑定
    val downloading: Boolean = false,
    val progress: Int = 0,
    val downloadError: String? = null,
    val downloadedCode: Int = 0,
    val downloadedSha256: String? = null
) {
    val readyToInstall: Boolean
        get() = !downloading &&
            packageUrl != null &&
            packageSha256 != null &&
            latestCode > 0 &&
            downloadedCode == latestCode &&
            downloadedSha256 != null &&
            downloadedSha256.equals(packageSha256, ignoreCase = true)
}

data class AndroidRelease(val tag: String, val url: String, val code: Int, val json: String)

/**
 * 自托管更新清单，形如：
 * {
 *   "versionCode": 32,
 *   "versionName": "0.3.0-alpha30",
 *   "tag_name": "v0.3.0-alpha30",          // 可选，兼容 GitHub 风格
 *   "apk_url": "https://arousx.fun/campus-daily/CampusDaily-0.3.0-alpha30-code32-release.apk",
 *   "sha256": "…64 hex…",                   // 必填，64 位十六进制 SHA-256
 *   "size": 12345678                         // 可选，字节
 * }
 * 也接受包一层 "release" / "android" 的写法。
 */
data class SelfHostedRelease(
    val versionCode: Int,
    val versionName: String,
    val tag: String,
    val apkUrl: String,
    val sha256: String,
    val size: Long,
    val json: String
)

sealed interface ResolvedUpdate {
    val latestCode: Int
    val newer: Boolean
    val githubFallback: AndroidRelease?

    data class SelfHosted(
        val release: SelfHostedRelease,
        override val newer: Boolean,
        override val githubFallback: AndroidRelease? = null
    ) : ResolvedUpdate {
        override val latestCode: Int get() = release.versionCode
    }

    data class GitHub(
        val release: AndroidRelease,
        override val newer: Boolean
    ) : ResolvedUpdate {
        override val latestCode: Int get() = release.code
        override val githubFallback: AndroidRelease get() = release
    }
}

/**
 * 双通道版本仲裁：
 * - 当两边都可用时，取 versionCode 更高者；同版本优先自托管国内直链。
 * - 若自托管清单落后于 GitHub（包括自托管 <= 本地而 GitHub > 本地），绝不屏蔽 GitHub 新版本。
 * - 若仅一方可用，则使用可用通道。
 */
fun selectPreferredUpdate(
    currentVersionCode: Int,
    selfHosted: SelfHostedRelease?,
    github: AndroidRelease?
): ResolvedUpdate {
    if (selfHosted != null && github != null) {
        return if (github.code > selfHosted.versionCode) {
            ResolvedUpdate.GitHub(github, newer = github.code > currentVersionCode)
        } else {
            ResolvedUpdate.SelfHosted(
                release = selfHosted,
                newer = selfHosted.versionCode > currentVersionCode,
                githubFallback = github
            )
        }
    }
    if (selfHosted != null) {
        return ResolvedUpdate.SelfHosted(
            release = selfHosted,
            newer = selfHosted.versionCode > currentVersionCode
        )
    }
    requireNotNull(github) { "更新服务不可用" }
    return ResolvedUpdate.GitHub(github, newer = github.code > currentVersionCode)
}

suspend fun resolveAndroidUpdate(
    currentVersionCode: Int,
    manifestUrl: String = AppUpdates.SELF_HOSTED_MANIFEST,
    fetch: suspend (String) -> ByteArray
): ResolvedUpdate {
    val selfHosted = loadSelfHostedUpdate(manifestUrl, fetch)
    var githubFailure: Exception? = null
    val github = try {
        loadAndroidUpdate(fetch)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        githubFailure = e
        null
    }
    if (selfHosted == null && github == null) {
        throw githubFailure ?: IllegalStateException("更新服务不可用")
    }
    return selectPreferredUpdate(currentVersionCode, selfHosted, github)
}

fun applyResolvedUpdate(
    current: UpdateState,
    resolved: ResolvedUpdate,
    prompt: Boolean,
    hasMatchingDownload: (versionCode: Int, sha256: String) -> Boolean = { _, _ -> false }
): UpdateState = when (resolved) {
    is ResolvedUpdate.SelfHosted -> {
        val r = resolved.release
        val keepDownload = resolved.newer &&
            current.downloadedCode == r.versionCode &&
            current.downloadedSha256?.equals(r.sha256, ignoreCase = true) == true &&
            hasMatchingDownload(r.versionCode, r.sha256)
        current.copy(
            checking = false,
            failed = false,
            url = if (resolved.newer) r.apkUrl else null,
            packageUrl = if (resolved.newer) r.apkUrl else null,
            packageSha256 = if (resolved.newer) r.sha256 else null,
            packageSize = if (resolved.newer) r.size else 0,
            latestCode = r.versionCode,
            prompt = prompt,
            downloadError = null,
            progress = if (keepDownload) 100 else 0,
            downloadedCode = if (keepDownload) current.downloadedCode else 0,
            downloadedSha256 = if (keepDownload) current.downloadedSha256 else null,
            message = if (resolved.newer) "发现 ${r.versionName}（版本号 ${r.versionCode}），可直接下载安装。" else "当前已是最新版本。"
        )
    }
    is ResolvedUpdate.GitHub -> {
        val r = resolved.release
        current.copy(
            checking = false,
            failed = false,
            url = if (resolved.newer) r.url else null,
            packageUrl = null,
            packageSha256 = null,
            packageSize = 0,
            latestCode = r.code,
            prompt = prompt,
            downloadError = null,
            progress = 0,
            downloadedCode = 0,
            downloadedSha256 = null,
            message = if (resolved.newer) "发现 ${r.tag}，可查看更新说明与安装包。" else "当前已是最新正式版或更新的测试版本。"
        )
    }
}

fun applyDownloadStarted(current: UpdateState): UpdateState =
    current.copy(downloading = true, progress = 0, downloadError = null, downloadedCode = 0, downloadedSha256 = null)

fun applyDownloadCompleted(current: UpdateState, versionCode: Int, sha256: String): UpdateState {
    val matchesCurrentTarget = current.packageUrl != null &&
        current.latestCode == versionCode &&
        current.packageSha256?.equals(sha256, ignoreCase = true) == true
    return if (matchesCurrentTarget) {
        current.copy(
            downloading = false,
            progress = 100,
            downloadError = null,
            downloadedCode = versionCode,
            downloadedSha256 = sha256
        )
    } else {
        current.copy(
            downloading = false,
            progress = 0,
            downloadedCode = 0,
            downloadedSha256 = null
        )
    }
}

fun applyDownloadFailed(current: UpdateState, reason: String): UpdateState =
    current.copy(downloading = false, progress = 0, downloadError = reason, downloadedCode = 0, downloadedSha256 = null)

fun applyDownloadCancelled(current: UpdateState): UpdateState =
    current.copy(downloading = false, progress = 0, downloadedCode = 0, downloadedSha256 = null)

fun applyDownloadInvalidated(current: UpdateState, reason: String? = null): UpdateState =
    current.copy(downloading = false, progress = 0, downloadedCode = 0, downloadedSha256 = null, downloadError = reason)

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
    fun optLabel(primary: String, secondary: String): String {
        val raw = obj.opt(primary)?.takeUnless { it == JSONObject.NULL }
            ?: obj.opt(secondary)?.takeUnless { it == JSONObject.NULL }
        return (raw as? String) ?: ""
    }
    val name = sanitizeManifestLabel(optLabel("versionName", "version_name"), "v$code")
    val tag = sanitizeManifestLabel(optLabel("tag_name", "tag"), "v$name")
    return SelfHostedRelease(code, name, tag, apk, sha, size, root.toString())
}

internal fun sanitizeManifestLabel(raw: String, fallback: String): String {
    val cleaned = raw.filterNot(Char::isISOControl).trim().take(64)
    return cleaned.ifBlank { fallback }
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

class AppUpdates(
    context: Context,
    private val hasValidDownload: (versionCode: Int, sha256: String) -> Boolean = { _, _ -> false },
    private val clearDownloads: () -> Unit = {}
) {
    private val prefs = context.getSharedPreferences("app.updates", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(UpdateState(enabled = prefs.getBoolean("enabled", true)))
    val state = mutable.asStateFlow()
    private var lastSuccess = 0L
    private var lastFailure = 0L
    init {
        // 冷启动时清理旧会话遗留缓存，防止历史安装包被误点安装。
        clearDownloads()
        val cached = runCatching { readAndroidRelease(JSONObject(prefs.getString("cached", null) ?: error("no cache"))) }.getOrNull()
        if (cached != null) mutable.update { it.copy(url = if (cached.code > BuildConfig.VERSION_CODE) cached.url else null, message = "上次更新信息已保留，联网检查后确认最新版本。") }
    }
    fun setEnabled(value: Boolean) { prefs.edit().putBoolean("enabled", value).apply(); mutable.update { it.copy(enabled = value, prompt = false) } }
    fun dismiss() { mutable.update { it.copy(prompt = false) } }

    // 下载状态回调由 UI 层注入（实际下载在 ApkInstaller 中做，避免数据层持有 Activity）
    fun markDownloading() { mutable.update(::applyDownloadStarted) }
    fun updateProgress(pct: Int) { mutable.update { it.copy(progress = pct.coerceIn(0, 100)) } }
    fun markDownloadFailed(reason: String) { mutable.update { applyDownloadFailed(it, reason) } }
    fun markDownloadCancelled() { mutable.update(::applyDownloadCancelled) }
    fun invalidateDownload(reason: String? = null) { mutable.update { applyDownloadInvalidated(it, reason) } }
    fun markReadyToInstall(versionCode: Int, sha256: String): Boolean {
        var accepted = false
        mutable.update {
            val next = applyDownloadCompleted(it, versionCode, sha256)
            accepted = next.readyToInstall
            next
        }
        return accepted
    }

    suspend fun check(manual: Boolean = false) {
        val now = System.currentTimeMillis()
        if (mutable.value.checking || mutable.value.downloading || !manual && (!mutable.value.enabled || now - lastSuccess < 21_600_000 || now - lastFailure < 60_000)) return
        mutable.update { it.copy(checking = true, failed = false, downloadError = null) }
        try {
            val resolved = withContext(Dispatchers.IO) {
                resolveAndroidUpdate(BuildConfig.VERSION_CODE, SELF_HOSTED_MANIFEST) { source -> httpGet(source) }
            }
            lastSuccess = now; lastFailure = 0
            val editor = prefs.edit().putLong("checkedAt", now)
            resolved.githubFallback?.let { editor.putString("cached", it.json) }
            val identity = when (resolved) {
                is ResolvedUpdate.SelfHosted -> "selfhost:${resolved.release.tag}:${resolved.release.versionCode}"
                is ResolvedUpdate.GitHub -> "${resolved.release.tag}:${resolved.release.code}"
            }
            val prompt = resolved.newer && !manual && prefs.getString("prompt", null) != identity
            if (prompt) editor.putString("prompt", identity)
            editor.apply()
            var shouldClearCache = false
            mutable.update { prev ->
                val next = applyResolvedUpdate(prev, resolved, prompt, hasValidDownload)
                shouldClearCache = !next.readyToInstall && (prev.downloadedCode > 0 || prev.downloadedSha256 != null)
                next
            }
            if (shouldClearCache) clearDownloads()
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
