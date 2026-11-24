package ch.novusopus.claustrum.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.block.Condition
import ch.novusopus.claustrum.block.Period
import ch.novusopus.claustrum.block.Rules
import ch.novusopus.claustrum.block.Schedule
import ch.novusopus.claustrum.block.TargetMode
import ch.novusopus.claustrum.block.TimeWindow
import ch.novusopus.claustrum.guard.Apps
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.ui.Ui.add
import ch.novusopus.claustrum.ui.Ui.note
import java.time.DayOfWeek
import java.util.Locale
import java.util.UUID

/**
 * Edits one schedule as a draft; nothing changes until "Speichern". While
 * locked in Strict Mode the save is refused if it loosens anything
 * ([RulesStore.update]), and the screen says what and why.
 */
class ScheduleEditActivity : Activity() {

    companion object {
        private const val EXTRA_ID = "id"
        private const val PICK_APPS = 1
        val ICONS = listOf("📵", "🌙", "💼", "📚", "🎮", "🍽️", "🧘", "⏰", "🔒", "📱")

        fun intent(context: Context, id: String?): Intent =
            Intent(context, ScheduleEditActivity::class.java).putExtra(EXTRA_ID, id)
    }

    private lateinit var draft: Schedule
    private var isNew = true

    private lateinit var nameInput: EditText
    private lateinit var iconRow: LinearLayout
    private lateinit var enabledSwitch: Switch
    private lateinit var appsButton: Button
    private lateinit var appsText: TextView
    private lateinit var conditionsBox: LinearLayout
    private lateinit var message: TextView
    private lateinit var saveButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scheduleId = intent.getStringExtra(EXTRA_ID)
        val existing = scheduleId?.let { wanted -> RulesStore.get(this).schedules.firstOrNull { it.id == wanted } }
        isNew = existing == null
        draft = existing ?: Schedule(UUID.randomUUID().toString(), getString(R.string.edit_name_default), ICONS.first())

        val page = Ui.page(this, getString(if (isNew) R.string.edit_title_new else R.string.edit_title))

        page.add(Ui.text(this, getString(R.string.edit_name), bold = true), topDp = 16)
        nameInput = page.add(EditText(this).apply {
            setText(draft.name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
        }) as EditText

        page.add(Ui.text(this, getString(R.string.edit_icon), bold = true), topDp = 16)
        iconRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        page.add(HorizontalScrollView(this).apply { addView(iconRow) })

        enabledSwitch = page.add(Switch(this).apply {
            setText(R.string.edit_enabled)
            isChecked = draft.enabled
            setOnCheckedChangeListener { _, checked -> draft = draft.copy(enabled = checked) }
        }, topDp = 16) as Switch

        page.add(Ui.text(this, getString(R.string.edit_mode), bold = true), topDp = 16)
        val modes = RadioGroup(this)
        val block = RadioButton(this).apply { id = View.generateViewId(); setText(R.string.edit_mode_block) }
        val allow = RadioButton(this).apply { id = View.generateViewId(); setText(R.string.edit_mode_allow) }
        modes.addView(block)
        modes.addView(allow)
        modes.check(if (draft.mode == TargetMode.ALLOW_LISTED) allow.id else block.id)
        modes.setOnCheckedChangeListener { _, checked ->
            draft = draft.copy(mode = if (checked == allow.id) TargetMode.ALLOW_LISTED else TargetMode.BLOCK_LISTED)
        }
        page.add(modes)

        appsButton = page.add(Ui.button(this, "") {
            startActivityForResult(AppPickerActivity.intent(this, draft.apps), PICK_APPS)
        }, topDp = 8, wrap = true) as Button
        appsText = page.add(Ui.small(this)) as TextView

        page.add(Ui.text(this, getString(R.string.edit_conditions), bold = true), topDp = 24)
        page.add(Ui.small(this, getString(R.string.edit_conditions_explain)), topDp = 2)
        conditionsBox = page.add(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }) as LinearLayout
        page.add(Ui.button(this, getString(R.string.edit_condition_add), borderless = true) { addCondition() }, wrap = true)

