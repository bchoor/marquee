package dev.icaruslab.marquee.marquee.skin

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation

/**
 * A logo's clear margins cut away (off the main thread, in the image loader), so the drawn letters, not the
 * picture's empty canvas, decide how much room the logo takes. A picture with no clear pixels comes back as it was.
 */
object Trim : Transformation() {
    override val cacheKey = "trim-clear"
    private const val SEEN = 24

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val w = input.width; val h = input.height
        if (w < 2 || h < 2 || !input.hasAlpha()) return input
        val px = IntArray(w * h)
        input.getPixels(px, 0, w, 0, 0, w, h)
        fun rowSeen(y: Int): Boolean { val o = y * w; for (x in 0 until w) if (px[o + x] ushr 24 > SEEN) return true; return false }
        fun colSeen(x: Int, top: Int, bottom: Int): Boolean { for (y in top..bottom) if (px[y * w + x] ushr 24 > SEEN) return true; return false }
        var top = 0; while (top < h && !rowSeen(top)) top++
        if (top == h) return input
        var bottom = h - 1; while (bottom > top && !rowSeen(bottom)) bottom--
        var left = 0; while (left < w - 1 && !colSeen(left, top, bottom)) left++
        var right = w - 1; while (right > left && !colSeen(right, top, bottom)) right--
        if (top == 0 && left == 0 && bottom == h - 1 && right == w - 1) return input
        return Bitmap.createBitmap(input, left, top, right - left + 1, bottom - top + 1)
    }
}
