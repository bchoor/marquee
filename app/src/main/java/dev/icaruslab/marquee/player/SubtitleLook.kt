package dev.icaruslab.marquee.player

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import org.json.JSONObject

/** How subtitle lines look and where they sit: Stremio's style when the page sends one, Marquee's own otherwise. */
@OptIn(UnstableApi::class)
object SubtitleLook {

    /** What the page sent as "subtitleStyle", ready for the subtitle view */
    class Stremio(val caption: CaptionStyleCompat, val sizeFraction: Float, val lift: Float)

    /** The subtitle file's kind, from the end of its address (SRT when nothing says otherwise) */
    fun mimeOf(url: String): String {
        val name = Uri.parse(url).lastPathSegment.orEmpty().lowercase()
        val ext = name.substringAfterLast('.', "")
        return when (ext) {
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml", "dfxp" -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    /** Marquee's look: white words with a soft shadow, or on a dark box (Settings → Subtitles) */
    fun ours(box: Boolean): CaptionStyleCompat = CaptionStyleCompat(
        Color.WHITE,
        if (box) BOX else Color.TRANSPARENT,
        Color.TRANSPARENT,
        if (box) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
        SHADOW,
        Typeface.create("sans-serif-medium", Typeface.NORMAL),
    )

    /** Stremio's subtitle settings: colours as #RRGGBB or #RRGGBBAA, opacity and size in %, offset in % from the bottom */
    fun stremio(style: JSONObject): Stremio {
        val alpha = (style.optDouble("opacity", 100.0) / 100).coerceIn(0.0, 1.0)
        val words = hex(style.optString("text"), Color.WHITE).let { Color.argb((Color.alpha(it) * alpha).toInt(), Color.red(it), Color.green(it), Color.blue(it)) }
        val edge = hex(style.optString("outline"), Color.BLACK)
        val caption = CaptionStyleCompat(
            words,
            hex(style.optString("background"), Color.TRANSPARENT),
            Color.TRANSPARENT,
            if (Color.alpha(edge) == 0) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            edge,
            if (style.optBoolean("bold")) Typeface.DEFAULT_BOLD else Typeface.DEFAULT,
        )
        val scale = style.optDouble("size", 100.0).coerceIn(50.0, 300.0) / 100
        val lift = style.optDouble("offset", 5.0).coerceIn(0.0, 40.0) / 100
        return Stremio(caption, (SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale).toFloat(), lift.toFloat())
    }

    /** Puts Stremio's size and offset on the view; the file's own colours and sizes are ignored */
    fun apply(view: SubtitleView, look: Stremio) {
        view.setApplyEmbeddedStyles(false)
        view.setApplyEmbeddedFontSizes(false)
        view.setFractionalTextSize(look.sizeFraction)
        view.setBottomPaddingFraction(0f)
        view.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            val want = ((bottom - top) * look.lift).toInt()
            if (v.paddingBottom != want) v.post { v.setPadding(0, 0, 0, want) }
        }
    }

    /**
     * Media3 keeps the lines inside the picture's frame, so a zoom or Fill took them off screen with it. Here they move
     * to the player's overlay and follow the visible part of the picture: as wide as it, down to the screen's bottom
     * (into a film's black bar). They're re-laid out only when the frame's visible box changes.
     */
    fun keepOnScreen(playerView: PlayerView) {
        val lines = playerView.subtitleView ?: return
        val layer = playerView.overlayFrameLayout ?: return
        val picture = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        if (lines.parent !== layer) {
            (lines.parent as? ViewGroup)?.removeView(lines)
            layer.addView(lines, FrameLayout.LayoutParams(0, 0))
        }
        var box = Rect()
        playerView.viewTreeObserver.addOnPreDrawListener {
            val visible = visibleBox(picture, playerView.width, playerView.height)
            if (visible.isEmpty || visible == box) return@addOnPreDrawListener true
            box = visible
            val lp = lines.layoutParams as FrameLayout.LayoutParams
            lp.width = visible.width(); lp.height = playerView.height; lp.leftMargin = visible.left; lp.topMargin = 0
            lines.layoutParams = lp
            false // the new size shows on the next frame
        }
    }

    /** The frame after its scale (about its centre) and move, cut to the player's bounds */
    private fun visibleBox(frame: View, width: Int, height: Int): Rect {
        val halfW = frame.width * frame.scaleX / 2f
        val halfH = frame.height * frame.scaleY / 2f
        val midX = frame.left + frame.translationX + frame.width / 2f
        val midY = frame.top + frame.translationY + frame.height / 2f
        return Rect((midX - halfW).toInt().coerceAtLeast(0), (midY - halfH).toInt().coerceAtLeast(0),
            (midX + halfW).toInt().coerceAtMost(width), (midY + halfH).toInt().coerceAtMost(height))
    }

    /** #RRGGBB, or #RRGGBBAA with the alpha last (Stremio's order) */
    private fun hex(text: String, otherwise: Int): Int {
        val digits = text.trim().removePrefix("#")
        val n = digits.toLongOrNull(16) ?: return otherwise
        return when (digits.length) {
            6 -> (n or 0xFF000000).toInt()
            8 -> (((n and 0xFF) shl 24) or (n shr 8)).toInt()
            else -> otherwise
        }
    }

    private const val BOX = 0xB3000000.toInt()
    private const val SHADOW = 0xE6000000.toInt()
}
