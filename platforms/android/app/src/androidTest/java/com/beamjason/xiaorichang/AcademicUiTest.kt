package com.beamjason.xiaorichang

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.beamjason.xiaorichang.data.*
import com.beamjason.xiaorichang.ui.*
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class AcademicUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun downloadedExamAppearsInTodayAndOnItsTeachingWeek() {
        val now = System.currentTimeMillis()
        val today = SchoolCalendar.startOfDay(now)
        val monday = SchoolCalendar.addDays(today, 1 - weekday(today))
        val courses = TimetableSnapshot("示例学期", monday, 1, now, emptyList(), emptyList())
        val exams = ExamsSnapshot("示例学期", now, listOf(TimetableExam("示例考试", today, 9 * 60, 1440, "示例考场", "01", "期末", "")))
        val week = mutableStateOf(false)
        compose.setContent {
            NativeTheme {
                TimetableScreen(courses, exams, TimetablePreferences(), week.value, PaddingValues(), null, {}, {}, {}, {})
            }
        }
        compose.onNodeWithText("近期考试 · 1 场").assertIsDisplayed()
        compose.onNodeWithText("示例考试", substring = true).assertIsDisplayed()
        compose.runOnIdle { week.value = true }
        compose.onNodeWithText("示例考试").assertIsDisplayed()
    }

    @Test fun capsuleCollapsesMovesAndExpandsInBothDirections() {
        compose.setContent {
            val campus = rememberSaveable { mutableStateOf(false) }
            NativeTheme {
                RefinedTabBar(if (campus.value) 1 else 0, { index ->
                    campus.value = if (campus.value) index != 0 else index == 2
                }, rememberLayerBackdrop(), GlassMode.SOLID, if (campus.value) campusServiceTabs else timetableTabs)
            }
        }
        fun capsule() = compose.onNodeWithTag("campus-tab-capsule").fetchSemanticsNode().boundsInRoot
        val compact = capsule().width
        compose.mainClock.autoAdvance = false

        fun switchGroup(button: String, movesLeft: Boolean): Float {
            val startWidth = capsule().width
            compose.onNodeWithText(button).performClick()
            compose.mainClock.advanceTimeBy(120)
            assertTrue("The capsule first shrinks", capsule().width < startWidth)

            compose.mainClock.advanceTimeBy(130)
            val travelStart = capsule()
            assertTrue("The capsule only fits the campus icon and label", travelStart.width < compact / 2)
            compose.onNodeWithText("校园").assertIsDisplayed()
            listOf("今日", "周课表", "课表", "订单", "设备").forEach { label ->
                compose.onNodeWithText(label).assertDoesNotExist()
            }

            compose.mainClock.advanceTimeBy(190)
            val travelEnd = capsule()
            assertTrue("The capsule keeps its width while travelling", abs(travelEnd.width - travelStart.width) < 1f)
            val distance = travelEnd.center.x - travelStart.center.x
            assertTrue("The capsule moves toward the new campus slot", if (movesLeft) distance < -8f else distance > 8f)

            compose.mainClock.advanceTimeBy(160)
            val opening = capsule()
            assertTrue("The capsule expands after travelling", opening.width > travelEnd.width)
            compose.mainClock.advanceTimeBy(260)
            val settled = capsule().width
            assertTrue("The capsule continues expanding to its full width", settled > opening.width)
            return settled
        }

        assertTrue("The campus group fits four tabs", switchGroup("校园", movesLeft = true) > compact)
        assertTrue("The timetable group returns to its original width", abs(switchGroup("课表", movesLeft = false) - compact) < 1f)
        compose.onNodeWithText("今日").assertIsDisplayed()
        compose.onNodeWithText("周课表").assertIsDisplayed()
    }
}
