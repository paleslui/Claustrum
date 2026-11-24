package ch.novusopus.claustrum.block

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * Clock hours and days in local time. Usage limits reset at every :00 and
 * at 00:00. Around daylight saving time the local hour is what counts: the
 * hour that's skipped in spring doesn't exist, and the hour that repeats in
 * autumn is two separate hours (each its own [hourStart]).
 */
object Periods {
    fun hourStart(at: ZonedDateTime): ZonedDateTime = at.truncatedTo(ChronoUnit.HOURS)

    fun nextHour(at: ZonedDateTime): ZonedDateTime = hourStart(at).plusHours(1)

    fun dayStart(at: ZonedDateTime): ZonedDateTime = at.toLocalDate().atStartOfDay(at.zone)

    fun nextDay(at: ZonedDateTime): ZonedDateTime = at.toLocalDate().plusDays(1).atStartOfDay(at.zone)

    fun start(period: Period, at: ZonedDateTime) = if (period == Period.HOUR) hourStart(at) else dayStart(at)

    fun next(period: Period, at: ZonedDateTime) = if (period == Period.HOUR) nextHour(at) else nextDay(at)

    /** A piece of [from, to) that lies within one local hour. */
    data class Piece(val hourStart: ZonedDateTime, val ms: Long)

    /** Splits [from, to) at every local hour boundary. */
    fun splitByHour(from: Instant, to: Instant, zone: ZoneId): List<Piece> {
        val pieces = mutableListOf<Piece>()
        var cursor = from
        while (cursor < to) {
            val start = hourStart(cursor.atZone(zone))
            val next = start.plusHours(1).toInstant()
            // Can't happen with whole-hour offsets; stops a loop if it ever does.
            if (next <= cursor) break
            val end = if (next < to) next else to
            pieces += Piece(start, end.toEpochMilli() - cursor.toEpochMilli())
            cursor = end
        }
        return pieces
    }

    /**
     * Every instant at which the wall clock shows [local]: one normally, two
     * in the hour that repeats in autumn. In the hour skipped in spring the
     * wall clock never shows it; the first moment after it is the jump itself.
     */
    fun instantsOf(local: LocalDateTime, zone: ZoneId): List<Instant> {
        val rules = zone.rules
        val offsets = rules.getValidOffsets(local)
        return if (offsets.isEmpty()) listOf(rules.getTransition(local).instant) else offsets.map(local::toInstant)
    }
}
