// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.modern

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import dev.icaruslab.marquee.marquee.*
import dev.icaruslab.marquee.marquee.skin.TitlePart
import dev.icaruslab.marquee.marquee.skin.CardLook
import dev.icaruslab.marquee.marquee.skin.CardRow
import dev.icaruslab.marquee.marquee.skin.Cards
import dev.icaruslab.marquee.marquee.skin.HeroPart
import dev.icaruslab.marquee.marquee.skin.Skin
import dev.icaruslab.marquee.marquee.skin.TitleLook

/**
 * The lean-back look (code name Matinee, the maintainer 2026-12-12): a large hero with the art across the right of the
 * screen, bigger cards with rounder corners, the name under every poster and its year and score on the focused
 * one only, and the title's logo on a Continue watching picture.
 */
object ModernSkin : Skin {
    override val key = "modern"
    override val name = "Modern"

    private val look = CardLook(poster = 116 to 174, posterCompact = 110 to 165, wide = 240 to 135, wideCompact = 224 to 126,
        radius = 12, gap = 16, logoOnArt = true)

    override fun hero(act: AppCompatActivity, tmdbScore: Boolean): HeroPart = ModernHero(act, tmdbScore)

    override fun cards(items: List<Item>, wide: Boolean, onFocus: (Item) -> Unit, onOpen: (Item) -> Unit,
                       compact: Boolean, below: Boolean, resume: Boolean, display: String, spotlight: Boolean): CardRow<*> =
        // the blocks the source can ask for: ranked (numbers beside posters) and tiles (wide name tiles)
        Cards(items, wide || display == "tiles", onFocus, onOpen, compact = compact, below = below, resume = resume, look = look,
            display = display.takeIf { !resume && !below }.orEmpty(), spotlight = spotlight && !wide && !resume && !below && display.isEmpty())

    override fun posterStep(compact: Boolean) = look.step(compact)

    override fun rowHeading(ctx: Context) = ctx.label("", 18f, bold = true).apply { setPadding(ctx.dp(16), 0, 0, ctx.dp(8)) }

    /** The art across the top right (ART_W x ART_H), the hero's words from the content edge, the rows under them */
    override fun browse(act: PageActivity, line: PageLine?, hero: HeroPart, body: View, second: View?): FrameLayout = FrameLayout(act).apply {
        addView(hero.art, FrameLayout.LayoutParams(act.dp(ART_W), act.dp(ART_H), Gravity.TOP or Gravity.END))
        val column = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        if (line != null) column.addView(line.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, act.dp(Ui.LINE_H)).apply {
            topMargin = act.dp(Ui.LINE_TOP); marginStart = act.dp(Ui.EDGE); marginEnd = act.dp(Ui.LINE_END)
        })
        if (second != null) column.addView(second, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, act.dp(Ui.SECOND_H)).apply {
            topMargin = act.dp(Ui.SECOND_TOP - Ui.LINE_TOP - Ui.LINE_H); marginStart = act.dp(Ui.EDGE); marginEnd = act.dp(Ui.LINE_END)
        })
        column.addView(hero.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = act.dp(if (line == null) HERO_TOP else 12); marginStart = act.dp(Ui.EDGE)
        })
        column.addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = act.dp(8); marginStart = act.dp(Ui.RAIL) })
        addView(column, match())
    }

    override val titlePage = TitleActivity::class.java

    override val filterTokens = true

    override val sportsDrawer = true

    // the page's own picture is the hero: no poster box, a large logo or name, the language spelled out
    override val title = TitleLook(poster = false, movieBanner = false, nameSp = 38f, episodeNameSp = 30f,
        logoW = 380, logoH = 92, logoHSmall = 64, metaSp = 14f, fullLanguage = true,
        plotSp = 14f, plotLines = 3, plotW = 0, matinee = true,
        rows = listOf(listOf(TitlePart.BUTTONS), listOf(TitlePart.PLAY), listOf(TitlePart.TABS), listOf(TitlePart.SEASONS, TitlePart.LIST, TitlePart.SOURCES)),
        collNameSp = 34f, collMetaSp = 14f, collDescSp = 14f, collDescLines = 3)

    // Search: the letter keyboard and suggestions on the left while you type, tabs on the page line
    override val search = dev.icaruslab.marquee.marquee.skin.SearchLook(matinee = true)

    private const val ART_W = 720
    private const val ART_H = 400
    private const val HERO_TOP = 30
}
