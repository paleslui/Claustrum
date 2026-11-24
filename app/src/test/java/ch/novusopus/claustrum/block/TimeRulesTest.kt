package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import java.time.DayOfWeek.THURSDAY
import java.time.DayOfWeek.TUESDAY
import java.time.DayOfWeek.WEDNESDAY
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class TimeRulesTest {
    private val zurich = ZoneId.of("Europe/Zurich")
    private val weekdays = setOf(MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY)

    // 2026-11-23 is a Monday.
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 11, day, hour, minute)
    private fun z(day: Int, hour: Int, minute: Int = 0) = at(day, hour, minute).atZone(zurich)
    private fun w(from: String, to: String) = TimeWindow(minutes(from), minutes(to))
    private fun minutes(hhmm: String) = hhmm.substringBefore(':').toInt() * 60 + hhmm.substringAfter(':').toInt()

    @Test
    fun plainWindowOnWeekdays() {
        val c = Condition.Time(weekdays, listOf(w("09:00", "17:00")))
        assertTrue(TimeRules.holds(c, at(23, 9)))
        assertTrue(TimeRules.holds(c, at(23, 16, 59)))
        assertFalse(TimeRules.holds(c, at(23, 8, 59)))
        assertFalse(TimeRules.holds(c, at(23, 17)))
        assertFalse("Saturday", TimeRules.holds(c, at(28, 12)))
    }

    @Test
    fun windowAcrossMidnightBelongsToTheDayItStarts() {
        val c = Condition.Time(setOf(FRIDAY), listOf(w("22:00", "06:00")))
        assertTrue(TimeRules.holds(c, at(27, 22)))
        assertTrue(TimeRules.holds(c, at(27, 23, 59)))
        assertTrue("Saturday early is still Friday's night", TimeRules.holds(c, at(28, 0)))
        assertTrue(TimeRules.holds(c, at(28, 5, 59)))
        assertFalse(TimeRules.holds(c, at(28, 6)))
        assertFalse(TimeRules.holds(c, at(27, 21, 59)))
        assertFalse("Friday early belongs to Thursday, which isn't selected", TimeRules.holds(c, at(27, 3)))
        assertFalse("Saturday night isn't selected", TimeRules.holds(c, at(28, 23)))
    }

    @Test
    fun sundayNightRunsIntoMonday() {
        val c = Condition.Time(setOf(SUNDAY), listOf(w("22:00", "06:00")))
        assertTrue(TimeRules.holds(c, at(23, 5)))
        assertFalse(TimeRules.holds(c, at(24, 5)))
        assertEquals(z(23, 6), TimeRules.until(c, z(23, 5)))
    }

    @Test
    fun equalStartAndEndIsAFullDay() {
        val allDay = Condition.Time(setOf(MONDAY), listOf(TimeWindow(0, 0)))
        assertTrue(TimeRules.holds(allDay, at(23, 0)))
        assertTrue(TimeRules.holds(allDay, at(23, 23, 59)))
        assertFalse(TimeRules.holds(allDay, at(24, 0)))
        assertEquals(1440, TimeWindow(600, 600).minutes)
        val fromTen = Condition.Time(setOf(MONDAY), listOf(TimeWindow(600, 600)))
        assertTrue(TimeRules.holds(fromTen, at(24, 9, 59)))
        assertFalse(TimeRules.holds(fromTen, at(24, 10)))
    }

    @Test
    fun endAtMidnightStaysOnItsDay() {
        val c = Condition.Time(setOf(MONDAY), listOf(TimeWindow(minutes("20:00"), 1440)))
        assertTrue(TimeRules.holds(c, at(23, 23, 59)))
        assertFalse(TimeRules.holds(c, at(24, 0)))
        assertEquals(z(24, 0), TimeRules.until(c, z(23, 21)))
    }

    @Test
    fun untilMergesWindowsThatTouch() {
        val c = Condition.Time(setOf(MONDAY, TUESDAY), listOf(TimeWindow(minutes("22:00"), 1440), w("00:00", "06:00")))
        assertEquals(z(24, 6), TimeRules.until(c, z(23, 23)))
        val sameDay = Condition.Time(weekdays, listOf(w("09:00", "12:00"), w("12:00", "14:00")))
        assertEquals(z(23, 14), TimeRules.until(sameDay, z(23, 10)))
    }

    @Test
    fun untilIsNullWhenItNeverEnds() {
        val always = Condition.Time(DayOfWeek.entries.toSet(), listOf(TimeWindow(0, 0)))
        assertNull(TimeRules.until(always, z(23, 12)))
        assertNull(TimeRules.nextChange(Condition.Time(emptySet(), listOf(w("09:00", "10:00"))), z(23, 12)))
    }

    @Test
    fun nextChangeFindsTheNextStartOrEnd() {
        val c = Condition.Time(weekdays, listOf(w("09:00", "17:00")))
        assertEquals(z(23, 17), TimeRules.nextChange(c, z(23, 12)))
        assertEquals(z(24, 9), TimeRules.nextChange(c, z(23, 18)))
        // Friday evening: next is Monday morning.
        assertEquals(z(30, 9), TimeRules.nextChange(c, z(27, 18)))
    }

    @Test
    fun springForwardEndsAWindowAtTheJump() {
        // 2026-03-29, Sunday: 02:00 CET jumps to 03:00 CEST (01:00 UTC).
        val jump = ZonedDateTime.of(2026, 3, 29, 1, 0, 0, 0, ZoneOffset.UTC).withZoneSameInstant(zurich)
        val endsInGap = Condition.Time(setOf(SUNDAY), listOf(w("01:00", "02:30")))
        val before = ZonedDateTime.of(2026, 3, 29, 1, 30, 0, 0, zurich)
        assertEquals(jump.toInstant(), TimeRules.until(endsInGap, before)!!.toInstant())

        val startsInGap = Condition.Time(setOf(SUNDAY), listOf(w("02:30", "04:00")))
        val early = ZonedDateTime.of(2026, 3, 29, 1, 59, 0, 0, zurich)
        assertEquals(jump.toInstant(), TimeRules.nextChange(startsInGap, early)!!.toInstant())
        assertTrue(TimeRules.holds(startsInGap, jump))
        assertEquals(ZonedDateTime.of(2026, 3, 29, 4, 0, 0, 0, zurich), TimeRules.until(startsInGap, jump))
    }

    @Test
    fun fallBackRepeatsTheWindowsHour() {
        // 2026-10-25, Sunday: 03:00 CEST goes back to 02:00 CET (01:00 UTC); 02:00–03:00 happens twice.
        val c = Condition.Time(setOf(SUNDAY), listOf(w("00:00", "02:30")))
        val firstPass = ZonedDateTime.ofLocal(LocalDateTime.of(2026, 10, 25, 2, 15), zurich, ZoneOffset.ofHours(2))
        val secondPass = ZonedDateTime.ofLocal(LocalDateTime.of(2026, 10, 25, 2, 15), zurich, ZoneOffset.ofHours(1))
        assertTrue(TimeRules.holds(c, firstPass))
        assertTrue(TimeRules.holds(c, secondPass))
        assertEquals(firstPass.plusMinutes(15).toInstant(), TimeRules.until(c, firstPass)!!.toInstant())
        assertEquals(secondPass.plusMinutes(15).toInstant(), TimeRules.until(c, secondPass)!!.toInstant())
        // Both 02:30s are boundaries, an hour apart.
        val ends = TimeRules.boundaries(c, firstPass).take(2).map { it.toInstant() }
        assertEquals(listOf(firstPass.plusMinutes(15).toInstant(), firstPass.plusMinutes(75).toInstant()), ends)
    }

    @Test
    fun coverageCountsMinutesAndWrapsTheWeek() {
        val c = Condition.Time(setOf(SUNDAY), listOf(w("22:00", "06:00")))
        val bits = TimeRules.coverage(c)
        assertEquals(8 * 60, bits.cardinality())
        assertTrue("Monday 05:59", bits[5 * 60 + 59])
        assertFalse("Monday 06:00", bits[6 * 60])
        assertTrue("Sunday 22:00", bits[6 * 1440 + 22 * 60])
        assertEquals(2 * 1440, TimeRules.coverage(Condition.Time(setOf(SATURDAY, SUNDAY), listOf(TimeWindow(0, 0)))).cardinality())
    }
}
