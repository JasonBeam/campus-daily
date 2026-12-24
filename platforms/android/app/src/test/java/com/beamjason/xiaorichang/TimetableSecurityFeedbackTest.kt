package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.FEEDBACK_MAX_CATEGORY_LENGTH
import com.beamjason.xiaorichang.data.FEEDBACK_MAX_CONTACT_LENGTH
import com.beamjason.xiaorichang.data.FEEDBACK_MAX_ERROR_LENGTH
import com.beamjason.xiaorichang.data.FEEDBACK_MAX_MESSAGE_LENGTH
import com.beamjason.xiaorichang.data.FEEDBACK_MAX_REPLIED_AT_LENGTH
import com.beamjason.xiaorichang.data.FEEDBACK_MAX_REPLY_LENGTH
import com.beamjason.xiaorichang.data.FeedbackRecord
import com.beamjason.xiaorichang.data.buildFeedbackPayload
import com.beamjason.xiaorichang.data.isValidFeedbackId
import com.beamjason.xiaorichang.data.mergeFeedbackReplies
import com.beamjason.xiaorichang.data.optText
import com.beamjason.xiaorichang.data.sanitizeFeedbackReplyText
import com.beamjason.xiaorichang.data.sanitizeFeedbackServerError
import com.beamjason.xiaorichang.data.sanitizeFeedbackShortText
import com.beamjason.xiaorichang.net.TimetableSync
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimetableSecurityFeedbackTest {
    private val casProxyUrl =
        "https://vpn.gdbtu.edu.cn/https/${TimetableSync.CAS_PROXY_HEX}/cas/login"

    @Test
    fun canFillRejectsProxiedPortsWebSocketsAndUnpinnedCasProxy() {
        val blocked = listOf(
            "https://vpn.gdbtu.edu.cn/https-8443/deadbeef/login",
            "https://vpn.gdbtu.edu.cn/http-8080/deadbeef/",
            "https://vpn.gdbtu.edu.cn/ws/foo",
            "https://vpn.gdbtu.edu.cn/wss/foo",
            "https://vpn.gdbtu.edu.cn/ws-8080/foo",
            "https://vpn.gdbtu.edu.cn/wss-8443/foo",
            "https://vpn.gdbtu.edu.cn/https/deadbeef/cas/login",
            "https://vpn.gdbtu.edu.cn/http/deadbeef/login",
            "https://vpn.gdbtu.edu.cn//https/deadbeef/login",
            "http://cas.gdbtu.edu.cn/cas/login",
            "https://cas.gdbtu.edu.cn:8443/cas/login",
            "https://user@cas.gdbtu.edu.cn/cas/login",
            "https://gsjwc.gdbtu.edu.cn/login",
            "https://evil.example.com/cas/login"
        )
        for (url in blocked) {
            assertFalse("Expected canFill to reject $url", TimetableSync.canFill(url))
        }
    }

    @Test
    fun canFillAcceptsValidCasAndWebVpnLoginUrls() {
        val allowed = listOf(
            "https://cas.gdbtu.edu.cn/cas/login",
            "https://cas.gdbtu.edu.cn/cas/login/",
            "https://cas.gdbtu.edu.cn:443/cas/login",
            "https://vpn.gdbtu.edu.cn/",
            "https://vpn.gdbtu.edu.cn/login",
            "https://vpn.gdbtu.edu.cn/users/sign_in",
            casProxyUrl,
            "$casProxyUrl/"
        )
        for (url in allowed) {
            assertTrue("Expected canFill to accept $url", TimetableSync.canFill(url))
        }
        assertTrue(TimetableSync.schoolUrl("https://gsjwc.gdbtu.edu.cn/caslogin"))
        assertFalse(TimetableSync.schoolUrl("http://gsjwc.gdbtu.edu.cn/caslogin"))
        assertFalse(TimetableSync.schoolUrl("https://user@vpn.gdbtu.edu.cn/login"))
        assertFalse(TimetableSync.schoolUrl("https://vpn.gdbtu.edu.cn:8443/login"))
    }

    @Test
    fun jsQuoteEscapesLineTerminatorsQuotesBackslashesAndNewlines() {
        val quoted = TimetableSync.jsQuote("a\"b\\c\nd\u2028e\u2029f")
        assertTrue(quoted.startsWith("\"") && quoted.endsWith("\""))
        assertFalse(quoted.contains("\u2028"))
        assertFalse(quoted.contains("\u2029"))
        assertFalse(quoted.contains('\n'))
        assertTrue(quoted.contains("\\u2028"))
        assertTrue(quoted.contains("\\u2029"))
        assertTrue(quoted.contains("\\\""))
        assertTrue(quoted.contains("\\\\"))
        assertTrue(quoted.contains("\\n"))
    }

    @Test
    fun optTextAndFromJsonHandleJsonNullWithoutLiteralNullString() {
        val replyNull = JSONObject()
            .put("reply", JSONObject.NULL)
            .put("repliedAt", JSONObject.NULL)
        assertEquals("", replyNull.optText("reply"))
        assertEquals("", replyNull.optText("repliedAt"))
        assertEquals("", replyNull.optText("missing"))

        val idNull = JSONObject().put("id", JSONObject.NULL)
        assertEquals("", idNull.optText("id"))

        val errorNull = JSONObject().put("error", JSONObject.NULL)
        assertEquals("", errorNull.optText("error"))

        val recordJson = JSONObject()
            .put("id", "fb_123")
            .put("category", JSONObject.NULL)
            .put("message", "示例反馈")
            .put("createdAt", "2026-12-23T08:00:00Z")
            .put("reply", JSONObject.NULL)
            .put("repliedAt", JSONObject.NULL)
            .put("seenReplyAt", JSONObject.NULL)
        val record = FeedbackRecord.fromJson(recordJson)
        assertEquals("fb_123", record.id)
        assertEquals("反馈", record.category)
        assertNull(record.reply)
        assertNull(record.repliedAt)
        assertNull(record.seenReplyAt)
        assertFalse(record.hasReply)
    }

    @Test
    fun feedbackIdValidationAndSanitizationEnforceBounds() {
        assertTrue(isValidFeedbackId("abc_123-XYZ"))
        assertTrue(isValidFeedbackId("a".repeat(64)))
        assertFalse(isValidFeedbackId(""))
        assertFalse(isValidFeedbackId("a".repeat(65)))
        assertFalse(isValidFeedbackId("bad id"))
        assertFalse(isValidFeedbackId("id&extra=1"))
        assertFalse(isValidFeedbackId("../etc"))

        val dirtyReply = "  第一行\r\n第二行\t缩进\u0000\u0007" + "x".repeat(5000)
        val cleanReply = sanitizeFeedbackReplyText(dirtyReply)
        assertEquals(FEEDBACK_MAX_REPLY_LENGTH, cleanReply.length)
        assertTrue(cleanReply.startsWith("第一行\n第二行\t缩进"))
        assertFalse(cleanReply.contains('\u0000'))
        assertFalse(cleanReply.contains('\u0007'))
        assertFalse(cleanReply.contains('\r'))

        val cleanTime = sanitizeFeedbackShortText("2026-12-23T08:00:00Z\n\u0000" + "9".repeat(100), FEEDBACK_MAX_REPLIED_AT_LENGTH)
        assertEquals(FEEDBACK_MAX_REPLIED_AT_LENGTH, cleanTime.length)
        assertTrue(cleanTime.none(Char::isISOControl))

        val cleanError = sanitizeFeedbackServerError("服务错误\n\t\u0000" + "e".repeat(300))
        assertEquals(FEEDBACK_MAX_ERROR_LENGTH, cleanError.length)
        assertTrue(cleanError.none(Char::isISOControl))

        val payload = buildFeedbackPayload(
            category = "分类\n" + "c".repeat(60),
            message = "m".repeat(1500),
            contact = "user\u0000" + "u".repeat(120),
            appVersion = "0.3.0 (31)",
            device = "TestDevice"
        )
        assertEquals(FEEDBACK_MAX_CATEGORY_LENGTH, payload.getString("category").length)
        assertEquals(FEEDBACK_MAX_MESSAGE_LENGTH, payload.getString("message").length)
        assertEquals(FEEDBACK_MAX_CONTACT_LENGTH, payload.getString("contact").length)
    }

    @Test
    fun mergeRepliesIgnoresNullRepliesAndPreservesExistingLocalReplyWhenIdOmitted() {
        val existingWithReply = FeedbackRecord(
            id = "fb_keep",
            category = "Bug 反馈",
            message = "问题 A",
            createdAt = "2026-12-23T08:00:00Z",
            reply = "已收到",
            repliedAt = "2026-12-23T09:00:00Z",
            seenReplyAt = "2026-12-23T09:00:00Z"
        )
        val pendingNullReply = FeedbackRecord(
            id = "fb_null",
            category = "功能建议",
            message = "问题 B",
            createdAt = "2026-12-23T08:10:00Z"
        )
        val repliesMap = JSONObject()
            .put("fb_null", JSONObject().put("reply", JSONObject.NULL).put("repliedAt", JSONObject.NULL))

        val (merged, changed) = mergeFeedbackReplies(listOf(existingWithReply, pendingNullReply), repliesMap)
        assertFalse(changed)
        assertEquals("已收到", merged[0].reply)
        assertEquals("2026-12-23T09:00:00Z", merged[0].seenReplyAt)
        assertNull(merged[1].reply)
        assertNull(merged[1].repliedAt)
    }
}
