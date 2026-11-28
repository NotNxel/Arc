package com.arc.app.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.arc.app.ArcGraph
import com.arc.app.BuildConfig
import com.arc.app.core.model.ArcSettings
import com.arc.app.engine.Detection
import com.arc.app.engine.TargetRegistry
import com.arc.app.engine.WindowContext
import com.arc.app.overlay.BackdropSampler
import com.arc.app.overlay.ExitAction
import com.arc.app.overlay.FrostMode
import com.arc.app.overlay.OverlayController
import com.arc.app.overlay.OverlayEnvironment
import com.arc.app.overlay.OverlaySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * ARC's engine room.
 *
 * Pipeline (main thread unless noted):
 *
 *   AccessibilityEvent ──► requestScan() ──► scan loop ──► [scan thread] resolve foreground
 *   window + engine.detect()/track() ──► apply(): UsageMeter + PeekLedger ──► BlockPolicy
 *   ──► OverlayController (TYPE_ACCESSIBILITY_OVERLAY windows with Compose content)
 *
 * Scans are conflated: while one runs, further requests collapse into a single follow-up.
 * Scroll events are urgent and use the engine's cheap `track()` path; content-change storms
 * (video progress bars fire constantly) are debounced. A 1 s ticker drives the timers, catches
 * limits that run out while nothing on screen changes, and does a safety re-scan.
 */
class ArcAccessibilityService : AccessibilityService() {

    private var connected = false
    private lateinit var graph: ArcGraph
    private lateinit var scope: CoroutineScope
    private lateinit var scanDispatcher: ExecutorCoroutineDispatcher
    private lateinit var wm: WindowManager
    private lateinit var geometry: ScreenGeometry
    private lateinit var env: OverlayEnvironment
    private lateinit var overlays: OverlayController
    private lateinit var meter: UsageMeter
    private lateinit var power: PowerManager
    private lateinit var keyguard: KeyguardManager
    private var backdrops: BackdropSampler? = null

