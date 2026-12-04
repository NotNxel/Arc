package com.arc.app.service

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.MainThread
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Re-reads the bounds of the Reels currently covered, once per display frame while the feed
 * moves, on its own thread.
 *
 * `AccessibilityNodeInfo.refresh()` re-fetches one known node by id: a tiny IPC compared with
 * searching the tree, so doing it every frame for one or two Reels costs Instagram well under a
 * millisecond per frame. That gives the overlay fresh positions at display rate instead of
 * Android's ~10 Hz scroll events, which is what lets the cover stay glued to the Reel.
 *
 * Results come back on the main thread: a Rect per key, or null when the Reel left the screen.
 */
internal class InlinePoller(
    private val onSamples: (samples: Map<String, Rect?>, at: Long) -> Unit,
) {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "arc-poll").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private var nodes: Map<String, AccessibilityNodeInfo> = emptyMap()
    private var inFlight = false
    private var lastPollAt = 0L

    /** The nodes to follow (from the latest detection). Main thread. */
    @MainThread
    fun track(next: Map<String, AccessibilityNodeInfo>) {
        nodes = next
    }

    /** Called every display frame while the feed may be moving. Main thread. */
    @MainThread
    fun poll(now: Long) {
        if (inFlight || nodes.isEmpty() || now - lastPollAt < MIN_INTERVAL_MS) return
        inFlight = true
        lastPollAt = now
        val snapshot = nodes
        try {
            executor.execute {
                val out = HashMap<String, Rect?>(snapshot.size)
                for ((key, node) in snapshot) {
                    out[key] = try {
                        if (node.refresh() && node.isVisibleToUser) {
                            Rect().also(node::getBoundsInScreen).takeIf { !it.isEmpty }
                        } else {
                            null
                        }
                    } catch (_: RuntimeException) {
                        null
                    }
                }
                val at = SystemClock.uptimeMillis()
                main.post {
                    inFlight = false
                    onSamples(out, at)
                }
            }
        } catch (_: RuntimeException) {
            inFlight = false // executor shut down
        }
    }

    fun shutdown() {
        executor.shutdownNow()
    }

    private companion object {
        /** ~60 Hz cap, also on 120 Hz screens: halves Instagram's cost, invisible to the eye. */
        const val MIN_INTERVAL_MS = 14L
    }
}
