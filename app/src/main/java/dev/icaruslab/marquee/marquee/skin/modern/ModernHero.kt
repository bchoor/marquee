// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.modern

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import coil3.load
import dev.icaruslab.marquee.marquee.*
import dev.icaruslab.marquee.marquee.skin.HeroFacts
import dev.icaruslab.marquee.marquee.skin.HeroPart

/**
 * Modern's hero: large art on the right that fades into the page, and on the left the logo (or the name, large),
 * the episode in the accent colour when the card is an episode, one meta line (score, the language spelled out,
 * genres) and a three-line plot. No add-on or source tag (Bikram, 2026-12-12). Every line keeps its height.
 */
class ModernHero(private val act: AppCompatActivity, tmdbScore: Boolean = false) : HeroPart {
    private val backdrop = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    override val art: FrameLayout = FrameLayout(act).apply {
        addView(backdrop, match())
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.BG, Ui.ART_FADE, Color.TRANSPARENT), floatArrayOf(0f, 0.30f, 0.62f)) }, match())
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BG, Ui.ART_FADE, Color.TRANSPARENT), floatArrayOf(0f, 0.22f, 0.55f)) }, match())
    }
    private val name = act.label("", 36f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; letterSpacing = -0.01f }
    private val logo = ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_START; visibility = View.INVISIBLE }
    private val episode = act.label("", 13f, Ui.ACCENT, bold = true, reserve = true).apply { letterSpacing = 0.06f; isAllCaps = true }
    private val meta = MetaLine(act, 14f, fullLanguage = true)
    private val plot = act.label("", 15f, lines = 3, reserve = true).apply { setLineSpacing(0f, 1.15f) }

    override val view: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val head = FrameLayout(act)
        head.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        head.addView(logo, FrameLayout.LayoutParams(act.dp(LOGO_W), act.dp(LOGO_H), Gravity.BOTTOM or Gravity.START))
        addView(head, LinearLayout.LayoutParams(act.dp(WORDS_W), act.dp(LOGO_H)))
        addView(episode, LinearLayout.LayoutParams(act.dp(WORDS_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(10) })
        addView(meta.view, LinearLayout.LayoutParams(act.dp(WORDS_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(4) })
        addView(plot, LinearLayout.LayoutParams(act.dp(WORDS_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(8) })
    }

    private val facts = HeroFacts(act, tmdbScore, ::paint)
    private var painted = ""

    override fun clear(hint: String) {
        facts.clear()
        painted = ""
        name.text = hint
        name.visibility = View.VISIBLE
        logo.visibility = View.INVISIBLE
        episode.text = ""
        meta.set(emptyList())
        plot.text = ""
        backdrop.setImageDrawable(null)
    }

    override fun show(item: Item) = facts.show(item)

    private fun paint(f: HeroFacts.Facts) {
        if (f.key != painted) {
            painted = f.key
            name.text = f.name
            name.visibility = View.VISIBLE
            logo.visibility = View.INVISIBLE
            if (f.logo.isNotEmpty()) logo.load(f.logo) {
                listener(onSuccess = { _, _ -> if (painted == f.key) { logo.visibility = View.VISIBLE; name.visibility = View.INVISIBLE } })
            }
            if (f.backdrop.isEmpty()) backdrop.setImageDrawable(null) else backdrop.load(f.backdrop)
        }
        // the episode has its own line here, so it is not repeated at the head of the meta line
        episode.text = f.episode
        meta.set(if (f.episode.isNotEmpty()) f.parts.drop(1) else f.parts, lead = f.lead, genres = f.genres, language = f.language)
        plot.text = f.plot
    }

    companion object {
        const val WORDS_W = 520
        const val LOGO_W = 300
        const val LOGO_H = 84
    }
}
