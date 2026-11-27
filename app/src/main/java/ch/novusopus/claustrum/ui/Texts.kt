package ch.novusopus.claustrum.ui

import android.content.Context
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.block.Condition
import ch.novusopus.claustrum.block.Extra
import ch.novusopus.claustrum.block.LatLon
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
        val r = context.resources
        val parts = buildList {
            when {
                s.mode == TargetMode.ALLOW_LISTED && s.apps.isEmpty() -> add(context.getString(R.string.apps_all))
                s.mode == TargetMode.ALLOW_LISTED -> add(r.getQuantityString(R.plurals.apps_allowed, s.apps.size, s.apps.size))
                s.apps.isNotEmpty() -> add(r.getQuantityString(R.plurals.apps_blocked, s.apps.size, s.apps.size))
            }
            if (s.sites.isNotEmpty()) add(r.getQuantityString(R.plurals.sites_count, s.sites.size, s.sites.size))
            if (s.keywords.isNotEmpty()) add(r.getQuantityString(R.plurals.keywords_count, s.keywords.size, s.keywords.size))
            if (s.blockUnsupportedBrowsers) add(context.getString(R.string.summary_unsupported))
            when {
                !s.blockLaunch -> add(context.getString(R.string.summary_notifications_only))
                s.blockNotifications -> add(context.getString(R.string.summary_notifications_too))
            }
        }
        return (parts + s.conditions.map { condition(context, it) }).joinToString(" · ")
    }

    fun condition(context: Context, c: Condition): String = when (c) {
        Condition.Always -> context.getString(R.string.cond_always)
        is Condition.Time -> "${days(context, c.days)} ${c.windows.joinToString(", ") { window(it) }}".trim()
        is Condition.UsageLimit -> context.getString(R.string.cond_usage_summary, minutes(c.minutes), period(context, c.period))
        is Condition.LaunchLimit ->
            context.resources.getQuantityString(R.plurals.cond_launches_summary, c.count, c.count, period(context, c.period))
        is Condition.Place -> unknown(
            context,
            context.getString(if (c.inside) R.string.cond_place_inside else R.string.cond_place_outside, distance(c.radiusM), coordinates(c.center)),
            c.unknownHolds,
        )
        is Condition.Wifi -> unknown(
            context,
            context.getString(R.string.cond_wifi_summary, c.ssids.sorted().joinToString(", ") { "„$it“" }),
            c.unknownHolds,
        )
    }

    private fun unknown(context: Context, text: String, holds: Boolean) =
        if (holds) "$text ${context.getString(R.string.cond_unknown_holds)}" else text

    /** "250 m", "1.5 km". */
    fun distance(m: Int): String = when {
        m < 1000 -> "$m m"
        m % 1000 == 0 -> "${m / 1000} km"
        else -> String.format(Locale.ROOT, "%.1f km", m / 1000.0)
    }

    /** "47.37790, 8.54030": five decimals, about a metre. */
    fun coordinates(p: LatLon): String = String.format(Locale.ROOT, "%.5f, %.5f", p.lat, p.lon)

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
        is Loosening.FewerSites -> context.getString(R.string.loosen_sites, l.name)
        is Loosening.LaunchUnblocked -> context.getString(R.string.loosen_launch, l.name)
        is Loosening.NotificationsUnblocked -> context.getString(R.string.loosen_notifications, l.name)
        is Loosening.ExtraOff -> context.getString(R.string.loosen_extra, context.getString(extra(l.extra)))
        Loosening.QuickBlockWeakened -> context.getString(R.string.loosen_quick)
        Loosening.StrictModeOff -> context.getString(R.string.loosen_strict)
    }

    fun extra(e: Extra) = when (e) {
        Extra.INSTALL -> R.string.extra_install
        Extra.UNINSTALL -> R.string.extra_uninstall
        Extra.RECENTS -> R.string.extra_recents
        Extra.SETTINGS -> R.string.extra_settings
        Extra.COOLDOWN -> R.string.extra_cooldown
        Extra.CHARGER -> R.string.extra_charger
        Extra.OUTSIDE_SCHEDULES -> R.string.extra_outside
    }

    fun needsCode(context: Context, loosenings: List<Loosening>) =
        context.getString(R.string.edit_needs_code, loosenings.joinToString(", ") { loosening(context, it) })
}
