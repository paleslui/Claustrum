package ch.novusopus.claustrum.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.Status
import ch.novusopus.claustrum.block.Templates
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.ui.Ui.add

/** Every schedule: what it blocks, when, and whether it blocks right now. */
class SchedulesActivity : Activity() {
    private lateinit var hint: TextView
    private lateinit var list: LinearLayout
    private val changed: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, getString(R.string.nav_schedules))
        hint = page.add(Ui.small(this), topDp = 8) as TextView
        list = page.add(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }) as LinearLayout
        page.add(Ui.button(this, getString(R.string.schedule_new)) { pickTemplate() }, topDp = 24, wrap = true)
    }

    /** Empty, or one of the templates as a starting point; the editor opens either way and saves nothing by itself. */
    private fun pickTemplate() {
        val choices = listOf<Pair<Int, Templates.Kind?>>(
            R.string.template_empty to null,
            R.string.template_work_desc to Templates.Kind.WORK,
            R.string.template_night_desc to Templates.Kind.NIGHT,
            R.string.template_social_desc to Templates.Kind.SOCIAL,
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.template_pick)
            .setItems(choices.map { getString(it.first) }.toTypedArray()) { _, which ->
                startActivity(ScheduleEditActivity.intent(this, null, choices[which].second))
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        RulesStore.addListener(changed)
        refresh()
    }

    override fun onPause() {
        RulesStore.removeListener(changed)
        super.onPause()
    }

    private fun refresh() {
        Locker.peek({ Locker.status(applicationContext) }) { result -> result.onSuccess(::render) }
    }

    private fun render(s: Status) {
        val locked = s.configured && s.unlockedForMs <= 0
        hint.note(if (locked && s.rules.strict) getString(R.string.strict_hint_locked) else null)
        list.removeAllViews()
        if (s.rules.schedules.isEmpty()) list.add(Ui.text(this, getString(R.string.schedules_empty)), topDp = 16)
        val blocking = s.blocking.map { it.id }.toSet()
        for (schedule in s.rules.schedules) {
            val state = when {
                !schedule.enabled -> R.string.schedule_off
                schedule.id in blocking -> R.string.schedule_blocking
                else -> R.string.schedule_idle
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val pad = Ui.dp(context, 8)
                setPadding(0, pad, 0, pad)
                isClickable = true
                isFocusable = true
                background = context.getDrawable(android.R.drawable.list_selector_background)
                setOnClickListener { startActivity(ScheduleEditActivity.intent(context, schedule.id)) }
            }
            row.add(Ui.text(this, "${schedule.icon} ${schedule.name}".trim() + "  ·  " + getString(state), 17f, bold = true).apply {
                if (schedule.id in blocking) setTextColor(Ui.errorColor(context))
                if (!schedule.enabled) alpha = 0.6f
            })
            row.add(Ui.small(this, Texts.schedule(this, schedule)), topDp = 2)
            list.add(row, topDp = 8)
        }
    }

    private fun TextView.note(text: String?) {
        this.text = text
        visibility = Ui.visibleIf(text != null)
    }
}
