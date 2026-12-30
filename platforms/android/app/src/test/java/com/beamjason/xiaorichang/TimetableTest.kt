package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.SchoolCalendar
import com.beamjason.xiaorichang.data.TimetableParser
import com.beamjason.xiaorichang.data.TimetableSnapshot
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimetableTest {
    private val monday = SchoolCalendar.dateMillis(2026, 12, 21)

    @Test fun filtersParityAndDeduplicatesLinkedPeriods() {
        val block = JSONObject().put("name", "示例课程").put("day", 1)
            .put("details", "示例教师 1～6、12-18（双周）［1-4］ 示例教室")
        val report = JSONObject().put("semester", "示例学期").put("currentWeek", 17)
            .put("mondayMonth", 12).put("mondayDay", 21).put("totalWeeks", 20)
            .put("blocks", JSONArray(listOf(block, block)))
            .put("summary", JSONArray(listOf(JSONObject().put("name", "[001]示例课程").put("teacher", "示例教师").put("description", "已排课"),
                JSONObject().put("name", "[002]示例网课").put("teacher", "[007]示例教师").put("description", "线上学习"))))
        val snapshot = requireNotNull(TimetableParser.read(report, monday))

        assertEquals(17, snapshot.weekOf(monday))
        assertEquals(emptyList<Any>(), snapshot.classesFor(monday))
        assertEquals("示例课程", snapshot.classesFor(SchoolCalendar.addDays(monday, 7)).single().name)
        assertEquals(listOf(2, 4, 6, 12, 14, 16, 18), snapshot.courses.single().weeks)
        assertEquals("示例网课", snapshot.unscheduled.single().name)
        assertEquals(snapshot, TimetableSnapshot.read(snapshot.json()))
    }

    @Test fun rejectsMalformedReportAndDoesNotGuessMissingCalendar() {
        val report = JSONObject().put("summary", JSONArray()).put("blocks", JSONArray())
        val snapshot = requireNotNull(TimetableParser.read(report, monday))
        assertNull(snapshot.weekOf(monday))
        report.put("blocks", JSONArray(listOf(JSONObject().put("name", "示例课程").put("day", 1).put("details", "未知格式"))))
        assertNull(TimetableParser.read(report, monday))
    }

    @Test fun handlesJsonNullValuesWithoutLiteralNullStrings() {
        val summaryRow = JSONObject()
            .put("name", "[002]示例网课")
            .put("teacher", JSONObject.NULL)
            .put("description", JSONObject.NULL)
        val report = JSONObject()
            .put("semester", JSONObject.NULL)
            .put("blocks", JSONArray())
            .put("summary", JSONArray(listOf(summaryRow)))
        val snapshot = requireNotNull(TimetableParser.read(report, monday))

        assertEquals("", snapshot.semester)
        assertEquals(1, snapshot.unscheduled.size)
        assertEquals("示例网课", snapshot.unscheduled.single().name)
        assertEquals("", snapshot.unscheduled.single().teacher)
        assertEquals("", snapshot.unscheduled.single().description)

        val nullNameBlock = JSONObject()
            .put("name", JSONObject.NULL)
            .put("day", 1)
            .put("details", "示例教师 1-8周 [1-2] 教室")
        val blockReport = JSONObject()
            .put("semester", "示例学期")
            .put("blocks", JSONArray(listOf(nullNameBlock)))
            .put("summary", JSONArray())
        assertNull(TimetableParser.read(blockReport, monday))
    }

    @Test fun returnsNullOnMalformedSummaryOrBlockRowsInsteadOfThrowing() {
        val badSummary = JSONObject()
            .put("semester", "示例学期")
            .put("blocks", JSONArray())
            .put("summary", JSONArray(listOf("not-an-object")))
        assertNull(TimetableParser.read(badSummary, monday))

        val nullSummaryEntry = JSONObject()
            .put("semester", "示例学期")
            .put("blocks", JSONArray())
            .put("summary", JSONArray(listOf(JSONObject.NULL)))
        assertNull(TimetableParser.read(nullSummaryEntry, monday))

        val badBlock = JSONObject()
            .put("semester", "示例学期")
            .put("blocks", JSONArray(listOf("not-an-object")))
            .put("summary", JSONArray())
        assertNull(TimetableParser.read(badBlock, monday))
    }

    @Test fun mapsWeek5MonToWedToWeek19For2026Term1WithoutDuplicating() {
        val monW5 = JSONObject().put("name", "英语").put("day", 1).put("details", "教师A 1-5,7[5-6] 教室1")
        val tueW5 = JSONObject().put("name", "数据库").put("day", 2).put("details", "教师B 1,5,17[5-6] 教室2")
        val thuW5 = JSONObject().put("name", "周四课").put("day", 4).put("details", "教师C 1,5[3-4] 教室3")
        val monNoW5 = JSONObject().put("name", "无五周").put("day", 1).put("details", "教师D 1-4,7[1-2] 教室4")
        val report = JSONObject()
            .put("semester", "2026-2027学年第一学期")
            .put("currentWeek", 17)
            .put("mondayMonth", 12)
            .put("mondayDay", 21)
            .put("totalWeeks", 20)
            .put("blocks", JSONArray(listOf(monW5, tueW5, thuW5, monNoW5)))
            .put("summary", JSONArray())
        val snapshot = requireNotNull(TimetableParser.read(report, monday))

        assertEquals(listOf(1, 2, 3, 4, 5, 7, 19), snapshot.courses.first { it.name == "英语" }.weeks)
        assertEquals(listOf(1, 5, 17, 19), snapshot.courses.first { it.name == "数据库" }.weeks)
        assertEquals(listOf(1, 5), snapshot.courses.first { it.name == "周四课" }.weeks)
        assertEquals(listOf(1, 2, 3, 4, 7), snapshot.courses.first { it.name == "无五周" }.weeks)
    }
}
