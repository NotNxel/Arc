package com.arc.app.ui.card

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.arc.app.core.model.OverlayModules
import com.arc.app.core.model.SessionTelemetry
import com.arc.app.overlay.FrostMode
import com.arc.app.ui.audio.AudioWaveform
import com.arc.app.ui.dotmatrix.DotMatrixClock
import com.arc.app.ui.dotmatrix.DotMatrixText
import com.arc.app.ui.theme.ArcColors
import com.arc.app.ui.theme.ArcType
import kotlinx.coroutines.flow.StateFlow

/**
 * The ARC card. Used by the overlay windows and by the dashboard's live preview.
 *
 * The slab ([ArcSurface]) is a hard rectangle that covers everything; the rounded 1dp hairline
 * card sits [inset] inside it. Content appears instantly (a blocker must never fade *in* over a
 * Reel); only the inner details ease in.
 *
 * Layout adapts to the window: tiny slivers (a Reel half scrolled away) show only the slab,
 * short regions get the compact clock, tall ones the full card.
 */
@Composable
fun ArcOverlayCard(
    title: String,
    reason: String,
    modules: OverlayModules,
    telemetry: SessionTelemetry,
    wave: StateFlow<FloatArray>,
    frost: FrostMode,
    backdrop: Bitmap?,
    showPeekRing: Boolean,
    onPeek: () -> Unit,
    exitLabel: String?,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    inset: Dp = 10.dp,
    cornerRadius: Dp = 24.dp,
    reserveBottom: Dp = 0.dp,
    underlay: (@Composable () -> Unit)? = null,
) {
    val details = remember { Animatable(0f) }
    LaunchedEffect(Unit) { details.animateTo(1f, tween(220)) }

    ArcSurface(frost = frost, backdrop = backdrop, modifier = modifier, underlay = underlay) {
        val shape = RoundedCornerShape(cornerRadius)
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .padding(inset)
                .border(1.dp, ArcColors.Border, shape)
                .clip(shape),
        ) {
            // Read the constraints here: the nested Box's scope hides BoxWithConstraintsScope.
            val h = maxHeight
            val w = maxWidth
            val compact = h < 210.dp || w < 220.dp
            val sliver = h < 64.dp || w < 110.dp
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = details.value }) {
                when {
                    sliver -> Unit
                    compact -> CompactLayout(title, reason, modules, telemetry, showTelemetry = h >= 120.dp)
                    else -> FullLayout(
                        title = title,
                        reason = reason,
                        modules = modules,
                        telemetry = telemetry,
                        wave = wave,
                        showPeekRing = showPeekRing,
                        onPeek = onPeek,
                        exitLabel = exitLabel,
                        onExit = onExit,
                        reserveBottom = reserveBottom,
                        narrow = w < 300.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun FullLayout(
    title: String,
    reason: String,
    modules: OverlayModules,
    telemetry: SessionTelemetry,
    wave: StateFlow<FloatArray>,
    showPeekRing: Boolean,
    onPeek: () -> Unit,
    exitLabel: String?,
    onExit: () -> Unit,
    reserveBottom: Dp,
    narrow: Boolean,
) {
    Box(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp)) {
        if (!narrow) {
            Row(Modifier.align(Alignment.TopStart), verticalAlignment = Alignment.CenterVertically) {
                SignalDot()
                Spacer(Modifier.size(8.dp))
                DotMatrixText(title, dot = 1.4.dp, gap = 0.7.dp, color = ArcColors.Muted)
            }
        }
        if (modules.sessionTelemetry) {
            DotMatrixText(
                telemetry.format(),
                modifier = Modifier.align(Alignment.TopEnd),
                dot = 1.4.dp,
                gap = 0.7.dp,
                color = ArcColors.Ink,
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = reserveBottom + if (showPeekRing) 64.dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DotMatrixClock(Modifier.fillMaxWidth(0.68f).widthIn(max = 340.dp))
            Spacer(Modifier.height(18.dp))
            AudioWaveform(wave, Modifier.fillMaxWidth(0.6f).widthIn(max = 300.dp).height(28.dp))
            Spacer(Modifier.height(14.dp))
            Text(reason, style = ArcType.label, color = ArcColors.Muted, textAlign = TextAlign.Center)
            if (exitLabel != null) {
                Spacer(Modifier.height(16.dp))
                ExitPill(exitLabel, onExit)
            }
        }

        if (showPeekRing) {
            PeekRing(onPeek = onPeek, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun CompactLayout(
    title: String,
    reason: String,
    modules: OverlayModules,
    telemetry: SessionTelemetry,
    showTelemetry: Boolean,
) {
    Box(Modifier.fillMaxSize().padding(12.dp)) {
        if (showTelemetry && modules.sessionTelemetry) {
            DotMatrixText(telemetry.format(), Modifier.align(Alignment.TopEnd), dot = 1.2.dp, gap = 0.6.dp)
        }
        Column(
            Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DotMatrixClock(Modifier.fillMaxWidth(0.42f).widthIn(max = 180.dp))
            Text("$title // $reason", style = ArcType.label, color = ArcColors.Muted, maxLines = 1)
        }
    }
}

@Composable
private fun ExitPill(label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .border(1.dp, ArcColors.Border, shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    ) {
        Text(label, style = ArcType.label, color = ArcColors.Ink)
    }
}

/** The one red element: a small steady "live" dot. */
@Composable
fun SignalDot(modifier: Modifier = Modifier, on: Boolean = true) {
    Canvas(modifier.size(6.dp).alpha(if (on) 1f else 0.4f)) {
        drawCircle(if (on) ArcColors.Signal else ArcColors.Dim)
    }
}
