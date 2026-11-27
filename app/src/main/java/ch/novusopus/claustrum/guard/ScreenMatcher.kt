package ch.novusopus.claustrum.guard

/**
 * What the guard saw of one window: plain data, built from the accessibility
 * tree by the service, so that matching it against [DetectionRules] is testable.
 */
data class WindowSnapshot(
    val pkg: String,
    /** From the last "window state changed" event for this window, if any. */
    val className: String?,
    /** Window title and the state-change event's text. */
    val titles: List<String>,
    /** View ID → the texts of the nodes with that ID (nodes visible to the user only). */
    val ids: Map<String, List<String>>,
    /** Every text and content description on screen (bounded). */
    val texts: List<String>,
)

object ScreenMatcher {

    /**
     * The guarded screen [window] shows, or null. Always-allowed screens win,
     * so a broad title can never close Wi-Fi, Bluetooth or VPN.
     */
    fun guarded(window: WindowSnapshot, self: String, holds: (Precondition) -> Boolean): Screen? {
        if (DetectionRules.ALWAYS_ALLOWED.any { matches(it, window, self) }) return null
        return DetectionRules.GUARDED.firstOrNull { rule ->
            (rule.onlyWhile == Precondition.ALWAYS || holds(rule.onlyWhile)) && matches(rule, window, self)
        }?.screen
    }

    /** Phase A's rules only, with or without device admin (none of the extras). */
    fun guarded(window: WindowSnapshot, self: String, adminActive: Boolean): Screen? =
        guarded(window, self) { it == Precondition.ADMIN_ACTIVE && adminActive }

    /** For the Inspector: every rule [window] matches, allowed ones included. */
    fun allMatches(window: WindowSnapshot, self: String): List<Screen> =
        (DetectionRules.ALWAYS_ALLOWED + DetectionRules.GUARDED).filter { matches(it, window, self) }.map { it.screen }

    fun matches(rule: ScreenRule, window: WindowSnapshot, self: String): Boolean {
        if (window.pkg !in rule.packages) return false
        if (rule.anyScreen) return true
        val hit = (window.className != null && window.className in rule.classes) ||
            rule.ids.any { hasId(window, it) } ||
            rule.idTexts.any { (id, text) -> textsOf(window, id).any { same(it, resolve(text, self)) } } ||
            rule.titles.any { title -> window.titles.any { same(it, resolve(title, self)) } } ||
            rule.textContains.any { part -> window.texts.any { it.contains(part, ignoreCase = true) } } ||
            rule.exactTexts.any { exact -> window.texts.any { same(it, exact) } }
        return hit && rule.alsoTexts.all { needed -> window.texts.any { mentions(it, resolve(needed, self)) } }
    }

    /**
     * [text] names [name] as a whole word: "Claustrum", "„Claustrum“
     * deinstallieren?", but not "Claustrumfoo". (Release's "Claustrum" also
     * matches "Claustrum Debug"; guarding the debug build's pages too is harmless.)
     */
    fun mentions(text: String, name: String): Boolean {
        var from = 0
        while (true) {
            val at = text.indexOf(name, from, ignoreCase = true)
            if (at < 0) return false
            val before = text.getOrNull(at - 1)
            val after = text.getOrNull(at + name.length)
            if ((before == null || !before.isLetterOrDigit()) && (after == null || !after.isLetterOrDigit())) return true
            from = at + 1
        }
    }

    /** The address bar text of a known browser in a full snapshot (the guard itself reads just the bar). */
    fun urlBar(window: WindowSnapshot): String? {
        val browser = DetectionRules.browser(window.pkg) ?: return null
        return browser.urlBarIds.firstNotNullOfOrNull { id -> textsOf(window, id).firstOrNull { it.isNotBlank() } }
    }

    private fun resolve(text: String, self: String) = if (text == SELF) self else text

    private fun same(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

    private fun hasId(window: WindowSnapshot, id: String) =
        if (id.startsWith(":")) window.ids.keys.any { it.endsWith(id) } else id in window.ids

    private fun textsOf(window: WindowSnapshot, id: String): List<String> =
        if (id.startsWith(":")) window.ids.filterKeys { it.endsWith(id) }.values.flatten() else window.ids[id].orEmpty()
}
