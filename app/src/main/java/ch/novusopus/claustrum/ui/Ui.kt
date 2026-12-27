package ch.novusopus.claustrum.ui

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ch.novusopus.claustrum.R

/** Plain platform views, built in code: no AndroidX, no layouts to keep in sync. */
object Ui {
    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()

    /** True only in the debug build: see res/values/bools.xml. */
    fun screenshotBuild(context: Context): Boolean = context.resources.getBoolean(R.bool.screenshot_build)

    /**
     * FLAG_SECURE: no screenshots, no screen recording, blank in Recents.
     * Only the debug build may skip it ([screenshotBuild]), unless [always]:
     * screens that list the phone's installed apps stay secure in every build.
     */
    fun secure(activity: Activity, always: Boolean = false) {
        if (always || !screenshotBuild(activity)) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // Other apps' floating windows are hidden while Claustrum is in front, in every build,
        // so none can lay a fake screen over the code field or the buttons (tapjacking).
        activity.window.setHideOverlayWindows(true)
    }

    /** A hostname as shown on screen: in full, or with the NextDNS ID masked in the debug build. */
    fun host(context: Context, host: String?): String? =
        if (host == null || !screenshotBuild(context)) host
        else host.replace(Regex("^[^.]+(?=\\.dns\\.nextdns\\.io$)"), "••••••")

    /**
     * A scrolling page with a title, kept clear of the system bars and the
     * keyboard. FLAG_SECURE like every Claustrum screen. Returns the column to fill.
     */
    fun page(activity: Activity, title: CharSequence): LinearLayout {
        secure(activity)
        val pad = dp(activity, 24)
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        column.addView(heading(activity, title, large = true))
        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            addView(column, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val frame = FrameLayout(activity).apply { addView(scroll) }
        frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsets.CONSUMED
        }
        activity.setContentView(frame)
        return column
    }

    fun text(context: Context, text: CharSequence? = null, sizeSp: Float = 15f, bold: Boolean = false): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(context.getColor(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    /** Secondary text: smaller, in the pale green of the novus opus look. */
    fun small(context: Context, text: CharSequence? = null) = text(context, text, 13f).apply {
        setTextColor(context.getColor(R.color.dim))
    }

    fun heading(context: Context, text: CharSequence, large: Boolean = false): TextView =
        TextView(context).apply {
            this.text = text
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(context.getColor(R.color.text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (large) 28f else 19f)
        }

    /** A section's name: small, monospace, cream (Apps, Bedingungen, …). */
    fun label(context: Context, text: CharSequence): TextView =
        TextView(context).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.04f
            setTextColor(context.getColor(R.color.cream))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }

    /** A rounded box with a hairline, for one item (a condition, a row of settings). */
    fun card(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.card)
        setPadding(dp(context, 16), dp(context, 12), dp(context, 8), dp(context, 12))
    }

    fun button(
        context: Context,
        text: CharSequence,
        borderless: Boolean = false,
        outline: Boolean = false,
        onClick: (View) -> Unit,
    ): Button = when {
        borderless -> Button(context, null, android.R.attr.borderlessButtonStyle)
        outline -> Button(context, null, 0, R.style.Claustrum_Button_Outline)
        else -> Button(context)
    }.apply {
        this.text = text
        isAllCaps = false
        setOnClickListener(onClick)
    }

    fun errorColor(context: Context): Int {
        val value = TypedValue()
        context.theme.resolveAttribute(android.R.attr.colorError, value, true)
        return value.data
    }

    fun okColor(context: Context): Int = context.getColor(R.color.ok)

    /** Adds [view] full width with [topDp] above it. */
    fun LinearLayout.add(view: View, topDp: Int = 0, wrap: Boolean = false): View {
        val params = LinearLayout.LayoutParams(
            if (wrap) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(context, topDp) }
        addView(view, params)
        return view
    }

    fun visibleIf(condition: Boolean) = if (condition) View.VISIBLE else View.GONE

    fun TextView.note(text: CharSequence?) {
        this.text = text
        visibility = visibleIf(text != null)
    }
}
