package com.arc.app.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.arc.app.core.model.ArcSettings
import com.arc.app.core.model.DailyUsage
import com.arc.app.core.model.LimitMode
import com.arc.app.core.model.OverlayModules
import com.arc.app.core.model.PolicyKey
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
        return ArcSettings(policies = policies, modules = readModules(p))
    }

    private fun readPolicy(p: Preferences, key: PolicyKey): SurfacePolicy {
        val fallback = TargetCatalog.defaultPolicy(key)
        val mode = LimitMode.fromKey(p[modeKey(key)]) ?: fallback.mode
        val last = LimitMode.fromKey(p[lastActiveKey(key)])?.takeIf { it.isActive } ?: fallback.lastActiveMode
        return SurfacePolicy(mode = mode, lastActiveMode = last)
    }

    private fun readModules(p: Preferences): OverlayModules {
        val d = OverlayModules()
        return OverlayModules(
            sessionTelemetry = p[KEY_TELEMETRY] ?: d.sessionTelemetry,
            holdToPeek = p[KEY_PEEK] ?: d.holdToPeek,
            frostedGlass = p[KEY_FROST] ?: d.frostedGlass,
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

        private fun modeKey(key: PolicyKey) = stringPreferencesKey("policy.${key.storageId}")
        private fun lastActiveKey(key: PolicyKey) = stringPreferencesKey("policy_last.${key.storageId}")
        private fun usageKey(key: PolicyKey) = longPreferencesKey("$USAGE_PREFIX${key.storageId}")

        /** Midnight reset: usage recorded on another day counts as zero today. */
        fun usageFor(today: Long, stored: DailyUsage): DailyUsage =
            if (stored.epochDay == today) stored else DailyUsage.empty(today)
    }
}
