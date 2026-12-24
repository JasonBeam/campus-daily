package com.beamjason.xiaorichang.ui

import android.graphics.BlurMaskFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint as AndroidPaint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

/**
 * Jetpack Compose port of GClass 课刻's `EarthLoader` (originally from Uiverse.io by Novaxlo, MIT).
 * Includes the 4 rotating SVG continent paths, inset crescents, flash entrance, and emerald checkmark morph.
 */
@Composable
internal fun KekeEarthLoader(
    modifier: Modifier = Modifier,
    size: Dp = 128.dp,
    label: String = "Connecting...",
    completed: Boolean = false,
    waterColor: Color = Color(0xFF3344C1),
    landColor: Color = Color(0xFF7CC133),
    successColor: Color = Color(0xFF22C55E),
    labelColor: Color = Color.White
) {
    val blobs = remember {
        EarthRawPaths.map { d ->
            PathParser().parsePathString(d).toPath().also {
                it.translate(Offset(100f, 100f))
            }
        }
    }
    var elapsedSec by remember { mutableFloatStateOf(0f) }
    var completeMix by remember { mutableFloatStateOf(if (completed) 1f else 0f) }

    LaunchedEffect(completed) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1e9f).coerceIn(0f, 0.05f)
                lastNanos = nanos
                elapsedSec += dt
                val target = if (completed) 1f else 0f
                completeMix += (target - completeMix) * min(1f, dt * 8f)
            }
        }
    }

    val emDp = size / 7.5f
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Canvas(Modifier.size(size)) {
            val diameter = min(this.size.width, this.size.height)
            val em = diameter / 7.5f
            val borderWidth = 0.15f * em
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val outerRadius = diameter / 2f
            val innerRadius = max(1f, outerRadius - borderWidth)
            val innerRect = Rect(center = center, radius = innerRadius)
            val innerClip = Path().apply { addOval(innerRect) }
            val topShifted = Path().apply { addOval(innerRect.translate(0f, 0.5f * em)) }
            val bottomShifted = Path().apply { addOval(innerRect.translate(0f, -0.5f * em)) }
            val topCrescent = Path.combine(PathOperation.Difference, innerClip, topShifted)
            val bottomCrescent = Path.combine(PathOperation.Difference, innerClip, bottomShifted)

            val flashOverlay = when {
                elapsedSec < 0.75f -> 0.78f
                elapsedSec < 1.0f -> 0.78f * (1f - (elapsedSec - 0.75f) / 0.25f)
                else -> 0f
            }

            val sphereBg = lerp(waterColor, successColor, completeMix)
            clipPath(innerClip) {
                drawRect(sphereBg, topLeft = innerRect.topLeft, size = innerRect.size)

                val landAlpha = (1f - completeMix).coerceIn(0f, 1f)
                if (landAlpha > 0.01f) {
                    val blobSize = 7.0f * em
                    val svgScale = blobSize / 200f
                    val specs = listOf(
                        EarthBlobSpec(blobs[0], EarthRound1, 0.75f, innerRect.bottom + 2.0f * em - blobSize),
                        EarthBlobSpec(blobs[1], EarthRound1, 0.0f, innerRect.top - 3.0f * em),
                        EarthBlobSpec(blobs[2], EarthRound2, 0.0f, innerRect.top - 2.5f * em),
                        EarthBlobSpec(blobs[3], EarthRound2, 0.75f, innerRect.bottom + 2.2f * em - blobSize)
                    )
                    for (spec in specs) {
                        val localSec = max(0f, elapsedSec - spec.delay)
                        val kf = sampleEarthKeyframe(spec.frames, localSec / 5f)
                        val alpha = (kf.opacity * landAlpha).coerceIn(0f, 1f)
                        if (alpha <= 0.01f) continue
                        val leftPx = innerRect.left + kf.leftEm * em
                        val cx = leftPx + blobSize / 2f
                        val cy = spec.topPx + blobSize / 2f
                        withTransform({
                            translate(cx, cy)
                            val skewX = tan(kf.skewDeg * PI.toFloat() / 180f)
                            transform(
                                androidx.compose.ui.graphics.Matrix(
                                    floatArrayOf(
                                        1f, 0f, 0f, 0f,
                                        skewX, 1f, 0f, 0f,
                                        0f, 0f, 1f, 0f,
                                        0f, 0f, 0f, 1f
                                    )
                                )
                            )
                            rotate(kf.rotateDeg, pivot = Offset.Zero)
                            translate(-blobSize / 2f, -blobSize / 2f)
                            scale(svgScale, svgScale, pivot = Offset.Zero)
                        }) {
                            drawPath(spec.path, landColor.copy(alpha = alpha))
                        }
                    }
                }

                val shadowFade = 1f - (flashOverlay / 0.78f) * 0.9f
                if (shadowFade > 0.01f) {
                    drawPath(topCrescent, Color.White.copy(alpha = 0.25f * shadowFade))
                    drawPath(bottomCrescent, Color.Black.copy(alpha = 0.25f * shadowFade))
                }
                if (flashOverlay > 0.01f) {
                    drawRect(Color.White.copy(alpha = flashOverlay), topLeft = innerRect.topLeft, size = innerRect.size)
                }

                if (completeMix > 0.05f) {
                    val checkPath = Path().apply {
                        moveTo(center.x - innerRadius * 0.36f, center.y + innerRadius * 0.02f)
                        lineTo(center.x - innerRadius * 0.08f, center.y + innerRadius * 0.30f)
                        lineTo(center.x + innerRadius * 0.40f, center.y - innerRadius * 0.24f)
                    }
                    val measure = PathMeasure().apply { setPath(checkPath, false) }
                    val drawLen = measure.length * ((completeMix - 0.1f) / 0.9f).coerceIn(0f, 1f)
                    if (drawLen > 0f) {
                        val partial = Path()
                        measure.getSegment(0f, drawLen, partial, true)
                        drawPath(
                            partial,
                            color = Color.White,
                            style = Stroke(width = 0.48f * em, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }
                }
            }

            drawCircle(
                color = Color.White,
                radius = outerRadius - borderWidth / 2f,
                center = center,
                style = Stroke(width = borderWidth)
            )
        }
        if (label.isNotEmpty()) {
            Spacer(Modifier.height(emDp * 0.55f))
            Text(
                text = label,
                color = labelColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp
            )
        }
    }
}

