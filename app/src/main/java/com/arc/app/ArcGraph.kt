package com.arc.app

import android.app.Application
import android.content.Context
import com.arc.app.core.data.ArcRepository
import com.arc.app.core.audio.AudioPulse
import com.arc.app.core.diag.Diagnostics
import com.arc.app.core.model.SessionTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class ArcApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnostics.install(this)
    }
}

/**
 * Tiny service locator shared by the dashboard and the accessibility service (same process).
 * Deliberately not a DI framework: three singletons don't need one.
 */
class ArcGraph private constructor(app: Context) {

    val repository = ArcRepository(app)

    /** Outlives the service; used for final usage flushes when the service is torn down. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Shared audio waveform source (overlay + dashboard preview), ref-counted. */
    val audio = AudioPulse(app)

    /** Published by the accessibility service, observed by the dashboard. */
    val serviceRunning = MutableStateFlow(false)
    val liveTelemetry = MutableStateFlow(SessionTelemetry())

    companion object {
        @Volatile
        private var instance: ArcGraph? = null

        fun get(context: Context): ArcGraph =
            instance ?: synchronized(this) {
                instance ?: ArcGraph(context.applicationContext).also { instance = it }
            }
    }
}
