package com.arc.app.service

import android.graphics.Rect
import com.arc.app.core.model.ArcSettings
import com.arc.app.core.model.BlockStatus
import com.arc.app.core.model.DailyUsage
import com.arc.app.core.model.Surface
import com.arc.app.core.model.TargetApp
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
)

/**
 * Pure function from (what's on screen, settings, today's usage, peeks) to overlay windows.
 *
 * Precedence: Full-app lock > the full-screen surface the user is on > in-feed Reels.
 * At most one SURFACE card is ever shown; INLINE cards only appear while browsing a feed.
 */
internal object BlockPolicy {

    fun surfaceKey(target: TargetApp, surface: Surface) = "surface:${target.packageName}:${surface.storageKey}"

    fun plan(scan: TargetScan, settings: ArcSettings, usage: DailyUsage, peek: PeekLedger): List<OverlaySpec> {
        val target = scan.target
        val det = scan.detection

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
                )
            }
    }
}
