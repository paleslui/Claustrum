package ch.novusopus.claustrum.block

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.util.BitSet

/**
 * "Unlock only outside schedules": when may the code unlock?
 *
 * A schedule is in force during its time windows (all of its Time
 * conditions at once), whatever its other conditions say, and a Quick
 * Block until its end. Schedules without a time window (Always, limits,
 * places) and an indefinite Quick Block don't count: they would never let
 * the code through, and the code must always remain a way out. For the
 * same reason the friction is [Outside.Suspended] if the schedules leave
 * no free stretch in the whole week.
 *
 * With a cooldown, the code is let through only at the start of a free
 * stretch long enough to hold the whole wait ([minFreeMinutes]), and the
 * unlock at its end isn't checked against the schedules again: a short gap
 * between two schedules could otherwise turn every correct code into a
 * refusal, day after day.
 */
object Friction {
    private const val MINUTES_PER_WEEK = 7 * TimeWindow.MINUTES_PER_DAY

    sealed interface Outside {
        /** No schedule in force: the code may unlock now. */
        data object Now : Outside

        /** In force until [at]. */
        data class At(val at: ZonedDateTime) : Outside

        /** The schedules cover every minute of the week: the friction doesn't apply. */
        data object Suspended : Outside
    }

    fun outsideSchedules(rules: Rules, now: ZonedDateTime, minFreeMinutes: Int = 1): Outside {
        val covered = BitSet(MINUTES_PER_WEEK)
        for (s in rules.schedules) {
            if (!s.enabled) continue
            val times = s.conditions.filterIsInstance<Condition.Time>()
            if (times.isEmpty()) continue
            val inForce = TimeRules.coverage(times.first())
            times.drop(1).forEach { inForce.and(TimeRules.coverage(it)) }
            covered.or(inForce)
        }
        val nowMs = now.toInstant().toEpochMilli()
        val quickUntil = rules.quickBlock?.takeIf { it.isActive(nowMs) }?.untilMs
        val need = minFreeMinutes.coerceIn(1, MINUTES_PER_WEEK)
        if (longestFreeRun(covered) < need) return Outside.Suspended

        var at = now.truncatedTo(ChronoUnit.MINUTES)
        if (quickUntil != null) {
            val end = Instant.ofEpochMilli(quickUntil).atZone(now.zone)
            if (end.isAfter(at)) at = end
        }
        // Walk forward minute by minute (on the wall clock) to the first one that starts a long enough free stretch.
        repeat(2 * MINUTES_PER_WEEK) {
            if (freeFor(covered, at, need)) {
                return if (!at.isAfter(now)) Outside.Now else Outside.At(at)
            }
            at = at.plusMinutes(1).truncatedTo(ChronoUnit.MINUTES)
        }
        return Outside.Suspended
    }

    /** The [need] minutes from [at] are all free. */
    private fun freeFor(covered: BitSet, at: ZonedDateTime, need: Int): Boolean {
        val start = minuteOfWeek(at)
        return (0 until need).none { covered[(start + it) % MINUTES_PER_WEEK] }
    }

    /** The longest run of free minutes, the week taken as a ring. */
    private fun longestFreeRun(covered: BitSet): Int {
        if (covered.isEmpty) return MINUTES_PER_WEEK
        var best = 0
        var run = 0
        for (i in 0 until 2 * MINUTES_PER_WEEK) {
            if (covered[i % MINUTES_PER_WEEK]) run = 0 else best = maxOf(best, ++run)
        }
        return minOf(best, MINUTES_PER_WEEK)
    }

    private fun minuteOfWeek(at: ZonedDateTime): Int =
        (at.dayOfWeek.value - DayOfWeek.MONDAY.value) * TimeWindow.MINUTES_PER_DAY + at.hour * 60 + at.minute
}
