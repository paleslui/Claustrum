package ch.novusopus.claustrum.block

import java.util.Locale

/**
 * Websites and keywords. A site rule is a bare domain ("instagram.com")
 * and covers its subdomains ("m.instagram.com"); "www." is dropped on both
 * sides, since browsers show it or hide it as they like.
 *
 * Time and opens on a site are counted under [key] of the most specific
 * rule it matches, never under the address itself: Claustrum keeps no
 * history of the pages visited, only of the sites a schedule names.
 */
object Sites {
    const val PREFIX = "web:"

    /** Blocked attempts on a page caught by a keyword are counted under this prefix plus the keyword. */
    const val KEYWORD_PREFIX = "kw:"

    private const val MIN_KEYWORD = 3

    fun key(site: String) = PREFIX + site

    fun isKey(key: String) = key.startsWith(PREFIX)

    fun siteOf(key: String) = key.removePrefix(PREFIX)

    /** A domain as typed into the editor ("https://www.Example.com/x" → "example.com"); null if it isn't one. */
    fun normalize(input: String): String? = hostOf(input.trim().removePrefix("*."))

    /**
     * The host in an address bar's text ("instagram.com/explore",
     * "https://m.facebook.com/x"), without "www."; null for anything else:
     * a search being typed, the bar's hint, "about:blank", a file.
     */
    fun hostOf(text: String): String? {
        var t = text.trim().lowercase(Locale.ROOT)
        if (t.isEmpty()) return null
        val scheme = t.indexOf("://")
        if (scheme >= 0) {
            if (t.substring(0, scheme) !in setOf("http", "https")) return null
            t = t.substring(scheme + 3)
        }
        t = t.substringBefore('/').substringBefore('?').substringBefore('#')
        // Only the host part matters: a space in the path doesn't hide the site, a space here means a search.
        if (t.any { it.isWhitespace() }) return null
        t = t.substringAfterLast('@').substringBefore(':').trimEnd('.')
        t = t.removePrefix("www.")
        if (!t.contains('.')) return null
        val labels = t.split('.')
        val valid = labels.all { label ->
            label.isNotEmpty() && label.length <= 63 && label.all { it.isLetterOrDigit() || it == '-' }
        }
        return if (valid) t else null
    }

    /** [host] is [site] or one of its subdomains. */
    fun matches(site: String, host: String) = host == site || host.endsWith(".$site")

    fun matchesAny(sites: Collection<String>, host: String) = sites.any { matches(it, host) }

    /** The longest rule [host] matches: the key its time is counted under. */
    fun mostSpecific(sites: Collection<String>, host: String): String? =
        sites.filter { matches(it, host) }.maxByOrNull { it.length }

    /** A keyword as typed: trimmed, lower case, at least three characters (shorter ones would block nearly everything). */
    fun normalizeKeyword(input: String): String? =
        input.trim().lowercase(Locale.ROOT).takeIf { it.length >= MIN_KEYWORD }

    /** The first of [keywords] that one of [texts] contains, in any case. */
    fun keywordHit(keywords: Collection<String>, texts: List<String>): String? =
        keywords.firstOrNull { k -> texts.any { it.contains(k, ignoreCase = true) } }

    /** [schedule] names the page at [host] (null: no address readable) with [texts] (address bar, title). */
    fun pageMatches(schedule: Schedule, host: String?, texts: List<String>): Boolean =
        (host != null && matchesAny(schedule.sites, host)) || keywordHit(schedule.keywords, texts) != null
}
