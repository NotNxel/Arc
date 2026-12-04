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
 * In-feed covers, built to stay glued to the Reel while the feed scrolls.
 *
 * v0.2 gave every Reel its own window and moved/resized it through WindowManager at ~10 Hz:
 * each move was a WindowManager relayout, each height change re-laid out the whole card, and the
 * positions arrived in 100 ms steps ("blocky"). Here instead:
 *
 *  - ONE touch-through window spans the feed viewport and never moves while you scroll.
 *  - Each card is a child view the size of the WHOLE Reel (not its visible part), so its
 *    layout never changes while it scrolls. It is moved with View.translationX/Y and trimmed
 *    to the list with View.clipBounds: RenderThread property updates, no layout, no
 *    WindowManager call.
 *  - Positions come from [sample] every display frame (InlinePoller re-reads each Reel's
 *    bounds with a single-node refresh), plus a short velocity lead to cancel the latency.
 *
 * The visible bounds Instagram reports are clipped to its list, so the full Reel rectangle is
 * reconstructed: its full height is learned while it's fully visible (or estimated at 4:5),
 * and the clipped edge tells which side to anchor to.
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
        var fullHeight = 0
        var estimated = true
        var top = 0f          // full (unclipped) top edge, screen px, at [lastAt]
        var lastAt = 0L
        var velocity = 0f     // px per ms
        val clip = Rect()
        val visibleOnScreen = Rect()
    }

    private val density = context.resources.displayMetrics.density
    private val root = FrameLayout(context)
    private val params = overlayParams("ARC inline", touchable = false)
    private var attached = false
    private var calibrated = false
    private val viewport = Rect()
    private var listTop = Int.MIN_VALUE
    private var listBottom = Int.MAX_VALUE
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
            val age = now - card.lastAt
            val fresh = age in 0..STALE_MS
            val lead = if (fresh) min(age + LEAD_MS, MAX_LEAD_MS).toFloat() else 0f
            val y = card.top + card.velocity * lead
            if (fresh && abs(card.velocity) > MOVING_EPS) moving = true

            val clipTop = max(listTop, viewport.top)
            val clipBottom = min(listBottom, viewport.bottom)
            val visTop = max(0, (clipTop - y).roundToInt())
            val visBottom = min(card.fullHeight, (clipBottom - y).roundToInt())
            val view = card.view
            if (card.width <= 0 || visBottom <= visTop) {
                view.visibility = View.INVISIBLE
                card.visibleOnScreen.setEmpty()
                continue
            }
            view.translationX = (card.left - viewport.left).toFloat()
            view.translationY = y - viewport.top
            card.clip.set(0, visTop, card.width, visBottom)
            view.clipBounds = card.clip
            if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
            card.visibleOnScreen.set(card.left, y.roundToInt() + visTop, card.left + card.width, y.roundToInt() + visBottom)
        }
        return moving
    }

    // ---- geometry -----------------------------------------------------------------------------

    private fun sample(card: Card, visible: Rect, at: Long) {
        if (visible.isEmpty) return
        val w = visible.width()
        val h = visible.height()
        card.left = visible.left

        // Which list edges is it touching? (listTop/Bottom are learned from earlier clipping.)
        val touchesTop = visible.top <= max(viewport.top, listTop) + EDGE_SLOP_PX
        val touchesBottom = visible.bottom >= min(viewport.bottom, listBottom) - EDGE_SLOP_PX

        // Full height. Exact once seen clear of both edges; a known exact height only grows;
        // first seen cut off by an edge -> estimate 4:5 until it is fully on screen.
        var fullH = card.fullHeight
        when {
            fullH == 0 -> if (touchesTop || touchesBottom) {
                fullH = max(h, (w * PORTRAIT_GUESS).roundToInt())
                card.estimated = true
            } else {
                fullH = h
                card.estimated = false
            }
            card.estimated && !touchesTop && !touchesBottom -> {
                fullH = h
                card.estimated = false
            }
            h > fullH -> fullH = h
        }
        val clipped = h < fullH - EDGE_PX
        val clippedAtTop = when {
            touchesTop && !touchesBottom -> true
            touchesBottom && !touchesTop -> false
            else -> visible.top - viewport.top < viewport.bottom - visible.bottom
        }
        val fullTop = if (clipped && clippedAtTop) visible.bottom - fullH else visible.top
        if (clipped) {
            // The cut edge is where the list ends: remember it so the card is trimmed there.
            if (clippedAtTop) listTop = visible.top else listBottom = visible.bottom
        }

        if (w != card.width || fullH != card.fullHeight) {
            card.width = w
            card.fullHeight = fullH
            val lp = card.view.layoutParams
            if (lp == null || lp.width != w || lp.height != fullH) {
                card.view.layoutParams = FrameLayout.LayoutParams(w, fullH)
            }
        }

        val dt = at - card.lastAt
        val newTop = fullTop.toFloat()
        card.velocity = if (card.lastAt > 0L && dt in MIN_DT_MS..MAX_DT_MS) {
            val v = (newTop - card.top) / dt
            card.velocity + (v - card.velocity) * SMOOTHING
        } else {
            0f
        }
        card.top = newTop
        card.lastAt = at
    }

    private fun setViewport(r: Rect) {
        if (r == viewport) return
        viewport.set(r)
        listTop = Int.MIN_VALUE
        listBottom = Int.MAX_VALUE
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
            it.width = 0
            it.fullHeight = 0
            it.estimated = true
            it.lastAt = 0L
            it.velocity = 0f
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
        const val EDGE_PX = 2
        const val EDGE_SLOP_PX = 6
        const val PORTRAIT_GUESS = 1.25f // Instagram crops feed Reels to 4:5
        const val MIN_DT_MS = 4L
        const val MAX_DT_MS = 250L
        const val SMOOTHING = 0.55f
        /** Samples are ~1 frame old when drawn; lead by that much. */
        const val LEAD_MS = 12L
        const val MAX_LEAD_MS = 48L
        const val STALE_MS = 140L
        const val MOVING_EPS = 0.02f
        const val DOCK_W_DP = 172
        const val DOCK_H_DP = 84
        const val DOCK_MARGIN_DP = 12
    }
}
