package com.arc.app.service

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread

/**
 * ARC can hide a Reel's picture but not stop Instagram's player, so while any ARC card is on
 * screen the media stream is muted, and unmuted shortly after the last card goes away.
 *
 * Uses ADJUST_MUTE / ADJUST_UNMUTE, which keep the user's volume level intact (no permission
 * needed). If the user had already muted media, ARC leaves it alone and never unmutes it.
 * If the user presses volume-up while covered, ARC accepts that until the next new card.
 */
@MainThread
internal class MediaSilencer(context: Context) {

    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var mutedByUs = false
    private val release = Runnable { unmuteNow() }

    /**
     * @param silence at least one card is visible and the module is on
     * @param newCardAppeared a card that wasn't on screen last time just appeared
     */
    fun update(silence: Boolean, newCardAppeared: Boolean) {
        if (silence) {
            main.removeCallbacks(release)
            if (!mutedByUs || newCardAppeared) muteIfAudible()
        } else if (mutedByUs) {
            main.removeCallbacks(release)
            main.postDelayed(release, RELEASE_DELAY_MS)
        }
    }

    fun unmuteNow() {
        main.removeCallbacks(release)
        if (!mutedByUs) return
        mutedByUs = false
        try {
            audio?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
        } catch (_: SecurityException) {
        }
    }

    private fun muteIfAudible() {
        val am = audio ?: return
        try {
            if (am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                // Already silent. If it was the user's own mute, don't claim it.
                return
            }
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            mutedByUs = true
        } catch (_: SecurityException) {
            // Some OEM "do not disturb" modes refuse volume changes; nothing else to do.
        }
    }

    private companion object {
        /** Gap between two Reels scrolling past shouldn't flicker the sound back on. */
        const val RELEASE_DELAY_MS = 700L
    }
}
