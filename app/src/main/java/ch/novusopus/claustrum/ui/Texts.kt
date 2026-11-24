package ch.novusopus.claustrum.ui

import android.content.Context
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.block.Condition
import ch.novusopus.claustrum.block.Loosening
import ch.novusopus.claustrum.block.Period
import ch.novusopus.claustrum.block.Schedule
import ch.novusopus.claustrum.block.TargetMode
import ch.novusopus.claustrum.block.TimeWindow
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/** Rules described in German, for lists and editors. */
object Texts {

    fun schedule(context: Context, s: Schedule): String {
        val apps = context.resources.getQuantityString(
            if (s.mode == TargetMode.ALLOW_LISTED) R.plurals.apps_allowed else R.plurals.apps_blocked, s.apps.size, s.apps.size,
        )
        return (listOf(apps) + s.conditions.map { condition(context, it) }).joinToString(" · ")
    }

    fun condition(context: Context, c: Condition): String = when (c) {
        Condition.Always -> context.getString(R.string.cond_always)
        is Condition.Time -> "${days(context, c.days)} ${c.windows.joinToString(", ") { window(it) }}".trim()
        is Condition.UsageLimit -> context.getString(R.string.cond_usage_summary, minutes(c.minutes), period(context, c.period))
        is Condition.LaunchLimit ->
            context.resources.getQuantityString(R.plurals.cond_launches_summary, c.count, c.count, period(context, c.period))
    }

    fun period(context: Context, p: Period) = context.getString(if (p == Period.HOUR) R.string.per_hour else R.string.per_day)

    fun day(d: DayOfWeek) = d.getDisplayName(TextStyle.SHORT, Locale.GERMAN).removeSuffix(".")

    /** "täglich", "Mo–Fr", "Sa, So", "Mo, Mi–Fr". */
    fun days(context: Context, days: Set<DayOfWeek>): String {
        if (days.isEmpty()) return context.getString(R.string.days_none)
        if (days.size == 7) return context.getString(R.string.days_all)
        val runs = mutableListOf<MutableList<DayOfWeek>>()
        for (d in DayOfWeek.entries) {
            if (d !in days) continue
            val last = runs.lastOrNull()
            if (last != null && last.last().value == d.value - 1) last += d else runs += mutableListOf(d)
        }
        return runs.joinToString(", ") { run ->
            if (run.size >= 3) "${day(run.first())}–${day(run.last())}" else run.joinToString(", ") { day(it) }
        }
    }

    fun window(w: TimeWindow) = "${clock(w.startMinute)}–${clock(w.endMinute)}"

    fun clock(minuteOfDay: Int) = "%02d:%02d".format(minuteOfDay / 60 % 24, minuteOfDay % 60)
        .let { if (minuteOfDay == TimeWindow.MINUTES_PER_DAY) "24:00" else it }

    /** "45 min", "1 h", "1 h 30 min". */
    fun minutes(m: Int): String = when {
        m < 60 -> "$m min"
        m % 60 == 0 -> "${m / 60} h"
        else -> "${m / 60} h ${m % 60} min"
    }

    fun loosening(context: Context, l: Loosening): String = when (l) {
        is Loosening.ScheduleRemoved -> context.getString(R.string.loosen_removed, l.name)
        is Loosening.ScheduleDisabled -> context.getString(R.string.loosen_disabled, l.name)
        is Loosening.FewerApps -> context.getString(R.string.loosen_apps, l.name)
        is Loosening.WeakerConditions -> context.getString(R.string.loosen_conditions, l.name)
        Loosening.QuickBlockWeakened -> context.getString(R.string.loosen_quick)
        Loosening.StrictModeOff -> context.getString(R.string.loosen_strict)
    }

    fun needsCode(context: Context, loosenings: List<Loosening>) =
        context.getString(R.string.edit_needs_code, loosenings.joinToString(", ") { loosening(context, it) })
}
