package com.beamjason.xiaorichang.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
internal fun WarmShowerPill(
    label: String,
    onClick: () -> Unit,
    height: Dp = 56.dp,
    labelSize: TextUnit = 17.sp,
    enabled: Boolean = true,
    busy: Boolean = false,
    orange: Boolean = false,
    stop: Boolean = false,
    waterIcon: Boolean = true,
    startedAt: Long? = null
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val background = when {
        orange -> colors.primary
        dark -> Color(0xFFF5F5F5)
        else -> Color(0xFF111111)
    }
    val foreground = if (dark) Color(0xFF111111) else Color.White
    val time = startedAt?.let { warmShowerTimer(it) }
    val title = if (time == null) label else "$label  $time"
    Button(
        onClick = onClick,
        enabled = enabled && !busy,
        modifier = Modifier.fillMaxWidth().heightIn(min = height),
        shape = RoundedCornerShape(percent = 50),
        colors = ButtonDefaults.buttonColors(
            containerColor = background,
            contentColor = foreground,
            disabledContainerColor = colors.onSurface.copy(alpha = .08f),
            disabledContentColor = colors.onSurfaceVariant
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
        } else if (waterIcon) {
            Icon(if (stop) Icons.Filled.StopCircle else Icons.Filled.WaterDrop, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        NativeText(title, fontSize = labelSize, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun warmShowerTimer(startedAt: Long): String {
    val clock by produceState(initialValue = warmShowerElapsed(startedAt, System.currentTimeMillis()), key1 = startedAt) {
        while (true) {
            val now = System.currentTimeMillis()
            value = warmShowerElapsed(startedAt, now)
            delay(1000 - (now - startedAt).coerceAtLeast(0) % 1000)
        }
    }
    return clock
}
