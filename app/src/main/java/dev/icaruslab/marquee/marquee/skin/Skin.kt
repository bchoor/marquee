// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.app.Activity
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import dev.icaruslab.marquee.marquee.Item
import dev.icaruslab.marquee.marquee.PageActivity
import dev.icaruslab.marquee.marquee.PageLine
import dev.icaruslab.marquee.marquee.Prefs
import dev.icaruslab.marquee.marquee.skin.classic.ClassicSkin

/**
 * A skin: how the browse pages (Home, Shows, Movies, Collections, My List, an extension's page, Discover, a person)
 * and the title page look. Every skin shows the same data: the app reads and parses it off the main thread and
 * hands finished [Item]s and rows over; a skin only builds and paints views. See skin/README.md.
 *
 * Skins live in their own folder (skin/<key>/), one file per part, and are listed in [Skins.all].
 */
interface Skin {
    /** Its name in code and in the emulator checks ("classic") */
    val key: String
    /** Shown in Settings ("Classic") */
    val name: String

    /** The top of a browse page: the focused title's art, name, meta line and plot */
    fun hero(act: AppCompatActivity, tmdbScore: Boolean = false): HeroPart

    /**
     * One row's cards. [wide]: landscape cards; [compact]: Home's smaller cards; [below]: name and date under the
     * picture (Sports); [resume]: a Continue watching card (episode, time left, progress); [display]: the look
     * the source asked for ("ranked", "tiles", or "" for the cards' own shape). A skin may draw it or ignore it.
     */
    fun cards(items: List<Item>, wide: Boolean, onFocus: (Item) -> Unit, onOpen: (Item) -> Unit,
              compact: Boolean, below: Boolean, resume: Boolean, display: String = "",
              /** The remote's poster opens into a Spotlight card (a skin without one ignores it) */
              spotlight: Boolean = false): CardRow<*>

    /** How far one poster advances a row in dp (its width and the gap): how many fit across a grid */
    fun posterStep(compact: Boolean): Int

    /** A row's name over its cards ("Continue watching  20") */
    fun rowHeading(ctx: Context): android.widget.TextView

    /** A browse page: the hero, an optional page line and second line, and the rows (or grid) under them */
    fun browse(act: PageActivity, line: PageLine?, hero: HeroPart, body: View, second: View? = null): FrameLayout

    /** The page a title opens on (a show, a film, a collection) */
    val titlePage: Class<out Activity>

    /** How the top of that page looks (see [TitleLook]); Classic's unless the skin says otherwise */
    val title: TitleLook get() = TitleLook()

    /** How Search looks (see [SearchLook]); Classic's unless the skin says otherwise */
    val search: SearchLook get() = SearchLook()

    /** Discover's filters as removable tokens under the page line, with an "+ Add filter" pill (see skin/modern/ModernDiscover.kt); Classic keeps its summary pill */
    val filterTokens: Boolean get() = false

    /** Sports as the episodes drawer (tabs, sports on the left, game cards, sources sliding in) instead of Home's two panels; see SportsActivity */
    val sportsDrawer: Boolean get() = false
}

/** The top of a browse page. Every line keeps its height, so the rows under it never move. */
interface HeroPart {
    /** The words: name or logo, meta line, plot, people */
    val view: View
    /** The art, which the skin's [Skin.browse] places */
    val art: View
    /** The focused title. What the card knows shows at once; details follow when read (never on the main thread). */
    fun show(item: Item)
    /** Nothing focused: [hint] where the name goes ("Searching…") */
    fun clear(hint: String = "")
}

/**
 * A row of cards. Rows share one recycled pool, so a skin's view types must not clash between its card kinds.
 * [set] changes the cards through swapIn (Ui.kt): only a card whose item changed is drawn again.
 */
abstract class CardRow<VH : RecyclerView.ViewHolder> : RecyclerView.Adapter<VH>() {
    abstract val wide: Boolean
    abstract val below: Boolean
    abstract val resume: Boolean
    /** The look the source asked for, as drawn ("" when the skin draws the cards' own shape) */
    abstract val display: String
    abstract fun set(list: List<Item>)
}

/** The skins, and the one in use */
object Skins {
    val classic: Skin = ClassicSkin
    val modern: Skin = dev.icaruslab.marquee.marquee.skin.modern.ModernSkin
    val all: List<Skin> = listOf(classic, modern)

    /** Modern, until another is picked in Settings (Classic stays there as the fallback) */
    val DEFAULT = all.indexOf(modern)

    /** The skin picked in Settings, else [DEFAULT]. Settings keeps its place in [all]: only ever add to the end. */
    val current: Skin get() = all.getOrNull(Prefs.choice(KEY, DEFAULT)) ?: modern

    /** Picks the skin with this [Skin.key] (the emulator checks' "testSkin") */
    fun pick(key: String) { all.indexOfFirst { it.key == key }.takeIf { it >= 0 }?.let { Prefs.setChoice(KEY, it) } }

    const val KEY = "skin"
}
