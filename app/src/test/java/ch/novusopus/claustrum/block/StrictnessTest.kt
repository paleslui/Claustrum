package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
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
        ok(change(social, social.copy(mode = TargetMode.ALLOW_LISTED, apps = setOf("maps"))))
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
}
