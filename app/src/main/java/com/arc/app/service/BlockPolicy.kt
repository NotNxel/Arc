package com.arc.app.service

import android.graphics.Rect
import com.arc.app.core.model.ArcSettings
import com.arc.app.core.model.BlockStatus
import com.arc.app.core.model.DailyUsage
import com.arc.app.core.model.Surface
import com.arc.app.core.model.TargetApp
import com.arc.app.core.model.TargetCatalog
import com.arc.app.core.model.YouTubeMode
import com.arc.app.engine.Detection
import com.arc.app.overlay.ExitAction
import com.arc.app.overlay.OverlayKind
import com.arc.app.overlay.OverlaySpec

/** The latest successful scan of a target app window. */
internal data class TargetScan(
    val target: TargetApp,
    val windowId: Int,
    val windowBounds: Rect,
    val safeArea: Rect,
    val detection: Detection,
    /** `SystemClock.uptimeMillis()` when the scan measured its bounds. */
    val scannedAt: Long = 0L,
)

/** Study-only topic matching: whole words / phrases, case-insensitive. */
internal object StudyMatcher {

    /** True/false, or null when there was no text to judge. */
    fun matches(text: String?, topics: List<String>): Boolean? {
        if (text.isNullOrBlank()) return null
        val haystack = text.lowercase()
        return topics.any { containsPhrase(haystack, it.trim().lowercase()) }
    }

    private fun containsPhrase(text: String, phrase: String): Boolean {
        if (phrase.isEmpty()) return false
        var from = 0
        while (true) {
            val i = text.indexOf(phrase, from)
            if (i < 0) return false
            val before = if (i == 0) ' ' else text[i - 1]
            val end = i + phrase.length
            val after = if (end >= text.length) ' ' else text[end]
            if (!before.isLetterOrDigit() && !after.isLetterOrDigit()) return true
            from = i + 1
        }
    }
}

/**
 * Pure function from (what's on screen, settings, today's usage, peeks) to overlay windows.
 *
 * Precedence: Full-app lock > the full-screen surface the user is on > in-feed Reels.
 * At most one SURFACE card is ever shown; INLINE cards only appear while browsing a feed.
 */
internal object BlockPolicy {

    fun surfaceKey(target: TargetApp, surface: Surface) = "surface:${target.packageName}:${surface.storageKey}"

    const val BADGE_KEY = "badge:emergency"

    /**
     * Applies user choices that change what a detection *means*: with "Allow Reels sent in
     * chats" on, a Reel opened from a DM is treated as part of DMs.
     */
    fun effective(detection: Detection, settings: ArcSettings): Detection =
        if (detection.primary == Surface.SHORT_VIDEO && detection.sharedInMessages && settings.allowReelsFromChats) {
            detection.copy(primary = Surface.MESSAGES)
        } else {
            detection
        }

    fun plan(
        scan: TargetScan,
        settings: ArcSettings,
        usage: DailyUsage,
        peek: PeekLedger,
        nowWall: Long,
        badgeBounds: Rect,
    ): List<OverlaySpec> {
        val target = scan.target
        val det = effective(scan.detection, settings)

        // 0. Emergency pass: nothing is blocked, just a small countdown pill.
        if (settings.emergency.isActive(nowWall)) {
            return listOf(
                OverlaySpec(
                    key = BADGE_KEY,
                    kind = OverlayKind.BADGE,
                    surface = Surface.FULL_APP,
                    bounds = Rect(badgeBounds),
                    title = "EMERGENCY",
                    reason = "",
                    exit = ExitAction.NONE,
                    fullBleed = false,
                    windowId = scan.windowId,
                ),
            )
        }

        fun status(surface: Surface): BlockStatus {
            val key = target.key(surface)
            return BlockStatus.of(settings.policy(key), usage.used(key))
        }

        fun label(surface: Surface) = target.spec(surface)?.label ?: surface.name

        // 1. Master lock.
        (status(Surface.FULL_APP) as? BlockStatus.Blocked)?.let { blocked ->
            val key = surfaceKey(target, Surface.FULL_APP)
            if (peek.isPeeked(key)) return emptyList()
            return listOf(
                OverlaySpec(
                    key = key,
                    kind = OverlayKind.SURFACE,
                    surface = Surface.FULL_APP,
                    bounds = Rect(scan.safeArea),
                    title = target.displayName.uppercase(),
                    reason = blocked.reason,
                    exit = ExitAction.HOME,
                    fullBleed = true,
                    windowId = scan.windowId,
                ),
            )
        }

        // YouTube is mode-driven (Study-only), not per-surface chips.
        if (target.packageName == TargetCatalog.YOUTUBE_PACKAGE) return planYouTubeStudy(scan, det, settings, peek)

        // 2. The full-screen surface the user is on.
        val primary = det.primary
        if (primary != null) {
            val blocked = status(primary) as? BlockStatus.Blocked ?: return emptyList()
            val cover = det.primaryCover ?: return emptyList()
            val key = surfaceKey(target, primary)
            if (peek.isPeeked(key)) return emptyList()
            return listOf(
                OverlaySpec(
                    key = key,
                    kind = OverlayKind.SURFACE,
                    surface = primary,
                    bounds = Rect(cover),
                    title = label(primary),
                    reason = blocked.reason,
                    exit = ExitAction.BACK,
                    fullBleed = !det.primaryAboveNav,
                    windowId = scan.windowId,
                ),
            )
        }

        // 3. In-feed short video.
        val inlineBlock = status(Surface.SHORT_VIDEO) as? BlockStatus.Blocked ?: return emptyList()
        return det.inline
            .filterNot { peek.isPeeked(it.key) }
            .map { region ->
                OverlaySpec(
                    key = region.key,
                    kind = OverlayKind.INLINE,
                    surface = region.surface,
                    bounds = Rect(region.bounds),
                    title = label(region.surface),
                    reason = inlineBlock.reason,
                    exit = ExitAction.NONE,
                    fullBleed = false,
                    windowId = scan.windowId,
                    viewport = det.feedViewport?.let(::Rect),
                    sampledAt = scan.scannedAt,
                )
            }
    }

    private fun planYouTubeStudy(
        scan: TargetScan,
        det: Detection,
        settings: ArcSettings,
        peek: PeekLedger,
    ): List<OverlaySpec> {
        if (settings.youtubeMode != YouTubeMode.STUDY_ONLY) return emptyList()
        val primary = det.primary ?: return emptyList()
        val cover = det.primaryCover ?: return emptyList()
        val reason = when (primary) {
            Surface.SHORT_VIDEO -> "STUDY MODE // NO SHORTS"
            Surface.FEED -> "STUDY MODE // SEARCH WHAT YOU NEED"
            Surface.VIDEO -> when (StudyMatcher.matches(det.watchText, settings.study.topics)) {
                true -> return emptyList()
                false -> "NOT ON YOUR STUDY LIST"
                null -> "CHECKING THIS VIDEO..."
            }
            else -> return emptyList()
        }
        val key = surfaceKey(scan.target, primary)
        if (peek.isPeeked(key)) return emptyList()
        return listOf(
            OverlaySpec(
                key = key,
                kind = OverlayKind.SURFACE,
                surface = primary,
                bounds = Rect(cover),
                title = scan.target.spec(primary)?.label ?: primary.name,
                reason = reason,
                // On the feed, search and the bottom bar stay usable, so no exit button.
                exit = if (primary == Surface.FEED) ExitAction.NONE else ExitAction.BACK,
                fullBleed = !det.primaryAboveNav,
                windowId = scan.windowId,
            ),
        )
    }
}
