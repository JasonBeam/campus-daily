package com.beamjason.xiaorichang.data

import android.content.Context
import android.os.Build
import com.beamjason.xiaorichang.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection

internal const val FEEDBACK_MAX_CATEGORY_LENGTH = 32
internal const val FEEDBACK_MAX_MESSAGE_LENGTH = 1000
internal const val FEEDBACK_MAX_CONTACT_LENGTH = 80
internal const val FEEDBACK_MAX_REPLY_LENGTH = 4000
internal const val FEEDBACK_MAX_REPLIED_AT_LENGTH = 64
internal const val FEEDBACK_MAX_ERROR_LENGTH = 180

private val FEEDBACK_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")

internal fun JSONObject.optText(key: String): String =
    if (isNull(key)) "" else optString(key, "")

internal fun isValidFeedbackId(id: String): Boolean = FEEDBACK_ID_REGEX.matches(id)

internal fun sanitizeFeedbackReplyText(raw: String): String = raw
    .replace("\r\n", "\n")
    .replace('\r', '\n')
    .filterNot { it.isISOControl() && it != '\n' && it != '\t' }
    .trim()
    .take(FEEDBACK_MAX_REPLY_LENGTH)

internal fun sanitizeFeedbackShortText(raw: String, maxLength: Int): String = raw
    .filterNot(Char::isISOControl)
    .trim()
    .take(maxLength)

internal fun sanitizeFeedbackServerError(raw: String): String =
    sanitizeFeedbackShortText(raw, FEEDBACK_MAX_ERROR_LENGTH)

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
            id = json.optText("id").trim(),
            category = sanitizeFeedbackShortText(json.optText("category"), FEEDBACK_MAX_CATEGORY_LENGTH).ifBlank { "反馈" },
            message = json.optText("message").take(FEEDBACK_MAX_MESSAGE_LENGTH),
            createdAt = sanitizeFeedbackShortText(json.optText("createdAt"), FEEDBACK_MAX_REPLIED_AT_LENGTH),
            reply = sanitizeFeedbackReplyText(json.optText("reply")).takeIf(String::isNotBlank),
            repliedAt = sanitizeFeedbackShortText(json.optText("repliedAt"), FEEDBACK_MAX_REPLIED_AT_LENGTH).takeIf(String::isNotBlank),
            seenReplyAt = sanitizeFeedbackShortText(json.optText("seenReplyAt"), FEEDBACK_MAX_REPLY_LENGTH).takeIf(String::isNotBlank)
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
    .put("category", sanitizeFeedbackShortText(category, FEEDBACK_MAX_CATEGORY_LENGTH).ifBlank { "反馈" })
    .put("message", message.trim().take(FEEDBACK_MAX_MESSAGE_LENGTH))
    .put("contact", sanitizeFeedbackShortText(contact, FEEDBACK_MAX_CONTACT_LENGTH))
    .put("appVersion", appVersion)
    .put("configVersion", "campus-daily-android")
    .put("device", device)

internal fun mergeFeedbackReplies(
    local: List<FeedbackRecord>,
    repliesMap: JSONObject
): Pair<List<FeedbackRecord>, Boolean> {
    var changed = false
    val merged = local.map { rec ->
        val entry = repliesMap.optJSONObject(rec.id)
        if (entry != null) {
            val replyText = sanitizeFeedbackReplyText(entry.optText("reply"))
            val repliedAt = sanitizeFeedbackShortText(entry.optText("repliedAt"), FEEDBACK_MAX_REPLIED_AT_LENGTH)
                .ifBlank { null }
            if (replyText.isNotEmpty() && (rec.reply != replyText || rec.repliedAt != repliedAt)) {
                changed = true
                rec.copy(reply = replyText, repliedAt = repliedAt)
            } else {
                rec
            }
        } else {
            // Preserve existing local replies even if the server omits rec.id in a response.
            rec
        }
    }
    return merged to changed
}

object TimetableFeedback {
    private const val ENDPOINT = "https://arousx.fun/kebiao/api/feedback"
    private const val REPLIES_ENDPOINT = "https://arousx.fun/kebiao/api/feedback/replies"
    private const val PREFS_NAME = "timetable.feedback"
    private const val KEY_HISTORY = "history.v1"
    private const val MAX_RECORDS = 20
    private const val MAX_RESPONSE_BYTES = 262_144
    private const val AUTO_REFRESH_COOLDOWN_MS = 60_000L

    private val historyMutex = Mutex()
    private val lastAutoRefreshAtMs = AtomicLong(0L)

    fun countUnread(list: List<FeedbackRecord>): Int = list.count(FeedbackRecord::hasUnreadReply)

