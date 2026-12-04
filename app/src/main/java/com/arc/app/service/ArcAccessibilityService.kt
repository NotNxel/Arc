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
import com.arc.app.core.diag.Diagnostics
import com.arc.app.core.model.ArcSettings
import com.arc.app.core.time.LocalDay
import com.arc.app.engine.Detection
import com.arc.app.engine.TargetRegistry
import com.arc.app.engine.WindowContext
import com.arc.app.overlay.BackdropSampler
import com.arc.app.overlay.EmergencyUi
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
 *   AccessibilityEvent ──► request*() ──► scan loop ──► [scan thread] resolve foreground window,
 *   then engine.detect() / probe() / track() ──► apply(): UsageMeter + PeekLedger ──►
 *   BlockPolicy ──► OverlayController (TYPE_ACCESSIBILITY_OVERLAY windows, Compose content)
 *
 * Every id lookup is an IPC that runs on Instagram's UI thread, so lookups are rationed in
 * three tiers (this is what keeps scrolling smooth):
 *
 *  - TRACK (1–2 lookups) on every scroll event: re-measure the Reels that move.
 *  - PROBE (4 lookups, at most every [PROBE_INTERVAL_MS]) on content changes: has the screen
 *    changed kind? Only if the fingerprint changed does a FULL scan follow.
 *  - FULL (~25 lookups) on real window changes, once scrolling settles, and every
 *    [SAFETY_SCAN_MS] as a safety net.
 *
 * Scans are conflated: while one runs, further requests collapse into a single follow-up.
 */
class ArcAccessibilityService : AccessibilityService() {

    private enum class ScanKind { FULL, PROBE, TRACK }

    private var connected = false
    private lateinit var graph: ArcGraph
    private lateinit var scope: CoroutineScope
    private lateinit var scanDispatcher: ExecutorCoroutineDispatcher
    private lateinit var wm: WindowManager
    private lateinit var geometry: ScreenGeometry
    private lateinit var env: OverlayEnvironment
    private lateinit var overlays: OverlayController
    private lateinit var meter: UsageMeter
    private lateinit var silencer: MediaSilencer
    private lateinit var power: PowerManager
    private lateinit var keyguard: KeyguardManager
    private var backdrops: BackdropSampler? = null

    private val peek = PeekLedger()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var settings: ArcSettings = ArcSettings.DEFAULT
    private var current: TargetScan? = null
    private var lastShownKeys: Set<String> = emptySet()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var pendingFull = true
    private var pendingProbe = false
    private var pendingTrack = false
    private var lastScrollAt = 0L
    private var lastProbeAt = 0L
    private var lastContentKeysAt = 0L
    private var lastScanDoneAt = 0L
    private var settleJob: Job? = null
    private var kickJob: Job? = null
    private var delayedWake: Job? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> leaveTarget()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> requestFull()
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
        silencer = MediaSilencer(this)

