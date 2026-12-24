package com.beamjason.xiaorichang.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import kotlin.math.roundToInt

enum class CampusTab(val label: String, val title: String) {
    TODAY("今日", "今日课程"), WEEK("周课表", "周课表"), CAMPUS("校园", "校园生活"),
    ORDERS("订单", "最近订单"), DEVICES("设备", "设备与设置"), TIMETABLE("课表", "课表");

    fun icon(selected: Boolean) = when (this) {
        TODAY -> Icons.Filled.Today
        WEEK, TIMETABLE -> Icons.Filled.CalendarMonth
        CAMPUS -> if (selected) CampusSymbols.Grid else CampusSymbols.GridOutline
        ORDERS -> CampusSymbols.History
        DEVICES -> CampusSymbols.Tune
    }
}
internal val timetableTabs = listOf(CampusTab.TODAY, CampusTab.WEEK, CampusTab.CAMPUS)
internal val campusServiceTabs = listOf(CampusTab.TIMETABLE, CampusTab.CAMPUS, CampusTab.ORDERS, CampusTab.DEVICES)

internal const val TabCollapseMillis = 220
internal const val TabTravelMillis = 260
internal const val TabExpandMillis = 300
internal const val TabHandoffMillis = TabCollapseMillis + TabTravelMillis + TabExpandMillis
private val TabEasing = CubicBezierEasing(.22f, 1f, .36f, 1f)

private data class TabLayout(val tabs: List<CampusTab>, val selected: Int)
private data class TabHandoff(val source: TabLayout, val target: TabLayout)

private fun tabCenter(width: Dp, count: Int, index: Int): Dp =
    width / count * (index + .5f) - width / 2

@Composable
fun RefinedTabBar(selected:Int,onSelect:(Int)->Unit,backdrop:Backdrop,mode:GlassMode,
                  tabs:List<CampusTab> = listOf(CampusTab.CAMPUS, CampusTab.ORDERS, CampusTab.DEVICES)) {
    val surface=MaterialTheme.colorScheme.surface
    val dark=surface.luminance() < .5f
    val shape=RoundedCornerShape(50)
    val gleam=remember(dark){Brush.verticalGradient(listOf(Color.White.copy(alpha=if(dark).07f else .18f),Color.Transparent))}
    val background=if(mode==GlassMode.SOLID)Modifier.background(surface.copy(alpha=.97f),shape)
        else Modifier.drawBackdrop(backdrop,shape={shape},effects={blur(10.dp.toPx());if(mode==GlassMode.LIQUID)lens(14.dp.toPx(),6.dp.toPx())},highlight=null,shadow=null,
            onDrawSurface={drawRect(surface.copy(alpha=if(dark).64f else .70f));drawRect(gleam)})
    val bottom=LocalPreviewSafeBottom.current
    val safe=if(bottom!=null)Modifier.padding(bottom=bottom)else Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom+WindowInsetsSides.Horizontal))

    val requested = TabLayout(tabs, selected)
    val latestRequest by rememberUpdatedState(requested)
    var settled by remember { mutableStateOf(requested) }
    var handoff by remember { mutableStateOf<TabHandoff?>(null) }
    val progress = remember { Animatable(0f) }

    SideEffect {
        if (handoff == null && settled.tabs == tabs) settled = requested
    }
    LaunchedEffect(tabs) {
        val active = handoff
        if (tabs == settled.tabs) {
            if (active != null) {
                progress.animateTo(0f, tween((TabHandoffMillis * progress.value).roundToInt(), easing = LinearEasing))
                handoff = null
            }
            return@LaunchedEffect
        }
        if (active?.target?.tabs != tabs) {
            progress.snapTo(0f)
            handoff = TabHandoff(settled, requested)
        }
        progress.animateTo(1f, tween((TabHandoffMillis * (1f - progress.value)).roundToInt(), easing = LinearEasing))
        settled = latestRequest
        handoff = null
    }

    BoxWithConstraints(Modifier.fillMaxWidth().testTag("campus-tab-bar").then(safe).padding(horizontal=20.dp),contentAlignment=Alignment.Center) {
        val scale=(((maxWidth+40.dp).value-360f)/80f).coerceIn(0f,1f)
        val compactWidth=minOf(maxWidth, (240f+40f*scale).dp)
        val expandedWidth=minOf(maxWidth, compactWidth * 1.31f)
        fun widthOf(layout: TabLayout) = if (layout.tabs.size > 3) expandedWidth else compactWidth
        fun campusCenter(layout: TabLayout): Dp {
            val index = layout.tabs.indexOf(CampusTab.CAMPUS)
            return if (index >= 0) tabCenter(widthOf(layout) - 6.dp, layout.tabs.size, index) else 0.dp
        }
        val iconSize=(24f+3f*scale).dp
        val labelSize=(11f+scale).sp
        val labelHeight = with(LocalDensity.current) { 14.sp.toDp() }
        val barHeight = maxOf((54f + 6f * scale).dp, iconSize + labelHeight + 16.dp)
        val shortWidth = minOf(maxWidth, maxOf(with(LocalDensity.current) { labelSize.toDp() * 2 }, iconSize) + 28.dp)
        val shortHeight = barHeight
        val transition = handoff
        var shown = if (tabs == settled.tabs) requested else settled
        var width = widthOf(shown)
        var height = barHeight
        var center = 0.dp
        var labelCenter = 0.dp
        var tabsAlpha = 1f
        if (transition != null) {
            val elapsed = progress.value * TabHandoffMillis
            val from = campusCenter(transition.source)
            val to = campusCenter(transition.target)
            when {
                elapsed < TabCollapseMillis -> {
                    val fraction = FastOutSlowInEasing.transform(elapsed / TabCollapseMillis)
                    shown = transition.source
                    width = lerp(widthOf(shown), shortWidth, fraction)
                    height = lerp(barHeight, shortHeight, fraction)
                    center = from * fraction
                    labelCenter = from
                    tabsAlpha = 1f - fraction
                }
                elapsed < TabCollapseMillis + TabTravelMillis -> {
                    val fraction = FastOutSlowInEasing.transform((elapsed - TabCollapseMillis) / TabTravelMillis)
                    width = shortWidth
                    height = shortHeight
                    center = lerp(from, to, fraction)
                    labelCenter = center
                    tabsAlpha = 0f
                }
                else -> {
                    val fraction = TabEasing.transform(((elapsed - TabCollapseMillis - TabTravelMillis) / TabExpandMillis).coerceIn(0f, 1f))
                    shown = transition.target
                    width = lerp(shortWidth, widthOf(shown), fraction)
                    height = lerp(shortHeight, barHeight, fraction)
                    center = to * (1f - fraction)
                    labelCenter = to
                    tabsAlpha = fraction
                }
            }
        }

        Box(Modifier.fillMaxWidth().height(barHeight), contentAlignment = Alignment.Center) {
            Box(Modifier.offset(x = center).size(width, height).testTag("campus-tab-capsule")
                .shadow(2.dp, shape, clip = false, ambientColor = Color.Black.copy(alpha = .06f), spotColor = Color.Black.copy(alpha = .08f))
                .then(background).clip(shape), contentAlignment = Alignment.Center) {
                if (tabsAlpha > 0f) {
                    val interactive = transition == null && tabs == settled.tabs
                    // Keep tabs at their normal positions as the capsule clips the strip.
                    val strip = Modifier.offset(x = -center).requiredSize(widthOf(shown) - 6.dp, barHeight - 6.dp)
                        .then(if (interactive) Modifier.selectableGroup() else Modifier.clearAndSetSemantics {})
                    key(shown.tabs) {
                        CampusTabStrip(shown, widthOf(shown) - 6.dp, iconSize, labelSize, dark,
                            interactive, transition != null, if (transition != null) tabsAlpha else 1f, onSelect, strip)
                    }
                }
                if (transition != null) {
                    val colors = MaterialTheme.colorScheme
                    val campusSelected = shown.tabs.getOrNull(shown.selected) == CampusTab.CAMPUS
                    val campusTint = lerp(colors.primary, if (campusSelected) colors.primary else colors.onSurface, tabsAlpha)
                    Column(
                        modifier = Modifier.offset(x = labelCenter - center).padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
                    ) {
                        Icon(CampusTab.CAMPUS.icon(true), null, Modifier.size(iconSize), tint = campusTint)
                        NativeText(CampusTab.CAMPUS.label, fontSize = labelSize, lineHeight = 14.sp,
                            fontWeight = FontWeight.SemiBold, color = campusTint)
                    }
                }
            }
        }
    }
}

