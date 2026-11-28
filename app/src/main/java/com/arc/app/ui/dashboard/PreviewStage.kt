package com.arc.app.ui.dashboard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import com.arc.app.core.audio.AudioPulse
import com.arc.app.core.model.OverlayModules
import com.arc.app.core.model.SessionTelemetry
import com.arc.app.overlay.FrostMode
import com.arc.app.ui.card.ArcOverlayCard
import com.arc.app.ui.dotmatrix.DotMatrixText
import com.arc.app.ui.theme.ArcColors
import kotlinx.coroutines.delay

/**
 * The real [ArcOverlayCard] over a mock Reel, re-rendered on every toggle change. Frosted mode
 * blurs the mock Reel with RenderEffect exactly as the overlay would; hold-to-peek really works
 * and reveals the mock for three seconds.
 */
@Composable
fun PreviewStage(
    modules: OverlayModules,
    telemetry: SessionTelemetry,
    audio: AudioPulse,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(audio) {
        audio.acquire()
        onDispose { audio.release() }
    }
    var peeking by remember { mutableStateOf(false) }
    LaunchedEffect(peeking) {
        if (peeking) {
            delay(3_000L)
            peeking = false
        }
    }
    val shown = if (telemetry.activeMillis == 0L && telemetry.posts == 0) SessionTelemetry(14 * 60_000L, 42) else telemetry
    val shape = RoundedCornerShape(22.dp)

    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(4f / 5f)
            .clip(shape)
            .border(1.dp, ArcColors.Border, shape),
    ) {
        MockReel(Modifier.fillMaxSize())
        AnimatedVisibility(visible = !peeking, enter = fadeIn(), exit = fadeOut()) {
            ArcOverlayCard(
                title = "REELS",
                reason = "15M USED TODAY",
                modules = modules,
                telemetry = shown,
                wave = audio.wave,
                frost = if (modules.frostedGlass) FrostMode.SYNTHETIC else FrostMode.SOLID,
                backdrop = null,
                showPeekRing = modules.holdToPeek,
                onPeek = { peeking = true },
                exitLabel = "LEAVE",
                onExit = {},
                modifier = Modifier.fillMaxSize(),
                underlay = if (modules.frostedGlass) ({ MockReel(Modifier.fillMaxSize()) }) else null,
            )
        }
        if (peeking) {
            DotMatrixText(
                "PEEKING",
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp),
                dot = 1.6.dp,
                gap = 0.8.dp,
            )
        }
    }
}

/** A stand-in Reel: warm gradient, a subject, caption bars and an action rail. */
@Composable
private fun MockReel(modifier: Modifier = Modifier) {
    Canvas(
        modifier.background(
            Brush.verticalGradient(listOf(Color(0xFF3B2A6B), Color(0xFFB4436C), Color(0xFFF2A65A))),
        ),
    ) {
        val w = size.width
        val h = size.height
        drawCircle(Color(0xFFFFE3B3), radius = w * 0.20f, center = Offset(w * 0.62f, h * 0.34f))
        drawCircle(Color(0x66FFFFFF), radius = w * 0.34f, center = Offset(w * 0.30f, h * 0.70f))
        val play = Path().apply {
            moveTo(w * 0.46f, h * 0.44f)
            lineTo(w * 0.58f, h * 0.50f)
            lineTo(w * 0.46f, h * 0.56f)
            close()
        }
        drawPath(play, Color(0xCCFFFFFF))
        repeat(4) { i ->
            drawCircle(Color(0xCCFFFFFF), radius = w * 0.028f, center = Offset(w * 0.91f, h * (0.56f + i * 0.08f)))
        }
        drawRoundRect(Color(0xCCFFFFFF), Offset(w * 0.06f, h * 0.84f), Size(w * 0.52f, h * 0.022f), CornerRadius(8f))
        drawRoundRect(Color(0x99FFFFFF), Offset(w * 0.06f, h * 0.88f), Size(w * 0.34f, h * 0.018f), CornerRadius(8f))
    }
}
