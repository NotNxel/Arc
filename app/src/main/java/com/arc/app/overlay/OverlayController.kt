package com.arc.app.overlay

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.WindowManager
import androidx.annotation.MainThread

/**
 * Diffs the desired [OverlaySpec]s against the windows on screen: adds, updates in place, or
 * removes (immediately — a Reel that left the viewport loses its card on the same frame).
 * Main thread only.
 */
@MainThread
class OverlayController(
    private val context: Context,
    private val wm: WindowManager,
    private val env: OverlayEnvironment,
) {
    private val owner = ServiceComposeOwner().apply { start() }
    private val windows = LinkedHashMap<String, OverlayWindow>()
    private val choreographer = Choreographer.getInstance()
    private var frameScheduled = false
    private var calibration = Point(0, 0)

    val isShowing: Boolean get() = windows.isNotEmpty()

    /** True if any visible window actually covers content (anything but the badge). */
    val isCovering: Boolean get() = windows.values.any { it.state.spec.value.kind != OverlayKind.BADGE }

    /** Keys of the windows on screen right now. */
    val visibleKeys: Set<String> get() = windows.keys.toSet()

    /** Specs currently on screen with their live (tracked) bounds, for backdrop sampling. */
    fun liveRegions(filter: (FrostMode) -> Boolean): Map<String, Rect> =
        windows.values.filter { filter(it.state.frost.value) }.associate { it.key to it.currentBounds }

    fun render(specs: List<OverlaySpec>) {
        val now = SystemClock.uptimeMillis()
        val wanted = specs.associateBy { it.key }

        val iterator = windows.entries.iterator()
        while (iterator.hasNext()) {
            val (key, window) = iterator.next()
            if (key !in wanted) {
                window.dismiss()
                iterator.remove()
            }
        }
        for (spec in specs) {
            val frost = frostFor(spec)
            val existing = windows[spec.key]
            if (existing != null) {
                existing.update(spec, frost, now)
            } else {
                val window = OverlayWindow(
                    context = context,
                    wm = wm,
                    owner = owner,
                    env = env,
                    calibration = { calibration },
                    onCalibrated = ::onCalibrated,
                    initial = spec,
                    initialFrost = frost,
                )
                windows[spec.key] = window
                window.show(now)
            }
        }
        env.setOverlaysVisible(windows.isNotEmpty())
        if (windows.isNotEmpty()) scheduleFrame()
        pruneBackdrops()
    }

    fun clear() {
        windows.values.forEach(OverlayWindow::dismiss)
        windows.clear()
        env.setOverlaysVisible(false)
        env.backdrops.value = emptyMap()
    }

    fun destroy() {
        clear()
        if (frameScheduled) choreographer.removeFrameCallback(frameCallback)
        frameScheduled = false
        owner.destroy()
    }

    /** Display geometry changed (rotation, fold): measure the offset again on the next window. */
    fun resetCalibration() {
        calibration = Point(0, 0)
        windows.values.forEach(OverlayWindow::recalibrate)
    }

    private fun frostFor(spec: OverlaySpec): FrostMode {
        if (spec.kind == OverlayKind.BADGE || !env.modules.value.frostedGlass) return FrostMode.SOLID
        if (spec.fullBleed && Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled) return FrostMode.WINDOW_BLUR
        if (Build.VERSION.SDK_INT >= 34) return FrostMode.CONTEXT
        return FrostMode.SYNTHETIC
    }

    private fun onCalibrated(offset: Point) {
        calibration = offset
        windows.values.forEach(OverlayWindow::recalibrate)
    }

    private fun pruneBackdrops() {
        val current = env.backdrops.value
        if (current.isEmpty()) return
        val kept = current.filterKeys(windows::containsKey)
        if (kept.size != current.size) env.backdrops.value = kept
    }

    private fun scheduleFrame() {
        if (frameScheduled) return
        frameScheduled = true
        choreographer.postFrameCallback(frameCallback)
    }

    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        val now = SystemClock.uptimeMillis()
        var moving = false
        for (window in windows.values) moving = window.onFrame(now) or moving
        if (moving) scheduleFrame()
    }
}
