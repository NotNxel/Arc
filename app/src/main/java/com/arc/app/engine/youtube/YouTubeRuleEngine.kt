package com.arc.app.engine.youtube

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.arc.app.core.model.Surface
import com.arc.app.core.model.TargetCatalog
import com.arc.app.engine.Detection
import com.arc.app.engine.NodeQuery
import com.arc.app.engine.TargetAppRuleEngine
import com.arc.app.engine.WindowContext
import com.arc.app.engine.youtube.YouTubeIds as Ids

/**
 * YouTube (`com.google.android.youtube`).
 *
 * Screens it tells apart, in priority order:
 *  - SHORT_VIDEO: the Shorts player (tab or opened from anywhere).
 *  - VIDEO: a watch page (expanded player + its panel). The engine also reads the first
 *    lines of text in the panel (title, channel) so the policy can apply Study-only.
 *  - FEED: Home / Subscriptions (logo toolbar + results list). Covered from the list's top to
 *    the bottom bar, so the search button and navigation stay usable.
 *  - anything else (search, library, channel pages): no surface.
 *
 * Whole-app blocking needs none of this; it is the generic FULL_APP rule.
 */
class YouTubeRuleEngine : TargetAppRuleEngine {

    override val target = TargetCatalog.YOUTUBE

    override fun detect(window: WindowContext): Detection {
        val q = NodeQuery(window.root, target.packageName)
        val safe = window.safeArea

        val bar = Ids.BOTTOM_BAR.firstNotNullOfOrNull(q::first)?.let(q::boundsOf)
        val navTop = bar?.top?.takeIf { it > safe.centerY() && it <= safe.bottom }

        val shorts = q.hasAny(Ids.SHORTS)
        val search = !shorts && Ids.SEARCH.any { id -> q.all(id).any { isWide(q.boundsOf(it), safe) } }
        val watch = !shorts && q.has(Ids.WATCH_PLAYER) && q.has(Ids.WATCH_PANEL)
        val feedList = if (!shorts && !search && !watch && q.has(Ids.HOME_LOGO)) q.first(Ids.FEED_LIST) else null

        val primary: Surface? = when {
            shorts -> Surface.SHORT_VIDEO
            watch -> Surface.VIDEO
            feedList != null -> Surface.FEED
            else -> null
        }
        val bottom = navTop ?: safe.bottom
        val cover: Rect? = when (primary) {
            Surface.SHORT_VIDEO -> Rect(safe.left, safe.top, safe.right, bottom)
            Surface.VIDEO -> Rect(safe)
            Surface.FEED -> Rect(q.boundsOf(feedList!!)).let { list ->
                Rect(safe.left, list.top.coerceIn(safe.top, bottom), safe.right, bottom)
            }
            else -> null
        }
        val aboveNav = navTop != null && primary != Surface.VIDEO
        val watchText = if (watch) q.first(Ids.WATCH_PANEL)?.let(::readPanelText) else null

        return Detection(
            primary = primary,
            primaryCover = cover,
            primaryAboveNav = aboveNav,
            inline = emptyList(),
            contentKeys = emptySet(),
            debugLabel = buildString {
                append("yt primary=").append(primary ?: "-")
                append(" nav=").append(navTop ?: "-")
                if (search) append(" search")
                if (watch) append(" watch='").append(watchText?.take(60) ?: "?").append('\'')
            },
            signature = Ids.PROBE.joinToString("") { if (q.has(it)) "1" else "0" },
            watchText = watchText,
        )
    }

    /** Nothing in YouTube moves with the scroll that ARC covers, so scrolling needs no lookups. */
    override fun track(window: WindowContext, previous: Detection, includeContent: Boolean): Detection = previous

    override fun probe(window: WindowContext): String {
        val q = NodeQuery(window.root, target.packageName)
        return Ids.PROBE.joinToString("") { if (q.has(it)) "1" else "0" }
    }

    /** A search bar sliding away during Back leaves a thin sliver; only a wide one counts. */
    private fun isWide(r: Rect, safe: Rect): Boolean = r.width() * 3 >= safe.width()

    /**
     * The first few text lines of the watch panel in reading order: title, channel, and the
     * metadata right under them. Depth-first, capped, and stopping early so the related-videos
     * list further down is never read.
     */
    private fun readPanelText(panel: AccessibilityNodeInfo): String? {
        val texts = ArrayList<String>(MAX_TEXTS)
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(panel)
        var visited = 0
        while (stack.isNotEmpty() && visited < MAX_NODES && texts.size < MAX_TEXTS) {
            val node = stack.removeLast()
            visited++
            val text = (node.text ?: node.contentDescription)?.toString()?.trim()
            if (!text.isNullOrEmpty() && text.length >= 2 && node.isVisibleToUser) texts += text
            for (i in node.childCount - 1 downTo 0) {
                val child = try {
                    node.getChild(i)
                } catch (_: RuntimeException) {
                    null
                } ?: continue
                stack.addLast(child)
            }
        }
        return texts.takeIf { it.isNotEmpty() }?.joinToString(" · ")?.lowercase()
    }

    private companion object {
        const val MAX_NODES = 140
        const val MAX_TEXTS = 8
    }
}