private data class EarthKeyframe(val t: Float, val leftEm: Float, val opacity: Float, val skewDeg: Float, val rotateDeg: Float)
private data class EarthBlobSpec(val path: Path, val frames: List<EarthKeyframe>, val delay: Float, val topPx: Float)

private val EarthRawPaths = listOf(
    "M29.4,-17.4C33.1,1.8,27.6,16.1,11.5,31.6C-4.7,47,-31.5,63.6,-43,56C-54.5,48.4,-50.7,16.6,-41,-10.9C-31.3,-38.4,-15.6,-61.5,-1.4,-61C12.8,-60.5,25.7,-36.5,29.4,-17.4Z",
    "M31.7,-55.8C40.3,-50,45.9,-39.9,49.7,-29.8C53.5,-19.8,55.5,-9.9,53.1,-1.4C50.6,7.1,43.6,14.1,41.8,27.6C40.1,41.1,43.4,61.1,37.3,67C31.2,72.9,15.6,64.8,1.5,62.2C-12.5,59.5,-25,62.3,-31.8,56.7C-38.5,51.1,-39.4,37.2,-49.3,26.3C-59.1,15.5,-78,7.7,-77.6,0.2C-77.2,-7.2,-57.4,-14.5,-49.3,-28.4C-41.2,-42.4,-44.7,-63,-38.5,-70.1C-32.2,-77.2,-16.1,-70.8,-2.3,-66.9C11.6,-63,23.1,-61.5,31.7,-55.8Z",
    "M30.6,-49.2C42.5,-46.1,57.1,-43.7,67.6,-35.7C78.1,-27.6,84.6,-13.8,80.3,-2.4C76.1,8.9,61.2,17.8,52.5,29.1C43.8,40.3,41.4,53.9,33.7,64C26,74.1,13,80.6,2.2,76.9C-8.6,73.1,-17.3,59,-30.6,52.1C-43.9,45.3,-61.9,45.7,-74.1,38.2C-86.4,30.7,-92.9,15.4,-88.6,2.5C-84.4,-10.5,-69.4,-20.9,-60.7,-34.6C-52.1,-48.3,-49.8,-65.3,-40.7,-70C-31.6,-74.8,-15.8,-67.4,-3.2,-61.8C9.3,-56.1,18.6,-52.3,30.6,-49.2Z",
    "M39.4,-66C48.6,-62.9,51.9,-47.4,52.9,-34.3C53.8,-21.3,52.4,-10.6,54.4,1.1C56.3,12.9,61.7,25.8,57.5,33.2C53.2,40.5,39.3,42.3,28.2,46C17,49.6,8.5,55.1,1.3,52.8C-5.9,50.5,-11.7,40.5,-23.6,37.2C-35.4,34,-53.3,37.5,-62,32.4C-70.7,27.4,-70.4,13.7,-72.4,-1.1C-74.3,-15.9,-78.6,-31.9,-73.3,-43C-68.1,-54.2,-53.3,-60.5,-39.5,-60.9C-25.7,-61.4,-12.9,-56,1.1,-58C15.1,-59.9,30.2,-69.2,39.4,-66Z"
)

