package com.beamjason.xiaorichang.ui

import android.app.DatePickerDialog
import android.app.Dialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Assignment
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.beamjason.xiaorichang.BuildConfig
import com.beamjason.xiaorichang.data.*
import com.beamjason.xiaorichang.widget.CampusAppWidgetProvider
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val StatusGreen = Color(0xFF22C55E)
private val StatusAmber = Color(0xFFF59E0B)

private class DialogHolder<T : Dialog>(var current: T? = null) {
    fun show(next: T) {
        current?.dismiss()
        current = next
        next.setOnDismissListener { if (current === next) current = null }
        next.show()
    }

    fun dismiss() {
        current?.dismiss()
        current = null
    }
}

private fun formatSchoolDate(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("Asia/Shanghai")
    }.format(Date(millis))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimetableSettingsScreen(
    padding: PaddingValues,
    settings: TimetablePreferences,
    snapshot: TimetableSnapshot?,
    exactReminders: Boolean,
    courseSync: String?,
    examSync: String?,
    savedAccountMasked: String?,
    updateState: UpdateState,
    update: (TimetablePreferences) -> Unit,
    setReminder: (Boolean) -> Unit,
    openExactSettings: () -> Unit,
    testReminder: () -> Unit,
    calendarStatus: CalendarReminderStatus?,
    setCalendarReminder: (Boolean) -> Unit,
    retryCalendar: () -> Unit,
    testCalendar: () -> Unit,
    syncCourses: () -> Unit,
    openExams: () -> Unit,
    onClearSavedPassword: () -> Unit,
    onOpenLogin: () -> Unit,
    onClearTimetableData: () -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenUpdatesPage: () -> Unit,
    onReplayOnboarding: () -> Unit = {},
    onMessage: (String) -> Unit
) = TimetableStyle {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var editPeriods by rememberSaveable { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showWidgetSheet by rememberSaveable { mutableStateOf(false) }
    var showFeedback by rememberSaveable { mutableStateOf(false) }
    var showClearConfirm by rememberSaveable { mutableStateOf(false) }
    var showResetConfirm by rememberSaveable { mutableStateOf(false) }
    var unreadFeedback by remember { mutableIntStateOf(0) }
    val dateDialogHolder = remember { DialogHolder<DatePickerDialog>() }
    DisposableEffect(Unit) {
        onDispose { dateDialogHolder.dismiss() }
    }

    LaunchedEffect(Unit) {
        val local = withContext(Dispatchers.IO) { TimetableFeedback.loadHistory(context) }
        unreadFeedback = TimetableFeedback.countUnread(local)
        unreadFeedback = TimetableFeedback.countUnread(TimetableFeedback.refreshReplies(context))
    }

    val effectiveMonday = settings.customFirstMonday ?: snapshot?.firstMonday
    val mondayLabel = effectiveMonday?.let(::formatSchoolDate) ?: "待同步"
    val semesterLabel = snapshot?.semester?.takeIf(String::isNotBlank) ?: "本学期"
    val totalWeeks = snapshot?.totalWeeks ?: 20

    fun pickStartMonday() {
        val cal = SchoolCalendar.calendar(effectiveMonday ?: System.currentTimeMillis())
        val dialog = DatePickerDialog(
            context,
            { _, year, month, dayOfMonth ->
                val picked = SchoolCalendar.dateMillis(year, month + 1, dayOfMonth)
                val monday = SchoolCalendar.addDays(picked, 1 - weekday(picked))
                update(settings.copy(customFirstMonday = monday))
                onMessage("已将第 1 周周一设为 ${formatSchoolDate(monday)}")
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        ).apply {
            setTitle("选择本学期第 1 周的周一日期")
        }
        dateDialogHolder.show(dialog)
    }

    val topPadding = PaddingValues(
        start = padding.calculateStartPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
        end = padding.calculateEndPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
        top = padding.calculateTopPadding()
    )
    Column(
        Modifier
            .fillMaxSize()
            .padding(topPadding)
            .consumeWindowInsets(topPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 4.dp, bottom = 28.dp + padding.calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SettingsLabel("课前提醒")
        TimetableSettingsCard {
            val calendarSummary = when (calendarStatus) {
                is CalendarReminderStatus.Synced ->
                    if (calendarStatus.count > 0) "已写入 ${calendarStatus.count} 节近期课程到「校日常课表」"
                    else "未来三周暂无课程"
                CalendarReminderStatus.NoTimetable -> "同步教务课表后将自动写入系统日历"
                CalendarReminderStatus.PermissionRequired ->
                    if (settings.calendarReminderEnabled) "需要日历权限才能同步"
                    else "需要日历权限才能移除已写入的日程"
                CalendarReminderStatus.Failed -> "暂时无法更新本机日历"
                else -> "写入系统日历，杀后台/重启也能准点响铃"
            }
            SettingsSwitchRow(
                title = "系统日历提醒（推荐）",
                subtitle = calendarSummary,
                checked = settings.calendarReminderEnabled,
                switchDescription = "系统日历提醒开关",
                onCheckedChange = setCalendarReminder
            )
            when (calendarStatus) {
                CalendarReminderStatus.PermissionRequired -> {
                    SettingsDivider()
                    SettingsEntry(Icons.Outlined.EventAvailable, "授予日历权限", "授权后自动写入近期课程日程", retryCalendar)
                }
                CalendarReminderStatus.Failed -> {
                    SettingsDivider()
                    SettingsEntry(Icons.Outlined.Refresh, "重试更新日历", null, retryCalendar)
                }
                else -> Unit
            }
            SettingsDivider()
            SettingsSwitchRow(
                title = "App 本地课前通知",
                subtitle = if (exactReminders) "原生系统闹钟唤醒推送，可与日历双开" else "提醒时间可能受系统后台调度影响",
                checked = settings.reminderEnabled,
                switchDescription = "课前提醒开关",
                onCheckedChange = setReminder
            )
            AnimatedVisibility(
                visible = settings.reminderEnabled || settings.calendarReminderEnabled,
                enter = expandVertically(spring(stiffness = 380f, dampingRatio = 0.85f)) + fadeIn(),
                exit = shrinkVertically(spring(stiffness = 400f, dampingRatio = 0.9f)) + fadeOut()
            ) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                    Text(
                        "提前提醒时长",
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp, bottom = 6.dp)
                    )
                    RubberSegment(
                        items = reminderLeadOptions.map { RubberSegmentItem(it, "${it}分") },
                        value = settings.leadMinutes,
                        onChanged = { update(settings.copy(leadMinutes = it)) },
                        modifier = Modifier.fillMaxWidth(),
                        height = 34.dp,
                        fontSize = 12.5.sp,
                        radius = 10.dp,
                        inset = 3.dp
                    )
                }
            }
            SettingsDivider()
            SettingsEntry(
                icon = Icons.Outlined.NotificationsActive,
                title = "提醒体检与测试",
                subtitle = "检测权限/电池白名单并发送测试提醒",
                onClick = { showDiagnostics = true }
            )
        }

        SettingsLabel("校历与显示")
        TimetableSettingsCard {
            SettingsEntry(
                icon = Icons.Outlined.CalendarMonth,
                title = "校历 · 第 1 周周一 $mondayLabel",
                subtitle = buildString {
                    append("$semesterLabel · 共 $totalWeeks 周")
                    append(if (settings.customFirstMonday != null) "（已手动调整）" else "（点击修改开学日）")
                },
                onClick = ::pickStartMonday
            )
            SettingsDivider()
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.LocationCity, null, Modifier.size(18.dp), tint = colors.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("校区与作息", Modifier.weight(1f), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { editPeriods = true }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.Edit, null, Modifier.size(14.dp), tint = colors.primary)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (settings.customPeriods == null) "自定义节次" else "已自定义节次",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                RubberSegment(
                    items = TimetableCampus.entries.map { campus ->
                        RubberSegmentItem(campus, "${campus.label}（${campus.periods.first().startLabel}）")
                    },
                    value = settings.campus,
                    onChanged = { update(settings.copy(campus = it)) },
                    modifier = Modifier.fillMaxWidth(),
                    height = 34.dp,
                    fontSize = 12.5.sp,
                    radius = 10.dp,
                    inset = 3.dp
                )
            }
            SettingsDivider()
            SettingsEntry(
                icon = Icons.Outlined.Widgets,
                title = "一键添加桌面小组件",
                subtitle = "「校园卡与电量」放桌面",
                onClick = { showWidgetSheet = true }
            )
            SettingsDivider()
            SettingsSwitchRow(
                title = "周课表显示非本周课程",
                subtitle = null,
                checked = settings.showNonCurrentWeek,
                switchDescription = "周课表显示非本周课程开关",
                onCheckedChange = { update(settings.copy(showNonCurrentWeek = it)) }
            )
            settings.exemptCourseNames.sorted().forEach { courseName ->
                SettingsDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.HearingDisabled, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        "免听：$courseName",
                        Modifier.weight(1f),
                        fontSize = 14.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = colors.onSurface
                    )
                    TextButton(onClick = {
                        update(settings.copy(exemptCourseNames = settings.exemptCourseNames - courseName))
                    }) {
                        Text("恢复", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        SettingsLabel("同步、账号与数据")
        TimetableSettingsCard {
            SettingsEntry(
                icon = Icons.Outlined.Sync,
                title = "重新同步教务课表",
                subtitle = courseSync,
                onClick = syncCourses
            )
            SettingsDivider()
            SettingsEntry(
                icon = Icons.AutoMirrored.Outlined.Assignment,
                title = "考试安排与同步",
                subtitle = examSync,
                onClick = openExams
            )
            SettingsDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("记住学号密码（本机加密）", fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (savedAccountMasked != null) "已保存 $savedAccountMasked · 仅存 Keystore"
                        else "仅本机 Keystore 加密存储，过期自动续期",
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = colors.onSurfaceVariant
                    )
                }
                if (savedAccountMasked != null) {
                    TextButton(
                        onClick = onClearSavedPassword,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("清除", fontSize = 12.5.sp)
                    }
                }
                KekeSwitch(
                    checked = savedAccountMasked != null,
                    onCheckedChange = { wantSaved ->
                        if (wantSaved) onOpenLogin() else onClearSavedPassword()
                    },
                    contentDescription = "记住学号密码开关"
                )
            }
            SettingsDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                TextButton(
                    onClick = retryCalendar,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Icon(Icons.Outlined.EventAvailable, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("刷新日历", fontSize = 12.sp, maxLines = 1)
                }
                TextButton(
                    onClick = { showResetConfirm = true },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Icon(Icons.Outlined.RestartAlt, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("重置设置", fontSize = 12.sp, maxLines = 1)
                }
                TextButton(
                    onClick = { showClearConfirm = true },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("清空数据", fontSize = 12.sp, maxLines = 1)
                }
            }
        }

        SettingsLabel("更新与反馈")
        TimetableSettingsCard {
            SettingsEntry(
                icon = Icons.Outlined.SystemUpdate,
                title = "检查软件更新",
                badge = if (updateState.url != null) "有新版" else null,
                subtitle = when {
                    updateState.checking -> "正在检查新版本..."
                    updateState.url != null -> "当前 v${BuildConfig.VERSION_NAME} · 点击查看并更新"
                    else -> "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
                },
                trailing = if (updateState.checking) {
                    { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
                } else null,
                onClick = {
                    if (updateState.url != null) onOpenUpdatesPage()
                    else onCheckUpdate()
                }
            )
            SettingsDivider()
            SettingsEntry(
                icon = Icons.Outlined.Explore,
                title = "重新运行初始引导",
                subtitle = "重新选择校区作息与课前提醒偏好",
                onClick = onReplayOnboarding
            )
            SettingsDivider()
            SettingsEntry(
                icon = Icons.Outlined.Feedback,
                title = "意见反馈与 Bug 上报",
                badge = when {
                    unreadFeedback == 1 -> "作者已回复"
                    unreadFeedback > 1 -> "$unreadFeedback 条新回复"
                    else -> null
                },
                subtitle = if (unreadFeedback > 0) "作者已回复，点击进入「我的记录」查看" else "问题反馈或好点子直传作者",
                onClick = { showFeedback = true }
            )
        }
    }

    if (editPeriods) BellScheduleEditor(settings, { editPeriods = false }) { periods ->
        update(settings.copy(customPeriods = periods))
        editPeriods = false
    }
    if (showDiagnostics) ReminderDiagnosticsSheet(
        calendarEnabled = settings.calendarReminderEnabled,
        exactAllowed = exactReminders,
        onGrantCalendar = { setCalendarReminder(true) },
        onOpenExact = openExactSettings,
        onTestCalendar = testCalendar,
        onTestLocal = testReminder,
        onDismiss = { showDiagnostics = false }
    )
    if (showWidgetSheet) PinWidgetSheet(
        onMessage = onMessage,
        onDismiss = { showWidgetSheet = false }
    )
    if (showFeedback) TimetableFeedbackSheet(
        openHistoryFirst = unreadFeedback > 0,
        onMessage = onMessage,
        onDismiss = {
            showFeedback = false
            scope.launch {
                val updated = withContext(Dispatchers.IO) { TimetableFeedback.loadHistory(context) }
                unreadFeedback = TimetableFeedback.countUnread(updated)
            }
        }
    )
    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("恢复默认课表设置？") },
            text = { Text("将重置手动校历、自定义节次、非本周显示和免听列表，已同步的课表和考试不会删除。") },
            confirmButton = {
                TextButton(onClick = {
                    showResetConfirm = false
                    update(
                        settings.copy(
                            customPeriods = null,
                            customFirstMonday = null,
                            showNonCurrentWeek = false,
                            exemptCourseNames = emptySet()
                        )
                    )
                    onMessage("已恢复默认课表设置")
                }) { Text("确认重置") }
            },
            dismissButton = { TextButton(onClick = { showResetConfirm = false }) { Text("取消") } }
        )
    }
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空本机课表与考试数据？") },
            text = { Text("将删除本机保存的课表、考试安排，并清理写入系统日历的课程日程和课前提醒，之后可随时重新同步。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClearTimetableData()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error)
                ) { Text("确认清空") }
            },
            dismissButton = { TextButton(onClick = { showClearConfirm = false }) { Text("取消") } }
        )
    }
}

