package com.beamjason.xiaorichang

import android.content.ContentUris
import android.content.ContentValues
import android.content.ContextWrapper
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.beamjason.xiaorichang.data.CourseCalendarProvider
import com.beamjason.xiaorichang.data.TimetableCalendar
import com.beamjason.xiaorichang.data.TimetableCalendarEvent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimetableCalendarTest {
    @Test fun syncWritesAnAlertUpdatesItAndClearsOnlyManagedEvents() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        TimetableCalendar.permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(target.packageName, it) }
        val context = object : ContextWrapper(target) {
            override fun getPackageName(): String = "${target.packageName}.calendar-test"
        }
        val account = "${context.packageName}.timetable"
        val resolver = target.contentResolver
        val provider = CourseCalendarProvider(context)
        val start = System.currentTimeMillis() + 3_600_000L
        val event = TimetableCalendarEvent("示例单位测试课程", "示例教室", start, start + 2_700_000L, 15)
        var calendarId: Long? = null
        try {
            provider.replaceCourses(setOf(event))
            calendarId = checkNotNull(resolver.query(Calendars.CONTENT_URI, arrayOf(Calendars._ID),
                "${Calendars.ACCOUNT_NAME} = ? AND ${Calendars.ACCOUNT_TYPE} = ?",
                arrayOf(account, CalendarContract.ACCOUNT_TYPE_LOCAL), null)).use {
                check(it.moveToFirst())
                it.getLong(0)
            }
            fun classId(): Long = checkNotNull(resolver.query(Events.CONTENT_URI, arrayOf(Events._ID),
                "${Events.CALENDAR_ID} = ? AND ${Events.TITLE} = ? AND ${Events.DELETED} = 0",
                arrayOf(calendarId.toString(), event.title), null)).use {
                assertEquals(1, it.count)
                it.moveToFirst()
                it.getLong(0)
            }
            val id = classId()
            provider.replaceCourses(setOf(event))
            assertEquals(id, classId())

            val otherEvent = resolver.insert(Events.CONTENT_URI, ContentValues().apply {
                put(Events.CALENDAR_ID, calendarId)
                put(Events.TITLE, "示例手动日程")
                put(Events.DTSTART, start)
                put(Events.DTEND, start + 60_000L)
                put(Events.EVENT_TIMEZONE, "Asia/Shanghai")
            })
            provider.replaceCourses(setOf(event.copy(leadMinutes = 30)))
            val reminderMinutes = checkNotNull(resolver.query(Reminders.CONTENT_URI, arrayOf(Reminders.MINUTES, Reminders.METHOD),
                "${Reminders.EVENT_ID} = ?", arrayOf(classId().toString()), null)).use {
                assertEquals(1, it.count)
                it.moveToFirst()
                assertEquals(Reminders.METHOD_ALERT, it.getInt(1))
                it.getInt(0)
            }
            assertEquals(30, reminderMinutes)
            provider.replaceTest(event.copy(title = "示例日历提醒", leadMinutes = 0))
            provider.clear()
            checkNotNull(resolver.query(Events.CONTENT_URI, arrayOf(Events._ID),
                "${Events.CALENDAR_ID} = ? AND ${Events.DELETED} = 0", arrayOf(calendarId.toString()), null)).use {
                assertEquals(1, it.count)
                it.moveToFirst()
                assertEquals(ContentUris.parseId(checkNotNull(otherEvent)), it.getLong(0))
            }
        } finally {
            calendarId?.let {
                val uri = ContentUris.withAppendedId(Calendars.CONTENT_URI, it).buildUpon()
                    .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                    .appendQueryParameter(Calendars.ACCOUNT_NAME, account)
                    .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()
                resolver.delete(uri, null, null)
            }
        }
    }
}