private val EarthRound1 = listOf(
    EarthKeyframe(0.00f, -2.0f, 1.0f, 0.0f, 0.0f),
    EarthKeyframe(0.30f, -6.0f, 1.0f, -25.0f, 25.0f),
    EarthKeyframe(0.31f, -6.0f, 0.0f, -25.0f, 25.0f),
    EarthKeyframe(0.35f, 7.0f, 0.0f, 25.0f, -25.0f),
    EarthKeyframe(0.45f, 7.0f, 1.0f, 25.0f, -25.0f),
    EarthKeyframe(1.00f, -2.0f, 1.0f, 0.0f, 0.0f)
)

private val EarthRound2 = listOf(
    EarthKeyframe(0.00f, 5.0f, 1.0f, 0.0f, 0.0f),
    EarthKeyframe(0.75f, -7.0f, 1.0f, -25.0f, 25.0f),
    EarthKeyframe(0.76f, -7.0f, 0.0f, -25.0f, 25.0f),
    EarthKeyframe(0.77f, 8.0f, 0.0f, 25.0f, -25.0f),
    EarthKeyframe(0.80f, 8.0f, 1.0f, 25.0f, -25.0f),
    EarthKeyframe(1.00f, 5.0f, 1.0f, 0.0f, 0.0f)
)

private fun sampleEarthKeyframe(frames: List<EarthKeyframe>, p: Float): EarthKeyframe {
    val t = ((p % 1f) + 1f) % 1f
    for (i in 0 until frames.lastIndex) {
        val a = frames[i]
        val b = frames[i + 1]
        if (t in a.t..b.t) {
            val u = if (b.t - a.t <= 0f) 0f else (t - a.t) / (b.t - a.t)
            return EarthKeyframe(
                t,
                a.leftEm + (b.leftEm - a.leftEm) * u,
                a.opacity + (b.opacity - a.opacity) * u,
                a.skewDeg + (b.skewDeg - a.skewDeg) * u,
                a.rotateDeg + (b.rotateDeg - a.rotateDeg) * u
            )
        }
    }
    return frames.first()
}

/**
 * Jetpack Compose port of GClass 课刻's `MetaBallsCanvas`:
 * Orbiting spring-coupled liquid metaballs rendered via radial-gradient blobs + alpha-threshold
 * color matrix (hardware-accelerated on every Android version). Tap to burst!
 */
