package com.beamjason.xiaorichang.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign

internal data class RubberSegmentItem<T>(
    val value: T,
    val label: String,
    val icon: ImageVector? = null
)

private val RubberDilateEasing = CubicBezierEasing(0.23f, 1.0f, 0.32f, 1.0f)

private fun rubberOverdrag(over: Float, dim: Float): Float {
    if (dim <= 0f) return 0f
    val factor = 0.55f
    return (over * dim * factor) / (dim + factor * abs(over))
}

private fun projectVelocity(velocityPxPerSec: Float, glide: Float = 75f): Float {
    val d = 1f - 0.1f * 0.05f.pow(glide / 100f)
    return ((velocityPxPerSec / 1000f) * d) / (1f - d)
}

/**
 * Compose port of GClass 课刻's `<RubberSegment />`:
 * - Two-phase rubber stretch on tap (dilate across old & new slot -> spring contraction with squash & relax)
 * - Draggable & flickable thumb with rubber-band edge overdrag
 * - Dual-layer clipped active-text reveal as the thumb sweeps across labels
 */
@Composable
internal fun <T> RubberSegment(
    items: List<RubberSegmentItem<T>>,
    value: T,
    onChanged: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 36.dp,
    fontSize: TextUnit = 13.sp,
    radius: Dp = 11.dp,
    inset: Dp = 3.dp,
    squashDp: Dp = 3.dp,
    draggable: Boolean = true,
    dark: Boolean = timetableDark,
    trackColor: Color = if (dark) Color(0xFF222733) else Color(0xFFE7EBF2),
    thumbColor: Color = if (dark) Color(0xFFFAFAFA) else Color(0xFF18181B),
    idleTextColor: Color = if (dark) Color(0xFFFAFAFA) else Color(0xFF18181B),
    activeTextColor: Color = if (dark) Color(0xFF18181B) else Color.White,
) {
    if (items.isEmpty()) return
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val borderWidth = 1.dp
    val thumbRadius = (radius - inset - borderWidth).coerceAtLeast(0.dp)
    val thumbRadiusPx = with(density) { thumbRadius.toPx() }
    val squashPx = with(density) { squashDp.toPx() }
    val deadzonePx = with(density) { 4.dp.toPx() }
    val flickVelocity = with(density) { 140.dp.toPx() }
    val insetPx = with(density) { (inset + borderWidth).toPx() }

    val selectedIndex = items.indexOfFirst { it.value == value }.coerceAtLeast(0)
    var committedIndex by remember { mutableIntStateOf(selectedIndex) }
    var innerWidthPx by remember { mutableFloatStateOf(0f) }
    var lastItemCount by remember { mutableIntStateOf(0) }
    var pressedSlot by remember { mutableStateOf<Int?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }

    val edgeL = remember { Animatable(0f) }
    val edgeR = remember { Animatable(0f) }
    val latestItems by rememberUpdatedState(items)
    val latestValue by rememberUpdatedState(value)
    val latestOnChanged by rememberUpdatedState(onChanged)

    fun slotLeft(index: Int): Float = if (innerWidthPx <= 0f) 0f else (innerWidthPx / latestItems.size) * index
    fun slotRight(index: Int): Float = if (innerWidthPx <= 0f) 0f else (innerWidthPx / latestItems.size) * (index + 1)
    fun slotCenter(index: Int): Float = (slotLeft(index) + slotRight(index)) / 2f
    fun slotAtX(x: Float): Int {
        if (innerWidthPx <= 0f) return 0
        val slotW = innerWidthPx / latestItems.size
        return floor(x / slotW).toInt().coerceIn(0, latestItems.size - 1)
    }
    fun nearestSlot(centerX: Float): Int =
        latestItems.indices.minByOrNull { abs(slotCenter(it) - centerX) } ?: 0

    fun land(to: Int, velocity: Float, flick: Boolean, withSquash: Boolean) {
        val bL = slotLeft(to)
        val bR = slotRight(to)
        val g = ++generation
        val currentCenter = (edgeL.value + edgeR.value) / 2f
        val targetCenter = (bL + bR) / 2f
        val dir = if (targetCenter >= currentCenter) 1f else -1f
        val clampedV = velocity.coerceIn(-1800f, 1800f)

        val lead = if (dir > 0f) edgeR else edgeL
        val leadTo = if (dir > 0f) bR else bL
        val trail = if (dir > 0f) edgeL else edgeR
        val trailTo = if (dir > 0f) bL else bR

        val leadSpec = spring<Float>(
            dampingRatio = if (flick) 0.78f else 0.96f,
            stiffness = if (flick) 290f else 420f
        )
        val trailSpec = spring<Float>(
            dampingRatio = 0.96f,
            stiffness = 420f
        )
        scope.launch {
            lead.animateTo(leadTo, leadSpec, initialVelocity = clampedV)
        }
        scope.launch {
            if (!withSquash || squashPx <= 0f) {
                trail.animateTo(trailTo, trailSpec, initialVelocity = clampedV)
            } else {
                val squashTarget = trailTo + dir * squashPx
                trail.animateTo(squashTarget, trailSpec, initialVelocity = clampedV)
                if (generation == g) {
                    trail.animateTo(
                        trailTo,
                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 560f)
                    )
                }
            }
        }
    }

    fun travel(from: Int, to: Int) {
        if (innerWidthPx <= 0f) return
        val g = ++generation
        val aL = slotLeft(from)
        val aR = slotRight(from)
        val bL = slotLeft(to)
        val bR = slotRight(to)
        val dilateL = min(aL, bL)
        val dilateR = max(aR, bR)

        scope.launch {
            edgeL.animateTo(dilateL, tween(190, easing = RubberDilateEasing))
        }
        scope.launch {
            edgeR.animateTo(dilateR, tween(190, easing = RubberDilateEasing))
        }
        scope.launch {
            delay(150)
            if (generation == g) land(to, velocity = 0f, flick = false, withSquash = true)
        }
    }

    fun commit(idx: Int) {
        committedIndex = idx
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val next = latestItems[idx].value
        if (next != latestValue) latestOnChanged(next)
    }

    LaunchedEffect(selectedIndex, items.size) {
        if (!dragging && selectedIndex != committedIndex && innerWidthPx > 0f) {
            val from = committedIndex.coerceIn(0, items.lastIndex)
            committedIndex = selectedIndex
            travel(from, selectedIndex)
        }
    }

    val shape = RoundedCornerShape(radius)
    val borderColor = if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)

    BoxWithConstraints(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(trackColor)
            .border(borderWidth, borderColor, shape)
            .selectableGroup()
            .pointerInput(draggable, items.size) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startX = down.position.x - insetPx
                    val slot = slotAtX(startX)
                    val onThumb = draggable && startX >= edgeL.value - 6f && startX <= edgeR.value + 6f
                    var isDragging = false
                    var dragOffset = startX - edgeL.value
                    var dragWidth = (edgeR.value - edgeL.value).coerceAtLeast(1f)
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    if (onThumb) {
                        generation++
                        scope.launch { edgeL.stop() }
                        scope.launch { edgeR.stop() }
                    } else {
                        pressedSlot = slot
                    }

                    var pointerUpPos = down.position
                    var cancelled = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null) {
                            cancelled = true
                            break
                        }
                        if (!change.pressed) {
                            if (!isDragging && change.isConsumed) cancelled = true
                            pointerUpPos = change.position
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            break
                        }
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        if (onThumb) {
                            if (!isDragging && change.isConsumed) {
                                cancelled = true
                                break
                            }
                            val currentX = change.position.x - insetPx
                            if (!isDragging && abs(currentX - startX) >= deadzonePx) {
                                val dx = abs(change.position.x - down.position.x)
                                val dy = abs(change.position.y - down.position.y)
                                if (dx >= dy) {
                                    isDragging = true
                                    dragging = true
                                    dragOffset = currentX - edgeL.value
                                    dragWidth = (slotRight(committedIndex) - slotLeft(committedIndex)).coerceAtLeast(1f)
                                } else {
                                    cancelled = true
                                    break
                                }
                            }
                            if (isDragging) {
                                change.consume()
                                val l = currentX - dragOffset
                                val maxL = (innerWidthPx - dragWidth).coerceAtLeast(0f)
                                val (nextL, nextR) = when {
                                    l < 0f -> 0f to (dragWidth - rubberOverdrag(-l, dragWidth))
                                    l > maxL -> (maxL + rubberOverdrag(l - maxL, dragWidth)) to innerWidthPx
                                    else -> l to (l + dragWidth)
                                }
                                scope.launch { edgeL.snapTo(nextL) }
                                scope.launch { edgeR.snapTo(nextR) }
                            }
                        } else if (change.isConsumed || (change.position - down.position).getDistanceSquared() > deadzonePx * deadzonePx) {
                            pressedSlot = null
                            cancelled = true
                        }
                    }

                    pressedSlot = null
                    if (isDragging) {
                        dragging = false
                        val vX = velocityTracker.calculateVelocity().x
                        val flick = abs(vX) > flickVelocity
                        val center = (edgeL.value + edgeR.value) / 2f
                        var to = nearestSlot(center + projectVelocity(vX))
                        if (flick && to == committedIndex) {
                            to = (to + vX.sign.toInt()).coerceIn(0, latestItems.lastIndex)
                        }
                        commit(to)
                        land(to, velocity = vX, flick = flick, withSquash = flick)
                    } else if (!cancelled) {
                        val inBounds = pointerUpPos.x in 0f..size.width.toFloat() &&
                            pointerUpPos.y in 0f..size.height.toFloat()
                        if (inBounds) {
                            val tapSlot = slotAtX(pointerUpPos.x - insetPx)
                            if (tapSlot != committedIndex) {
                                val from = committedIndex
                                commit(tapSlot)
                                travel(from, tapSlot)
                            } else if (onThumb) {
                                land(committedIndex, velocity = 0f, flick = false, withSquash = false)
                            }
                        } else if (onThumb) {
                            land(committedIndex, velocity = 0f, flick = false, withSquash = false)
                        }
                    } else if (onThumb) {
                        land(committedIndex, velocity = 0f, flick = false, withSquash = false)
                    }
                }
            }
            .padding(inset + borderWidth)
    ) {
        val nextInnerW = with(density) { maxWidth.toPx() }.coerceAtLeast(0f)
        LaunchedEffect(nextInnerW, items.size) {
            if (nextInnerW > 0f && (abs(nextInnerW - innerWidthPx) > 0.5f || items.size != lastItemCount)) {
                innerWidthPx = nextInnerW
                lastItemCount = items.size
                val idx = selectedIndex.coerceIn(0, items.lastIndex)
                committedIndex = idx
                edgeL.snapTo((nextInnerW / items.size) * idx)
                edgeR.snapTo((nextInnerW / items.size) * (idx + 1))
            }
        }

        val leftPx = edgeL.value.coerceIn(0f, innerWidthPx)
        val rightPx = edgeR.value.coerceIn(leftPx, innerWidthPx)

        // Bottom layer: idle labels (72% opacity)
        RubberSegmentLabelRow(
            items = items,
            selectedIndex = selectedIndex,
            pressedSlot = pressedSlot,
            textColor = idleTextColor,
            alpha = 0.72f,
            active = false,
            fontSize = fontSize,
            onSelect = { idx ->
                if (idx != committedIndex) {
                    val from = committedIndex
                    commit(idx)
                    travel(from, idx)
                } else {
                    commit(idx)
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Top layer: clipped rubber thumb + revealed active labels
        Box(
            Modifier
                .fillMaxSize()
                .clearAndSetSemantics {}
                .drawWithContent {
                    val clip = Path().apply {
                        addRoundRect(
                            RoundRect(
                                rect = Rect(leftPx, 0f, rightPx, size.height),
                                cornerRadius = CornerRadius(thumbRadiusPx, thumbRadiusPx)
                            )
                        )
                    }
                    clipPath(clip) {
                        drawRect(thumbColor)
                        this@drawWithContent.drawContent()
                    }
                }
        ) {
            RubberSegmentLabelRow(
                items = items,
                selectedIndex = selectedIndex,
                pressedSlot = pressedSlot,
                textColor = activeTextColor,
                alpha = 1f,
                active = true,
                fontSize = fontSize,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun <T> RubberSegmentLabelRow(
    items: List<RubberSegmentItem<T>>,
    selectedIndex: Int,
    pressedSlot: Int?,
    textColor: Color,
    alpha: Float,
    active: Boolean,
    fontSize: TextUnit,
    onSelect: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        items.forEachIndexed { index, item ->
            val scale by animateFloatAsState(
                targetValue = if (pressedSlot == index) 0.95f else 1f,
                animationSpec = tween(120),
                label = "segment press"
            )
            val tint = textColor.copy(alpha = alpha)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .then(
                        if (!active) Modifier.semantics(mergeDescendants = true) {
                            selected = index == selectedIndex
                            role = Role.Tab
                            onClick {
                                if (index != selectedIndex) onSelect?.invoke(index)
                                true
                            }
                        } else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (item.icon != null) {
                        Icon(
                            item.icon,
                            contentDescription = null,
                            modifier = Modifier.size((fontSize.value + 2f).dp),
                            tint = tint
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        item.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = fontSize,
                        lineHeight = fontSize,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = tint
                    )
                }
            }
        }
    }
}
