package com.arc.app.service

import com.arc.app.core.model.Surface
import com.arc.app.engine.Detection
import com.arc.app.overlay.OverlayKind
import com.arc.app.overlay.OverlaySpec

/**
 * Overlays the user dismissed with hold-to-peek, and when each comes back.
 *
 *  - In-feed Reel: hidden until that Reel scrolls off screen (its key stops being detected).
 *  - Reels / Stories surface: until the next swipe (a scroll event = the next Reel or the next
 *    person's Story), or until the user leaves the surface.
 *  - DMs / Full app: until the user leaves, capped at [LONG_PEEK_MS] so friction returns.
 *
 * Main thread only. Times are `SystemClock.uptimeMillis()`.
 */
internal class PeekLedger {

    private class Entry(val kind: OverlayKind, val surface: Surface, val grantedAt: Long, var lastSeenAt: Long)

    private val entries = HashMap<String, Entry>()

    fun isPeeked(key: String): Boolean = key in entries

    fun grant(spec: OverlaySpec, now: Long) {
        entries[spec.key] = Entry(spec.kind, spec.surface, now, now)
    }

    /** Expire entries against the latest detection. Returns true if anything changed. */
    fun reconcile(detection: Detection, now: Long): Boolean {
        if (entries.isEmpty()) return false
        val inlineKeys = detection.inline.mapTo(HashSet()) { it.key }
        val sizeBefore = entries.size
        entries.entries.removeAll { (key, e) ->
            when (e.kind) {
                OverlayKind.INLINE -> {
                    if (key in inlineKeys) {
                        e.lastSeenAt = now
                        false
                    } else {
                        now - e.lastSeenAt > INLINE_GRACE_MS
                    }
                }
                OverlayKind.SURFACE -> {
                    val stillThere = e.surface == Surface.FULL_APP || detection.primary == e.surface
                    if (stillThere) e.lastSeenAt = now
                    val left = !stillThere && now - e.lastSeenAt > SURFACE_GRACE_MS
                    val capped = (e.surface == Surface.MESSAGES || e.surface == Surface.FULL_APP) &&
                        now - e.grantedAt > LONG_PEEK_MS
                    left || capped
                }
                OverlayKind.BADGE -> true // never peeked; drop if it ever got here
            }
        }
        return entries.size != sizeBefore
    }

    /** A swipe inside the app: Reels/Stories peeks end with the item they revealed. */
    fun onScroll(now: Long): Boolean {
        if (entries.isEmpty()) return false
        val sizeBefore = entries.size
        entries.values.removeAll { e ->
            e.kind == OverlayKind.SURFACE &&
                (e.surface == Surface.SHORT_VIDEO || e.surface == Surface.STORIES) &&
                now - e.grantedAt > SCROLL_IMMUNITY_MS
        }
        return entries.size != sizeBefore
    }

    fun clear() = entries.clear()

    private companion object {
        const val INLINE_GRACE_MS = 350L
        const val SURFACE_GRACE_MS = 600L
        const val SCROLL_IMMUNITY_MS = 700L
        const val LONG_PEEK_MS = 2 * 60_000L
    }
}
