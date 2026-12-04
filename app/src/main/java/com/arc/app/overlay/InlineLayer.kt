package com.arc.app.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.arc.app.ui.card.OverlayWindowContent
import com.arc.app.ui.card.PeekDockContent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * In-feed covers.
 *
 *  - ONE touch-through window spans the feed viewport and never moves while you scroll.
 *  - Each card is a child view with a fixed size (so it never re-lays out while scrolling),
 *    moved with View.translationY and trimmed with View.clipBounds to the Reel's visible part:
 *    RenderThread property updates, no WindowManager relayout.
 *  - Positions come from the normal scroll-driven scans (~10 Hz). Between samples each edge of
 *    the visible rectangle is extrapolated every display frame from its own velocity (an edge
 *    pinned at the list border has ~0 velocity), with a little overscan while moving.
 *
 * Deliberately no per-frame polling of Instagram (it made Instagram itself stutter in v0.3)
 * and no "learned" list edges (one bad sample used to mis-clip every card).
 *
 * Main thread only.
 */
internal class InlineLayer(
    private val context: Context,
    private val wm: WindowManager,
    private val owner: ServiceComposeOwner,
    private val env: OverlayEnvironment,
    private val calibration: () -> Point,
    private val onCalibrated: (Point) -> Unit,
) {
    private inner class Card(var spec: OverlaySpec, frost: FrostMode) {
        val state = OverlayWindowState(spec, frost)
        val view: ComposeView = ComposeView(context).apply {
            owner.attach(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { OverlayWindowContent(state, env) }
        }
        var width = 0
        var left = 0
        var viewHeight = 0
        var top = 0f          // visible top edge, screen px, at [lastAt]
        var bottom = 0f       // visible bottom edge
        var vTop = 0f         // px per ms
        var vBottom = 0f
        var lastAt = 0L
        val clip = Rect()
        val visibleOnScreen = Rect()
    }

    private val density = context.resources.displayMetrics.density
    // The root MUST carry the lifecycle/saved-state owners too: Compose installs its window
    // recomposer on the window's root view and looks the owner up from there. Without this,
    // the first in-feed card crashed the service ("ViewTreeLifecycleOwner not found") in v0.3.
    private val root = FrameLayout(context).also(owner::attach)
    private val params = overlayParams("ARC inline", touchable = false)
    private var attached = false
    private var calibrated = false
    private val viewport = Rect()
    private val cards = LinkedHashMap<String, Card>()
    private val pool = ArrayDeque<Card>()

    private val dockParams = overlayParams("ARC peek", touchable = true).apply {
        width = dp(DOCK_W_DP)
        height = dp(DOCK_H_DP)
    }
    private val dockView: ComposeView by lazy {
        ComposeView(context).apply {
            owner.attach(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { PeekDockContent(onPeek = ::peekMostVisible) }
        }
    }
    private var dockAttached = false

    val keys: Set<String> get() = cards.keys
    val isEmpty: Boolean get() = cards.isEmpty()

    /** Current on-screen rectangles (for contextual frost sampling). */
    fun liveRegions(): Map<String, Rect> = cards.mapValues { Rect(it.value.visibleOnScreen) }

    fun frostOf(key: String): FrostMode? = cards[key]?.state?.frost?.value

    // ---- updates from the policy --------------------------------------------------------------

    fun sync(specs: List<OverlaySpec>, frostFor: (OverlaySpec) -> FrostMode, now: Long) {
        if (specs.isEmpty()) {
            clear()
            return
        }
        specs.firstNotNullOfOrNull { it.viewport }?.let(::setViewport)
        val wanted = specs.associateBy { it.key }
        cards.keys.filter { it !in wanted }.forEach(::remove)
        for (spec in specs) {
            val frost = frostFor(spec)
            val card = cards[spec.key] ?: obtain(spec, frost).also { cards[spec.key] = it }
            card.spec = spec
            card.state.spec.value = spec
            card.state.frost.value = frost
            // A policy re-render can carry bounds older than the per-frame samples: ignore those.
            if (spec.sampledAt >= card.lastAt || card.width == 0) sample(card, spec.bounds, max(spec.sampledAt, 1L))
        }
        attachIfNeeded()
        onFrame(now)
        syncDock()
    }

    /** A fresh per-frame measurement of one Reel's visible bounds. */
    fun sample(key: String, visible: Rect, at: Long) {
        cards[key]?.let { sample(it, visible, at) }
    }

    fun remove(key: String) {
        val card = cards.remove(key) ?: return
        card.view.visibility = View.GONE
        if (pool.size < POOL_SIZE) pool.addLast(card) else root.removeView(card.view)
        if (cards.isEmpty()) syncDock()
    }

    fun clear() {
        cards.keys.toList().forEach(::remove)
        syncDock()
        if (attached) {
            attached = false
            try {
                wm.removeViewImmediate(root)
            } catch (_: RuntimeException) {
            }
        }
    }

    fun recalibrate() {
        if (writeWindowGeometry()) relayout()
        placeDock()
    }

    // ---- per frame ----------------------------------------------------------------------------

    /** Positions every card for this frame. Returns true while anything is still moving. */
    fun onFrame(now: Long): Boolean {
        var moving = false
        for (card in cards.values) {
            val view = card.view
            if (card.width <= 0) {
                view.visibility = View.INVISIBLE
                continue
            }
            val age = now - card.lastAt
            val fresh = age in 0..STALE_MS
            val ext = if (fresh) min(age, HORIZON_MS).toFloat() else 0f
            val speed = max(abs(card.vTop), abs(card.vBottom))
            if (fresh && speed > MOVING_EPS) moving = true
            val pad = if (fresh) min(speed * OVERSCAN_MS, MAX_PAD_PX.toFloat()) else 0f

            val top = card.top + card.vTop * ext - pad
            val bottom = card.bottom + card.vBottom * ext + pad
            val height = (bottom - top).roundToInt().coerceAtMost(card.viewHeight)
            if (height <= 0) {
                view.visibility = View.INVISIBLE
                card.visibleOnScreen.setEmpty()
                continue
            }
            view.translationX = (card.left - viewport.left).toFloat()
            view.translationY = top - viewport.top
            card.clip.set(0, 0, card.width, height)
            view.clipBounds = card.clip
            if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
            card.visibleOnScreen.set(card.left, top.roundToInt(), card.left + card.width, top.roundToInt() + height)
        }
        return moving
    }

    // ---- geometry -----------------------------------------------------------------------------

    private fun sample(card: Card, visible: Rect, at: Long) {
        if (visible.isEmpty) return
        val w = visible.width()
        card.left = visible.left
        // Fixed view size: tall enough for the visible part plus overscan, never shrinking, so
        // scrolling never triggers a layout. Grows only when a taller Reel shows up.
        val needed = max(visible.height(), (w * PORTRAIT_GUESS).roundToInt()) + 2 * MAX_PAD_PX
        if (w != card.width || needed > card.viewHeight) {
            card.width = w
            card.viewHeight = max(card.viewHeight, needed)
            card.view.layoutParams = FrameLayout.LayoutParams(w, card.viewHeight)
        }

        val dt = at - card.lastAt
        val newTop = visible.top.toFloat()
        val newBottom = visible.bottom.toFloat()
        if (card.lastAt > 0L && dt in MIN_DT_MS..MAX_DT_MS) {
            card.vTop += ((newTop - card.top) / dt - card.vTop) * SMOOTHING
            card.vBottom += ((newBottom - card.bottom) / dt - card.vBottom) * SMOOTHING
        } else {
            card.vTop = 0f
            card.vBottom = 0f
        }
        card.top = newTop
        card.bottom = newBottom
        card.lastAt = at
    }

    private fun setViewport(r: Rect) {
        if (r == viewport) return
        viewport.set(r)
        if (writeWindowGeometry()) relayout()
        placeDock()
    }

    private fun writeWindowGeometry(): Boolean {
        val c = calibration()
        val x = viewport.left - c.x
        val y = viewport.top - c.y
        val w = viewport.width().coerceAtLeast(1)
        val h = viewport.height().coerceAtLeast(1)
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
            wm.updateViewLayout(root, params)
        } catch (_: RuntimeException) {
        }
    }

    private fun attachIfNeeded() {
        if (attached || viewport.isEmpty) return
        writeWindowGeometry()
        attached = try {
            wm.addView(root, params)
            true
        } catch (_: RuntimeException) {
            false
        }
        if (attached && !calibrated) measureCalibration()
    }

    private fun measureCalibration() {
        root.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                root.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (!attached) return
                calibrated = true
                val loc = IntArray(2)
                root.getLocationOnScreen(loc)
                val measured = Point(loc[0] - params.x, loc[1] - params.y)
                if (abs(measured.x) < 400 && abs(measured.y) < 400 && measured != calibration()) onCalibrated(measured)
            }
        })
    }

    private fun obtain(spec: OverlaySpec, frost: FrostMode): Card {
        val card = pool.removeFirstOrNull()?.also {
            it.spec = spec
            it.lastAt = 0L
            it.vTop = 0f
            it.vBottom = 0f
        } ?: Card(spec, frost).also { root.addView(it.view, FrameLayout.LayoutParams(1, 1)) }
        card.view.visibility = View.INVISIBLE
        return card
    }

    // ---- hold-to-peek dock --------------------------------------------------------------------

    private fun syncDock() {
        val wanted = cards.isNotEmpty() && env.modules.value.holdToPeek && attached
        if (wanted && !dockAttached) {
            placeDock()
            dockAttached = try {
                wm.addView(dockView, dockParams)
                true
            } catch (_: RuntimeException) {
                false
            }
        } else if (!wanted && dockAttached) {
            dockAttached = false
            try {
                wm.removeViewImmediate(dockView)
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun placeDock() {
        val c = calibration()
        dockParams.x = viewport.centerX() - dockParams.width / 2 - c.x
        dockParams.y = viewport.bottom - dockParams.height - dp(DOCK_MARGIN_DP) - c.y
        if (dockAttached) {
            try {
                wm.updateViewLayout(dockView, dockParams)
            } catch (_: RuntimeException) {
            }
        }
    }

    /** The dock peeks the card that is most on screen. */
    private fun peekMostVisible() {
        val target = cards.values.maxByOrNull { it.visibleOnScreen.width().toLong() * it.visibleOnScreen.height() } ?: return
        env.onPeek(target.spec)
    }

    // ---- helpers ------------------------------------------------------------------------------

    private fun overlayParams(title: String, touchable: Boolean) = WindowManager.LayoutParams(
        1,
        1,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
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

    private fun dp(v: Int) = (v * density).roundToInt()

    private companion object {
        const val POOL_SIZE = 3
        const val PORTRAIT_GUESS = 1.25f // Instagram crops feed Reels to 4:5
        const val MIN_DT_MS = 8L
        const val MAX_DT_MS = 300L
        const val SMOOTHING = 0.6f
        /** How far ahead of the last sample an edge may be extrapolated. */
        const val HORIZON_MS = 120L
        const val STALE_MS = 220L
        /** Extra cover on both edges while moving (speed x this), capped. */
        const val OVERSCAN_MS = 35f
        const val MAX_PAD_PX = 90
        const val MOVING_EPS = 0.02f
        const val DOCK_W_DP = 172
        const val DOCK_H_DP = 84
        const val DOCK_MARGIN_DP = 12
    }
}
