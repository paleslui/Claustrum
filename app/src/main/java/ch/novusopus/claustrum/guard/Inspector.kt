package ch.novusopus.claustrum.guard

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import ch.novusopus.claustrum.Store
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Debug builds only: logs package, class, titles, address bar, view IDs and
 * texts of every window the guard sees, and what it reads in browsers (address, host, title), for calibrating [DetectionRules]
 * on the phone. To logcat (`adb logcat -s ClaustrumInspector`) and to a
 * short in-memory list shown in the app. Nothing is written to disk.
 */
object Inspector {
    const val TAG = "ClaustrumInspector"
    private const val KEEP = 300
    private val lines = ArrayDeque<String>()
    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss")
    @Volatile private var lastSignature: String? = null

    fun available(context: Context) = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun enabled(context: Context) = available(context) && Store(context).inspector

    /** Logs [window] if it looks different from the last one logged. */
    fun window(window: WindowSnapshot, self: String, verdict: String?) {
        val url = ScreenMatcher.urlBar(window)
        val matches = ScreenMatcher.allMatches(window, self)
        val signature = listOf(window.pkg, window.className, window.titles, url, matches, verdict).toString()
        if (signature == lastSignature) return
        lastSignature = signature
        log(buildString {
            append("pkg=").append(window.pkg)
            append(" class=").append(window.className)
            append(" titles=").append(window.titles)
            if (url != null) append(" url=").append(url)
            if (matches.isNotEmpty()) append(" rules=").append(matches)
            if (verdict != null) append(" → ").append(verdict)
            append("\n  ids=").append(window.ids.keys.sorted().take(40))
            append("\n  texts=").append(window.texts.take(25))
        })
    }

    fun log(line: String) {
        Log.i(TAG, line)
        synchronized(lines) {
            lines.addFirst("${LocalTime.now().format(clock)} $line")
            while (lines.size > KEEP) lines.removeLast()
        }
    }

    @Volatile private var lastLine: String? = null

    /** Logs [line] unless it's the same as the last one logged this way (a browser read twice a second). */
    fun logChanged(line: String) {
        if (line == lastLine) return
        lastLine = line
        log(line)
    }

    fun lines(): List<String> = synchronized(lines) { lines.toList() }

    fun clear() {
        synchronized(lines) { lines.clear() }
        lastSignature = null
        lastLine = null
    }
}
