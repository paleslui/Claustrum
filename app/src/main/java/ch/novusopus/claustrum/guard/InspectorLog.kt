package ch.novusopus.claustrum.guard

/**
 * The Inspector's list: the last [keep] entries, newest first. Pure (no
 * Android), so what it notes and drops is unit-tested; [Inspector] wraps it
 * with the switch.
 *
 * A window is noted again only when something that matters for calibrating
 * changed (class, titles, address bar, matching rules, verdict, or, outside
 * browsers, its view IDs) since the guard's previous look. Not just since the
 * last entry: with two windows on screen that would note both on every look.
 * Browsers' view IDs don't count as a change, since pages can bring their own.
 */
class InspectorLog(private val keep: Int = KEEP) {
    private val lines = ArrayDeque<String>()
    private var previousLook = emptySet<String>()
    private var thisLook = mutableSetOf<String>()
    private var lastLine: String? = null

    /** Bumped on every change, so the screen redraws only when there's something new. */
    var version = 0L
        private set

    /** The guard starts looking at the screen again. */
    fun beginLook() {
        previousLook = thisLook
        thisLook = mutableSetOf()
    }

    fun window(window: WindowSnapshot, url: String?, matches: List<Screen>, verdict: String?, time: String) {
        val isBrowser = DetectionRules.browser(window.pkg) != null
        val signature = listOf(
            window.pkg, window.className, window.titles, url, matches, verdict,
            if (isBrowser) null else window.ids.keys.sorted(),
        ).toString()
        thisLook += signature
        if (signature in previousLook) return
        add(time, describe(window, url, matches, verdict))
    }

    /** A line about the guard's reading of something (a browser's address), unless it's the same as the last such line. */
    fun changed(line: String, time: String) {
        if (line == lastLine) return
        lastLine = line
        add(time, line)
    }

    fun lines(): List<String> = lines.toList()

    fun clear() {
        lines.clear()
        previousLook = emptySet()
        thisLook = mutableSetOf()
        lastLine = null
        version++
    }

    private fun add(time: String, line: String) {
        lines.addFirst("$time $line")
        while (lines.size > keep) lines.removeLast()
        version++
    }

    companion object {
        const val KEEP = 200
        /** Enough for any screen the rules look at; a long list of web page IDs is cut. */
        const val MAX_IDS = 120

        /**
         * Package, class, titles, address bar, matching rules and view IDs,
         * grouped by their prefix ("org.chromium.chrome:id/" = url_bar, …).
         * No other texts: they'd be whatever the app shows.
         */
        fun describe(window: WindowSnapshot, url: String?, matches: List<Screen>, verdict: String?): String = buildString {
            append("pkg=").append(window.pkg)
            append(" class=").append(window.className)
            append("\n  titles=").append(window.titles)
            if (url != null) append("\n  url=").append(url)
            if (matches.isNotEmpty()) append("\n  rules=").append(matches)
            if (verdict != null) append(" → ").append(verdict)
            val ids = window.ids.keys.sorted()
            if (ids.isEmpty()) {
                append("\n  ids: keine")
            } else {
                ids.take(MAX_IDS).groupBy { prefixOf(it) }.forEach { (prefix, group) ->
                    append("\n  ids ").append(prefix.ifEmpty { "(ohne Präfix)" }).append(" = ")
                    append(group.joinToString(", ") { it.removePrefix(prefix) })
                }
                if (ids.size > MAX_IDS) append("\n  … und ").append(ids.size - MAX_IDS).append(" weitere")
            }
        }

        private fun prefixOf(id: String): String {
            val at = id.indexOf(":id/")
            return if (at < 0) "" else id.substring(0, at + 4)
        }
    }
}
