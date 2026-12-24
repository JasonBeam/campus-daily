package com.beamjason.xiaorichang.data

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import androidx.core.content.ContextCompat

internal data class TimetableCalendarEvent(
    val title: String,
    val room: String,
    val start: Long,
    val end: Long,
    val leadMinutes: Int
)

internal fun TimetableSnapshot.calendarEvents(settings: TimetablePreferences, now: Long): Set<TimetableCalendarEvent> {
    val monday = settings.customFirstMonday ?: firstMonday ?: return emptySet()
    val windowEnd = SchoolCalendar.addDays(SchoolCalendar.startOfDay(now), 21)
    val periods = settings.periods
    return buildSet {
        for (course in courses) {
            if (course.name in settings.exemptCourseNames) continue
            if (course.day !in 1..7 || course.lastPeriod < course.firstPeriod) continue
            val start = periods.getOrNull(course.firstPeriod - 1)?.start ?: continue
            val end = periods.getOrNull(course.lastPeriod - 1)?.end ?: continue
            for (week in course.weeks) {
                if (week !in 1..totalWeeks) continue
                val date = SchoolCalendar.addDays(monday, (week - 1) * 7 + course.day - 1)
                val eventStart = date + start * 60_000L
                val eventEnd = date + end * 60_000L
                if (eventEnd <= now || eventStart >= windowEnd) continue
                add(TimetableCalendarEvent("上课：${course.name}", course.room, eventStart, eventEnd, settings.leadMinutes))
            }
        }
    }
}

internal sealed interface CalendarReminderStatus {
    data object Off : CalendarReminderStatus
    data object PermissionRequired : CalendarReminderStatus
    data object NoTimetable : CalendarReminderStatus
    data object Failed : CalendarReminderStatus
    data class Synced(val count: Int) : CalendarReminderStatus
}

internal object TimetableCalendar {
    val permissions = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

    fun hasPermission(context: Context): Boolean = permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    @Synchronized
    fun refresh(context: Context): CalendarReminderStatus {
        val settings = TimetablePreferencesStore(context).read()
        val state = context.getSharedPreferences("timetable.calendar", Context.MODE_PRIVATE)
        val managed = state.getBoolean("managed", false)
        if (!settings.calendarReminderEnabled && !managed) return CalendarReminderStatus.Off
        if (!hasPermission(context)) return CalendarReminderStatus.PermissionRequired
        return runCatching {
            val calendar = CourseCalendarProvider(context)
            if (!settings.calendarReminderEnabled) {
                calendar.clear()
                check(state.edit().remove("managed").commit())
                CalendarReminderStatus.Off
            } else {
                val timetable = activeTimetable(context)
                val events = timetable?.calendarEvents(settings, System.currentTimeMillis()).orEmpty()
                if (events.isNotEmpty() && !managed) check(state.edit().putBoolean("managed", true).commit())
                calendar.replaceCourses(events)
                if (timetable == null || (settings.customFirstMonday ?: timetable.firstMonday) == null) CalendarReminderStatus.NoTimetable
                else CalendarReminderStatus.Synced(events.size)
            }
        }.getOrElse { CalendarReminderStatus.Failed }
    }

    @Synchronized
    fun clearManaged(context: Context): Boolean {
        val state = context.getSharedPreferences("timetable.calendar", Context.MODE_PRIVATE)
        if (!state.getBoolean("managed", false)) return true
        if (!hasPermission(context)) return false
        return runCatching {
            CourseCalendarProvider(context).clear()
            state.edit().remove("managed").commit()
        }.getOrDefault(false)
    }

    @Synchronized
    fun test(context: Context): Long? {
        if (!hasPermission(context) || !TimetablePreferencesStore(context).read().calendarReminderEnabled) return null
        return runCatching {
            val state = context.getSharedPreferences("timetable.calendar", Context.MODE_PRIVATE)
            check(state.edit().putBoolean("managed", true).commit())
            val now = System.currentTimeMillis()
            val start = ((now + 35_000L) / 60_000L + 1) * 60_000L
            CourseCalendarProvider(context).replaceTest(
                TimetableCalendarEvent("校日常 · 系统日历提醒测试", "", start, start + 15 * 60_000L, 0)
            )
            (start - now) / 1_000L
        }.getOrNull()
    }
}

internal class CourseCalendarProvider(context: Context) {
    private val resolver = context.contentResolver
    private val account = "${context.packageName}.timetable"
    private val accountType = CalendarContract.ACCOUNT_TYPE_LOCAL
    private val calendarName = "campus-timetable"

