package com.arc.app.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.arc.app.core.model.ArcSettings
import com.arc.app.core.model.DailyUsage
import com.arc.app.core.model.EmergencyPass
import com.arc.app.core.model.LimitMode
import com.arc.app.core.model.OverlayModules
import com.arc.app.core.model.PolicyKey
import com.arc.app.core.model.StudySettings
import com.arc.app.core.model.Surface
import com.arc.app.core.model.YouTubeMode
import com.arc.app.core.model.SurfacePolicy
import com.arc.app.core.model.TargetCatalog
import com.arc.app.core.time.LocalDay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/** One DataStore per process; the dashboard and the accessibility service share it. */
private val Context.arcDataStore: DataStore<Preferences> by preferencesDataStore(name = "arc")

/**
 * Settings (written by the dashboard) and daily usage (written by the service) in one
 * Preferences DataStore. Each writer only touches its own keys, and `edit {}` is atomic,
 * so the two never clobber each other.
 */
class ArcRepository(context: Context) {

    private val store: DataStore<Preferences> = context.applicationContext.arcDataStore

    private val prefs: Flow<Preferences> = store.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val settings: Flow<ArcSettings> = prefs.map(::readSettings).distinctUntilChanged()

    /**
     * Raw stored usage. A stale day is returned as-is; use [DailyUsage.epochDay] or
     * [usageFor] to normalise it to "today".
     */
    val storedUsage: Flow<DailyUsage> = prefs.map(::readUsage).distinctUntilChanged()

    suspend fun currentUsage(): DailyUsage = usageFor(LocalDay.today(), storedUsage.first())

    suspend fun setMode(key: PolicyKey, mode: LimitMode) {
        store.edit { p ->
            p[modeKey(key)] = mode.storageKey
            if (mode.isActive) p[lastActiveKey(key)] = mode.storageKey
        }
    }

    /** Sets the user's own daily limit and selects it. */
    suspend fun setCustomMinutes(key: PolicyKey, minutes: Int) {
        val clamped = minutes.coerceIn(SurfacePolicy.MIN_CUSTOM_MINUTES, SurfacePolicy.MAX_CUSTOM_MINUTES)
        store.edit { p ->
            p[customKey(key)] = clamped
            p[modeKey(key)] = LimitMode.CUSTOM.storageKey
            p[lastActiveKey(key)] = LimitMode.CUSTOM.storageKey
        }
    }

    /**
     * YouTube's mode. Whole-app is enforced through the YouTube FULL_APP policy, so choosing
     * it switches that policy on (to its last limit, hard block by default) and leaving it
     * switches the policy off.
     */
    suspend fun setYouTubeMode(mode: YouTubeMode) {
        val fullApp = PolicyKey(TargetCatalog.YOUTUBE_PACKAGE, Surface.FULL_APP)
        store.edit { p ->
            p[KEY_YT_MODE] = mode.storageKey
            val current = readPolicy(p, fullApp)
            p[modeKey(fullApp)] =
                (if (mode == YouTubeMode.WHOLE_APP) current.lastActiveMode else LimitMode.OFF).storageKey
        }
    }

    suspend fun setStudyTopics(topics: List<String>) {
        val clean = topics.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        store.edit { it[KEY_STUDY_TOPICS] = clean.joinToString("\n") }
    }

    suspend fun setAllowReelsFromChats(allowed: Boolean) {
        store.edit { it[KEY_REELS_FROM_CHATS] = allowed }
    }

    suspend fun updateEmergencyConfig(enabled: Boolean? = null, minutes: Int? = null, usesPerDay: Int? = null) {
        store.edit { p ->
            enabled?.let { p[KEY_EMERGENCY_ON] = it }
            minutes?.let { p[KEY_EMERGENCY_MIN] = it.coerceIn(EmergencyPass.MIN_MINUTES, EmergencyPass.MAX_MINUTES) }
            usesPerDay?.let { p[KEY_EMERGENCY_USES] = it.coerceAtLeast(0) }
            if (enabled == false) p[KEY_EMERGENCY_UNTIL] = 0L
        }
    }

    /**
     * Starts an emergency pass if one is allowed right now. Atomic, so the card and the
     * dashboard can't double-spend a pass. Returns true if a pass started.
     */
    suspend fun startEmergency(nowWall: Long = System.currentTimeMillis()): Boolean {
        var started = false
        store.edit { p ->
            val pass = readEmergency(p)
            val today = LocalDay.today()
            if (!pass.canStart(today, nowWall)) return@edit
            val usedToday = if (pass.usedDay == today) pass.usedCount else 0
            p[KEY_EMERGENCY_UNTIL] = nowWall + pass.minutes * 60_000L
            p[KEY_EMERGENCY_DAY] = today
            p[KEY_EMERGENCY_COUNT] = usedToday + 1
            started = true
        }
        return started
    }

    suspend fun endEmergency() {
        store.edit { it[KEY_EMERGENCY_UNTIL] = 0L }
    }

    /** Switch semantics: ON restores the last real limit, OFF parks it. */
    suspend fun setEnabled(key: PolicyKey, enabled: Boolean) {
        store.edit { p ->
            val current = readPolicy(p, key)
            p[modeKey(key)] = (if (enabled) current.lastActiveMode else LimitMode.OFF).storageKey
        }
    }

    suspend fun updateModules(transform: (OverlayModules) -> OverlayModules) {
        store.edit { p ->
            val next = transform(readModules(p))
            p[KEY_TELEMETRY] = next.sessionTelemetry
            p[KEY_PEEK] = next.holdToPeek
            p[KEY_FROST] = next.frostedGlass
            p[KEY_SILENCE] = next.silenceMedia
        }
    }

