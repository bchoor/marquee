package com.notdxbi.dxbi.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/** The player's seek bar: what's played in the accent colour, what's loaded in grey, a knob when selected */
class SeekLine(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    var accent = Color.parseColor("#E50914")
    var played = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }
    var loaded = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }
    /** A jump waiting for its spot (0..1), drawn as a hollow diamond with a dotted line from the head; -1: none */
    var target = -1f
        set(value) { if (field != value) { field = value; invalidate() } }
    private val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(0.1f, 6f * resources.displayMetrics.density), 0f)
    }
    private val diamond = android.graphics.Path()

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previous: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previous)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val half = (if (isFocused) 3f else 2f) * density
        val mid = height / 2f
        val end = width.toFloat()
        fun bar(to: Float, colour: Int) {
            line.color = colour
            canvas.drawRoundRect(0f, mid - half, to, mid + half, half, half, line)
        }
        bar(end, Color.argb(64, 255, 255, 255))
        bar(end * loaded, Color.argb(96, 255, 255, 255))
        bar(end * played, accent)
        if (target >= 0f) {
            val from = end * played; val to = (end * target).coerceIn(9f * density, end - 9f * density)
            dots.color = PEACH; dots.strokeWidth = 3f * density
            canvas.drawLine(from, mid, to, mid, dots)
            val r = 9f * density
            diamond.reset(); diamond.moveTo(to, mid - r); diamond.lineTo(to + r, mid); diamond.lineTo(to, mid + r); diamond.lineTo(to - r, mid); diamond.close()
            line.style = Paint.Style.FILL; line.color = Color.parseColor("#0B1026"); canvas.drawPath(diamond, line)
            line.style = Paint.Style.STROKE; line.strokeWidth = 2.5f * density; line.color = PEACH; canvas.drawPath(diamond, line)
            line.style = Paint.Style.FILL
        }
        if (isFocused) {
            line.color = Color.WHITE
            canvas.drawCircle((end * played).coerceAtLeast(9f * density), mid, 9f * density, line)
        }
    }

    private companion object { val PEACH = Color.parseColor("#FFD9C2") }
}
