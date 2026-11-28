package com.arc.app.overlay

import android.graphics.Bitmap
import androidx.annotation.MainThread
import com.arc.app.core.audio.AudioPulse
import com.arc.app.core.model.OverlayModules
import com.arc.app.core.model.SessionTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Per-window observable state handed to the Compose content. */
class OverlayWindowState(spec: OverlaySpec, frost: FrostMode) {
    val spec = MutableStateFlow(spec)
    val frost = MutableStateFlow(frost)
}

/**
 * Shared, service-wide state every overlay window reads from: module toggles, the live session
 * telemetry, the audio waveform, sampled backdrops, and the callbacks back into the service.
 */
class OverlayEnvironment(
    val audio: AudioPulse,
    val telemetry: StateFlow<SessionTelemetry>,
) {
    val modules = MutableStateFlow(OverlayModules())

    /** Contextual frosted backdrops keyed by [OverlaySpec.key] (API 34+ only). */
    val backdrops = MutableStateFlow<Map<String, Bitmap>>(emptyMap())

    var onPeek: (OverlaySpec) -> Unit = {}
    var onExit: (ExitAction) -> Unit = {}

    private var audioHeld = false

    /** Run the waveform source only while at least one overlay is on screen. */
    @MainThread
    fun setOverlaysVisible(visible: Boolean) {
        if (visible == audioHeld) return
        audioHeld = visible
        if (visible) audio.acquire() else audio.release()
    }
}