    fun loadHistory(context: Context): List<FeedbackRecord> = runCatching {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null).orEmpty()
        if (raw.isEmpty()) return emptyList()
        val array = JSONArray(raw)
        List(array.length()) { index -> FeedbackRecord.fromJson(array.getJSONObject(index)) }
            .filter { isValidFeedbackId(it.id) }
    }.getOrDefault(emptyList())

    suspend fun loadHistoryAsync(context: Context): List<FeedbackRecord> = withContext(Dispatchers.IO) {
        historyMutex.withLock { loadHistory(context) }
    }

    private fun saveHistory(context: Context, list: List<FeedbackRecord>) {
        val trimmed = list.take(MAX_RECORDS)
        val encoded = JSONArray(trimmed.map(FeedbackRecord::toJson)).toString()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, encoded).apply()
    }

    suspend fun refreshReplies(context: Context, force: Boolean = false): List<FeedbackRecord> = withContext(Dispatchers.IO) {
        var previousRefreshAt = 0L
        var stampNow = 0L
        val idsToQuery: List<String> = historyMutex.withLock {
            val local = loadHistory(context)
            if (local.isEmpty()) return@withContext local
            val now = System.currentTimeMillis()
            val last = lastAutoRefreshAtMs.get()
            if (!force && last != 0L && now >= last && now - last < AUTO_REFRESH_COOLDOWN_MS) {
                return@withContext local
            }
            previousRefreshAt = last
            stampNow = now
            lastAutoRefreshAtMs.set(now)
            local.take(MAX_RECORDS).mapNotNull { it.id.takeIf(::isValidFeedbackId) }
        }
        if (idsToQuery.isEmpty()) return@withContext loadHistoryAsync(context)

        val repliesMap = runCatching {
            val encodedIds = URLEncoder.encode(idsToQuery.joinToString(","), "UTF-8")
            val (code, body) = httpGet("$REPLIES_ENDPOINT?ids=$encodedIds")
            if (code != 200) return@runCatching null
            val root = JSONObject(body)
            if (!root.optBoolean("ok")) return@runCatching null
            root.optJSONObject("replies") ?: JSONObject()
        }.onFailure { err ->
            if (err is CancellationException) {
                lastAutoRefreshAtMs.compareAndSet(stampNow, previousRefreshAt)
                throw err
            }
        }.getOrNull()

        historyMutex.withLock {
            val fresh = loadHistory(context)
            if (repliesMap == null) return@withLock fresh
            val (merged, changed) = mergeFeedbackReplies(fresh, repliesMap)
            if (changed) saveHistory(context, merged)
            merged
        }
    }

    suspend fun markAllRepliesSeen(context: Context): List<FeedbackRecord> = withContext(Dispatchers.IO) {
        historyMutex.withLock {
            val local = loadHistory(context)
            if (local.isEmpty()) return@withLock local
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
            updated
        }
    }

    suspend fun clearHistory(context: Context) = withContext(Dispatchers.IO) {
        historyMutex.withLock {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().remove(KEY_HISTORY).apply()
            lastAutoRefreshAtMs.set(0L)
        }
    }

    // Strictly sends only user-entered feedback, app version, and device model/SDK.
    // Never attaches student ID, password, balances, timetable data, or logs.
    suspend fun submit(
        context: Context,
        category: String,
        message: String,
        contact: String
    ): FeedbackSubmitResult = withContext(Dispatchers.IO) {
        val cleanCategory = sanitizeFeedbackShortText(category, FEEDBACK_MAX_CATEGORY_LENGTH).ifBlank { "反馈" }
        val trimmed = message.trim()
        if (trimmed.length < 3) {
            return@withContext FeedbackSubmitResult(false, "请至少输入 3 个字的反馈内容")
        }
        val cleanMessage = trimmed.take(FEEDBACK_MAX_MESSAGE_LENGTH)
        val cleanContact = sanitizeFeedbackShortText(contact, FEEDBACK_MAX_CONTACT_LENGTH)
        val payload = buildFeedbackPayload(
            category = cleanCategory,
            message = cleanMessage,
            contact = cleanContact,
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            device = "${Build.MANUFACTURER} ${Build.MODEL} (Android SDK ${Build.VERSION.SDK_INT})"
        )
        runCatching {
            val (code, responseText) = httpPostJson(ENDPOINT, payload.toString())
            val body = runCatching { JSONObject(responseText) }.getOrNull()
            if (code == 200 && body?.optBoolean("ok") == true) {
                val id = body.optText("id").trim().takeIf(::isValidFeedbackId)
                if (id != null) {
                    historyMutex.withLock {
                        val existing = loadHistory(context)
                        val record = FeedbackRecord(
                            id = id,
                            category = cleanCategory,
                            message = cleanMessage,
                            createdAt = nowIso()
                        )
                        saveHistory(context, listOf(record) + existing.filterNot { it.id == id })
                    }
                }
                FeedbackSubmitResult(true, "已收到你的反馈！作者回复后可在「我的记录」查看", id)
            } else {
                val serverError = body?.optText("error")
                    ?.let(::sanitizeFeedbackServerError)
                    ?.takeIf(String::isNotBlank)
                FeedbackSubmitResult(false, serverError ?: "提交失败（HTTP $code）")
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }.getOrElse {
            FeedbackSubmitResult(false, "网络异常，请检查网络后再试")
        }
    }

    private fun nowIso(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date())

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpsURLConnection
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
        val conn = URL(url).openConnection() as HttpsURLConnection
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
