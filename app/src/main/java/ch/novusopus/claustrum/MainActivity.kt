package ch.novusopus.claustrum

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import ch.novusopus.claustrum.block.Friction
import ch.novusopus.claustrum.guard.BlockText
import ch.novusopus.claustrum.guard.Inspector
import ch.novusopus.claustrum.guard.Notifier
import ch.novusopus.claustrum.guard.RulesStore
import ch.novusopus.claustrum.ui.HealthActivity
import ch.novusopus.claustrum.ui.HealthRows
import ch.novusopus.claustrum.ui.InspectorActivity
import ch.novusopus.claustrum.ui.QuickBlockActivity
import ch.novusopus.claustrum.ui.SchedulesActivity
import ch.novusopus.claustrum.ui.StatsActivity
import ch.novusopus.claustrum.ui.StrictActivity
import ch.novusopus.claustrum.ui.Texts
import ch.novusopus.claustrum.ui.Ui
import java.text.DateFormat
import java.time.Instant
import java.time.ZonedDateTime
import java.util.Date

/**
 * The home screen. Shows setup on first run (the checklist, the hostname,
 * then the code), afterwards the lock status, what blocks right now, the way
 * to schedules, Quick Block and health, and either the code field (locked)
 * or the countdown and settings (unlocked). Every decision is made by
 * [Locker] on its worker; this class only renders.
 */
class MainActivity : Activity() {

    private enum class Screen { SETUP, CODE_SHOW, CODE_CONFIRM, MAIN, REMOVED }

    private var screen: Screen? = null

    // The plaintext code exists only here, only while it is shown and typed back.
    private var newCode: String? = null
    // First run only: the chosen hostname, stored together with the code.
    private var newHost: String? = null

    private var status: Status? = null
    private var statusReadAt = 0L
    private var busy = false
    private var renderedUnlocked = false
    private var appliedConfig = Configuration()
    private var unlockNote: String? = null
    private var removeNote: String? = null
    private var strictNote: String? = null