@Composable
internal fun KekeMetaBallsLoader(
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    successColor: Color = Color(0xFF22C55E),
    completed: Boolean = false,
    ballCount: Int = 15,
    animationSize: Float = 44f,
    clumpFactor: Float = 0.78f,
    stickiness: Float = 0.5f,
    stretch: Float = 0.5f,
    wobble: Float = 0.5f,
    cursorBallSize: Float = 2.4f
) {
    val state = remember {
        MetaBallsSim(
            count = ballCount.coerceIn(1, 30),
            clumpFactor = clumpFactor,
            stickiness = stickiness,
            stretch = stretch,
            wobble = wobble,
            cursorBallSize = cursorBallSize
        )
    }
    var frameTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(completed) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                val dt = if (lastNanos == 0L) 1f / 60f else ((nanos - lastNanos) / 1e9f).coerceIn(0.001f, 0.045f)
                lastNanos = nanos
                state.step(dt, completed)
                frameTick++
            }
        }
    }

    val useBlurMaskFilter = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    val blobPaint = remember {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            setColor(android.graphics.Color.WHITE)
            style = AndroidPaint.Style.FILL
            if (!useBlurMaskFilter) {
                shader = RadialGradient(
                    0f, 0f, RADIAL_BLOB_BASE_RADIUS,
                    intArrayOf(
                        android.graphics.Color.WHITE,
                        android.graphics.Color.argb(215, 255, 255, 255),
                        android.graphics.Color.argb(95, 255, 255, 255),
                        android.graphics.Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.42f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }
    }
    val layerPaint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }
    val lastSigma = remember { FloatHolder(-1f) }
    val filterCache = remember { ColorFilterCache() }

    Canvas(
        modifier = modifier.pointerInput(animationSize, completed) {
            detectTapGestures { offset ->
                if (!completed) {
                    val scale = animationSize / max(1f, size.height.toFloat())
                    val wx = (offset.x - size.width / 2f) * scale
                    val wy = (size.height / 2f - offset.y) * scale
                    state.burst(wx, wy, animationSize * 0.42f)
                }
            }
        }
    ) {
        val _tick = frameTick // subscribe to frame ticks
        val pxPerUnit = size.height / animationSize
        val cx = size.width / 2f
        val cy = size.height / 2f
        val lookSize = state.lookSize
        val mixed = lerp(color, successColor, easeOutCubic(state.completeProgress))
        val mixedArgb = mixed.toArgb()
        val cachedFilter = filterCache.filter
        if (cachedFilter == null || filterCache.argb != mixedArgb) {
            val r = mixed.red * 255f
            val g = mixed.green * 255f
            val b = mixed.blue * 255f
            val nextFilter = ColorMatrixColorFilter(
                ColorMatrix(
                    floatArrayOf(
                        0f, 0f, 0f, 0f, r,
                        0f, 0f, 0f, 0f, g,
                        0f, 0f, 0f, 0f, b,
                        0f, 0f, 0f, 22f, -9f * 255f
                    )
                )
            )
            filterCache.argb = mixedArgb
            filterCache.filter = nextFilter
            layerPaint.colorFilter = nextFilter
        } else if (layerPaint.colorFilter !== cachedFilter) {
            layerPaint.colorFilter = cachedFilter
        }

        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            // Match Flutter logical-px sigma: (logicalPxPerUnit * 1.15).clamp(7.0, 18.0)
            val blurSigma = (pxPerUnit * 1.15f).coerceIn(7f * density, 18f * density)
            if (useBlurMaskFilter && kotlin.math.abs(blurSigma - lastSigma.value) > 0.25f) {
                blobPaint.maskFilter = BlurMaskFilter(blurSigma, BlurMaskFilter.Blur.NORMAL)
                lastSigma.value = blurSigma
            }
            val saved = native.saveLayer(0f, 0f, size.width, size.height, layerPaint)
            val checkStrokeRadius = 1.95f
            for (ball in state.balls) {
                val rawRad = ball.radius * lookSize
                val blendedRad = rawRad + (checkStrokeRadius - rawRad) * state.completeProgress
                val radPx = blendedRad * pxPerUnit * 1.15f
                if (radPx <= 0.5f) continue
                if (useBlurMaskFilter) {
                    drawDeformedBlurBlob(
                        native, blobPaint,
                        cx + ball.x * pxPerUnit,
                        cy - ball.y * pxPerUnit,
                        radPx, ball.a, ball.b
                    )
                } else {
                    drawDeformedRadialBlob(
                        native, blobPaint,
                        cx + ball.x * pxPerUnit,
                        cy - ball.y * pxPerUnit,
                        radPx + blurSigma * 0.85f, ball.a, ball.b
                    )
                }
            }
            val cBlendedRad = state.cursorRadius + (checkStrokeRadius - state.cursorRadius) * state.completeProgress
            val cRadPx = cBlendedRad * pxPerUnit * 1.12f
            if (cRadPx > 0.5f) {
                if (useBlurMaskFilter) {
                    drawDeformedBlurBlob(
                        native, blobPaint,
                        cx + state.cx * pxPerUnit,
                        cy - state.cy * pxPerUnit,
                        cRadPx, state.ca, state.cb
                    )
                } else {
                    drawDeformedRadialBlob(
                        native, blobPaint,
                        cx + state.cx * pxPerUnit,
                        cy - state.cy * pxPerUnit,
                        cRadPx + blurSigma * 0.85f, state.ca, state.cb
                    )
                }
            }
            native.restoreToCount(saved)
        }
    }
}

private const val RADIAL_BLOB_BASE_RADIUS = 100f

