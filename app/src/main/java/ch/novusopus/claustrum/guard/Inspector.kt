package ch.novusopus.claustrum.guard

import android.content.Context
import ch.novusopus.claustrum.Locker
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * For calibrating [DetectionRules] on the phone, in either build: while on,
 * the guard notes package, class, titles, address bar and view IDs of every
 * window it sees, and what it reads in browsers, in a list of the last
 * [InspectorLog.KEEP] entries shown in the app (main screen › Inspector,
 * with "Kopieren").
 *
 * Switched on only while Claustrum is unlocked; it goes off at the relock
 * ([Locker.lock]), or at the first look after the window closed without one,
 * and with the process. The list lives in memory only, never on disk or in
 * logcat, and is dropped the moment it goes off. Not even the switch is stored.
 */
object Inspector {
    private val log = InspectorLog()
    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss")
    // Read and written under the log's lock, so no entry can slip in after [stop] emptied it.
    @Volatile private var on = false

    val isOn: Boolean get() = on

    /** Switches it on, if Claustrum is unlocked (or not set up) right now. */
    fun start(context: Context): Boolean {
        if (Locker.isLocked(context)) return false
        synchronized(log) { on = true }
        return true
    }

    /** Off, and everything noted is gone. */
    fun stop() {
        synchronized(log) {
            on = false
            log.clear()
        }
    }

    /** On, and Claustrum still unlocked. Found locked (the relock hasn't run yet): off. */
    fun enabled(context: Context): Boolean {
        if (!on) return false
        if (!Locker.isLocked(context)) return true
        stop()
        return false
    }

    /** The guard starts a look at the screen. */
    fun beginLook() = noting { log.beginLook() }

    fun window(window: WindowSnapshot, self: String, verdict: String?) {
        val url = ScreenMatcher.urlBar(window)
        val matches = ScreenMatcher.allMatches(window, self)
        noting { log.window(window, url, matches, verdict, now()) }
    }

    /** Notes [line] unless it's the same as the last such line (a browser is read twice a second). */
    fun changed(line: String) = noting { log.changed(line, now()) }

    fun lines(): List<String> = synchronized(log) { log.lines() }

    val version: Long get() = synchronized(log) { log.version }

    /** Empties the list; stays on. */
    fun clear() = synchronized(log) { log.clear() }

    private inline fun noting(block: () -> Unit) {
        synchronized(log) { if (on) block() }
    }

    private fun now() = LocalTime.now().format(clock)
}
