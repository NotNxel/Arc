package com.arc.app.core.model

/**
 * A blockable surface inside a target app. Engines map their own screens onto these generic
 * kinds, so Instagram Reels and (later) YouTube Shorts are both [SHORT_VIDEO].
 */
enum class Surface(val storageKey: String) {
    SHORT_VIDEO("short_video"),
    STORIES("stories"),
    MESSAGES("messages"),
    FULL_APP("full_app"),
}

/** The four choices on the dashboard chips. */
enum class LimitMode(val storageKey: String, val dailyMinutes: Int?) {
    OFF("off", null),
    MIN_15("15m", 15),
    MIN_30("30m", 30),
    HARD_BLOCK("hard", null);

    val isActive: Boolean get() = this != OFF
    val dailyLimitMillis: Long? get() = dailyMinutes?.let { it * 60_000L }

    companion object {
        fun fromKey(key: String?): LimitMode? = entries.firstOrNull { it.storageKey == key }
    }
}

/** Identifies one policy row: a surface of one target app. */
data class PolicyKey(val packageName: String, val surface: Surface) {
    val storageId: String get() = "$packageName.${surface.storageKey}"
}

/**
 * [mode] is what is enforced. [lastActiveMode] remembers the last non-OFF choice so the row's
 * switch can turn a surface back on without asking for a duration again.
 */
data class SurfacePolicy(
    val mode: LimitMode,
    val lastActiveMode: LimitMode,
) {
    init {
        require(lastActiveMode != LimitMode.OFF) { "lastActiveMode must be a real limit" }
    }
}

data class OverlayModules(
    val sessionTelemetry: Boolean = true,
    val holdToPeek: Boolean = true,
    val frostedGlass: Boolean = false,
)

data class ArcSettings(
    val policies: Map<PolicyKey, SurfacePolicy>,
    val modules: OverlayModules,
) {
    fun policy(key: PolicyKey): SurfacePolicy =
        policies[key] ?: TargetCatalog.defaultPolicy(key)

    companion object {
        val DEFAULT = ArcSettings(
            policies = TargetCatalog.all.flatMap { target ->
                target.surfaces.map { spec ->
                    val key = PolicyKey(target.packageName, spec.surface)
                    key to TargetCatalog.defaultPolicy(key)
                }
            }.toMap(),
            modules = OverlayModules(),
        )
    }
}

/** Milliseconds used today per policy row. [epochDay] is the local calendar day it belongs to. */
data class DailyUsage(
    val epochDay: Long,
    val millis: Map<PolicyKey, Long>,
) {
    fun used(key: PolicyKey): Long = millis[key] ?: 0L

    fun plus(key: PolicyKey, deltaMs: Long): DailyUsage =
        copy(millis = millis + (key to used(key) + deltaMs))

    companion object {
        fun empty(epochDay: Long) = DailyUsage(epochDay, emptyMap())
    }
}

/** Live session readout for the overlay's telemetry module. */
data class SessionTelemetry(
    val activeMillis: Long = 0L,
    val posts: Int = 0,
) {
    /** "14M // 42 POSTS", switching to "1H42M // ..." past 99 minutes. */
    fun format(): String {
        val totalMin = activeMillis / 60_000L
        val time = if (totalMin < 100) "%02dM".format(totalMin) else "%dH%02dM".format(totalMin / 60, totalMin % 60)
        val unit = if (posts == 1) "POST" else "POSTS"
        return "$time // $posts $unit"
    }
}

/** Whether a policy row is currently enforcing a block, and why. */
sealed interface BlockStatus {
    data object Allowed : BlockStatus
    data class Blocked(val reason: String) : BlockStatus

    companion object {
        fun of(policy: SurfacePolicy, usedMillis: Long): BlockStatus = when (val mode = policy.mode) {
            LimitMode.OFF -> Allowed
            LimitMode.HARD_BLOCK -> Blocked("HARD BLOCK")
            LimitMode.MIN_15, LimitMode.MIN_30 ->
                if (usedMillis >= mode.dailyLimitMillis!!) Blocked("${mode.dailyMinutes}M USED TODAY") else Allowed
        }
    }
}

/** Everything the dashboard renders. */
data class AppState(
    val settings: ArcSettings = ArcSettings.DEFAULT,
    val usage: DailyUsage = DailyUsage.empty(0),
    val serviceEnabled: Boolean = false,
    val serviceRunning: Boolean = false,
    val targetInstalled: Boolean = true,
    val audioCaptureGranted: Boolean = false,
    val telemetry: SessionTelemetry = SessionTelemetry(),
)
