package com.beamjason.xiaorichang.data

import com.beamjason.xiaorichang.security.SecureStore
import java.util.Calendar
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

data class TimetableCourse(
    val name: String,
    val teacher: String,
    val room: String,
    val day: Int,
    val firstPeriod: Int,
    val lastPeriod: Int,
    val weeks: List<Int>
) {
    val periodsLabel: String get() = if (firstPeriod == lastPeriod) "第${firstPeriod}节" else "第${firstPeriod}–${lastPeriod}节"

    fun json() = JSONObject().put("name", name).put("teacher", teacher).put("room", room)
        .put("day", day).put("first", firstPeriod).put("last", lastPeriod).put("weeks", JSONArray(weeks))

    companion object {
        fun read(json: JSONObject) = TimetableCourse(
            json.getString("name"), json.getString("teacher"), json.getString("room"), json.getInt("day"),
            json.getInt("first"), json.getInt("last"), json.getJSONArray("weeks").let { week ->
                List(week.length(), week::getInt)
            }
        )
    }
}

data class UnscheduledCourse(val name: String, val teacher: String, val description: String) {
    fun json() = JSONObject().put("name", name).put("teacher", teacher).put("description", description)

    companion object {
        fun read(json: JSONObject) = UnscheduledCourse(json.getString("name"), json.getString("teacher"), json.getString("description"))
    }
}

data class TimetableSnapshot(
    val semester: String,
    val firstMonday: Long?,
    val totalWeeks: Int,
    val syncedAt: Long,
    val courses: List<TimetableCourse>,
    val unscheduled: List<UnscheduledCourse>
) {
    fun weekOf(date: Long): Int? = firstMonday?.let { start ->
        val days = (SchoolCalendar.startOfDay(date) - start) / DAY_MS
        if (days < 0) 0 else (days / 7 + 1).toInt()
    }

    fun classesFor(date: Long, exemptNames: Set<String> = emptySet()): List<TimetableCourse> = weekOf(date)?.let { week ->
        courses.filter { it.day == weekday(date) && week in it.weeks && it.name !in exemptNames }
    }.orEmpty()

    fun withPreferences(settings: TimetablePreferences): TimetableSnapshot =
        if (settings.customFirstMonday != null) copy(firstMonday = settings.customFirstMonday) else this

    fun json(): JSONObject = JSONObject().put("semester", semester).put("totalWeeks", totalWeeks)
        .put("syncedAt", syncedAt).put("firstMonday", firstMonday ?: JSONObject.NULL)
        .put("courses", JSONArray(courses.map(TimetableCourse::json)))
        .put("unscheduled", JSONArray(unscheduled.map(UnscheduledCourse::json)))

    companion object {
        fun read(json: JSONObject) = TimetableSnapshot(
            json.getString("semester"), json.optLong("firstMonday").takeUnless { json.isNull("firstMonday") },
            json.getInt("totalWeeks"), json.getLong("syncedAt"),
            json.getJSONArray("courses").objects().map(TimetableCourse::read),
            json.getJSONArray("unscheduled").objects().map(UnscheduledCourse::read)
        )
    }
}

class TimetableStore(private val store: SecureStore) {
    fun read(account: String): TimetableSnapshot? {
        val bytes = store.get(KEY) ?: return null
        val json = JSONObject(bytes.decodeToString())
        return if (json.getString("owner") == account) TimetableSnapshot.read(json.getJSONObject("value")) else null
    }

    fun write(account: String, snapshot: TimetableSnapshot) {
        val bytes = JSONObject().put("owner", account).put("value", snapshot.json()).toString().encodeToByteArray()
        store.put(KEY, bytes)
    }

    fun clear() {
        store.remove(KEY)
    }

    private companion object { const val KEY = "timetable.snapshot.v1" }
}

private const val DAY_MS = 86_400_000L

