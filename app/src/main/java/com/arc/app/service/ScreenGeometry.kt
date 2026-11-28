package com.arc.app.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowInsets
import android.view.WindowManager

/**
 * Screen size and system-bar insets, used to turn an app window into the "safe" area the card
 * may cover (never the status bar or the system navigation bar, so Back/Home stay reachable).
 * Recomputed on configuration changes.
 */
internal class ScreenGeometry(private val context: Context, private val wm: WindowManager) {

    @Volatile
    var screen = Rect()
        private set

    @Volatile
    var insets = Rect()
        private set

    val density: Float get() = context.resources.displayMetrics.density

    fun refresh() {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = wm.currentWindowMetrics
            screen = Rect(metrics.bounds)
            val i = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            insets = Rect(i.left, maxOf(i.top, dimen("status_bar_height")), i.right, i.bottom)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            screen = Rect(0, 0, dm.widthPixels, dm.heightPixels)
            insets = Rect(0, dimen("status_bar_height"), 0, dimen("navigation_bar_height"))
        }
    }

    /** [windowBounds] clipped to the area between the system bars. */
    fun safeArea(windowBounds: Rect): Rect {
        val s = screen
        val i = insets
        return Rect(
            maxOf(windowBounds.left, s.left + i.left),
            maxOf(windowBounds.top, s.top + i.top),
            minOf(windowBounds.right, s.right - i.right),
            minOf(windowBounds.bottom, s.bottom - i.bottom),
        ).takeIf { it.width() > 0 && it.height() > 0 } ?: Rect(windowBounds)
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun dimen(name: String): Int {
        val res = context.resources
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }
}
