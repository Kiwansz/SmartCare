package com.example.smartcare.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.example.smartcare.R

/**
 * Horizontal bars, one row each: label, bar, value. Small custom view (no chart library).
 * A row with fraction = null is a hidden group: no bar, its value text says "<5".
 */
class BarListView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Row(val label: String, val fraction: Float?, val value: String)

    private var rows: List<Row> = emptyList()

    private fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)

    private val rowHeight = px(30f)
    private val barHeight = px(10f)
    private val gap = px(10f)
    private val labelWidthFraction = 0.36f
    private val valueWidth = px(52f)

    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
        color = ContextCompat.getColor(context, R.color.ink)
        typeface = ResourcesCompat.getFont(context, R.font.figtree_regular)
    }
    private val valuePaint = TextPaint(labelPaint).apply {
        color = ContextCompat.getColor(context, R.color.ink_sub)
        textAlign = Paint.Align.RIGHT
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.field_fill)
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = themeColor(context, R.attr.scMain) }
    private val rect = RectF()

    fun setRows(rows: List<Row>) {
        this.rows = rows
        contentDescription = rows.joinToString(". ") { "${it.label}: ${it.value}" }
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, (rows.size * rowHeight).toInt() + paddingTop + paddingBottom)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val labelWidth = (right - left) * labelWidthFraction
        val barLeft = left + labelWidth + gap
        val barRight = right - valueWidth - gap
        val radius = barHeight / 2

        rows.forEachIndexed { i, row ->
            val centerY = paddingTop + i * rowHeight + rowHeight / 2
            val textY = centerY - (labelPaint.descent() + labelPaint.ascent()) / 2
            val label = TextUtils.ellipsize(row.label, labelPaint, labelWidth, TextUtils.TruncateAt.END)
            canvas.drawText(label, 0, label.length, left, textY, labelPaint)
            canvas.drawText(row.value, right, textY, valuePaint)

            rect.set(barLeft, centerY - barHeight / 2, barRight, centerY + barHeight / 2)
            canvas.drawRoundRect(rect, radius, radius, trackPaint)
            val fraction = row.fraction ?: return@forEachIndexed
            if (fraction > 0f) {
                val w = maxOf(barHeight, (barRight - barLeft) * fraction.coerceIn(0f, 1f))
                rect.set(barLeft, centerY - barHeight / 2, barLeft + w, centerY + barHeight / 2)
                canvas.drawRoundRect(rect, radius, radius, barPaint)
            }
        }
    }

    companion object {
        internal fun themeColor(context: Context, attr: Int): Int {
            val value = TypedValue()
            context.theme.resolveAttribute(attr, value, true)
            return if (value.resourceId != 0) ContextCompat.getColor(context, value.resourceId) else value.data
        }
    }
}
