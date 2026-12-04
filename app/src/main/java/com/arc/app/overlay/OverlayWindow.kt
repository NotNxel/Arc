package com.arc.app.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.arc.app.ui.card.OverlayWindowContent
import kotlin.math.abs

/**
 * One TYPE_ACCESSIBILITY_OVERLAY window hosting a SURFACE card (or the emergency BADGE).
 * In-feed cards don't use this; see [InlineLayer].
 *
 * Coordinates: gravity TOP|START with FLAG_LAYOUT_IN_SCREEN + FLAG_LAYOUT_NO_LIMITS, cutout
 * mode ALWAYS and no inset fitting, so (x, y) should equal the screen coordinates that
 * `AccessibilityNodeInfo.getBoundsInScreen()` reports. Some OEM builds still shift overlay
 * windows; the first window measures the real offset once and [calibration] corrects all.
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
    private val bounds = Rect(initial.bounds)
    private val params = baseParams().apply { flags = flagsFor(initial, initialFrost) }
    private val view: ComposeView = ComposeView(context).apply {
        owner.attach(this)
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent { OverlayWindowContent(state, env) }
    }
    private var attached = false

    val currentBounds: Rect get() = Rect(bounds)

    fun show() {
        applyBlurRadius(state.frost.value)
        writeGeometry()
        attached = try {
            wm.addView(view, params)
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "addView failed for $key", e)
            false
        }
        if (attached) measureCalibrationOnce()
    }

    fun update(spec: OverlaySpec, frost: FrostMode) {
        state.spec.value = spec
        state.frost.value = frost
        var dirty = false
        val newFlags = flagsFor(spec, frost)
        if (newFlags != params.flags) {
            params.flags = newFlags
            dirty = true
        }
        dirty = applyBlurRadius(frost) or dirty
        if (spec.bounds != bounds) {
            bounds.set(spec.bounds)
        }
        dirty = writeGeometry() or dirty
        if (dirty) relayout()
    }

    fun recalibrate() {
        if (writeGeometry()) relayout()
    }

    fun dismiss() {
        if (!attached) return
        attached = false
        try {
            wm.removeViewImmediate(view)
        } catch (_: RuntimeException) {
        }
    }

    private fun writeGeometry(): Boolean {
        val c = calibration()
        val x = bounds.left - c.x
        val y = bounds.top - c.y
        val w = bounds.width().coerceAtLeast(1)
        val h = bounds.height().coerceAtLeast(1)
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

    private fun baseParams() = WindowManager.LayoutParams(
        1,
        1,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        windowAnimations = 0
        setTitle("ARC $key")
        if (Build.VERSION.SDK_INT >= 30) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        } else if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private companion object {
        const val TAG = "ARC/Overlay"
        const val MAX_CALIBRATION_PX = 400
        const val BLUR_BEHIND_DP = 28
    }
}