private class FloatHolder(var value: Float)

private class ColorFilterCache(
    var argb: Int = 0,
    var filter: ColorMatrixColorFilter? = null
)

private fun drawDeformedRadialBlob(
    canvas: android.graphics.Canvas,
    paint: AndroidPaint,
    x: Float,
    y: Float,
    radius: Float,
    a: Float,
    b: Float
) {
    val scale = radius / RADIAL_BLOB_BASE_RADIUS
    val mag = sqrt(a * a + b * b).coerceIn(0f, 0.45f)
    canvas.save()
    canvas.translate(x, y)
    if (mag >= 0.01f) {
        val deg = (0.5f * atan2(-b, a) * 180f / PI.toFloat())
        canvas.rotate(deg)
        canvas.scale(scale * exp(mag), scale * exp(-mag))
    } else {
        canvas.scale(scale, scale)
    }
    canvas.drawCircle(0f, 0f, RADIAL_BLOB_BASE_RADIUS, paint)
    canvas.restore()
}

private fun drawDeformedBlurBlob(
    canvas: android.graphics.Canvas,
    paint: AndroidPaint,
    x: Float,
    y: Float,
    radius: Float,
    a: Float,
    b: Float
) {
    val mag = sqrt(a * a + b * b).coerceIn(0f, 0.45f)
    if (mag < 0.01f) {
        canvas.drawCircle(x, y, radius, paint)
        return
    }
    val deg = (0.5f * atan2(-b, a) * 180f / PI.toFloat())
    canvas.save()
    canvas.translate(x, y)
    canvas.rotate(deg)
    canvas.scale(exp(mag), exp(-mag))
    canvas.drawCircle(0f, 0f, radius, paint)
    canvas.restore()
}

private class MetaBallBody(val radius: Float) {
    var x = 0f; var y = 0f; var vx = 0f; var vy = 0f
    var fx = 0f; var fy = 0f; var ax = 0f; var ay = 0f
    var avx = 0f; var avy = 0f; var a = 0f; var b = 0f
    var va = 0f; var vb = 0f
}

