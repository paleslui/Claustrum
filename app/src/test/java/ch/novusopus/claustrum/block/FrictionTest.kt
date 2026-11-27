package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

class FrictionTest {
    private val zurich = ZoneId.of("Europe/Zurich")
    // Monday 2026-11-23, 14:20.
    private val now = ZonedDateTime.of(2026, 11, 23, 14, 20, 0, 0, zurich)
    private fun z(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, zurich)
    private val weekdays = DayOfWeek.entries.take(5).toSet()
    private fun time(days: Set<DayOfWeek>, from: Int, to: Int) = Condition.Time(days, listOf(TimeWindow(from * 60, to * 60)))
    private fun s(vararg c: Condition, id: String = "s", enabled: Boolean = true) =
        Schedule(id, "S", "", enabled, apps = setOf("a"), conditions = c.toList())

    private fun outside(vararg schedules: Schedule, quick: QuickBlock? = null, at: ZonedDateTime = now) =
        Friction.outsideSchedules(Rules(schedules.toList(), quick), at)

    @Test
    fun freeOutsideEveryWindow() {
        assertEquals(Friction.Outside.Now, outside())
        assertEquals(Friction.Outside.Now, outside(s(time(weekdays, 18, 22))))
    }

    @Test
    fun inAWindowUntilItEnds() {
        assertEquals(Friction.Outside.At(z(23, 17)), outside(s(time(weekdays, 9, 17))))
    }

    @Test
    fun touchingWindowsAndOverlappingSchedulesChain() {
        val a = s(time(weekdays, 9, 15), id = "a")
        val b = s(time(weekdays, 15, 18), id = "b")
        assertEquals(Friction.Outside.At(z(23, 18)), outside(a, b))
    }

    @Test
    fun overMidnightIntoTheNextDay() {
        val night = s(time(DayOfWeek.entries.toSet(), 22, 6))
        assertEquals(Friction.Outside.At(z(24, 6)), outside(night, at = z(23, 23, 30)))
    }

    @Test
    fun onlyTimeWindowsCount() {
        assertEquals("Always alone would lock the code out forever", Friction.Outside.Now, outside(s(Condition.Always)))
        assertEquals(Friction.Outside.Now, outside(s(Condition.UsageLimit(10, Period.HOUR))))
        assertEquals("a window with a limit is in force for the whole window",
            Friction.Outside.At(z(23, 17)), outside(s(time(weekdays, 9, 17), Condition.UsageLimit(10, Period.DAY))))
        assertEquals("disabled schedules don't count", Friction.Outside.Now, outside(s(time(weekdays, 9, 17), enabled = false)))
    }

    @Test
    fun severalTimeConditionsInForceOnlyWhereTheyOverlap() {
        val both = s(time(weekdays, 9, 17), time(DayOfWeek.entries.toSet(), 12, 20))
        assertEquals(Friction.Outside.At(z(23, 17)), outside(both))
        assertEquals(Friction.Outside.Now, outside(both, at = z(23, 10)))
    }

    @Test
    fun aTimedQuickBlockCountsAnIndefiniteOneDoesnt() {
        val until = z(23, 15, 30)
        assertEquals(Friction.Outside.At(until), outside(quick = QuickBlock(setOf("a"), until.toInstant().toEpochMilli())))
        assertEquals(Friction.Outside.Now, outside(quick = QuickBlock(setOf("a"), null)))
        assertEquals("then a window takes over", Friction.Outside.At(z(23, 17)),
            outside(s(time(weekdays, 15, 17)), quick = QuickBlock(setOf("a"), until.toInstant().toEpochMilli())))
    }

    @Test
    fun noFreeMinuteAllWeekSuspendsIt() {
        val allDay = s(time(DayOfWeek.entries.toSet(), 0, 0))
        assertEquals(Friction.Outside.Suspended, outside(allDay))
        val halves = arrayOf(s(time(DayOfWeek.entries.toSet(), 0, 12), id = "a"), s(time(DayOfWeek.entries.toSet(), 12, 24), id = "b"))
        assertEquals(Friction.Outside.Suspended, outside(*halves))
        assertEquals("one free minute is enough", Friction.Outside.At(z(29, 23, 59)),
            outside(s(Condition.Time(DayOfWeek.entries.toSet(), listOf(TimeWindow(0, 23 * 60 + 59))), id = "a"),
                s(Condition.Time(DayOfWeek.entries.toSet() - DayOfWeek.SUNDAY, listOf(TimeWindow(23 * 60 + 59, 24 * 60))), id = "b")))
    }

    @Test
    fun withACooldownOnlyAFreeStretchThatHoldsTheWholeWait() {
        // 22:00–08:00 and 08:05–21:58: gaps of 5 and 2 minutes.
        val night = s(time(DayOfWeek.entries.toSet(), 22, 8), id = "n")
        val day = s(Condition.Time(DayOfWeek.entries.toSet(), listOf(TimeWindow(8 * 60 + 5, 21 * 60 + 58))), id = "d")
        assertEquals("without a cooldown the 2-minute gap is enough", Friction.Outside.At(z(23, 21, 58)), outside(night, day))
        assertEquals(Friction.Outside.At(z(24, 8, 0)), Friction.outsideSchedules(Rules(listOf(night, day)), now, minFreeMinutes = 3))
        assertEquals("no gap holds an 11-minute wait: suspended, never a lock-out",
            Friction.Outside.Suspended, Friction.outsideSchedules(Rules(listOf(night, day)), now, minFreeMinutes = 11))
        assertEquals(Friction.Outside.Now, Friction.outsideSchedules(Rules(), now, minFreeMinutes = 11))
    }
}
