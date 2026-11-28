package com.arc.app.engine

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Per-scan cache over `findAccessibilityNodeInfosByViewId`. Each lookup is one IPC into the
 * target app (the search runs on its side), which is far cheaper than walking thousands of
 * nodes from here. Results are filtered to nodes that are actually on screen.
 *
 * Single-use: create one per scan, never share across threads.
 */
class NodeQuery(
    private val root: AccessibilityNodeInfo,
    private val packageName: String,
) {
    private val cache = HashMap<String, List<AccessibilityNodeInfo>>()
    private val bounds = HashMap<AccessibilityNodeInfo, Rect>()

    /** Visible nodes whose resource id is `<package>:id/<id>`. */
    fun all(id: String): List<AccessibilityNodeInfo> = cache.getOrPut(id) {
        val found = try {
            root.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
        } catch (_: RuntimeException) {
            null // window went away mid-scan
        }
        found.orEmpty().filter { isOnScreen(it) }
    }

    fun has(id: String): Boolean = all(id).isNotEmpty()

    fun hasAny(vararg ids: String): Boolean = ids.any(::has)

    fun hasAny(ids: Collection<String>): Boolean = ids.any(::has)

    fun first(id: String): AccessibilityNodeInfo? = all(id).firstOrNull()

    fun boundsOf(node: AccessibilityNodeInfo): Rect =
        bounds.getOrPut(node) { Rect().also(node::getBoundsInScreen) }

    /** Nodes (by text or content description) — locale-dependent, used only as a fallback. */
    fun byText(text: String): List<AccessibilityNodeInfo> = try {
        root.findAccessibilityNodeInfosByText(text).orEmpty().filter { isOnScreen(it) }
    } catch (_: RuntimeException) {
        emptyList()
    }

    fun focusedInput(): AccessibilityNodeInfo? = try {
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
    } catch (_: RuntimeException) {
        null
    }

    /** True if the node or one of its direct children is selected (tabs wrap an icon view). */
    fun isSelectedish(node: AccessibilityNodeInfo): Boolean {
        if (node.isSelected) return true
        for (i in 0 until node.childCount) {
            val child = try { node.getChild(i) } catch (_: RuntimeException) { null } ?: continue
            if (child.isSelected) return true
        }
        return false
    }

    private fun isOnScreen(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        val r = boundsOf(node)
        return r.width() > 0 && r.height() > 0
    }
}
