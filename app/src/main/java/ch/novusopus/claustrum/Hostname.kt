package ch.novusopus.claustrum

/** NextDNS DNS-over-TLS hostnames: `<id>.dns.nextdns.io` or `<device>-<id>.dns.nextdns.io`. */
object Hostname {
    // One DNS label (letters, digits, inner hyphens — NextDNS writes spaces in
    // device names as "--"), then the fixed NextDNS suffix.
    private val PATTERN = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.dns\\.nextdns\\.io$")

    /** Lower-cased and trimmed, or null if it isn't a NextDNS hostname. */
    fun normalize(input: String): String? {
        val host = input.trim().lowercase().removeSuffix(".")
        return host.takeIf { PATTERN.matches(it) }
    }
}
