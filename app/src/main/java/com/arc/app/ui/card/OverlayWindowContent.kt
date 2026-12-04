package com.arc.app.ui.card

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.arc.app.ui.theme.ArcColors
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.arc.app.overlay.ExitAction
import com.arc.app.overlay.OverlayEnvironment
import com.arc.app.overlay.OverlayKind
import com.arc.app.overlay.OverlayWindowState

/** Root content of every overlay window (see overlay/OverlayWindow.kt). */
@Composable
fun OverlayWindowContent(state: OverlayWindowState, env: OverlayEnvironment) {
    val spec by state.spec.collectAsState()
    val emergency by env.emergency.collectAsState()
    if (spec.kind == OverlayKind.BADGE) {
        EmergencyBadge(activeUntil = emergency.activeUntil, modifier = Modifier.fillMaxSize())
        return
    }
    val frost by state.frost.collectAsState()
    val modules by env.modules.collectAsState()
    val telemetry by env.telemetry.collectAsState()
    val backdrops by env.backdrops.collectAsState()
    val inline = spec.kind == OverlayKind.INLINE

    ArcOverlayCard(
        title = spec.title,
        reason = spec.reason,
        modules = modules,
        telemetry = telemetry,
        wave = env.audio.wave,
        frost = frost,
        backdrop = backdrops[spec.key],
        // INLINE windows don't take touches; their ring lives in the separate handle window.
        showPeekRing = !inline && modules.holdToPeek,
        onPeek = { env.onPeek(spec) },
        exitLabel = when (spec.exit) {
            ExitAction.BACK -> "LEAVE"
            ExitAction.HOME -> "CLOSE APP"
            ExitAction.NONE -> null
        },
        onExit = { env.onExit(spec.exit) },
        modifier = Modifier.fillMaxSize(),
        inset = if (inline) 6.dp else 10.dp,
        cornerRadius = if (inline) 14.dp else 28.dp,
        reserveBottom = 0.dp,
        emergency = emergency,
        onEmergency = env.onEmergency,
    )
}

/**
 * The small touchable dock above Instagram's bottom bar that carries the hold-to-peek ring for
 * in-feed cards (the cards themselves let touches through so the feed scrolls). It peeks the
 * card that is most on screen.
 */
@Composable
fun PeekDockContent(onPeek: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        Modifier
            .fillMaxSize()
            .clip(shape)
            .background(ArcColors.Base.copy(alpha = 0.92f))
            .border(1.dp, ArcColors.Border, shape),
        contentAlignment = Alignment.Center,
    ) {
        PeekRing(onPeek = onPeek, ringSize = 36.dp)
    }
}
