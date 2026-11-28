package com.arc.app.ui.card

import androidx.compose.foundation.layout.Box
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
        reserveBottom = if (inline && modules.holdToPeek) 72.dp else 0.dp,
        emergency = emergency,
        onEmergency = env.onEmergency,
    )
}

/** The small touchable window that carries the hold-to-peek ring for an in-feed card. */
@Composable
fun PeekHandleContent(state: OverlayWindowState, env: OverlayEnvironment) {
    val spec by state.spec.collectAsState()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        PeekRing(onPeek = { env.onPeek(spec) })
    }
}
