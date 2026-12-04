package com.arc.app.engine.instagram

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.arc.app.core.model.Surface
import com.arc.app.core.model.TargetCatalog
import com.arc.app.engine.Detection
import com.arc.app.engine.InlineRegion
import com.arc.app.engine.NodeQuery
import com.arc.app.engine.TargetAppRuleEngine
import com.arc.app.engine.WindowContext
import com.arc.app.engine.instagram.InstagramIds as Ids

/**
 * Instagram (`com.instagram.android`).
 *
 * Everything runs inside one activity window, so surfaces are told apart by which resource ids
 * are visible together, not by activity name. Two consequences shape the rules below:
 *
 *  1. Full-screen fragments (Stories, a Reel opened from the feed or a chat, a DM thread) are
 *     drawn *over* the feed, and Android does not report occlusion, so feed nodes can still look
 *     visible. Hence a strict priority order, and in-feed Reels are only considered when no
 *     full-screen surface matched.
 *  2. The bottom tab bar can likewise linger underneath a full-screen fragment. The card is
 *     only stopped above the tab bar when the surface *is* a tab (Reels tab, DM inbox tab).
 *
 * Cost matters: every lookup is an IPC that runs on Instagram's UI thread, so a full [detect]
 * runs rarely, [probe] (4 lookups) on content changes and [track] (1 lookup) while scrolling.
 */
class InstagramRuleEngine : TargetAppRuleEngine {

    override val target = TargetCatalog.INSTAGRAM

    override fun detect(window: WindowContext): Detection {
        val q = NodeQuery(window.root, target.packageName)
        val safe = window.safeArea

        // 1. Bottom navigation ------------------------------------------------------------------
        val tabBar = q.first(Ids.TAB_BAR)?.let(q::boundsOf)
        val navTop = tabBar?.top?.takeIf { it > safe.centerY() && it <= safe.bottom }
        // Cheap pass first (isSelected is a local field); only then look at children (IPC).
        val selectedTab = Ids.TABS.firstOrNull { id -> q.all(id).any { it.isSelected } }
            ?: Ids.TABS.firstOrNull { id -> q.all(id).any(q::isSelectedish) }
            ?: if (Ids.TABS.none(q::has)) selectedTabByLabel(q, safe) else null

        // 2. Full-screen surfaces, highest priority first ----------------------------------------
        val stories = isStoriesViewer(q)
        val clipsShell = !stories && q.hasAny(Ids.CLIPS_SHELL)
        val sharedReel = clipsShell &&
            q.hasAny(Ids.DM_REEL_PLAYER_MARKERS) && !q.has(Ids.SUGGESTED_TITLE)
        val reelsTab = selectedTab == Ids.TAB_REELS
        val dmThread = !stories && !clipsShell && (q.hasAny(Ids.DM_THREAD) || composerHintMatches(q))
        val dmInbox = !stories && !clipsShell && (selectedTab == Ids.TAB_DIRECT || q.hasAny(Ids.DM_INBOX))

        val primary: Surface? = when {
            stories -> Surface.STORIES
            clipsShell || reelsTab -> Surface.SHORT_VIDEO
            dmThread || dmInbox -> Surface.MESSAGES
            else -> null
        }

        val anchoredAboveNav = navTop != null && when (primary) {
            Surface.SHORT_VIDEO -> reelsTab && !sharedReel
            Surface.MESSAGES -> selectedTab == Ids.TAB_DIRECT && !dmThread
            else -> false
        }
        val cover = primary?.let {
            Rect(safe.left, safe.top, safe.right, if (anchoredAboveNav) navTop!! else safe.bottom)
        }

        // 3. In-feed Reels ------------------------------------------------------------------------
        val viewport = Rect(safe.left, safe.top, safe.right, navTop ?: safe.bottom)
        val mediaIds = if (primary == null) Ids.FEED_REEL_MEDIA.filter(q::has) else emptyList()
        val inline = if (primary == null) inlineReels(q, window, viewport, mediaIds) else emptyList()

        return Detection(
            primary = primary,
            primaryCover = cover,
            primaryAboveNav = anchoredAboveNav,
            inline = inline,
            contentKeys = contentKeys(q, primary),
            debugLabel = buildString {
                append("primary=").append(primary ?: "-")
                append(" tab=").append(selectedTab ?: "-")
                append(" nav=").append(navTop ?: "-")
                if (stories) append(" stories")
                if (clipsShell) append(" clips")
                if (sharedReel) append(" fromChat")
                if (dmThread) append(" dmThread")
                if (dmInbox) append(" dmInbox")
                append(" inline=").append(inline.size)
            },
            sharedInMessages = sharedReel,
            signature = signatureOf(q),
            feedViewport = viewport,
            trackIds = mediaIds,
        )
    }

