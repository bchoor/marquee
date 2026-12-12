// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.modern

import dev.icaruslab.marquee.marquee.skin.Trim
import coil3.request.transformations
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
 * genres) and a three-line plot. No add-on or source tag. Every line keeps its height.
 */
class ModernHero(private val act: AppCompatActivity, tmdbScore: Boolean = false) : HeroPart {
    private val backdrop = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    override val art: FrameLayout = FrameLayout(act).apply {
        addView(backdrop, match())
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.BG, Ui.ART_FADE, Color.TRANSPARENT), floatArrayOf(0f, 0.30f, 0.62f)) }, match())
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BG, Ui.ART_FADE, Color.TRANSPARENT), floatArrayOf(0f, 0.22f, 0.55f)) }, match())
    }
    private val name = act.label("", 36f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; letterSpacing = -0.01f }
    // the logo takes its own picture's size (up to the box) and sits on the box's floor, so a wide, short logo leaves no gap above the meta line
    private val logo = ImageView(act).apply {
        scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true
        maxWidth = act.dp(LOGO_W); maxHeight = act.dp(LOGO_H); visibility = View.INVISIBLE
    }
    // an episode's line sits on the head's floor, under the logo, so the head keeps one height and a film shows no empty line
    private val episode = act.label("", 13f, Ui.ACCENT, bold = true).apply { letterSpacing = 0.06f; isAllCaps = true; maxLines = 1 }
    private val meta = MetaLine(act, 14f, fullLanguage = true)
    private val plot = act.label("", 15f, lines = 3, reserve = true).apply { setLineSpacing(0f, 1.15f) }

    override val view: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val head = FrameLayout(act)
        head.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        head.addView(logo, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        head.addView(episode, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        addView(head, LinearLayout.LayoutParams(act.dp(WORDS_W), act.dp(LOGO_H + EP_H)))
        addView(meta.view, LinearLayout.LayoutParams(act.dp(WORDS_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(6) })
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
        lift(0)
        meta.set(emptyList())
        plot.text = ""
        backdrop.setImageDrawable(null)
    }

    override fun show(item: Item) = facts.show(item)

    private fun paint(f: HeroFacts.Facts) {
        if (f.key != painted) {
            painted = f.key
            name.text = f.name
            // a title with a logo: the name waits a moment for it, so the head never shows the name and then swaps it
            // for the logo; the name shows if the logo fails or is slow
            name.visibility = if (f.logo.isEmpty()) View.VISIBLE else View.INVISIBLE
            logo.visibility = View.INVISIBLE
            if (f.logo.isNotEmpty()) {
                val key = f.key
                logo.load(f.logo) {
                    transformations(Trim)
                    listener(onSuccess = { _, _ -> if (painted == key) { logo.visibility = View.VISIBLE; name.visibility = View.INVISIBLE } },
                        onError = { _, _ -> if (painted == key) name.visibility = View.VISIBLE })
                }
                name.postDelayed({ if (painted == key && logo.visibility != View.VISIBLE) name.visibility = View.VISIBLE }, LOGO_WAIT_MS)
            }
            if (f.backdrop.isEmpty()) backdrop.setImageDrawable(null) else backdrop.load(f.backdrop)
        }
        // the episode has its own line here, so it is not repeated at the head of the meta line
        episode.text = f.episode
        lift(if (f.episode.isEmpty()) 0 else act.dp(EP_H))
        meta.set(if (f.episode.isNotEmpty()) f.parts.drop(1) else f.parts, lead = f.lead, genres = f.genres, language = f.language)
        plot.text = f.plot
    }

    /** The logo and the name stand on the episode line when there is one, else on the head's floor */
    private fun lift(by: Int) {
        for (v in listOf(logo, name)) (v.layoutParams as FrameLayout.LayoutParams).let { if (it.bottomMargin != by) { it.bottomMargin = by; v.layoutParams = it } }
    }

    companion object {
        const val WORDS_W = 520
        /** How long the name waits for the logo before it shows instead */
        const val LOGO_WAIT_MS = 1200L
        const val LOGO_W = 300
        const val LOGO_H = 84
        /** The episode line's room under the logo */
        const val EP_H = 22
    }
}