    private val app: Context get() = applicationContext
    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            onTick()
            ticker.postDelayed(this, 1000)
        }
    }
    private val rulesChanged: () -> Unit = { if (!busy) refresh() }

    private lateinit var setup: View
    private lateinit var setupChecks: LinearLayout
    private lateinit var healthRows: HealthRows
    private lateinit var setupHostInput: EditText
    private lateinit var setupHostMessage: TextView
    private lateinit var codeShow: View
    private lateinit var codeText: TextView
    private lateinit var codeWritten: Button
    private lateinit var codeCancel: Button
    private lateinit var codeConfirm: View
    private lateinit var confirmInput: EditText
    private lateinit var confirmMessage: TextView
    private lateinit var confirmOk: Button
    private lateinit var confirmBack: Button
    private lateinit var main: View
    private lateinit var statusLine: TextView
    private lateinit var statusIcon: ImageView
    private lateinit var statusDetail: TextView
    private lateinit var banner: TextView
    private lateinit var problem: TextView
    private lateinit var applyAgain: Button
    private lateinit var activeNow: TextView
    private lateinit var navInspector: Button
    private lateinit var lockedPanel: View
    private lateinit var unlockInput: EditText
    private lateinit var unlockMessage: TextView
    private lateinit var unlockButton: Button
    private lateinit var unlockFriction: TextView
    private lateinit var pendingCancel: Button
    private lateinit var unlockedPanel: View
    private lateinit var relockButton: Button
    private lateinit var strictSwitch: Switch
    private lateinit var strictMessage: TextView
    private lateinit var settingsPanel: View
    private lateinit var hostInput: EditText
    private lateinit var hostMessage: TextView
    private lateinit var hostSave: Button
    private lateinit var regenerateButton: Button
    private lateinit var regenerateMessage: TextView
    private lateinit var hardenedPanel: View
    private lateinit var hardenedSwitch: Switch
    private lateinit var removePanel: View
    private lateinit var removeExplain: TextView
    private lateinit var removeInput: EditText
    private lateinit var removeMessage: TextView
    private lateinit var removeConfirm: Button
    private lateinit var removedPanel: View

    private var backIntercepted = false
    private val stepBack = OnBackInvokedCallback {
        if (busy) return@OnBackInvokedCallback
        when (screen) {
            Screen.CODE_CONFIRM -> go(Screen.CODE_SHOW)
            Screen.CODE_SHOW -> onCodeCancelled()
            else -> Unit
        }
    }

    // If the window has just closed, the change is refused and the locked screen says enough.
    private val onHardenedChanged = CompoundButton.OnCheckedChangeListener { _, checked ->
        work({ Locker.whileUnlocked(app) { it.hardened = checked }; Locker.status(app) }) { show(it) }
    }

    /** Switching Strict Mode off is loosening: refused while locked. */
    private val onStrictChanged = CompoundButton.OnCheckedChangeListener { _, checked ->
        work({ RulesStore.update(app) { it.copy(strict = checked) } to Locker.status(app) }) { (result, s) ->
            strictNote = when (result) {
                RulesStore.Result.Saved -> null
                is RulesStore.Result.NeedsCode -> getString(R.string.strict_needs_code)
                RulesStore.Result.Unreadable -> getString(R.string.rules_unreadable)
            }
            show(s)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The debug build on a real phone: no setup, only the way out (TestBuild).
        if (ch.novusopus.claustrum.guard.TestBuild.refusedHere(this)) {
            // Give up device admin too, so uninstalling needs no code: on a real phone this
            // build must be easy to remove, not hard (its services are already off).
            val dpm = getSystemService(DevicePolicyManager::class.java)
            if (dpm.isAdminActive(Locker.admin(this))) dpm.removeActiveAdmin(Locker.admin(this))
            val page = Ui.page(this, getString(R.string.test_build_title))
            page.addView(Ui.text(this, getString(R.string.test_build_text)))
            page.addView(Ui.button(this, getString(R.string.uninstall)) {
                startActivity(Intent(Intent.ACTION_DELETE, android.net.Uri.fromParts("package", packageName, null)))
            })
            return
        }
        // No screenshots, no screen recording, blank in Recents: the code is shown here.
        Ui.secure(this)
        setContentView(R.layout.activity_main)
        appliedConfig = Configuration(resources.configuration)
        bindViews()
        fitIntoInsets()
        healthRows = HealthRows(this, setupChecks)
        Notifier.channels(this)

        findViewById<Button>(R.id.setupHostNext).setOnClickListener { onHostChosen() }
        onKeyboardAction(setupHostInput) { onHostChosen() }
        codeWritten.setOnClickListener { go(Screen.CODE_CONFIRM) }
        codeCancel.setOnClickListener { onCodeCancelled() }
        confirmOk.setOnClickListener { onCodeConfirmed() }
        confirmBack.setOnClickListener { go(Screen.CODE_SHOW) }
        banner.setOnClickListener { startActivity(Intent(this, HealthActivity::class.java)) }
        applyAgain.setOnClickListener { onApplyAgain() }
        findViewById<Button>(R.id.navSchedules).setOnClickListener { startActivity(Intent(this, SchedulesActivity::class.java)) }
        findViewById<Button>(R.id.navQuick).setOnClickListener { startActivity(Intent(this, QuickBlockActivity::class.java)) }
        findViewById<Button>(R.id.navHealth).setOnClickListener { startActivity(Intent(this, HealthActivity::class.java)) }
        findViewById<Button>(R.id.navStrict).setOnClickListener { startActivity(Intent(this, StrictActivity::class.java)) }
        findViewById<Button>(R.id.navStats).setOnClickListener { startActivity(Intent(this, StatsActivity::class.java)) }
        navInspector.setOnClickListener { startActivity(Intent(this, InspectorActivity::class.java)) }
        unlockButton.setOnClickListener { onUnlock() }
        pendingCancel.setOnClickListener { onCancelPending() }
        relockButton.setOnClickListener { onRelock() }
        strictSwitch.setOnCheckedChangeListener(onStrictChanged)
        hostSave.setOnClickListener { onHostChange() }
        onKeyboardAction(hostInput) { onHostChange() }
        regenerateButton.setOnClickListener { onRegenerate() }
        hardenedSwitch.setOnCheckedChangeListener(onHardenedChanged)
        findViewById<Button>(R.id.removeStart).setOnClickListener {
            removePanel.visibility = if (removePanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        removeConfirm.setOnClickListener { onRemove() }
        findViewById<Button>(R.id.uninstallButton).setOnClickListener { promptUninstall() }
    }

    override fun onResume() {
        super.onResume()
        // App start counts as a moment to re-apply the lock (unless unlocked).
        refresh(reconcile = true)
        ticker.post(tick)
        RulesStore.addListener(rulesChanged)
    }

    override fun onPause() {
        RulesStore.removeListener(rulesChanged)
        ticker.removeCallbacks(tick)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == HealthRows.NOTIFICATION_REQUEST) {
            healthRows.onPermissionResult(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
            refresh()
        }
    }

    /**
     * The manifest keeps rotation and the like from recreating the activity,
     * because a freshly generated code (and anything half typed) lives only
     * here. Theme, font size, density and language still need new views:
     * recreate for those, except in the middle of the code steps.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val changed = appliedConfig.diff(newConfig)
        val needsNewViews = ActivityInfo.CONFIG_UI_MODE or ActivityInfo.CONFIG_FONT_SCALE or
            ActivityInfo.CONFIG_DENSITY or ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_LAYOUT_DIRECTION
        if ((changed and needsNewViews) == 0) return
        if (screen == Screen.CODE_SHOW || screen == Screen.CODE_CONFIRM) return
        appliedConfig = Configuration(newConfig)
        recreate()
    }

    /**
     * Runs [task] on Locker's worker. If it fails, the screen recovers
     * instead of staying busy: [onError] resets the caller's notes, and the
     * status is read again once (not again if that fails too).
     */
    private fun <T> work(task: () -> T, onError: () -> Unit = {}, retry: Boolean = true, then: (T) -> Unit) {
        Locker.run(task) { result ->
            result.onSuccess(then).onFailure {
                setBusy(false)
                onError()
                Toast.makeText(this, R.string.unexpected_error, Toast.LENGTH_LONG).show()
                if (retry) refresh(retry = false)
            }
        }
    }

    private fun refresh(reconcile: Boolean = false, retry: Boolean = true) {
        // On a fresh screen, show what's stored right away; a reconcile may
        // have to wait for a slow DNS step.
        if (status == null) Locker.peek({ Locker.status(app) }) { result -> result.onSuccess { if (status == null) show(it) } }
        work({
            if (reconcile) runCatching { Locker.reconcile(app) }
            Locker.status(app)
        }, retry = retry) { show(it) }
    }

    private fun show(s: Status) {
        status = s
        statusReadAt = SystemClock.elapsedRealtime()
        navInspector.setText(if (Inspector.isOn) R.string.nav_inspector_on else R.string.nav_inspector)
        val setUpAgain = screen == Screen.REMOVED && s.configured
        if (screen == null || setUpAgain || (screen == Screen.MAIN && !s.configured)) {
            screen = if (s.configured) Screen.MAIN else Screen.SETUP
        }
        render()
    }

    private fun go(next: Screen) {
        screen = next
        if (next == Screen.CODE_CONFIRM) {
            confirmInput.text.clear()
            confirmMessage.visibility = View.GONE
        }
        render()
        if (next == Screen.CODE_CONFIRM) confirmInput.requestFocus()
    }

    private fun render() {
        val s = status ?: return
        val current = screen ?: return
        val inCodeSteps = current == Screen.CODE_SHOW || current == Screen.CODE_CONFIRM
        setup.visibility = visibleIf(current == Screen.SETUP)
        codeShow.visibility = visibleIf(current == Screen.CODE_SHOW)
        codeConfirm.visibility = visibleIf(current == Screen.CODE_CONFIRM)
        main.visibility = visibleIf(current == Screen.MAIN)
        removedPanel.visibility = visibleIf(current == Screen.REMOVED)
        // The code is on screen only while it is shown; no copy lingers in a hidden view.
        codeText.text = if (current == Screen.CODE_SHOW) newCode?.let(Code::grouped) else null
        codeWritten.isEnabled = !busy
        codeCancel.isEnabled = !busy
        confirmOk.isEnabled = !busy
        confirmBack.isEnabled = !busy
        if (current == Screen.SETUP) healthRows.render(s.health)
        if (current == Screen.MAIN) renderMain(s)
        interceptBack(inCodeSteps)
    }

    /** Inside the code steps, back goes one step back instead of closing the app (and losing the code). */
    private fun interceptBack(wanted: Boolean) {
        if (wanted == backIntercepted) return
        if (wanted) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, stepBack)
        } else {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(stepBack)
        }
        backIntercepted = wanted
    }

    private fun renderMain(s: Status) {
        val unlockedFor = left(s.unlockedForMs)
        val unlocked = unlockedFor > 0
        // Leaving the window (by alarm, by tick or by tap) forgets what was typed there.
        if (renderedUnlocked && !unlocked) hideSettingsState()
        renderedUnlocked = unlocked

        statusIcon.setImageResource(if (unlocked) R.drawable.ic_lock_open else R.drawable.ic_lock)
        statusLine.text = when {
            unlocked -> getString(R.string.status_unlocked, minutesSeconds(unlockedFor))
            s.dnsIntact -> getString(R.string.status_locked)
            else -> getString(R.string.status_locked_dns_wrong, Ui.host(this, s.host))
        }

        statusDetail.text = buildList {
            add(getString(if (s.deviceOwner) R.string.health_mode_owner else R.string.health_mode_guard))
            add(getString(R.string.status_dns_now, dnsNow(s)))
            if (s.deviceOwner) {
                val names = s.restrictions.map(::restrictionName)
                add(getString(R.string.status_restrictions,
                    names.joinToString(", ").ifEmpty { getString(R.string.status_restrictions_none) }))
                add(getString(if (s.hardened) R.string.status_hardened_on else R.string.status_hardened_off))
                if (s.hardened && unlocked) add(getString(R.string.status_adb_after_unlock))
            }
            if (unlocked) add(getString(R.string.status_unlocked_note))
            if (s.deviceOwner && !unlocked && s.dnsOutcome == DnsOutcome.SET_UNCHECKED) add(getString(R.string.dns_set_unchecked))
            if (!s.exactAlarms) add(getString(R.string.status_inexact_alarms))
        }.joinToString("\n")

        banner.note(bannerText(s, unlocked))

        // Problems with applying the lock matter only while locked; an unlock pauses the retries.
        val dnsProblem = if (!unlocked && !s.dnsIntact) s.dnsOutcome?.let { lockProblem(it, Ui.host(this, s.host)) } else null
        problem.note(dnsProblem)
        applyAgain.visibility = visibleIf(dnsProblem != null)
        applyAgain.isEnabled = !busy
        relockButton.isEnabled = !busy
        regenerateButton.isEnabled = !busy
        hardenedSwitch.isEnabled = !busy

        activeNow.text = activeText(s)

        lockedPanel.visibility = visibleIf(!unlocked)
        unlockedPanel.visibility = visibleIf(unlocked)
        settingsPanel.visibility = visibleIf(unlocked)
        hardenedPanel.visibility = visibleIf(s.deviceOwner)
        removeExplain.setText(if (s.deviceOwner) R.string.remove_explain_owner else R.string.remove_explain_guard)

        val wait = left(s.waitMs)
        val pending = left(s.pendingUnlockMs)
        unlockButton.isEnabled = !busy && wait <= 0 && pending <= 0
        pendingCancel.visibility = visibleIf(pending > 0)
        pendingCancel.isEnabled = !busy
        unlockMessage.note(
            if (pending > 0) getString(R.string.unlock_pending, minutesSeconds(pending)) else withWait(unlockNote, wait)
        )
        unlockFriction.note(frictionText(s))
        removeConfirm.isEnabled = !busy && wait <= 0
        removeMessage.note(withWait(removeNote, wait))
        hostSave.isEnabled = !busy

        strictSwitch.setOnCheckedChangeListener(null)
        strictSwitch.isChecked = s.rules.strict
        strictSwitch.isEnabled = !busy
        strictSwitch.setOnCheckedChangeListener(onStrictChanged)
        strictMessage.note(strictNote)

        hardenedSwitch.setOnCheckedChangeListener(null)
        hardenedSwitch.isChecked = s.hardened
        hardenedSwitch.setOnCheckedChangeListener(onHardenedChanged)
        if (!hostInput.hasFocus() && hostInput.text.isEmpty()) hostInput.setText(s.host)
    }

    /** Red, at the top: whatever keeps the lock from working right now. */
    private fun bannerText(s: Status, unlocked: Boolean): String? {
        val h = s.health
        val lines = buildList {
            if (!h.guardEnabled || !h.guardRunning) {
                add(h.offSince?.let { getString(R.string.banner_guard_off_since, dateTime(it)) } ?: getString(R.string.banner_guard_off))
            }
            val otherProblems = h.problems.filter { it != ch.novusopus.claustrum.guard.Health.Check.ACCESSIBILITY }
            if (otherProblems.isNotEmpty()) {
                add(getString(R.string.banner_problems, healthRows.problemNames(h.copy(items = h.items.filter { it.check in otherProblems }))))
            }
            h.gap?.let { add(getString(R.string.banner_gap, dateTime(it.first), dateTime(it.last))) }
            if (!unlocked && !s.dnsIntact && s.host != null) add(getString(R.string.banner_dns, Ui.host(this@MainActivity, s.host)))
        }
        return if (lines.isEmpty()) null else (lines + getString(R.string.banner_details)).joinToString("\n")
    }

    private fun activeText(s: Status): String {
        val now = ZonedDateTime.now()
        val names = s.blocking.map { "${it.icon} ${it.name}".trim() } + listOfNotNull(s.quickBlock?.let { q ->
            q.untilMs?.let { getString(R.string.reason_quick_until, BlockText.at(this, Instant.ofEpochMilli(it).atZone(now.zone), now)) }
                ?: getString(R.string.reason_quick_forever)
        })
        return if (names.isEmpty()) getString(R.string.active_none) else getString(R.string.active_now, names.joinToString(", "))
    }

    /** Strict Mode's unlock friction, while locked: what it asks on top of the code. */
    private fun frictionText(s: Status): String? {
        if (!s.rules.strict) return null
        val e = s.rules.extras
        val now = ZonedDateTime.now()
        val parts = buildList {
            if (e.cooldownMinutes > 0) add(getString(R.string.friction_cooldown, e.cooldownMinutes))
            if (e.needsCharger) add(getString(R.string.friction_charger))
            when (val o = s.unlockOutside) {
                is Friction.Outside.At -> add(getString(R.string.friction_outside_at, BlockText.at(this@MainActivity, o.at, now)))
                Friction.Outside.Now -> add(getString(R.string.friction_outside))
                Friction.Outside.Suspended -> add(getString(R.string.friction_outside_suspended))
                null -> Unit
            }
        }
        return if (parts.isEmpty()) null else getString(R.string.unlock_friction, parts.joinToString(" · "))
    }

    /** Once a second: count down, and reconcile the moment the unlock window closes or a cooldown ends. */
    private fun onTick() {
        val s = status ?: return
        if (screen != Screen.MAIN) return
        if (s.unlockedForMs > 0 && left(s.unlockedForMs) <= 0 && !busy) {
            // The relock alarm fires on its own; this just keeps the screen honest.
            status = s.copy(unlockedForMs = 0)
            refresh(reconcile = true)
        }
        if (s.pendingUnlockMs > 0 && left(s.pendingUnlockMs) <= 0 && !busy) {
            // Its alarm unlocks on its own too; this shows it the moment it does.
            status = s.copy(pendingUnlockMs = 0)
            refresh(reconcile = true)
        }
        render()
    }

    private fun onHostChosen() {
        val host = Hostname.normalize(setupHostInput.text.toString())
        if (host == null) {
            setupHostMessage.note(getString(R.string.host_invalid))
            return
        }
        if (status?.health?.requiredOk != true) {
            setupHostMessage.note(getString(R.string.setup_not_ready))
            refresh()
            return
        }
        setupHostMessage.note(null)
        newHost = host
        newCode = Code.generate()
        go(Screen.CODE_SHOW)
    }

    private fun onCodeCancelled() {
        newCode = null
        if (newHost != null) {
            // First run: back to the checklist; a fresh code comes next time.
            go(Screen.SETUP)
        } else {
            go(Screen.MAIN)
        }
    }

    private fun onCodeConfirmed() {
        val code = newCode ?: return
        if (Code.normalize(confirmInput.text) != code) {
            confirmMessage.note(getString(R.string.confirm_mismatch))
            return
        }
        confirmMessage.note(getString(R.string.saving))
        val host = newHost
        setBusy(true)
        work({
            val saved = if (host != null) Locker.setUp(app, host, code) else Locker.replaceCode(app, code)
            saved to Locker.status(app)
        }, onError = { confirmMessage.note(null) }) { (saved, s) ->
            setBusy(false)
            if (host != null && !saved) {
                // A required step went red while the code was being written down. Nothing was stored.
                confirmMessage.note(null)
                newCode = null
                newHost = null
                screen = Screen.SETUP
                setupHostMessage.note(getString(R.string.setup_refused))
                show(s)
                return@work
            }
            newCode = null
            newHost = null
            confirmInput.text.clear()
            screen = Screen.MAIN
            when {
                host != null -> Unit
                saved -> regenerateMessage.note(getString(R.string.regenerated))
                // The window closed while the new code was being written down:
                // say so where a locked screen shows it.
                else -> unlockNote = getString(R.string.code_not_replaced)
            }
            show(s)
        }
    }

    private fun onUnlock() {
        val input = unlockInput.text.toString()
        unlockNote = getString(R.string.checking)
        setBusy(true)
        work({ Locker.unlockWithCode(app, input) to Locker.status(app) }, onError = { unlockNote = null }) { (attempt, s) ->
            setBusy(false)
            unlockNote = attemptNote(attempt)
            if (attempt == Attempt.Correct || attempt is Attempt.Pending) {
                unlockInput.text.clear()
                strictNote = null
            }
            show(s)
        }
    }

    private fun onCancelPending() {
        setBusy(true)
        work({
            Locker.cancelPending(app)
            Locker.status(app)
        }) {
            setBusy(false)
            unlockNote = null
            show(it)
        }
    }

    private fun onApplyAgain() {
        setBusy(true)
        work({
            Locker.reconcile(app)
            Locker.status(app)
        }) {
            setBusy(false)
            show(it)
        }
    }

    private fun onRelock() {
        setBusy(true)
        work({
            Locker.lock(app)
            Locker.status(app)
        }) {
            setBusy(false)
            show(it)
        }
    }

    private fun onHostChange() {
        val host = Hostname.normalize(hostInput.text.toString())
        if (host == null) {
            hostMessage.note(getString(R.string.host_invalid))
            return
        }
        hostMessage.note(getString(R.string.host_saving))
        setBusy(true)
        work({ Locker.changeHost(app, host) to Locker.status(app) }, onError = { hostMessage.note(null) }) { (outcome, s) ->
            setBusy(false)
            when {
                // The window closed meanwhile; the settings panel is gone, so say it on the locked screen.
                s.unlockedForMs <= 0 -> {
                    hostMessage.note(null)
                    if (outcome == null) unlockNote = getString(R.string.window_expired)
                }
                outcome == DnsOutcome.OK -> hostMessage.note(getString(R.string.host_saved))
                outcome == DnsOutcome.NO_PERMISSION -> hostMessage.note(getString(R.string.host_saved_manual))
                outcome != null -> hostMessage.note(getString(R.string.host_not_saved, reason(outcome, host), s.host))
            }
            show(s)
        }
    }

    private fun onRegenerate() {
        regenerateMessage.note(null)
        newHost = null
        newCode = Code.generate()
        go(Screen.CODE_SHOW)
    }

    private fun onRemove() {
        val input = removeInput.text.toString()
        removeNote = getString(R.string.removing)
        setBusy(true)
        work({ Locker.removeWithCode(app, input) to Locker.status(app) }, onError = { removeNote = null }) { (result, s) ->
            setBusy(false)
            removeNote = when (result) {
                Locker.Removal.Removed -> null
                is Locker.Removal.Failed -> getString(R.string.remove_failed, result.message)
                is Locker.Removal.Code -> attemptNote(result.attempt)
            }
            if (result == Locker.Removal.Removed) {
                removeInput.text.clear()
                screen = Screen.REMOVED
                show(s)
                promptUninstall()
            } else {
                show(s)
            }
        }
    }

    private fun promptUninstall() {
        val uri = Uri.fromParts("package", packageName, null)
        try {
            startActivity(Intent(Intent.ACTION_DELETE, uri))
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
        }
    }

    private fun hideSettingsState() {
        hostInput.text.clear()
        hostMessage.note(null)
        regenerateMessage.note(null)
        removeInput.text.clear()
        removeNote = null
        removePanel.visibility = View.GONE
    }

    private fun setBusy(value: Boolean) {
        busy = value
        render()
    }

    private fun attemptNote(attempt: Attempt): String? = when (attempt) {
        Attempt.Correct -> null
        is Attempt.Wrong -> getString(R.string.code_wrong)
        is Attempt.TooSoon -> null
        is Attempt.Malformed -> getString(R.string.code_malformed, attempt.valid, attempt.typed)
        Attempt.NotUnlocked -> getString(R.string.window_expired)
        // The countdown takes over from here.
        is Attempt.Pending -> null
        Attempt.NeedsCharger -> getString(R.string.unlock_needs_charger)
        is Attempt.InSchedule -> getString(R.string.unlock_in_schedule, BlockText.at(this, attempt.freeAt, ZonedDateTime.now()))
    }

    private fun withWait(note: String?, waitMs: Long): String? {
        if (waitMs <= 0) return note
        val wait = getString(R.string.code_wait, (waitMs + 999) / 1000)
        return if (note == null || note == getString(R.string.checking)) wait else "$note $wait"
    }

    /** Red text while locked: what's wrong with the lock, and whether Claustrum keeps trying. */
    private fun lockProblem(outcome: DnsOutcome, host: String?): String? {
        if (outcome == DnsOutcome.OK || outcome == DnsOutcome.SET_UNCHECKED) return null
        val text = getString(R.string.dns_not_set, reason(outcome, host))
        val retries = status?.deviceOwner == true && outcome != DnsOutcome.INVALID_HOST
        return if (retries) "$text ${getString(R.string.dns_retrying)}" else text
    }

    private fun reason(outcome: DnsOutcome, host: String?): String = when (outcome) {
        DnsOutcome.OK, DnsOutcome.SET_UNCHECKED -> ""
        DnsOutcome.HOST_NOT_SERVING -> getString(R.string.reason_host_not_serving, host)
        DnsOutcome.FAILURE_SETTING -> getString(R.string.reason_failure_setting)
        DnsOutcome.INVALID_HOST -> getString(R.string.reason_invalid_host)
        DnsOutcome.NOT_DEVICE_OWNER -> getString(R.string.reason_not_owner)
        DnsOutcome.REFUSED -> getString(R.string.reason_refused)
        DnsOutcome.ERROR -> getString(R.string.reason_error)
        DnsOutcome.NO_PERMISSION -> getString(R.string.reason_no_permission)
    }

    private fun dnsNow(s: Status): String = when (s.dnsMode) {
        DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME -> Ui.host(this, s.dnsHost) ?: getString(R.string.dns_mode_unknown)
        DevicePolicyManager.PRIVATE_DNS_MODE_OFF -> getString(R.string.dns_mode_off)
        DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC -> getString(R.string.dns_mode_automatic)
        else -> getString(R.string.dns_mode_unknown)
    }

    private fun restrictionName(restriction: String): String = getString(
        when (restriction) {
            android.os.UserManager.DISALLOW_CONFIG_PRIVATE_DNS -> R.string.restriction_private_dns
            android.os.UserManager.DISALLOW_SAFE_BOOT -> R.string.restriction_safe_boot
            android.os.UserManager.DISALLOW_ADD_USER -> R.string.restriction_add_user
            else -> R.string.restriction_debugging
        }
    )

    private fun dateTime(wallMs: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(wallMs))

    /** What's left of a duration read with the last [status], counted down locally. */
    private fun left(ms: Long) = if (ms <= 0) 0 else ms - (SystemClock.elapsedRealtime() - statusReadAt)

    private fun minutesSeconds(ms: Long): String {
        val seconds = (ms + 999) / 1000
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    private fun visibleIf(condition: Boolean) = if (condition) View.VISIBLE else View.GONE

    private fun TextView.note(text: String?) {
        this.text = text
        visibility = visibleIf(text != null)
    }

    /** The keyboard's action key (Go, Done) does what the button next to the field does. */
    private fun onKeyboardAction(field: EditText, action: () -> Unit) {
        field.setOnEditorActionListener { _, actionId, _ ->
            val handled = actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE
            if (handled && !busy) action()
            handled
        }
    }

    /**
     * Edge-to-edge is enforced: keep content clear of the system bars, cutouts
     * and the keyboard. The padding goes on the ScrollView's parent, so the
     * ScrollView itself shrinks when the keyboard opens and scrolls the
     * focused field into view.
     */
    private fun fitIntoInsets() {
        findViewById<View>(android.R.id.content).setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
    }

    private fun bindViews() {
        setup = findViewById(R.id.setup)
        setupChecks = findViewById(R.id.setupChecks)
        setupHostInput = findViewById(R.id.setupHostInput)
        setupHostMessage = findViewById(R.id.setupHostMessage)
        codeShow = findViewById(R.id.codeShow)
        codeText = findViewById(R.id.codeText)
        codeWritten = findViewById(R.id.codeWritten)
        codeCancel = findViewById(R.id.codeCancel)
        codeConfirm = findViewById(R.id.codeConfirm)
        confirmInput = findViewById(R.id.confirmInput)
        confirmMessage = findViewById(R.id.confirmMessage)
        confirmOk = findViewById(R.id.confirmOk)
        confirmBack = findViewById(R.id.confirmBack)
        main = findViewById(R.id.main)
        statusLine = findViewById(R.id.statusLine)
        statusIcon = findViewById(R.id.statusIcon)
        statusDetail = findViewById(R.id.statusDetail)
        banner = findViewById(R.id.banner)
        problem = findViewById(R.id.problem)
        applyAgain = findViewById(R.id.applyAgain)
        activeNow = findViewById(R.id.activeNow)
        navInspector = findViewById(R.id.navInspector)
        lockedPanel = findViewById(R.id.lockedPanel)
        unlockInput = findViewById(R.id.unlockInput)
        unlockMessage = findViewById(R.id.unlockMessage)
        unlockButton = findViewById(R.id.unlockButton)
        unlockFriction = findViewById(R.id.unlockFriction)
        pendingCancel = findViewById(R.id.pendingCancel)
        unlockedPanel = findViewById(R.id.unlockedPanel)
        relockButton = findViewById(R.id.relockButton)
        strictSwitch = findViewById(R.id.strictSwitch)
        strictMessage = findViewById(R.id.strictMessage)
        settingsPanel = findViewById(R.id.settingsPanel)
        hostInput = findViewById(R.id.hostInput)
        hostMessage = findViewById(R.id.hostMessage)
        hostSave = findViewById(R.id.hostSave)
        regenerateButton = findViewById(R.id.regenerateButton)
        regenerateMessage = findViewById(R.id.regenerateMessage)
        hardenedPanel = findViewById(R.id.hardenedPanel)
        hardenedSwitch = findViewById(R.id.hardenedSwitch)
        removePanel = findViewById(R.id.removePanel)
        removeExplain = findViewById(R.id.removeExplain)
        removeInput = findViewById(R.id.removeInput)
        removeMessage = findViewById(R.id.removeMessage)
        removeConfirm = findViewById(R.id.removeConfirm)
        removedPanel = findViewById(R.id.removedPanel)
    }
}