@Composable
internal fun KekeSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null
) {
    val dark = timetableDark
    val colors = MaterialTheme.colorScheme
    val trackColor by animateColorAsState(
        targetValue = if (checked) colors.primary else if (dark) Color(0xFF222733) else Color(0xFFE7EBF2),
        animationSpec = spring(stiffness = 460f, dampingRatio = 0.85f),
        label = "switch track"
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) colors.primary else if (dark) Color(0xFF7B8496) else Color(0xFF8E97A8),
        animationSpec = spring(stiffness = 460f, dampingRatio = 0.85f),
        label = "switch border"
    )
    val thumbSize by animateDpAsState(
        targetValue = if (checked) 22.dp else 14.dp,
        animationSpec = spring(stiffness = 480f, dampingRatio = 0.72f),
        label = "switch thumb size"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 26.dp else 7.dp,
        animationSpec = spring(stiffness = 460f, dampingRatio = 0.78f),
        label = "switch thumb offset"
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) colors.onPrimary else if (dark) Color(0xFF8B93A3) else Color(0xFF6B7280),
        animationSpec = spring(stiffness = 460f, dampingRatio = 0.85f),
        label = "switch thumb color"
    )
    Box(
        modifier = modifier
            .width(52.dp)
            .height(30.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(1.5.dp, borderColor, CircleShape)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            Modifier
                .offset(x = thumbOffset)
                .size(thumbSize)
                .background(thumbColor, CircleShape)
        )
    }
}

