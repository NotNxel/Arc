package com.arc.app.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.arc.app.ui.card.OverlayWindowContent
import com.arc.app.ui.card.PeekHandleContent
import kotlin.math.abs

/**
 * One TYPE_ACCESSIBILITY_OVERLAY window hosting the ARC card.
 *
 * Coordinates: windows use gravity TOP|START with FLAG_LAYOUT_IN_SCREEN + FLAG_LAYOUT_NO_LIMITS,
 * cutout mode ALWAYS and no inset fitting, so (x, y) should equal the screen coordinates that
 * `AccessibilityNodeInfo.getBoundsInScreen()` reports. Some OEM builds still shift overlay
 * windows; the first window measures the real offset once and [calibration] corrects all of them.
 *
 * INLINE windows are FLAG_NOT_TOUCHABLE so the feed keeps scrolling under a covered Reel. Their
 * hold-to-peek ring therefore lives in a second, small, touchable window ([PeekHandle]).
 */
internal class OverlayWindow(
    private val context: Context,
    private val wm: WindowManager,
    private val owner: ServiceComposeOwner,
    private val env: OverlayEnvironment,
    private val calibration: () -> Point,
    private val onCalibrated: (Point) -> Unit,
    initial: OverlaySpec,
    initialFrost: FrostMode,
) {
    val key: String = initial.key
    val state = OverlayWindowState(initial, initialFrost)

    private val density = context.resources.displayMetrics.density
    private val tracker = RegionTracker(predict = initial.kind == OverlayKind.INLINE)
    private val drawRect = Rect()
    private val params = baseParams("ARC ${initial.kind}").apply { flags = flagsFor(initial, initialFrost) }
    private val view: ComposeView = composeView { OverlayWindowContent(state, env) }
    private var handle: PeekHandle? = null
    private var attached = false

    val currentBounds: Rect get() = Rect(drawRect)

    fun show(now: Long) {
        val spec = state.spec.value
        tracker.reset(spec.bounds, now)
        applyBlurRadius(state.frost.value)
        tracker.current(now, drawRect)
        writeGeometry(drawRect)
        attached = try {
            wm.addView(view, params)
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "addView failed for $key", e)
            false
        }
        if (attached) measureCalibrationOnce()
        syncHandle()
    }

    fun update(spec: OverlaySpec, frost: FrostMode, now: Long) {
        val previous = state.spec.value
        state.spec.value = spec
        state.frost.value = frost
        if (spec.bounds != previous.bounds) tracker.push(spec.bounds, now)
        var dirty = false
        val newFlags = flagsFor(spec, frost)
        if (newFlags != params.flags) {
            params.flags = newFlags
            dirty = true
        }
        dirty = applyBlurRadius(frost) or dirty
        tracker.current(now, drawRect)
        dirty = writeGeometry(drawRect) or dirty
        if (dirty) relayout()
        syncHandle()
    }

    /** Called every display frame while any window is moving. Returns true to keep ticking. */
    fun onFrame(now: Long): Boolean {
        tracker.current(now, drawRect)
        if (writeGeometry(drawRect)) relayout()
        handle?.follow(drawRect)
        return tracker.isMoving(now)
    }

    /** Re-apply the global calibration after it was (re)measured. */
    fun recalibrate() {
        if (writeGeometry(drawRect)) relayout()
        handle?.follow(drawRect)
    }

    fun dismiss() {
        handle?.dismiss()
        handle = null
        if (attached) {
            attached = false
            try {
                wm.removeViewImmediate(view)
            } catch (_: RuntimeException) {
            }
        }
    }

    // ---- geometry -----------------------------------------------------------------------------

    private fun writeGeometry(r: Rect): Boolean {
        val c = calibration()
        val x = r.left - c.x
        val y = r.top - c.y
        val w = r.width().coerceAtLeast(1)
        val h = r.height().coerceAtLeast(1)
        if (params.x == x && params.y == y && params.width == w && params.height == h) return false
        params.x = x
        params.y = y
        params.width = w
        params.height = h
        return true
    }

    private fun relayout() {
        if (!attached) return
        try {
            wm.updateViewLayout(view, params)
        } catch (_: RuntimeException) {
        }
    }

    private fun measureCalibrationOnce() {
        view.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                view.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (!attached) return
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                val measured = Point(loc[0] - params.x, loc[1] - params.y)
                if (abs(measured.x) < MAX_CALIBRATION_PX && abs(measured.y) < MAX_CALIBRATION_PX && measured != calibration()) {
                    onCalibrated(measured)
                }
            }
        })
    }

    // ---- flags --------------------------------------------------------------------------------

    private fun flagsFor(spec: OverlaySpec, frost: FrostMode): Int {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (spec.kind != OverlayKind.SURFACE) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (frost == FrostMode.WINDOW_BLUR) f = f or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        return f
    }

    private fun applyBlurRadius(frost: FrostMode): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val radius = if (frost == FrostMode.WINDOW_BLUR) (BLUR_BEHIND_DP * density).toInt() else 0
        if (params.blurBehindRadius == radius) return false
        params.blurBehindRadius = radius
        return true
    }

    private fun baseParams(title: String) = WindowManager.LayoutParams(
        1,
        1,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        windowAnimations = 0
        setTitle(title)
        if (Build.VERSION.SDK_INT >= 30) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        } else if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun composeView(content: @androidx.compose.runtime.Composable () -> Unit): ComposeView =
        ComposeView(context).apply {
            owner.attach(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent(content)
        }

    // ---- hold-to-peek handle for INLINE cards -------------------------------------------------

    private fun syncHandle() {
        val spec = state.spec.value
        val wanted = attached &&
            spec.kind == OverlayKind.INLINE &&
            env.modules.value.holdToPeek &&
            drawRect.height() >= dp(HANDLE_MIN_REGION_H_DP) &&
            drawRect.width() >= dp(HANDLE_W_DP + 24)
        when {
            wanted && handle == null -> handle = PeekHandle().also { it.show(drawRect) }
            !wanted && handle != null -> {
                handle?.dismiss()
                handle = null
            }
            else -> handle?.follow(drawRect)
        }
    }

    private fun dp(v: Int) = (v * density).toInt()

    private inner class PeekHandle {
        private val p = baseParams("ARC peek").apply {
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            width = dp(HANDLE_W_DP)
            height = dp(HANDLE_H_DP)
        }
        private val v: View = composeView { PeekHandleContent(state, env) }
        private var added = false

        fun show(region: Rect) {
            place(region)
            added = try {
                wm.addView(v, p)
                true
            } catch (_: RuntimeException) {
                false
            }
        }

        fun follow(region: Rect) {
            if (added && place(region)) {
                try {
                    wm.updateViewLayout(v, p)
                } catch (_: RuntimeException) {
                }
            }
        }

        fun dismiss() {
            if (!added) return
            added = false
            try {
                wm.removeViewImmediate(v)
            } catch (_: RuntimeException) {
            }
        }

        private fun place(region: Rect): Boolean {
            val c = calibration()
            val x = region.centerX() - p.width / 2 - c.x
            val y = region.bottom - p.height - dp(HANDLE_MARGIN_DP) - c.y
            if (x == p.x && y == p.y) return false
            p.x = x
            p.y = y
            return true
        }
    }

    private companion object {
        const val TAG = "ARC/Overlay"
        const val MAX_CALIBRATION_PX = 400
        const val BLUR_BEHIND_DP = 28
        const val HANDLE_W_DP = 172
        const val HANDLE_H_DP = 84
        const val HANDLE_MARGIN_DP = 10
        const val HANDLE_MIN_REGION_H_DP = 230
    }
}
