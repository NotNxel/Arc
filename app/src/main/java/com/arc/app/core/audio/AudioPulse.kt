package com.arc.app.core.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Source for the overlay's monochrome waveform, in three tiers:
 *
 *  1. LIVE — `android.media.audiofx.Visualizer` on the output mix (session 0). Needs the
 *     RECORD_AUDIO runtime grant (the dashboard asks for it). The microphone is never opened.
 *  2. PLAYBACK — no grant, or the OEM blocks session-0 capture: if `AudioManager.isMusicActive`,
 *     a procedural wave is synthesised so the line still breathes with playback state.
 *  3. IDLE — silence: all zeros, which the UI draws as a clean 1dp hairline.
 *
 * Ref-counted and main-thread only; it runs only while an overlay or the dashboard preview
 * holds it.
 */
class AudioPulse(private val context: Context) {

    enum class Source { IDLE, LIVE, PLAYBACK }

    private val _wave = MutableStateFlow(FloatArray(BINS))
    /** [BINS] signed samples in -1..1. A new array instance per frame. */
    val wave: StateFlow<FloatArray> = _wave

    private val _source = MutableStateFlow(Source.IDLE)
    val source: StateFlow<Source> = _source

    private val main = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var refs = 0
    private var visualizer: Visualizer? = null
    private var lastVisualizerAttemptAt = 0L
    private var lastLiveSignalAt = 0L
    private var phase = 0f
    private var envelope = 0f
    private var envelopeTarget = 0.5f

    private val ticker = object : Runnable {
        override fun run() {
            step()
            main.postDelayed(this, FRAME_MS)
        }
    }

    @MainThread
    fun acquire() {
        if (refs++ == 0) {
            ensureVisualizer()
            main.post(ticker)
        }
    }

    @MainThread
    fun release() {
        if (refs == 0) return
        if (--refs == 0) {
            main.removeCallbacks(ticker)
            releaseVisualizer()
            _source.value = Source.IDLE
            _wave.value = FloatArray(BINS)
        }
    }

    fun hasCaptureGrant(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ---- frame loop -----------------------------------------------------------------------------

    private fun step() {
        val now = SystemClock.uptimeMillis()
        if (visualizer == null && now - lastVisualizerAttemptAt > RETRY_MS) ensureVisualizer()

        val liveHealthy = visualizer != null && now - lastLiveSignalAt < LIVE_STALE_MS
        val playing = audioManager?.isMusicActive == true
        when {
            liveHealthy -> _source.value = Source.LIVE // frames arrive from the capture callback
            playing -> {
                _source.value = Source.PLAYBACK
                _wave.value = synthesize()
            }
            else -> {
                _source.value = Source.IDLE
                envelope = 0f
                if (_wave.value.any { it != 0f }) _wave.value = FloatArray(BINS)
            }
        }
    }

    /** Three detuned sines under a wandering envelope — reads as "something is playing". */
    private fun synthesize(): FloatArray {
        if (Random.nextFloat() < 0.06f) envelopeTarget = 0.25f + Random.nextFloat() * 0.6f
        envelope += (envelopeTarget - envelope) * 0.08f
        phase += 0.16f
        return FloatArray(BINS) { i ->
            val x = i.toFloat() / (BINS - 1)
            val v = 0.62f * sin(2f * PI.toFloat() * 2.5f * x + phase) +
                0.28f * sin(2f * PI.toFloat() * 6.0f * x - phase * 1.7f) +
                0.10f * sin(2f * PI.toFloat() * 13f * x + phase * 2.9f)
            v * envelope
        }
    }

    // ---- Visualizer -----------------------------------------------------------------------------

    private val captureListener = object : Visualizer.OnDataCaptureListener {
        override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
            if (waveform != null && waveform.size >= BINS) onWaveform(waveform)
        }

        override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) = Unit
    }

    private fun onWaveform(bytes: ByteArray) {
        // Unsigned 8-bit PCM, 128 == silence. Decimate to BINS points (oscilloscope look).
        val stride = bytes.size / BINS
        val out = FloatArray(BINS)
        var peak = 0f
        for (b in 0 until BINS) {
            val s = ((bytes[b * stride].toInt() and 0xFF) - 128) / 128f
            out[b] = s
            peak = max(peak, abs(s))
        }
        if (peak < SILENCE_PEAK) {
            // A healthy-but-silent capture still counts as "live" so we don't fall back to synth.
            if (audioManager?.isMusicActive != true) lastLiveSignalAt = SystemClock.uptimeMillis()
            _wave.value = FloatArray(BINS)
            return
        }
        lastLiveSignalAt = SystemClock.uptimeMillis()
        val gain = 0.9f / max(peak, 0.35f) // gentle AGC: quiet audio stays small, loud never clips
        for (i in out.indices) out[i] *= gain
        _wave.value = out
    }

    private fun ensureVisualizer() {
        lastVisualizerAttemptAt = SystemClock.uptimeMillis()
        if (visualizer != null || !hasCaptureGrant()) return
        visualizer = try {
            Visualizer(0).apply {
                setEnabled(false)
                val range = Visualizer.getCaptureSizeRange()
                setCaptureSize(CAPTURE_SIZE.coerceIn(range[0], range[1]))
                setDataCaptureListener(captureListener, Visualizer.getMaxCaptureRate(), true, false)
                setEnabled(true)
            }
        } catch (_: Throwable) {
            null // Unsupported on this device / blocked by OEM: PLAYBACK tier takes over.
        }
    }

    private fun releaseVisualizer() {
        visualizer?.let {
            try {
                it.setEnabled(false)
                it.release()
            } catch (_: Throwable) {
            }
        }
        visualizer = null
    }

    companion object {
        const val BINS = 64
        private const val CAPTURE_SIZE = 512
        private const val FRAME_MS = 33L
        private const val RETRY_MS = 5_000L
        private const val LIVE_STALE_MS = 1_500L
        private const val SILENCE_PEAK = 0.02f
    }
}
