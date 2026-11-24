package ch.novusopus.claustrum.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class PeriodsTest {
    private val zurich = ZoneId.of("Europe/Zurich")
    private val minute = 60_000L

    @Test
    fun hourAndDayBoundaries() {
        val now = ZonedDateTime.of(2026, 11, 23, 14, 37, 12, 0, zurich)
        assertEquals(ZonedDateTime.of(2026, 11, 23, 14, 0, 0, 0, zurich), Periods.hourStart(now))
        assertEquals(ZonedDateTime.of(2026, 11, 23, 15, 0, 0, 0, zurich), Periods.nextHour(now))
        assertEquals(ZonedDateTime.of(2026, 11, 23, 0, 0, 0, 0, zurich), Periods.dayStart(now))
        assertEquals(ZonedDateTime.of(2026, 11, 24, 0, 0, 0, 0, zurich), Periods.nextDay(now))
        val lateEvening = ZonedDateTime.of(2026, 11, 23, 23, 30, 0, 0, zurich)
        assertEquals(ZonedDateTime.of(2026, 11, 24, 0, 0, 0, 0, zurich), Periods.nextHour(lateEvening))
        assertEquals(Periods.nextDay(lateEvening), Periods.next(Period.DAY, lateEvening))
        assertEquals(Periods.nextHour(lateEvening), Periods.next(Period.HOUR, lateEvening))
    }

    @Test
    fun springForwardSkipsAnHourAndTheDayIs23HoursLong() {
        val beforeJump = ZonedDateTime.of(2026, 3, 29, 1, 30, 0, 0, zurich)
        val next = Periods.nextHour(beforeJump)
        assertEquals(ZonedDateTime.of(2026, 3, 29, 3, 0, 0, 0, zurich), next)
        assertEquals(30 * minute, Duration.between(beforeJump, next).toMillis())
        val day = Periods.dayStart(beforeJump)
        assertEquals(23L, Duration.between(day, Periods.nextDay(beforeJump)).toHours())
    }

    @Test
    fun fallBackMakesTheRepeatedHourTwoHours() {
        val firstPass = ZonedDateTime.ofLocal(LocalDateTime.of(2026, 10, 25, 2, 15), zurich, ZoneOffset.ofHours(2))
        val secondPass = ZonedDateTime.ofLocal(LocalDateTime.of(2026, 10, 25, 2, 15), zurich, ZoneOffset.ofHours(1))
        val first = Periods.hourStart(firstPass)
        val second = Periods.hourStart(secondPass)
        assertNotEquals(first.toInstant(), second.toInstant())
        assertEquals(second.toInstant(), Periods.nextHour(firstPass).toInstant())
        assertEquals(25L, Duration.between(Periods.dayStart(firstPass), Periods.nextDay(firstPass)).toHours())
    }

    @Test
    fun halfHourZonesResetAtTheirOwnFullHour() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val now = ZonedDateTime.of(2026, 11, 23, 10, 45, 0, 0, kolkata)
        assertEquals(ZonedDateTime.of(2026, 11, 23, 10, 0, 0, 0, kolkata), Periods.hourStart(now))
    }

    @Test
    fun splitByHourCutsAtEachFullHour() {
        val from = ZonedDateTime.of(2026, 11, 23, 13, 50, 0, 0, zurich).toInstant()
        val pieces = Periods.splitByHour(from, from.plusSeconds(30 * 60), zurich)
        assertEquals(listOf(10 * minute, 20 * minute), pieces.map { it.ms })
        assertEquals(listOf(13, 14), pieces.map { it.hourStart.hour })
        assertEquals(emptyList<Periods.Piece>(), Periods.splitByHour(from, from, zurich))
    }

    @Test
    fun splitByHourKeepsTheRepeatedHoursApart() {
        val from = ZonedDateTime.ofLocal(LocalDateTime.of(2026, 10, 25, 1, 50), zurich, ZoneOffset.ofHours(2)).toInstant()
        val to = ZonedDateTime.ofLocal(LocalDateTime.of(2026, 10, 25, 2, 10), zurich, ZoneOffset.ofHours(1)).toInstant()
        val pieces = Periods.splitByHour(from, to, zurich)
        assertEquals(listOf(10 * minute, 60 * minute, 10 * minute), pieces.map { it.ms })
        assertEquals(listOf("+02:00", "+02:00", "+01:00"), pieces.map { it.hourStart.offset.id })
    }

    @Test
    fun instantsOfHandlesGapsAndOverlaps() {
        assertEquals(1, Periods.instantsOf(LocalDateTime.of(2026, 11, 23, 9, 0), zurich).size)
        assertEquals(2, Periods.instantsOf(LocalDateTime.of(2026, 10, 25, 2, 30), zurich).size)
        val gap = Periods.instantsOf(LocalDateTime.of(2026, 3, 29, 2, 30), zurich)
        assertEquals(listOf(ZonedDateTime.of(2026, 3, 29, 1, 0, 0, 0, ZoneOffset.UTC).toInstant()), gap)
    }
}
