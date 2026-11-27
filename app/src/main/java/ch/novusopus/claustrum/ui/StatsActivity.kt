package ch.novusopus.claustrum.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.block.Sites
import ch.novusopus.claustrum.guard.Apps
import ch.novusopus.claustrum.guard.Usage
import ch.novusopus.claustrum.ui.Ui.add
import ch.novusopus.claustrum.ui.Ui.note
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Statistics, all from the counters on the phone: time in front and opens
 * per app (and per website a schedule names), blocked attempts, hidden
 * notifications, per day or week, with a bar chart. "Statistik löschen"
 * deletes them; while locked today's stay, since the limits count them.
 */
class StatsActivity : Activity() {

    private enum class Range { DAY, WEEK }

    private data class Data(val bars: List<Long>, val rows: List<Usage.Row>)

    private var range = Range.DAY
    /** The day shown, or any day of the week shown. */
    private var day: LocalDate = LocalDate.now()

    private lateinit var title: TextView
    private lateinit var next: Button
    private lateinit var totals: TextView
    private lateinit var chart: BarChart
    private lateinit var list: LinearLayout
    private lateinit var message: TextView

    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val dayFormat = DateTimeFormatter.ofPattern("d.M.")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, getString(R.string.nav_stats))
        page.add(Ui.small(this, getString(R.string.stats_intro)), topDp = 4)

        val ranges = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val dayButton = RadioButton(this).apply { id = View.generateViewId(); setText(R.string.stats_day) }
        val weekButton = RadioButton(this).apply { id = View.generateViewId(); setText(R.string.stats_week) }
        ranges.addView(dayButton)
        ranges.addView(weekButton)
        ranges.check(dayButton.id)
        ranges.setOnCheckedChangeListener { _, id ->
            range = if (id == weekButton.id) Range.WEEK else Range.DAY
            load()
        }
        page.add(ranges, topDp = 12)

        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        nav.addView(Ui.button(this, "‹", borderless = true) { step(-1) })
        title = Ui.text(this, bold = true).apply { gravity = Gravity.CENTER }
        nav.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        next = Ui.button(this, "›", borderless = true) { step(1) }
        nav.addView(next)
        page.add(nav, topDp = 4)

        totals = page.add(Ui.text(this), topDp = 4) as TextView
        chart = page.add(BarChart(this), topDp = 12) as BarChart
        list = page.add(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }, topDp = 16) as LinearLayout

        message = page.add(Ui.small(this), topDp = 24) as TextView
        message.note(null)
        page.add(Ui.button(this, getString(R.string.stats_delete), borderless = true) { confirmDelete() }.apply {
            setTextColor(Ui.errorColor(context))
        }, topDp = 8, wrap = true)
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun step(by: Long) {
        day = if (range == Range.DAY) day.plusDays(by) else day.plusWeeks(by)
        if (day.isAfter(LocalDate.now())) day = LocalDate.now()
        load()
    }

    /** The boundaries of the bars: hours of the day, or days of the week (Monday first). */
    private fun bounds(): List<ZonedDateTime> = when (range) {
        Range.DAY -> {
            val start = day.atStartOfDay(zone)
            val end = day.plusDays(1).atStartOfDay(zone)
            // 23 or 25 hours around daylight saving time.
            generateSequence(start) { it.plusHours(1) }.takeWhile { !it.isAfter(end) }.toList()
        }
        Range.WEEK -> {
            val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            (0..7L).map { monday.plusDays(it).atStartOfDay(zone) }
        }
    }

    private fun load() {
        val bounds = bounds()
        val today = LocalDate.now()
        // Nothing to show after today: the next week starts on the Monday that ends this one.
        next.isEnabled = if (range == Range.DAY) day.isBefore(today) else !bounds.last().toLocalDate().isAfter(today)
        title.text = when (range) {
            Range.DAY -> when (day) {
                today -> getString(R.string.stats_today)
                today.minusDays(1) -> getString(R.string.stats_yesterday)
                else -> "${day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.GERMAN).removeSuffix(".")} ${day.format(dayFormat)}"
            }
            Range.WEEK -> getString(R.string.stats_week_of, bounds.first().format(dayFormat), bounds.last().minusDays(1).format(dayFormat))
        }
        val app = applicationContext
        val self = setOf(packageName)
        Locker.peek({
            val usage = Usage.get(app)
            Data(usage.series(bounds, exclude = self), usage.totals(bounds.first(), bounds.last()).filter { it.pkg !in self })
        }) { result -> result.onSuccess(::render) }
    }

    private fun render(data: Data) {
        val appRows = data.rows.filter { !Sites.isKey(it.pkg) && !it.pkg.startsWith(Sites.KEYWORD_PREFIX) }
        val screenMs = appRows.sumOf { it.ms }
        val opens = appRows.sumOf { it.launches }
        val blocked = data.rows.sumOf { it.blocked }
        val notifications = data.rows.sumOf { it.notifications }
        totals.text = listOf(
            getString(R.string.stats_screen_time, duration(screenMs)),
            resources.getQuantityString(R.plurals.stats_opens, opens, opens),
            resources.getQuantityString(R.plurals.stats_blocked, blocked, blocked),
            resources.getQuantityString(R.plurals.stats_notifications, notifications, notifications),
        ).joinToString(" · ")

        val labels = when (range) {
            Range.DAY -> data.bars.indices.map { if (it % 6 == 0) "$it" else null }
            Range.WEEK -> DayOfWeek.entries.map { it.getDisplayName(TextStyle.SHORT, Locale.GERMAN).removeSuffix(".") }
        }
        val max = data.bars.maxOrNull() ?: 0
        chart.show(data.bars, labels, if (max > 0) getString(R.string.stats_max, duration(max)) else getString(R.string.stats_nothing))

        list.removeAllViews()
        if (data.rows.isEmpty()) list.add(Ui.text(this, getString(R.string.stats_nothing)))
        for (row in data.rows.take(60)) {
            val item = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            item.add(Ui.text(this, name(row.pkg), bold = true))
            val parts = buildList {
                if (row.ms > 0) add(duration(row.ms))
                if (row.launches > 0) add(resources.getQuantityString(R.plurals.stats_opens, row.launches, row.launches))
                if (row.blocked > 0) add(resources.getQuantityString(R.plurals.stats_blocked, row.blocked, row.blocked))
                if (row.notifications > 0) add(resources.getQuantityString(R.plurals.stats_notifications, row.notifications, row.notifications))
            }
            item.add(Ui.small(this, parts.joinToString(" · ")))
            list.add(item, topDp = 8)
        }
    }

    private fun name(key: String): String = when {
        Sites.isKey(key) -> getString(R.string.stats_site, Sites.siteOf(key))
        key.startsWith(Sites.KEYWORD_PREFIX) -> getString(R.string.stats_keyword, key.removePrefix(Sites.KEYWORD_PREFIX))
        else -> Apps.label(this, key)
    }

    private fun duration(ms: Long): String {
        val minutes = (ms / 60_000).toInt()
        return if (minutes == 0 && ms > 0) getString(R.string.stats_under_minute) else Texts.minutes(minutes)
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle(R.string.stats_delete)
            .setMessage(R.string.stats_delete_confirm)
            .setPositiveButton(R.string.stats_delete) { _, _ -> delete() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun delete() {
        val app = applicationContext
        Locker.run({
            val locked = Locker.isLocked(app)
            Usage.get(app).clearStatistics(ZonedDateTime.now(), keepToday = locked)
            locked
        }) { result ->
            result.onSuccess { keptToday ->
                message.note(getString(if (keptToday) R.string.stats_deleted_kept_today else R.string.stats_deleted))
                load()
            }.onFailure { message.note(getString(R.string.unexpected_error)) }
        }
    }
}
