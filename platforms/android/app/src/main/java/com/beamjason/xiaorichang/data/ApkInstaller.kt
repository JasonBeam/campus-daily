package com.beamjason.xiaorichang.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * 安装包身份摘要，用于交给系统安装器前的兼容性和来源校验。
 */
data class ApkIdentity(
    val packageName: String,
    val versionCode: Long,
    val signingCertSha256: Set<String>
)

/**
 * 校验待安装 APK 与当前已安装应用的身份兼容性：
 * 1. 包名必须一致（绝不引导安装其他应用）；
 * 2. 版本号必须与更新清单一致，且严格高于当前已安装版本；
 * 3. 签名证书摘要集合必须与当前已安装应用一致（最终授权与完整性由 Android 系统安装器再次强校验）。
 */
fun verifyApkIdentity(
    installed: ApkIdentity,
    candidate: ApkIdentity,
    expectedVersionCode: Int
) {
    require(candidate.packageName == installed.packageName) {
        "安装包标识与当前应用不符，已拒绝安装"
    }
    require(expectedVersionCode > 0 && candidate.versionCode == expectedVersionCode.toLong()) {
        "安装包版本号与更新清单不一致，已拒绝安装"
    }
    require(candidate.versionCode > installed.versionCode) {
        "安装包版本号不高于当前版本，已拒绝安装"
    }
    require(installed.signingCertSha256.isNotEmpty() && candidate.signingCertSha256.isNotEmpty()) {
        "无法读取安装包签名信息，已拒绝安装"
    }
    require(candidate.signingCertSha256 == installed.signingCertSha256) {
        "安装包签名与当前应用不一致，无法覆盖安装"
    }
}

/**
 * 自托管 APK 下载 + 身份校验 + 系统安装。下载落在应用私有 cacheDir/updates/，
 * 通过已配置的 FileProvider 暴露给系统安装器；不写入外部存储，不留长期残留。
 */
class ApkInstaller(private val context: Context) {

    /** Android 8.0+ 需要“安装未知来源应用”授权；低于该版本始终可装。 */
    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()

    private fun apkDir(): File = File(context.cacheDir, "updates").apply { mkdirs() }

    /** 清理历史下载，避免旧包占用空间或被误安装。 */
    fun clearDownloads() {
        runCatching { apkDir().listFiles()?.forEach { it.delete() } }
    }

    /** 已下载完成的 APK（存在且与期望目标有效关联时才返回）。 */
    fun downloadedApk(expectedVersionCode: Int, expectedSha256: String?): File? {
        if (expectedVersionCode <= 0 || expectedSha256.isNullOrBlank()) return null
        return File(apkDir(), "update.apk").takeIf { it.exists() && it.length() > 0 }
    }

    data class Result(val file: File, val sha256: String)

    /**
     * 交给系统安装器前复核本地 APK 的包名、版本号与签名，防止旧包或被篡改文件绕过校验。
     */
    suspend fun verifyArchive(file: File, expectedVersionCode: Int) = withContext(Dispatchers.IO) {
        require(file.exists() && file.length() > 0) { "安装包不存在，请重新下载" }
        verifyApkIdentity(installedIdentity(), archiveIdentity(file), expectedVersionCode)
    }

    /**
     * 下载 APK 到私有缓存，先写临时 .apk，完成大小、强制 SHA-256 与包身份/签名校验后再原子落盘。
     * @param onProgress 0..100
     */
    suspend fun download(
        url: String,
        expectedVersionCode: Int,
        expectedSha256: String?,
        expectedSize: Long,
        onProgress: (Int) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        require(expectedVersionCode > 0) { "更新清单缺少有效版本号" }
        validateApkDownloadUrl(url)
        val normalizedSha = expectedSha256?.trim()?.lowercase()
        require(normalizedSha != null && normalizedSha.matches(Regex("[0-9a-f]{64}"))) { "更新清单缺少有效 SHA-256 校验值" }
        clearDownloads()
        val staging = File(apkDir(), "update.staging.apk")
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
                staging.outputStream().use { out ->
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
            val digest = md.digest().toHexString()
            require(digest.equals(normalizedSha, ignoreCase = true)) { "安装包校验失败，可能被篡改或损坏" }
            verifyApkIdentity(installedIdentity(), archiveIdentity(staging), expectedVersionCode)
            if (target.exists()) target.delete()
            require(staging.renameTo(target)) { "保存安装包失败" }
            onProgress(100)
            Result(target, digest)
        } catch (t: Throwable) {
            runCatching { staging.delete() }
            runCatching { target.delete() }
            throw t
        } finally {
            conn.disconnect()
        }
    }

    /** 用系统安装器安装已校验通过的 APK。必须先确保 canInstall() 且已通过 verifyArchive()。 */
    fun install(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun installedIdentity(): ApkIdentity {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        }
        return packageInfoToIdentity(info)
    }

    private fun archiveIdentity(file: File): ApkIdentity {
        val pm = context.packageManager
        val info = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
        }) ?: throw IllegalArgumentException("无法解析安装包，文件可能已损坏")
        return packageInfoToIdentity(info)
    }

    private fun packageInfoToIdentity(info: PackageInfo): ApkIdentity {
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            if (signingInfo == null) emptyArray()
            else if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners.orEmpty()
            else (signingInfo.apkContentsSigners ?: signingInfo.signingCertificateHistory).orEmpty()
        } else {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty()
        }
        val hashes = signers.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).toHexString()
        }.toSet()
        return ApkIdentity(
            packageName = info.packageName.orEmpty(),
            versionCode = versionCode,
            signingCertSha256 = hashes
        )
    }

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

    companion object {
        const val MAX_APK_BYTES = 200L * 1024 * 1024
    }
}

internal fun validateApkDownloadUrl(url: String) {
    val trimmed = url.trim()
    require(trimmed.isNotEmpty() && trimmed.length <= 2048 && trimmed.none(Char::isISOControl)) { "APK 地址无效" }
    val u = URI(trimmed)
    require(u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null && u.port == -1 && u.fragment == null) {
        "APK 地址必须是标准 https 地址"
    }
    require(trimmed.substringBefore('?').endsWith(".apk", ignoreCase = true)) { "APK 地址需指向 .apk 文件" }
}
