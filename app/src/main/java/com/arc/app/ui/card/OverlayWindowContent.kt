package com.arc.app.ui.card

import androidx.compose.foundation.layout.Box
import com.arc.app.overlay.INLINE_BLEED_DP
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
        // In-feed cards: the touchable peek ring is a separate small window placed over the
        // card's bottom while the feed is still, so keep that space clear.
        reserveBottom = if (inline && modules.holdToPeek) 72.dp else 0.dp,
        emergency = emergency,
        onEmergency = env.onEmergency,
        bleed = if (inline) INLINE_BLEED_DP.dp else 0.dp,
    )
}

/**
 * The hold-to-peek ring for an in-feed card. It lives in its own small touchable window (the
 * card itself lets touches through so the feed scrolls), placed over the card's bottom while
 * the feed is still. Transparent background: it looks like part of the card.
 */
@Composable
fun PeekHandleContent(onPeek: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        PeekRing(onPeek = onPeek)
    }
}
