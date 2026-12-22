package com.beamjason.xiaorichang.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamjason.xiaorichang.data.SchoolCalendar
import com.beamjason.xiaorichang.data.BellPeriod
import com.beamjason.xiaorichang.data.ExamsSnapshot
import com.beamjason.xiaorichang.data.TimetableCourse
import com.beamjason.xiaorichang.data.TimetableExam
import com.beamjason.xiaorichang.data.TimetableSnapshot
import com.beamjason.xiaorichang.data.weekday
import java.util.Calendar
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TimetableWeek(snapshot: TimetableSnapshot, exams: ExamsSnapshot?, periods: List<BellPeriod>, now: Long,
    showNonCurrentWeek: Boolean = false, exemptNames: Set<String> = emptySet(),
    bottomPadding: Dp = 0.dp,
    palette: (TimetableCourse) -> TimetablePalette, openExams: () -> Unit, open: (TimetableCourse) -> Unit) {
    val current = snapshot.weekOf(now)
    val pages = rememberPagerState(initialPage = ((current ?: 1) - 1).coerceIn(0, snapshot.totalWeeks - 1)) { snapshot.totalWeeks }
    val scope = rememberCoroutineScope()
    var weekPicker by remember { mutableStateOf(false) }
    var overlap by remember { mutableStateOf<List<TimetableCourse>>(emptyList()) }
    val selectedWeek = pages.currentPage + 1
    val colors = MaterialTheme.colorScheme
    fun jump(week: Int) { scope.launch { pages.animateScrollToPage(week - 1) } }

    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { jump(selectedWeek - 1) }, enabled = selectedWeek > 1, modifier = Modifier.size(38.dp)) {
            Icon(Icons.Filled.ChevronLeft, "上一周")
        }
        Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable { weekPicker = true }.padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("第 $selectedWeek 周", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            if (selectedWeek == current) Text("本周", Modifier.background(colors.primaryContainer, RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 11.sp, color = colors.primary)
            Icon(Icons.Filled.ArrowDropDown, "选择周次", Modifier.size(19.dp), tint = colors.onSurface)
        }
        IconButton(onClick = { jump(selectedWeek + 1) }, enabled = selectedWeek < snapshot.totalWeeks, modifier = Modifier.size(38.dp)) {
            Icon(Icons.Filled.ChevronRight, "下一周")
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = openExams) {
            Icon(Icons.AutoMirrored.Outlined.Assignment, null, Modifier.size(16.dp), tint = examAccent)
            Spacer(Modifier.width(3.dp))
            val count = exams?.items.orEmpty().count { it.day?.let(snapshot::weekOf) == selectedWeek }
            Text(if (count == 0) "考试" else "考试 · $count", fontSize = 12.sp)
        }
        if (current != null && current in 1..snapshot.totalWeeks && current != selectedWeek) {
            TextButton(onClick = { jump(current) }) { Text("回本周", fontSize = 13.sp) }
        }
    }
    HorizontalPager(state = pages, modifier = Modifier.fillMaxSize()) { page ->
        val week = page + 1
        val weekExams = exams?.items.orEmpty().filter { it.day?.let(snapshot::weekOf) == week }
        WeekGrid(snapshot, week, weekExams, periods, now, showNonCurrentWeek, exemptNames, bottomPadding, palette, openExams) { group ->
            if (group.size == 1) open(group.single()) else overlap = group
        }
    }
    if (weekPicker) ModalBottomSheet(onDismissRequest = { weekPicker = false }, containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Text("切换教学周", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(14.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                (1..snapshot.totalWeeks).forEach { week ->
                    FilterChip(selected = week == selectedWeek, onClick = { jump(week); weekPicker = false },
                        label = { Text(if (week == current) "第${week}周(本周)" else "第${week}周") })
                }
            }
        }
    }
    if (overlap.isNotEmpty()) ModalBottomSheet(onDismissRequest = { overlap = emptyList() }, containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            Text("该时段有重叠课程", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("点选查看详情", Modifier.padding(top = 4.dp, bottom = 12.dp), fontSize = 12.5.sp, color = colors.onSurfaceVariant)
            overlap.forEach { lesson ->
                Row(Modifier.fillMaxWidth().clickable { overlap = emptyList(); open(lesson) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(lesson.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(listOf(lesson.room.ifBlank { "地点待定" }, lesson.teacher).filter(String::isNotBlank).joinToString(" · "),
                            fontSize = 13.sp, color = colors.onSurfaceVariant)
                    }
                    Icon(Icons.Filled.ChevronRight, null, tint = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun WeekGrid(snapshot: TimetableSnapshot, week: Int, exams: List<TimetableExam>, periods: List<BellPeriod>, now: Long,
    showNonCurrentWeek: Boolean, exemptNames: Set<String>, bottomPadding: Dp,
    palette: (TimetableCourse) -> TimetablePalette, openExams: () -> Unit, open: (List<TimetableCourse>) -> Unit) {
    val courses = remember(snapshot, week, exemptNames) {
        snapshot.courses.filter { week in it.weeks && it.name !in exemptNames }
    }
    val nonCurrentCourses = remember(snapshot, week, showNonCurrentWeek, exemptNames, courses) {
        if (!showNonCurrentWeek) emptyList()
        else {
            val occupied = mutableSetOf<Pair<Int, Int>>()
            courses.forEach { c -> for (p in c.firstPeriod..c.lastPeriod) occupied.add(c.day to p) }
            snapshot.courses.filter { c ->
                c.name !in exemptNames && week !in c.weeks &&
                    (c.firstPeriod..c.lastPeriod).none { (c.day to it) in occupied }
            }
        }
    }
    val dayCount = if (courses.any { it.day > 5 } || nonCurrentCourses.any { it.day > 5 } ||
        exams.any { it.day?.let(::weekday)?.let { d -> d > 5 } == true }) 7 else 5
    val monday = snapshot.firstMonday?.let { SchoolCalendar.addDays(it, (week - 1) * 7) }
    val colors = MaterialTheme.colorScheme
    val today = if (week == snapshot.weekOf(now)) weekday(now) else -1
    val rowHeight = 60.dp
    val gutter = 38.dp
    val maxPeriod = maxOf(
        if (exams.isEmpty()) 10 else periods.size,
        courses.maxOfOrNull(TimetableCourse::lastPeriod) ?: 0,
        nonCurrentCourses.maxOfOrNull(TimetableCourse::lastPeriod) ?: 0
    )
    val hairline = if (timetableDark) Color.White.copy(alpha = .09f) else Color.Black.copy(alpha = .07f)
    Column(Modifier.fillMaxSize().padding(start = 4.dp, end = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(gutter), contentAlignment = Alignment.Center) {
                if (monday != null) Text("${SchoolCalendar.calendar(monday).get(Calendar.MONTH) + 1}月", fontSize = 11.sp, color = colors.onSurfaceVariant)
            }
            for (day in 1..dayCount) {
                val selected = today == day
                Column(Modifier.weight(1f).padding(horizontal = 2.dp)
                    .background(if (selected) colors.primary else Color.Transparent, RoundedCornerShape(10.dp)).padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("周${teachingDays[day - 1]}", fontSize = 12.sp, color = if (selected) colors.onPrimary else colors.onSurface)
                    if (monday != null) Text("${SchoolCalendar.calendar(SchoolCalendar.addDays(monday, day - 1)).get(Calendar.DAY_OF_MONTH)}",
                        fontSize = 11.sp, color = if (selected) colors.onPrimary.copy(alpha = .8f) else colors.onSurfaceVariant)
                    if (exams.any { it.day?.let(::weekday) == day }) {
                        Text("考试", Modifier.clickable(onClick = openExams).padding(horizontal = 4.dp), fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold, color = if (selected) colors.onPrimary else examText)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp + bottomPadding)) {
            Column(Modifier.width(gutter)) {
                for (period in 1..maxPeriod) {
                    Column(Modifier.fillMaxWidth().height(rowHeight), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text("$period", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
                        periods.getOrNull(period - 1)?.let { Text(it.startLabel, fontSize = 9.sp, color = colors.onSurfaceVariant.copy(alpha = .75f)) }
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).height(rowHeight * maxPeriod)) {
                val columnWidth = maxWidth / dayCount
                Canvas(Modifier.matchParentSize()) {
                    for (period in 0..maxPeriod) {
                        val y = rowHeight.toPx() * period
                        drawLine(hairline, Offset(0f, y), Offset(size.width, y), if (period in listOf(4, 8)) 1.dp.toPx() else .6.dp.toPx())
                    }
                    val minutes = dayMinutes(now)
                    val period = periods.indexOfFirst { minutes in it.start..it.end }.takeIf { it >= 0 }
                    if (today in 1..dayCount && period != null) {
                        val (start, end) = periods[period]
                        val y = rowHeight.toPx() * (period + (minutes - start).toFloat() / (end - start))
                        val x = columnWidth.toPx() * (today - 1) + 3.dp.toPx()
                        drawLine(colors.primary, Offset(x, y), Offset(x + columnWidth.toPx() - 3.dp.toPx(), y), 1.5.dp.toPx())
                        drawCircle(colors.primary, 3.dp.toPx(), Offset(x, y))
                    }
                }
                nonCurrentCourses.groupBy { it.day to it.firstPeriod }.values.forEach { group ->
                    val lesson = group.first()
                    WeekCourse(group, palette(lesson), Modifier.offset(x = columnWidth * (lesson.day - 1) + 2.5.dp,
                        y = rowHeight * (lesson.firstPeriod - 1) + 3.dp).width(columnWidth - 5.dp)
                        .height(rowHeight * (lesson.lastPeriod - lesson.firstPeriod + 1) - 6.dp),
                        nonCurrent = true) { open(group) }
                }
                courses.groupBy { it.day to it.firstPeriod }.values.forEach { group ->
                    val lesson = group.first()
                    WeekCourse(group, palette(lesson), Modifier.offset(x = columnWidth * (lesson.day - 1) + 2.5.dp,
                        y = rowHeight * (lesson.firstPeriod - 1) + 3.dp).width(columnWidth - 5.dp)
                        .height(rowHeight * (lesson.lastPeriod - lesson.firstPeriod + 1) - 6.dp),
                        nonCurrent = false) { open(group) }
                }
                exams.forEach { exam ->
                    val start = exam.start
                    val end = exam.end
                    val day = exam.day?.let(::weekday)
                    if (start != null && end != null && day != null) {
                        val top = (rowHeight * examGridPosition(start, periods)).coerceAtMost(rowHeight * maxPeriod - 40.dp)
                        val bottom = rowHeight * examGridPosition(end, periods)
                        WeekExam(exam, Modifier.offset(x = columnWidth * (day - 1) + 2.5.dp, y = top + 2.dp)
                            .width(columnWidth - 5.dp).height(maxOf(38.dp, bottom - top - 4.dp)), openExams)
                    }
                }
                if (courses.isEmpty() && exams.isEmpty()) Text("这周没有排课", Modifier.align(Alignment.TopCenter).padding(top = 18.dp), color = colors.onSurfaceVariant)
            }
        }
    }
}

internal fun examGridPosition(time: Int, periods: List<BellPeriod>): Float {
    periods.forEachIndexed { index, period ->
        if (time < period.start) return index.toFloat()
        if (time <= period.end) return index + (time - period.start).toFloat() / (period.end - period.start)
    }
    return periods.size.toFloat()
}

@Composable
private fun WeekExam(exam: TimetableExam, modifier: Modifier, open: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val background = examContainer
    val ink = examText
    Column(modifier.clip(shape).background(background).clickable(onClick = open).padding(horizontal = 4.dp, vertical = 4.dp)) {
        Text("考试", color = ink, fontSize = 9.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold)
        Text(exam.name, color = ink, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(exam.timeLabel, color = ink, fontSize = 9.sp, lineHeight = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun WeekCourse(group: List<TimetableCourse>, palette: TimetablePalette, modifier: Modifier, nonCurrent: Boolean = false, open: () -> Unit) {
    val lesson = group.first()
    val dark = timetableDark
    val colors = MaterialTheme.colorScheme
    val text = if (nonCurrent) colors.onSurfaceVariant else palette.text(dark)
    val bg = if (nonCurrent) colors.surfaceContainerHighest.copy(alpha = if (dark) .52f else .72f) else palette.card(dark)
    val shape = RoundedCornerShape(15.dp)
    val room = lesson.room.trim().substringBefore(' ')
    val span = lesson.lastPeriod - lesson.firstPeriod + 1
    Box(modifier.alpha(if (nonCurrent) .68f else 1f).clip(shape).background(bg).clickable(onClick = open).padding(horizontal = 6.dp, vertical = 7.dp)) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Text(if (nonCurrent) "[非本周]\n${lesson.name}" else lesson.name,
                fontSize = if (nonCurrent) 10.sp else 11.sp, lineHeight = 13.5.sp, fontWeight = if (nonCurrent) FontWeight.Medium else FontWeight.SemiBold,
                modifier = if (group.size > 1) Modifier.padding(top = 12.dp) else Modifier,
                maxLines = if (span >= 3) 4 else if (span == 1) 2 else 3, overflow = TextOverflow.Ellipsis, color = text)
            if (room.isNotEmpty()) Text(room, fontSize = 9.5.sp, lineHeight = 11.5.sp, maxLines = if (span == 1) 1 else 2,
                overflow = TextOverflow.Ellipsis, color = text.copy(alpha = .78f), fontWeight = FontWeight.Medium)
        }
        if (group.size > 1) Text("+${group.size - 1}", Modifier.align(Alignment.TopEnd)
            .background(text.copy(alpha = .14f), RoundedCornerShape(6.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
            fontSize = 9.sp, lineHeight = 11.sp, color = text, fontWeight = FontWeight.Bold)
    }
}
