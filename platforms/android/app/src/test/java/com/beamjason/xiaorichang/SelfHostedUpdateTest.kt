package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.loadSelfHostedUpdate
import com.beamjason.xiaorichang.data.readSelfHostedRelease
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SelfHostedUpdateTest {
    private val validSha = "a".repeat(64)
    private fun manifest(extra: String = "", host: String = "arousx.fun") = """
        {"versionCode":32,"versionName":"0.3.0-alpha30","apk_url":"https://$host/campus-daily/a.apk","sha256":"$validSha","size":1000$extra}
    """.trimIndent()

    @Test fun parsesFlatManifest() {
        val r = readSelfHostedRelease(JSONObject(manifest()), expectedHost = "arousx.fun")
        assertEquals(32, r.versionCode)
        assertEquals("0.3.0-alpha30", r.versionName)
        assertEquals("https://arousx.fun/campus-daily/a.apk", r.apkUrl)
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
        assertNull(loadSelfHostedUpdate("https://arousx.fun/campus-daily/update.json") { evil })
    }

    @Test fun rejectsInsecureApkUrl() {
        assertTrue(runCatching { readSelfHostedRelease(JSONObject("""{"versionCode":1,"apk_url":"http://arousx.fun/a.apk","sha256":"$validSha"}""")) }.isFailure)
    }

    @Test fun rejectsNonApkUrl() {
        assertTrue(runCatching { readSelfHostedRelease(JSONObject("""{"versionCode":1,"apk_url":"https://arousx.fun/a.zip","sha256":"$validSha"}""")) }.isFailure)
    }
}