        message = page.add(Ui.text(this).apply { setTextColor(Ui.errorColor(context)) }, topDp = 16) as TextView
        message.note(null)
        saveButton = page.add(Ui.button(this, getString(R.string.edit_save)) { save() }, topDp = 16, wrap = true) as Button
        if (!isNew) {
            page.add(Ui.button(this, getString(R.string.edit_delete), borderless = true) { confirmDelete() }.apply {
                setTextColor(Ui.errorColor(context))
            }, topDp = 24, wrap = true)
        }
        renderIcons()
        renderApps()
        renderConditions()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_APPS && resultCode == RESULT_OK) {
            AppPickerActivity.result(data)?.let { draft = draft.copy(apps = it) }
            renderApps()
        }
    }

    private fun renderIcons() {
        iconRow.removeAllViews()
        for (icon in ICONS) {
            iconRow.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                text = icon
                textSize = 22f
                alpha = if (icon == draft.icon) 1f else 0.35f
                minWidth = Ui.dp(context, 48)
                setOnClickListener {
                    draft = draft.copy(icon = icon)
                    renderIcons()
                }
            })
        }
    }

    private fun renderApps() {
        appsButton.text = getString(R.string.edit_apps, draft.apps.size)
        val labels = draft.apps.map { Apps.label(this, it) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        appsText.text = if (labels.isEmpty()) getString(R.string.edit_apps_none) else labels.joinToString(", ")
    }

    private fun renderConditions() {
        conditionsBox.removeAllViews()
        draft.conditions.forEachIndexed { index, condition ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(Ui.text(this, "• " + Texts.condition(this, condition)), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (condition != Condition.Always) {
                row.addView(Ui.button(this, getString(R.string.edit_condition_change), borderless = true) {
                    edit(condition) { changed -> replaceCondition(index, changed) }
                })
            }
            if (draft.conditions.size > 1) {
                row.addView(Ui.button(this, getString(R.string.edit_condition_remove), borderless = true) {
                    draft = draft.copy(conditions = draft.conditions.filterIndexed { i, _ -> i != index })
                    renderConditions()
                })
            }
            conditionsBox.add(row, topDp = 4)
        }
    }

    private fun replaceCondition(index: Int, condition: Condition) {
        draft = draft.copy(conditions = draft.conditions.mapIndexed { i, c -> if (i == index) condition else c })
        renderConditions()
    }

    private fun addCondition() {
        val kinds = arrayOf(
            getString(R.string.cond_time), getString(R.string.cond_usage), getString(R.string.cond_launches), getString(R.string.cond_always),
        )
        AlertDialog.Builder(this).setTitle(R.string.edit_condition_add).setItems(kinds) { _, which ->
            val template = when (which) {
                0 -> Condition.Time(DayOfWeek.entries.take(5).toSet(), listOf(TimeWindow(9 * 60, 17 * 60)))
                1 -> Condition.UsageLimit(30, Period.DAY)
                2 -> Condition.LaunchLimit(5, Period.DAY)
                else -> Condition.Always
            }
            val add = { c: Condition ->
                // "Immer" alone plus something else is just the something else.
                val rest = draft.conditions.filter { it != Condition.Always }
                draft = draft.copy(conditions = if (c == Condition.Always && rest.isNotEmpty()) draft.conditions else rest + c)
                renderConditions()
            }
            if (template == Condition.Always) add(template) else edit(template, add)
        }.show()
    }

    private fun edit(condition: Condition, done: (Condition) -> Unit) = when (condition) {
        is Condition.Time -> editTime(condition, done)
        is Condition.UsageLimit -> editLimit(getString(R.string.cond_usage), getString(R.string.dlg_minutes), condition.minutes, condition.period) { n, p ->
            done(Condition.UsageLimit(n, p))
        }
        is Condition.LaunchLimit -> editLimit(getString(R.string.cond_launches), getString(R.string.dlg_count), condition.count, condition.period) { n, p ->
            done(Condition.LaunchLimit(n, p))
        }
        Condition.Always, is Condition.Place, is Condition.Wifi -> done(condition)
    }

    private fun editTime(start: Condition.Time, done: (Condition) -> Unit) {
        val days = start.days.toMutableSet()
        val windows = start.windows.toMutableList()
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Ui.dp(context, 20)
            setPadding(pad, pad / 2, pad, 0)
        }
        val dayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (d in DayOfWeek.entries) {
            dayRow.addView(CheckBox(this).apply {
                text = Texts.day(d)
                isChecked = d in days
                setOnCheckedChangeListener { _, checked -> if (checked) days += d else days -= d }
            })
        }
        view.addView(HorizontalScrollView(this).apply { addView(dayRow) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        view.add(list, topDp = 8)
        lateinit var renderWindows: () -> Unit
        renderWindows = {
            list.removeAllViews()
            windows.forEachIndexed { i, w ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                row.addView(Ui.button(this, Texts.window(w), borderless = true) {
                    pickWindow(w) { changed -> windows[i] = changed; renderWindows() }
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(Ui.button(this, "✕", borderless = true) { windows.removeAt(i); renderWindows() })
                list.addView(row)
            }
        }
        renderWindows()
        view.add(Ui.button(this, getString(R.string.dlg_time_add), borderless = true) {
            pickWindow(TimeWindow(18 * 60, 22 * 60)) { windows += it; renderWindows() }
        }, wrap = true)
        view.add(Ui.small(this, getString(R.string.dlg_time_hint)), topDp = 8)
        val error = view.add(Ui.small(this).apply { setTextColor(Ui.errorColor(context)) }) as TextView
        error.note(null)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.cond_time)
            .setView(android.widget.ScrollView(this).apply { addView(view) })
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (days.isEmpty() || windows.isEmpty()) {
                    error.note(getString(R.string.edit_invalid_time))
                } else {
                    done(Condition.Time(days.toSet(), windows.toList()))
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    /** Start, then end; an end at or before the start runs past midnight. */
    private fun pickWindow(start: TimeWindow, done: (TimeWindow) -> Unit) {
        TimePickerDialog(this, { _, h1, m1 ->
            TimePickerDialog(this, { _, h2, m2 ->
                done(TimeWindow(h1 * 60 + m1, h2 * 60 + m2))
            }, start.endMinute / 60 % 24, start.endMinute % 60, true).apply { setTitle(R.string.dlg_time_end) }.show()
        }, start.startMinute / 60, start.startMinute % 60, true).apply { setTitle(R.string.dlg_time_start) }.show()
    }

    private fun editLimit(title: String, unit: String, value: Int, period: Period, done: (Int, Period) -> Unit) {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Ui.dp(context, 20)
            setPadding(pad, pad / 2, pad, 0)
        }
        view.add(Ui.small(this, unit))
        val number = view.add(EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(String.format(Locale.ROOT, "%d", value))
            setSelection(text.length)
        }) as EditText
        val periods = RadioGroup(this)
        val hourly = RadioButton(this).apply { id = View.generateViewId(); text = Texts.period(context, Period.HOUR) }
        val daily = RadioButton(this).apply { id = View.generateViewId(); text = Texts.period(context, Period.DAY) }
        periods.addView(hourly)
        periods.addView(daily)
        periods.check(if (period == Period.HOUR) hourly.id else daily.id)
        view.add(periods, topDp = 8)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(view)
            .setPositiveButton(R.string.ok) { _, _ ->
                val n = number.text.toString().toIntOrNull()?.coerceIn(1, 1440) ?: value
                done(n, if (periods.checkedRadioButtonId == hourly.id) Period.HOUR else Period.DAY)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun save() {
        val name = nameInput.text.toString().trim().ifEmpty { getString(R.string.edit_name_default) }
        val schedule = draft.copy(name = name)
        if (schedule.mode == TargetMode.BLOCK_LISTED && schedule.apps.isEmpty()) {
            message.note(getString(R.string.edit_no_apps))
            return
        }
        apply { rules ->
            val exists = rules.schedules.any { it.id == schedule.id }
            rules.copy(schedules = if (exists) rules.schedules.map { if (it.id == schedule.id) schedule else it } else rules.schedules + schedule)
        }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setMessage(R.string.edit_delete)
            .setPositiveButton(R.string.edit_delete) { _, _ ->
                apply { rules -> rules.copy(schedules = rules.schedules.filter { it.id != draft.id }) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun apply(change: (Rules) -> Rules) {
        saveButton.isEnabled = false
        Locker.run({ RulesStore.update(applicationContext, change) }) { result ->
            saveButton.isEnabled = true
            result.onSuccess {
                when (it) {
                    RulesStore.Result.Saved -> finish()
                    is RulesStore.Result.NeedsCode -> message.note(Texts.needsCode(this, it.loosenings))
                    RulesStore.Result.Unreadable -> message.note(getString(R.string.rules_unreadable))
                }
            }.onFailure { message.note(getString(R.string.unexpected_error)) }
        }
    }
}
