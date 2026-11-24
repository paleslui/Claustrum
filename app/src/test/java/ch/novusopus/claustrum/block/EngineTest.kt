package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

class EngineTest {
    private val zurich = ZoneId.of("Europe/Zurich")
    private val minute = 60_000L
    private val weekdays = DayOfWeek.entries.take(5).toSet()

    // Monday 2026-11-23, 14:20.
    private val now = ZonedDateTime.of(2026, 11, 23, 14, 20, 0, 0, zurich)
    private fun z(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, zurich)

    private val targets = Targets(
        launchable = setOf("insta", "tiktok", "news", "maps", "proton"),
        neverBlock = setOf("proton", "dialer"),
    )

    private fun schedule(
        vararg conditions: Condition,
        apps: Set<String> = setOf("insta", "tiktok"),
        mode: TargetMode = TargetMode.BLOCK_LISTED,
        id: String = "s",
        enabled: Boolean = true,
    ) = Schedule(id, "Social", "📵", enabled, mode, apps, conditions.toList().ifEmpty { listOf(Condition.Always) })

    private fun eval(
        vararg schedules: Schedule,
        pkg: String = "insta",
        at: ZonedDateTime = now,
        usage: UsageView = UsageSnapshot(),
        ongoing: Boolean = false,
        quick: QuickBlock? = null,
    ) = Engine.evaluate(Rules(schedules.toList(), quick), pkg, at, usage, targets, ongoing)

    @Test
    fun blocklistBlocksOnlyListedApps() {
        val s = schedule(Condition.Always)
        assertTrue(eval(s, pkg = "insta").blocked)
        assertFalse(eval(s, pkg = "news").blocked)
        val v = eval(s)
        assertEquals(listOf(Reason.Always), v.blocks.single().reasons)
        assertNull(v.until)
        assertNull(v.recheckAt)
    }

    @Test
    fun neverBlockWinsOverAnyList() {
        assertFalse(eval(schedule(Condition.Always, apps = setOf("proton")), pkg = "proton").blocked)
        val allow = schedule(Condition.Always, apps = setOf("news"), mode = TargetMode.ALLOW_LISTED)
        assertFalse(eval(allow, pkg = "proton").blocked)
        assertFalse(eval(quick = QuickBlock(setOf("proton"), null), pkg = "proton").blocked)
    }

    @Test
    fun allowlistBlocksEveryOtherLaunchableApp() {
        val s = schedule(Condition.Always, apps = setOf("news", "maps"), mode = TargetMode.ALLOW_LISTED)
        assertFalse(eval(s, pkg = "news").blocked)
        assertTrue(eval(s, pkg = "insta").blocked)
        assertTrue(eval(s, pkg = "insta").blocks.single().allowList)
        assertFalse("not launchable, e.g. a keyboard", eval(s, pkg = "keyboard").blocked)
    }

    @Test
    fun disabledSchedulesDoNothing() {
        assertFalse(eval(schedule(Condition.Always, enabled = false)).blocked)
    }

    @Test
    fun timeWindowBlocksUntilItsEnd() {
        val s = schedule(Condition.Time(weekdays, listOf(TimeWindow(9 * 60, 17 * 60))))
        val inside = eval(s)
        assertTrue(inside.blocked)
        assertEquals(z(23, 17), inside.until)
        assertEquals(z(23, 17), inside.recheckAt)
        assertEquals(Reason.Window(z(23, 17)), inside.blocks.single().reasons.single())
        val evening = eval(s, at = z(23, 18))
        assertFalse(evening.blocked)
        assertEquals(z(24, 9), evening.recheckAt)
    }

    @Test
    fun hourlyUsageLimitCountsTheAppsTogether() {
        val s = schedule(Condition.UsageLimit(10, Period.HOUR))
        val used = UsageSnapshot(hourMs = mapOf("insta" to 6 * minute, "tiktok" to 4 * minute, "news" to 30 * minute))
        val v = eval(s, usage = used, pkg = "tiktok")
        assertTrue(v.blocked)
        assertEquals(Reason.UsageUsedUp(10, Period.HOUR, z(23, 15)), v.blocks.single().reasons.single())
        assertEquals(z(23, 15), v.until)
        assertEquals(z(23, 15), v.recheckAt)
    }