    private val peek = PeekLedger()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var settings: ArcSettings = ArcSettings.DEFAULT
    private var current: TargetScan? = null

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var pendingFull = true
    private var pendingForce = true
    private var pendingUrgent = true
    private var lastScrollAt = 0L
    private var lastScanDoneAt = 0L
    private var settleJob: Job? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> leaveTarget()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> requestScan(full = true, urgent = true, force = true)
            }
        }
    }

    // ---- lifecycle ----------------------------------------------------------------------------

    override fun onServiceConnected() {
        super.onServiceConnected()
        graph = ArcGraph.get(this)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scanDispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "arc-scan").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        wm = getSystemService(WindowManager::class.java)
        power = getSystemService(PowerManager::class.java)
        keyguard = getSystemService(KeyguardManager::class.java)
        geometry = ScreenGeometry(this, wm).also { it.refresh() }

        env = OverlayEnvironment(graph.audio, graph.liveTelemetry).apply {
            // Posted, never inline: these fire from inside the overlay's own Compose frame or
            // touch dispatch, and granting a peek removes that very window.
            onPeek = { spec -> mainHandler.post { grantPeek(spec) } }
            onExit = { action -> mainHandler.post { performExit(action) } }
        }
        overlays = OverlayController(this, wm, env)
        meter = UsageMeter(graph.repository, graph.appScope, graph.liveTelemetry, SystemClock.elapsedRealtime())
        if (Build.VERSION.SDK_INT >= 34) {
            backdrops = BackdropSampler(this) { crops -> env.backdrops.value = env.backdrops.value + crops }
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }

        scope.launch { meter.load() }
        scope.launch {
            graph.repository.settings.collect { next ->
                val frostChanged = next.modules.frostedGlass != settings.modules.frostedGlass
                settings = next
                env.modules.value = next.modules
                if (frostChanged) env.backdrops.value = emptyMap()
                render()
            }
        }
        scope.launch { scanLoop() }
        scope.launch { tickLoop() }

        connected = true
        graph.serviceRunning.value = true
        requestScan(full = true, urgent = true, force = true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!connected || event == null) return
        val fromTarget = TargetRegistry.isTarget(event.packageName)
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            -> if (fromTarget || current != null) requestScan(full = true, urgent = true, force = true)

            AccessibilityEvent.TYPE_VIEW_SCROLLED -> if (fromTarget) {
                lastScrollAt = SystemClock.uptimeMillis()
                if (peek.onScroll(lastScrollAt)) render()
                requestScan(full = false, urgent = true)
                scheduleSettle()
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (fromTarget) {
                // Playing video fires these constantly: throttle, unless a pane (fragment)
                // actually appeared or disappeared, e.g. the Stories viewer opening.
                val paneChange = event.contentChangeTypes and PANE_CHANGES != 0
                requestScan(full = true, urgent = paneChange)
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!connected) return
        geometry.refresh()
        overlays.resetCalibration()
        requestScan(full = true, urgent = true, force = true)
    }

    override fun onDestroy() {
        if (connected) {
            connected = false
            mainHandler.removeCallbacksAndMessages(null)
            graph.serviceRunning.value = false
            meter.onForeground(null, SystemClock.elapsedRealtime()) // final flush on appScope
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: IllegalArgumentException) {
            }
            overlays.destroy()
            backdrops?.shutdown()
            scope.cancel()
            scanDispatcher.close()
        }
        super.onDestroy()
    }

    // ---- scanning -----------------------------------------------------------------------------

    /**
     * @param full a full classification is wanted (vs. the cheap scroll-tracking pass)
     * @param urgent skip the content-change throttle
     * @param force run the full pass even mid-scroll (window changes, settle, safety)
     */
    private fun requestScan(full: Boolean, urgent: Boolean, force: Boolean = false) {
        if (full) pendingFull = true
        if (force) pendingForce = true
        if (urgent) pendingUrgent = true
        wake.trySend(Unit)
    }

    private fun scheduleSettle() {
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(SETTLE_MS)
            requestScan(full = true, urgent = true, force = true)
        }
    }

    private suspend fun scanLoop() {
        while (scope.isActive) {
            wake.receive()
            if (!pendingUrgent) {
                val wait = CONTENT_DEBOUNCE_MS - (SystemClock.uptimeMillis() - lastScanDoneAt)
                if (wait > 0) delay(wait)
            }
            // Mid-scroll, content-change storms would turn every tracking pass into a full one.
            // Defer those to the settle scan that follows the last scroll event.
            val scrolling = SystemClock.uptimeMillis() - lastScrollAt < SCROLL_ACTIVE_MS
            val full = pendingForce || current == null || (pendingFull && !scrolling)
            if (full) pendingFull = false
            pendingForce = false
            pendingUrgent = false
            val previous = current
            val result = withContext(scanDispatcher) { scan(full, previous) }
            lastScanDoneAt = SystemClock.uptimeMillis()
            apply(result)
        }
    }

    private sealed interface ScanResult {
        data object Unavailable : ScanResult
        data object Away : ScanResult
        data class OnTarget(val scan: TargetScan) : ScanResult
    }

    /** Runs on the scan thread: all accessibility IPC happens here. */
    private fun scan(full: Boolean, previous: TargetScan?): ScanResult {
        val list = try {
            windows
        } catch (_: RuntimeException) {
            return ScanResult.Unavailable
        }
        val fg = ForegroundResolver.resolve(list) ?: return ScanResult.Away
        val engine = TargetRegistry.forPackage(fg.packageName) ?: return ScanResult.Away
        val bounds = Rect().also(fg.window::getBoundsInScreen)
        val ctx = WindowContext(
            root = fg.root,
            windowId = fg.window.id,
            windowBounds = bounds,
            safeArea = geometry.safeArea(bounds),
            density = geometry.density,
        )
        val started = SystemClock.uptimeMillis()
        val detection: Detection = try {
            val sameWindow = previous != null && previous.windowId == ctx.windowId && previous.target == engine.target
            if (!full && sameWindow) engine.track(ctx, previous!!.detection) else engine.detect(ctx)
        } catch (e: RuntimeException) {
            Log.w(TAG, "detect failed", e)
            return ScanResult.Unavailable
        }
        if (BuildConfig.DEBUG) {
            Log.d(SCAN_TAG, "${if (full) "full" else "track"} ${SystemClock.uptimeMillis() - started}ms ${detection.debugLabel}")
        }
        return ScanResult.OnTarget(TargetScan(engine.target, ctx.windowId, bounds, ctx.safeArea, detection))
    }

    private fun apply(result: ScanResult) {
        when (result) {
            ScanResult.Unavailable -> Unit
            ScanResult.Away -> leaveTarget()
            is ScanResult.OnTarget -> {
                if (!isUserPresent()) {
                    leaveTarget()
                    return
                }
                val scan = result.scan
                val nowElapsed = SystemClock.elapsedRealtime()
                if (current?.target != scan.target) {
                    peek.clear()
                    meter.onForeground(scan.target.packageName, nowElapsed)
                }
                current = scan
                meter.onDetection(scan.target.packageName, scan.detection, nowElapsed)
                render()
            }
        }
    }

    private fun leaveTarget() {
        if (current == null && !overlays.isShowing) return
        current = null
        peek.clear()
        meter.onForeground(null, SystemClock.elapsedRealtime())
        overlays.clear()
    }

    private fun render() {
        if (!connected) return
        val scan = current ?: return overlays.clear()
        peek.reconcile(scan.detection, SystemClock.uptimeMillis())
        overlays.render(BlockPolicy.plan(scan, settings, meter.snapshot(), peek))
    }

    private suspend fun tickLoop() {
        while (scope.isActive) {
            delay(TICK_MS)
            val present = isUserPresent()
            if (!present && current != null) leaveTarget()
            meter.tick(SystemClock.elapsedRealtime(), present)
            val scan = current ?: continue
            render() // a timed limit may have just run out
            if (SystemClock.uptimeMillis() - lastScanDoneAt > SAFETY_SCAN_MS) requestScan(full = true, urgent = true, force = true)
            backdrops?.maybeSample(
                windowId = scan.windowId,
                windowBounds = scan.windowBounds,
                regions = overlays.liveRegions { it == FrostMode.CONTEXT },
            )
        }
    }

    private fun isUserPresent(): Boolean = power.isInteractive && !keyguard.isKeyguardLocked

    // ---- callbacks from the overlay ---------------------------------------------------------

    private fun grantPeek(spec: OverlaySpec) {
        peek.grant(spec, SystemClock.uptimeMillis())
        render()
    }

    private fun performExit(action: ExitAction) {
        when (action) {
            ExitAction.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            ExitAction.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            ExitAction.NONE -> Unit
        }
    }

    private companion object {
        const val TAG = "ARC/Service"
        const val SCAN_TAG = "ARC/Scan"
        const val CONTENT_DEBOUNCE_MS = 220L
        const val PANE_CHANGES = AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE
        const val SETTLE_MS = 160L
        const val SCROLL_ACTIVE_MS = 250L
        const val TICK_MS = 1_000L
        const val SAFETY_SCAN_MS = 1_500L
    }
}
