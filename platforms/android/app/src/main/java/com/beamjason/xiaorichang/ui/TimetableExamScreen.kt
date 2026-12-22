package com.beamjason.xiaorichang.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamjason.xiaorichang.data.ExamsSnapshot
import com.beamjason.xiaorichang.data.SchoolCalendar
import com.beamjason.xiaorichang.data.TimetableExam
import com.beamjason.xiaorichang.data.weekday

internal val examAccent = Color(0xFFF59E0B)
internal val examContainer: Color @Composable get() = if (timetableDark) Color(0xFF3D2A12) else Color(0xFFFFF1DC)
internal val examText: Color @Composable get() = if (timetableDark) Color(0xFFFFDFB0) else Color(0xFF78350F)

@Composable
internal fun UpcomingExamCard(exams: ExamsSnapshot?, now: Long, open: () -> Unit) {
    val upcoming = exams?.upcoming(now).orEmpty()
    val background = if (upcoming.isNotEmpty()) examContainer else MaterialTheme.colorScheme.surface
    val ink = if (upcoming.isNotEmpty()) examText else MaterialTheme.colorScheme.onSurface
    Card(onClick = open, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = background)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.AutoMirrored.Outlined.Assignment, null, tint = if (upcoming.isNotEmpty()) examAccent else MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (upcoming.isEmpty()) "考试安排" else "近期考试 · ${upcoming.size} 场", fontSize = 14.sp, color = ink, fontWeight = FontWeight.SemiBold)
                upcoming.take(3).forEach { exam ->
                    Text("${exam.day?.let(SchoolCalendar::dayTitle).orEmpty()}  ${exam.timeLabel}  ${exam.name}", fontSize = 12.sp,
                        color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (upcoming.isEmpty()) Text(if (exams == null) "同步教务考表" else "暂无近期考试", fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Filled.ChevronRight, null, tint = ink)
        }
    }
}

@Composable
fun TimetableExamsScreen(snapshot: ExamsSnapshot?, error: String?, padding: PaddingValues, sync: () -> Unit) = TimetableStyle {
    val now = System.currentTimeMillis()
    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).verticalScroll(rememberScrollState())
        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = sync, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Refresh, null)
            Spacer(Modifier.width(8.dp))
            Text("同步考试安排")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (snapshot == null) {
            Text("同步后可在今日页和周课表查看考试安排。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(snapshot.semester, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (snapshot.items.isEmpty()) Text("本学期暂无考试安排", color = MaterialTheme.colorScheme.onSurfaceVariant)
            snapshot.items.forEach { exam ->
                val finished = exam.finishedAt?.let { it <= now } == true
                val background = if (finished) MaterialTheme.colorScheme.surface else examContainer
                Card(colors = CardDefaults.cardColors(containerColor = background), shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(exam.name, color = if (finished) MaterialTheme.colorScheme.onSurface else examText, fontWeight = FontWeight.SemiBold)
                        val day = exam.day?.let { "${SchoolCalendar.dayTitle(it)} · 周${teachingDays[weekday(it)-1]}" }
                        Text(listOfNotNull(day, exam.timeLabel, "已结束".takeIf { finished }).joinToString(" · "), fontSize = 13.sp)
                        val location = listOf(exam.room, exam.seat.takeIf(String::isNotBlank)?.let { "座位 $it" }.orEmpty(), exam.round)
                            .filter(String::isNotBlank).joinToString(" · ")
                        if (location.isNotBlank()) Text(location, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
