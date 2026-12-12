package com.sneha.videotracker

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Crash log shown in Settings > About and crash log: uncaught JVM exceptions (written before the app dies), native
 * crashes and ANRs read from Android's exit records on the next start (Android 11+), and the native breadcrumb
 * (what the speech engine was doing when the process died). Kept to the newest ~200 KB.
 */
object CrashLog {
    private var file: File? = null
    private var ctx: Context? = null
    private const val MAX = 200_000

    fun install(c: Context) {
        ctx = c.applicationContext
        file = File(c.filesDir, "crashlog.txt")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { append("CRASH (Java) in thread ${t.name}", e.stackTraceToString()) }
            prev?.uncaughtException(t, e)
        }
        runCatching { readExitReasons(c) }
    }

    fun note(title: String, e: Throwable?) = runCatching { append(title, e?.stackTraceToString().orEmpty().take(4000)) }

    fun text(): String = file?.takeIf { it.exists() }?.readText().orEmpty()
    fun clear() { file?.delete(); ctx?.getSharedPreferences("crashlog", 0)?.edit()?.putLong("seen", System.currentTimeMillis())?.apply() }

    @Synchronized private fun append(title: String, body: String) {
        val f = file ?: return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        val entry = "=== $stamp · $title · v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n$body\n\n"
        val all = (entry + (if (f.exists()) f.readText() else "")).take(MAX)
        f.writeText(all)
    }

    private fun readExitReasons(c: Context) {
        val crumb = File(c.filesDir, "native-breadcrumb.txt")
        val crumbText = crumb.takeIf { it.exists() }?.readText()
        crumb.delete()
        if (Build.VERSION.SDK_INT < 30) { crumbText?.let { append("Previous run ended during a native call", it) }; return }
        val prefs = c.getSharedPreferences("crashlog", 0)
        val seen = prefs.getLong("seen", 0L)
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val exits = am.getHistoricalProcessExitReasons(c.packageName, 0, 5).filter { it.timestamp > seen }
        var newest = seen
        for (e in exits.sortedBy { it.timestamp }) {
            newest = maxOf(newest, e.timestamp)
            val interesting = e.reason in setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
                ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE)
            if (!interesting) continue
            val trace = runCatching { e.traceInputStream?.use { it.readBytes() } }.getOrNull()
            val traceText = trace?.let { bytes ->
                if (e.reason == ApplicationExitInfo.REASON_ANR) String(bytes).take(20_000)
                else printable(bytes).take(20_000) // native: tombstone protobuf; keep the readable parts (signal, abort message, backtrace frames)
            }
            val body = buildString {
                appendLine("Reason: ${reasonName(e.reason)} · status/signal ${e.status} · importance ${e.importance}")
                appendLine("When: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(e.timestamp))}")
                e.description?.let { appendLine("Description: $it") }
                appendLine("Memory: pss ${e.pss / 1024} MB, rss ${e.rss / 1024} MB")
                if (crumbText != null) appendLine("Speech engine was running: $crumbText")
                traceText?.let { appendLine("Trace:"); appendLine(it) }
            }
            append("Previous run ended: ${reasonName(e.reason)}", body)
        }
        if (exits.isEmpty() && crumbText != null) append("Previous run ended during a native call", crumbText)
        prefs.edit().putLong("seen", newest).apply()
    }

    /** Readable ASCII runs (length >= 4) from a binary blob, one per line. */
    fun printable(b: ByteArray): String {
        val out = StringBuilder(); val cur = StringBuilder()
        for (x in b) { val ch = x.toInt() and 0xff
            if (ch in 0x20..0x7e) cur.append(ch.toChar()) else { if (cur.length >= 4) out.append(cur).append('\n'); cur.setLength(0) } }
        if (cur.length >= 4) out.append(cur)
        return out.toString()
    }

    fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "Java crash"; ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"; ApplicationExitInfo.REASON_LOW_MEMORY -> "killed for low memory"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by signal"; ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "start-up failure"
        else -> "reason $r"
    }
}
