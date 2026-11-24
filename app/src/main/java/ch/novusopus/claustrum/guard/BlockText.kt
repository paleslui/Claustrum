package ch.novusopus.claustrum.guard

import android.content.Context
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.block.Block
import ch.novusopus.claustrum.block.Period
import ch.novusopus.claustrum.block.Reason
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Why an app is blocked and until when, in German, for the block screen and the main screen. */
object BlockText {
    private val hhmm = DateTimeFormatter.ofPattern("HH:mm")
    private val date = DateTimeFormatter.ofPattern("d.M.")

    /** One line per block: "📵 Social: Gesperrt bis 18:00 · Stundenkontingent aufgebraucht, wieder ab 15:00". */
    fun lines(context: Context, blocks: List<Block>, now: ZonedDateTime): List<String> = blocks.map { block ->
        val head = if (block.scheduleId == null) "" else "${block.icon} ${block.name}: ".trimStart()
        val parts = buildList {
            if (block.allowList) add(context.getString(R.string.reason_allowlist))
            block.reasons.forEach { reason -> text(context, reason, now)?.let(::add) }
        }
        head + parts.ifEmpty { listOf(context.getString(R.string.reason_always)) }.joinToString(" · ")
    }

    fun text(context: Context, reason: Reason, now: ZonedDateTime): String? = when (reason) {
        is Reason.Quick -> reason.until?.let { context.getString(R.string.reason_quick_until, at(context, it, now)) }
            ?: context.getString(R.string.reason_quick_forever)
        Reason.Always -> context.getString(R.string.reason_always)
        is Reason.Window -> reason.until?.let { context.getString(R.string.reason_window_until, at(context, it, now)) }
            ?: context.getString(R.string.reason_window_open)
        is Reason.UsageUsedUp -> context.getString(
            if (reason.period == Period.HOUR) R.string.reason_usage_hour else R.string.reason_usage_day,
            at(context, reason.resetsAt, now),
        )
        is Reason.LaunchesUsedUp -> context.resources.getQuantityString(
            if (reason.period == Period.HOUR) R.plurals.reason_launches_hour else R.plurals.reason_launches_day,
            reason.limit, reason.used, reason.limit,
        )
        is Reason.AtPlace -> context.getString(
            when {
                !reason.known -> R.string.reason_place_unknown
                reason.inside -> R.string.reason_place_inside
                else -> R.string.reason_place_outside
            }
        )
        is Reason.OnWifi -> reason.ssid?.let { context.getString(R.string.reason_wifi, it) }
            ?: context.getString(R.string.reason_wifi_unknown)
    }

    /** "18:00", "Mitternacht", "morgen 06:00", "Mo 06:00", "24.11. 06:00". */
    fun at(context: Context, at: ZonedDateTime, now: ZonedDateTime): String {
        val local = at.withZoneSameInstant(now.zone)
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), local.toLocalDate())
        val time = local.format(hhmm)
        return when {
            days == 0L -> time
            days == 1L && local.hour == 0 && local.minute == 0 -> context.getString(R.string.at_midnight)
            days == 1L -> context.getString(R.string.at_tomorrow, time)
            days in 2..6 -> "${local.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.GERMAN).removeSuffix(".")} $time"
            else -> "${local.format(date)} $time"
        }
    }
}
