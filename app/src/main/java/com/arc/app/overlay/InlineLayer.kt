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
import com.arc.app.ui.card.PeekHandleContent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Extra slab drawn above and below an in-feed card, revealed only while it moves. */
const val INLINE_BLEED_DP = 28

/**
 * In-feed covers that move 1:1 with their Reel.
 *
 *  - ONE touch-through window spans the feed viewport and never moves while you scroll.
 *  - Each card is a child view exactly the Reel's size (plus [INLINE_BLEED_DP] of slab above
 *    and below), moved with View.translationY and trimmed with View.clipBounds: RenderThread
 *    property updates only, no WindowManager relayout, no re-layout of the card.
 *  - The card sits at the Reel's *real* top edge, even when part of the Reel is already under
 *    Instagram's top bar, so it slides off-screen together with the Reel instead of parking at
 *    the edge. Instagram only reports the visible part, so the cut side is worked out from
 *    which edge stays still between samples (the cut edge is pinned to the list border, the
 *    other one moves with the content).
 *  - Samples come from the scroll-driven scans (~10 Hz). Between them the Reel's position is
 *    extrapolated every display frame from its velocity; when a new sample disagrees with what
 *    is on screen, the difference is blended out over [CORRECTION_MS] instead of jumping.
 *    While moving, a little bleed slab extends both edges.
 *  - Hold-to-peek: when the feed is still, a small touchable ring window sits on each card;
 *    it is removed the moment the feed moves (so it never trails behind a card).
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
    private enum class Cut { UNKNOWN, NONE, TOP, BOTTOM }

    private inner class Card(var spec: OverlaySpec, frost: FrostMode) {
        val state = OverlayWindowState(spec, frost)
        val view: ComposeView = ComposeView(context).apply {
            owner.attach(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { OverlayWindowContent(state, env) }
        }
        var width = 0
        var left = 0
        var fullHeight = 0      // the Reel's full height (exact once seen uncut)
        var exact = false
        var cut = Cut.UNKNOWN
        var listTop: Int? = null    // this card's cut edges (where Instagram's list ends)
        var listBottom: Int? = null

        var visTop = 0          // last sample's visible edges
        var visBottom = 0
        var fullTop = 0f        // Reel's real top at [lastAt]
        var velocity = 0f       // px per ms
        var lastAt = 0L
        var correction = 0f     // shown - truth at the last sample, blended out
        var shownTop = Float.NaN
        val clip = Rect()
        val visibleOnScreen = Rect()
        var handle: Handle? = null
    }

    /** The touchable hold-to-peek ring for one card, placed only while the feed is still. */
    private inner class Handle(val card: Card) {
        val params = overlayParams("ARC peek", touchable = true).apply {
            width = dp(HANDLE_W_DP)
            height = dp(HANDLE_H_DP)
        }
        val view: ComposeView = ComposeView(context).apply {
            owner.attach(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { PeekHandleContent(onPeek = { env.onPeek(card.spec) }) }
        }
        var added = false
        val at = Rect()

        fun place(region: Rect) {
            at.set(region)
            val c = calibration()
            params.x = region.centerX() - params.width / 2 - c.x
            params.y = region.bottom - params.height - dp(HANDLE_MARGIN_DP) - c.y
            try {
                if (added) {
                    wm.updateViewLayout(view, params)
                } else {
                    wm.addView(view, params)
                    added = true
                }
            } catch (_: RuntimeException) {
            }
        }

        fun remove() {
            if (!added) return
            added = false
            try {
                wm.removeViewImmediate(view)
            } catch (_: RuntimeException) {
            }
        }
    }

    private val density = context.resources.displayMetrics.density
    private val bleed = (INLINE_BLEED_DP * density).roundToInt()

    // The root MUST carry the lifecycle/saved-state owners too: Compose installs its window
    // recomposer on the window's root view and looks the owner up from there (v0.3 crashed).
    private val root = FrameLayout(context).also(owner::attach)
    private val params = overlayParams("ARC inline", touchable = false)
    private var attached = false
    private var calibrated = false
    private val viewport = Rect()
    private val cards = LinkedHashMap<String, Card>()
    private val pool = ArrayDeque<Card>()
    private var lastMovingAt = 0L
    private var lastScrollAt = 0L
    // Everything in the list moves together: a card seen for the first time mid-fling
    // starts with the list's speed instead of standing still for a sample.
    private var listVelocity = 0f
    private var listVelocityAt = 0L

    val keys: Set<String> get() = cards.keys
    val isEmpty: Boolean get() = cards.isEmpty()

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
            // Policy re-renders can carry bounds older than the last sample: ignore those.
            if (spec.sampledAt > card.lastAt || card.width == 0) sample(card, spec.bounds, max(spec.sampledAt, 1L), now)
        }
        attachIfNeeded()
        onFrame(now)
    }

    fun remove(key: String) {
        val card = cards.remove(key) ?: return
        card.handle?.remove()
        card.view.visibility = View.GONE
        if (pool.size < POOL_SIZE) pool.addLast(card) else root.removeView(card.view)
    }

    fun clear() {
        cards.keys.toList().forEach(::remove)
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
    }

    /** The feed just scrolled: take the peek rings away right now, before the next sample. */
    fun noteScroll(now: Long) {
        lastMovingAt = now
        lastScrollAt = now
        if (cards.values.any { it.handle?.added == true }) syncHandles(still = false)
    }

    // ---- per frame ----------------------------------------------------------------------------

    /** Positions every card for this frame. Returns true while frames should keep coming. */
    fun onFrame(now: Long): Boolean {
        var moving = false
        var animating = false
        for (card in cards.values) {
            val view = card.view
            if (card.width <= 0 || card.fullHeight <= 0) {
                view.visibility = View.INVISIBLE
                continue
            }
            val age = (now - card.lastAt).coerceAtLeast(0L)
            // Extrapolate only while Instagram is still reporting scrolling (events arrive at
            // ~10 Hz); once they stop, the card holds where it is and the settle scan's sample
            // blends it onto the Reel's final position. No snap-back to a stale sample.
            val tail = (lastScrollAt + SCROLL_TAIL_MS - card.lastAt).coerceAtLeast(0L)
            val ext = min(min(age, HORIZON_MS), tail).toFloat()
            val blend = if (age < CORRECTION_MS) 1f - age.toFloat() / CORRECTION_MS else 0f
            val top = card.fullTop + card.velocity * ext + card.correction * blend
            card.shownTop = top
            val speed = abs(card.velocity)
            if (speed > MOVING_EPS && age < STALE_MS) moving = true
            if (blend > 0f && card.correction != 0f) animating = true

            // While moving (and until a sample says it stopped), extend both edges by a
            // speed-dependent bleed so neither a lagging nor an overshooting estimate exposes
            // the Reel; never past the list's cut edges.
            // Just after a scroll starts the speed is not known yet: use the whole bleed.
            val unknownStart = speed <= MOVING_EPS && now - lastScrollAt < START_GUARD_MS
            val pad = when {
                unknownStart -> bleed.toFloat()
                age < SETTLE_WAIT_MS -> min(speed * OVERSCAN_MS, bleed.toFloat())
                else -> 0f
            }
            var clipTop = top - pad
            var clipBottom = top + card.fullHeight + pad
            clipTop = max(clipTop, (card.listTop ?: viewport.top).toFloat())
            clipBottom = min(clipBottom, (card.listBottom ?: viewport.bottom).toFloat())

            val viewTop = top - bleed
            val maxRel = card.fullHeight + 2 * bleed
            val relTop = (clipTop - viewTop).roundToInt().coerceIn(0, maxRel)
            val relBottom = (clipBottom - viewTop).roundToInt().coerceIn(0, maxRel)
            if (relBottom <= relTop) {
                view.visibility = View.INVISIBLE
                card.visibleOnScreen.setEmpty()
                continue
            }
            view.translationX = (card.left - viewport.left).toFloat()
            view.translationY = viewTop - viewport.top
            card.clip.set(0, relTop, card.width, relBottom)
            view.clipBounds = card.clip
            if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
            card.visibleOnScreen.set(card.left, clipTop.roundToInt(), card.left + card.width, clipBottom.roundToInt())
        }
        if (moving) lastMovingAt = now
        val still = !moving && now - lastMovingAt >= HANDLE_IDLE_MS
        syncHandles(still)
        // Keep ticking through corrections, and until the ring has had its chance to appear.
        return moving || animating || (cards.isNotEmpty() && !still)
    }

    // ---- geometry -----------------------------------------------------------------------------

    private fun sample(card: Card, visible: Rect, at: Long, now: Long) {
        if (visible.isEmpty) return
        val w = visible.width()
        val h = visible.height()
        card.left = visible.left

        // Which side is cut? The cut edge is pinned to the list border; the other one moves.
        val dt = at - card.lastAt
        val had = card.lastAt > 0L && dt in MIN_DT_MS..MAX_DT_MS
        val dTop = visible.top - card.visTop
        val dBottom = visible.bottom - card.visBottom
        val topStill = abs(dTop) <= STILL_PX
        val bottomStill = abs(dBottom) <= STILL_PX
        if (had) {
            card.cut = when {
                topStill && bottomStill -> card.cut // not moving: keep what we knew
                abs(dTop - dBottom) <= STILL_PX -> Cut.NONE
                topStill -> Cut.TOP
                bottomStill -> Cut.BOTTOM
                else -> card.cut
            }
        }

        // Full height: exact when seen uncut, otherwise the largest seen or a 4:5 guess.
        when {
            card.cut == Cut.NONE -> {
                card.fullHeight = h
                card.exact = true
            }
            !card.exact -> card.fullHeight = max(card.fullHeight, max(h, (w * PORTRAIT_GUESS).roundToInt()))
            h > card.fullHeight -> card.fullHeight = h
        }
        val cutSide = when (card.cut) {
            Cut.UNKNOWN -> when {
                h >= card.fullHeight - STILL_PX -> Cut.NONE
                visible.top - viewport.top < viewport.bottom - visible.bottom -> Cut.TOP
                else -> Cut.BOTTOM
            }
            else -> card.cut
        }
        val newTop = (if (cutSide == Cut.TOP) visible.bottom - card.fullHeight else visible.top).toFloat()
        card.listTop = if (cutSide == Cut.TOP) visible.top else null
        card.listBottom = if (cutSide == Cut.BOTTOM) visible.bottom else null

        // Velocity of the content = the movement of whichever edge is not pinned.
        val scrolling = at - lastScrollAt <= SCROLL_QUIET_MS
        card.velocity = when {
            !scrolling -> 0f // the settle scan: the list has stopped
            had && topStill && bottomStill -> 0f
            had -> {
                val moved = when (cutSide) {
                    Cut.TOP -> dBottom.toFloat()
                    Cut.BOTTOM -> dTop.toFloat()
                    else -> (dTop + dBottom) / 2f
                }
                val raw = moved / dt
                // The first estimate after rest is taken as is: smoothing from 0 would lag.
                if (card.velocity == 0f) raw else card.velocity + (raw - card.velocity) * SMOOTHING
            }
            at - listVelocityAt <= STALE_MS -> listVelocity
            else -> 0f
        }
        if (had && scrolling) {
            listVelocity = card.velocity
            listVelocityAt = at
        }
        // ...and a smooth correction from what is on screen to the new truth.
        val shown = card.shownTop
        val behind = (now - at).coerceAtLeast(0L).toFloat()
        val truthNow = newTop + card.velocity * behind
        card.correction = if (shown.isNaN() || abs(shown - truthNow) > SNAP_PX) 0f else shown - truthNow
        card.fullTop = newTop
        card.visTop = visible.top
        card.visBottom = visible.bottom
        card.lastAt = at

        card.width = w
        val viewH = card.fullHeight + 2 * bleed
        val lp = card.view.layoutParams
        if (lp == null || lp.width != w || lp.height != viewH) {
            card.view.layoutParams = FrameLayout.LayoutParams(w, viewH)
        }
    }

    // ---- hold-to-peek rings -------------------------------------------------------------------

    private fun syncHandles(still: Boolean) {
        val enabled = env.modules.value.holdToPeek
        for (card in cards.values) {
            val region = card.visibleOnScreen
            val wanted = enabled && still && attached &&
                region.height() >= dp(HANDLE_MIN_VISIBLE_DP) && region.width() >= dp(HANDLE_W_DP)
            if (wanted) {
                val handle = card.handle ?: Handle(card).also { card.handle = it }
                if (!handle.added || abs(handle.at.bottom - region.bottom) > 2 || abs(handle.at.left - region.left) > 2) {
                    handle.place(region)
                }
            } else {
                card.handle?.remove()
            }
        }
    }

    // ---- window -------------------------------------------------------------------------------

    private fun setViewport(r: Rect) {
        if (r == viewport) return
        viewport.set(r)
        if (writeWindowGeometry()) relayout()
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
            it.exact = false
            it.cut = Cut.UNKNOWN
            it.listTop = null
            it.listBottom = null
            it.lastAt = 0L
            it.velocity = 0f
            it.correction = 0f
            it.shownTop = Float.NaN
        } ?: Card(spec, frost).also { root.addView(it.view, FrameLayout.LayoutParams(1, 1)) }
        card.view.visibility = View.INVISIBLE
        return card
    }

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
        const val STILL_PX = 3
        const val MIN_DT_MS = 8L
        const val MAX_DT_MS = 300L
        const val SMOOTHING = 0.75f
        /** How far ahead of the last sample the position may be extrapolated. */
        const val HORIZON_MS = 130L
        const val STALE_MS = 220L
        /** Content keeps moving for about one event interval after the last scroll event. */
        const val SCROLL_TAIL_MS = 110L
        /** A sample taken this long after the last scroll event means the list has stopped. */
        const val SCROLL_QUIET_MS = 200L
        /** Keep the moving bleed this long after a sample while waiting for the settle scan. */
        const val SETTLE_WAIT_MS = 600L
        /** After a scroll event with no speed known yet, bleed fully for this long. */
        const val START_GUARD_MS = 150L
        /** A new sample's disagreement with the screen is blended out over this long. */
        const val CORRECTION_MS = 90L
        /** Disagreements larger than this snap instead of blending (a different Reel, a jump). */
        const val SNAP_PX = 160f
        /** Bleed shown while moving = speed x this, capped at the bleed size. */
        const val OVERSCAN_MS = 30f
        const val MOVING_EPS = 0.02f
        const val HANDLE_W_DP = 172
        const val HANDLE_H_DP = 84
        const val HANDLE_MARGIN_DP = 8
        const val HANDLE_MIN_VISIBLE_DP = 230
        /** The ring appears once the feed has been still this long. */
        const val HANDLE_IDLE_MS = 220L
    }
}
