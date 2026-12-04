package com.arc.app.core.model

/**
 * A blockable surface inside a target app. Engines map their own screens onto these generic
 * kinds, so Instagram Reels and (later) YouTube Shorts are both [SHORT_VIDEO].
 */
enum class Surface(val storageKey: String) {
    SHORT_VIDEO("short_video"),
    STORIES("stories"),
    MESSAGES("messages"),
    /** An algorithmic feed (YouTube Home / Subscriptions). */
    FEED("feed"),
    /** A regular video's watch page (YouTube). */
    VIDEO("video"),
    FULL_APP("full_app"),
}

/** How ARC treats YouTube. */
enum class YouTubeMode(val storageKey: String) {
    OFF("off"),

    /** Shorts and the Home feed are covered; videos open only if they match a study topic. */
    STUDY_ONLY("study"),

    /** The whole app, with the Full-app limit chips (time limit or hard block). */
    WHOLE_APP("app");

    companion object {
        fun fromKey(key: String?): YouTubeMode? = entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * Study topics for YouTube's Study-only mode. A video is allowed when its title, channel or
 * the text around them on the watch page contains any topic as a whole word or phrase.
 */
data class StudySettings(
    val topics: List<String> = DEFAULT_TOPICS,
) {
    companion object {
        val DEFAULT_TOPICS = listOf(
            "lecture", "lectures", "tutorial", "course", "class", "lesson", "explained", "how to",
            "math", "physics", "chemistry", "biology", "engineering", "programming", "coding",
            "python", "java", "kotlin", "c++", "embedded", "electronics", "data structures",
            "algorithms", "machine learning", "statistics", "calculus", "linear algebra",
            "gre", "toefl", "ielts", "jlpt", "japanese", "nptel", "mit opencourseware",
            "khan academy", "freecodecamp", "crash course", "study with me",
        )
    }
}

/** The dashboard chips. CUSTOM uses [SurfacePolicy.customMinutes]. */
enum class LimitMode(val storageKey: String, val presetMinutes: Int?) {
    OFF("off", null),
    MIN_15("15m", 15),
    MIN_30("30m", 30),
    CUSTOM("custom", null),
    HARD_BLOCK("hard", null);

    val isActive: Boolean get() = this != OFF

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
    /** The user's own daily limit, used when [mode] is CUSTOM. */
    val customMinutes: Int = DEFAULT_CUSTOM_MINUTES,
) {
    init {
        require(lastActiveMode != LimitMode.OFF) { "lastActiveMode must be a real limit" }
    }

    /** Daily allowance in minutes, or null for OFF / HARD_BLOCK. */
    val limitMinutes: Int?
        get() = when (mode) {
            LimitMode.CUSTOM -> customMinutes
            else -> mode.presetMinutes
        }

    companion object {
        const val DEFAULT_CUSTOM_MINUTES = 45
        const val MIN_CUSTOM_MINUTES = 5
        const val MAX_CUSTOM_MINUTES = 240
    }
}

data class OverlayModules(
    val sessionTelemetry: Boolean = true,
    val holdToPeek: Boolean = true,
    val frostedGlass: Boolean = false,
    /** Mute media volume while any ARC card is on screen (covered Reels keep playing). */
    val silenceMedia: Boolean = true,
)

/**
 * Emergency pass: unlocks every ARC block for [minutes], at most [usesPerDay] times a day
 * (0 = unlimited). [activeUntil] is wall-clock epoch millis; [usedDay]/[usedCount] track today.
 */
data class EmergencyPass(
    val enabled: Boolean = true,
    val minutes: Int = 5,
    val usesPerDay: Int = 3,
    val activeUntil: Long = 0L,
    val usedDay: Long = 0L,
    val usedCount: Int = 0,
) {
    fun isActive(nowWall: Long): Boolean = nowWall < activeUntil

    /** Passes left today; null means unlimited. */
    fun usesLeft(today: Long): Int? {
        if (usesPerDay == 0) return null
        val used = if (usedDay == today) usedCount else 0
        return (usesPerDay - used).coerceAtLeast(0)
    }

    fun canStart(today: Long, nowWall: Long): Boolean =
        enabled && !isActive(nowWall) && (usesLeft(today)?.let { it > 0 } ?: true)

    companion object {
        const val MIN_MINUTES = 1
        const val MAX_MINUTES = 30
        val USES_CHOICES = listOf(1, 3, 5, 0)
    }
}

data class ArcSettings(
    val policies: Map<PolicyKey, SurfacePolicy>,
    val modules: OverlayModules,
    val emergency: EmergencyPass = EmergencyPass(),
    /** Reels a friend sends in DMs count as DMs instead of Reels. Off = they are blocked as Reels. */
    val allowReelsFromChats: Boolean = false,
    val youtubeMode: YouTubeMode = YouTubeMode.OFF,
    val study: StudySettings = StudySettings(),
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
        fun of(policy: SurfacePolicy, usedMillis: Long): BlockStatus {
            if (policy.mode == LimitMode.OFF) return Allowed
            if (policy.mode == LimitMode.HARD_BLOCK) return Blocked("HARD BLOCK")
            val minutes = policy.limitMinutes ?: return Allowed
            return if (usedMillis >= minutes * 60_000L) Blocked("${minutes}M USED TODAY") else Allowed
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
    /** Android's floating accessibility button is showing ARC's icon on every screen. */
    val shortcutBubbleOn: Boolean = false,
    /** ARC crashed since the report was last copied. */
    val crashed: Boolean = false,
)
