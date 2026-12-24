package com.beamjason.xiaorichang.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import com.beamjason.xiaorichang.data.SchoolCalendar
import com.beamjason.xiaorichang.data.BellPeriod
import com.beamjason.xiaorichang.data.ExamsSnapshot
import com.beamjason.xiaorichang.data.TimetablePreferences
import com.beamjason.xiaorichang.data.TimetableCourse
import com.beamjason.xiaorichang.data.TimetableSnapshot
import com.beamjason.xiaorichang.data.weekday
import java.util.Calendar
import kotlinx.coroutines.delay
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.abs
import androidx.compose.ui.unit.LayoutDirection

internal val teachingDays = listOf("一", "二", "三", "四", "五", "六", "日")
internal data class TimetablePalette(val accent: Color, val lightCard: Color, val lightText: Color, val darkCard: Color, val darkText: Color) {
    fun card(dark: Boolean) = if (dark) darkCard else lightCard
    fun text(dark: Boolean) = if (dark) darkText else lightText
}

private fun palette(accent: Long, lightCard: Long, lightText: Long, darkCard: Long, darkText: Long) =
    TimetablePalette(Color(accent), Color(lightCard), Color(lightText), Color(darkCard), Color(darkText))

private val timetablePalettes = listOf(
    palette(0xFF3B82F6, 0xFFE5F0FF, 0xFF163D7A, 0xFF1A2D4A, 0xFFC5DCFF),
    palette(0xFF10B981, 0xFFE3F7EE, 0xFF124E3A, 0xFF15382C, 0xFFB5F0D7),
    palette(0xFFF59E0B, 0xFFFFF1DC, 0xFF6B3C09, 0xFF3D2A12, 0xFFFFDFB0),
    palette(0xFF8B5CF6, 0xFFF1E9FF, 0xFF47217A, 0xFF2D2047, 0xFFDCCBFF),
    palette(0xFFF43F5E, 0xFFFDE8EA, 0xFF7A2228, 0xFF3F1D22, 0xFFFFC8CE),
    palette(0xFF06B6D4, 0xFFE1F6F9, 0xFF124A54, 0xFF14353C, 0xFFB3ECF3),
    palette(0xFF84CC16, 0xFFEEF6DF, 0xFF384F12, 0xFF273516, 0xFFD9EBBA),
    palette(0xFFEC4899, 0xFFFCE8F3, 0xFF701D46, 0xFF3D1A2E, 0xFFFFC7E2),
    palette(0xFFF97316, 0xFFFCECE2, 0xFF693112, 0xFF3B2214, 0xFFFFD6BC),
    palette(0xFF6366F1, 0xFFE9ECFC, 0xFF253275, 0xFF1F2447, 0xFFCFD6FF)
)

private fun timetableColors(courses: List<TimetableCourse>): Map<String, TimetablePalette> =
    courses.map(TimetableCourse::name).distinct().mapIndexed { index, name ->
        name to timetablePalettes[index % timetablePalettes.size]
    }.toMap()

private val defaultAurora = listOf(timetablePalettes[1].accent, timetablePalettes[0].accent, timetablePalettes[3].accent)
internal val timetableDark: Boolean @Composable get() = MaterialTheme.colorScheme.background.luminance() < .15f
internal fun dayMinutes(now: Long) = SchoolCalendar.calendar(now).run { get(Calendar.HOUR_OF_DAY) * 60 + get(Calendar.MINUTE) }
private fun TimetableCourse.startBell(periods: List<BellPeriod>) = periods.getOrNull(firstPeriod - 1)
private fun TimetableCourse.endBell(periods: List<BellPeriod>) = periods.getOrNull(lastPeriod - 1)