    fun replaceCourses(events: Set<TimetableCalendarEvent>) = replace("course", events)

    fun replaceTest(event: TimetableCalendarEvent) = replace("test", setOf(event))

    fun clear() {
        val id = findCalendar() ?: return
        resolver.delete(syncUri(Events.CONTENT_URI), "${Events.CALENDAR_ID} = ? AND ${Events.SYNC_DATA1} IN (?, ?)",
            arrayOf(id.toString(), "course", "test"))
    }

    private fun replace(kind: String, requested: Set<TimetableCalendarEvent>) {
        val id = findCalendar() ?: if (requested.isEmpty()) return else createCalendar()
        val remaining = requested.toMutableSet()
        val obsolete = mutableListOf<Long>()
        val projection = arrayOf(Events._ID, Events.TITLE, Events.EVENT_LOCATION, Events.DTSTART, Events.DTEND, Events.SYNC_DATA2)
        val selection = "${Events.CALENDAR_ID} = ? AND ${Events.SYNC_DATA1} = ? AND ${Events.DELETED} = 0"
        checkNotNull(resolver.query(syncUri(Events.CONTENT_URI), projection, selection, arrayOf(id.toString(), kind), null)).use { rows ->
            while (rows.moveToNext()) {
                val event = TimetableCalendarEvent(rows.getString(1).orEmpty(), rows.getString(2).orEmpty(), rows.getLong(3),
                    rows.getLong(4), rows.getString(5)?.toIntOrNull() ?: -1)
                if (!remaining.remove(event)) obsolete.add(rows.getLong(0))
            }
        }
        val eventsUri = syncUri(Events.CONTENT_URI)
        for (chunk in obsolete.chunked(80)) {
            val batch = ArrayList(chunk.map { event -> ContentProviderOperation.newDelete(ContentUris.withAppendedId(eventsUri, event)).build() })
            resolver.applyBatch(CalendarContract.AUTHORITY, batch)
        }
        for (chunk in remaining.chunked(80)) {
            val batch = ArrayList<ContentProviderOperation>(chunk.size * 2)
            for (event in chunk) {
                val eventOperation = batch.size
                batch.add(ContentProviderOperation.newInsert(eventsUri)
                    .withValue(Events.CALENDAR_ID, id).withValue(Events.TITLE, event.title)
                    .withValue(Events.EVENT_LOCATION, event.room).withValue(Events.DTSTART, event.start)
                    .withValue(Events.DTEND, event.end).withValue(Events.EVENT_TIMEZONE, "Asia/Shanghai")
                    .withValue(Events.HAS_ALARM, 1)
                    .withValue(Events.SYNC_DATA1, kind).withValue(Events.SYNC_DATA2, event.leadMinutes.toString()).build())
                batch.add(ContentProviderOperation.newInsert(Reminders.CONTENT_URI)
                    .withValueBackReference(Reminders.EVENT_ID, eventOperation)
                    .withValue(Reminders.MINUTES, event.leadMinutes).withValue(Reminders.METHOD, Reminders.METHOD_ALERT).build())
            }
            resolver.applyBatch(CalendarContract.AUTHORITY, batch)
        }
    }

    private fun findCalendar(): Long? = checkNotNull(resolver.query(Calendars.CONTENT_URI, arrayOf(Calendars._ID),
        "${Calendars.ACCOUNT_NAME} = ? AND ${Calendars.ACCOUNT_TYPE} = ? AND ${Calendars.NAME} = ?",
        arrayOf(account, accountType, calendarName), null)).use { rows ->
        if (rows.moveToFirst()) rows.getLong(0) else null
    }

    private fun createCalendar(): Long {
        val values = ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, account)
            put(Calendars.ACCOUNT_TYPE, accountType)
            put(Calendars.OWNER_ACCOUNT, account)
            put(Calendars.NAME, calendarName)
            put(Calendars.CALENDAR_DISPLAY_NAME, "校日常课表")
            put(Calendars.CALENDAR_COLOR, 0xFFF2600C.toInt())
            put(Calendars.CALENDAR_TIME_ZONE, "Asia/Shanghai")
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER)
            put(Calendars.VISIBLE, 1)
            put(Calendars.SYNC_EVENTS, 1)
            put(Calendars.MAX_REMINDERS, 1)
            put(Calendars.ALLOWED_REMINDERS, Reminders.METHOD_ALERT.toString())
        }
        return ContentUris.parseId(checkNotNull(resolver.insert(syncUri(Calendars.CONTENT_URI), values)))
    }

    private fun syncUri(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, account)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE, accountType).build()
}