    /** While scrolling, only the moving pieces are re-measured. */
    override fun track(window: WindowContext, previous: Detection, includeContent: Boolean): Detection {
        val viewport = previous.feedViewport ?: return detect(window)
        val q = NodeQuery(window.root, target.packageName)
        return when (previous.primary) {
            null -> {
                val ids = previous.trackIds.ifEmpty { listOf(Ids.FEED_REEL_MEDIA.first()) }
                previous.copy(
                    inline = inlineReels(q, window, viewport, ids),
                    contentKeys = if (includeContent) contentKeys(q, null) else previous.contentKeys,
                )
            }
            Surface.SHORT_VIDEO ->
                if (includeContent) previous.copy(contentKeys = contentKeys(q, Surface.SHORT_VIDEO)) else previous
            else -> previous
        }
    }

    override fun probe(window: WindowContext): String = signatureOf(NodeQuery(window.root, target.packageName))

    // ---- rules --------------------------------------------------------------------------------

    private fun signatureOf(q: NodeQuery): String =
        Ids.PROBE.joinToString(separator = "") { if (q.has(it)) "1" else "0" }

    private fun isStoriesViewer(q: NodeQuery): Boolean =
        q.hasAny(Ids.STORY_VIEWER_ROOTS) ||
            (q.has(Ids.STORY_PROGRESS) && q.hasAny(Ids.STORY_PROGRESS_COMPANIONS)) ||
            (q.has(Ids.STORY_TOOLBAR) && q.has(Ids.STORY_MEDIA))

    /** Locale-dependent fallback if Instagram renames every tab id at once. */
    private fun selectedTabByLabel(q: NodeQuery, safe: Rect): String? {
        val bottomBand = safe.bottom - safe.height() / 6
        fun selected(labels: List<String>) = labels.any { label ->
            q.byText(label).any { node ->
                node.contentDescription?.toString().equals(label, ignoreCase = true) &&
                    q.boundsOf(node).top >= bottomBand && q.isSelectedish(node)
            }
        }
        return when {
            selected(Ids.REELS_TAB_LABELS) -> Ids.TAB_REELS
            selected(Ids.DIRECT_TAB_LABELS) -> Ids.TAB_DIRECT
            else -> null
        }
    }

    /** The DM composer is often focused; its hint reads "Message…" in English builds. */
    private fun composerHintMatches(q: NodeQuery): Boolean {
        val focused = q.focusedInput() ?: return false
        if (focused.packageName?.toString() != target.packageName) return false
        if (focused.className?.toString()?.endsWith("EditText") != true) return false
        val hint = focused.hintText?.toString() ?: return false
        return Ids.DM_COMPOSER_HINTS.any { hint.startsWith(it, ignoreCase = true) }
    }

    /**
     * Reel media squares in the feed, clipped to the visible feed viewport. `video_states`
     * usually sits inside `video_container`; nested duplicates are dropped by keeping only the
     * outermost rectangle.
     */
    private fun inlineReels(q: NodeQuery, window: WindowContext, viewport: Rect, ids: List<String>): List<InlineRegion> {
        if (ids.isEmpty()) return emptyList()
        val minSide = window.dp(MIN_INLINE_DP)
        val candidates = ArrayList<Pair<AccessibilityNodeInfo, Rect>>()
        for (id in ids) {
            for (node in q.all(id)) {
                val r = Rect(q.boundsOf(node))
                if (!r.intersect(viewport)) continue
                if (r.width() < minSide || r.height() < minSide / 2) continue
                candidates += node to r
            }
        }
        candidates.sortByDescending { (_, r) -> r.width().toLong() * r.height() }
        val kept = ArrayList<InlineRegion>(candidates.size)
        for ((node, r) in candidates) {
            if (kept.any { it.bounds.contains(r) }) continue
            kept += InlineRegion(
                key = "ig:${window.windowId}:${node.hashCode()}",
                surface = Surface.SHORT_VIDEO,
                bounds = r,
                node = node,
            )
        }
        return kept
    }

    private fun contentKeys(q: NodeQuery, primary: Surface?): Set<String> = when (primary) {
        null -> q.all(Ids.FEED_POST_HEADER).mapTo(HashSet()) { "post:${it.hashCode()}" }
        Surface.SHORT_VIDEO ->
            (q.all(Ids.CLIPS_MEDIA) + q.all(Ids.CLIPS_SINGLE_MEDIA)).mapTo(HashSet()) { "clip:${it.hashCode()}" }
        else -> emptySet()
    }

    private companion object {
        /** In-feed media narrower than this is a thumbnail, not a playing Reel. */
        const val MIN_INLINE_DP = 96
    }
}
