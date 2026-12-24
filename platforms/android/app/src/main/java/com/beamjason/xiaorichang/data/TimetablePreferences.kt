package com.beamjason.xiaorichang.data

import android.content.Context
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

data class BellPeriod(val start: Int, val end: Int) {
    val startLabel get() = bellTime(start)
    val endLabel get() = bellTime(end)
}

fun bellTime(minutes: Int): String = String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)

fun readBellTime(value: String): Int? {
    val match = Regex("(\\d{1,2}):(\\d{2})").matchEntire(value.replace('：', ':').trim()) ?: return null
    val (hour, minute) = match.destructured.toList().map(String::toInt)
    return if (hour in 0..23 && minute in 0..59) hour * 60 + minute else null
}

enum class TimetableCampus(val label: String, val periods: List<BellPeriod>) {
    XINGHU("星湖校区", bellPeriods("08:00-08:45 08:55-09:40 10:00-10:45 10:55-11:40 14:30-15:15 15:25-16:10 16:30-17:15 17:25-18:10 19:30-20:15 20:25-21:10 21:20-22:05")),
    DAWANG("大旺校区", bellPeriods("08:15-09:00 09:05-09:50 10:05-10:50 10:55-11:40 14:15-15:00 15:05-15:50 16:00-16:45 16:50-17:35 19:30-20:15 20:20-21:05 21:10-21:55"));
}

private fun bellPeriods(ranges: String): List<BellPeriod> = ranges.split(' ').map { range ->
    BellPeriod(requireNotNull(readBellTime(range.substringBefore('-'))), requireNotNull(readBellTime(range.substringAfter('-'))))
}

fun validBellSchedule(periods: List<BellPeriod>): Boolean = periods.size == 11 &&
    periods.all { it.start in 0..1439 && it.end in 0..1439 && it.start < it.end } &&
    periods.zipWithNext().all { (before, after) -> before.end <= after.start }

data class TimetablePreferences(
    val campus: TimetableCampus = TimetableCampus.XINGHU,
    val customPeriods: List<BellPeriod>? = null,
    val reminderEnabled: Boolean = false,
    val leadMinutes: Int = 15,
    val calendarReminderEnabled: Boolean = false,
    val customFirstMonday: Long? = null,
    val showNonCurrentWeek: Boolean = false,
    val exemptCourseNames: Set<String> = emptySet(),
    val onboardingDone: Boolean = false,
    val dormPromptDismissed: Boolean = false,
    val setupBannerDismissed: Boolean = false
) {
    val periods get() = customPeriods ?: campus.periods

    fun clearAccountScoped(): TimetablePreferences = copy(
        customFirstMonday = null,
        exemptCourseNames = emptySet(),
        dormPromptDismissed = false,
        setupBannerDismissed = false
    )
}

fun clearAccountScoped(current: TimetablePreferences): TimetablePreferences = current.clearAccountScoped()

class TimetablePreferencesStore(context: Context) {
    private val prefs = context.getSharedPreferences("timetable.preferences", Context.MODE_PRIVATE)

    fun read(): TimetablePreferences = runCatching {
        val json = JSONObject(prefs.getString("settings", "{}").orEmpty())
        val campus = TimetableCampus.entries.firstOrNull { it.name == json.optNonNullString("campus") } ?: TimetableCampus.XINGHU
        val periods = json.optJSONArray("periods")?.let { array ->
            List(array.length()) { index -> array.getJSONArray(index).let { BellPeriod(it.getInt(0), it.getInt(1)) } }
        }?.takeIf(::validBellSchedule)
        val firstMonday = json.optLong("customFirstMonday").takeIf { json.has("customFirstMonday") && !json.isNull("customFirstMonday") && it > 0L }
        val exempt = json.optJSONArray("exemptCourses")?.let { array ->
            buildSet {
                for (i in 0 until array.length()) {
                    array.optNonNullString(i).trim().takeIf(String::isNotEmpty)?.let(::add)
                }
            }
        }.orEmpty()
        TimetablePreferences(
            campus = campus,
            customPeriods = periods,
            reminderEnabled = json.optBoolean("reminder"),
            leadMinutes = json.optInt("lead", 15).takeIf { it in reminderLeadOptions } ?: 15,
            calendarReminderEnabled = json.optBoolean("calendarReminder"),
            customFirstMonday = firstMonday,
            showNonCurrentWeek = json.optBoolean("showNonCurrentWeek"),
            exemptCourseNames = exempt,
            onboardingDone = json.optBoolean("onboardingDone"),
            dormPromptDismissed = json.optBoolean("dormPromptDismissed"),
            setupBannerDismissed = json.optBoolean("setupBannerDismissed")
        )
    }.getOrDefault(TimetablePreferences())

    fun write(settings: TimetablePreferences): Boolean {
        val json = JSONObject()
            .put("campus", settings.campus.name)
            .put("reminder", settings.reminderEnabled)
            .put("lead", settings.leadMinutes)
            .put("calendarReminder", settings.calendarReminderEnabled)
            .put("showNonCurrentWeek", settings.showNonCurrentWeek)
            .put("onboardingDone", settings.onboardingDone)
            .put("dormPromptDismissed", settings.dormPromptDismissed)
            .put("setupBannerDismissed", settings.setupBannerDismissed)
        settings.customPeriods?.let { json.put("periods", JSONArray(it.map { p -> JSONArray(listOf(p.start, p.end)) })) }
        settings.customFirstMonday?.let { json.put("customFirstMonday", it) }
        if (settings.exemptCourseNames.isNotEmpty()) {
            json.put("exemptCourses", JSONArray(settings.exemptCourseNames.sorted()))
        }
        prefs.edit().putString("settings", json.toString()).apply()
        return true
    }

    fun resetAccountScoped(): TimetablePreferences = read().clearAccountScoped().also(::write)
}

val reminderLeadOptions = listOf(10, 15, 20, 30)
