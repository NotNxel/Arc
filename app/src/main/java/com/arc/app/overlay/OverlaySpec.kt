package com.arc.app.overlay

import android.graphics.Rect
import com.arc.app.core.model.Surface

enum class OverlayKind {
    /** Covers a whole surface (Reels viewer, Stories, DMs, full app). Consumes touches. */
    SURFACE,

    /** Pinned over one in-feed media square. Touches pass through so the feed still scrolls. */
    INLINE,

    /** Small top pill while an emergency pass runs ("EMERGENCY // 04:59"). Touch-through. */
    BADGE,
}

enum class ExitAction { NONE, BACK, HOME }

/** How the card surface renders when the Frosted module is on. Chosen per window. */
enum class FrostMode {
    /** Module off: solid matte charcoal slab. */
    SOLID,

    /** API 31+, full-bleed window: real-time `FLAG_BLUR_BEHIND` of the app underneath. */
    WINDOW_BLUR,

    /** API 34+: a blurred crop of the app window sampled via takeScreenshotOfWindow. */
    CONTEXT,

    /** Everything else: RenderEffect-blurred procedural light field. */
    SYNTHETIC,
}

/**
 * One overlay window to show. Immutable value: [bounds] must not be mutated after creation.
 */
data class OverlaySpec(
    val key: String,
    val kind: OverlayKind,
    val surface: Surface,
    val bounds: Rect,
    val title: String,
    val reason: String,
    val exit: ExitAction,
    /** Covers the whole app window (no app navigation left visible). */
    val fullBleed: Boolean,
    /** Accessibility window id of the target app window underneath. */
    val windowId: Int,
    /** INLINE only: the scrolling area the card lives in (the inline layer's window). */
    val viewport: Rect? = null,
    /** `SystemClock.uptimeMillis()` when [bounds] were measured; older samples never win. */
    val sampledAt: Long = 0L,
)
