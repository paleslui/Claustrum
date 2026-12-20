package ch.novusopus.claustrum.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import ch.novusopus.claustrum.Locker
import ch.novusopus.claustrum.R
import ch.novusopus.claustrum.guard.Apps

/** Pick apps from everything with a launcher icon, minus the never-blockable ones. Returns the chosen packages. */
class AppPickerActivity : Activity() {

    companion object {
        private const val EXTRA_SELECTED = "selected"

        fun intent(context: Context, selected: Set<String>): Intent =
            Intent(context, AppPickerActivity::class.java).putExtra(EXTRA_SELECTED, selected.toTypedArray())

        fun result(data: Intent?): Set<String>? = data?.getStringArrayExtra(EXTRA_SELECTED)?.toSet()
    }

    private val selected = mutableSetOf<String>()
    private var all: List<Apps.App> = emptyList()
    private var shown: List<Apps.App> = emptyList()
    private val icons = HashMap<String, Drawable?>()
    private lateinit var done: Button
    private lateinit var adapter: Adapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Lists every installed app: secure even in the debug build, so no screenshot can show it.
        Ui.secure(this, always = true)
        selected += intent.getStringArrayExtra(EXTRA_SELECTED).orEmpty()
        val pad = Ui.dp(this, 16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(Ui.heading(this, getString(R.string.picker_title), large = true))
        val search = EditText(this).apply {
            setHint(R.string.picker_search)
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = filter(s?.toString().orEmpty())
            })
        }
        root.addView(search)
        adapter = Adapter()
        val list = ListView(this).apply {
            adapter = this@AppPickerActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                val pkg = shown[position].pkg
                if (!selected.remove(pkg)) selected += pkg
                this@AppPickerActivity.adapter.notifyDataSetChanged()
                updateDone()
            }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        done = Ui.button(this, "") {
            setResult(RESULT_OK, Intent().putExtra(EXTRA_SELECTED, selected.toTypedArray()))
            finish()
        }
        root.addView(done)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(root)
        updateDone()

        val initial = selected.toSet()
        Locker.peek({ Apps.pickable(applicationContext) }) { result ->
            result.onSuccess { apps ->
                // What's already chosen comes first.
                all = apps.sortedBy { it.pkg !in initial }
                filter(search.text.toString())
            }
        }
    }

    private fun filter(query: String) {
        shown = if (query.isBlank()) all else all.filter { it.label.contains(query.trim(), ignoreCase = true) }
        adapter.notifyDataSetChanged()
    }

    private fun updateDone() {
        done.text = getString(R.string.picker_done, selected.size)
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@AppPickerActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val pad = Ui.dp(context, 6)
                setPadding(0, pad, 0, pad)
                addView(ImageView(context), LinearLayout.LayoutParams(Ui.dp(context, 36), Ui.dp(context, 36)))
                addView(CheckBox(context).apply {
                    isClickable = false
                    isFocusable = false
                    setPadding(Ui.dp(context, 8), 0, 0, 0)
                })
            }
            val app = shown[position]
            val icon = icons.getOrPut(app.pkg) {
                try {
                    packageManager.getApplicationIcon(app.pkg)
                } catch (e: Exception) {
                    null
                }
            }
            (row.getChildAt(0) as ImageView).setImageDrawable(icon)
            (row.getChildAt(1) as CheckBox).apply {
                text = app.label
                isChecked = app.pkg in selected
            }
            return row
        }
    }
}
