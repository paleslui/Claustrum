package ch.novusopus.claustrum

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedDispatcher

/**
 * Full-screen "this app is blocked": why, until when, and one way out, to
 * the home screen. Its own task, not in Recents; back also goes home.
 */
class BlockActivity : Activity() {

    companion object {
        private const val EXTRA_PKG = "pkg"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_LINES = "lines"
        private const val EXTRA_UNTIL = "until"

        fun intent(context: Context, pkg: String, label: String, lines: List<String>, until: String?): Intent =
            Intent(context, BlockActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(EXTRA_PKG, pkg)
                .putExtra(EXTRA_LABEL, label)
                .putStringArrayListExtra(EXTRA_LINES, ArrayList(lines))
                .putExtra(EXTRA_UNTIL, until)
    }

    private lateinit var icon: ImageView
    private lateinit var title: TextView
    private lateinit var reasons: TextView
    private lateinit var untilBox: LinearLayout
    private lateinit var until: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ch.novusopus.claustrum.ui.Ui.secure(this)
        val density = resources.displayMetrics.density
        val pad = (24 * density).toInt()
        fun dp(v: Int) = (v * density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundResource(R.drawable.bg_glow)
        }
        // Small, in cream: whose screen this is.
        TextView(this).apply {
            text = getString(R.string.screen_title).uppercase()
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.12f
            textSize = 12f
            setTextColor(getColor(R.color.cream))
            gravity = Gravity.CENTER
        }.also(root::addView)
        icon = ImageView(this).also {
            root.addView(it, LinearLayout.LayoutParams(dp(56), dp(56)).apply { topMargin = dp(20) })
        }
        title = TextView(this).apply {
            textSize = 30f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(getColor(R.color.text))
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }.also(root::addView)
        reasons = TextView(this).apply {
            textSize = 15f
            setTextColor(getColor(R.color.dim))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
        }.also(root::addView)
        // "Wieder frei ab" over the time, in an outlined box.
        untilBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.until_box)
            setPadding(dp(24), dp(14), dp(24), dp(14))
            addView(TextView(context).apply {
                setText(R.string.block_free_label)
                textSize = 13f
                setTextColor(getColor(R.color.dim))
                gravity = Gravity.CENTER
            })
            until = TextView(context).apply {
                textSize = 34f
                typeface = Typeface.MONOSPACE
                setTextColor(getColor(R.color.cream))
                gravity = Gravity.CENTER
            }.also(::addView)
        }.also {
            root.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(24) })
        }
        Button(this, null, 0, R.style.Claustrum_Button_Outline).apply {
            setText(R.string.block_home)
            setOnClickListener { goHome() }
        }.also {
            root.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(40) })
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(root)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { goHome() }
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show(intent)
    }

    /** Gone as soon as it's left; the next blocked open brings it back. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

    private fun show(intent: Intent) {
        val pkg = intent.getStringExtra(EXTRA_PKG)
        val label = intent.getStringExtra(EXTRA_LABEL) ?: pkg.orEmpty()
        icon.setImageDrawable(
            try {
                pkg?.let(packageManager::getApplicationIcon)
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }
        )
        title.text = getString(R.string.block_title, label)
        reasons.text = intent.getStringArrayListExtra(EXTRA_LINES).orEmpty().joinToString("\n")
        val end = intent.getStringExtra(EXTRA_UNTIL)
        until.text = end
        untilBox.visibility = if (end == null) View.GONE else View.VISIBLE
        untilBox.contentDescription = end?.let { getString(R.string.block_free_at, it) }
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