private class MetaBallsSim(
    count: Int,
    private val clumpFactor: Float,
    private val stickiness: Float,
    private val stretch: Float,
    private val wobble: Float,
    private val cursorBallSize: Float
) {
    private val visibleScale = 0.877f
    val balls: List<MetaBallBody>
    private val checkPoints: List<Offset>
    private var phase = 0f
    private var clock = 0f
    var completeProgress = 0f; private set
    var lookSize = 0f; private set
    var cursorRadius = cursorBallSize; private set

    var cx = 0f; private set
    var cy = 0f; private set
    private var cvx = 0f; private var cvy = 0f
    var ca = 0f; private set
    var cb = 0f; private set
    private var cva = 0f; private var cvb = 0f
    private var pulse = 0f; private var pulseVel = 0f
    private var cursorReady = false

    init {
        checkPoints = buildCheckmarkPoints(count + 1)
        balls = List(count) { index ->
            val h1 = hash31((index + 1).toFloat())
            val h2 = hash33(h1)
            MetaBallBody(radius = 1.35f + h2[2] * 0.8f)
        }
    }

    fun step(dt: Float, completed: Boolean) {
        clock += dt
        completeProgress = if (completed) (completeProgress + dt * 2.6f).coerceAtMost(1f)
        else (completeProgress - dt * 3f).coerceAtLeast(0f)
        lookSize = easeOutCubic(clock / 0.5f)
        cursorRadius = cursorBallSize * lookSize * (1f + pulse)

        val tx: Float
        val ty: Float
        if (completed) {
            tx = checkPoints.last().x
            ty = checkPoints.last().y
        } else {
            val out = easeInOutCubic((clock - 0.35f) / 0.8f)
            val spinAngle = -clock * 2.15f
            tx = cos(spinAngle) * 8.2f * out
            ty = sin(spinAngle) * 8.2f * out
        }
        if (!cursorReady) {
            cx = tx; cy = ty; cursorReady = true
        }
        val follow = 1f - (if (completed) 0.78f else 0.88f).pow(dt * 60f)
        val nx = cx + (tx - cx) * follow
        val ny = cy + (ty - cy) * follow
        val blend = 1f - exp(-dt / 0.05f)
        cvx += ((nx - cx) / dt - cvx) * blend
        cvy += ((ny - cy) / dt - cvy) * blend
        cx = nx; cy = ny

        val subSteps = max(1, kotlin.math.ceil(dt / (1f / 180f)).toInt())
        val h = dt / subSteps
        repeat(subSteps) { stepPhysics(h, completed) }
        deformCursor(dt, completed)
        pulseVel += (-170f * pulse - 2f * 0.42f * 13f * pulseVel) * dt
        pulse = max(-0.4f, pulse + pulseVel * dt)
    }

    fun burst(wx: Float, wy: Float, radius: Float) {
        for (ball in balls) {
            val dx = ball.x - wx
            val dy = ball.y - wy
            val d = hypot(dx, dy)
            if (d > radius || d < 1e-4f) continue
            val falloff = (1f - d / radius).pow(1.2f)
            val kick = 68f * falloff
            ball.vx += (dx / d) * kick - (dy / d) * kick * 0.3f
            ball.vy += (dy / d) * kick + (dx / d) * kick * 0.3f
        }
        pulseVel += 8.5f
    }

    private fun stepPhysics(h: Float, completed: Boolean) {
        if (completed) {
            for (i in balls.indices) {
                val b = balls[i]
                val target = checkPoints[i]
                b.fx = 72f * (target.x - b.x) - 13f * b.vx
                b.fy = 72f * (target.y - b.y) - 13f * b.vy
                b.vx += b.fx * h; b.vy += b.fy * h
                b.x += b.vx * h; b.y += b.vy * h
                b.a *= (1f - 10f * h).coerceIn(0f, 1f)
                b.b *= (1f - 10f * h).coerceIn(0f, 1f)
            }
            return
        }
        val pull = 36f * stickiness.coerceIn(0f, 1f)
        val reachFactor = 1.414f
        val cR = cursorBallSize * visibleScale * lookSize * (1f + pulse)
        phase += h * 2.15f
        val count = balls.size
        for (i in balls.indices) {
            val ball = balls[i]
            val spread = easeInOutCubic((clock - i * 0.025f) / 0.65f)
            val baseTheta = (i.toFloat() / count) * (2f * PI.toFloat())
            val theta = baseTheta - phase + 0.16f * sin(phase * 1.4f + baseTheta * 2f)
            val ringR = (8.2f + 1.15f * sin(phase * 1.8f + baseTheta * 3f)) * clumpFactor * spread
            val x = cos(theta) * ringR
            val y = sin(theta) * ringR
            ball.avx = ((x - ball.ax) / h).coerceIn(-40f, 40f)
            ball.avy = ((y - ball.ay) / h).coerceIn(-40f, 40f)
            ball.ax = x; ball.ay = y
            ball.fx = 26f * (x - ball.x) - 6.2f * (ball.vx - ball.avx)
            ball.fy = 26f * (y - ball.y) - 6.2f * (ball.vy - ball.avy)
        }
        for (i in balls.indices) {
            val p = balls[i]
            val rp = p.radius * visibleScale * lookSize
            for (j in i + 1 until balls.size) {
                val q = balls[j]
                val rq = q.radius * visibleScale * lookSize
                val dx = q.x - p.x; val dy = q.y - p.y
                val d = max(1e-4f, hypot(dx, dy))
                val far = (rp + rq) * reachFactor
                if (d >= far) continue
                val core = (rp + rq) * 0.62f
                val force = if (d < core) -60f * (core - d) else {
                    val t = (d - core) / (far - core)
                    pull * min(rp, rq) * smoothstep(0f, 0.6f, t) * (1f - smoothstep(0.82f, 1f, t))
                }
                val nx = dx / d; val ny = dy / d
                p.fx += (nx * force) / (rp * rp + 0.05f)
                p.fy += (ny * force) / (rp * rp + 0.05f)
                q.fx -= (nx * force) / (rq * rq + 0.05f)
                q.fy -= (ny * force) / (rq * rq + 0.05f)
            }
            val dx = cx - p.x; val dy = cy - p.y
            val d = max(1e-4f, hypot(dx, dy))
            val far = (rp + cR) * reachFactor
            if (d < far) {
                val core = (rp + cR) * 0.62f
                val force = if (d < core) -140f * (core - d) else {
                    val t = (d - core) / (far - core)
                    pull * 0.6f * rp * smoothstep(0f, 0.6f, t) * (1f - smoothstep(0.82f, 1f, t))
                }
                p.fx += ((dx / d) * force) / (rp * rp + 0.05f)
                p.fy += ((dy / d) * force) / (rp * rp + 0.05f)
            }
        }
        val zeta = 0.85f - 0.68f * wobble.coerceIn(0f, 1f)
        val omega = 13f
        for (ball in balls) {
            ball.vx += ball.fx * h; ball.vy += ball.fy * h
            ball.x += ball.vx * h; ball.y += ball.vy * h
            val spd = hypot(ball.vx, ball.vy)
            val amt = 0.55f * stretch * tanh(spd / 14f)
            val ta = if (spd > 1e-4f) amt * (ball.vx * ball.vx - ball.vy * ball.vy) / (spd * spd) else 0f
            val tb = if (spd > 1e-4f) amt * 2f * ball.vx * ball.vy / (spd * spd) else 0f
            ball.va += (omega * omega * (ta - ball.a) - 2f * zeta * omega * ball.va) * h
            ball.vb += (omega * omega * (tb - ball.b) - 2f * zeta * omega * ball.vb) * h
            ball.a += ball.va * h; ball.b += ball.vb * h
            if (!ball.x.isFinite() || !ball.y.isFinite()) {
                ball.x = ball.ax; ball.y = ball.ay; ball.vx = 0f; ball.vy = 0f; ball.a = 0f; ball.b = 0f
            }
        }
    }

    private fun deformCursor(h: Float, completed: Boolean) {
        if (completed) {
            ca *= (1f - 8f * h).coerceIn(0f, 1f)
            cb *= (1f - 8f * h).coerceIn(0f, 1f)
            return
        }
        val spd = hypot(cvx, cvy)
        val amt = 0.55f * stretch * tanh(spd / 14f)
        val ta = if (spd > 1e-4f) amt * (cvx * cvx - cvy * cvy) / (spd * spd) else 0f
        val tb = if (spd > 1e-4f) amt * 2f * cvx * cvy / (spd * spd) else 0f
        val zeta = 0.85f - 0.68f * wobble.coerceIn(0f, 1f)
        val omega = 13f
        cva += (omega * omega * (ta - ca) - 2f * zeta * omega * cva) * h
        cvb += (omega * omega * (tb - cb) - 2f * zeta * omega * cvb) * h
        ca += cva * h; cb += cvb * h
    }
}