    suspend fun writeUsage(usage: DailyUsage) {
        store.edit { p ->
            // Drop yesterday's counters so the file never grows.
            p.asMap().keys.filter { it.name.startsWith(USAGE_PREFIX) }.forEach { p -= it }
            p[KEY_USAGE_DAY] = usage.epochDay
            usage.millis.forEach { (key, ms) -> p[usageKey(key)] = ms }
        }
    }

    // ---- mapping ----------------------------------------------------------------------------

    private fun readSettings(p: Preferences): ArcSettings {
        val policies = TargetCatalog.all.flatMap { target ->
            target.surfaces.map { spec ->
                val key = PolicyKey(target.packageName, spec.surface)
                key to readPolicy(p, key)
            }
        }.toMap()
        return ArcSettings(
            policies = policies,
            modules = readModules(p),
            emergency = readEmergency(p),
            allowReelsFromChats = p[KEY_REELS_FROM_CHATS] ?: false,
            youtubeMode = YouTubeMode.fromKey(p[KEY_YT_MODE]) ?: YouTubeMode.OFF,
            study = p[KEY_STUDY_TOPICS]
                ?.split('\n')
                ?.filter { it.isNotBlank() }
                ?.let { StudySettings(topics = it) }
                ?: StudySettings(),
        )
    }

    private fun readEmergency(p: Preferences): EmergencyPass {
        val d = EmergencyPass()
        return EmergencyPass(
            enabled = p[KEY_EMERGENCY_ON] ?: d.enabled,
            minutes = p[KEY_EMERGENCY_MIN] ?: d.minutes,
            usesPerDay = p[KEY_EMERGENCY_USES] ?: d.usesPerDay,
            activeUntil = p[KEY_EMERGENCY_UNTIL] ?: 0L,
            usedDay = p[KEY_EMERGENCY_DAY] ?: 0L,
            usedCount = p[KEY_EMERGENCY_COUNT] ?: 0,
        )
    }

    private fun readPolicy(p: Preferences, key: PolicyKey): SurfacePolicy {
        val fallback = TargetCatalog.defaultPolicy(key)
        val mode = LimitMode.fromKey(p[modeKey(key)]) ?: fallback.mode
        val last = LimitMode.fromKey(p[lastActiveKey(key)])?.takeIf { it.isActive } ?: fallback.lastActiveMode
        val custom = (p[customKey(key)] ?: fallback.customMinutes)
            .coerceIn(SurfacePolicy.MIN_CUSTOM_MINUTES, SurfacePolicy.MAX_CUSTOM_MINUTES)
        return SurfacePolicy(mode = mode, lastActiveMode = last, customMinutes = custom)
    }

    private fun readModules(p: Preferences): OverlayModules {
        val d = OverlayModules()
        return OverlayModules(
            sessionTelemetry = p[KEY_TELEMETRY] ?: d.sessionTelemetry,
            holdToPeek = p[KEY_PEEK] ?: d.holdToPeek,
            frostedGlass = p[KEY_FROST] ?: d.frostedGlass,
            silenceMedia = p[KEY_SILENCE] ?: d.silenceMedia,
        )
    }

    private fun readUsage(p: Preferences): DailyUsage {
        val day = p[KEY_USAGE_DAY] ?: return DailyUsage.empty(LocalDay.today())
        val millis = TargetCatalog.all.flatMap { target ->
            target.surfaces.mapNotNull { spec ->
                val key = PolicyKey(target.packageName, spec.surface)
                p[usageKey(key)]?.let { key to it }
            }
        }.toMap()
        return DailyUsage(day, millis)
    }

    companion object {
        private const val USAGE_PREFIX = "usage."
        private val KEY_USAGE_DAY = longPreferencesKey("usage_day")
        private val KEY_TELEMETRY = booleanPreferencesKey("module.telemetry")
        private val KEY_PEEK = booleanPreferencesKey("module.peek")
        private val KEY_FROST = booleanPreferencesKey("module.frost")
        private val KEY_SILENCE = booleanPreferencesKey("module.silence")
        private val KEY_REELS_FROM_CHATS = booleanPreferencesKey("reels_from_chats")
        private val KEY_YT_MODE = stringPreferencesKey("youtube.mode")
        private val KEY_STUDY_TOPICS = stringPreferencesKey("study.topics")
        private val KEY_EMERGENCY_ON = booleanPreferencesKey("emergency.enabled")
        private val KEY_EMERGENCY_MIN = intPreferencesKey("emergency.minutes")
        private val KEY_EMERGENCY_USES = intPreferencesKey("emergency.uses_per_day")
        private val KEY_EMERGENCY_UNTIL = longPreferencesKey("emergency.active_until")
        private val KEY_EMERGENCY_DAY = longPreferencesKey("emergency.used_day")
        private val KEY_EMERGENCY_COUNT = intPreferencesKey("emergency.used_count")

        private fun modeKey(key: PolicyKey) = stringPreferencesKey("policy.${key.storageId}")
        private fun lastActiveKey(key: PolicyKey) = stringPreferencesKey("policy_last.${key.storageId}")
        private fun customKey(key: PolicyKey) = intPreferencesKey("policy_custom.${key.storageId}")
        private fun usageKey(key: PolicyKey) = longPreferencesKey("$USAGE_PREFIX${key.storageId}")

        /** Midnight reset: usage recorded on another day counts as zero today. */
        fun usageFor(today: Long, stored: DailyUsage): DailyUsage =
            if (stored.epochDay == today) stored else DailyUsage.empty(today)
    }
}
