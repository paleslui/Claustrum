package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY

class StrictnessTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private val evenings = Condition.Time(setOf(MONDAY, FRIDAY), listOf(TimeWindow(18 * 60, 22 * 60)))
    private val social = Schedule("s", "Social", "📵", apps = setOf("insta", "tiktok"), conditions = listOf(evenings))

    private fun loosenings(old: Rules, new: Rules) = Strictness.loosenings(old, new, now)
    private fun change(old: Schedule, new: Schedule) = loosenings(Rules(listOf(old)), Rules(listOf(new)))
    private fun conditions(old: Schedule, vararg new: Condition) = change(old, old.copy(conditions = new.toList()))
    private fun ok(found: List<Loosening>) = assertEquals(emptyList<Loosening>(), found)

    @Test
    fun addingAScheduleIsTightening() {
        ok(loosenings(Rules(listOf(social)), Rules(listOf(social, social.copy(id = "t")))))
        ok(loosenings(Rules(), Rules(listOf(social))))
    }

    @Test
    fun removingOrDisablingIsLoosening() {
        assertEquals(listOf(Loosening.ScheduleRemoved("Social")), loosenings(Rules(listOf(social)), Rules()))
        assertEquals(listOf(Loosening.ScheduleDisabled("Social")), change(social, social.copy(enabled = false)))
        ok(change(social.copy(enabled = false), social))
        ok(loosenings(Rules(listOf(social.copy(enabled = false))), Rules()))
    }

    @Test
    fun namesAndIconsAreFree() {
        ok(change(social, social.copy(name = "Anders", icon = "🌙")))
    }

    @Test
    fun appsMayOnlyBeAdded() {
        ok(change(social, social.copy(apps = social.apps + "news")))
        assertEquals(listOf(Loosening.FewerApps("Social")), change(social, social.copy(apps = setOf("insta"))))
    }

    @Test
    fun allowlistMayOnlyShrink() {
        val allow = social.copy(mode = TargetMode.ALLOW_LISTED, apps = setOf("maps", "news"))
        ok(change(allow, allow.copy(apps = setOf("maps"))))
        assertEquals(listOf(Loosening.FewerApps("Social")), change(allow, allow.copy(apps = setOf("maps", "news", "insta"))))
    }

    @Test
    fun switchingBetweenBlocklistAndAllowlist() {
        val launchable = setOf("insta", "tiktok", "maps", "news")
        fun switch(old: Schedule, new: Schedule, apps: Set<String>? = launchable) = Strictness.loosenings(Rules(listOf(old)), Rules(listOf(new)), now, apps)
        ok(switch(social, social.copy(mode = TargetMode.ALLOW_LISTED, apps = setOf("maps"))))
        assertEquals("unknown launchable apps", 1, switch(social, social.copy(mode = TargetMode.ALLOW_LISTED, apps = setOf("maps")), null).size)
        assertEquals("a blocked app without a launcher icon isn't covered by an allowlist", 1,
            switch(social, social.copy(mode = TargetMode.ALLOW_LISTED, apps = setOf("maps")), setOf("insta", "maps")).size)
        assertEquals(1, change(social, social.copy(mode = TargetMode.ALLOW_LISTED, apps = setOf("insta"))).size)
        val allow = social.copy(mode = TargetMode.ALLOW_LISTED, apps = setOf("maps"))
        assertEquals(listOf(Loosening.FewerApps("Social")), change(allow, allow.copy(mode = TargetMode.BLOCK_LISTED, apps = setOf("insta"))))
    }

    @Test
    fun moreWindowsAndDaysTighten() {
        ok(conditions(social, evenings.copy(days = evenings.days + SATURDAY)))
        ok(conditions(social, evenings.copy(windows = evenings.windows + TimeWindow(6 * 60, 8 * 60))))
        ok(conditions(social, evenings.copy(windows = listOf(TimeWindow(17 * 60, 23 * 60)))))
    }

    @Test
    fun fewerWindowsOrDaysOrShorterWindowsLoosen() {
        val weaker = listOf(Loosening.WeakerConditions("Social"))
        assertEquals(weaker, conditions(social, evenings.copy(days = setOf(MONDAY))))
        assertEquals(weaker, conditions(social, evenings.copy(windows = listOf(TimeWindow(18 * 60, 21 * 60)))))
        assertEquals(weaker, conditions(social, evenings.copy(windows = emptyList())))
    }

    @Test
    fun windowsAcrossMidnightCompareCorrectly() {
        val night = social.copy(conditions = listOf(Condition.Time(setOf(FRIDAY), listOf(TimeWindow(22 * 60, 6 * 60)))))
        assertEquals(1, conditions(night, Condition.Time(setOf(FRIDAY), listOf(TimeWindow(22 * 60, 5 * 60)))).size)
        ok(conditions(night, Condition.Time(setOf(FRIDAY), listOf(TimeWindow(21 * 60, 7 * 60)))))
        // The same night written as 22–24 and 0–6 on Friday and Saturday covers it (and more).
        ok(conditions(night, Condition.Time(setOf(FRIDAY, SATURDAY), listOf(TimeWindow(22 * 60, 1440), TimeWindow(0, 6 * 60)))))
        // 22–24 on Friday alone misses Saturday morning.
        assertEquals(1, conditions(night, Condition.Time(setOf(FRIDAY), listOf(TimeWindow(22 * 60, 1440)))).size)
    }

    @Test
    fun limitsMayOnlyGoDown() {
        val limited = social.copy(conditions = listOf(Condition.UsageLimit(30, Period.DAY)))
        ok(conditions(limited, Condition.UsageLimit(20, Period.DAY)))
        assertEquals(1, conditions(limited, Condition.UsageLimit(40, Period.DAY)).size)
        val launches = social.copy(conditions = listOf(Condition.LaunchLimit(5, Period.HOUR)))
        ok(conditions(launches, Condition.LaunchLimit(3, Period.HOUR)))
        assertEquals(1, conditions(launches, Condition.LaunchLimit(6, Period.HOUR)).size)
    }

    @Test
    fun perDayIsStricterThanPerHour() {
        val hourly = social.copy(conditions = listOf(Condition.UsageLimit(10, Period.HOUR)))
        ok(conditions(hourly, Condition.UsageLimit(10, Period.DAY)))
        val daily = social.copy(conditions = listOf(Condition.UsageLimit(10, Period.DAY)))
        assertEquals(1, conditions(daily, Condition.UsageLimit(10, Period.HOUR)).size)
        val hourlyOpens = social.copy(conditions = listOf(Condition.LaunchLimit(3, Period.HOUR)))
        ok(conditions(hourlyOpens, Condition.LaunchLimit(3, Period.DAY)))
    }

    @Test
    fun addingAConditionLoosensBecauseAllMustHold() {
        val always = social.copy(conditions = listOf(Condition.Always))
        assertEquals(1, conditions(always, Condition.Always, evenings).size)
        assertEquals(1, conditions(social, evenings, Condition.UsageLimit(10, Period.HOUR)).size)
    }

    @Test
    fun removingAConditionOrWideningToAlwaysTightens() {
        val both = social.copy(conditions = listOf(evenings, Condition.UsageLimit(10, Period.HOUR)))
        ok(conditions(both, evenings))
        ok(conditions(both, Condition.UsageLimit(10, Period.HOUR)))
        ok(conditions(social, Condition.Always))
        assertEquals(1, conditions(social.copy(conditions = listOf(Condition.Always)), Condition.UsageLimit(5, Period.DAY)).size)
    }

    @Test
    fun differentConditionKindsDontImplyEachOther() {
        assertEquals(false, Strictness.implies(Condition.UsageLimit(10, Period.DAY), Condition.LaunchLimit(10, Period.DAY)))
        assertEquals(false, Strictness.implies(evenings, Condition.UsageLimit(1, Period.DAY)))
        assertEquals(true, Strictness.implies(evenings, Condition.Always))
    }

    @Test
    fun quickBlockMayOnlyGrowOrLast() {
        val active = QuickBlock(setOf("insta"), now + hour)
        fun quick(old: QuickBlock?, new: QuickBlock?) = loosenings(Rules(quickBlock = old), Rules(quickBlock = new))
        ok(quick(null, active))
        ok(quick(active, active.copy(untilMs = now + 2 * hour)))
        ok(quick(active, active.copy(apps = setOf("insta", "news"))))
        ok(quick(active, active.copy(untilMs = null)))
        val weakened = listOf(Loosening.QuickBlockWeakened)
        assertEquals(weakened, quick(active, null))
        assertEquals(weakened, quick(active, active.copy(untilMs = now + hour / 2)))
        assertEquals(weakened, quick(active, active.copy(apps = setOf("news"))))
        assertEquals(weakened, quick(active.copy(untilMs = null), active))
        ok(quick(active.copy(untilMs = now - 1), null))
    }

    @Test
    fun leavingStrictModeIsLoosening() {
        assertEquals(listOf(Loosening.StrictModeOff), loosenings(Rules(strict = true), Rules(strict = false)))
        ok(loosenings(Rules(strict = false), Rules(strict = true)))
    }

    @Test
    fun severalLooseningsAreAllReported() {
        val found = change(social, social.copy(apps = setOf("insta"), conditions = listOf(evenings, Condition.UsageLimit(1, Period.DAY))))
        assertTrue(Loosening.FewerApps("Social") in found)
        assertTrue(Loosening.WeakerConditions("Social") in found)
    }

    // Phase B

    @Test
    fun sitesAndKeywordsMayOnlyBeAddedOrBroadened() {
        val web = social.copy(sites = setOf("instagram.com", "help.tiktok.com"), keywords = setOf("casino"))
        ok(change(web, web.copy(sites = web.sites + "x.com")))
        ok(change(web, web.copy(sites = setOf("instagram.com", "tiktok.com"))))
        ok(change(web, web.copy(keywords = setOf("casino", "poker"))))
        ok("a shorter keyword catches every page the longer one did", change(web, web.copy(keywords = setOf("casin"))))
        val fewer = listOf(Loosening.FewerSites("Social"))
        assertEquals(fewer, change(web, web.copy(sites = setOf("instagram.com"))))
        assertEquals(fewer, change(web, web.copy(sites = setOf("m.instagram.com", "help.tiktok.com"))))
        assertEquals(fewer, change(web, web.copy(keywords = emptySet())))
        assertEquals(fewer, change(web, web.copy(keywords = setOf("casinos"))))
    }

    @Test
    fun unsupportedBrowsersFlagMayOnlyBeSwitchedOn() {
        ok(change(social, social.copy(blockUnsupportedBrowsers = true)))
        val on = social.copy(blockUnsupportedBrowsers = true)
        assertEquals(listOf(Loosening.FewerApps("Social")), change(on, social))
    }

    @Test
    fun launchAndNotificationBlockingMayOnlyBeSwitchedOn() {
        ok(change(social, social.copy(blockNotifications = true)))
        val quiet = social.copy(blockNotifications = true)
        assertEquals(listOf(Loosening.NotificationsUnblocked("Social")), change(quiet, social))
        assertEquals(listOf(Loosening.LaunchUnblocked("Social")), change(quiet, quiet.copy(blockLaunch = false)))
        ok(change(social.copy(blockLaunch = false, blockNotifications = true), quiet))
    }

    @Test
    fun placesHaveNoToleranceToCreepBy() {
        val place = Condition.Place(zurich, 200)
        assertTrue(Strictness.implies(place, place))
        assertFalse("1 m less", Strictness.implies(place, Condition.Place(zurich, 199)))
        assertFalse("moved by a metre", Strictness.implies(place, Condition.Place(LatLon(47.377909, 8.5403), 200)))
        val away = Condition.Place(zurich, 200, inside = false)
        assertTrue(Strictness.implies(away, away))
        assertFalse(Strictness.implies(away, Condition.Place(zurich, 201, inside = false)))
    }

    private val zurich = LatLon(47.3779, 8.5403)
    private val oneKmNorth = LatLon(47.3869, 8.5403)

    @Test
    fun placesTightenByGrowingInsideOrShrinkingOutside() {
        val inside = Condition.Place(zurich, 500)
        assertTrue(Strictness.implies(inside, Condition.Place(zurich, 800)))
        assertFalse(Strictness.implies(inside, Condition.Place(zurich, 300)))
        assertTrue("a circle around another that contains it", Strictness.implies(inside, Condition.Place(oneKmNorth, 1_600)))
        assertFalse(Strictness.implies(inside, Condition.Place(oneKmNorth, 1_200)))
        val outside = Condition.Place(zurich, 500, inside = false)
        assertTrue(Strictness.implies(outside, Condition.Place(zurich, 300, inside = false)))
        assertFalse(Strictness.implies(outside, Condition.Place(zurich, 800, inside = false)))
        assertFalse("inside never implies outside", Strictness.implies(inside, outside))
    }

    @Test
    fun unknownLocationMayOnlyStartCounting() {
        val plain = Condition.Place(zurich, 500)
        val counts = plain.copy(unknownHolds = true)
        assertTrue(Strictness.implies(plain, counts))
        assertFalse(Strictness.implies(counts, plain))
        val wifi = Condition.Wifi(setOf("Home"))
        assertTrue(Strictness.implies(wifi, wifi.copy(unknownHolds = true)))
        assertFalse(Strictness.implies(wifi.copy(unknownHolds = true), wifi))
    }

    @Test
    fun wifiTightensWithMoreNetworks() {
        val home = Condition.Wifi(setOf("Home"))
        assertTrue(Strictness.implies(home, Condition.Wifi(setOf("Home", "Office"))))
        assertFalse(Strictness.implies(Condition.Wifi(setOf("Home", "Office")), home))
        val placed = social.copy(conditions = listOf(home))
        ok(conditions(placed, Condition.Wifi(setOf("Home", "Office"))))
        assertEquals(1, conditions(placed, Condition.Wifi(setOf("Office"))).size)
        assertEquals("adding a place is adding a condition", 1, conditions(placed, home, Condition.Place(zurich, 500)).size)
    }

    @Test
    fun extrasMayOnlyBeSwitchedOn() {
        val none = Rules()
        val all = Rules(extras = StrictExtras(true, true, true, true, 10, true, true))
        ok(loosenings(none, all))
        assertEquals(Extra.entries.map { Loosening.ExtraOff(it) }, loosenings(all, none))
        val five = Rules(extras = StrictExtras(cooldownMinutes = 5))
        ok(loosenings(five, Rules(extras = StrictExtras(cooldownMinutes = 10))))
        assertEquals(listOf(Loosening.ExtraOff(Extra.COOLDOWN)), loosenings(five, Rules(extras = StrictExtras(cooldownMinutes = 2))))
    }

    @Test
    fun endingAQuickBlockEarlyIsLooseningEvenIfItsAppsAreKept() {
        val active = QuickBlock(setOf("insta"), now + hour)
        assertEquals(listOf(Loosening.QuickBlockWeakened), loosenings(Rules(quickBlock = active), Rules(quickBlock = active.copy(untilMs = now))))
        ok(loosenings(Rules(quickBlock = active.copy(untilMs = now - hour)), Rules(quickBlock = active.copy(untilMs = now - hour))))
    }

    private fun ok(message: String, found: List<Loosening>) = assertEquals(message, emptyList<Loosening>(), found)
}
