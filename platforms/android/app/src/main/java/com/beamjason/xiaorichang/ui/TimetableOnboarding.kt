package com.beamjason.xiaorichang.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Apartment
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.LocationCity
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beamjason.xiaorichang.data.TimetableCampus
import com.beamjason.xiaorichang.data.TimetablePreferences
import com.beamjason.xiaorichang.data.reminderLeadOptions
import com.beamjason.xiaorichang.net.PortalDormAddress

internal data class OnboardingOutcome(
    val campus: TimetableCampus,
    val reminderEnabled: Boolean,
    val leadMinutes: Int,
    val syncNow: Boolean
)

/**
 * 复用 GClass 课刻的毛玻璃 3 步引导浮层：
 * 校区与作息 -> 课前本地提醒 -> 统一登录一次同步（同时打通课表、考试与校园卡）。
 */
@Composable
internal fun KekeOnboardingDialog(
    initial: TimetablePreferences,
    alreadySignedIn: Boolean,
    onDismiss: () -> Unit,
    onComplete: (OnboardingOutcome) -> Unit
) {
    val accent = Color(0xFF3B82F6)
    val haptic = LocalHapticFeedback.current
    var step by remember { mutableIntStateOf(1) }
    var direction by remember { mutableIntStateOf(1) }
    var campus by remember { mutableStateOf(initial.campus) }
    var reminderEnabled by remember { mutableStateOf(initial.reminderEnabled || !initial.onboardingDone) }
    var leadMinutes by remember { mutableIntStateOf(initial.leadMinutes) }

    val stepTitles = listOf("校区", "提醒", "同步")
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val frameColor = if (isDark) Color(0xF5161B26) else Color(0xFAF7F8FC)
    val frameBorder = if (isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF18181B).copy(alpha = 0.10f)
    val wellColor = if (isDark) Color.White.copy(alpha = 0.07f) else Color(0xFF18181B).copy(alpha = 0.05f)
    val tileTop = if (isDark) Color(0xFF343B4D) else Color.White
    val tileBottom = if (isDark) Color(0xFF252A38) else Color(0xFFF6F6F9)
    val ink = if (isDark) Color(0xFFF4F4F5) else Color(0xFF18181B)
    val muted = ink.copy(alpha = 0.58f)
    val faint = if (isDark) Color.White.copy(alpha = 0.22f) else Color(0xFF18181B).copy(alpha = 0.16f)

    fun goTo(next: Int) {
        if (next > stepTitles.size) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onComplete(OnboardingOutcome(campus, reminderEnabled, leadMinutes, syncNow = true))
            return
        }
        val clamped = next.coerceIn(1, stepTitles.size)
        if (clamped == step) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        direction = if (clamped > step) 1 else -1
        step = clamped
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = true)
    ) {
        TimetableStyle {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.80f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .safeDrawingPadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 440.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 20.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "同步前快速设置",
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            letterSpacing = (-0.2).sp
                        )
                        Text(
                            "3 步完成准备，登录一次打通课表与校园卡",
                            fontSize = 12.5.sp,
                            color = Color.White.copy(alpha = 0.72f)
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f))
                    ) {
                        Icon(Icons.Outlined.Close, "关闭引导", tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                }

                Spacer(Modifier.height(14.dp))

                // 毛玻璃 Stepper 面板
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(24.dp, RoundedCornerShape(24.dp), ambientColor = Color.Black, spotColor = Color.Black)
                        .clip(RoundedCornerShape(24.dp))
                        .background(frameColor)
                        .border(1.dp, frameBorder, RoundedCornerShape(24.dp))
                        .padding(8.dp)
                ) {
                    // 顶部滑块轨道
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(wellColor)
                            .padding(4.dp)
                            .height(40.dp)
                    ) {
                        val gap = 4.dp
                        val segW = (maxWidth - gap * (stepTitles.size - 1)) / stepTitles.size
                        val gliderOffset by animateDpAsState(
                            targetValue = (segW + gap) * (step - 1),
                            animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
                            label = "stepper glider"
                        )
                        Box(
                            modifier = Modifier
                                .offset(x = gliderOffset)
                                .width(segW)
                                .height(40.dp)
                                .shadow(if (isDark) 6.dp else 4.dp, RoundedCornerShape(12.dp))
                                .clip(RoundedCornerShape(12.dp))
                                .background(Brush.verticalGradient(listOf(tileTop, tileBottom)))
                                .border(
                                    1.dp,
                                    if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f),
                                    RoundedCornerShape(12.dp)
                                )
                        )
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            stepTitles.forEachIndexed { index, title ->
                                val stepNum = index + 1
                                val complete = stepNum < step
                                val active = stepNum == step
                                val badgeColor by animateColorAsState(
                                    targetValue = if (complete) accent else Color.Transparent,
                                    animationSpec = tween(220),
                                    label = "step badge"
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(role = Role.Tab) { goTo(stepNum) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clip(CircleShape)
                                                .background(badgeColor)
                                                .then(
                                                    if (complete) Modifier
                                                    else Modifier.border(
                                                        width = if (active) 1.5.dp else 1.dp,
                                                        color = if (active) ink else faint,
                                                        shape = CircleShape
                                                    )
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (complete) {
                                                Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
                                            } else {
                                                Text(
                                                    "$stepNum",
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (active) ink else muted
                                                )
                                            }
                                        }
                                        Text(
                                            title,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (active || complete) ink else muted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 内容区域（高度自适应 + 方向性左右滑动）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, top = 22.dp, bottom = 12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateContentSize(animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow))
                        ) {
                            AnimatedContent(
                                targetState = step,
                                transitionSpec = {
                                    val enter = fadeIn(tween(240)) + slideInHorizontally(tween(280)) { (it * 0.14f * direction).toInt() }
                                    val exit = fadeOut(tween(180)) + slideOutHorizontally(tween(220)) { (-it * 0.14f * direction).toInt() }
                                    enter togetherWith exit
                                },
                                label = "onboarding step"
                            ) { current ->
                                when (current) {
                                    1 -> OnboardingCampusStep(
                                        selected = campus,
                                        accent = accent,
                                        ink = ink,
                                        muted = muted,
                                        isDark = isDark,
                                        onSelect = { campus = it }
                                    )
                                    2 -> OnboardingReminderStep(
                                        enabled = reminderEnabled,
                                        leadMinutes = leadMinutes,
                                        ink = ink,
                                        muted = muted,
                                        onToggle = { reminderEnabled = it },
                                        onLeadChange = { leadMinutes = it }
                                    )
                                    else -> OnboardingReadyStep(
                                        campus = campus,
                                        reminderEnabled = reminderEnabled,
                                        leadMinutes = leadMinutes,
                                        alreadySignedIn = alreadySignedIn,
                                        accent = accent,
                                        ink = ink,
                                        muted = muted,
                                        isDark = isDark
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(22.dp))

                        // 底部导航按钮
                        val backAlpha by animateFloatAsState(
                            targetValue = if (step > 1) 1f else 0f,
                            animationSpec = tween(180),
                            label = "back alpha"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .alpha(backAlpha)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Brush.verticalGradient(listOf(tileTop, tileBottom)))
                                    .border(
                                        1.dp,
                                        if (isDark) Color.White.copy(alpha = 0.09f) else Color.Black.copy(alpha = 0.08f),
                                        RoundedCornerShape(12.dp)
                                    )
                                    .clickable(enabled = step > 1, role = Role.Button) { goTo(step - 1) }
                                    .padding(start = 10.dp, end = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, null, tint = ink, modifier = Modifier.size(18.dp))
                                    Text("上一步", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = ink)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            val isLast = step == stepTitles.size
                            val completeText = if (alreadySignedIn) "立即同步" else "登录同步"
                            Box(
                                modifier = Modifier
                                    .height(38.dp)
                                    .shadow(8.dp, RoundedCornerShape(12.dp), ambientColor = accent.copy(alpha = 0.35f), spotColor = accent.copy(alpha = 0.35f))
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(accent)
                                    .clickable(role = Role.Button) { goTo(step + 1) }
                                    .padding(start = 15.dp, end = 11.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        if (isLast) completeText else "继续",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                    Icon(
                                        if (isLast) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                        null,
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                TextButton(
                    onClick = {
                        onComplete(OnboardingOutcome(campus, initial.reminderEnabled, initial.leadMinutes, syncNow = true))
                    }
                ) {
                    Text(
                        if (alreadySignedIn) "跳过设置，直接同步课表" else "跳过设置，直接去登录同步",
                        fontSize = 13.sp,
                        color = Color.White.copy(alpha = 0.78f)
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun OnboardingCampusStep(
    selected: TimetableCampus,
    accent: Color,
    ink: Color,
    muted: Color,
    isDark: Boolean,
    onSelect: (TimetableCampus) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("请选择你所在的校区", fontSize = 18.5.sp, fontWeight = FontWeight.ExtraBold, color = ink)
        Text(
            "两个校区作息时间不同，选好后自动匹配上下课时间与提醒，之后随时可在设置里切换或自定义微调。",
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = muted
        )
        Spacer(Modifier.height(2.dp))
        CampusOptionCard(
            title = "星湖校区",
            subtitle = "08:00 上午 · 14:30 下午 · 19:30 晚课",
            selected = selected == TimetableCampus.XINGHU,
            accent = accent,
            ink = ink,
            muted = muted,
            isDark = isDark,
            onClick = { onSelect(TimetableCampus.XINGHU) }
        )
        CampusOptionCard(
            title = "大旺校区",
            subtitle = "08:15 上午 · 14:15 下午 · 19:30 晚课",
            selected = selected == TimetableCampus.DAWANG,
            accent = accent,
            ink = ink,
            muted = muted,
            isDark = isDark,
            onClick = { onSelect(TimetableCampus.DAWANG) }
        )
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.Shield, null, tint = muted, modifier = Modifier.size(15.dp))
            Text("账号密码仅本机加密保存，绝不上传第三方", fontSize = 11.5.sp, color = muted)
        }
    }
}

@Composable
private fun CampusOptionCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    accent: Color,
    ink: Color,
    muted: Color,
    isDark: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) accent.copy(alpha = 0.14f)
    else if (isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.035f)
    val border = if (selected) accent
    else if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.10f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (selected) 1.8.dp else 1.dp, border, RoundedCornerShape(14.dp))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            if (selected) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked,
            null,
            tint = if (selected) accent else muted,
            modifier = Modifier.size(20.dp)
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, color = ink)
            Text(subtitle, fontSize = 11.5.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun OnboardingReminderStep(
    enabled: Boolean,
    leadMinutes: Int,
    ink: Color,
    muted: Color,
    onToggle: (Boolean) -> Unit,
    onLeadChange: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("设置课前本地提醒", fontSize = 18.5.sp, fontWeight = FontWeight.ExtraBold, color = ink)
        Text(
            "开课前自动推送教室与节次，无需联网。同步完成后会按需申请通知权限，随时可在设置中开启系统日历提醒与桌面小组件。",
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = muted
        )
        Spacer(Modifier.height(2.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("开启课前提醒", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, color = ink, modifier = Modifier.weight(1f))
            KekeSwitch(checked = enabled, onCheckedChange = onToggle, contentDescription = "开启课前提醒")
        }
        AnimatedVisibility(visible = enabled) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                Text("提前提醒时长", fontSize = 12.5.sp, color = muted)
                RubberSegment(
                    items = reminderLeadOptions.map { RubberSegmentItem(value = it, label = "${it}分") },
                    value = leadMinutes,
                    onChanged = onLeadChange,
                    height = 36.dp,
                    radius = 10.dp,
                    inset = 3.dp,
                    fontSize = 12.5.sp,
                    dark = ink.luminance() > 0.5f
                )
            }
        }
    }
}

@Composable
private fun OnboardingReadyStep(
    campus: TimetableCampus,
    reminderEnabled: Boolean,
    leadMinutes: Int,
    alreadySignedIn: Boolean,
    accent: Color,
    ink: Color,
    muted: Color,
    isDark: Boolean
) {
    val firstTime = if (campus == TimetableCampus.DAWANG) "08:15" else "08:00"
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("一切准备就绪", fontSize = 18.5.sp, fontWeight = FontWeight.ExtraBold, color = ink)
        Text(
            if (alreadySignedIn) "点击右下角「立即同步」，使用当前已保存的学校账号自动导入本学期全部课程。"
            else "点击右下角「登录同步」，登录一次学校统一身份认证即可同时打通课表、考试与校园卡；宿舍水控在同步后按需配置。",
            fontSize = 13.5.sp,
            lineHeight = 20.sp,
            color = muted
        )
        Spacer(Modifier.height(4.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(accent.copy(alpha = if (isDark) 0.16f else 0.10f))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.LocationCity, null, tint = accent, modifier = Modifier.size(18.dp))
                Text("已选作息：${campus.label}（$firstTime 上课）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ink)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Outlined.NotificationsActive, null, tint = accent, modifier = Modifier.size(18.dp))
                Text(
                    if (reminderEnabled) "已开启课前 $leadMinutes 分钟自动提醒" else "课前提醒已关闭（后续可随时开启）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ink
                )
            }
        }
    }
}

/**
 * 课表首次同步完成后的轻量底部卡片：顺手引导配置宿舍与水控（只弹一次，不强迫）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DormQuickSetupSheet(
    portalDormAddress: String,
    onConfigureDorm: () -> Unit,
    onDismiss: () -> Unit
) {
    val parsedRoom = remember(portalDormAddress) {
        PortalDormAddress.parse(portalDormAddress)?.shortRoom ?: portalDormAddress.takeIf(String::isNotBlank)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Apartment, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            }
            Text("课表已就绪，要顺手配置宿舍吗？", fontSize = 19.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                if (!parsedRoom.isNullOrBlank()) "已识别到你的宿舍「$parsedRoom」，确认水控即可直接开热水、查电费，不需要重新输入账号密码。"
                else "你已经登录了学校账号，接下来只需选一次宿舍水控，就能在「校园生活」里开热水、查校园卡和电费。",
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onConfigureDorm,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("去配置宿舍与水控", fontWeight = FontWeight.Bold)
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("先看课表", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
