package com.beamjason.xiaorichang.data

import android.content.Context
import android.os.Build
import com.beamjason.xiaorichang.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class FeedbackSubmitResult(
    val ok: Boolean,
    val message: String,
    val id: String? = null
)

data class FeedbackRecord(
    val id: String,
    val category: String,
    val message: String,
    val createdAt: String,
    val reply: String? = null,
    val repliedAt: String? = null,
    val seenReplyAt: String? = null
) {
    val hasReply: Boolean get() = !reply.isNullOrBlank()

    val hasUnreadReply: Boolean
        get() {
            if (!hasReply) return false
            val stamp = repliedAt?.takeIf(String::isNotBlank) ?: reply.orEmpty()
            return seenReplyAt != stamp
        }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("category", category)
        .put("message", message)
        .put("createdAt", createdAt)
        .apply {
            if (reply != null) put("reply", reply)
            if (repliedAt != null) put("repliedAt", repliedAt)
            if (seenReplyAt != null) put("seenReplyAt", seenReplyAt)
        }

    companion object {
        fun fromJson(json: JSONObject): FeedbackRecord = FeedbackRecord(
            id = json.optString("id"),
            category = json.optString("category", "反馈"),
            message = json.optString("message"),
            createdAt = json.optString("createdAt"),
            reply = json.optString("reply").takeIf { json.has("reply") && !json.isNull("reply") && it.isNotBlank() },
            repliedAt = json.optString("repliedAt").takeIf { json.has("repliedAt") && !json.isNull("repliedAt") && it.isNotBlank() },
            seenReplyAt = json.optString("seenReplyAt").takeIf { json.has("seenReplyAt") && !json.isNull("seenReplyAt") && it.isNotBlank() }
        )
    }
}

internal fun buildFeedbackPayload(
    category: String,
    message: String,
    contact: String,
    appVersion: String,
    device: String
): JSONObject = JSONObject()
    .put("category", category)
    .put("message", message.trim())
    .put("contact", contact.trim())
    .put("appVersion", appVersion)
    .put("configVersion", "campus-daily-android")
    .put("device", device)

object TimetableFeedback {
    private const val ENDPOINT = "https://arousx.fun/kebiao/api/feedback"
    private const val REPLIES_ENDPOINT = "https://arousx.fun/kebiao/api/feedback/replies"
    private const val PREFS_NAME = "timetable.feedback"
    private const val KEY_HISTORY = "history.v1"
    private const val MAX_RECORDS = 20
    private const val MAX_RESPONSE_BYTES = 262_144

    fun countUnread(list: List<FeedbackRecord>): Int = list.count(FeedbackRecord::hasUnreadReply)

    fun loadHistory(context: Context): List<FeedbackRecord> = runCatching {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null).orEmpty()
        if (raw.isEmpty()) return emptyList()
        val array = JSONArray(raw)
        List(array.length()) { index -> FeedbackRecord.fromJson(array.getJSONObject(index)) }
            .filter { it.id.isNotBlank() }
    }.getOrDefault(emptyList())

    private fun saveHistory(context: Context, list: List<FeedbackRecord>) {
        val trimmed = list.take(MAX_RECORDS)
        val encoded = JSONArray(trimmed.map(FeedbackRecord::toJson)).toString()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, encoded).apply()
    }

    suspend fun refreshReplies(context: Context): List<FeedbackRecord> = withContext(Dispatchers.IO) {
        val local = loadHistory(context)
        if (local.isEmpty()) return@withContext local
        val ids = local.take(MAX_RECORDS).joinToString(",") { it.id }
        runCatching {
            val encodedIds = URLEncoder.encode(ids, "UTF-8")
            val (code, body) = httpGet("$REPLIES_ENDPOINT?ids=$encodedIds")
            if (code != 200) return@withContext local
            val root = JSONObject(body)
            if (!root.optBoolean("ok")) return@withContext local
            val repliesMap = root.optJSONObject("replies") ?: JSONObject()
            var changed = false
            val merged = local.map { rec ->
                val entry = repliesMap.optJSONObject(rec.id)
                if (entry != null) {
                    val replyText = entry.optString("reply").trim()
                    val repliedAt = entry.optString("repliedAt").trim()
                    if (replyText.isNotEmpty() && (rec.reply != replyText || rec.repliedAt != repliedAt)) {
                        changed = true
                        rec.copy(reply = replyText, repliedAt = repliedAt.ifBlank { null })
                    } else rec
                } else if (rec.hasReply) {
                    changed = true
                    rec.copy(reply = null, repliedAt = null, seenReplyAt = null)
                } else rec
            }
            if (changed) saveHistory(context, merged)
            merged
        }.getOrDefault(local)
    }

    fun markAllRepliesSeen(context: Context): List<FeedbackRecord> {
        val local = loadHistory(context)
        if (local.isEmpty()) return local
        var changed = false
        val updated = local.map { rec ->
            if (!rec.hasUnreadReply) rec
            else {
                changed = true
                val stamp = rec.repliedAt?.takeIf(String::isNotBlank) ?: rec.reply.orEmpty()
                rec.copy(seenReplyAt = stamp)
            }
        }
        if (changed) saveHistory(context, updated)
        return updated
    }

    // Strictly sends only user-entered feedback, app version, and device model/SDK.
    // Never attaches student ID, password, balances, timetable data, or logs.
    suspend fun submit(
        context: Context,
        category: String,
        message: String,
        contact: String
    ): FeedbackSubmitResult = withContext(Dispatchers.IO) {
        val trimmed = message.trim()
        if (trimmed.length < 3) {
            return@withContext FeedbackSubmitResult(false, "请至少输入 3 个字的反馈内容")
        }
        val payload = buildFeedbackPayload(
            category = category,
            message = trimmed,
            contact = contact,
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            device = "${Build.MANUFACTURER} ${Build.MODEL} (Android SDK ${Build.VERSION.SDK_INT})"
        )
        runCatching {
            val (code, responseText) = httpPostJson(ENDPOINT, payload.toString())
            val body = runCatching { JSONObject(responseText) }.getOrNull()
            if (code == 200 && body?.optBoolean("ok") == true) {
                val id = body.optString("id").trim()
                if (id.isNotEmpty()) {
                    val existing = loadHistory(context)
                    val record = FeedbackRecord(
                        id = id,
                        category = category,
                        message = trimmed,
                        createdAt = nowIso()
                    )
                    saveHistory(context, listOf(record) + existing.filterNot { it.id == id })
                }
                FeedbackSubmitResult(true, "已收到你的反馈！作者回复后可在「我的记录」查看", id.ifEmpty { null })
            } else {
                val serverError = body?.optString("error")?.takeIf(String::isNotBlank)
                FeedbackSubmitResult(false, serverError ?: "提交失败（HTTP $code）")
            }
        }.getOrElse {
            FeedbackSubmitResult(false, "网络异常，请检查网络后再试")
        }
    }

    private fun nowIso(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date())

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 8_000
        conn.readTimeout = 8_000
        conn.requestMethod = "GET"
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "CampusDaily")
        return try {
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            conn.responseCode to (stream?.use(::readUtf8Limited) ?: "")
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(url: String, jsonBody: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", "CampusDaily")
        return try {
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            conn.responseCode to (stream?.use(::readUtf8Limited) ?: "")
        } finally {
            conn.disconnect()
        }
    }

    private fun readUtf8Limited(input: java.io.InputStream): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            check(out.size() + n <= MAX_RESPONSE_BYTES)
            out.write(buffer, 0, n)
        }
        return out.toString("UTF-8")
    }
}