@Composable
private fun CampusTabStrip(
    layout: TabLayout,
    width: Dp,
    iconSize: Dp,
    labelSize: TextUnit,
    dark: Boolean,
    interactive: Boolean,
    movingCampusLabel: Boolean,
    stripAlpha: Float,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
) {
    val itemWidth = width / layout.tabs.size
    val selectedCenter by animateDpAsState(tabCenter(width, layout.tabs.size, layout.selected.coerceAtLeast(0)),
        tween(330, easing = TabEasing), label = "导航选中位置")
    val sideAlpha = (stripAlpha * 1.45f).coerceIn(0f, 1f)
    val iconKeepAlpha = (stripAlpha * 2.2f).coerceIn(0f, 1f)
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(Modifier.offset(x = selectedCenter).width(itemWidth).fillMaxHeight()
            .alpha(stripAlpha)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (dark) .085f else .055f), RoundedCornerShape(50)))
        layout.tabs.forEachIndexed { index, tab ->
            key(tab) {
                val active = layout.selected == index
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val pressScale by animateFloatAsState(if (pressed) .97f else 1f, tween(100), label = "tab press")
                val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                val isMovingCampus = movingCampusLabel && tab == CampusTab.CAMPUS
                val keepIconStrong = movingCampusLabel && tab == CampusTab.TIMETABLE
                Column(Modifier.offset(x = tabCenter(width, layout.tabs.size, index)).width(itemWidth).fillMaxHeight()
                    .selectable(selected = active, enabled = interactive, interactionSource = interaction,
                        indication = null, role = Role.Tab, onClick = { onSelect(index) })
                    .graphicsLayer { scaleX = pressScale; scaleY = pressScale }
                    .alpha(if (isMovingCampus) 0f else if (keepIconStrong) 1f else sideAlpha)
                    .padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                    Icon(tab.icon(active), null,
                        Modifier.size(iconSize).alpha(if (keepIconStrong) iconKeepAlpha else 1f),
                        tint = tint)
                    NativeText(tab.label,
                        modifier = if (keepIconStrong) Modifier.alpha(sideAlpha) else Modifier,
                        fontSize = labelSize, lineHeight = 14.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium, color = tint)
                }
            }
        }
    }
}