@Composable
fun TimetableStyle(content: @Composable () -> Unit) {
    val dark = timetableDark
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFFA8C7FF), onPrimary = Color(0xFF002F65), primaryContainer = Color(0xFF164579),
        onPrimaryContainer = Color(0xFFD7E3FF), background = Color(0xFF0E1117), surface = Color(0xFF171C26),
        surfaceContainer = Color(0xFF151922), surfaceContainerHighest = Color(0xFF252C3A),
        onSurface = Color(0xFFE3E5ED), onSurfaceVariant = Color(0xFFC1C6D3), outlineVariant = Color(0xFF414753)
    ) else lightColorScheme(
        primary = Color(0xFF245CA3), onPrimary = Color.White, primaryContainer = Color(0xFFD7E3FF),
        onPrimaryContainer = Color(0xFF001B3E), background = Color(0xFFF5F7FA), surface = Color.White,
        surfaceContainer = Color.White, surfaceContainerHighest = Color(0xFFE2E7F0),
        onSurface = Color(0xFF191C22), onSurfaceVariant = Color(0xFF424753), outlineVariant = Color(0xFFC3C7D2)
    )
    MaterialTheme(colorScheme = colors, content = content)
}

internal fun activeTimetableAccent(snapshot: TimetableSnapshot?, settings: TimetablePreferences, now: Long): Color? {
    val effective = snapshot?.withPreferences(settings) ?: return null
    val colors = timetableColors(effective.courses)
    val periods = settings.periods
    val todayLessons = effective.classesFor(now, settings.exemptCourseNames)
    val nextDate = SchoolCalendar.addDays(now, 1)
    val minutes = dayMinutes(now)
    val showTomorrow = todayLessons.none { minutes < (it.endBell(periods)?.end ?: 1440) } &&
        effective.classesFor(nextDate, settings.exemptCourseNames).isNotEmpty()
    val date = if (showTomorrow) nextDate else now
    val lessons = effective.classesFor(date, settings.exemptCourseNames)
    val focus = lessons.firstOrNull { showTomorrow || minutes < (it.endBell(periods)?.end ?: 1440) }
    return focus?.let { colors[it.name] ?: timetablePalettes.first() }?.accent
}

