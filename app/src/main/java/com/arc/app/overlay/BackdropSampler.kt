package com.arc.app.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * "Contextual" half of the Frosted module (Android 14+).
 *
 * `RenderEffect` can only blur what a view draws itself; it cannot see another app's pixels
 * through a window. So, about once every 1.5 s while frosted cards are visible, ARC grabs the
 * *Instagram window only* with `takeScreenshotOfWindow` (ARC's own overlay is not in that
 * buffer), crops each card's region, shrinks it 10x and hands it to the card, which blurs it
 * with RenderEffect. The card therefore takes on the colours of what it hides without
 * revealing any motion or detail. Bitmaps live in memory only and are replaced each cycle.
 *
 * Secure windows, rate limits and OEM restrictions simply fail; the card then falls back to the
 * synthetic frost. Failures back off exponentially.
 */
@RequiresApi(34)
class BackdropSampler(
    private val service: AccessibilityService,
    private val onResult: (Map<String, Bitmap>) -> Unit,
) {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "arc-backdrop").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private var inFlight = false
    private var lastRequestAt = 0L
    private var failures = 0
    private var backoffUntil = 0L

    @MainThread
    fun maybeSample(windowId: Int, windowBounds: Rect, regions: Map<String, Rect>) {
        val now = SystemClock.uptimeMillis()
        if (regions.isEmpty() || inFlight || now < backoffUntil || now - lastRequestAt < INTERVAL_MS) return
        inFlight = true
        lastRequestAt = now
        val window = Rect(windowBounds)
        val targets = regions.mapValues { Rect(it.value) }
        try {
            service.takeScreenshotOfWindow(windowId, executor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val crops = try {
                        crop(result, window, targets)
                    } catch (_: Throwable) {
                        emptyMap()
                    }
                    main.post {
                        inFlight = false
                        failures = 0
                        if (crops.isNotEmpty()) onResult(crops)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    main.post {
                        inFlight = false
                        failures++
                        backoffUntil = SystemClock.uptimeMillis() + min(MAX_BACKOFF_MS, 2_000L shl min(failures, 4))
                    }
                }
            })
        } catch (_: Throwable) {
            inFlight = false
            backoffUntil = now + MAX_BACKOFF_MS
        }
    }

    fun shutdown() {
        executor.shutdownNow()
    }

    private fun crop(
        result: AccessibilityService.ScreenshotResult,
        window: Rect,
        regions: Map<String, Rect>,
    ): Map<String, Bitmap> {
        val buffer = result.hardwareBuffer
        val hardware = try {
            Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
        } finally {
            buffer.close()
        } ?: return emptyMap()
        // Hardware bitmaps cannot be cropped or drawn into a software canvas; copy once.
        val full = hardware.copy(Bitmap.Config.ARGB_8888, false)
        hardware.recycle()
        if (full == null) return emptyMap()

        val out = HashMap<String, Bitmap>(regions.size)
        for ((key, region) in regions) {
            val local = Rect(region).apply { offset(-window.left, -window.top) }
            if (!local.intersect(0, 0, full.width, full.height)) continue
            val cropped = Bitmap.createBitmap(full, local.left, local.top, local.width(), local.height())
            val small = Bitmap.createScaledBitmap(
                cropped,
                max(1, local.width() / DOWNSCALE),
                max(1, local.height() / DOWNSCALE),
                true,
            )
            if (cropped !== full && cropped !== small) cropped.recycle()
            out[key] = small
        }
        if (out.values.none { it === full }) full.recycle()
        return out
    }

    private companion object {
        const val INTERVAL_MS = 1_500L
        const val MAX_BACKOFF_MS = 30_000L
        const val DOWNSCALE = 10
    }
}