private fun fract(x: Float): Float = x - floor(x)
private fun hash31(p: Float): FloatArray {
    val r0 = fract(p * 0.1031f); val r1 = fract(p * 0.103f); val r2 = fract(p * 0.0973f)
    val dot = r0 * (r1 + 33.33f) + r1 * (r2 + 33.33f) + r2 * (r0 + 33.33f)
    return floatArrayOf(fract(r0 + dot), fract(r1 + dot), fract(r2 + dot))
}
private fun hash33(v: FloatArray): FloatArray {
    val p0 = fract(v[0] * 0.1031f); val p1 = fract(v[1] * 0.103f); val p2 = fract(v[2] * 0.0973f)
    val dot = p0 * (p1 + 33.33f) + p1 * (p0 + 33.33f) + p2 * (p2 + 33.33f)
    val q0 = fract(p0 + dot); val q1 = fract(p1 + dot); val q2 = fract(p2 + dot)
    return floatArrayOf(fract((q0 + q1) * q2), fract((q0 + q0) * q1), fract((q1 + q0) * q0))
}
private fun smoothstep(a: Float, b: Float, x: Float): Float {
    val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
private fun easeOutCubic(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return 1f - (1f - c).pow(3)
}
private fun easeInOutCubic(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).pow(3) / 2f
}
private fun buildCheckmarkPoints(total: Int): List<Offset> {
    val a = Offset(-11.2f, 0.8f); val b = Offset(-3.2f, -7.8f); val c = Offset(11.6f, 8.2f)
    val len1 = (b - a).getDistance(); val len2 = (c - b).getDistance(); val totalLen = len1 + len2
    return List(total) { i ->
        val dist = (if (total <= 1) 0.5f else i.toFloat() / (total - 1)) * totalLen
        if (dist <= len1) Offset(a.x + (b.x - a.x) * (dist / len1), a.y + (b.y - a.y) * (dist / len1))
        else {
            val t = (dist - len1) / len2
            Offset(b.x + (c.x - b.x) * t, b.y + (c.y - b.y) * t)
        }
    }
}
