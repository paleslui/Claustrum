package ch.novusopus.claustrum

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
    private lateinit var until: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
        }
        icon = ImageView(this).also { root.addView(it, LinearLayout.LayoutParams(pad * 3, pad * 3)) }
        title = TextView(this).apply {
            textSize = 24f
            gravity = Gravity.CENTER
            setPadding(0, pad, 0, pad / 2)
        }.also(root::addView)
        reasons = TextView(this).apply {
            textSize = 17f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.3f)
        }.also(root::addView)
        until = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, 0)
        }.also(root::addView)
        Button(this).apply {
            setText(R.string.block_home)
            setOnClickListener { goHome() }
        }.also {
            root.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = pad * 2 })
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
        until.text = end?.let { getString(R.string.block_free_at, it) }
        until.visibility = if (end == null) View.GONE else View.VISIBLE
    }

    private fun goHome() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
