package ch.novusopus.claustrum.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.guard.Inspector
import ch.novusopus.claustrum.ui.Ui.add

/**
 * The Inspector: switch it on (only while Claustrum is unlocked; off is
 * always allowed), read what it noted, copy it. It goes off by itself at the
 * relock, and this screen follows within two seconds.
 */
class InspectorActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var switch: Switch
    private lateinit var note: TextView
    private lateinit var log: TextView
    private var shownVersion = -1L
    private var shownOn: Boolean? = null

    private val refresh = object : Runnable {
        override fun run() {
            check()
            main.postDelayed(this, 2_000)
        }
    }

    private val onSwitched = CompoundButton.OnCheckedChangeListener { _, checked ->
        if (checked) {
            val app = applicationContext
            Locker.run({ Inspector.start(app) }) { started ->
                if (started.getOrNull() != true) {
                    Toast.makeText(app, R.string.inspector_needs_unlock, Toast.LENGTH_SHORT).show()
                }
                check()
            }
        } else {
            Inspector.stop()
            check()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, getString(R.string.nav_inspector))
        page.add(Ui.small(this, getString(R.string.inspector_explain)), topDp = 8)
        switch = page.add(Switch(this).apply { setText(R.string.inspector_switch) }, topDp = 12) as Switch
        note = page.add(Ui.small(this, getString(R.string.inspector_locked)), topDp = 4) as TextView
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Ui.button(this, getString(R.string.inspector_copy), borderless = true) {
            // Window titles and address-bar text: marked sensitive, so Android
            // hides it in the clipboard preview and keyboards don't sync it.
            val clip = ClipData.newPlainText("Claustrum Inspector", Inspector.lines().joinToString("\n\n"))
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        })
        buttons.addView(Ui.button(this, getString(R.string.inspector_clear), borderless = true) {
            Inspector.clear()
            check()
        })
        page.add(buttons, topDp = 4)
        log = page.add(Ui.small(this).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }, topDp = 8) as TextView
        show(locked = true)
    }

    override fun onResume() {
        super.onResume()
        main.post(refresh)
    }

    override fun onPause() {
        main.removeCallbacks(refresh)
        super.onPause()
    }

    /** Whether Claustrum is locked (and if so, the Inspector off), read off the main thread. */
    private fun check() {
        val app = applicationContext
        Locker.peek({
            Inspector.enabled(app)
            Locker.isLocked(app)
        }) { locked ->
            if (!isDestroyed) show(locked.getOrDefault(true))
        }
    }

    private fun show(locked: Boolean) {
        val on = Inspector.isOn
        switch.setOnCheckedChangeListener(null)
        switch.isChecked = on
        switch.isEnabled = on || !locked
        switch.setOnCheckedChangeListener(onSwitched)
        note.setText(if (on) R.string.inspector_on else R.string.inspector_locked)
        val version = Inspector.version
        if (version == shownVersion && on == shownOn) return
        shownVersion = version
        shownOn = on
        val lines = Inspector.lines()
        log.text = when {
            lines.isNotEmpty() -> lines.joinToString("\n\n")
            on -> getString(R.string.inspector_empty)
            else -> getString(R.string.inspector_off)
        }
    }
}
