package dev.icaruslab.marquee.player

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

/**
 * Zoom for the picture: a fixed amount ("1.1", "1.25", …), "off", or "auto", which looks at a frame for black bars
 * burnt into the video (a 2.39:1 film inside a 16:9 file) and zooms just enough to fill the screen, at most 2x.
 */
@OptIn(UnstableApi::class)
class Framing(private val playerView: PlayerView) {
    /** "off", a zoom amount such as "1.25", or "auto" */
    var mode = "off"
        private set
    private val main = Handler(Looper.getMainLooper())

    /** Reading a frame back needs Android 8 and a SurfaceView */
    val canMeasure get() = playerView.videoSurfaceView is SurfaceView && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    private val content: View get() = playerView.findViewById(androidx.media3.ui.R.id.exo_content_frame)

    fun set(value: String) {
        mode = value
        // debug builds: the zoom picked, for the emulator checks (PR 355 C6)
        if (dev.icaruslab.marquee.marquee.LogFile.debugLogging) timber.log.Timber.tag("MarqueeFraming").d("zoom $value")
        main.removeCallbacksAndMessages(null)
        scale(value.toFloatOrNull() ?: 1f)
        if (value == "auto") look(tries = 8)
    }

    fun release() = main.removeCallbacksAndMessages(null)

    private fun scale(by: Float) {
        content.animate().scaleX(by).scaleY(by).translationX(0f).translationY(0f).setDuration(220).start()
    }

    /** Copies a small frame and measures its bars; a dark or missing frame tries again 2 s later */
    private fun look(tries: Int) {
        if (mode != "auto" || tries <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val surface = playerView.videoSurfaceView as? SurfaceView ?: return
        val shot = Bitmap.createBitmap(SAMPLE_W, SAMPLE_H, Bitmap.Config.ARGB_8888)
        val again = Runnable { look(tries - 1) }
        try {
            PixelCopy.request(surface, shot, { result ->
                val bars = if (result == PixelCopy.SUCCESS) barsOf(shot) else null
                shot.recycle()
                if (bars == null) main.postDelayed(again, 2000) else fill(bars.first, bars.second)
            }, main)
        } catch (_: IllegalArgumentException) {
            shot.recycle()
            main.postDelayed(again, 2000)
        }
    }

    /**
     * The share of the frame that is black above/below and left/right: the first and last lines with enough lit
     * pixels, taken symmetrically (an uneven edge is the scene, not bars). Null when too little of the frame is lit.
     */
    private fun barsOf(b: Bitmap): Pair<Float, Float>? {
        val w = b.width; val h = b.height
        val px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        fun lit(p: Int) = (p shr 16 and 0xFF) > DARK || (p shr 8 and 0xFF) > DARK || (p and 0xFF) > DARK
        val rowsLit = BooleanArray(h) { y -> (0 until w).count { x -> lit(px[y * w + x]) } > w / 16 }
        val colsLit = BooleanArray(w) { x -> (0 until h).count { y -> lit(px[y * w + x]) } > h / 16 }
        if (rowsLit.count { it } < h / 4 || colsLit.count { it } < w / 4) return null
        val top = rowsLit.indexOfFirst { it }; val bottom = h - 1 - rowsLit.indexOfLast { it }
        val left = colsLit.indexOfFirst { it }; val right = w - 1 - colsLit.indexOfLast { it }
        return minOf(top, bottom).toFloat() / h to minOf(left, right).toFloat() / w
    }

    private fun fill(vertical: Float, sideways: Float) {
        val frame = content
        if (frame.width == 0 || frame.height == 0) return
        val shownW = frame.width * (1 - 2 * sideways)
        val shownH = frame.height * (1 - 2 * vertical)
        scale(minOf(playerView.width / shownW, playerView.height / shownH).coerceIn(1f, 2f))
    }

    private companion object {
        const val SAMPLE_W = 96
        const val SAMPLE_H = 54
        const val DARK = 28
    }
}
