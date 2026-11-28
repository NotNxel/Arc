package com.arc.app.ui.audio

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import com.arc.app.core.audio.AudioPulse
import com.arc.app.ui.theme.ArcColors
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Oscilloscope-style 1dp line. Samples arrive at 20–30 Hz; the line eases toward each new frame
 * on every display frame, and the ends taper to the centre so it reads as a waveform, not a
 * graph. Silence is all-zeros, which draws as a single clean hairline.
 */
@Composable
fun AudioWaveform(
    wave: StateFlow<FloatArray>,
    modifier: Modifier = Modifier,
    color: Color = ArcColors.Ink,
) {
    val target by wave.collectAsState()
    val latestTarget by rememberUpdatedState(target)
    val display = remember { FloatArray(AudioPulse.BINS) }
    var frame by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        var lastDraw = 0L
        while (true) {
            withFrameMillis { t ->
                val src = latestTarget
                var moved = false
                for (i in display.indices) {
                    val goal = src.getOrElse(i) { 0f }
                    val next = display[i] + (goal - display[i]) * EASE
                    if (abs(next - display[i]) > 0.0005f) moved = true
                    display[i] = if (abs(next) < 0.0005f && goal == 0f) 0f else next
                }
                // Capped at ~30 fps: plenty for a 1dp line, half the GPU work over a scrolling feed.
                if (moved && t - lastDraw >= FRAME_MS) {
                    lastDraw = t
                    frame = t
                }
            }
        }
    }

    val brush = remember(color) {
        Brush.horizontalGradient(0f to Color.Transparent, 0.18f to color, 0.82f to color, 1f to Color.Transparent)
    }

    Canvas(modifier.graphicsLayer()) {
        frame // draw-phase read: redraw when the eased samples move
        val n = display.size
        val mid = size.height / 2f
        val amp = size.height / 2f * 0.92f
        val step = size.width / (n - 1)
        val path = Path()
        for (i in 0 until n) {
            val taper = sin(PI.toFloat() * i / (n - 1))
            val y = mid - display[i] * amp * taper
            val x = i * step
            if (i == 0) {
                path.moveTo(x, y)
            } else {
                val px = (i - 1) * step
                val py = mid - display[i - 1] * amp * sin(PI.toFloat() * (i - 1) / (n - 1))
                // quadraticBezierTo is deprecated in Compose 1.7 (renamed quadraticTo) but works everywhere.
                @Suppress("DEPRECATION") path.quadraticBezierTo(px, py, (px + x) / 2f, (py + y) / 2f)
            }
        }
        path.lineTo(size.width, mid)
        drawPath(
            path = path,
            brush = brush,
            style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        // Keep a perfectly straight hairline visible even when the path collapses to the centre.
        drawLine(brush, Offset(0f, mid), Offset(size.width, mid), strokeWidth = 1.dp.toPx() * 0.5f, alpha = 0.35f)
    }
}

private const val EASE = 0.45f
private const val FRAME_MS = 33L
