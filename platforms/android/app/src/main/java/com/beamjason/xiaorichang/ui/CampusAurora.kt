package com.beamjason.xiaorichang.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.beamjason.xiaorichang.data.AppTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

internal val KekeDefaultAurora = listOf(
    Color(0xFF10B981),
    Color(0xFF3B82F6),
    Color(0xFF8B5CF6)
)

internal fun kekeAuroraPalette(accent: Color?): List<Color> = when (accent) {
    null -> KekeDefaultAurora
    Color(0xFF3B82F6) -> listOf(Color(0xFF10B981), Color(0xFF3B82F6), Color(0xFFA855F7))
    Color(0xFF10B981) -> listOf(Color(0xFF06B6D4), Color(0xFF10B981), Color(0xFF3B82F6))
    Color(0xFFF59E0B) -> listOf(Color(0xFFF43F5E), Color(0xFFF59E0B), Color(0xFFEC4899))
    Color(0xFF8B5CF6) -> listOf(Color(0xFF06B6D4), Color(0xFF8B5CF6), Color(0xFFEC4899))
    Color(0xFFF43F5E) -> listOf(Color(0xFFF97316), Color(0xFFF43F5E), Color(0xFFA855F7))
    Color(0xFF06B6D4) -> listOf(Color(0xFF10B981), Color(0xFF06B6D4), Color(0xFF6366F1))
    Color(0xFF84CC16) -> listOf(Color(0xFFFACC15), Color(0xFF84CC16), Color(0xFF06B6D4))
    Color(0xFFEC4899) -> listOf(Color(0xFF8B5CF6), Color(0xFFEC4899), Color(0xFFF97316))
    Color(0xFFF97316) -> listOf(Color(0xFFFACC15), Color(0xFFF97316), Color(0xFFE11D48))
    Color(0xFF6366F1) -> listOf(Color(0xFF06B6D4), Color(0xFF6366F1), Color(0xFFEC4899))
    else -> listOf(lerp(accent, KekeDefaultAurora[0], 0.42f), accent, lerp(accent, KekeDefaultAurora[2], 0.46f))
}

internal fun campusAuroraPalette(theme: AppTheme, academic: Boolean): List<Color> = when {
    academic -> KekeDefaultAurora
    theme == AppTheme.WARM -> listOf(Color(0xFFF59E0B), Color(0xFFF2600C), Color(0xFFE11D48))
    else -> listOf(Color(0xFF06B6D4), Color(0xFF175EC9), Color(0xFF6366F1))
}

/**
 * Jetpack Compose port of GClass 课刻's 5-lobe Northern Lights curtain (`AuroraBackground`).
 * Adapts smoothly to dark/light surfaces and morphs colors when the palette changes.
 */
