package com.arc.app.ui.dotmatrix

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.arc.app.ui.theme.ArcColors
import kotlinx.coroutines.delay
import java.util.Calendar

/**
 * Text rendered as round dots on a 5x7 grid. [dot] is the dot diameter, [gap] the space between
 * dots; the composable sizes itself to the text. All lit dots go out in one drawPoints call.
 */
@Composable
fun DotMatrixText(
    text: String,
    modifier: Modifier = Modifier,
    dot: Dp = 2.dp,
    gap: Dp = 1.dp,
    color: Color = ArcColors.Ink,
    offColor: Color? = null,
) {
    val cols = remember(text) { DotFont.columns(text) }
    if (cols == 0) return
    val pitch = dot + gap
    Canvas(modifier.size(width = pitch * cols - gap, height = pitch * DotFont.ROWS - gap)) {
        val p = pitch.toPx()
        val d = dot.toPx()
        val lit = ArrayList<Offset>(cols * 4)
        val unlit = if (offColor != null) ArrayList<Offset>(cols * 3) else null
        DotFont.forEachDot(text) { col, row, on ->
            val o = Offset(col * p + d / 2, row * p + d / 2)
            if (on) lit.add(o) else unlit?.add(o)
        }
        if (unlit != null && offColor != null) drawPoints(unlit, PointMode.Points, offColor, strokeWidth = d, cap = StrokeCap.Round)
        drawPoints(lit, PointMode.Points, color, strokeWidth = d, cap = StrokeCap.Round)
    }
}

/**
 * The ambient HH:mm clock: a full LED-style panel where unlit dots stay faintly visible.
 * Width-driven: give it a width, it keeps the 5x7 aspect. The colon blinks once per second.
 */
@Composable
fun DotMatrixClock(
    modifier: Modifier = Modifier,
    color: Color = ArcColors.Ink,
    offColor: Color = ArcColors.DotOff,
) {
    val context = LocalContext.current
    val is24h = remember { DateFormat.is24HourFormat(context) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000L - value % 1_000L)
        }
    }
    val cal = remember { Calendar.getInstance() }
    cal.timeInMillis = now
    val hour = cal.get(Calendar.HOUR_OF_DAY).let { if (is24h) it else (it % 12).let { h -> if (h == 0) 12 else h } }
    val text = "%02d:%02d".format(hour, cal.get(Calendar.MINUTE))
    val colonLit = (now / 1_000L) % 2L == 0L
    val cols = remember { DotFont.columns("00:00") }

    Canvas(modifier.aspectRatio(cols.toFloat() / DotFont.ROWS).graphicsLayer()) {
        val p = size.width / cols
        val d = p * 0.72f
        val lit = ArrayList<Offset>(80)
        val unlit = ArrayList<Offset>(cols * DotFont.ROWS)
        DotFont.forEachDot(text) { col, row, on ->
            val o = Offset(col * p + p / 2, row * p + p / 2)
            val show = on && (col != COLON_COL || colonLit)
            if (show) lit.add(o) else unlit.add(o)
        }
        drawPoints(unlit, PointMode.Points, offColor, strokeWidth = d, cap = StrokeCap.Round)
        drawPoints(lit, PointMode.Points, color, strokeWidth = d, cap = StrokeCap.Round)
    }
}

/** Column of the colon in "HH:MM": two 5-wide digits and two 1-column spacers precede it. */
private const val COLON_COL = 2 * 5 + 2 * DotFont.SPACING

/** A row of [count] dots, the first `fraction * count` lit. Used for daily-limit progress. */
@Composable
fun DotProgress(
    fraction: Float,
    modifier: Modifier = Modifier,
    count: Int = 28,
    dot: Dp = 3.dp,
    gap: Dp = 3.dp,
    color: Color = ArcColors.Ink,
    offColor: Color = ArcColors.Dim,
) {
    val litCount = (fraction.coerceIn(0f, 1f) * count).let { if (it > 0f && it < 1f) 1 else it.toInt() }
    val pitch = dot + gap
    Canvas(modifier.size(width = pitch * count - gap, height = dot)) {
        val p = pitch.toPx()
        val d = dot.toPx()
        val lit = ArrayList<Offset>(count)
        val unlit = ArrayList<Offset>(count)
        for (i in 0 until count) {
            val o = Offset(i * p + d / 2, d / 2)
            if (i < litCount) lit.add(o) else unlit.add(o)
        }
        drawPoints(unlit, PointMode.Points, offColor, strokeWidth = d, cap = StrokeCap.Round)
        drawPoints(lit, PointMode.Points, color, strokeWidth = d, cap = StrokeCap.Round)
    }
}
