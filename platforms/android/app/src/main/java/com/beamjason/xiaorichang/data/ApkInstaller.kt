package com.beamjason.xiaorichang.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * 自托管 APK 下载 + 系统安装。下载落在应用私有 cacheDir/updates/，
 * 通过已配置的 FileProvider 暴露给系统安装器；不写入外部存储，不留长期残留。
 */
class ApkInstaller(private val context: Context) {

    /** Android 8.0+ 需要“安装未知来源应用”授权；低于该版本始终可装。 */
    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    private fun apkDir(): File = File(context.cacheDir, "updates").apply { mkdirs() }

    /** 清理历史下载，避免旧包占用空间。 */
    fun clearDownloads() {
        runCatching { apkDir().listFiles()?.forEach { it.delete() } }
    }

    /** 已下载完成的 APK（存在才返回），用于“安装新版本”按钮重复拉起安装器。 */
    fun downloadedApk(): File? = File(apkDir(), "update.apk").takeIf { it.exists() && it.length() > 0 }

    data class Result(val file: File, val sha256: String)

    /**
     * 下载 APK 到私有缓存，先写临时文件，完成大小与强制 SHA-256 校验后再原子落盘。
     * @param onProgress 0..100
     */
    suspend fun download(
        url: String,
        expectedSha256: String?,
        expectedSize: Long,
        onProgress: (Int) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        val normalizedSha = expectedSha256?.trim()?.lowercase()
        require(normalizedSha != null && normalizedSha.matches(Regex("[0-9a-f]{64}"))) { "更新清单缺少有效 SHA-256 校验值" }
        clearDownloads()
        val part = File(apkDir(), "update.apk.part")
        val target = File(apkDir(), "update.apk")
        val conn = URL(url).openConnection() as HttpsURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", "CampusDaily")
        try {
            val status = conn.responseCode
            require(status == 200) { "下载失败（HTTP $status）" }
            val headerLen = conn.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: -1L
            val total = if (headerLen > 0) headerLen else expectedSize
            if (total > 0) require(total <= MAX_APK_BYTES) { "安装包超出预期大小" }
            val md = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    var lastPct = -1
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); read += n
                        require(read <= MAX_APK_BYTES) { "安装包超出预期大小" }
                        if (total > 0) {
                            val pct = (read * 100 / total).toInt().coerceIn(0, 99)
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                    }
                    out.flush()
                    if (headerLen > 0) require(read == headerLen) { "安装包大小不符" }
                    if (expectedSize > 0) require(read == expectedSize) { "安装包大小不符" }
                }
            }
            val digest = md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            require(digest.equals(normalizedSha, ignoreCase = true)) { "安装包校验失败，可能被篡改或损坏" }
            if (target.exists()) target.delete()
            require(part.renameTo(target)) { "保存安装包失败" }
            onProgress(100)
            Result(target, digest)
        } catch (t: Throwable) {
            runCatching { part.delete() }
            runCatching { target.delete() }
            throw t
        } finally {
            conn.disconnect()
        }
    }

    /** 用系统安装器安装已下载的 APK。必须先确保 canInstall()。 */
    fun install(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    companion object {
        const val MAX_APK_BYTES = 200L * 1024 * 1024
    }
}
