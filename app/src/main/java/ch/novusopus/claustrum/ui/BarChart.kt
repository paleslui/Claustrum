package ch.novusopus.claustrum.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.View

/**
 * A plain bar chart: one bar per value, a label under some of them, the
 * largest value written above the chart. Drawn by hand: no chart library.
 */
class BarChart(context: Context) : View(context) {
    private var values: List<Long> = emptyList()
    private var labels: List<String?> = emptyList()
    private var top: String? = null

    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = themeColor(android.R.attr.colorAccent) }
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = themeColor(android.R.attr.textColorSecondary)
        alpha = 50
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = themeColor(android.R.attr.textColorSecondary)
        textSize = sp(11f)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    /** [labels] has one entry per value (null: none under that bar); [top] describes the largest value. */
    fun show(values: List<Long>, labels: List<String?>, top: String?) {
        this.values = values
        this.labels = labels
        this.top = top
        contentDescription = top
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, dp(160f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (values.isEmpty()) return
        val labelSpace = sp(16f)
        val topSpace = sp(16f)
        val chartTop = topSpace
        val chartBottom = height - labelSpace
        val max = values.max().coerceAtLeast(1)
        val slot = width.toFloat() / values.size
        val gap = (slot * 0.2f).coerceAtMost(dp(6f))
        val radius = dp(2f)
        top?.let {
            text.textAlign = Paint.Align.LEFT
            canvas.drawText(it, 0f, sp(11f), text)
            text.textAlign = Paint.Align.CENTER
        }
        values.forEachIndexed { i, v ->
            val left = i * slot + gap / 2
            val right = (i + 1) * slot - gap / 2
            val h = (chartBottom - chartTop) * v / max
            rect.set(left, chartBottom - h.coerceAtLeast(dp(1f)), right, chartBottom)
            canvas.drawRoundRect(rect, radius, radius, if (v > 0) bar else empty)
            labels.getOrNull(i)?.let { canvas.drawText(it, (left + right) / 2, height - sp(3f), text) }
        }
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private fun themeColor(attr: Int): Int {
        val value = TypedValue()
        context.theme.resolveAttribute(attr, value, true)
        return if (value.resourceId != 0) context.getColor(value.resourceId) else value.data
    }
}
