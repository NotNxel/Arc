package com.arc.app.service

import android.graphics.Rect
import android.os.Build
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
 * previous app as active for a moment. If the focused window is a small dialog or sheet, the
 * *largest* window of the same package is scanned instead, so a share sheet on top of Reels
 * doesn't make the Reels card disappear.
 *
 * Roots are fetched without prefetching (API 33+): ARC only uses id lookups afterwards, and
 * prefetching would make Instagram's UI thread serialise ~50 nodes on every scan.
 */
internal object ForegroundResolver {

    fun resolve(windows: List<AccessibilityWindowInfo>): ForegroundWindow? {
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val focused = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive } ?: return null
        val focusedRoot = focused.bareRoot() ?: return null
        val pkg = focusedRoot.packageName?.toString() ?: return null

        val focusedArea = focused.area()
        val largest = apps.maxOf { it.area() }
        if (focusedArea * 10 >= largest * 9) return ForegroundWindow(pkg, focused, focusedRoot)

        // Focused window is a dialog/sheet: prefer the biggest window of the same app.
        var best = ForegroundWindow(pkg, focused, focusedRoot)
        var bestArea = focusedArea
        for (w in apps) {
            if (w === focused) continue
            val area = w.area()
            if (area <= bestArea) continue
            val root = w.bareRoot() ?: continue
            if (root.packageName?.toString() != pkg) continue
            best = ForegroundWindow(pkg, w, root)
            bestArea = area
        }
        return best
    }

    private fun AccessibilityWindowInfo.bareRoot(): AccessibilityNodeInfo? = try {
        if (Build.VERSION.SDK_INT >= 33) getRoot(0) else root
    } catch (_: RuntimeException) {
        null
    }

    private fun AccessibilityWindowInfo.area(): Long {
        val r = Rect().also(::getBoundsInScreen)
        return r.width().toLong() * r.height()
    }
}
