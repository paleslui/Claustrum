package ch.novusopus.claustrum.ui

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.CompoundButton
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.block.Rules
import ch.novusopus.claustrum.block.StrictExtras
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.ui.Ui.add
import ch.novusopus.claustrum.ui.Ui.note

/**
 * Strict Mode's extras, each its own switch: screens to keep closed, and
 * friction on top of the code. Every change goes through [RulesStore.update]:
 * switching one on is tightening, off (or a shorter wait) needs the code
 * while locked, and the switch springs back.
 */
class StrictActivity : Activity() {

    private lateinit var intro: TextView
    private lateinit var message: TextView
    private val switches = mutableListOf<Pair<Switch, (StrictExtras) -> Boolean>>()
    private val cooldownIds = HashMap<Int, Int>()
    private lateinit var cooldowns: RadioGroup
    private var rendering = false
    private val changed: () -> Unit = { render(RulesStore.get(this)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, getString(R.string.nav_strict))
        intro = page.add(Ui.small(this, getString(R.string.strict_extras_intro)), topDp = 8) as TextView
        message = page.add(Ui.text(this).apply { setTextColor(Ui.errorColor(context)) }, topDp = 8) as TextView
        message.note(null)

        page.add(Ui.text(this, getString(R.string.strict_screens), bold = true), topDp = 24)
        toggle(page, R.string.extra_install, R.string.extra_install_explain, { it.noInstall }) { e, on -> e.copy(noInstall = on) }
        toggle(page, R.string.extra_uninstall, R.string.extra_uninstall_explain, { it.noUninstall }) { e, on -> e.copy(noUninstall = on) }
        toggle(page, R.string.extra_recents, R.string.extra_recents_explain, { it.noRecents }) { e, on -> e.copy(noRecents = on) }
        toggle(page, R.string.extra_settings, R.string.extra_settings_explain, { it.noSettings }) { e, on -> e.copy(noSettings = on) }

        page.add(Ui.text(this, getString(R.string.strict_friction), bold = true), topDp = 24)
        page.add(Ui.text(this, getString(R.string.extra_cooldown)), topDp = 12)
        page.add(Ui.small(this, getString(R.string.extra_cooldown_explain)), topDp = 2)
        cooldowns = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        for (minutes in StrictExtras.COOLDOWNS) {
            val button = RadioButton(this).apply {
                id = View.generateViewId()
                text = if (minutes == 0) getString(R.string.extra_cooldown_off) else getString(R.string.extra_cooldown_minutes, minutes)
            }
            cooldownIds[button.id] = minutes
            cooldowns.addView(button)
        }
        cooldowns.setOnCheckedChangeListener { _, id ->
            val minutes = cooldownIds[id] ?: return@setOnCheckedChangeListener
            if (!rendering) save { it.copy(cooldownMinutes = minutes) }
        }
        page.add(cooldowns, topDp = 4)
        toggle(page, R.string.extra_charger, R.string.extra_charger_explain, { it.needsCharger }) { e, on -> e.copy(needsCharger = on) }
        toggle(page, R.string.extra_outside, R.string.extra_outside_explain, { it.outsideSchedulesOnly }) { e, on ->
            e.copy(outsideSchedulesOnly = on)
        }
        render(RulesStore.get(this))
    }

    override fun onResume() {
        super.onResume()
        RulesStore.addListener(changed)
        render(RulesStore.get(this))
    }

    override fun onPause() {
        RulesStore.removeListener(changed)
        super.onPause()
    }

    private fun toggle(
        page: android.widget.LinearLayout,
        title: Int,
        explain: Int,
        get: (StrictExtras) -> Boolean,
        set: (StrictExtras, Boolean) -> StrictExtras,
    ) {
        val switch = Switch(this).apply { setText(title) }
        switch.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { _, on ->
            if (!rendering) save { set(it, on) }
        })
        page.add(switch, topDp = 12)
        page.add(Ui.small(this, getString(explain)), topDp = 2)
        switches += switch to get
    }

    private fun render(rules: Rules) {
        rendering = true
        val e = rules.extras
        for ((switch, get) in switches) switch.isChecked = get(e)
        cooldownIds.entries.firstOrNull { it.value == e.cooldownMinutes }?.let { cooldowns.check(it.key) }
        intro.text = getString(if (rules.strict) R.string.strict_extras_intro else R.string.strict_extras_off)
        rendering = false
    }

    private fun save(change: (StrictExtras) -> StrictExtras) {
        Locker.run({ RulesStore.update(applicationContext) { it.copy(extras = change(it.extras)) } }) { result ->
            result.onSuccess {
                message.note(
                    when (it) {
                        RulesStore.Result.Saved -> null
                        is RulesStore.Result.NeedsCode -> Texts.needsCode(this, it.loosenings)
                        RulesStore.Result.Unreadable -> getString(R.string.rules_unreadable)
                    }
                )
            }.onFailure { message.note(getString(R.string.unexpected_error)) }
            // Refused or not: show what's stored.
            render(RulesStore.get(this))
        }
    }
}
