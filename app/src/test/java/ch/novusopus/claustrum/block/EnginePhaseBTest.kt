package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

/** Websites, keywords, unsupported browsers, notifications, places and Wi-Fi. */
class EnginePhaseBTest {
    private val zurich = ZoneId.of("Europe/Zurich")
    private val minute = 60_000L
    private val now = ZonedDateTime.of(2026, 11, 23, 14, 20, 0, 0, zurich)
    private fun z(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, zurich)

    private val targets = Targets(
        launchable = setOf("insta", "news", "vanadium", "otherbrowser"),
        neverBlock = setOf("dialer"),
        unsupportedBrowsers = setOf("otherbrowser"),
    )

    private val home = LatLon(47.3779, 8.5403)
    private val nearHome = LatLon(47.3785, 8.5410) // ~85 m away
    private val faraway = LatLon(46.9480, 7.4474) // Bern

    private fun schedule(
        vararg conditions: Condition,
        apps: Set<String> = setOf("insta"),
        sites: Set<String> = emptySet(),
        keywords: Set<String> = emptySet(),
        mode: TargetMode = TargetMode.BLOCK_LISTED,
        unsupported: Boolean = false,
        launch: Boolean = true,
        notifications: Boolean = false,
        id: String = "s",
    ) = Schedule(
        id, "Social", "📵", true, mode, apps, conditions.toList().ifEmpty { listOf(Condition.Always) },
        sites, keywords, unsupported, launch, notifications,
    )

    private fun page(host: String?, vararg texts: String) = Subject.Page(host, texts.toList().ifEmpty { listOfNotNull(host) })

    private fun eval(
        s: Schedule,
        subject: Subject = Subject.App("insta"),
        usage: UsageView = UsageSnapshot(),
        env: Surroundings = Surroundings(),
        at: ZonedDateTime = now,
        ongoing: Boolean = false,
    ) = Engine.evaluate(Rules(listOf(s)), subject, at, usage, targets, ongoing, env)

    @Test
    fun sitesAreBlockedWithTheirSubdomains() {
        val s = schedule(sites = setOf("instagram.com"))
        assertTrue(eval(s, page("instagram.com")).blocked)
        assertTrue(eval(s, page("help.instagram.com")).blocked)
        assertFalse(eval(s, page("news.ch")).blocked)
        assertFalse("no address readable", eval(s, page(null, "")).blocked)
    }

    @Test
    fun keywordsBlockByAddressOrTitle() {
        val s = schedule(apps = emptySet(), keywords = setOf("casino"))
        assertTrue(eval(s, page("example.com", "example.com/casino-bonus", "")).blocked)
        assertTrue(eval(s, page("news.ch", "news.ch", "Das grosse Casino")).blocked)
        assertTrue("typed into the bar", eval(s, page(null, "casino near me")).blocked)
        assertFalse(eval(s, page("news.ch", "news.ch", "Wetter")).blocked)
    }

    @Test
    fun sitesFollowTheSchedulesConditions() {
        val s = schedule(Condition.Time(DayOfWeek.entries.take(5).toSet(), listOf(TimeWindow(9 * 60, 17 * 60))), sites = setOf("x.com"))
        val v = eval(s, page("x.com"))
        assertTrue(v.blocked)
        assertEquals(z(23, 17), v.until)
        assertFalse(eval(s, page("x.com"), at = z(23, 18)).blocked)
    }

    @Test
    fun sitesInAnAllowlistAreStillBlocked() {
        val s = schedule(apps = setOf("vanadium"), mode = TargetMode.ALLOW_LISTED, sites = setOf("reddit.com"))
        assertFalse("the browser is allowed", eval(s, Subject.App("vanadium")).blocked)
        assertTrue("the site in it isn't", eval(s, page("reddit.com")).blocked)
        assertFalse(eval(s, page("wikipedia.org")).blocked)
    }

    @Test
    fun usageLimitsCountAppsAndSitesTogether() {
        val s = schedule(Condition.UsageLimit(10, Period.HOUR), sites = setOf("instagram.com"))
        val used = UsageSnapshot(hourMs = mapOf("insta" to 6 * minute, Sites.key("help.instagram.com") to 4 * minute, Sites.key("news.ch") to 30 * minute))
        assertTrue("the app is blocked by the site's time", eval(s, Subject.App("insta"), used).blocked)
        assertTrue(eval(s, page("instagram.com"), used).blocked)
        assertEquals(10 * minute, Engine.used(s, s.conditions.single(), used, targets))
    }

    @Test
    fun siteOpensCountTowardsLaunchLimits() {
        val s = schedule(Condition.LaunchLimit(2, Period.DAY), sites = setOf("instagram.com"))
        val opens = UsageSnapshot(dayLaunches = mapOf("insta" to 1, Sites.key("instagram.com") to 1))
        assertTrue(eval(s, page("instagram.com"), opens).blocked)
        assertFalse("the page already open stays open", eval(s, page("instagram.com"), opens, ongoing = true).blocked)
    }

    @Test
    fun quickBlockIsForAppsOnly() {
        val rules = Rules(quickBlock = QuickBlock(setOf("insta"), null))
        assertTrue(Engine.evaluate(rules, "insta", now, UsageSnapshot(), targets, false).blocked)
        assertFalse(Engine.evaluate(rules, page("instagram.com"), now, UsageSnapshot(), targets, false).blocked)
    }