        env = OverlayEnvironment(graph.audio, graph.liveTelemetry).apply {
            // Posted, never inline: these fire from inside the overlay's own Compose frame or
            // touch dispatch, and granting a peek removes that very window.
            onPeek = { spec -> mainHandler.post { grantPeek(spec) } }
            onExit = { action -> mainHandler.post { performExit(action) } }
            onEmergency = { graph.appScope.launch { graph.repository.startEmergency() } }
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
                guard("settings") {
                    val frostChanged = next.modules.frostedGlass != settings.modules.frostedGlass
                    settings = next
                    env.modules.value = next.modules
                    publishEmergency()
                    if (frostChanged) env.backdrops.value = emptyMap()
                    render()
                }
            }
        }
        scope.launch { scanLoop() }
        scope.launch { tickLoop() }

        connected = true
        graph.serviceRunning.value = true
        requestFull()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!connected || event == null) return
        guard("event") { handleEvent(event) }
    }

    /**
     * Runs [block], recording any failure instead of letting it kill the service. A crashed
     * accessibility service is switched off by Android until the user re-enables it, which
     * looks exactly like "ARC stopped blocking".
     */
    private inline fun guard(where: String, block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            Diagnostics.recordError(where, e)
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        val fromTarget = TargetRegistry.isTarget(event.packageName)
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                if (fromTarget || current != null) requestFull()

            // ARC's own overlay windows appearing/disappearing also fire this; only focus or
            // active-window changes can mean "the user switched apps".
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> if (current != null || fromTarget) {
                val focusChange = Build.VERSION.SDK_INT < 28 ||
                    event.windowChanges and (AccessibilityEvent.WINDOWS_CHANGE_FOCUSED or AccessibilityEvent.WINDOWS_CHANGE_ACTIVE) != 0
                if (focusChange) requestFull()
            }

            AccessibilityEvent.TYPE_VIEW_SCROLLED -> if (fromTarget) {
                val now = SystemClock.uptimeMillis()
                val fromRest = now - lastScrollAt > SCROLL_ACTIVE_MS
                lastScrollAt = now
                // Follow the covered Reels at display rate for as long as the feed moves.
                overlays.keepFramesUntil(lastScrollAt + KEEP_FRAMES_MS)
                if (peek.onScroll(lastScrollAt)) render()
                pendingTrack = true
                wake.trySend(Unit)
                // A scroll starting from rest: one extra cheap track shortly after, so the
                // covers learn the feed's speed within ~50 ms instead of a full event interval.
                if (fromRest && overlays.inlineKeys.isNotEmpty()) scheduleKick()
                scheduleSettle()
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (fromTarget) {
                // Playing video fires these constantly. A pane (fragment) appearing or
                // disappearing is a real screen change; everything else only gets a probe.
                if (event.contentChangeTypes and PANE_CHANGES != 0) {
                    requestFull()
                } else {
                    pendingProbe = true
                    wake.trySend(Unit)
                }
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!connected) return
        geometry.refresh()
        overlays.resetCalibration()
        requestFull()
    }

    override fun onDestroy() {
        if (connected) {
            connected = false
            mainHandler.removeCallbacksAndMessages(null)
            graph.serviceRunning.value = false
            meter.onForeground(null, SystemClock.elapsedRealtime()) // final flush on appScope
            silencer.unmuteNow()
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

    private fun requestFull() {
        pendingFull = true
        wake.trySend(Unit)
    }

    private fun scheduleSettle() {
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(SETTLE_MS)
            requestFull()
        }
    }

    private fun scheduleKick() {
        kickJob?.cancel()
        kickJob = scope.launch {
            delay(KICK_TRACK_MS)
            pendingTrack = true
            wake.trySend(Unit)
        }
    }

    private fun wakeLater(ms: Long) {
        if (delayedWake?.isActive == true) return
        delayedWake = scope.launch {
            delay(ms)
            wake.trySend(Unit)
        }
    }

    private suspend fun scanLoop() {
        while (scope.isActive) {
            wake.receive()
            val now = SystemClock.uptimeMillis()
            val scrolling = now - lastScrollAt < SCROLL_ACTIVE_MS
            val kind = when {
                pendingFull && (!scrolling || current == null) -> ScanKind.FULL
                pendingTrack -> ScanKind.TRACK
                pendingProbe && !scrolling -> {
                    val wait = PROBE_INTERVAL_MS - (now - lastProbeAt)
                    if (wait > 0) {
                        wakeLater(wait)
                        continue
                    }
                    ScanKind.PROBE
                }
                else -> {
                    // Fulls/probes requested mid-scroll run once the scroll has settled.
                    if (pendingFull || pendingProbe) wakeLater(untilScrollSettles(now))
                    continue
                }
            }
            when (kind) {
                ScanKind.FULL -> {
                    pendingFull = false
                    pendingProbe = false
                    pendingTrack = false
                }
                ScanKind.TRACK -> pendingTrack = false
                ScanKind.PROBE -> {
                    pendingProbe = false
                    lastProbeAt = now
                }
            }
            val withContent = kind != ScanKind.TRACK || now - lastContentKeysAt >= CONTENT_KEYS_INTERVAL_MS
            if (withContent) lastContentKeysAt = now
            val previous = current
            val result = try {
                withContext(scanDispatcher) { scan(kind, withContent, previous) }
            } catch (e: RuntimeException) {
                Diagnostics.recordError("scan", e)
                ScanResult.Unavailable
            }
            lastScanDoneAt = SystemClock.uptimeMillis()
            guard("apply") { apply(result) }
            if (pendingFull || pendingProbe) wakeLater(untilScrollSettles(SystemClock.uptimeMillis()))
        }
    }

    private fun untilScrollSettles(now: Long): Long = (SCROLL_ACTIVE_MS - (now - lastScrollAt)).coerceAtLeast(16L)

    private sealed interface ScanResult {
        data object Unavailable : ScanResult
        data object Away : ScanResult
        data class OnTarget(val scan: TargetScan) : ScanResult
    }

    /** Runs on the scan thread: all accessibility IPC happens here. */
    private fun scan(kind: ScanKind, withContent: Boolean, previous: TargetScan?): ScanResult {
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
        val same = previous != null && previous.windowId == ctx.windowId && previous.target == engine.target
        var label = kind.name
        val detection: Detection = try {
            when {
                kind == ScanKind.FULL || !same -> engine.detect(ctx)
                kind == ScanKind.TRACK -> engine.track(ctx, previous!!.detection, withContent)
                else -> {
                    val signature = engine.probe(ctx)
                    if (signature == null || signature != previous!!.detection.signature) {
                        label = "PROBE>FULL"
                        engine.detect(ctx)
                    } else {
                        engine.track(ctx, previous.detection, withContent)
                    }
                }
            }
        } catch (e: RuntimeException) {
            Diagnostics.recordError("detect", e)
            return ScanResult.Unavailable
        }
        val took = SystemClock.uptimeMillis() - started
        Diagnostics.recordScan(label, took, detection.debugLabel)
        if (BuildConfig.DEBUG) Log.d(SCAN_TAG, "$label ${took}ms ${detection.debugLabel}")
        return ScanResult.OnTarget(
            TargetScan(engine.target, ctx.windowId, bounds, ctx.safeArea, detection, scannedAt = SystemClock.uptimeMillis()),
        )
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
                meter.onDetection(scan.target.packageName, BlockPolicy.effective(scan.detection, settings), nowElapsed)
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
        lastShownKeys = emptySet()
        silencer.update(silence = false, newCardAppeared = false)
    }

    private fun render() {
        if (!connected) return
        guard("render") { renderNow() }
    }

    private fun renderNow() {
        val scan = current
        if (scan == null) {
            overlays.clear()
            silencer.update(silence = false, newCardAppeared = false)
            return
        }
        peek.reconcile(BlockPolicy.effective(scan.detection, settings), SystemClock.uptimeMillis())
        val specs = BlockPolicy.plan(
            scan = scan,
            settings = settings,
            usage = meter.snapshot(),
            peek = peek,
            nowWall = System.currentTimeMillis(),
            badgeBounds = badgeBounds(scan.safeArea),
        )
        overlays.render(specs)

        val keys = overlays.visibleKeys
        val newCard = (keys - lastShownKeys).any { it != BlockPolicy.BADGE_KEY }
        lastShownKeys = keys
        silencer.update(silence = settings.modules.silenceMedia && overlays.isCovering, newCardAppeared = newCard)
    }

    private fun badgeBounds(safe: Rect): Rect {
        val d = geometry.density
        val w = (BADGE_W_DP * d).toInt()
        val h = (BADGE_H_DP * d).toInt()
        val top = safe.top + (BADGE_TOP_DP * d).toInt()
        val left = safe.centerX() - w / 2
        return Rect(left, top, left + w, top + h)
    }

    private fun publishEmergency() {
        val pass = settings.emergency
        env.emergency.value = EmergencyUi(
            enabled = pass.enabled,
            minutes = pass.minutes,
            usesLeft = pass.usesLeft(LocalDay.today()),
            activeUntil = pass.activeUntil,
        )
    }

    private suspend fun tickLoop() {
        var wasEmergency = false
        while (scope.isActive) {
            delay(TICK_MS)
            guard("tick") { wasEmergency = tick(wasEmergency) }
        }
    }

    /** One second of housekeeping. Returns the new "emergency active" state. */
    private fun tick(wasEmergencyBefore: Boolean): Boolean {
        var wasEmergency = wasEmergencyBefore
        run {
            val present = isUserPresent()
            if (!present && current != null) leaveTarget()
            meter.tick(SystemClock.elapsedRealtime(), present)
            val emergency = settings.emergency.isActive(System.currentTimeMillis())
            if (emergency != wasEmergency) {
                wasEmergency = emergency
                publishEmergency() // pass ended: refresh uses-left on the card
            }
            val scan = current ?: return wasEmergency
            render() // a timed limit may have just run out, or the emergency pass ended
            if (SystemClock.uptimeMillis() - lastScanDoneAt > SAFETY_SCAN_MS) requestFull()
            backdrops?.maybeSample(
                windowId = scan.windowId,
                windowBounds = scan.windowBounds,
                regions = overlays.liveRegions { it == FrostMode.CONTEXT },
            )
        }
        return wasEmergency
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
        const val PROBE_INTERVAL_MS = 350L
        const val CONTENT_KEYS_INTERVAL_MS = 600L
        const val SETTLE_MS = 260L
        const val SCROLL_ACTIVE_MS = 250L
        const val KEEP_FRAMES_MS = 500L
        const val KICK_TRACK_MS = 45L
        const val TICK_MS = 1_000L
        const val SAFETY_SCAN_MS = 3_000L
        const val BADGE_W_DP = 214
        const val BADGE_H_DP = 30
        const val BADGE_TOP_DP = 6
        const val PANE_CHANGES = AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_DISAPPEARED or
            AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_TITLE
    }
}
