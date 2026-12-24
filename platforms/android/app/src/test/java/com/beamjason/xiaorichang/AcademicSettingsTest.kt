package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.*
import com.beamjason.xiaorichang.ui.examGridPosition
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcademicSettingsTest {
    private val monday = SchoolCalendar.dateMillis(2026, 12, 21)

    @Test fun calendarExportUsesTheSelectedBellsAndTheNextThreeWeeks() {
        val course = TimetableCourse("示例课程", "", "示例教室", 1, 1, 2, listOf(1, 2, 2, 4))
        val timetable = TimetableSnapshot("示例学期", monday, 4, monday, listOf(course, course), emptyList())
        val periods = TimetableCampus.DAWANG.periods.toMutableList().apply { this[0] = BellPeriod(8 * 60 + 35, 9 * 60) }
        val settings = TimetablePreferences(TimetableCampus.DAWANG, periods, leadMinutes = 20)
        val events = timetable.calendarEvents(settings, monday).sortedBy { it.start }

        assertEquals(2, events.size)
        assertEquals(monday + (8 * 60 + 35) * 60_000L, events.first().start)
        assertEquals(monday + (9 * 60 + 50) * 60_000L, events.first().end)
        assertEquals(SchoolCalendar.addDays(monday, 7) + (8 * 60 + 35) * 60_000L, events.last().start)
        assertEquals(20, events.first().leadMinutes)
        assertEquals("示例教室", events.first().room)
        assertEquals(1, timetable.calendarEvents(settings, events.first().end).size)
    }

    @Test fun examReportKeepsPendingRowsAndDeduplicatesAcrossRounds() {
        val dated = JSONObject().put("name", "[0001]示例考试").put("time", "2026-12-22(17周 星期二)08:40-10:40")
            .put("room", "示例教室").put("seat", "01")
        val pending = JSONObject().put("name", "待定考试").put("time", "时间待定")
        val report = JSONObject().put("semester", "示例学期").put("exams", JSONArray(listOf(dated, dated, pending)))
        val result = requireNotNull(ExamReportParser.read(report, monday))

        assertEquals(2, result.items.size)
        assertEquals("示例考试", result.items.first().name)
        assertEquals("08:40–10:40", result.items.first().timeLabel)
        assertEquals("01", result.items.first().seat)
        assertEquals(SchoolCalendar.addDays(monday, 1), result.items.first().day)
        assertNull(result.items.last().day)
        assertEquals(1, result.upcoming(monday).size)
        assertEquals(result, ExamsSnapshot.read(result.json()))
    }

    @Test fun examGridUsesSelectedCampusClockAndKeepsBetweenPeriodTimesVisible() {
        assertEquals(0f, examGridPosition(8 * 60 + 15, TimetableCampus.DAWANG.periods), .001f)
        assertTrue(examGridPosition(8 * 60 + 15, TimetableCampus.XINGHU.periods) > 0f)
        assertEquals(1f, examGridPosition(9 * 60 + 2, TimetableCampus.DAWANG.periods), .001f)
    }

    @Test fun reminderUsesCustomScheduleAndSkipsUnscheduledWeeks() {
        val course = TimetableCourse("示例课", "", "", 1, 1, 2, listOf(2, 4))
        val snapshot = TimetableSnapshot("示例学期", monday, 4, monday, listOf(course), emptyList())
        val defaults = TimetableCampus.DAWANG.periods
        val custom = defaults.toMutableList().also { it[0] = BellPeriod(8 * 60 + 35, 9 * 60) }
        val settings = TimetablePreferences(TimetableCampus.DAWANG, custom, true, 20)
        assertTrue(validBellSchedule(custom))
        assertFalse(validBellSchedule(custom.toMutableList().also { it[0] = BellPeriod(8 * 60, 10 * 60) }))
        val first = requireNotNull(nextCourseReminder(snapshot, settings, monday))
        assertEquals(SchoolCalendar.addDays(monday, 7) + (8 * 60 + 15) * 60_000L, first.due)
        val next = requireNotNull(nextCourseReminder(snapshot, settings, first.due + 1))
        assertEquals(SchoolCalendar.addDays(monday, 21) + (8 * 60 + 15) * 60_000L, next.due)
    }

    @Test fun customFirstMondayAndExemptCoursesApplyAcrossViewsAndReminders() {
        val shiftedMonday = SchoolCalendar.addDays(monday, -7)
        val math = TimetableCourse("高等数学", "", "A101", 1, 1, 2, listOf(2))
        val pe = TimetableCourse("大学体育", "", "操场", 1, 3, 4, listOf(2))
        val snapshot = TimetableSnapshot("示例学期", monday, 4, monday, listOf(math, pe), emptyList())
        val settings = TimetablePreferences(
            customFirstMonday = shiftedMonday,
            exemptCourseNames = setOf("高等数学")
        )
        assertEquals(2, snapshot.withPreferences(settings).weekOf(monday))
        assertEquals(listOf("大学体育"), snapshot.withPreferences(settings).classesFor(monday, settings.exemptCourseNames).map { it.name })
        val reminder = requireNotNull(nextCourseReminder(snapshot, settings, monday))
        assertEquals(listOf("大学体育"), reminder.courses.map { it.name })
        val events = snapshot.calendarEvents(settings, monday)
        assertEquals(1, events.size)
        assertEquals("上课：大学体育", events.single().title)
    }

    @Test fun feedbackPayloadContainsOnlyAllowedFields() {
        val payload = buildFeedbackPayload("Bug 反馈", "  示例问题  ", "user@example.com", "0.3.0 (31)", "TestDevice (Android SDK 35)")
        assertEquals(
            setOf("category", "message", "contact", "appVersion", "configVersion", "device"),
            payload.keys().asSequence().toSet()
        )
        assertEquals("示例问题", payload.getString("message"))
        assertEquals("campus-daily-android", payload.getString("configVersion"))
    }

    @Test fun onboardingFlagsDefaultToFalse() {
        val prefs = TimetablePreferences()
        assertFalse(prefs.onboardingDone)
        assertFalse(prefs.dormPromptDismissed)
        assertFalse(prefs.setupBannerDismissed)
    }

    @Test fun examReportHandlesJsonNullFieldsWithoutLiteralNullStrings() {
        val row = JSONObject()
            .put("name", "[0002]线性代数")
            .put("time", JSONObject.NULL)
            .put("room", JSONObject.NULL)
            .put("seat", JSONObject.NULL)
            .put("round", JSONObject.NULL)
        val report = JSONObject()
            .put("semester", "2026-2027-1")
            .put("exams", JSONArray(listOf(row)))
        val result = requireNotNull(ExamReportParser.read(report, monday))

        assertEquals(1, result.items.size)
        val exam = result.items.single()
        assertEquals("线性代数", exam.name)
        assertEquals("", exam.room)
        assertEquals("", exam.seat)
        assertEquals("", exam.round)
        assertEquals("", exam.rawTime)
        assertNull(exam.day)
        assertEquals("时间待定", exam.timeLabel)

        val nullSemester = JSONObject().put("semester", JSONObject.NULL).put("exams", JSONArray())
        assertNull(ExamReportParser.read(nullSemester, monday))

        val nullNameRow = JSONObject().put("name", JSONObject.NULL).put("time", "2026-12-22 08:40-10:40")
        val nullNameReport = JSONObject().put("semester", "2026-2027-1").put("exams", JSONArray(listOf(nullNameRow)))
        assertNull(ExamReportParser.read(nullNameReport, monday))

        val malformedRowReport = JSONObject().put("semester", "2026-2027-1").put("exams", JSONArray(listOf("bad-row")))
        assertNull(ExamReportParser.read(malformedRowReport, monday))

        val persistedWithNulls = JSONObject()
            .put("name", "线性代数")
            .put("day", JSONObject.NULL)
            .put("start", JSONObject.NULL)
            .put("end", JSONObject.NULL)
            .put("room", JSONObject.NULL)
            .put("seat", JSONObject.NULL)
            .put("round", JSONObject.NULL)
            .put("rawTime", JSONObject.NULL)
        val parsedExam = TimetableExam.read(persistedWithNulls)
        assertEquals("", parsedExam.room)
        assertEquals("", parsedExam.seat)
        assertEquals("", parsedExam.round)
        assertEquals("", parsedExam.rawTime)
    }

    @Test fun clearAccountScopedResetsAccountFieldsAndPreservesDevicePreferences() {
        val customPeriods = TimetableCampus.DAWANG.periods.toMutableList().apply {
            this[0] = BellPeriod(8 * 60 + 30, 9 * 60 + 15)
        }
        val original = TimetablePreferences(
            campus = TimetableCampus.DAWANG,
            customPeriods = customPeriods,
            reminderEnabled = true,
            leadMinutes = 20,
            calendarReminderEnabled = true,
            customFirstMonday = monday,
            showNonCurrentWeek = true,
            exemptCourseNames = setOf("高等数学", "大学体育"),
            onboardingDone = true,
            dormPromptDismissed = true,
            setupBannerDismissed = true
        )

        val cleared = clearAccountScoped(original)
        assertEquals(cleared, original.clearAccountScoped())
        assertNull(cleared.customFirstMonday)
        assertTrue(cleared.exemptCourseNames.isEmpty())
        assertFalse(cleared.dormPromptDismissed)
        assertFalse(cleared.setupBannerDismissed)

        assertEquals(TimetableCampus.DAWANG, cleared.campus)
        assertEquals(customPeriods, cleared.customPeriods)
        assertTrue(cleared.reminderEnabled)
        assertEquals(20, cleared.leadMinutes)
        assertTrue(cleared.calendarReminderEnabled)
        assertTrue(cleared.showNonCurrentWeek)
        assertTrue(cleared.onboardingDone)
    }
}
