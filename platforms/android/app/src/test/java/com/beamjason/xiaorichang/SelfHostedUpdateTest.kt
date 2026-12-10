package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.AndroidRelease
import com.beamjason.xiaorichang.data.ApkIdentity
import com.beamjason.xiaorichang.data.ResolvedUpdate
import com.beamjason.xiaorichang.data.SelfHostedRelease
import com.beamjason.xiaorichang.data.UpdateState
import com.beamjason.xiaorichang.data.applyDownloadCancelled
import com.beamjason.xiaorichang.data.applyDownloadCompleted
import com.beamjason.xiaorichang.data.applyDownloadFailed
import com.beamjason.xiaorichang.data.applyDownloadInvalidated
import com.beamjason.xiaorichang.data.applyDownloadStarted
import com.beamjason.xiaorichang.data.applyResolvedUpdate
import com.beamjason.xiaorichang.data.loadSelfHostedUpdate
import com.beamjason.xiaorichang.data.readSelfHostedRelease
import com.beamjason.xiaorichang.data.resolveAndroidUpdate
import com.beamjason.xiaorichang.data.verifyApkIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SelfHostedUpdateTest {
    private val validSha = "a".repeat(64)
    private val otherSha = "b".repeat(64)
    private val certA = "1".repeat(64)
    private val certB = "2".repeat(64)
    private val manifestUrl = "https://arousx.fun/campus-daily/update.json"

    private fun manifest(code: Int = 32, extra: String = "", host: String = "arousx.fun", sha: String = validSha) = """
        {"versionCode":$code,"versionName":"0.3.0-alpha$code","apk_url":"https://$host/campus-daily/a-$code.apk","sha256":"$sha","size":1000$extra}
    """.trimIndent()

    private fun githubReleaseJson(code: Int, tag: String = "v0.9.0") = """
        {"tag_name":"$tag","html_url":"https://github.com/JasonBeam/campus-daily/releases/tag/$tag","assets":[{"name":"CampusDaily-0.3.0-alpha$code-code$code-debug.apk"}]}
    """.trimIndent()

    // --- 1. 清单解析与安全约束 ---

    @Test fun parsesFlatManifest() {
        val r = readSelfHostedRelease(JSONObject(manifest()), expectedHost = "arousx.fun")
        assertEquals(32, r.versionCode)
        assertEquals("0.3.0-alpha32", r.versionName)
        assertEquals("https://arousx.fun/campus-daily/a-32.apk", r.apkUrl)
        assertEquals(validSha, r.sha256)
        assertEquals(1000L, r.size)
    }

    @Test fun parsesNestedReleaseObject() {
        val nested = """{"release":{"versionCode":33,"apk_url":"https://arousx.fun/campus-daily/b.apk","sha256":"$validSha"}}"""
        val r = readSelfHostedRelease(JSONObject(nested), expectedHost = "arousx.fun")
        assertEquals(33, r.versionCode)
        assertEquals("https://arousx.fun/campus-daily/b.apk", r.apkUrl)
        assertEquals(validSha, r.sha256)
    }

    @Test fun acceptsQueryOnApk() {
        val r = readSelfHostedRelease(JSONObject("""{"versionCode":5,"apk_url":"https://arousx.fun/campus-daily/x.apk?v=5","sha256":"$validSha"}"""), expectedHost = "arousx.fun")
        assertEquals(5, r.versionCode)
    }

    @Test fun rejectsMissingVersionCode() {
        assertTrue(runCatching { readSelfHostedRelease(JSONObject("""{"apk_url":"https://arousx.fun/campus-daily/a.apk","sha256":"$validSha"}""")) }.isFailure)
    }

    @Test fun rejectsMissingOrInvalidSha256() {
        assertTrue(runCatching { readSelfHostedRelease(JSONObject("""{"versionCode":32,"apk_url":"https://arousx.fun/campus-daily/a.apk"}""")) }.isFailure)
        assertTrue(runCatching { readSelfHostedRelease(JSONObject("""{"versionCode":32,"apk_url":"https://arousx.fun/campus-daily/a.apk","sha256":"1234"}""")) }.isFailure)
    }

    @Test fun rejectsCrossHostApkUrl() = runBlocking {
        val evil = manifest(host = "evil.example.com").toByteArray()
        assertNull(loadSelfHostedUpdate(manifestUrl) { evil })
    }

    @Test fun rejectsInsecureApkUrl() {
        assertTrue(runCatching { readSelfHostedRelease(JSONObject("""{"versionCode":1,"apk_url":"http://arousx.fun/a.apk","sha256":"$validSha"}""")) }.isFailure)
    }

    @Test fun rejectsNonApkUrl() {
        assertTrue(runCatching { readSelfHostedRelease(JSONObject("""{"versionCode":1,"apk_url":"https://arousx.fun/a.zip","sha256":"$validSha"}""")) }.isFailure)
    }

    // --- 2. 双通道仲裁：清单落后不屏蔽 GitHub / 不可用回退 ---

    @Test fun staleSelfHostedManifestDoesNotMaskNewerGitHubRelease() = runBlocking {
        val resolved = resolveAndroidUpdate(currentVersionCode = 31, manifestUrl = manifestUrl) { source ->
            if (source == manifestUrl) manifest(code = 31).toByteArray()
            else githubReleaseJson(code = 32).toByteArray()
        }
        assertTrue(resolved is ResolvedUpdate.GitHub)
        assertTrue(resolved.newer)
        assertEquals(32, resolved.latestCode)
    }

    @Test fun behindSelfHostedManifestYieldsToHigherGitHubVersion() = runBlocking {
        val resolved = resolveAndroidUpdate(currentVersionCode = 31, manifestUrl = manifestUrl) { source ->
            if (source == manifestUrl) manifest(code = 32).toByteArray()
            else githubReleaseJson(code = 33).toByteArray()
        }
        assertTrue(resolved is ResolvedUpdate.GitHub)
        assertTrue(resolved.newer)
        assertEquals(33, resolved.latestCode)
    }

    @Test fun sameVersionPrefersSelfHostedWhileKeepingGitHubFallback() = runBlocking {
        val resolved = resolveAndroidUpdate(currentVersionCode = 31, manifestUrl = manifestUrl) { source ->
            if (source == manifestUrl) manifest(code = 32).toByteArray()
            else githubReleaseJson(code = 32).toByteArray()
        }
        assertTrue(resolved is ResolvedUpdate.SelfHosted)
        assertTrue(resolved.newer)
        assertEquals(32, resolved.latestCode)
        assertEquals(32, resolved.githubFallback?.code)
    }

    @Test fun unavailableSelfHostedFallsBackToGitHub() = runBlocking {
        val resolved = resolveAndroidUpdate(currentVersionCode = 31, manifestUrl = manifestUrl) { source ->
            if (source == manifestUrl) error("HTTP 503")
            else githubReleaseJson(code = 32).toByteArray()
        }
        assertTrue(resolved is ResolvedUpdate.GitHub)
        assertTrue(resolved.newer)
        assertEquals(32, resolved.latestCode)
    }

    @Test fun unreachableGitHubStillAllowsSelfHostedUpdate() = runBlocking {
        val resolved = resolveAndroidUpdate(currentVersionCode = 31, manifestUrl = manifestUrl) { source ->
            if (source == manifestUrl) manifest(code = 32).toByteArray()
            else error("network timeout")
        }
        assertTrue(resolved is ResolvedUpdate.SelfHosted)
        assertTrue(resolved.newer)
        assertEquals(32, resolved.latestCode)
        assertNull(resolved.githubFallback)
    }

    @Test fun bothSourcesUnavailableThrowsInsteadOfClaimingCurrent() = runBlocking {
        val result = runCatching {
            resolveAndroidUpdate(currentVersionCode = 31, manifestUrl = manifestUrl) { error("offline") }
        }
        assertTrue(result.isFailure)
    }

    @Test fun cancellationStopsDualChannelResolution() = runBlocking {
        var calls = 0
        try {
            resolveAndroidUpdate(currentVersionCode = 31, manifestUrl = manifestUrl) {
                calls++
                throw CancellationException("cancelled")
            }
            fail("must propagate cancellation")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(1, calls)
    }

    // --- 3. APK 身份与签名兼容性校验 ---

    @Test fun acceptsMatchingPackageVersionAndSignature() {
        val installed = ApkIdentity("com.beamjason.xiaorichang", 31L, setOf(certA))
        val candidate = ApkIdentity("com.beamjason.xiaorichang", 32L, setOf(certA))
        verifyApkIdentity(installed, candidate, expectedVersionCode = 32)
    }

    @Test fun rejectsMismatchedPackageName() {
        val installed = ApkIdentity("com.beamjason.xiaorichang", 31L, setOf(certA))
        val candidate = ApkIdentity("com.other.evilapp", 32L, setOf(certA))
        assertTrue(runCatching { verifyApkIdentity(installed, candidate, expectedVersionCode = 32) }.isFailure)
    }

    @Test fun rejectsVersionCodeNotMatchingManifest() {
        val installed = ApkIdentity("com.beamjason.xiaorichang", 31L, setOf(certA))
        val candidate = ApkIdentity("com.beamjason.xiaorichang", 33L, setOf(certA))
        assertTrue(runCatching { verifyApkIdentity(installed, candidate, expectedVersionCode = 32) }.isFailure)
    }

    @Test fun rejectsDowngradeOrSameVersionCode() {
        val installed = ApkIdentity("com.beamjason.xiaorichang", 32L, setOf(certA))
        val same = ApkIdentity("com.beamjason.xiaorichang", 32L, setOf(certA))
        val lower = ApkIdentity("com.beamjason.xiaorichang", 31L, setOf(certA))
        assertTrue(runCatching { verifyApkIdentity(installed, same, expectedVersionCode = 32) }.isFailure)
        assertTrue(runCatching { verifyApkIdentity(installed, lower, expectedVersionCode = 31) }.isFailure)
    }

    @Test fun rejectsMismatchedSigningCertificate() {
        val installed = ApkIdentity("com.beamjason.xiaorichang", 31L, setOf(certA))
        val candidate = ApkIdentity("com.beamjason.xiaorichang", 32L, setOf(certB))
        assertTrue(runCatching { verifyApkIdentity(installed, candidate, expectedVersionCode = 32) }.isFailure)
    }

    @Test fun rejectsMissingSignatureMetadata() {
        val installed = ApkIdentity("com.beamjason.xiaorichang", 31L, setOf(certA))
        val unsigned = ApkIdentity("com.beamjason.xiaorichang", 32L, emptySet())
        assertTrue(runCatching { verifyApkIdentity(installed, unsigned, expectedVersionCode = 32) }.isFailure)
    }

    // --- 4. 下载状态与实际安装包强一致 ---

    private fun selfHostedResolved(code: Int, sha: String = validSha, newer: Boolean = true) =
        ResolvedUpdate.SelfHosted(
            release = SelfHostedRelease(code, "0.3.0-alpha$code", "v0.3.0-alpha$code", "https://arousx.fun/campus-daily/a-$code.apk", sha, 1000L, "{}"),
            newer = newer
        )

    private fun githubResolved(code: Int, newer: Boolean = true) =
        ResolvedUpdate.GitHub(
            release = AndroidRelease("v0.9.0", "https://github.com/JasonBeam/campus-daily/releases/tag/v0.9.0", code, "{}"),
            newer = newer
        )

    @Test fun newVersionInvalidatesPreviouslyDownloadedOlderApk() {
        val initial = applyResolvedUpdate(UpdateState(), selfHostedResolved(32, validSha), prompt = false)
        val downloaded = applyDownloadCompleted(applyDownloadStarted(initial), 32, validSha)
        assertTrue(downloaded.readyToInstall)

        val updated = applyResolvedUpdate(downloaded, selfHostedResolved(33, otherSha), prompt = false) { _, _ -> true }
        assertFalse(updated.readyToInstall)
        assertEquals(33, updated.latestCode)
        assertEquals(0, updated.downloadedCode)
        assertNull(updated.downloadedSha256)
    }

    @Test fun switchingToGitHubChannelInvalidatesDownloadedApk() {
        val initial = applyResolvedUpdate(UpdateState(), selfHostedResolved(32, validSha), prompt = false)
        val downloaded = applyDownloadCompleted(applyDownloadStarted(initial), 32, validSha)
        assertTrue(downloaded.readyToInstall)

        val fallback = applyResolvedUpdate(downloaded, githubResolved(33), prompt = false)
        assertFalse(fallback.readyToInstall)
        assertNull(fallback.packageUrl)
        assertNull(fallback.packageSha256)
        assertEquals(0, fallback.downloadedCode)
        assertEquals("https://github.com/JasonBeam/campus-daily/releases/tag/v0.9.0", fallback.url)
    }

    @Test fun evictedCacheFileInvalidatesReadyToInstallOnRecheck() {
        val initial = applyResolvedUpdate(UpdateState(), selfHostedResolved(32, validSha), prompt = false)
        val downloaded = applyDownloadCompleted(applyDownloadStarted(initial), 32, validSha)
        assertTrue(downloaded.readyToInstall)

        val recheckedMissing = applyResolvedUpdate(downloaded, selfHostedResolved(32, validSha), prompt = false) { _, _ -> false }
        assertFalse(recheckedMissing.readyToInstall)
        assertEquals(0, recheckedMissing.downloadedCode)

        val recheckedPresent = applyResolvedUpdate(downloaded, selfHostedResolved(32, validSha), prompt = false) { _, _ -> true }
        assertTrue(recheckedPresent.readyToInstall)
    }

    @Test fun downloadFailureCancellationAndInvalidationClearReadyState() {
        val initial = applyResolvedUpdate(UpdateState(), selfHostedResolved(32, validSha), prompt = false)
        val ready = applyDownloadCompleted(applyDownloadStarted(initial), 32, validSha)
        assertTrue(ready.readyToInstall)

        val failed = applyDownloadFailed(ready, "校验失败")
        assertFalse(failed.readyToInstall)
        assertFalse(failed.downloading)
        assertEquals("校验失败", failed.downloadError)

        val cancelled = applyDownloadCancelled(applyDownloadStarted(initial))
        assertFalse(cancelled.readyToInstall)
        assertFalse(cancelled.downloading)

        val invalidated = applyDownloadInvalidated(ready, "安装包已失效")
        assertFalse(invalidated.readyToInstall)
        assertEquals("安装包已失效", invalidated.downloadError)
    }

    @Test fun staleDownloadCompletionCannotMarkNewerTargetReady() {
        val target33 = applyResolvedUpdate(UpdateState(), selfHostedResolved(33, otherSha), prompt = false)
        val staleComplete = applyDownloadCompleted(applyDownloadStarted(target33), 32, validSha)
        assertFalse(staleComplete.readyToInstall)
        assertEquals(0, staleComplete.downloadedCode)
        assertNull(staleComplete.downloadedSha256)
    }

    @Test fun freshStateAfterRestartIsNeverReadyToInstall() {
        val fresh = UpdateState()
        assertFalse(fresh.readyToInstall)
    }
}
