package com.arc.app.ui.dashboard

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.arc.app.ArcGraph
import com.arc.app.core.data.ArcRepository
import com.arc.app.core.diag.Diagnostics
import com.arc.app.core.model.AppState
import com.arc.app.core.model.LimitMode
import com.arc.app.core.model.OverlayModules
import com.arc.app.core.model.PolicyKey
import com.arc.app.core.model.TargetCatalog
import com.arc.app.core.model.YouTubeMode
import com.arc.app.core.time.LocalDay
import com.arc.app.core.util.AccessibilityStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DashboardViewModel(app: Application) : AndroidViewModel(app) {

    private val graph = ArcGraph.get(app)
    private val repo = graph.repository
    private val resumes = MutableStateFlow(0)

    /** Re-evaluates "today" so the counters visibly reset at midnight while the app is open. */
    private val today = flow {
        while (true) {
            emit(LocalDay.today())
            delay(30_000L)
        }
    }.distinctUntilChanged()

    private val usageToday = combine(repo.storedUsage, today) { stored, day -> ArcRepository.usageFor(day, stored) }

    private val system = combine(
        AccessibilityStatus.enabledFlow(app),
        graph.serviceRunning,
        resumes,
    ) { enabled, running, _ -> Triple(enabled, running, environmentChecks()) }

    private data class EnvChecks(val installed: Boolean, val audio: Boolean, val bubble: Boolean, val crashed: Boolean)

    val state: StateFlow<AppState> = combine(
        repo.settings,
        usageToday,
        system,
        graph.liveTelemetry,
    ) { settings, usage, (enabled, running, checks), telemetry ->
        AppState(
            settings = settings,
            usage = usage,
            serviceEnabled = enabled,
            serviceRunning = running,
            targetInstalled = checks.installed,
            audioCaptureGranted = checks.audio,
            telemetry = telemetry,
            shortcutBubbleOn = checks.bubble,
            crashed = checks.crashed,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), AppState())

    /** Permissions and installs can change while ARC is in the background. */
    fun onResume() = resumes.update { it + 1 }

    fun setMode(key: PolicyKey, mode: LimitMode) {
        viewModelScope.launch { repo.setMode(key, mode) }
    }

    fun setEnabled(key: PolicyKey, enabled: Boolean) {
        viewModelScope.launch { repo.setEnabled(key, enabled) }
    }

    fun updateModules(transform: (OverlayModules) -> OverlayModules) {
        viewModelScope.launch { repo.updateModules(transform) }
    }

    fun setCustomMinutes(key: PolicyKey, minutes: Int) {
        viewModelScope.launch { repo.setCustomMinutes(key, minutes) }
    }

    fun setYouTubeMode(mode: YouTubeMode) {
        viewModelScope.launch { repo.setYouTubeMode(mode) }
    }

    fun setStudyTopics(topics: List<String>) {
        viewModelScope.launch { repo.setStudyTopics(topics) }
    }

    fun setAllowReelsFromChats(allowed: Boolean) {
        viewModelScope.launch { repo.setAllowReelsFromChats(allowed) }
    }

    fun setEmergency(enabled: Boolean? = null, minutes: Int? = null, usesPerDay: Int? = null) {
        viewModelScope.launch { repo.updateEmergencyConfig(enabled, minutes, usesPerDay) }
    }

    /** Debug report for the clipboard. Copying it also clears the "crashed" banner. */
    fun buildReport(): String {
        val s = state.value
        val extra = buildString {
            append("service enabled=").append(s.serviceEnabled).append(" running=").append(s.serviceRunning).append('\n')
            append("modules ").append(s.settings.modules).append('\n')
            append("youtube ").append(s.settings.youtubeMode).append(" topics=").append(s.settings.study.topics.size).append('\n')
            s.settings.policies.forEach { (k, p) -> append("policy ").append(k.storageId).append('=').append(p.mode).append('\n') }
            append("emergency ").append(s.settings.emergency).append('\n')
            append("usage ").append(s.usage.millis.mapKeys { it.key.storageId }).append('\n')
        }
        val text = Diagnostics.report(getApplication(), extra)
        Diagnostics.clearCrash()
        onResume()
        return text
    }

    fun startEmergency() {
        viewModelScope.launch { repo.startEmergency() }
    }

    fun endEmergency() {
        viewModelScope.launch { repo.endEmergency() }
    }

    private fun environmentChecks(): EnvChecks {
        val app = getApplication<Application>()
        val installed = try {
            if (Build.VERSION.SDK_INT >= 33) {
                app.packageManager.getPackageInfo(TargetCatalog.INSTAGRAM_PACKAGE, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                app.packageManager.getPackageInfo(TargetCatalog.INSTAGRAM_PACKAGE, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        return EnvChecks(
            installed = installed,
            audio = graph.audio.hasCaptureGrant(),
            bubble = AccessibilityStatus.isShortcutButtonOn(app),
            crashed = Diagnostics.hasCrash(),
        )
    }
}
