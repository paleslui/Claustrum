package ch.novusopus.claustrum

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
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
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/**
 * The only screen. Shows setup on first run, then the lock status with either
 * the code field (locked) or the countdown and settings (unlocked). Every
 * decision is made by [Locker] on its worker; this class only renders.
 */
class MainActivity : Activity() {

    private enum class Screen { MAIN, SETUP_HOST, CODE_SHOW, CODE_CONFIRM, REMOVED }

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

    private val app: Context get() = applicationContext
    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            onTick()
            ticker.postDelayed(this, 1000)
        }
    }

    private lateinit var ownerBanner: View
    private lateinit var setupHost: View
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
    private lateinit var statusDetail: TextView
    private lateinit var problem: TextView
    private lateinit var applyAgain: Button
    private lateinit var lockedPanel: View
    private lateinit var unlockInput: EditText
    private lateinit var unlockMessage: TextView
    private lateinit var unlockButton: Button
    private lateinit var unlockedPanel: View
    private lateinit var hostInput: EditText
    private lateinit var hostMessage: TextView
    private lateinit var hostSave: Button
    private lateinit var relockButton: Button
    private lateinit var regenerateButton: Button
    private lateinit var regenerateMessage: TextView
    private lateinit var hardenedSwitch: Switch
    private lateinit var removePanel: View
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No screenshots, no screen recording, blank in Recents: the code is shown here.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_main)
        appliedConfig = Configuration(resources.configuration)
        bindViews()
        fitIntoInsets()

        findViewById<TextView>(R.id.ownerCommand).text =
            getString(R.string.owner_command, Locker.admin(this).flattenToShortString())

        findViewById<Button>(R.id.setupHostNext).setOnClickListener { onHostChosen() }
        onKeyboardAction(setupHostInput) { onHostChosen() }
        codeWritten.setOnClickListener { go(Screen.CODE_CONFIRM) }
        codeCancel.setOnClickListener { onCodeCancelled() }
        confirmOk.setOnClickListener { onCodeConfirmed() }
        confirmBack.setOnClickListener { go(Screen.CODE_SHOW) }
        applyAgain.setOnClickListener { onApplyAgain() }
        unlockButton.setOnClickListener { onUnlock() }
        relockButton.setOnClickListener { onRelock() }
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
    }

    override fun onPause() {
        ticker.removeCallbacks(tick)
        super.onPause()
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
        // have to wait for Android's DNS check.
        if (status == null) Locker.peek({ Locker.status(app) }) { result -> result.onSuccess { if (status == null) show(it) } }
        work({
            if (reconcile) runCatching { Locker.reconcile(app) }
            Locker.status(app)
        }, retry = retry) { show(it) }
    }

    private fun show(s: Status) {
        status = s
        statusReadAt = SystemClock.elapsedRealtime()
        val provisionedAgain = screen == Screen.REMOVED && (s.deviceOwner || s.configured)
        if (screen == null || provisionedAgain || (screen == Screen.MAIN && !s.configured)) {
            screen = if (s.configured) Screen.MAIN else Screen.SETUP_HOST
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
        when (next) {
            Screen.SETUP_HOST -> setupHostInput.requestFocus()
            Screen.CODE_CONFIRM -> confirmInput.requestFocus()
            else -> Unit
        }
    }

    private fun render() {
        val s = status ?: return
        val current = screen ?: return
        val inCodeSteps = current == Screen.CODE_SHOW || current == Screen.CODE_CONFIRM
        ownerBanner.visibility = visibleIf(!s.deviceOwner && current != Screen.REMOVED)
        setupHost.visibility = visibleIf(current == Screen.SETUP_HOST)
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

        statusLine.text = when {
            !s.deviceOwner -> getString(R.string.status_inactive)
            unlocked -> getString(R.string.status_unlocked, minutesSeconds(unlockedFor))
            s.dnsIntact -> getString(R.string.status_locked, s.host)
            else -> getString(R.string.status_locked_dns_wrong, s.host)
        }

        statusDetail.text = buildList {
            if (s.deviceOwner) {
                add(getString(R.string.status_dns_now, dnsNow(s)))
                val names = s.restrictions.map(::restrictionName)
                add(getString(R.string.status_restrictions,
                    names.joinToString(", ").ifEmpty { getString(R.string.status_restrictions_none) }))
            }
            add(getString(if (s.hardened) R.string.status_hardened_on else R.string.status_hardened_off))
            if (s.hardened && unlocked) add(getString(R.string.status_adb_after_unlock))
            if (s.deviceOwner && !unlocked && s.dnsOutcome == DnsOutcome.SET_UNCHECKED) add(getString(R.string.dns_set_unchecked))
            if (!s.exactAlarms) add(getString(R.string.status_inexact_alarms))
        }.joinToString("\n")

        // Problems with applying the lock matter only while locked; an unlock pauses the retries.
        val dnsProblem = if (s.deviceOwner && !unlocked) s.dnsOutcome?.let { lockProblem(it, s.host) } else null
        problem.note(dnsProblem)
        applyAgain.visibility = visibleIf(dnsProblem != null)
        applyAgain.isEnabled = !busy
        relockButton.isEnabled = !busy
        regenerateButton.isEnabled = !busy
        hardenedSwitch.isEnabled = !busy

        lockedPanel.visibility = visibleIf(!unlocked)
        unlockedPanel.visibility = visibleIf(unlocked)

        val wait = left(s.waitMs)
        unlockButton.isEnabled = !busy && wait <= 0
        unlockMessage.note(withWait(unlockNote, wait))
        removeConfirm.isEnabled = !busy && wait <= 0
        removeMessage.note(withWait(removeNote, wait))
        hostSave.isEnabled = !busy

        hardenedSwitch.setOnCheckedChangeListener(null)
        hardenedSwitch.isChecked = s.hardened
        hardenedSwitch.setOnCheckedChangeListener(onHardenedChanged)
        if (!hostInput.hasFocus() && hostInput.text.isEmpty()) hostInput.setText(s.host)
    }

    /** Once a second: count down, and reconcile the moment the unlock window closes. */
    private fun onTick() {
        val s = status ?: return
        if (screen != Screen.MAIN) return
        if (s.unlockedForMs > 0 && left(s.unlockedForMs) <= 0 && !busy) {
            // The relock alarm fires on its own; this just keeps the screen honest.
            status = s.copy(unlockedForMs = 0)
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
        setupHostMessage.note(null)
        newHost = host
        newCode = Code.generate()
        go(Screen.CODE_SHOW)
    }

    private fun onCodeCancelled() {
        newCode = null
        if (newHost != null) {
            // First run: back to the hostname; a fresh code comes next time.
            go(Screen.SETUP_HOST)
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
            if (attempt == Attempt.Correct) unlockInput.text.clear()
            show(s)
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
        return if (outcome == DnsOutcome.INVALID_HOST) text else "$text ${getString(R.string.dns_retrying)}"
    }

    private fun reason(outcome: DnsOutcome, host: String?): String = when (outcome) {
        DnsOutcome.OK, DnsOutcome.SET_UNCHECKED -> ""
        DnsOutcome.HOST_NOT_SERVING -> getString(R.string.reason_host_not_serving, host)
        DnsOutcome.FAILURE_SETTING -> getString(R.string.reason_failure_setting)
        DnsOutcome.INVALID_HOST -> getString(R.string.reason_invalid_host)
        DnsOutcome.NOT_DEVICE_OWNER -> getString(R.string.reason_not_owner)
        DnsOutcome.REFUSED -> getString(R.string.reason_refused)
        DnsOutcome.ERROR -> getString(R.string.reason_error)
    }

    private fun dnsNow(s: Status): String = when (s.dnsMode) {
        DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME -> s.dnsHost ?: getString(R.string.dns_mode_unknown)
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
        ownerBanner = findViewById(R.id.ownerBanner)
        setupHost = findViewById(R.id.setupHost)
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
        statusDetail = findViewById(R.id.statusDetail)
        problem = findViewById(R.id.problem)
        applyAgain = findViewById(R.id.applyAgain)
        lockedPanel = findViewById(R.id.lockedPanel)
        unlockInput = findViewById(R.id.unlockInput)
        unlockMessage = findViewById(R.id.unlockMessage)
        unlockButton = findViewById(R.id.unlockButton)
        unlockedPanel = findViewById(R.id.unlockedPanel)
        hostInput = findViewById(R.id.hostInput)
        hostMessage = findViewById(R.id.hostMessage)
        hostSave = findViewById(R.id.hostSave)
        relockButton = findViewById(R.id.relockButton)
        regenerateButton = findViewById(R.id.regenerateButton)
        regenerateMessage = findViewById(R.id.regenerateMessage)
        hardenedSwitch = findViewById(R.id.hardenedSwitch)
        removePanel = findViewById(R.id.removePanel)
        removeInput = findViewById(R.id.removeInput)
        removeMessage = findViewById(R.id.removeMessage)
        removeConfirm = findViewById(R.id.removeConfirm)
        removedPanel = findViewById(R.id.removedPanel)
    }
}
