package com.arc.app.service

import androidx.annotation.MainThread
import com.arc.app.core.data.ArcRepository
import com.arc.app.core.model.DailyUsage
import com.arc.app.core.model.PolicyKey
import com.arc.app.core.model.SessionTelemetry
import com.arc.app.core.time.LocalDay
import com.arc.app.engine.Detection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Daily timers and the live session readout.
 *
 * Timers: every second, the elapsed time is added to each surface that is on screen (plus
 * FULL_APP), but only while the screen is on and unlocked. Usage is held in memory and flushed
 * to DataStore every [FLUSH_INTERVAL_MS] and whenever the user leaves the app. At local
 * midnight the counters reset.
 *
 * Session: one continuous stretch in a target app. Leaving for less than [SESSION_GAP_MS]
 * (checking a notification, a quick app switch) continues the same session. The post counter
 * increments every time a new post / Reel identity appears on screen.
 *
 * Main thread only. Times are `SystemClock.elapsedRealtime()`.
 */
@MainThread
internal class UsageMeter(
    private val repo: ArcRepository,
    private val ioScope: CoroutineScope,
    private val telemetryOut: MutableStateFlow<SessionTelemetry>,
    now: Long,
) {
    private var usage = DailyUsage.empty(LocalDay.today())
    private var loaded = false
    private var active: Set<PolicyKey> = emptySet()
    private var foreground: String? = null
    private var lastTickAt = now
    private var dirty = false
    private var lastFlushAt = now

    private var sessionPackage: String? = null
    private var sessionActiveMs = 0L
    private var sessionPosts = 0
    private var lastForegroundAt = 0L
    private val recentContent = HashMap<String, Long>()

    /** Merge what is stored for today with anything counted before the load finished. */
    suspend fun load() {
        val stored = repo.currentUsage()
        if (stored.epochDay == usage.epochDay) {
            val keys = stored.millis.keys + usage.millis.keys
            usage = DailyUsage(usage.epochDay, keys.associateWith { stored.used(it) + usage.used(it) })
        }
        loaded = true
    }

    fun snapshot(): DailyUsage = usage

    fun onForeground(packageName: String?, now: Long) {
        if (packageName == foreground) return
        if (packageName != null) {
            val resumed = packageName == sessionPackage && now - lastForegroundAt <= SESSION_GAP_MS
            if (!resumed) {
                sessionPackage = packageName
                sessionActiveMs = 0L
                sessionPosts = 0
                recentContent.clear()
            }
        } else {
            lastForegroundAt = now
            active = emptySet()
            flush(now)
        }
        foreground = packageName
        publish()
    }

    fun onDetection(packageName: String, detection: Detection, now: Long) {
        active = detection.activeSurfaces.mapTo(HashSet()) { PolicyKey(packageName, it) }
        var fresh = 0
        for (key in detection.contentKeys) {
            if (recentContent.put(key, now) == null) fresh++
        }
        if (recentContent.size > 64) recentContent.entries.removeAll { now - it.value > CONTENT_MEMORY_MS }
        if (fresh > 0) {
            sessionPosts += fresh
            publish()
        }
    }

    /** Called once per second. */
    fun tick(now: Long, interactive: Boolean) {
        val dt = (now - lastTickAt).coerceIn(0L, MAX_TICK_MS)
        lastTickAt = now

        val today = LocalDay.today()
        if (today != usage.epochDay) {
            usage = DailyUsage.empty(today) // midnight reset
            dirty = true
        }
        if (foreground != null && interactive && dt > 0) {
            lastForegroundAt = now
            sessionActiveMs += dt
            for (key in active) usage = usage.plus(key, dt)
            if (active.isNotEmpty()) dirty = true
            recentContent.entries.removeAll { now - it.value > CONTENT_MEMORY_MS }
        }
        if (dirty && now - lastFlushAt >= FLUSH_INTERVAL_MS) flush(now)
        publish()
    }

    fun flush(now: Long) {
        if (!loaded || !dirty) return
        dirty = false
        lastFlushAt = now
        val snapshot = usage
        ioScope.launch { repo.writeUsage(snapshot) }
    }

    private fun publish() {
        telemetryOut.value = SessionTelemetry(activeMillis = sessionActiveMs, posts = sessionPosts)
    }

    private companion object {
        const val FLUSH_INTERVAL_MS = 10_000L
        const val SESSION_GAP_MS = 90_000L
        const val MAX_TICK_MS = 5_000L
        /** A post that disappears and reappears within this window is not counted twice. */
        const val CONTENT_MEMORY_MS = 4_000L
    }
}