fun weekday(date: Long): Int = ((SchoolCalendar.calendar(date).get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1

private fun JSONArray.objects() = List(length(), ::getJSONObject)

internal fun JSONObject.optNonNullString(key: String, fallback: String = ""): String =
    if (isNull(key)) fallback else optString(key, fallback)

internal fun JSONArray.optNonNullString(index: Int, fallback: String = ""): String =
    if (isNull(index)) fallback else optString(index, fallback)

internal object TimetableParser {
    private val section = Regex("[\\[［]\\s*(\\d{1,2})(?:\\s*[-~～—–－]\\s*(\\d{1,2}))?\\s*[\\]］]")
    private val weekTail = Regex("(?:^|\\s)([0-9]+(?:\\s*[-~～—–－至]\\s*[0-9]+)?(?:\\s*[,，、]\\s*[0-9]+(?:\\s*[-~～—–－至]\\s*[0-9]+)?)*)\\s*周?\\s*(?:[（(]?\\s*([单双])\\s*周?\\s*[）)]?)?\\s*$")
    private val weekRange = Regex("(\\d+)(?:\\s*[-~～—–－至]\\s*(\\d+))?")

    fun read(report: JSONObject, now: Long): TimetableSnapshot? {
        val blocks = report.optJSONArray("blocks") ?: return null
        val summary = report.optJSONArray("summary") ?: return null
        val parsed = List(blocks.length()) { index ->
            val block = blocks.optJSONObject(index) ?: return null
            parseBlock(block) ?: return null
        }.distinct()
        val scheduledNames = parsed.mapTo(mutableSetOf()) { it.name }
        val unscheduled = buildList {
            for (index in 0 until summary.length()) {
                val row = summary.optJSONObject(index) ?: return null
                val name = row.optNonNullString("name").substringAfter(']').trim()
                if (name.isEmpty() || name in scheduledNames) continue
                add(
                    UnscheduledCourse(
                        name,
                        row.optNonNullString("teacher").substringAfter(']').trim(),
                        row.optNonNullString("description").trim()
                    )
                )
            }
        }.distinct()
        val semester = report.optNonNullString("semester")
        val startMonday = firstMonday(report, now)
        val adjusted = applySemesterAdjustments(parsed, semester, startMonday)
        return TimetableSnapshot(
            semester, startMonday,
            maxOf(report.optInt("totalWeeks").coerceIn(0, 35), adjusted.maxOfOrNull { it.weeks.last() } ?: 0, 1), now,
            adjusted.sortedWith(compareBy(TimetableCourse::day, TimetableCourse::firstPeriod, TimetableCourse::name)), unscheduled
        )
    }

    /** 2026-2027学年第一学期第 19 周周一至周三按第 5 周周一至周三调课补排（教务课表未同步第 19 周）。 */
    private fun applySemesterAdjustments(
        courses: List<TimetableCourse>,
        semester: String,
        firstMonday: Long?
    ): List<TimetableCourse> {
        val term1Start = SchoolCalendar.dateMillis(2026, 8, 31)
        val is2026Term1 = semester.contains("2026-2027学年第一学期") || firstMonday == term1Start
        if (!is2026Term1 || courses.isEmpty()) return courses
        val existingWeek19 = courses
            .filter { 19 in it.weeks }
            .mapTo(mutableSetOf()) { listOf(it.name, it.day, it.firstPeriod, it.lastPeriod) }
        return courses.map { course ->
            val key = listOf(course.name, course.day, course.firstPeriod, course.lastPeriod)
            if (course.day in 1..3 && 5 in course.weeks && 19 !in course.weeks && key !in existingWeek19) {
                existingWeek19 += key
                course.copy(weeks = (course.weeks + 19).sorted())
            } else {
                course
            }
        }
    }

    private fun parseBlock(block: JSONObject): TimetableCourse? {
        val name = block.optNonNullString("name").trim()
        val day = block.optInt("day")
        val details = block.optNonNullString("details").replace(Regex("[\\s\\u00a0]+"), " ").trim()
        val periods = section.find(details) ?: return null
        val first = periods.groupValues[1].toInt()
        val last = periods.groupValues[2].toIntOrNull() ?: first
        val beforePeriods = details.substring(0, periods.range.first)
        val tail = weekTail.find(beforePeriods) ?: return null
        val parity = tail.groupValues[2]
        val weeks = weekRange.findAll(tail.groupValues[1]).flatMap { match ->
            val from = match.groupValues[1].toIntOrNull() ?: 0
            val until = match.groupValues[2].toIntOrNull() ?: from
            (maxOf(from, 1)..minOf(until, 35)).asSequence()
        }.filter { parity.isEmpty() || (it % 2 == 1) == (parity == "单") }.distinct().sorted().toList()
        if (name.isEmpty() || day !in 1..7 || first !in 1..20 || last !in first..20 || weeks.isEmpty()) return null
        return TimetableCourse(name, beforePeriods.substring(0, tail.range.first).trim(),
            details.substring(periods.range.last + 1).trim(), day, first, last, weeks)
    }

    private fun firstMonday(report: JSONObject, now: Long): Long? {
        val currentWeek = report.optInt("currentWeek").takeIf { it in 1..35 } ?: return null
        val month = report.optInt("mondayMonth")
        val day = report.optInt("mondayDay")
        val year = SchoolCalendar.calendar(now).get(Calendar.YEAR)
        val monday = (year - 1..year + 1).mapNotNull { candidate ->
            runCatching { SchoolCalendar.dateMillis(candidate, month, day) }.getOrNull()
        }.filter { weekday(it) == 1 }.minByOrNull { abs(it - now) } ?: return null
        if (abs(monday - now) > 14 * DAY_MS) return null
        return SchoolCalendar.addDays(monday, -7 * (currentWeek - 1))
    }
}
