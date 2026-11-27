package ch.novusopus.claustrum.ui

import android.app.Activity
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.block.QuickBlock
import ch.novusopus.claustrum.block.Rules
import ch.novusopus.claustrum.guard.Apps
import ch.novusopus.claustrum.guard.BlockText
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.ui.Ui.add
import ch.novusopus.claustrum.ui.Ui.note
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Block apps now: until a time, or indefinitely. Starting, extending and
 * adding apps are tightening; ending, shortening or removing apps need the
 * code while locked in Strict Mode.
 */
class QuickBlockActivity : Activity() {

    private enum class End { KEEP, M30, H1, H2, H4, AT, FOREVER }

    companion object {
        private const val PICK_APPS = 1
    }

    private var current: QuickBlock? = null
    private var apps: Set<String> = emptySet()
    private var end = End.H1
    private var atMinute = 18 * 60

    private lateinit var state: TextView
    private lateinit var appsButton: Button
    private lateinit var appsText: TextView
    private lateinit var ends: RadioGroup
    private lateinit var atButton: RadioButton
    private lateinit var keepButton: RadioButton
    private val optionIds = HashMap<End, Int>()
    private lateinit var applyButton: Button
    private lateinit var stopButton: Button
    private lateinit var message: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, getString(R.string.nav_quick))
        state = page.add(Ui.text(this, bold = true), topDp = 12) as TextView
        appsButton = page.add(Ui.button(this, "") {
            startActivityForResult(AppPickerActivity.intent(this, apps), PICK_APPS)
        }, topDp = 16, wrap = true) as Button
        appsText = page.add(Ui.small(this)) as TextView

        page.add(Ui.text(this, getString(R.string.quick_until), bold = true), topDp = 16)
        ends = RadioGroup(this)
        keepButton = option(End.KEEP, getString(R.string.quick_keep))
        option(End.M30, getString(R.string.quick_30m))
        option(End.H1, getString(R.string.quick_1h))
        option(End.H2, getString(R.string.quick_2h))
        option(End.H4, getString(R.string.quick_4h))
        atButton = option(End.AT, getString(R.string.quick_at))
        option(End.FOREVER, getString(R.string.quick_forever))
        ends.setOnCheckedChangeListener { _, id -> optionIds.entries.firstOrNull { it.value == id }?.let { end = it.key } }
        atButton.setOnClickListener { pickTime() }
        page.add(ends)

        message = page.add(Ui.text(this), topDp = 12) as TextView
        message.note(null)
        applyButton = page.add(Ui.button(this, "") { apply() }, topDp = 12, wrap = true) as Button
        stopButton = page.add(Ui.button(this, getString(R.string.quick_stop), borderless = true) { stop() }.apply {
            setTextColor(Ui.errorColor(context))
        }, topDp = 8, wrap = true) as Button

        load()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_APPS && resultCode == RESULT_OK) {
            AppPickerActivity.result(data)?.let { apps = it }
            render()
        }
    }

    private fun option(which: End, label: String): RadioButton =
        RadioButton(this).apply {
            id = View.generateViewId().also { optionIds[which] = it }
            text = label
        }.also(ends::addView)

    private fun load() {
        val stored = RulesStore.get(this).quickBlock
        val q = stored?.takeIf { it.isActive(System.currentTimeMillis()) }
        current = q
        // An ended Quick Block keeps its apps for the next start.
        apps = stored?.apps?.takeIf { apps.isEmpty() || q != null } ?: apps
        end = if (q != null) End.KEEP else End.H1
        ends.check(optionIds.getValue(end))
        render()
    }

    private fun render() {
        val q = current
        val now = ZonedDateTime.now()
        state.text = when {
            q == null -> getString(R.string.quick_off)
            q.untilMs == null -> getString(R.string.quick_running_forever)
            else -> getString(R.string.quick_running_until, BlockText.at(this, Instant.ofEpochMilli(q.untilMs).atZone(now.zone), now))
        }
        appsButton.text = getString(R.string.quick_apps, apps.size)
        appsText.text = apps.map { Apps.label(this, it) }.sortedWith(String.CASE_INSENSITIVE_ORDER).joinToString(", ")
            .ifEmpty { getString(R.string.edit_apps_none) }
        keepButton.visibility = Ui.visibleIf(q != null)
        atButton.text = if (end == End.AT) getString(R.string.quick_at_chosen, Texts.clock(atMinute)) else getString(R.string.quick_at)
        applyButton.text = getString(if (q == null) R.string.quick_start else R.string.quick_apply)
        stopButton.visibility = Ui.visibleIf(q != null)
    }

    private fun pickTime() {
        TimePickerDialog(this, { _, h, m ->
            atMinute = h * 60 + m
            end = End.AT
            ends.check(optionIds.getValue(End.AT))
            render()
        }, atMinute / 60, atMinute % 60, true).show()
    }

    private fun untilMs(): Long? {
        val now = ZonedDateTime.now()
        return when (end) {
            End.KEEP -> current?.untilMs
            End.M30 -> now.plusMinutes(30).toInstant().toEpochMilli()
            End.H1 -> now.plusHours(1).toInstant().toEpochMilli()
            End.H2 -> now.plusHours(2).toInstant().toEpochMilli()
            End.H4 -> now.plusHours(4).toInstant().toEpochMilli()
            End.AT -> {
                // The next time the clock shows it: today, or tomorrow if that's past.
                var at = now.with(LocalTime.of(atMinute / 60, atMinute % 60))
                if (!at.isAfter(now)) at = at.plusDays(1)
                at.toInstant().toEpochMilli()
            }
            End.FOREVER -> null
        }
    }

    private fun apply() {
        if (apps.isEmpty()) {
            message.note(getString(R.string.edit_no_apps))
            return
        }
        val block = QuickBlock(apps, untilMs())
        save { it.copy(quickBlock = block) }
    }

    /** Ends it now, keeping its apps for the next start (and the widget). */
    private fun stop() = save { rules ->
        rules.copy(quickBlock = rules.quickBlock?.copy(untilMs = System.currentTimeMillis()))
    }

    private fun save(change: (Rules) -> Rules) {
        applyButton.isEnabled = false
        stopButton.isEnabled = false
        Locker.run({ RulesStore.update(applicationContext, change) }) { result ->
            applyButton.isEnabled = true
            stopButton.isEnabled = true
            result.onSuccess {
                when (it) {
                    RulesStore.Result.Saved -> {
                        load()
                        message.note(getString(R.string.quick_saved))
                    }
                    is RulesStore.Result.NeedsCode -> message.note(Texts.needsCode(this, it.loosenings))
                    RulesStore.Result.Unreadable -> message.note(getString(R.string.rules_unreadable))
                }
            }.onFailure { message.note(getString(R.string.unexpected_error)) }
        }
    }
}
