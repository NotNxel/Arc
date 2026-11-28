package com.arc.app.core.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.arc.app.service.ArcAccessibilityService
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Is ARC's accessibility service switched on in system settings? */
object AccessibilityStatus {

    fun isEnabled(context: Context): Boolean {
        val expected = ComponentName(context, ArcAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        return enabled.split(':').any { entry ->
            ComponentName.unflattenFromString(entry.trim()) == expected
        }
    }

    /** Emits on subscription and whenever the secure setting changes. */
    fun enabledFlow(context: Context): Flow<Boolean> = callbackFlow {
        val uri: Uri = Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(isEnabled(context))
            }
        }
        context.contentResolver.registerContentObserver(uri, false, observer)
        trySend(isEnabled(context))
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }.distinctUntilChanged()

    /**
     * Android 12+ often switches on the accessibility *shortcut* for a newly enabled service,
     * which shows a floating button with the app's icon on every screen. ARC never uses it.
     * Returns false if the setting can't be read on this device.
     */
    fun isShortcutButtonOn(context: Context): Boolean = try {
        val expected = ComponentName(context, ArcAccessibilityService::class.java)
        val targets = Settings.Secure.getString(context.contentResolver, "accessibility_button_targets").orEmpty()
        targets.split(':').any { entry ->
            val name = ComponentName.unflattenFromString(entry.trim())
            name == expected || entry.trim() == expected.flattenToShortString()
        }
    } catch (_: SecurityException) {
        false
    }

    fun settingsIntent(): Intent =
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Android 13+ blocks accessibility for sideloaded APKs until "Allow restricted settings". */
    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