@Composable
internal fun TimetableSettingsCard(content: @Composable ColumnScope.() -> Unit) {
    val dark = timetableDark
    val colors = MaterialTheme.colorScheme
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        border = BorderStroke(1.dp, colors.onSurface.copy(alpha = if (dark) 0.06f else 0.04f))
    ) {
        Column(content = content)
    }
}

@Composable
private fun SettingsDivider() {
    val dark = timetableDark
    HorizontalDivider(
        thickness = 0.6.dp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (dark) 0.09f else 0.07f)
    )
}

@Composable
private fun SettingsLabel(label: String) {
    Text(
        label,
        Modifier.padding(start = 4.dp, top = 4.dp),
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    switchDescription: String,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
            }
        }
        KekeSwitch(checked = checked, onCheckedChange = onCheckedChange, contentDescription = switchDescription)
    }
}

@Composable
private fun SettingsEntry(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    badge: String? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        badge,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = StatusGreen,
                        modifier = Modifier
                            .background(StatusGreen.copy(alpha = 0.16f), RoundedCornerShape(50))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
            }
        }
        if (trailing != null) trailing()
        else Icon(Icons.Filled.ChevronRight, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderDiagnosticsSheet(
    calendarEnabled: Boolean,
    exactAllowed: Boolean,
    onGrantCalendar: () -> Unit,
    onOpenExact: () -> Unit,
    onTestCalendar: () -> Unit,
    onTestLocal: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var refreshTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshTick++ }

    val hasCalendar = remember(refreshTick) { TimetableCalendar.hasPermission(context) }
    val notificationsEnabled = remember(refreshTick) { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val channelReady = remember(refreshTick, notificationsEnabled) {
        if (!notificationsEnabled) false
        else if (Build.VERSION.SDK_INT >= 26) {
            val nm = context.getSystemService(NotificationManager::class.java)
            val ch = nm?.getNotificationChannel("timetable.reminders")
            ch == null || ch.importance >= NotificationManager.IMPORTANCE_HIGH
        } else true
    }
    val ignoringBattery = remember(refreshTick) {
        if (Build.VERSION.SDK_INT >= 23) {
            context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
        } else true
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("提醒体检与后台防拦截测试", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            Text(
                "最省心的方式是开启「系统日历提醒」；若使用 App 本地课前通知，请确保下方各项亮绿勾：",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            TimetableSettingsCard {
                DiagnosticRow(
                    icon = Icons.Rounded.EventAvailable,
                    title = "系统日历提醒权限（最稳推荐）",
                    subtitle = if (hasCalendar && calendarEnabled) "已授权并开启 · 不杀后台、自带响铃震动"
                    else if (hasCalendar) "已授权 · 点此开启写入"
                    else "点此授权，免去手动调通知设置",
                    ok = hasCalendar && calendarEnabled,
                    warn = false
                ) { onGrantCalendar() }
                SettingsDivider()
                DiagnosticRow(
                    icon = Icons.Rounded.NotificationsActive,
                    title = "App 通知横幅、铃声与震动",
                    subtitle = if (channelReady) "通知权限与课前提醒渠道已就绪" else "点此打开应用通知设置",
                    ok = channelReady,
                    warn = !channelReady
                ) { openNotificationChannelSettings(context) }
                SettingsDivider()
                DiagnosticRow(
                    icon = Icons.Rounded.BatterySaver,
                    title = "允许后台无限制运行",
                    subtitle = if (ignoringBattery) "已加入系统电池优化白名单" else "点此前往电池优化设置",
                    ok = ignoringBattery,
                    warn = false
                ) { openBatterySettings(context) }
                SettingsDivider()
                DiagnosticRow(
                    icon = Icons.Rounded.AlarmOn,
                    title = "开启精准定时闹钟",
                    subtitle = if (exactAllowed) "已授予精准闹钟权限" else "未开启时系统可能延迟课前提醒",
                    ok = exactAllowed,
                    warn = !exactAllowed
                ) { onOpenExact() }
            }
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = { onTestCalendar(); onDismiss() },
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(46.dp)
            ) {
                Icon(Icons.Rounded.EventAvailable, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("测试系统日历提醒（约 1 分钟后）", fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { onTestLocal(); onDismiss() },
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(46.dp)
            ) {
                Icon(Icons.Outlined.NotificationsActive, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("测试 App 本地课前通知", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun DiagnosticRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    ok: Boolean,
    warn: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = colors.primary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
            Text(subtitle, fontSize = 12.sp, color = colors.onSurfaceVariant)
        }
        Icon(
            imageVector = when {
                ok -> Icons.Rounded.CheckCircle
                warn -> Icons.Rounded.WarningAmber
                else -> Icons.Filled.ChevronRight
            },
            contentDescription = null,
            tint = when {
                ok -> StatusGreen
                warn -> StatusAmber
                else -> colors.onSurfaceVariant
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinWidgetSheet(
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("一键添加桌面小组件", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = colors.onSurface)
            Spacer(Modifier.height(6.dp))
            Text(
                "将校日常「校园卡与电量」桌面小组件放到桌面，支持 4×2 与 2×2 尺寸自适应缩放。",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            TimetableSettingsCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onDismiss()
                            val msg = requestPinCampusWidget(context)
                            onMessage(msg)
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Widgets, null, Modifier.size(22.dp), tint = colors.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("校园卡与电量（4×2 / 2×2）", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                        Text("展示校园卡余额、宿舍电量与低值提醒", fontSize = 12.sp, color = colors.onSurfaceVariant)
                    }
                    Icon(Icons.Outlined.AddCircleOutline, null, tint = colors.primary)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "提示：部分国产桌面可能默认拦截一键添加；如未弹窗，请开启「桌面快捷方式」权限，或回桌面双指捏合 → 添加小组件 → 搜索「校日常」手动拖放。",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { onDismiss(); openAppDetailsSettings(context) },
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth().height(46.dp)
            ) {
                Icon(Icons.Outlined.AdminPanelSettings, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("打开应用权限设置", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private fun requestPinCampusWidget(context: Context): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
        return "当前系统不支持一键添加，请回桌面长按空白处手动添加「校日常」小组件"
    }
    return runCatching {
        val manager = AppWidgetManager.getInstance(context)
        if (!manager.isRequestPinAppWidgetSupported) {
            "当前桌面不支持一键唤起，请回桌面双指捏合手动添加「校日常」小组件"
        } else {
            val provider = ComponentName(context, CampusAppWidgetProvider::class.java)
            if (manager.requestPinAppWidget(provider, null, null)) {
                "已发起添加：若未弹出确认窗，请在应用权限中开启「桌面快捷方式」或手动添加"
            } else {
                "唤起失败，请回桌面手动添加「校日常」小组件"
            }
        }
    }.getOrDefault("唤起失败，请回桌面手动添加「校日常」小组件")
}

private fun openNotificationChannelSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= 26) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(NotificationChannel("timetable.reminders", "课前提醒", NotificationManager.IMPORTANCE_HIGH))
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, "timetable.reminders")
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    }
    runCatching { context.startActivity(intent) }.onFailure { openAppDetailsSettings(context) }
}

private fun openBatterySettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= 23) {
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    }
    runCatching { context.startActivity(intent) }.onFailure { openAppDetailsSettings(context) }
}

private fun openAppDetailsSettings(context: Context) {
    runCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BellScheduleEditor(settings: TimetablePreferences, dismiss: () -> Unit, save: (List<BellPeriod>?) -> Unit) {
    val context = LocalContext.current
    var periods by remember { mutableStateOf(settings.periods) }
    var changed by remember { mutableStateOf(false) }
    var restorePreset by remember { mutableStateOf(false) }
    val timeDialogHolder = remember { DialogHolder<TimePickerDialog>() }
    DisposableEffect(Unit) {
        onDispose { timeDialogHolder.dismiss() }
    }
    val valid = validBellSchedule(periods)
    fun edit(index: Int, start: Boolean) {
        val period = periods[index]
        val initial = if (start) period.start else period.end
        val label = "第 ${index + 1} 节${if (start) "开始" else "结束"}"
        val dialog = TimePickerDialog(context, { _, hours, minutes ->
            val instant = hours * 60 + minutes
            periods = periods.toMutableList().apply {
                set(index, if (start) period.copy(start = instant) else period.copy(end = instant))
            }
            changed = true
            restorePreset = false
        }, initial / 60, initial % 60, true).apply { setTitle(label) }
        timeDialogHolder.show(dialog)
    }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(horizontal = 18.dp)) {
            Text("自定义节次", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("节次", Modifier.weight(.72f), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("开始", Modifier.weight(1f), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("结束", Modifier.weight(1f), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                periods.forEachIndexed { index, period ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("第 ${index + 1} 节", Modifier.weight(.72f), fontSize = 13.sp)
                        TextButton(onClick = { edit(index, true) }, modifier = Modifier.weight(1f)) { Text(period.startLabel) }
                        TextButton(onClick = { edit(index, false) }, modifier = Modifier.weight(1f)) { Text(period.endLabel) }
                    }
                    SettingsDivider()
                }
            }
            if (!valid) Text("开始时间要早于结束时间，各节次不能重叠。", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = {
                    periods = settings.campus.periods
                    restorePreset = true
                    changed = true
                }) { Text("恢复校区作息") }
                Button(onClick = { save(if (restorePreset) null else periods) }, enabled = valid && changed) { Text("保存节次") }
            }
        }
    }
}
