package com.arc.app.engine

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.arc.app.core.model.Surface
import com.arc.app.core.model.TargetApp

/**
 * One implementation per target app. The service owns windows, timers and overlays; an engine
 * only answers "what is on screen right now, and where?" for its app.
 *
 * Called on ARC's single scan thread, never the main thread, so engines may make as many
 * accessibility IPC calls as they need, but should prefer view-id lookups over walking the tree.
 */
interface TargetAppRuleEngine {
    val target: TargetApp

    /** Full classification. Runs on window changes and (debounced) content changes. */
    fun detect(window: WindowContext): Detection

    /**
     * Cheap refresh while the user scrolls: re-measure moving regions, keep the classification.
     * Default is a full [detect].
     */
    fun track(window: WindowContext, previous: Detection): Detection = detect(window)
}

/** The focused window of the target app, as handed to [TargetAppRuleEngine.detect]. */
class WindowContext(
    val root: AccessibilityNodeInfo,
    val windowId: Int,
    /** The app window in screen coordinates. */
    val windowBounds: Rect,
    /** [windowBounds] minus status bar, navigation bar and cutout insets. */
    val safeArea: Rect,
    val density: Float,
) {
    fun dp(value: Int): Int = (value * density).toInt()
}

/**
 * What an engine found.
 *
 * @property primary The full-screen surface the user is on (Reels viewer, Stories, DMs), or null
 *   for ordinary browsing (Home feed, Explore, profiles).
 * @property primaryCover Where to put the card if [primary] is blocked. Engines stop it above the
 *   app's bottom navigation when that is visible, so the user can still tap away.
 * @property primaryAboveNav True when [primaryCover] ends at the app's own bottom navigation.
 * @property inline Short-video media squares inside a scrolling feed (in-feed Reels).
 * @property contentKeys Identities of the posts / Reels currently on screen; the telemetry
 *   module counts a "post" every time a new key appears.
 * @property feedViewport The scrolling area in-feed regions are clipped to (engine-internal,
 *   reused by [TargetAppRuleEngine.track]).
 */
data class Detection(
    val primary: Surface?,
    val primaryCover: Rect?,
    val primaryAboveNav: Boolean,
    val inline: List<InlineRegion>,
    val contentKeys: Set<String>,
    val debugLabel: String,
    val feedViewport: Rect? = null,
) {
    /** Surfaces whose daily timers should run while this detection holds. */
    val activeSurfaces: Set<Surface>
        get() = buildSet {
            add(Surface.FULL_APP)
            primary?.let(::add)
            if (primary == null && inline.isNotEmpty()) add(Surface.SHORT_VIDEO)
        }

    companion object {
        val NOTHING = Detection(null, null, false, emptyList(), emptySet(), "idle")
    }
}

/** A short-video media rectangle inside a feed. [key] is stable while the view stays on screen. */
data class InlineRegion(
    val key: String,
    val surface: Surface,
    val bounds: Rect,
)
