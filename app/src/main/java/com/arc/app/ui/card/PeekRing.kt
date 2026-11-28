package com.arc.app.ui.card

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.arc.app.core.util.Haptics
import com.arc.app.ui.dotmatrix.DotMatrixText
import com.arc.app.ui.theme.ArcColors
import kotlinx.coroutines.launch

/**
 * Hold-to-peek friction: press and hold for [holdMillis]; the ring fills linearly, a haptic
 * confirms, then [onPeek] fires. Lifting early drains the ring back to empty.
 */
@Composable
fun PeekRing(
    onPeek: () -> Unit,
    modifier: Modifier = Modifier,
    holdMillis: Int = 5_000,
    ringSize: Dp = 44.dp,
) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val latestOnPeek by rememberUpdatedState(onPeek)

    Column(
        modifier = modifier
            .semantics { contentDescription = "Hold for five seconds to peek" }
            .pointerInput(holdMillis) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var completed = false
                    Haptics.tick(view)
                    val fill = scope.launch {
                        val remaining = ((1f - progress.value) * holdMillis).toInt().coerceAtLeast(1)
                        progress.animateTo(1f, tween(remaining, easing = LinearEasing))
                        completed = true
                        Haptics.confirm(view)
                        latestOnPeek()
                    }
                    waitForUpOrCancellation()
                    if (!completed) {
                        fill.cancel()
                        scope.launch { progress.animateTo(0f, tween(280, easing = FastOutSlowInEasing)) }
                    }
                }
            }
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Canvas(Modifier.size(ringSize)) {
            val track = 1.dp.toPx()
            val arc = 1.5.dp.toPx()
            val inset = arc
            val d = size.minDimension - inset * 2
            drawCircle(ArcColors.Border, radius = d / 2f, style = Stroke(track))
            drawArc(
                color = ArcColors.Ink,
                startAngle = -90f,
                sweepAngle = 360f * progress.value,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = Size(d, d),
                style = Stroke(arc, cap = StrokeCap.Round),
            )
            drawCircle(ArcColors.Ink.copy(alpha = 0.18f + 0.82f * progress.value), radius = 2.dp.toPx())
        }
        DotMatrixText("HOLD TO PEEK", dot = 1.4.dp, gap = 0.7.dp, color = ArcColors.Muted)
    }
}
