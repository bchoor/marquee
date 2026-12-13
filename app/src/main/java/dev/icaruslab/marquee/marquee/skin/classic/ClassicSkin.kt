// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.classic

import android.content.Context
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import dev.icaruslab.marquee.marquee.*
import dev.icaruslab.marquee.marquee.skin.CardLook
import dev.icaruslab.marquee.marquee.skin.CardRow
import dev.icaruslab.marquee.marquee.skin.Cards
import dev.icaruslab.marquee.marquee.skin.HeroPart
import dev.icaruslab.marquee.marquee.skin.Skin

/** Marquee's first look: a hero over rows of posters, and the title page with its sources beside the episodes */
object ClassicSkin : Skin {
    override val key = "classic"
    override val name = "Classic"

    override fun hero(act: AppCompatActivity, tmdbScore: Boolean): HeroPart = ClassicHero(act, tmdbScore)

    override fun cards(items: List<Item>, wide: Boolean, onFocus: (Item) -> Unit, onOpen: (Item) -> Unit,
                       compact: Boolean, below: Boolean, resume: Boolean, display: String, spotlight: Boolean): CardRow<*> =
        Cards(items, wide, onFocus, onOpen, compact = compact, below = below, resume = resume)

    override fun posterStep(compact: Boolean) = CardLook().step(compact)

    // the row's name sits 12 dp above its cards (6 here and 6 of the list's room for the focus)
    override fun rowHeading(ctx: Context) = ctx.label("", 16f, bold = true).apply { setPadding(ctx.dp(16), 0, 0, ctx.dp(6)) }

    override fun browse(act: PageActivity, line: PageLine?, hero: HeroPart, body: View, second: View?) = act.classicBrowse(line, hero, body, second)

    override val titlePage = TitleActivity::class.java
}
