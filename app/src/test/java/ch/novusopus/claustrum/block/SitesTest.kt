package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SitesTest {

    @Test
    fun hostsFromAddressBarTexts() {
        assertEquals("instagram.com", Sites.hostOf("instagram.com"))
        assertEquals("instagram.com", Sites.hostOf("https://www.instagram.com/explore/?x=1"))
        assertEquals("m.facebook.com", Sites.hostOf("http://m.facebook.com:8080/path#frag"))
        assertEquals("reddit.com", Sites.hostOf("  Reddit.COM/r/all  "))
        assertEquals("example.com", Sites.hostOf("https://user@example.com./"))
        assertEquals("192.168.1.1", Sites.hostOf("192.168.1.1/admin"))
        assertEquals("zürich.ch", Sites.hostOf("zürich.ch"))
        assertEquals("a space after the host doesn't hide it", "instagram.com", Sites.hostOf("instagram.com/#a b"))
    }

    @Test
    fun whatIsNoHost() {
        assertNull("a search being typed", Sites.hostOf("cats and dogs"))
        assertNull("the bar's hint", Sites.hostOf("Search or type web address"))
        assertNull(Sites.hostOf(""))
        assertNull(Sites.hostOf("about:blank"))
        assertNull(Sites.hostOf("chrome://settings"))
        assertNull(Sites.hostOf("file:///sdcard/x.html"))
        assertNull(Sites.hostOf("localhost:8080"))
        assertNull(Sites.hostOf("instag"))
        assertNull(Sites.hostOf("bad..host.com"))
        assertNull(Sites.hostOf("under_score.com"))
    }

    @Test
    fun normalizeWhatTheEditorGets() {
        assertEquals("instagram.com", Sites.normalize("https://www.Instagram.com/"))
        assertEquals("example.org", Sites.normalize("*.example.org"))
        assertNull(Sites.normalize("not a domain"))
    }

    @Test
    fun aSiteCoversItsSubdomainsOnly() {
        assertTrue(Sites.matches("instagram.com", "instagram.com"))
        assertTrue(Sites.matches("instagram.com", "help.instagram.com"))
        assertFalse(Sites.matches("instagram.com", "notinstagram.com"))
        assertFalse(Sites.matches("help.instagram.com", "instagram.com"))
        assertEquals("help.instagram.com", Sites.mostSpecific(setOf("instagram.com", "help.instagram.com"), "a.help.instagram.com"))
        assertEquals("instagram.com", Sites.mostSpecific(setOf("instagram.com", "help.instagram.com"), "www2.instagram.com"))
        assertNull(Sites.mostSpecific(setOf("instagram.com"), "example.com"))
    }

    @Test
    fun keywordsMatchAddressOrTitleInAnyCase() {
        assertEquals("casino", Sites.keywordHit(setOf("casino"), listOf("example.com/Online-CASINO", "")))
        assertEquals("casino", Sites.keywordHit(setOf("casino"), listOf("news.ch", "Best Casino Deals")))
        assertNull(Sites.keywordHit(setOf("casino"), listOf("news.ch", "Wetter")))
        assertNull("too short to be a keyword", Sites.normalizeKeyword(" ab "))
        assertEquals("poker", Sites.normalizeKeyword(" Poker "))
    }

    @Test
    fun keysForCountedSites() {
        assertEquals("web:instagram.com", Sites.key("instagram.com"))
        assertTrue(Sites.isKey("web:instagram.com"))
        assertFalse(Sites.isKey("com.instagram.android"))
        assertEquals("instagram.com", Sites.siteOf("web:instagram.com"))
    }

    @Test
    fun distances() {
        val zurichHb = LatLon(47.3779, 8.5403)
        val bellevue = LatLon(47.3667, 8.5450)
        val d = Geo.distanceM(zurichHb, bellevue)
        assertTrue("about 1.3 km, was $d", d in 1_200.0..1_350.0)
        assertEquals(0.0, Geo.distanceM(zurichHb, zurichHb), 0.001)
        assertTrue(Geo.inside(bellevue, zurichHb, 1_500))
        assertFalse(Geo.inside(bellevue, zurichHb, 1_000))
    }
}
