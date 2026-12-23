package com.beamjason.xiaorichang.data

import com.beamjason.xiaorichang.security.SecureStore
import org.json.JSONArray
import org.json.JSONObject

data class TimetableExam(val name: String, val day: Long?, val start: Int?, val end: Int?, val room: String, val seat: String, val round: String, val rawTime: String) {
    val timeLabel get() = if (start != null && end != null) "${bellTime(start)}–${bellTime(end)}" else "时间待定"
    val finishedAt get() = day?.let { it + (end ?: 1440) * 60_000L }

    fun json() = JSONObject().put("name", name).put("day", day ?: JSONObject.NULL).put("start", start ?: JSONObject.NULL)
        .put("end", end ?: JSONObject.NULL).put("room", room).put("seat", seat).put("round", round).put("rawTime", rawTime)

    companion object {
        fun read(j: JSONObject) = TimetableExam(j.getString("name"), j.optLong("day").takeUnless { j.isNull("day") },
            j.optInt("start").takeUnless { j.isNull("start") }, j.optInt("end").takeUnless { j.isNull("end") },
            j.optNonNullString("room"), j.optNonNullString("seat"), j.optNonNullString("round"), j.optNonNullString("rawTime"))
    }
}

data class ExamsSnapshot(val semester: String, val syncedAt: Long, val items: List<TimetableExam>) {
    fun upcoming(now: Long) = items.filter { it.finishedAt?.let { end -> end > now } == true }
    fun json() = JSONObject().put("semester", semester).put("syncedAt", syncedAt).put("items", JSONArray(items.map(TimetableExam::json)))

    companion object {
        fun read(j: JSONObject) = ExamsSnapshot(j.getString("semester"), j.getLong("syncedAt"),
            j.getJSONArray("items").let { rows -> List(rows.length()) { TimetableExam.read(rows.getJSONObject(it)) } })
    }
}

class ExamStore(private val store: SecureStore) {
    fun read(account: String): ExamsSnapshot? = store.get(KEY)?.let { bytes ->
        val entry = JSONObject(bytes.decodeToString())
        if (entry.getString("owner") == account) ExamsSnapshot.read(entry.getJSONObject("value")) else null
    }

    fun write(account: String, value: ExamsSnapshot) {
        val entry = JSONObject().put("owner", account).put("value", value.json())
        store.put(KEY, entry.toString().encodeToByteArray())
    }

    fun clear() {
        store.remove(KEY)
    }

    private companion object { const val KEY = "timetable.exams.v1" }
}

internal object ExamReportParser {
    private val date = Regex("(\\d{4})[-/年](\\d{1,2})[-/月](\\d{1,2})")
    private val time = Regex("(\\d{1,2}[:：]\\d{2})\\s*[-~～至—–－]+\\s*(\\d{1,2}[:：]\\d{2})")

    fun read(report: JSONObject, now: Long): ExamsSnapshot? {
        val semester = report.optNonNullString("semester").trim().takeIf(String::isNotEmpty) ?: return null
        val rows = report.optJSONArray("exams") ?: return null
        val exams = List(rows.length()) { index ->
            val row = rows.optJSONObject(index) ?: return null
            val name = row.optNonNullString("name").substringAfter(']').trim().takeIf(String::isNotEmpty) ?: return null
            val raw = row.optNonNullString("time").trim()
            val day = date.find(raw)?.destructured?.let { (year, month, day) ->
                runCatching { SchoolCalendar.dateMillis(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()
            }
            val interval = time.find(raw)?.destructured?.let { (from, to) ->
                val start = readBellTime(from)
                val end = readBellTime(to)
                if (start != null && end != null && start < end) start to end else null
            }
            TimetableExam(name, day, interval?.first, interval?.second, row.optNonNullString("room").trim(),
                row.optNonNullString("seat").trim(), row.optNonNullString("round").trim(), raw)
        }.distinctBy { listOf(it.name, it.day, it.start, it.end, it.room, it.seat) }
            .sortedWith(compareBy<TimetableExam> { it.day ?: Long.MAX_VALUE }.thenBy { it.start ?: Int.MAX_VALUE }.thenBy(TimetableExam::name))
        return ExamsSnapshot(semester, now, exams)
    }
}
