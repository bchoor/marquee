// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator

/**
 * A small turning arc, for a word whose answer is still coming (a Search tab while its sources search). Set it as a
 * TextView's end drawable and call start(); it draws in [color] and stops when stop() is called or it is replaced.
 */
class Spinner(private val sizePx: Int, color: Int) : Drawable(), Animatable {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = sizePx / 7f; strokeCap = Paint.Cap.ROUND; this.color = color }
    private val box = RectF()
    private var turn = 0f
    private val spin = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 900; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { turn = it.animatedValue as Float; invalidateSelf() }
    }

    init { setBounds(0, 0, sizePx, sizePx) }

    override fun draw(canvas: Canvas) {
        val inset = paint.strokeWidth / 2
        box.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        canvas.drawArc(box, turn, 270f, false, paint)
    }
    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun start() { if (!spin.isStarted) spin.start() }
    override fun stop() { spin.cancel() }
    override fun isRunning() = spin.isRunning
}