    @Test
    fun unsupportedBrowsersAreBlockedWhileTheScheduleBlocks() {
        val s = schedule(sites = setOf("x.com"), unsupported = true, apps = emptySet())
        assertTrue(eval(s, Subject.App("otherbrowser")).blocked)
        assertFalse("supported ones are read instead", eval(s, Subject.App("vanadium")).blocked)
        assertFalse(eval(s.copy(blockUnsupportedBrowsers = false), Subject.App("otherbrowser")).blocked)
        val night = schedule(Condition.Time(setOf(DayOfWeek.MONDAY), listOf(TimeWindow(22 * 60, 6 * 60))), unsupported = true)
        assertFalse("outside its window", eval(night, Subject.App("otherbrowser")).blocked)
    }

    @Test
    fun notificationsOnlyWhenTheScheduleSaysSo() {
        val both = schedule(notifications = true)
        assertNotNull(Engine.silencing(Rules(listOf(both)), "insta", now, UsageSnapshot(), targets))
        assertNull(Engine.silencing(Rules(listOf(both)), "news", now, UsageSnapshot(), targets))
        assertNull(Engine.silencing(Rules(listOf(schedule())), "insta", now, UsageSnapshot(), targets))
        assertNull("never-block apps keep theirs", Engine.silencing(Rules(listOf(schedule(apps = setOf("dialer"), notifications = true))), "dialer", now, UsageSnapshot(), targets))
    }

    @Test
    fun notificationsOnlyNeedsNoLaunchBlock() {
        val quiet = schedule(launch = false, notifications = true)
        assertFalse("the app opens", eval(quiet).blocked)
        assertNotNull("but stays quiet", Engine.silencing(Rules(listOf(quiet)), "insta", now, UsageSnapshot(), targets))
    }

    @Test
    fun notificationsFollowLimits() {
        val s = schedule(Condition.LaunchLimit(3, Period.DAY), notifications = true)
        val rules = Rules(listOf(s))
        assertNull(Engine.silencing(rules, "insta", now, UsageSnapshot(dayLaunches = mapOf("insta" to 2)), targets))
        assertNotNull("used up counts as holding", Engine.silencing(rules, "insta", now, UsageSnapshot(dayLaunches = mapOf("insta" to 3)), targets))
        val night = schedule(Condition.Time(DayOfWeek.entries.toSet(), listOf(TimeWindow(22 * 60, 6 * 60))), notifications = true)
        assertNull(Engine.silencing(Rules(listOf(night)), "insta", now, UsageSnapshot(), targets))
        assertNotNull(Engine.silencing(Rules(listOf(night)), "insta", z(24, 2), UsageSnapshot(), targets))
    }

    @Test
    fun placeInsideAndOutside() {
        val atHome = schedule(Condition.Place(home, 200))
        assertTrue(eval(atHome, env = Surroundings(location = nearHome)).blocked)
        assertFalse(eval(atHome, env = Surroundings(location = faraway)).blocked)
        val away = schedule(Condition.Place(home, 200, inside = false))
        assertFalse(eval(away, env = Surroundings(location = nearHome)).blocked)
        val v = eval(away, env = Surroundings(location = faraway))
        assertTrue(v.blocked)
        assertEquals(Reason.AtPlace(inside = false, known = true), v.blocks.single().reasons.single())
        assertNull("a place has no foreseeable end", v.until)
        assertNull(v.recheckAt)
    }

    @Test
    fun unknownLocationCountsOnlyIfAskedTo() {
        assertFalse(eval(schedule(Condition.Place(home, 200))).blocked)
        val v = eval(schedule(Condition.Place(home, 200, unknownHolds = true)))
        assertTrue(v.blocked)
        assertEquals(Reason.AtPlace(inside = true, known = false), v.blocks.single().reasons.single())
    }

    @Test
    fun wifiNetworks() {
        val s = schedule(Condition.Wifi(setOf("Home", "Home-5G")))
        assertTrue(eval(s, env = Surroundings(wifi = setOf("Home-5G"))).blocked)
        assertEquals(Reason.OnWifi("Home-5G"), eval(s, env = Surroundings(wifi = setOf("Home-5G"))).blocks.single().reasons.single())
        assertFalse("another network", eval(s, env = Surroundings(wifi = setOf("Office"))).blocked)
        assertFalse("not connected", eval(s, env = Surroundings(wifi = emptySet())).blocked)
        assertFalse("SSIDs are case-sensitive", eval(s, env = Surroundings(wifi = setOf("home"))).blocked)
        assertFalse("unknown", eval(s).blocked)
        assertTrue(eval(schedule(Condition.Wifi(setOf("Home"), unknownHolds = true))).blocked)
        assertFalse("known and not on it", eval(schedule(Condition.Wifi(setOf("Home"), unknownHolds = true)), env = Surroundings(wifi = emptySet())).blocked)
    }

    @Test
    fun placeAndTimeTogether() {
        val s = schedule(Condition.Place(home, 200), Condition.Time(DayOfWeek.entries.toSet(), listOf(TimeWindow(14 * 60, 15 * 60))))
        val v = eval(s, env = Surroundings(location = nearHome))
        assertTrue(v.blocked)
        assertEquals("the window's end bounds the block", z(23, 15), v.until)
        assertFalse(eval(s, env = Surroundings(location = faraway)).blocked)
    }

    @Test
    fun freeAtForPages() {
        val s = schedule(Condition.Time(DayOfWeek.entries.toSet(), listOf(TimeWindow(14 * 60, 15 * 60))), sites = setOf("x.com"))
        assertEquals(z(23, 15), Engine.freeAt(Rules(listOf(s)), page("x.com"), now, UsageSnapshot(), targets))
        assertEquals(now, Engine.freeAt(Rules(listOf(s)), page("news.ch"), now, UsageSnapshot(), targets))
    }
}
