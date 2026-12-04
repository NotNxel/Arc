package com.arc.app.core.diag

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.arc.app.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ARC's black box. Because ARC is tested on real phones without a laptop attached, this is how
 * a problem gets from the phone back to the code:
 *
 *  - crashes (any thread) are written to `files/last_crash.txt` before the process dies;
 *  - caught errors and the last scans are kept in small in-memory ring buffers;
 *  - [report] turns all of it into one text block the dashboard copies to the clipboard.
 *
 * Nothing leaves the phone unless the user pastes it somewhere.
 */
object Diagnostics {

    private const val TAG = "ARC/Diag"
    private const val CRASH_FILE = "last_crash.txt"
    private const val MAX_ERRORS = 25
    private const val MAX_SCANS = 40

    private var crashFile: File? = null
    private val errors = ArrayDeque<String>()
    private val scans = ArrayDeque<String>()
    private val scanStats = HashMap<String, LongArray>() // kind -> [count, totalMs, maxMs]
    private val time = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun install(context: Context) {
        val file = File(context.filesDir, CRASH_FILE)
        crashFile = file
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                file.writeText(
                    buildString {
                        append("CRASH ").append(Date()).append(" on thread ").append(thread.name).append('\n')
                        append(stackOf(error))
                        append("\n-- recent errors --\n")
                        synchronized(errors) { errors.forEach { append(it).append('\n') } }
                        append("-- recent scans --\n")
                        synchronized(scans) { scans.forEach { append(it).append('\n') } }
                    },
                )
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** A caught failure: logged, kept for the report, and the app carries on. */
    fun recordError(where: String, error: Throwable) {
        Log.e(TAG, "error in $where", error)
        val line = "${time.format(Date())} $where: ${error.javaClass.simpleName}: ${error.message}\n" +
            stackOf(error).lineSequence().drop(1).take(6).joinToString("\n")
        synchronized(errors) {
            errors.addLast(line)
            while (errors.size > MAX_ERRORS) errors.removeFirst()
        }
    }

    /** One scan of a target app: kind (FULL/PROBE/TRACK), how long it took, what it saw. */
    fun recordScan(kind: String, ms: Long, label: String) {
        synchronized(scans) {
            scans.addLast("${time.format(Date())} $kind ${ms}ms $label")
            while (scans.size > MAX_SCANS) scans.removeFirst()
            val s = scanStats.getOrPut(kind) { LongArray(3) }
            s[0]++
            s[1] += ms
            if (ms > s[2]) s[2] = ms
        }
    }

    fun hasCrash(): Boolean = crashFile?.exists() == true

    fun clearCrash() {
        crashFile?.delete()
    }

    /** The full text block for "Copy report". */
    fun report(context: Context, extra: String): String = buildString {
        append("ARC debug report\n")
        append("app ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
        append("android ").append(Build.VERSION.RELEASE).append(" / sdk ").append(Build.VERSION.SDK_INT).append('\n')
        append("device ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n')
        append("instagram ").append(versionOf(context, "com.instagram.android")).append('\n')
        append("youtube ").append(versionOf(context, "com.google.android.youtube")).append('\n')
        append("uptime ").append(SystemClock.elapsedRealtime() / 60_000).append(" min\n")
        append(extra).append('\n')
        append("\n-- scan timing (count / avg / max ms) --\n")
        synchronized(scans) {
            scanStats.forEach { (kind, s) ->
                val avg = if (s[0] > 0) s[1] / s[0] else 0
                append(kind).append(": ").append(s[0]).append(" / ").append(avg).append(" / ").append(s[2]).append('\n')
            }
            append("\n-- last scans --\n")
            scans.forEach { append(it).append('\n') }
        }
        append("\n-- errors --\n")
        synchronized(errors) {
            if (errors.isEmpty()) append("none\n") else errors.forEach { append(it).append('\n') }
        }
        append("\n-- last crash --\n")
        val crash = crashFile?.takeIf { it.exists() }?.readText()
        append(crash?.take(6_000) ?: "none\n")
    }

    private fun versionOf(context: Context, pkg: String): String = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(pkg, 0).versionName ?: "?"
    } catch (_: PackageManager.NameNotFoundException) {
        "not installed"
    }

    private fun stackOf(error: Throwable): String {
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        return sw.toString()
    }
}
