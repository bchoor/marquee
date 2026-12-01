package com.bchoor.marquee.player

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * Picture framing modes for TV playback. [AUTO] samples the live video surface via [PixelCopy]
 * (API 26+) to measure baked-in letterbox or pillarbox bars and scales them off-screen cleanly.
 */
@OptIn(UnstableApi::class)
class FrameCrop(private val playerView: PlayerView) {
    enum class Mode(val label: String) {
        FIT("Fit"),
        FILL("Crop"),
        STRETCH("Stretch"),
        AUTO("Auto crop"),
    }

    var mode: Mode = Mode.FIT
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var measuredScale = 1f
    private var pendingCheck: Runnable? = null

    fun setMode(next: Mode) {
        mode = next
        cancelAuto()
        resetScale()
        when (next) {
            Mode.FIT -> playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            Mode.FILL -> playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            Mode.STRETCH -> playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            Mode.AUTO -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                scheduleAutoCheck(350L)
            }
        }
    }

    fun onVideoPlaying() {
        if (mode == Mode.AUTO && measuredScale <= 1.01f) scheduleAutoCheck(600L)
    }

    fun release() {
        cancelAuto()
        resetScale()
    }

    private fun cancelAuto() {
        pendingCheck?.let { handler.removeCallbacks(it) }
        pendingCheck = null
    }

    private fun resetScale() {
        measuredScale = 1f
        videoSurface()?.apply { scaleX = 1f; scaleY = 1f }
    }

    private fun videoSurface(): View? = playerView.videoSurfaceView

    private fun scheduleAutoCheck(delayMs: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        cancelAuto()
        val task = Runnable { sampleBars() }
        pendingCheck = task
        handler.postDelayed(task, delayMs)
    }

    private fun sampleBars() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || mode != Mode.AUTO) return
        val surface = videoSurface() as? SurfaceView ?: return
        if (!surface.holder.surface.isValid || surface.width <= 0 || surface.height <= 0) return

        val bmp = Bitmap.createBitmap(SAMPLE_W, SAMPLE_H, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(surface, bmp, { result ->
                if (result == PixelCopy.SUCCESS && mode == Mode.AUTO) {
                    val scale = computeCropScale(bmp)
                    if (scale > 1.02f) {
                        measuredScale = scale
                        surface.scaleX = scale
                        surface.scaleY = scale
                    }
                }
                bmp.recycle()
            }, handler)
        } catch (_: Throwable) {
            bmp.recycle()
        }
    }

    private fun computeCropScale(bmp: Bitmap): Float {
        val w = bmp.width
        val h = bmp.height

        fun rowDark(y: Int): Boolean {
            var bright = 0
            for (x in 2 until w - 2) {
                val c = bmp.getPixel(x, y)
                val lum = (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10
                if (lum > DARK_LUMA) bright++
            }
            return bright < 3
        }

        fun colDark(x: Int): Boolean {
            var bright = 0
            for (y in 2 until h - 2) {
                val c = bmp.getPixel(x, y)
                val lum = (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10
                if (lum > DARK_LUMA) bright++
            }
            return bright < 3
        }

        var top = 0
        while (top < h / 3 && rowDark(top)) top++
        var bottom = h - 1
        while (bottom > (h * 2) / 3 && rowDark(bottom)) bottom--

        var left = 0
        while (left < w / 3 && colDark(left)) left++
        var right = w - 1
        while (right > (w * 2) / 3 && colDark(right)) right--

        // Skip nearly black frames (fade-in / scene cut) so we never over-zoom on dark shots
        val activeH = bottom - top + 1
        val activeW = right - left + 1
        if (activeH < h / 2 || activeW < w / 2) return 1f

        val vScale = if (top >= 2 && (h - 1 - bottom) >= 2) h.toFloat() / activeH.toFloat() else 1f
        val hScale = if (left >= 2 && (w - 1 - right) >= 2) w.toFloat() / activeW.toFloat() else 1f
        return maxOf(vScale, hScale).coerceIn(1f, MAX_SCALE)
    }

    private companion object {
        const val SAMPLE_W = 96
        const val SAMPLE_H = 54
        const val DARK_LUMA = 22
        const val MAX_SCALE = 1.45f
    }
}
