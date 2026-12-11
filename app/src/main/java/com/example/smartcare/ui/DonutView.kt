package com.example.smartcare.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import com.example.smartcare.R

/**
 * Donut of percentages. Small custom view (no chart library). Hidden groups get no arc,
 * so the grey track shows through. The legend is drawn by the screen next to it, with
 * the same [COLORS] in the same order (colour follows the group, not its size).
 */
class DonutView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    data class Slice(val pct: Double?)

    private var slices: List<Slice> = emptyList()

    private fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)

    private val stroke = px(18f)
    private val gapDegrees = 1.6f
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        color = ContextCompat.getColor(context, R.color.line)
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
    }
    private val oval = RectF()

    /** [description] is read by TalkBack, e.g. "Age groups: 18 to 39, 50 percent; ...". */
    fun setSlices(slices: List<Slice>, description: String) {
        this.slices = slices
        contentDescription = description
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = px(112f).toInt()
        setMeasuredDimension(resolveSize(size, widthMeasureSpec), resolveSize(size, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        val inset = stroke / 2
        oval.set((width - size) / 2 + inset, (height - size) / 2 + inset,
            (width + size) / 2 - inset, (height + size) / 2 - inset)
        canvas.drawArc(oval, 0f, 360f, false, trackPaint)

        val visible = slices.count { (it.pct ?: 0.0) > 0.0 }
        var start = -90f
        slices.forEachIndexed { i, s ->
            val sweep = ((s.pct ?: 0.0) / 100.0 * 360.0).toFloat()
            if (sweep <= 0f) return@forEachIndexed
            arcPaint.color = color(context, i)
            val gap = if (visible > 1) gapDegrees else 0f
            canvas.drawArc(oval, start + gap / 2, (sweep - gap).coerceAtLeast(0.5f), false, arcPaint)
            start += sweep
        }
    }

    companion object {
        /**
         * Same categorical slots as the admin charts (checked with the dataviz palette
         * validator: colour-blind and normal-vision separation pass). The legend always
         * prints the percentage, so no colour has to be read on its own.
         */
        private val COLORS = intArrayOf(
            0xFF2A6FD6.toInt(), 0xFFE0662A.toInt(), 0xFF00A386.toInt(),
            0xFFD99A00.toInt(), 0xFF8A5CD6.toInt(), 0xFFD6457A.toInt()
        )

        fun color(context: Context, index: Int): Int = COLORS[index % COLORS.size]
    }
}