@Composable
fun TimetableSyncScreen(
    status: String,
    cancel: () -> Unit,
    isExam: Boolean = false,
    completed: Boolean = false
) = TimetableStyle {
    val dark = timetableDark
    val bgColor = if (dark) Color(0xFF0E1117) else Color(0xFF101521)
    Scaffold(containerColor = bgColor) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.weight(1f))
            if (isExam) {
                KekeEarthLoader(
                    size = 128.dp,
                    completed = completed,
                    label = if (completed) "同步完成" else "Connecting..."
                )
                Spacer(Modifier.height(18.dp))
            } else {
                KekeMetaBallsLoader(
                    modifier = Modifier.size(width = 260.dp, height = 230.dp),
                    color = Color.White,
                    successColor = Color(0xFF22C55E),
                    completed = completed
                )
                Spacer(Modifier.height(12.dp))
            }
            AnimatedContent(
                targetState = status,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
                label = "同步状态文案"
            ) { text ->
                Text(
                    text,
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (isExam) "正在后台查询本学期考试轮次，稍候片刻" else "正在后台解析整学期课表与校历",
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 13.5.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = cancel, modifier = Modifier.padding(bottom = 24.dp)) {
                Text("取消", color = Color(0xFFA8C7FF))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimetableScreen(
    snapshot: TimetableSnapshot?, exams: ExamsSnapshot?, settings: TimetablePreferences, showWeek: Boolean,
    padding: PaddingValues, syncError: String?, onSync: () -> Unit, onOpenWeek: () -> Unit, onSettings: () -> Unit, onExams: () -> Unit,
    onToggleExempt: (String) -> Unit = {}
) = TimetableStyle {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(15_000)
        }
    }
    var tomorrow by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var showUnscheduled by rememberSaveable { mutableStateOf(false) }
    val pageState = rememberSaveableStateHolder()
    val effectiveSnapshot = remember(snapshot, settings.customFirstMonday) { snapshot?.withPreferences(settings) }
    val courseColors = remember(effectiveSnapshot) { timetableColors(effectiveSnapshot?.courses.orEmpty()) }
    val coursePalette: (TimetableCourse) -> TimetablePalette = { courseColors[it.name] ?: timetablePalettes.first() }
    val periods = settings.periods
    val todayLessons = effectiveSnapshot?.classesFor(now, settings.exemptCourseNames).orEmpty()
    val nextDate = SchoolCalendar.addDays(now, 1)
    val showTomorrow = tomorrow ?: (effectiveSnapshot != null && todayLessons.none { dayMinutes(now) < (it.endBell(periods)?.end ?: 1440) }
        && effectiveSnapshot.classesFor(nextDate, settings.exemptCourseNames).isNotEmpty())
    val date = if (showTomorrow) nextDate else now
    val lessons = effectiveSnapshot?.classesFor(date, settings.exemptCourseNames).orEmpty()
    val minutes = dayMinutes(now)
    val focus = lessons.firstOrNull { showTomorrow || minutes < (it.endBell(periods)?.end ?: 1440) }
    var detail by remember { mutableStateOf<TimetableCourse?>(null) }

    val topPadding = PaddingValues(
        start = padding.calculateStartPadding(LayoutDirection.Ltr),
        end = padding.calculateEndPadding(LayoutDirection.Ltr),
        top = padding.calculateTopPadding()
    )
    val bottomPadding = padding.calculateBottomPadding()
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        TimetableAurora(if (showWeek) null else focus?.let(coursePalette)?.accent, Modifier.matchParentSize())
        Column(Modifier.fillMaxSize().padding(topPadding).consumeWindowInsets(topPadding)) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (showWeek) "周课表" else "课表", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                IconButton(onClick = onSync, modifier = Modifier.testTag("timetable-sync")) { Icon(Icons.Filled.Refresh, "刷新课表") }
                IconButton(onClick = onSettings) { Icon(Icons.Filled.Tune, "课表设置") }
            }
            if (syncError != null) Text(syncError, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                color = LocalCampusTokens.current.notice, style = MaterialTheme.typography.bodySmall)
            when {
                effectiveSnapshot == null -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 12.dp, bottom = 24.dp + bottomPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    if (showWeek) Button(onClick = onSync) { Text("同步教务课表后查看周视图") }
                    else EmptyTimetable(onSync)
                    Box(Modifier.padding(horizontal = 16.dp)) { UpcomingExamCard(exams, now, onExams) }
                }
                showWeek -> pageState.SaveableStateProvider("week") {
                    TimetableWeek(
                        effectiveSnapshot, exams, periods, now,
                        showNonCurrentWeek = settings.showNonCurrentWeek,
                        exemptNames = settings.exemptCourseNames,
                        bottomPadding = bottomPadding,
                        palette = coursePalette, openExams = onExams
                    ) { detail = it }
                }
                else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp).padding(top = 6.dp, bottom = 24.dp + bottomPadding), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (showTomorrow) "明日课表预告" else "今日课程", fontSize = 24.sp,
                                fontWeight = FontWeight.ExtraBold, letterSpacing = (-.3).sp, color = MaterialTheme.colorScheme.onSurface)
                            val week = effectiveSnapshot.weekOf(date)
                            val weekLabel = when {
                                week == null -> "周次待确认"
                                week < 1 -> "未开学"
                                week > effectiveSnapshot.totalWeeks -> "已结课"
                                else -> "第 $week 周"
                            }
                            Text("$weekLabel · 周${teachingDays[weekday(date) - 1]} · ${SchoolCalendar.dayTitle(date)}",
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TimetableDaySegment(showTomorrow) { tomorrow = it }
                    }
                    AnimatedContent(targetState = showTomorrow, transitionSpec = {
                        val direction = if (targetState) 1 else -1
                        (fadeIn(tween(220)) + slideInHorizontally(tween(220)) { direction * it / 25 }) togetherWith
                            (fadeOut(tween(160)) + slideOutHorizontally(tween(160)) { -direction * it / 25 })
                    }, label = "日期课程") { next ->
                        TimetableDayContent(effectiveSnapshot, if (next) nextDate else now, next, minutes, periods,
                            settings.exemptCourseNames, coursePalette, onOpenWeek) { detail = it }
                    }
                    UpcomingExamCard(exams, now, onExams)
                    if (effectiveSnapshot.unscheduled.isNotEmpty()) UnscheduledCard(effectiveSnapshot, showUnscheduled) { showUnscheduled = !showUnscheduled }
                }
            }
        }
    }
    detail?.let { lesson ->
        val isExempt = lesson.name in settings.exemptCourseNames
        TimetableDetail(lesson, coursePalette(lesson), periods, isExempt,
            onToggleExempt = { onToggleExempt(lesson.name); detail = null }) { detail = null }
    }
}

