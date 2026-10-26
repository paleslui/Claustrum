package ch.novusopus.claustrum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostnameTest {

    @Test
    fun acceptsNextDnsHostnames() {
        assertEquals("abc123.dns.nextdns.io", Hostname.normalize("abc123.dns.nextdns.io"))
        assertEquals("pixel-abc123.dns.nextdns.io", Hostname.normalize("Pixel-abc123.dns.nextdns.io"))
        assertEquals("my--phone-abc123.dns.nextdns.io", Hostname.normalize("My--Phone-abc123.dns.nextdns.io"))
        assertEquals("abc123.dns.nextdns.io", Hostname.normalize("  ABC123.DNS.NEXTDNS.IO.  "))
    }

    @Test
    fun rejectsEverythingElse() {
        for (bad in listOf(
            "", "dns.nextdns.io", ".dns.nextdns.io", "abc123.dns.nextdns.io.evil.com",
            "abc123.nextdns.io", "abc123.dns.nextdns.com", "https://dns.nextdns.io/abc123",
            "abc 123.dns.nextdns.io", "-abc.dns.nextdns.io", "abc-.dns.nextdns.io",
            "a.b.dns.nextdns.io", "abc_123.dns.nextdns.io", "a".repeat(64) + ".dns.nextdns.io",
        )) {
            assertNull(bad, Hostname.normalize(bad))
        }
    }
}
