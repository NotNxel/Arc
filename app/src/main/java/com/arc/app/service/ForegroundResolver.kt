package com.arc.app.service

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal class ForegroundWindow(
    val packageName: String,
    val window: AccessibilityWindowInfo,
    val root: AccessibilityNodeInfo,
)

/**
 * Which app is the user actually in? Only TYPE_APPLICATION windows count, so the keyboard, the
 * notification shade and ARC's own TYPE_ACCESSIBILITY_OVERLAY windows are ignored.
 *
 * Focus wins over "active" because during Home/Recents gestures Android can keep reporting the
 * previous app as active for a moment. Once the package is known, the *largest* window of that
 * package is scanned, so a share sheet or dialog on top of Reels doesn't make the Reels card
 * disappear.
 */
internal object ForegroundResolver {

    fun resolve(windows: List<AccessibilityWindowInfo>): ForegroundWindow? {
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val focused = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive } ?: return null
        val focusedRoot = focused.safeRoot() ?: return null
        val pkg = focusedRoot.packageName?.toString() ?: return null

        var best = ForegroundWindow(pkg, focused, focusedRoot)
        var bestArea = focused.area()
        for (w in apps) {
            if (w === focused) continue
            val area = w.area()
            if (area <= bestArea) continue
            val root = w.safeRoot() ?: continue
            if (root.packageName?.toString() != pkg) continue
            best = ForegroundWindow(pkg, w, root)
            bestArea = area
        }
        return best
    }

    private fun AccessibilityWindowInfo.safeRoot(): AccessibilityNodeInfo? = try {
        root
    } catch (_: RuntimeException) {
        null
    }

    private fun AccessibilityWindowInfo.area(): Long {
        val r = Rect().also(::getBoundsInScreen)
        return r.width().toLong() * r.height()
    }
}
