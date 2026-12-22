package dev.icaruslab.marquee.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View

/**
 * The player's timeline. Three stacked bars (track, loaded, played), a waiting jump as a hollow diamond with a dotted
 * trail from the head, and a white knob while the remote is on it. Positions are fractions of the film, 0..1.
 */
class Timeline(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * dp }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 3f * dp
        pathEffect = DashPathEffect(floatArrayOf(0.1f, 6f * dp), 0f)
    }
    private val marker = Path()

    var accent = Color.WHITE
        set(value) { field = value; invalidate() }
    var played = 0f
        set(value) { val v = value.coerceIn(0f, 1f); if (v != field) { field = v; invalidate() } }
    var loaded = 0f
        set(value) { val v = value.coerceIn(0f, 1f); if (v != field) { field = v; invalidate() } }
    /** Where each chapter starts, 0..1 (the first at 0 is not drawn): a small gap cuts the bars there */
    var marks: FloatArray = FloatArray(0)
        set(value) { field = value; invalidate() }
    /** The chapter picked in the chapter strip, [start, end) as 0..1: its block taller and lit; null: none */
    var picked: Pair<Float, Float>? = null
        set(value) { if (value != field) { field = value; invalidate() } }
    /** While the head is moved: where the video plays now, 0..1, a short upright mark; below 0: none */
    var playing = -1f
        set(value) { if (value != field) { field = value; invalidate() } }
    /** A jump waiting for its spot, 0..1; below 0: none */
    var target = -1f
        set(value) { if (value != field) { field = value; invalidate() } }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocused: Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocused)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val cy = height / 2f
        val thick = if (isFocused) 3f * dp else 2f * dp
        val knob = 9f * dp
        // chapter gaps: the bars are not drawn for a few pixels where each chapter starts
        canvas.save()
        for (m in marks) if (m > 0f && m < 1f) gapOut(canvas, w * m - 1.5f * dp, w * m + 1.5f * dp)
        for ((upTo, colour) in arrayOf(1f to TRACK, loaded to LOADED, played to accent)) {
            if (upTo <= 0f) continue
            fill.color = colour
            canvas.drawRoundRect(0f, cy - thick, w * upTo, cy + thick, thick, thick, fill)
        }
        // the picked chapter: its own block of the bar, taller and lit white, its watched part orange, inside the same gaps
        picked?.let { (from, to) ->
            val tall = 5.5f * dp
            fill.color = Color.WHITE
            canvas.drawRoundRect(w * from, cy - tall, w * to, cy + tall, 2f * dp, 2f * dp, fill)
            if (played > from) {
                fill.color = accent
                canvas.drawRoundRect(w * from, cy - tall, w * minOf(played, to), cy + tall, 2f * dp, 2f * dp, fill)
            }
        }
        canvas.restore()
        val head = w * played
        val pick = picked
        if (target >= 0f) {
            val at = (w * target).coerceIn(knob, w - knob)
            trail.color = WAIT
            canvas.drawLine(head, cy, at, cy, trail)
            marker.rewind()
            marker.moveTo(at, cy - knob); marker.lineTo(at + knob, cy); marker.lineTo(at, cy + knob); marker.lineTo(at - knob, cy); marker.close()
            fill.color = WAIT_INSIDE
            canvas.drawPath(marker, fill)
            outline.color = WAIT
            canvas.drawPath(marker, outline)
        }
        if (playing >= 0f) {
            fill.color = WAIT
            val x = w * playing
            canvas.drawRoundRect(x - 1.5f * dp, cy - knob, x + 1.5f * dp, cy + knob, 1.5f * dp, 1.5f * dp, fill)
        }
        // the round knob marks an exact spot; a picked chapter shows as its lit block instead
        if (isFocused && pick == null) {
            fill.color = Color.WHITE
            canvas.drawCircle(head.coerceAtLeast(knob), cy, knob, fill)
        }
    }

    @Suppress("DEPRECATION")
    private fun gapOut(canvas: Canvas, a: Float, z: Float) {
        if (android.os.Build.VERSION.SDK_INT >= 26) canvas.clipOutRect(a, 0f, z, height.toFloat())
        else canvas.clipRect(a, 0f, z, height.toFloat(), android.graphics.Region.Op.DIFFERENCE)
    }

    private companion object {
        val TRACK = Color.argb(64, 255, 255, 255)
        val LOADED = Color.argb(96, 255, 255, 255)
        val WAIT = Color.rgb(0xFF, 0xD9, 0xC2)
        val WAIT_INSIDE = Color.rgb(0x0B, 0x10, 0x26)
    }
}
