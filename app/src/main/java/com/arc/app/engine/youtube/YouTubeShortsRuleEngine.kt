package com.arc.app.engine.youtube

import android.graphics.Rect
import com.arc.app.core.model.Surface
import com.arc.app.core.model.TargetCatalog
import com.arc.app.engine.Detection
import com.arc.app.engine.NodeQuery
import com.arc.app.engine.TargetAppRuleEngine
import com.arc.app.engine.WindowContext

/**
 * Skeleton for YouTube Shorts — NOT registered yet. It exists to show that a second target is
 * just data plus one class:
 *
 *  1. add `TargetCatalog.YOUTUBE` to `TargetCatalog.all` (the dashboard picks it up),
 *  2. add `YouTubeShortsRuleEngine()` to `TargetRegistry.engines`.
 *
 * The ids below are the ones open-source blockers use for the Shorts player (YouTube calls
 * Shorts "reel" internally). The in-feed Shorts shelf and the bottom-bar id are unverified:
 * confirm them with `uiautomator dump` before enabling.
 */
class YouTubeShortsRuleEngine : TargetAppRuleEngine {

    override val target = TargetCatalog.YOUTUBE

    override fun detect(window: WindowContext): Detection {
        val q = NodeQuery(window.root, target.packageName)
        val safe = window.safeArea
        val shortsPlayer = q.hasAny(SHORTS_PLAYER)
        val navTop = q.first(BOTTOM_BAR)?.let(q::boundsOf)?.top?.takeIf { it > safe.centerY() }
        val primary = if (shortsPlayer) Surface.SHORT_VIDEO else null
        return Detection(
            primary = primary,
            primaryCover = primary?.let { Rect(safe.left, safe.top, safe.right, navTop ?: safe.bottom) },
            primaryAboveNav = primary != null && navTop != null,
            inline = emptyList(), // TODO: Shorts shelf in the home feed
            contentKeys = emptySet(),
            debugLabel = "shorts=$shortsPlayer nav=${navTop ?: "-"}",
        )
    }

    private companion object {
        val SHORTS_PLAYER = listOf("reel_recycler", "reel_player_page_container")
        const val BOTTOM_BAR = "pivot_bar" // unverified
    }
}
