package ch.novusopus.claustrum

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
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
    private lateinit var codeCancel: Button
    private lateinit var codeConfirm: View
    private lateinit var confirmInput: EditText
    private lateinit var confirmMessage: TextView
    private lateinit var confirmOk: Button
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
    private lateinit var regenerateMessage: TextView
    private lateinit var hardenedSwitch: Switch
    private lateinit var removePanel: View
    private lateinit var removeInput: EditText
    private lateinit var removeMessage: TextView
    private lateinit var removeConfirm: Button
    private lateinit var removedPanel: View

    private var backIntercepted = false
    private val stepBack = OnBackInvokedCallback {
        when (screen) {
            Screen.CODE_CONFIRM -> go(Screen.CODE_SHOW)
            Screen.CODE_SHOW -> onCodeCancelled()
            else -> Unit
        }
    }

    private val onHardenedChanged = CompoundButton.OnCheckedChangeListener { _, checked ->
        Locker.run({ Locker.whileUnlocked(app) { it.hardened = checked } to Locker.status(app) }) { (ok, s) ->
            if (!ok) regenerateMessage.note(getString(R.string.window_expired))
            show(s)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No screenshots, no screen recording, blank in Recents: the code is shown here.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_main)
        bindViews()
        fitIntoInsets()

        findViewById<TextView>(R.id.ownerCommand).text =
            getString(R.string.owner_command, Locker.admin(this).flattenToShortString())

        findViewById<Button>(R.id.setupHostNext).setOnClickListener { onHostChosen() }
        findViewById<Button>(R.id.codeWritten).setOnClickListener { go(Screen.CODE_CONFIRM) }
        codeCancel.setOnClickListener { onCodeCancelled() }
        confirmOk.setOnClickListener { onCodeConfirmed() }
        findViewById<Button>(R.id.confirmBack).setOnClickListener { go(Screen.CODE_SHOW) }
        applyAgain.setOnClickListener { refresh(reconcile = true) }
        unlockButton.setOnClickListener { onUnlock() }
        findViewById<Button>(R.id.relockButton).setOnClickListener { onRelock() }
        findViewById<Button>(R.id.hostSave).setOnClickListener { onHostChange() }
        findViewById<Button>(R.id.regenerateButton).setOnClickListener { onRegenerate() }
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

    private fun refresh(reconcile: Boolean = false) {
        Locker.run({
            if (reconcile) Locker.reconcile(app)
            Locker.status(app)
        }) { show(it) }
    }

    private fun show(s: Status) {
        status = s
        statusReadAt = SystemClock.elapsedRealtime()
        if (screen == null || (screen == Screen.MAIN && !s.configured)) {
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
        ownerBanner.visibility = visibleIf(!s.deviceOwner && current != Screen.REMOVED)
        setupHost.visibility = visibleIf(current == Screen.SETUP_HOST)
        codeShow.visibility = visibleIf(current == Screen.CODE_SHOW)
        codeConfirm.visibility = visibleIf(current == Screen.CODE_CONFIRM)
        main.visibility = visibleIf(current == Screen.MAIN)
        removedPanel.visibility = visibleIf(current == Screen.REMOVED)
        when (current) {
            Screen.CODE_SHOW -> codeText.text = newCode?.let(Code::grouped)
            Screen.CODE_CONFIRM -> confirmOk.isEnabled = !busy
            Screen.MAIN -> renderMain(s)
            else -> Unit
        }
        interceptBack(current == Screen.CODE_SHOW || current == Screen.CODE_CONFIRM)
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
        statusLine.text = when {
            !s.deviceOwner -> getString(R.string.status_inactive)
            unlockedFor > 0 -> getString(R.string.status_unlocked, minutesSeconds(unlockedFor))
            else -> getString(R.string.status_locked, s.host)
        }

        statusDetail.text = buildList {
            if (s.deviceOwner) {
                add(getString(R.string.status_dns_now, dnsNow(s)))
                val names = s.restrictions.map(::restrictionName)
                add(getString(R.string.status_restrictions,
                    names.joinToString(", ").ifEmpty { getString(R.string.status_restrictions_none) }))
            }
            add(getString(if (s.hardened) R.string.status_hardened_on else R.string.status_hardened_off))
            if (s.hardened && unlockedFor > 0) add(getString(R.string.status_adb_after_unlock))
            if (!s.exactAlarms) add(getString(R.string.status_inexact_alarms))
        }.joinToString("\n")

        val dnsProblem = if (s.deviceOwner) s.dnsOutcome?.let { dnsMessage(it, s.host) } else null
        problem.text = dnsProblem
        problem.visibility = visibleIf(dnsProblem != null)
        applyAgain.visibility = visibleIf(dnsProblem != null && unlockedFor <= 0)
        applyAgain.isEnabled = !busy

        lockedPanel.visibility = visibleIf(unlockedFor <= 0)
        unlockedPanel.visibility = visibleIf(unlockedFor > 0)

        val wait = left(s.waitMs)
        unlockButton.isEnabled = !busy && wait <= 0
        unlockMessage.note(withWait(unlockNote, wait))
        removeConfirm.isEnabled = !busy && wait <= 0
        removeMessage.note(withWait(removeNote, wait))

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
        Locker.run({
            val saved = if (host != null) Locker.setUp(app, host, code) else Locker.replaceCode(app, code)
            saved to Locker.status(app)
        }) { (saved, s) ->
            setBusy(false)
            newCode = null
            newHost = null
            confirmInput.text.clear()
            screen = Screen.MAIN
            regenerateMessage.note(
                when {
                    host != null -> null
                    saved -> getString(R.string.regenerated)
                    else -> getString(R.string.window_expired)
                }
            )
            show(s)
        }
    }

    private fun onUnlock() {
        val input = unlockInput.text.toString()
        unlockNote = getString(R.string.checking)
        setBusy(true)
        Locker.run({ Locker.unlockWithCode(app, input) to Locker.status(app) }) { (attempt, s) ->
            setBusy(false)
            unlockNote = attemptNote(attempt)
            if (attempt == Attempt.Correct) unlockInput.text.clear()
            show(s)
        }
    }

    private fun onRelock() {
        setBusy(true)
        Locker.run({
            Locker.lock(app)
            Locker.status(app)
        }) {
            setBusy(false)
            hideSettingsState()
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
        Locker.run({ Locker.changeHost(app, host) to Locker.status(app) }) { (outcome, s) ->
            setBusy(false)
            hostMessage.note(
                when (outcome) {
                    null -> getString(R.string.window_expired)
                    DnsOutcome.OK -> getString(R.string.host_saved)
                    else -> dnsMessage(outcome, host)
                }
            )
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
        Locker.run({ Locker.removeWithCode(app, input) to Locker.status(app) }) { (result, s) ->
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

    private fun dnsMessage(outcome: DnsOutcome, host: String?): String? = when (outcome) {
        DnsOutcome.OK -> null
        DnsOutcome.HOST_NOT_SERVING -> getString(R.string.dns_host_not_serving, host)
        DnsOutcome.FAILURE_SETTING -> getString(R.string.dns_failure_setting)
        DnsOutcome.INVALID_HOST -> getString(R.string.dns_invalid_host)
        DnsOutcome.NOT_DEVICE_OWNER -> getString(R.string.dns_not_owner)
        DnsOutcome.REFUSED -> getString(R.string.dns_refused)
        DnsOutcome.ERROR -> getString(R.string.dns_error)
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

    /** Edge-to-edge is enforced: keep content clear of the system bars, cutouts and the keyboard. */
    private fun fitIntoInsets() {
        findViewById<View>(R.id.scroll).setOnApplyWindowInsetsListener { view, insets ->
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
        codeCancel = findViewById(R.id.codeCancel)
        codeConfirm = findViewById(R.id.codeConfirm)
        confirmInput = findViewById(R.id.confirmInput)
        confirmMessage = findViewById(R.id.confirmMessage)
        confirmOk = findViewById(R.id.confirmOk)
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
        regenerateMessage = findViewById(R.id.regenerateMessage)
        hardenedSwitch = findViewById(R.id.hardenedSwitch)
        removePanel = findViewById(R.id.removePanel)
        removeInput = findViewById(R.id.removeInput)
        removeMessage = findViewById(R.id.removeMessage)
        removeConfirm = findViewById(R.id.removeConfirm)
        removedPanel = findViewById(R.id.removedPanel)
    }
}