@Composable
internal fun CampusAuroraBackground(
    colorStops: List<Color>,
    modifier: Modifier = Modifier,
    heightFraction: Float = 0.45f,
    amplitude: Float = 1.0f,
    opacity: Float = 0.9f,
    lightScale: Float = 0.54f,
    dark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f
) {
    val normalized = remember(colorStops) {
        when {
            colorStops.size >= 3 -> colorStops.take(3)
            colorStops.size == 2 -> listOf(colorStops[0], colorStops[1], colorStops[1])
            colorStops.size == 1 -> listOf(colorStops[0], colorStops[0], colorStops[0])
            else -> KekeDefaultAurora
        }
    }
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { revealed = true }
    val reveal by animateFloatAsState(
        targetValue = if (revealed) 1f else 0f,
        animationSpec = tween(1000),
        label = "极光入场"
    )
    val cLeft by animateColorAsState(normalized[0], tween(550), label = "极光左色")
    val cMid by animateColorAsState(normalized[1], tween(550), label = "极光中色")
    val cRight by animateColorAsState(normalized[2], tween(550), label = "极光右色")
    val theta by rememberInfiniteTransition(label = "极光流动").animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI.toFloat()),
        animationSpec = infiniteRepeatable(tween(19_500, easing = LinearEasing)),
        label = "极光相位"
    )

    val effectiveOpacity = if (dark) opacity else opacity * lightScale

    Canvas(modifier) {
        if (size.width <= 0f || size.height <= 0f || reveal <= 0.001f) return@Canvas
        val curtainH = size.height * heightFraction * (0.45f + 0.55f * reveal)
        val softness = 1.06f
        val sway = 0.11f * amplitude.coerceIn(0.2f, 1.8f)
        val cLeftMid = lerp(cLeft, cMid, 0.58f)
        val cMidRight = lerp(cMid, cRight, 0.44f)

        fun lobe(
            cx: Float, cy: Float, rx: Float, ry: Float,
            color: Color, peakAlpha: Float, angleRad: Float
        ) {
            if (peakAlpha <= 0.002f || rx <= 1f || ry <= 1f) return
            val a = peakAlpha.coerceIn(0f, 1f)
            val brush = Brush.radialGradient(
                0f to color.copy(alpha = a),
                0.38f to color.copy(alpha = a * 0.56f),
                0.74f to color.copy(alpha = a * 0.16f),
                1f to color.copy(alpha = 0f),
                center = Offset.Zero,
                radius = 1f
            )
            translate(cx, cy) {
                rotate(degrees = angleRad * (180f / PI.toFloat()), pivot = Offset.Zero) {
                    scale(scaleX = rx, scaleY = ry, pivot = Offset.Zero) {
                        drawCircle(brush, radius = 1f, center = Offset.Zero)
                    }
                }
            }
        }

        clipRect(0f, 0f, size.width, min(size.height, curtainH * 1.28f)) {
            lobe(
                cx = size.width * (0.08f + sin(theta) * sway),
                cy = -curtainH * 0.02f,
                rx = size.width * 0.48f * softness,
                ry = curtainH * 0.86f * softness,
                color = cLeft,
                peakAlpha = effectiveOpacity * reveal * 0.50f,
                angleRad = -0.18f + sin(theta) * 0.06f
            )
            lobe(
                cx = size.width * (0.50f + cos(theta * 0.9f) * sway),
                cy = -curtainH * 0.06f,
                rx = size.width * 0.46f * softness,
                ry = curtainH * 0.92f * (0.94f + 0.08f * sin(theta * 2f)) * softness,
                color = cMid,
                peakAlpha = effectiveOpacity * reveal * 0.46f,
                angleRad = cos(theta) * 0.08f
            )
            lobe(
                cx = size.width * (0.94f + sin(theta + 2.1f) * sway * 0.9f),
                cy = curtainH * 0.02f,
                rx = size.width * 0.50f * softness,
                ry = curtainH * 0.88f * softness,
                color = cRight,
                peakAlpha = effectiveOpacity * reveal * 0.50f,
                angleRad = 0.22f + cos(theta * 1.1f) * 0.06f
            )
            lobe(
                cx = size.width * (0.30f + sin(theta * 1.25f + 0.6f) * sway * 1.25f),
                cy = curtainH * (0.18f + cos(theta * 1.1f) * 0.05f),
                rx = size.width * 0.44f * softness,
                ry = curtainH * 0.36f * softness,
                color = cLeftMid,
                peakAlpha = effectiveOpacity * reveal * (if (dark) 0.36f else 0.30f),
                angleRad = -0.26f + sin(theta * 0.8f) * 0.07f
            )
            lobe(
                cx = size.width * (0.72f + cos(theta * 1.15f + 1.4f) * sway * 1.25f),
                cy = curtainH * (0.20f + sin(theta * 1.05f) * 0.05f),
                rx = size.width * 0.42f * softness,
                ry = curtainH * 0.34f * softness,
                color = cMidRight,
                peakAlpha = effectiveOpacity * reveal * (if (dark) 0.36f else 0.30f),
                angleRad = 0.24f + cos(theta * 0.9f) * 0.07f
            )
        }
    }
}
