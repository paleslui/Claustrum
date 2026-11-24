package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

class TemplatesTest {
    private val zurich = ZoneId.of("Europe/Zurich")
    private val installed = setOf("com.instagram.android", "com.reddit.frontpage", "com.android.deskclock", "ch.sbb.mobile.android.b2c")
    private val targets = Targets(installed, emptySet())

    private fun blocks(s: Schedule, pkg: String, at: ZonedDateTime, usage: UsageView = UsageSnapshot()) =
        Engine.evaluate(Rules(listOf(s)), pkg, at, usage, targets, ongoing = false).blocked

    @Test
    fun workHoursBlockSocialMediaOnWeekdays() {
        val s = Templates.schedule(Templates.Kind.WORK, "w", "Arbeitszeit", installed)
        assertEquals(setOf("com.instagram.android", "com.reddit.frontpage"), s.apps)
        assertTrue("instagram.com" in s.sites)
        assertTrue(blocks(s, "com.instagram.android", ZonedDateTime.of(2026, 11, 23, 10, 0, 0, 0, zurich)))
        assertEquals(false, blocks(s, "com.instagram.android", ZonedDateTime.of(2026, 11, 23, 17, 0, 0, 0, zurich)))
        assertEquals(false, blocks(s, "com.instagram.android", ZonedDateTime.of(2026, 11, 28, 10, 0, 0, 0, zurich)))
    }

    @Test
    fun nightBlocksEverythingButTheAlarmClock() {
        val s = Templates.schedule(Templates.Kind.NIGHT, "n", "Nacht", installed)
        val late = ZonedDateTime.of(2026, 11, 23, 23, 30, 0, 0, zurich)
        assertTrue(blocks(s, "ch.sbb.mobile.android.b2c", late))
        assertEquals(false, blocks(s, "com.android.deskclock", late))
        assertTrue("Saturday 05:59", blocks(s, "com.instagram.android", ZonedDateTime.of(2026, 11, 28, 5, 59, 0, 0, zurich)))
        assertEquals(false, blocks(s, "com.instagram.android", ZonedDateTime.of(2026, 11, 28, 6, 0, 0, 0, zurich)))
        assertEquals(DayOfWeek.entries.toSet(), (s.conditions.single() as Condition.Time).days)
    }

    @Test
    fun socialMediaTenMinutesAnHour() {
        val s = Templates.schedule(Templates.Kind.SOCIAL, "s", "Social Media", installed)
        val at = ZonedDateTime.of(2026, 11, 23, 14, 20, 0, 0, zurich)
        val used = UsageSnapshot(hourMs = mapOf("com.reddit.frontpage" to 4 * 60_000L, Sites.key("instagram.com") to 6 * 60_000L))
        assertTrue(blocks(s, "com.instagram.android", at, used))
        assertEquals(false, blocks(s, "com.instagram.android", at))
    }
}
