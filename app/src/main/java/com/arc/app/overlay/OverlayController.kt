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
 * Diffs the desired [OverlaySpec]s against what is on screen.
 *
 *  - SURFACE / BADGE specs get one window each (static; resized only when the surface changes).
 *  - INLINE specs all go to the single [InlineLayer], which keeps cards glued to their Reels.
 *
 * Removal is immediate: a Reel that left the viewport loses its card on the same frame.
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
    private val inline = InlineLayer(context, wm, owner, env, { calibration }, ::onCalibrated)
    private val choreographer = Choreographer.getInstance()
    private var frameScheduled = false
    private var keepFramesUntil = 0L
    private var calibration = Point(0, 0)

    /** Called on every display frame while frames are running (the service polls Reels here). */
    var frameListener: ((Long) -> Unit)? = null

    val isShowing: Boolean get() = windows.isNotEmpty() || !inline.isEmpty

    /** True if any visible card actually covers content (anything but the badge). */
    val isCovering: Boolean
        get() = !inline.isEmpty || windows.values.any { it.state.spec.value.kind != OverlayKind.BADGE }

    /** Keys of the cards on screen right now. */
    val visibleKeys: Set<String> get() = windows.keys + inline.keys

    /** Keys of the in-feed cards on screen right now. */
    val inlineKeys: Set<String> get() = inline.keys

    /** Live on-screen rectangles of cards in [filter]'s frost mode, for backdrop sampling. */
    fun liveRegions(filter: (FrostMode) -> Boolean): Map<String, Rect> {
        val out = HashMap<String, Rect>()
        windows.values.filter { filter(it.state.frost.value) }.forEach { out[it.key] = it.currentBounds }
        inline.liveRegions().forEach { (key, rect) ->
            if (!rect.isEmpty && inline.frostOf(key)?.let(filter) == true) out[key] = rect
        }
        return out
    }

    fun render(specs: List<OverlaySpec>) {
        val now = SystemClock.uptimeMillis()
        val (inlineSpecs, windowSpecs) = specs.partition { it.kind == OverlayKind.INLINE }
        val wanted = windowSpecs.associateBy { it.key }

        val iterator = windows.entries.iterator()
        while (iterator.hasNext()) {
            val (key, window) = iterator.next()
            if (key !in wanted) {
                window.dismiss()
                iterator.remove()
            }
        }
        for (spec in windowSpecs) {
            val frost = frostFor(spec)
            val existing = windows[spec.key]
            if (existing != null) {
                existing.update(spec, frost)
            } else {
                val window = OverlayWindow(context, wm, owner, env, { calibration }, ::onCalibrated, spec, frost)
                windows[spec.key] = window
                window.show()
            }
        }
        inline.sync(inlineSpecs, ::frostFor, now)

        env.setOverlaysVisible(isShowing)
        pruneBackdrops()
        if (!inline.isEmpty) scheduleFrame()
    }

    /** Fresh per-frame Reel bounds from the poller. Null = that Reel left the screen. */
    fun inlineSamples(samples: Map<String, Rect?>, at: Long) {
        for ((key, rect) in samples) {
            if (rect == null) inline.remove(key) else inline.sample(key, rect, at)
        }
        if (inline.isEmpty) env.setOverlaysVisible(isShowing)
    }

    /** Keep the frame loop (and so polling) running until [until] (uptime ms). */
    fun keepFramesUntil(until: Long) {
        if (until > keepFramesUntil) keepFramesUntil = until
        if (!inline.isEmpty) scheduleFrame()
    }

    fun clear() {
        windows.values.forEach(OverlayWindow::dismiss)
        windows.clear()
        inline.clear()
        env.setOverlaysVisible(false)
        env.backdrops.value = emptyMap()
    }

    fun destroy() {
        clear()
        if (frameScheduled) choreographer.removeFrameCallback(frameCallback)
        frameScheduled = false
        owner.destroy()
    }

    /** Display geometry changed (rotation, fold): measure the offset again. */
    fun resetCalibration() {
        calibration = Point(0, 0)
        windows.values.forEach(OverlayWindow::recalibrate)
        inline.recalibrate()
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
        inline.recalibrate()
    }

    private fun pruneBackdrops() {
        val current = env.backdrops.value
        if (current.isEmpty()) return
        val live = visibleKeys
        val kept = current.filterKeys(live::contains)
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
        frameListener?.invoke(now)
        val moving = inline.onFrame(now)
        if (!inline.isEmpty && (moving || now < keepFramesUntil)) scheduleFrame()
    }
}