    @Test
    fun usageLimitNotYetReachedRechecksWhenItRunsOutAndWarns() {
        val s = schedule(Condition.UsageLimit(10, Period.HOUR))
        val used = UsageSnapshot(hourMs = mapOf("insta" to 9 * minute))
        val v = eval(s, usage = used)
        assertFalse(v.blocked)
        assertEquals(now.plusMinutes(1), v.recheckAt)
        assertEquals(listOf(Warning("s", "Social", now.plusMinutes(1), Period.HOUR)), v.warnings)
    }

    @Test
    fun usageLimitThatCantRunOutBeforeTheHourEndsDoesntWarn() {
        val s = schedule(Condition.UsageLimit(50, Period.HOUR))
        val v = eval(s, usage = UsageSnapshot(hourMs = mapOf("insta" to 5 * minute)))
        assertFalse(v.blocked)
        assertTrue(v.warnings.isEmpty())
        assertEquals(z(23, 15), v.recheckAt)
    }

    @Test
    fun dailyUsageLimitResetsAtMidnight() {
        val s = schedule(Condition.UsageLimit(30, Period.DAY))
        val v = eval(s, usage = UsageSnapshot(dayMs = mapOf("insta" to 31 * minute), hourMs = mapOf("insta" to minute)))
        assertTrue(v.blocked)
        assertEquals(z(24, 0), v.until)
        val tomorrow = eval(s, at = z(24, 0, 1), usage = UsageSnapshot())
        assertFalse(tomorrow.blocked)
    }

    @Test
    fun launchLimitRefusesOnlyNewOpens() {
        val s = schedule(Condition.LaunchLimit(3, Period.DAY))
        val three = UsageSnapshot(dayLaunches = mapOf("insta" to 2, "tiktok" to 1))
        val fresh = eval(s, usage = three)
        assertTrue(fresh.blocked)
        assertEquals(Reason.LaunchesUsedUp(3, 3, Period.DAY, z(24, 0)), fresh.blocks.single().reasons.single())
        assertFalse("the third open itself stays open", eval(s, usage = three, ongoing = true).blocked)
        assertFalse(eval(s, usage = UsageSnapshot(dayLaunches = mapOf("insta" to 2))).blocked)
    }

    @Test
    fun hourlyLaunchLimitResetsOnTheHour() {
        val s = schedule(Condition.LaunchLimit(1, Period.HOUR))
        val v = eval(s, usage = UsageSnapshot(hourLaunches = mapOf("insta" to 1), dayLaunches = mapOf("insta" to 5)))
        assertTrue(v.blocked)
        assertEquals(z(23, 15), v.until)
    }

    @Test
    fun conditionsCombineWithAnd() {
        val s = schedule(
            Condition.Time(weekdays, listOf(TimeWindow(9 * 60, 17 * 60))),
            Condition.UsageLimit(10, Period.HOUR),
        )
        val used = UsageSnapshot(hourMs = mapOf("insta" to 12 * minute))
        val v = eval(s, usage = used)
        assertTrue(v.blocked)
        assertEquals(2, v.blocks.single().reasons.size)
        assertEquals("the first condition to let go ends the block", z(23, 15), v.until)
        assertFalse("outside the window", eval(s, at = z(23, 17, 30), usage = used).blocked)
        assertFalse("quota left", eval(s, usage = UsageSnapshot(hourMs = mapOf("insta" to minute))).blocked)
    }

    @Test
    fun warningOnlyIfTheBlockWouldStillApplyWhenTheQuotaRunsOut() {
        val endsSoon = schedule(
            Condition.Time(weekdays, listOf(TimeWindow(9 * 60, 14 * 60 + 21))),
            Condition.UsageLimit(10, Period.HOUR),
        )
        // Runs out at 14:21, exactly when the window closes: nothing to warn about.
        val used = UsageSnapshot(hourMs = mapOf("insta" to 9 * minute))
        assertTrue(eval(endsSoon, usage = used).warnings.isEmpty())
        val endsLater = schedule(
            Condition.Time(weekdays, listOf(TimeWindow(9 * 60, 17 * 60))),
            Condition.UsageLimit(10, Period.HOUR),
        )
        assertEquals(1, eval(endsLater, usage = used).warnings.size)
    }

    @Test
    fun overlappingSchedulesBlockIfAnyBlocks() {
        val morning = schedule(Condition.Time(weekdays, listOf(TimeWindow(9 * 60, 15 * 60))), id = "a")
        val evening = schedule(Condition.Time(weekdays, listOf(TimeWindow(14 * 60, 18 * 60))), id = "b")
        val off = schedule(Condition.Time(weekdays, listOf(TimeWindow(20 * 60, 22 * 60))), id = "c")
        val v = eval(morning, evening, off)
        assertEquals(listOf("a", "b"), v.blocks.map { it.scheduleId })
        assertEquals("free once both let go", z(23, 18), v.until)
        assertEquals("next change: the morning one ends", z(23, 15), v.recheckAt)
        val withAlways = eval(morning, schedule(Condition.Always, id = "d"))
        assertNull(withAlways.until)
    }

