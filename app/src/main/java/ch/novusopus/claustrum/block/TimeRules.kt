package ch.novusopus.claustrum.block

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.BitSet

/** When a [Condition.Time] holds, and when that changes. Minute resolution, local wall time. */
object TimeRules {
    private const val MINUTES_PER_WEEK = 7 * TimeWindow.MINUTES_PER_DAY

    /** How far ahead boundaries are looked for. A week plus a day covers every repeating pattern. */
    private const val LOOKAHEAD_DAYS = 8L

    fun holds(c: Condition.Time, at: LocalDateTime): Boolean {
        val minute = at.hour * 60 + at.minute
        val day = at.dayOfWeek
        val dayBefore = day.minus(1)
        return c.windows.any { w ->
            if (w.crossesMidnight) {
                (day in c.days && minute >= w.startMinute) || (dayBefore in c.days && minute < w.endMinute)
            } else {
                day in c.days && minute >= w.startMinute && minute < w.endMinute
            }
        }
    }

    fun holds(c: Condition.Time, at: ZonedDateTime) = holds(c, at.toLocalDateTime())

    /** Every start and end of a window after [now], soonest first, up to [LOOKAHEAD_DAYS] ahead. */
    fun boundaries(c: Condition.Time, now: ZonedDateTime): List<ZonedDateTime> {
        val today = now.toLocalDate()
        val result = sortedSetOf<ZonedDateTime>(compareBy { it.toInstant() })
        // From yesterday: a window that started then may end today.
        for (offset in -1L..LOOKAHEAD_DAYS) {
            val date = today.plusDays(offset)
            if (date.dayOfWeek !in c.days) continue
            for (w in c.windows) {
                val start = date.atTime(w.startMinute / 60, w.startMinute % 60)
                val endDate = if (w.crossesMidnight || w.endMinute == TimeWindow.MINUTES_PER_DAY) date.plusDays(1) else date
                val endMinute = w.endMinute % TimeWindow.MINUTES_PER_DAY
                val end = endDate.atTime(endMinute / 60, endMinute % 60)
                for (local in listOf(start, end)) {
                    for (instant in Periods.instantsOf(local, now.zone)) {
                        val at = instant.atZone(now.zone)
                        if (at.isAfter(now)) result += at
                    }
                }
            }
        }
        return result.toList()
    }

    /** The next moment at which [c] may switch on or off; null if never. */
    fun nextChange(c: Condition.Time, now: ZonedDateTime): ZonedDateTime? = boundaries(c, now).firstOrNull()

    /**
     * While [c] holds at [now]: when it stops holding. Windows that touch
     * (22:00–24:00 and 00:00–06:00 the next day) count as one. Null if it
     * doesn't stop within the lookahead, i.e. never.
     */
    fun until(c: Condition.Time, now: ZonedDateTime): ZonedDateTime? =
        boundaries(c, now).firstOrNull { !holds(c, it) }

    /** The minutes of the week (Monday 00:00 = 0) at which [c] holds. */
    fun coverage(c: Condition.Time): BitSet {
        val bits = BitSet(MINUTES_PER_WEEK)
        for (day in c.days) {
            val dayStart = (day.value - DayOfWeek.MONDAY.value) * TimeWindow.MINUTES_PER_DAY
            for (w in c.windows) {
                for (i in 0 until w.minutes) bits.set((dayStart + w.startMinute + i) % MINUTES_PER_WEEK)
            }
        }
        return bits
    }
}