@Composable
private fun TimetableDayContent(
    snapshot: TimetableSnapshot, date: Long, tomorrow: Boolean, minutes: Int,
    periods: List<BellPeriod>, exemptNames: Set<String>,
    colors: (TimetableCourse) -> TimetablePalette, onOpenWeek: () -> Unit, openCourse: (TimetableCourse) -> Unit
) {
    val lessons = snapshot.classesFor(date, exemptNames)
    val focus = lessons.firstOrNull { tomorrow || minutes < (it.endBell(periods)?.end ?: 1440) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        when {
            snapshot.firstMonday == null -> TimetableNotice(Icons.Outlined.CalendarMonth, "教务未返回周次", "可从周课表查看各周课程", onOpenWeek)
            focus != null -> TimetableHero(focus, colors(focus), periods, tomorrow, minutes) { openCourse(focus) }
            lessons.isEmpty() -> TimetableNotice(Icons.Outlined.WbSunny, if (tomorrow) "明天也没有排课" else "今天没有排课", null, freeDay = true)
            else -> TimetableNotice(Icons.Outlined.CheckCircle, "今日课程已全部结束", "右上角可切到「明天」提前查看明日安排")
        }
        if (lessons.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${if (tomorrow) "明天" else "今天"}共 ${lessons.size} 门课", fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("离线已缓存", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .8f))
                }
                lessons.forEach { lesson -> TimetableTimeline(lesson, colors(lesson), periods, tomorrow, minutes) { openCourse(lesson) } }
            }
        }
    }
}