    @Test
    fun quickBlockUntilATimeOrIndefinitely() {
        val until = now.plusHours(2)
        val timed = eval(quick = QuickBlock(setOf("insta"), until.toInstant().toEpochMilli()))
        assertTrue(timed.blocked)
        assertEquals(until.toInstant(), timed.until!!.toInstant())
        assertEquals(until.toInstant(), timed.recheckAt!!.toInstant())
        val forever = eval(quick = QuickBlock(setOf("insta"), null))
        assertTrue(forever.blocked)
        assertNull(forever.until)
        assertFalse(eval(quick = QuickBlock(setOf("insta"), now.minusMinutes(1).toInstant().toEpochMilli())).blocked)
        assertFalse(eval(pkg = "news", quick = QuickBlock(setOf("insta"), null)).blocked)
    }

    @Test
    fun isBlockingForTheScheduleList() {
        val s = schedule(Condition.LaunchLimit(2, Period.DAY))
        assertTrue(Engine.isBlocking(s, now, UsageSnapshot(dayLaunches = mapOf("tiktok" to 2)), targets))
        assertFalse(Engine.isBlocking(s, now, UsageSnapshot(dayLaunches = mapOf("news" to 9)), targets))
        assertFalse(Engine.isBlocking(s.copy(enabled = false), now, UsageSnapshot(dayLaunches = mapOf("tiktok" to 2)), targets))
    }

    @Test
    fun allowlistUsageCountsEveryBlockedApp() {
        val s = schedule(Condition.UsageLimit(20, Period.DAY), apps = setOf("maps"), mode = TargetMode.ALLOW_LISTED)
        val used = UsageSnapshot(dayMs = mapOf("insta" to 10 * minute, "news" to 10 * minute, "maps" to 99 * minute, "proton" to 99 * minute))
        assertTrue(eval(s, pkg = "tiktok", usage = used).blocked)
        assertEquals(20 * minute, Engine.used(s, s.conditions.single(), used, targets))
    }

    private fun freeAt(vararg schedules: Schedule, at: ZonedDateTime = now, usage: UsageView = UsageSnapshot(), quick: QuickBlock? = null) =
        Engine.freeAt(Rules(schedules.toList(), quick), "insta", at, usage, targets)

    @Test
    fun freeAtFollowsABlockThatHandsOverToAnother() {
        val morning = schedule(Condition.Time(weekdays, listOf(TimeWindow(9 * 60, 12 * 60))), id = "a")
        val noon = schedule(Condition.Time(weekdays, listOf(TimeWindow(12 * 60, 14 * 60))), id = "b")
        val at11 = z(23, 11)
        assertEquals(z(23, 12), eval(morning, noon, at = at11).until)
        assertEquals("the noon schedule takes over at 12:00", z(23, 14), freeAt(morning, noon, at = at11))
    }

    @Test
    fun freeAtFollowsAQuickBlockIntoASchedule() {
        val lunch = schedule(Condition.Time(weekdays, listOf(TimeWindow(11 * 60, 13 * 60))))
        val quick = QuickBlock(setOf("insta"), z(23, 11, 30).toInstant().toEpochMilli())
        assertEquals(z(23, 13), freeAt(lunch, at = z(23, 10, 50), quick = quick))
    }

    @Test
    fun freeAtCountsUsageAsResetOnceItsPeriodIsOver() {
        val s = schedule(
            Condition.Time(weekdays, listOf(TimeWindow(9 * 60, 17 * 60))),
            Condition.UsageLimit(10, Period.HOUR),
        )
        val used = UsageSnapshot(hourMs = mapOf("insta" to 12 * minute), dayMs = mapOf("insta" to 50 * minute))
        assertEquals("the hour turns; the window alone doesn't block", z(23, 15), freeAt(s, usage = used))
        val daily = schedule(Condition.UsageLimit(30, Period.DAY))
        assertEquals(z(24, 0), freeAt(daily, usage = used))
    }

    @Test
    fun freeAtIsNullWhenItNeverEnds() {
        assertNull(freeAt(schedule(Condition.Always)))
        assertNull(freeAt(quick = QuickBlock(setOf("insta"), null)))
    }
}
