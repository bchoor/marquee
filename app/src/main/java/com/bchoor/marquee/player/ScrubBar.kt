package com.bchoor.marquee.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.notdxbi.dxbi.tv.marquee.Ui
import com.notdxbi.dxbi.tv.marquee.dp

/**
 * Horizontal playback timeline with buffered range, tangerine progress fill, and a playhead dot
 * that grows on D-pad focus. Exposes [headX] so a floating scrub-preview card can track the
 * active seek position without re-measuring.
 */
class ScrubBar(context: Context) : View(context) {
    var durationMs: Long = 0L
        set(value) {
            val v = value.coerceAtLeast(0L)
            if (field != v) { field = v; invalidate() }
        }

    var positionMs: Long = 0L
        set(value) {
            val v = value.coerceAtLeast(0L)
            if (field != v) { field = v; invalidate() }
        }

    var bufferedMs: Long = 0L
        set(value) {
            val v = value.coerceAtLeast(0L)
            if (field != v) { field = v; invalidate() }
        }

    /** Active scrub target while the user is seeking; negative when not scrubbing. */
    var scrubMs: Long = -1L
        set(value) {
            if (field != value) { field = value; invalidate() }
        }

    var activeColor: Int = Ui.ACCENT
        set(value) {
            if (field != value) { field = value; fillPaint.color = value; invalidate() }
        }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.TRACK }
    private val bufferPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.LIVE_BAR }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val rect = RectF()

    init {
        isFocusable = true
        isFocusableInTouchMode = false
        setOnFocusChangeListener { _, _ -> invalidate() }
    }

    /** Current visual fraction (0..1), preferring [scrubMs] while seeking. */
    fun fraction(): Float {
        if (durationMs <= 0L) return 0f
        val shown = if (scrubMs >= 0L) scrubMs else positionMs
        return (shown.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    /** Horizontal center of the playhead in this view's coordinate space. */
    fun headX(): Float {
        val pad = dp(10).toFloat()
        val span = (width - pad * 2f).coerceAtLeast(0f)
        return pad + span * fraction()
    }

    override fun onDraw(canvas: Canvas) {
        val pad = dp(10).toFloat()
        val span = (width - pad * 2f).coerceAtLeast(0f)
        if (span <= 0f) return

        val emphasized = isFocused || scrubMs >= 0L
        val barH = dp(if (emphasized) 6 else 4).toFloat()
        val cy = height / 2f
        val top = cy - barH / 2f
        val bottom = cy + barH / 2f
        val radius = barH / 2f

        // Background track
        rect.set(pad, top, pad + span, bottom)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        // Buffered share
        if (durationMs > 0L && bufferedMs > 0L) {
            val bufFrac = (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            rect.set(pad, top, pad + span * bufFrac, bottom)
            canvas.drawRoundRect(rect, radius, radius, bufferPaint)
        }

        // Active progress fill
        val head = pad + span * fraction()
        if (head > pad) {
            rect.set(pad, top, head, bottom)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }

        // Playhead dot
        val knobR = dp(if (emphasized) 8 else 5).toFloat()
        canvas.drawCircle(head, cy, knobR, knobPaint)
    }
}
