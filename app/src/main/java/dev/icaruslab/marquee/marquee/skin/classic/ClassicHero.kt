// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.classic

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
 * The hero on every browse page (Home, Search, Discover): the focused title's art top right, fading
 * into the page, and on the left its logo (or name), one meta line, a two-line plot and who is in
 * it. Every line keeps its height, so the rows under it never move.
 */
class ClassicHero(private val act: AppCompatActivity, private val tmdbScore: Boolean = false) : HeroPart {
    private val backdrop = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    /** The art, for the frame's top right corner */
    override val art: FrameLayout = FrameLayout(act).apply {
        addView(backdrop, match())
        // the mock-up's fades: navy at the left edge to clear by 55%, and navy at the bottom to clear by 45%
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.BG, Ui.ART_FADE, Color.TRANSPARENT), floatArrayOf(0f, 0.22f, 0.55f)) }, match())
        addView(View(act).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BG, Color.TRANSPARENT), floatArrayOf(0f, 0.45f)) }, match())
    }
    private val name = act.label("", 34f, bold = true).apply { letterSpacing = 0.18f; isAllCaps = true }
    private val logo = ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_START; visibility = View.INVISIBLE }
    private val meta = MetaLine(act)
    private val plot = act.label("", 14f, lines = 2, reserve = true).apply { setLineSpacing(0f, 1.15f) }
    /** Who's in it, where the key hints were (Bikram, 2026-12-06: the keys are intuitive, the line is precious) */
    private val people = act.label("", 12f, Ui.MUTED, lines = 1, reserve = true)

    override val view: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val head = FrameLayout(act)
        head.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        head.addView(logo, FrameLayout.LayoutParams(act.dp(230), act.dp(64), Gravity.BOTTOM or Gravity.START))
        addView(head, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), act.dp(64)))
        addView(meta.view, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(6) })
        addView(plot, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(6) })
        addView(people, LinearLayout.LayoutParams(act.dp(Ui.HERO_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(7) })
    }

    private val facts = HeroFacts(act, tmdbScore, ::paint)
    /** The title painted now, so its logo and art load once */
    private var painted = ""

    override fun clear(hint: String) {
        facts.clear()
        painted = ""
        name.text = hint
        logo.visibility = View.INVISIBLE
        name.visibility = View.VISIBLE
        meta.set(emptyList())
        plot.text = ""
        people.text = ""
        backdrop.setImageDrawable(null)
    }

    /** What the card knows shows at once; runtime, rating and plot come from its details after a short rest */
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
        meta.set(f.parts, lead = f.lead, genres = f.genres, language = f.language)
        plot.text = f.plot
        people.text = f.people
    }
}