@Composable
private fun UnscheduledCard(snapshot: TimetableSnapshot, expanded: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = colors.surface.copy(alpha = .88f)),
        border = BorderStroke(1.dp, colors.onSurface.copy(alpha = .06f))) {
        Column(Modifier.animateContentSize()) {
            Row(Modifier.fillMaxWidth().clickable(onClick = toggle).heightIn(min = 56.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("无固定时间 / 网课（${snapshot.unscheduled.size}）", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (expanded) "收起" else "展开", tint = colors.onSurfaceVariant)
            }
            if (expanded) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                snapshot.unscheduled.forEach { course ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(course.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        if (course.description.isNotBlank()) Text(course.description, fontSize = 12.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimetableDetail(
    lesson: TimetableCourse,
    palette: TimetablePalette,
    periods: List<BellPeriod>,
    isExempt: Boolean,
    onToggleExempt: () -> Unit,
    close: () -> Unit
) {
    val dark = timetableDark
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 22.dp)) {
            Text(lesson.name, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text("教务同步", Modifier.background(palette.card(dark), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = palette.text(dark))
            Spacer(Modifier.height(18.dp))
            DetailRow("时间", "周${teachingDays[lesson.day - 1]} ${lesson.periodsLabel}（${lesson.timeRange(periods)}）")
            DetailRow("教室", lesson.room.ifBlank { "地点待定" })
            if (lesson.teacher.isNotBlank()) DetailRow("教师", lesson.teacher)
            DetailRow("周次", weekRanges(lesson.weeks))
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onToggleExempt) {
                    Icon(if (isExempt) Icons.Outlined.Restore else Icons.Outlined.HearingDisabled, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (isExempt) "恢复显示" else "设为免听")
                }
                TextButton(onClick = close) { Text("关闭") }
            }
        }
    }
}

private fun weekRanges(weeks: List<Int>): String = weeks.distinct().sorted().fold(mutableListOf<IntRange>()) { ranges, week ->
    val previous = ranges.lastOrNull()
    if (previous != null && week == previous.last + 1) ranges[ranges.lastIndex] = previous.first..week
    else ranges.add(week..week)
    ranges
}.joinToString("、", postfix = "周") { if (it.first == it.last) "${it.first}" else "${it.first}-${it.last}" }

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Text(label, Modifier.width(46.dp), fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun TimetableAurora(active: Color?, modifier: Modifier) {
    CampusAuroraBackground(
        colorStops = kekeAuroraPalette(active),
        modifier = modifier,
        heightFraction = 0.46f,
        opacity = 0.92f,
        dark = timetableDark
    )
}

@Composable
private fun TimetableDaySegment(tomorrow: Boolean, select: (Boolean) -> Unit) {
    RubberSegment(
        items = listOf(
            RubberSegmentItem(false, "今天"),
            RubberSegmentItem(true, "明天")
        ),
        value = tomorrow,
        onChanged = select,
        modifier = Modifier.width(122.dp),
        height = 36.dp,
        fontSize = 13.sp,
        radius = 11.dp,
        inset = 3.dp
    )
}

@Composable
private fun EmptyTimetable(sync: () -> Unit) {
    Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(76.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Today, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Text("一秒打开今日课表", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.onSurface)
        Text("同步整学期课表和校历，保存后可离线查看。", fontSize = 14.sp, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = sync, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
            Icon(Icons.AutoMirrored.Filled.Login, null)
            Spacer(Modifier.width(8.dp))
            Text("一键登录并同步教务课表")
        }
    }
}

@Composable
private fun TimetableNotice(icon: ImageVector, title: String, text: String?, onClick: (() -> Unit)? = null, freeDay: Boolean = false) {
    val shape = RoundedCornerShape(22.dp)
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(shape).background(if (freeDay) colors.primaryContainer else colors.surfaceContainerHighest)
        .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)).padding(20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (freeDay) {
            Box(Modifier.size(48.dp).background(colors.primary.copy(alpha = .13f), RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(26.dp), tint = colors.primary)
            }
        } else Icon(icon, null, Modifier.size(30.dp), tint = colors.primary)
        Column {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            if (text != null) Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun TimetableCourse.timeRange(periods: List<BellPeriod>) =
    "${startBell(periods)?.startLabel ?: "--:--"}–${endBell(periods)?.endLabel ?: "--:--"}"

@Composable
private fun TimetableHero(lesson: TimetableCourse, palette: TimetablePalette, periods: List<BellPeriod>, tomorrow: Boolean, minutes: Int, open: () -> Unit) {
    val accent = palette.accent
    val start = lesson.startBell(periods)?.start
    val end = lesson.endBell(periods)?.end
    val ongoing = !tomorrow && start != null && end != null && minutes in start until end
    val badge = when {
        tomorrow -> "明日第一节${lesson.startBell(periods)?.startLabel?.let { " · $it" }.orEmpty()}"
        ongoing -> "正在上课 · 还剩 ${end - minutes} 分钟下课"
        start != null -> "下一节课 · ${countdown(start - minutes)}"
        else -> "下一节课"
    }
    val shape = RoundedCornerShape(22.dp)
    val tint by animateColorAsState(accent, tween(360), label = "当前课程颜色")
    val hsl = remember(tint) { FloatArray(3).also { ColorUtils.colorToHSL(tint.toArgb(), it) } }
    val gradient = Brush.linearGradient(0f to Color.hsl(hsl[0], (hsl[1] * .85f).coerceIn(.35f, .85f), (hsl[2] * .42f).coerceIn(.14f, .28f)),
        .52f to Color.hsl(hsl[0], hsl[1], (hsl[2] * .74f).coerceIn(.28f, .46f)),
        1f to Color.hsl((hsl[0] + 14f) % 360f, hsl[1], (hsl[2] * .96f).coerceIn(.42f, .56f)))
    Column(Modifier.fillMaxWidth().shadow(12.dp, shape, clip = false, ambientColor = tint, spotColor = tint)
        .clip(shape).background(gradient)
        .border(1.dp, Color.White.copy(alpha = .14f), shape).clickable(onClick = open).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(badge, Modifier.background(Color.White.copy(alpha = .18f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp),
            color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text(lesson.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, lineHeight = 27.sp)
        TimetableMeta(Icons.Filled.Place, lesson.room.ifBlank { "教室待定" }, Color.White)
        TimetableMeta(Icons.Outlined.Schedule, listOf(lesson.timeRange(periods), lesson.periodsLabel, lesson.teacher).filter(String::isNotBlank).joinToString(" · "), Color.White.copy(alpha = .88f))
        if (ongoing) {
            val progress by animateFloatAsState((minutes - start).toFloat() / (end - start), tween(350), label = "上课进度")
            val track = RoundedCornerShape(10.dp)
            Box(Modifier.fillMaxWidth().height(5.dp).clip(track).background(Color.White.copy(alpha = .24f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Color.White, track))
            }
        }
    }
}

@Composable
private fun TimetableTimeline(lesson: TimetableCourse, palette: TimetablePalette, periods: List<BellPeriod>, tomorrow: Boolean, minutes: Int, open: () -> Unit) {
    val accent = palette.accent
    val dark = timetableDark
    val startBell = lesson.startBell(periods)
    val endBell = lesson.endBell(periods)
    val start = startBell?.start
    val end = endBell?.end
    val ongoing = !tomorrow && start != null && end != null && minutes in start until end
    val ended = !tomorrow && minutes >= (end ?: 1440)
    val shape = RoundedCornerShape(18.dp)
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().alpha(if (ended) .52f else 1f).clip(shape).background(colors.surface.copy(alpha = .9f))
        .border(if (ongoing) 1.5.dp else 1.dp, accent.copy(alpha = if (ongoing) 1f else .22f), shape)
        .clickable(onClick = open).padding(14.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.width(54.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(startBell?.startLabel ?: "--:--", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
            Text(endBell?.endLabel ?: "--:--", fontSize = 12.sp, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            val period = if (lesson.firstPeriod == lesson.lastPeriod) lesson.periodsLabel else "${lesson.firstPeriod}-${lesson.lastPeriod}节"
            Text(period, Modifier.background(palette.card(dark), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 10.sp, color = palette.text(dark), fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.padding(horizontal = 12.dp).width(4.dp).height(58.dp).background(accent, RoundedCornerShape(4.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(lesson.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
            TimetableMeta(Icons.Outlined.Place, lesson.room.ifBlank { "地点待定" }, maxLines = 1)
            if (lesson.teacher.isNotEmpty()) Text(lesson.teacher, fontSize = 12.sp, color = colors.onSurfaceVariant.copy(alpha = .85f))
        }
    }
}

@Composable
private fun TimetableMeta(icon: ImageVector, text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines: Int = 2) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(icon, null, Modifier.size(15.dp), tint = color)
        Text(text, fontSize = 13.sp, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

private fun countdown(minutes: Int): String = when {
    minutes <= 0 -> "即将开始"
    minutes < 60 -> "$minutes 分钟后"
    minutes % 60 == 0 -> "${minutes / 60} 小时后"
    else -> "${minutes / 60} 小时 ${minutes % 60} 分钟后"
}
