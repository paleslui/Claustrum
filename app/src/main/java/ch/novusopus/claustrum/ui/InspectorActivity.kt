package ch.novusopus.claustrum.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.Store
import ch.novusopus.claustrum.guard.Inspector
import ch.novusopus.claustrum.ui.Ui.add

/** Debug builds only: switch the Inspector on and read what it logged. */
class InspectorActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var log: TextView
    private val refresh = object : Runnable {
        override fun run() {
            val lines = Inspector.lines()
            log.text = if (lines.isEmpty()) getString(R.string.inspector_empty) else lines.joinToString("\n\n")
            main.postDelayed(this, 2_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Inspector.available(this)) {
            finish()
            return
        }
        val page = Ui.page(this, "Inspector")
        page.add(Ui.small(this, getString(R.string.inspector_explain)), topDp = 8)
        page.add(Switch(this).apply {
            setText(R.string.inspector_switch)
            isChecked = Store(context).inspector
            setOnCheckedChangeListener { _, checked ->
                val app = applicationContext
                Locker.run({ Store(app).inspector = checked }) {}
            }
        }, topDp = 12)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Ui.button(this, getString(R.string.inspector_copy), borderless = true) {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Inspector", Inspector.lines().joinToString("\n\n")))
        })
        buttons.addView(Ui.button(this, getString(R.string.inspector_clear), borderless = true) { Inspector.clear() })
        page.add(buttons, topDp = 4)
        log = page.add(Ui.small(this).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }, topDp = 8) as TextView
    }

    override fun onResume() {
        super.onResume()
        main.post(refresh)
    }

    override fun onPause() {
        main.removeCallbacks(refresh)
        super.onPause()
    }
}
