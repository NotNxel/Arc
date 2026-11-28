package com.arc.app.overlay

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Keeps an in-feed card glued to its Reel while the feed scrolls.
 *
 * Android throttles TYPE_VIEW_SCROLLED to roughly one event per 100 ms, and each re-measure
 * costs an IPC, so raw samples arrive at ~10 Hz. Drawing the card only at sample time makes it
 * lag visibly behind a fling. Instead, the vertical velocity of each edge is estimated from
 * consecutive samples and the card is extrapolated on every display frame (dead reckoning),
 * with a little overscan on both edges while moving so the media never peeks out.
 *
 * Edges are tracked independently: when a Reel slides under Instagram's top bar its visible
 * top edge is pinned (velocity ~0) while the bottom edge keeps moving.
 */
class RegionTracker(private val predict: Boolean) {

    private val last = Rect()
    private var lastAt = 0L
    private var vTop = 0f    // px per ms
    private var vBottom = 0f

    fun reset(bounds: Rect, now: Long) {
        last.set(bounds)
        lastAt = now
        vTop = 0f
        vBottom = 0f
    }

    fun push(bounds: Rect, now: Long) {
        val dt = now - lastAt
        if (predict && dt in MIN_DT_MS..MAX_DT_MS) {
            val nTop = (bounds.top - last.top).toFloat() / dt
            val nBottom = (bounds.bottom - last.bottom).toFloat() / dt
            vTop += (nTop - vTop) * SMOOTHING
            vBottom += (nBottom - vBottom) * SMOOTHING
        } else {
            vTop = 0f
            vBottom = 0f
        }
        last.set(bounds)
        lastAt = now
    }

    /** Writes the rectangle to draw at [now] into [out]. */
    fun current(now: Long, out: Rect): Rect {
        out.set(last)
        if (!predict) return out
        val age = now - lastAt
        if (age > STALE_MS) return out // no fresh sample: trust the last real measurement
        val horizon = min(age, HORIZON_MS).toFloat()
        out.top = last.top + (vTop * horizon).roundToInt()
        out.bottom = last.bottom + (vBottom * horizon).roundToInt()
        val speed = max(abs(vTop), abs(vBottom))
        val pad = min((speed * OVERSCAN_MS).roundToInt(), MAX_OVERSCAN_PX)
        out.top -= pad
        out.bottom += pad
        if (out.bottom <= out.top) out.bottom = out.top + 1
        return out
    }

    fun isMoving(now: Long): Boolean =
        predict && now - lastAt <= STALE_MS && (abs(vTop) > MOVING_EPS || abs(vBottom) > MOVING_EPS)

    private companion object {
        const val MIN_DT_MS = 8L
        const val MAX_DT_MS = 250L
        const val SMOOTHING = 0.6f
        const val HORIZON_MS = 110L
        const val STALE_MS = 190L
        const val OVERSCAN_MS = 40f
        const val MAX_OVERSCAN_PX = 120
        const val MOVING_EPS = 0.01f
    }
}
