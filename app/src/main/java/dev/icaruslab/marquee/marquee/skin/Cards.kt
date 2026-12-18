// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import dev.icaruslab.marquee.marquee.*
import timber.log.Timber

/** An episode label on a card ("S2 E7") */
private val EPISODE = Regex("""S\d+ E\d+""")

/**
 * How a skin's cards look: sizes in dp (posters and wide cards, Home's [compact] ones too), the corner, and three
 * switch. [logoOnArt]: a Continue watching card shows the title's logo on its picture. A poster shows the year and score under
 * the picture; its name is on the page's hero when the card is under the remote.
 */
data class CardLook(val poster: Pair<Int, Int> = 112 to 168, val posterCompact: Pair<Int, Int> = 100 to 150,
                    val wide: Pair<Int, Int> = 200 to 112, val wideCompact: Pair<Int, Int> = 176 to 99,
                    val radius: Int = 8, val gap: Int = 12,
                    val logoOnArt: Boolean = false) {
    /** How far one poster advances a row: its width and the gap */
    fun step(compact: Boolean) = (if (compact) posterCompact else poster).first + gap
}

/**
 * One row of cards (posters, or wide pictures with progress for Continue watching): the behaviour every skin shares
 * (keys, placeholders, Live TV channels, Sports, thumbs, IN THEATERS), drawn in the skin's [CardLook].
 */
class Cards(items: List<Item>, override val wide: Boolean, private val onFocus: (Item) -> Unit, private val onOpen: (Item) -> Unit,
                   /** Home's rows use smaller cards, so the first two rows show whole, year and rating included */
                   private val compact: Boolean = false,
                   /** Sports: the name and date go under the picture, never over its art */
                   override val below: Boolean = false,
                   /**
                    * Continue watching: the words under the picture, the bar inside the focus
                    * ring, the episode's name on the focused card, and no grow on focus (a grown card clips at the screen edge)
                    */
                   override val resume: Boolean = false,
                   private val look: CardLook = CardLook(),
                   /**
                    * The look the source asked for (docs/design.md): "ranked", a big number beside each poster, in the
                    * order given; "tiles", wide tiles with the name large on the art. "" for the cards' own shape.
                    */
                   override val display: String = "",
                   /** The remote's poster opens into a [Spotlight] card (size Row) beside its picture: Modern's Search */
                   private val spotlight: Boolean = false) :
    CardRow<Cards.Holder>() {
    private val ranked = display == "ranked" && !wide
    private val tiles = display == "tiles" && wide
    private var items: List<Item> = items
    /** The name and its line go under the picture: Sports and Continue watching */
    private val under = below || resume

    /** The row's cards changed: only the cards whose content changed are drawn again ([swapIn]) */
    override fun set(list: List<Item>) {
        val before = items
        items = list
        swapIn(before, list, Item::id) { a, b -> a == b }
    }

    class Holder(view: View, val card: FrameLayout, val image: ImageView, val title: android.widget.TextView, val sub: android.widget.TextView?, val bar: View?,
                 val year: android.widget.TextView?, val rating: android.widget.TextView?, val theaters: View? = null,
                 /** [CardLook.logoOnArt]: the logo on a Continue watching picture */
                 val logo: ImageView? = null, val info: View? = null,
                 /** Ranked rows: the card's place, beside it */
                 val rank: android.widget.TextView? = null,
                 /** [spotlight] rows: the words shown beside the picture while the card is open */
                 val spot: Spotlight? = null) : RecyclerView.ViewHolder(view) {
        /** A placeholder card's slow pulse, stopped when the holder shows a title again */
        var pulse: android.animation.ObjectAnimator? = null
    }

    override fun getItemCount() = items.size

    /**
     * A thumb set or cleared anywhere (Hold OK menu, title page, Trakt) redraws only the cards of those titles.
     * `this.items`: a bare `items` here is the constructor's list (the row's first, placeholder cards), never the row's current one
     */
    private val thumbWatch: (Set<String>) -> Unit = { ids ->
        this.items.forEachIndexed { i, it -> if (it.id.substringBefore(':') in ids) notifyItemChanged(i) }
    }
    override fun onAttachedToRecyclerView(rv: RecyclerView) { Trakt.thumbWatchers.add(thumbWatch) }
    override fun onDetachedFromRecyclerView(rv: RecyclerView) { Trakt.thumbWatchers.remove(thumbWatch) }

    // Sports cards (name under the picture) are their own type: rows share one pool, and a recycled wide card would bring its words on the picture
    override fun getItemViewType(position: Int) = if (tiles) 5 else if (ranked) 4 else if (wide) (if (resume) 3 else if (below) 2 else 1) else if (spotlight) 6 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val size = if (wide) (if (compact) look.wideCompact else look.wide) else (if (compact) look.posterCompact else look.poster)
        val w = ctx.dp(size.first)
        val h = ctx.dp(size.second)
        val card = FrameLayout(ctx).apply {
            layoutParams = if (wide && !under) RecyclerView.LayoutParams(w, h).apply { marginEnd = ctx.dp(look.gap) } else LinearLayout.LayoutParams(w, h)
            // the one focus card: ring on the card's own 8 dp edge (the old ring was 10 dp on an 8 dp card)
            focusCard(look.radius, Ui.SURFACE_2)
        }
        // the title shows while the picture loads (or when there is none)
        val title = ctx.label("", 13f, bold = true, lines = 3).apply { setPadding(ctx.dp(10), 0, ctx.dp(10), ctx.dp(14)) }
        card.addView(title, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        val image = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        card.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        var sub: android.widget.TextView? = null
        var bar: View? = null
        if (wide) {
            val words = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL
                // words on the picture sit above the watch bar, never on it
                if (under) setPadding(ctx.dp(2), ctx.dp(7), ctx.dp(2), 0) else setPadding(ctx.dp(10), 0, ctx.dp(10), ctx.dp(ABOVE_BAR)) }
            val t2 = ctx.label("", 13f, bold = true).apply { if (under) { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END } }
            sub = ctx.label("", 11f, Ui.MUTED).apply { if (under) { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END } }
            words.addView(t2); words.addView(sub)
            if (!under) {
                // words on the picture: a shade rises behind them, so they read on bright art (Live TV's programme pictures)
                if (!tiles) card.addView(View(ctx).apply { background = fade(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(Ui.CARD_SCRIM, Ui.SCRIM, android.graphics.Color.TRANSPARENT), floatArrayOf(0f, 0.45f, 1f)) },
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, h * 65 / 100, Gravity.BOTTOM))
                card.addView(words, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            }
            card.tag = t2
            // the one watch bar (Continue watching, Live TV, every wide card): inside the 3 dp focus ring, so the
            // ring never covers it (it did, on the card's bottom edge)
            bar = watchBar(card, ctx)
        }
        if (wide && under) {
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                layoutParams = RecyclerView.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(look.gap) }
            }
            box.addView(card)
            box.addView((card.tag as View).parent as View, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            var logo: ImageView? = null
            if (resume && look.logoOnArt) {
                logo = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_START; visibility = View.INVISIBLE }
                card.addView(logo, FrameLayout.LayoutParams(w * 55 / 100, h * 38 / 100, Gravity.BOTTOM or Gravity.START).apply { setMargins(ctx.dp(12), 0, 0, ctx.dp(18)) })
            }
            return Holder(box, card, image, title, sub, bar, null, null, logo = logo)
        }
        if (tiles) {
            // a tile: the art darkened, the name large across it; no second line, no bar
            card.addView(View(ctx).apply { background = fade(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Ui.SCRIM, android.graphics.Color.TRANSPARENT), floatArrayOf(0f, 1f)) }, 1, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            (card.tag as android.widget.TextView).textSize = 20f
            sub?.visibility = View.GONE
            bar?.visibility = View.GONE
            (bar?.parent as? FrameLayout)?.let { f -> (0 until f.childCount).map { f.getChildAt(it) }.filter { it !== bar && it.layoutParams.height == ctx.dp(3) }.forEach { it.visibility = View.GONE } }
        }
        if (wide) return Holder(card, card, image, title, sub, bar, null, null)
        // posters: the year on the left under the picture, the IMDb rating on the right
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            layoutParams = RecyclerView.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(look.gap) }
        }
        box.addView(card)
        // a film still in cinemas only: IN THEATERS on its poster
        val theaters = ctx.badge("IN THEATERS", Badge.WARN).apply { visibility = View.GONE }
        card.addView(theaters, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { setMargins(ctx.dp(6), ctx.dp(6), 0, 0) })
        // partly watched: the one watch bar (as on Continue watching), inside the focus ring at the poster's foot
        bar = watchBar(card, ctx)
        val info = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ctx.dp(2), ctx.dp(7), ctx.dp(2), 0) }
        // its words change as the remote moves (a show's years on focus): its line is reserved, so nothing under it jumps
        val year = ctx.label("", 11f, Ui.MUTED, reserve = true)
        info.addView(year, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val rating = ctx.label("", 11f, Ui.ACCENT, bold = true)
        info.addView(rating)
        box.addView(info, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (ranked) {
            // ranked: the place, large, beside the poster (its bottom on the poster's bottom)
            val place = ctx.label("", RANK_SP, Ui.TEXT, bold = true).apply { includeFontPadding = false; gravity = Gravity.END; tag = "rank" }
            val pair = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(look.gap) }
            }
            box.layoutParams = LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)
            pair.addView(place, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h).apply { marginEnd = ctx.dp(6) })
            place.gravity = Gravity.BOTTOM or Gravity.END
            pair.addView(box)
            return Holder(pair, card, image, title, sub, bar, year, rating, theaters, info = info, rank = place)
        }
        var spot: Spotlight? = null
        if (spotlight) {
            // the picture keeps the poster's width at the card's start; the words take the rest of the open card
            image.layoutParams = FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START)
            title.layoutParams = FrameLayout.LayoutParams(w, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START)
            spot = Spotlight(ctx, Spotlight.Size.ROW).apply {
                view.setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(10), ctx.dp(6))
                view.visibility = View.GONE
            }
            card.addView(spot.view, FrameLayout.LayoutParams(openW(ctx) - w, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))
            // the year and score stay under the picture, not across the open card
            info.layoutParams = LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        return Holder(box, card, image, title, sub, bar, year, rating, theaters, info = info, spot = spot)
    }

    /** [spotlight]: the details read for the open card (the same reader as the hero's), and the card now open */
    private var facts: HeroFacts? = null
    private var open: Holder? = null

    /** Three posters and the two gaps between them: an open Spotlight card */
    private fun openW(ctx: android.content.Context) = ctx.dp((if (compact) look.posterCompact else look.poster).first * 3 + look.gap * 2)

    /** A Spotlight card opens with the remote (wider, the words beside the picture) and shuts when it leaves */
    private fun fold(holder: Holder, item: Item, on: Boolean) {
        val spot = holder.spot ?: return
        val ctx = holder.card.context
        val w = if (on) openW(ctx) else ctx.dp((if (compact) look.posterCompact else look.poster).first)
        if (holder.card.layoutParams.width != w) {
            holder.card.layoutParams = holder.card.layoutParams.apply { width = w }
            holder.itemView.layoutParams = holder.itemView.layoutParams.apply { width = w }
        }
        spot.view.visibility = if (on) View.VISIBLE else View.GONE
        spot.focused(on)
        if (on) {
            // made here, not with the card: rows share one pool of cards, so a card can come from another row
            if (facts == null) (ctx.activity() as? androidx.appcompat.app.AppCompatActivity)?.let { act ->
                facts = HeroFacts(act, false) { f -> open?.spot?.paint(f) }
            }
            open = holder
            spot.clear()
            facts?.clear()
            facts?.show(item)
            // the open card fits on screen: the row moves left by what it pushes past the edge
            holder.itemView.post {
                val rv = holder.itemView.parent as? RecyclerView ?: return@post
                val over = holder.itemView.right - (rv.width - rv.paddingEnd)
                if (over > 0) rv.scrollBy(over, 0)
            }
        } else if (open === holder) { open = null; facts?.clear() }
    }

    // a ranked card shows its place, so its place is part of what it shows
    override fun onBindViewHolder(holder: Holder, position: Int): Unit = holder.bound(if (ranked) items[position] to position else items[position]) {
        val item = items[position]
        if (holder.spot != null && !holder.card.hasFocus()) fold(holder, item, false)
        holder.pulse?.cancel(); holder.pulse = null; holder.card.alpha = 1f
        holder.title.text = item.name
        holder.card.contentDescription = item.name
        holder.rank?.text = (position + 1).toString()
        holder.logo?.let { lg ->
            lg.visibility = View.INVISIBLE
            val id = item.id.substringBefore(':')
            if (id.startsWith("tt") && item.type != Collections.TYPE) lg.load("https://images.metahub.space/logo/medium/$id/img") {
                listener(onSuccess = { _, _ -> if (holder.bindingAdapterPosition == position) lg.visibility = View.VISIBLE })
            } else lg.setImageDrawable(null)
        }
        // a placeholder: an empty card of the row's shape, pulsing until its title is in (RowPlan)
        if (item.type == RowPlan.TYPE) {
            holder.card.contentDescription = "Loading"
            holder.image.setImageDrawable(null)
            (holder.card.tag as? android.widget.TextView)?.text = ""
            holder.sub?.text = ""; holder.year?.text = ""; holder.rating?.text = ""
            showBar(holder, item)
            holder.pulse = android.animation.ObjectAnimator.ofFloat(holder.card, View.ALPHA, 1f, 0.55f).apply {
                duration = 800; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = android.animation.ValueAnimator.INFINITE; start()
            }
            holder.card.setOnClickListener(null)
            holder.card.setOnLongClickListener { true }
            holder.card.setOnKeyListener(null)
            holder.card.setOnFocusChangeListener { v, has ->
                val grow = if (resume) 1f else Ui.GROW
                v.animate().scaleX(if (has) grow else 1f).scaleY(if (has) grow else 1f).setDuration(120).start()
                if (has) onFocus(item)
            }
            if (holder.card.hasFocus()) onFocus(item)
            return@bound
        }
        // "See all" at a catalog's end: the words on an empty card; OK opens the whole catalog
        if (item.type == CatalogActivity.TYPE) {
            // (load(null) also stops a picture still coming for the card this holder showed before)
            holder.image.load(null)
            holder.title.text = "See all ›"
            (holder.card.tag as? android.widget.TextView)?.text = "See all ›"
            holder.sub?.text = ""; holder.year?.text = ""; holder.rating?.text = ""
            holder.theaters?.visibility = View.GONE; holder.bar?.let { b -> b.visibility = View.GONE; (b.tag as? View)?.visibility = View.GONE }
            holder.card.setOnClickListener { onOpen(item) }
            holder.card.setOnLongClickListener { true }
            holder.card.setOnKeyListener(null)
            holder.card.setOnFocusChangeListener { v, has ->
                v.brighten(has)
                v.animate().scaleX(if (has) Ui.GROW else 1f).scaleY(if (has) Ui.GROW else 1f).setDuration(120).start()
                if (has) onFocus(item)
            }
            return@bound
        }
        // a Live TV channel: its logo whole on the card (or what's on now), the programme or its group under its name; OK plays it
        val channel = item.type == Live.TYPE
        holder.image.scaleType = if (channel) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        holder.image.setPadding(if (channel) holder.card.dp(20) else 0, if (channel) holder.card.dp(12) else 0, if (channel) holder.card.dp(20) else 0, if (channel) holder.card.dp(if (under) 12 else 30) else 0)
        if (wide && channel) {
            // the name shows once, in the card's bottom line (never also behind a see-through logo)
            holder.title.text = ""
            (holder.card.tag as android.widget.TextView).text = item.name
            // under it the programme on now (else its group), with a bar of how much of it has aired
            holder.sub?.text = item.subtitle
            showBar(holder, item)
            // the programme's own picture fills the card when the guide has one, else the channel's logo whole
            if (item.background.isNotEmpty()) { holder.image.scaleType = ImageView.ScaleType.CENTER_CROP; holder.image.setPadding(0, 0, 0, 0) }
            holder.image.load(item.background.ifEmpty { item.poster }.ifEmpty { null })
        } else if (wide) {
            // the name shows once, in the card's bottom line: the loading title under the picture would show
            // through as a second, offset copy on a card with no picture (Sports)
            holder.title.text = ""
            (holder.card.tag as android.widget.TextView).text = item.name
            // Continue watching: "94 min left · 2006 · ★ 8.0" (collections keep their own line)
            fun fillWide() {
                holder.sub?.text = if (item.type == Collections.TYPE) item.subtitle
                    else Session.withThumb(holder.card.context, listOf(item.subtitle, Session.yearOf(item), Session.scoresLine(item)).filter { it.isNotEmpty() }.joinToString("  ·  "), item)
            }
            if (resume) {
                paintResume(holder, item, holder.card.hasFocus())
                Session.findEpisode(item) { if (holder.bindingAdapterPosition == position) paintResume(holder, item, holder.card.hasFocus()) }
                Session.findEpisodeScore(item) { if (holder.bindingAdapterPosition == position) paintResume(holder, item, holder.card.hasFocus()) }
            } else {
                fillWide()
                if (item.type != Collections.TYPE) {
                    Session.caption(item) { if (holder.bindingAdapterPosition == position) fillWide() }
                }
            }
            showBar(holder, item)
            holder.image.load(backdropFor(item))
        } else {
            holder.image.load(item.poster.ifEmpty { null })
            // a talk-show appearance says which episode under its poster ("S2 E7"), so two of one show differ
            val episode = item.subtitle.takeIf { item.videoId.isNotEmpty() && EPISODE.matches(it) }
            fun fill() {
                if (episode != null) holder.year?.text = episode else sayHolds(holder, item, holder.card.hasFocus())
                holder.rating?.text = Session.withThumb(holder.card.context, Session.scoresLine(item), item)
                holder.theaters?.visibility = if (Tmdb.inTheaters(item)) View.VISIBLE else View.GONE
                showPart(holder, Session.partWatched(item))
                Tmdb.checkTheaters(item) { if (holder.bindingAdapterPosition == position) fill() }
            }
            fill()
            Session.caption(item) { if (holder.bindingAdapterPosition == position) fill() }
            Session.shape(item) { if (holder.bindingAdapterPosition == position) fill() }
        }
        holder.card.setOnClickListener { onOpen(item) }
        // the same three keys on every poster in the app: OK opens, ▶ plays, Hold OK the quick menu
        holder.card.setOnLongClickListener { v -> if (!channel) v.context.activity()?.let { QuickMenu.show(it, v, item) }; true }
        holder.card.setOnKeyListener { v, code, e ->
            if (code != android.view.KeyEvent.KEYCODE_MEDIA_PLAY && code != android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return@setOnKeyListener false
            if (e.action == android.view.KeyEvent.ACTION_UP) { if (channel) onOpen(item) else v.context.activity()?.let { QuickMenu.play(it, item) } }
            true
        }
        val grow = if (resume || spotlight) 1f else Ui.GROW
        fold(holder, item, holder.card.hasFocus())
        holder.card.setOnFocusChangeListener { v, has ->
            fold(holder, item, has)
            if (has) v.unclipParents()
            v.brighten(has)
            v.animate().scaleX(if (has) grow else 1f).scaleY(if (has) grow else 1f).setDuration(120).start()
            v.elevation = if (has) v.dp(6).toFloat() else 0f
            // Continue watching: the focused card names its episode (from memory only; the name was read at bind)
            if (resume && !channel && item.type != Collections.TYPE) paintResume(holder, item, has)
            // a poster's line: a show's years and whether it is still running while it is under the remote
            if (!wide && holder.year != null && !(item.videoId.isNotEmpty() && EPISODE.matches(item.subtitle))) sayHolds(holder, item, has)
            (holder.card.tag as? android.widget.TextView)?.takeIf { under }?.scrollOnce(has)
            if (has) onFocus(item)
        }
        // a card that keeps the focus while it is given another title (a new page's rows) shows the new one up top
        if (holder.card.hasFocus()) onFocus(item)
    }

    /**
     * A Continue watching card's two lines under its picture (option B):
     *   at rest   "Breaking Bad" / "S1 E2 · 7 min left" (grey)
     *   focused   "S1 E2 · Cat's in the Bag..." / "7 min left" (white); a film keeps its name
     */
    private fun paintResume(holder: Holder, item: Item, focused: Boolean) {
        val top = holder.card.tag as android.widget.TextView
        val tag = Session.episodeTag(item)
        if (focused && tag.isNotEmpty()) {
            top.text = listOf(tag, Session.episodeName(item)).filter { it.isNotEmpty() }.joinToString(" · ")
            // the show's score and the episode's own, named, so neither is taken for the other
            val shown = Session.ratingOf(item).takeIf { it.isNotEmpty() && Prefs.showImdb }?.let { "Show ★ $it" }
            val ep = Session.episodeScore(item).takeIf { it.isNotEmpty() }?.let { "Ep ★ $it" }
            holder.sub?.text = listOfNotNull(item.left, shown, ep).joinToString("  ·  ")
        } else {
            top.text = item.name
            holder.sub?.text = if (focused) item.left else listOf(tag, item.left).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        holder.sub?.setTextColor(if (focused) Ui.TEXT else Ui.MUTED)
        if (LogFile.debugLogging) Timber.tag("MarqueeCw").d("card ${item.id} focused=$focused: ${top.text} / ${holder.sub?.text}")
    }

    /** The watch bar, only on a card with something under way (a card with none shows no empty track) */
    private fun showBar(holder: Holder, item: Item) = showPart(holder, item.progress)

    private fun showPart(holder: Holder, part: Float) {
        val bar = holder.bar ?: return
        val on = part > 0f
        bar.visibility = if (on) View.VISIBLE else View.GONE
        (bar.tag as? View)?.visibility = bar.visibility
        bar.layoutParams = (bar.layoutParams as FrameLayout.LayoutParams).apply { width = (barTrack(holder) * part).toInt() }
    }

    /**
     * What a poster holds, in the line under it (never on its art): a film its year, a show its seasons, a collection
     * its films. A focused show says its years and whether it is still running ("2008–2013 · Ended"). The year shows
     * until the count is in.
     */
    private fun holds(item: Item, focused: Boolean): String {
        Session.shapeOf(item)?.takeIf { it.seasons > 0 }?.let { s ->
            if (focused && s.years.isNotEmpty()) return s.years + if (s.running) " · Still running" else " · Ended"
            return if (s.seasons == 1) "1 season" else "${s.seasons} seasons"
        }
        Session.filmsOf(item)?.let { return if (it == 1) "1 film" else "$it films" }
        return Session.yearOf(item)
    }

    /** The poster's line; a focused show's years take the whole line, its rating stepping aside until the remote leaves */
    private fun sayHolds(holder: Holder, item: Item, focused: Boolean) {
        holder.year?.text = holds(item, focused)
        val years = focused && Session.shapeOf(item)?.years?.isNotEmpty() == true
        holder.rating?.visibility = if (years) View.GONE else View.VISIBLE
    }

    /** The one watch bar: a track and its fill, inside the focus ring at the card's foot; the fill's tag is its track */
    private fun watchBar(card: FrameLayout, ctx: android.content.Context): View {
        val track = View(ctx).apply { background = round(Ui.HERO_TRACK, 2, ctx); visibility = View.GONE }
        card.addView(track, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, ctx.dp(4), Gravity.BOTTOM).apply { setMargins(ctx.dp(BAR_INSET), 0, ctx.dp(BAR_INSET), ctx.dp(BAR_INSET)) })
        val bar = View(ctx).apply { background = round(Ui.ACCENT, 2, ctx); tag = track; visibility = View.GONE }
        card.addView(bar, FrameLayout.LayoutParams(0, ctx.dp(4), Gravity.BOTTOM or Gravity.START).apply { setMargins(ctx.dp(BAR_INSET), 0, 0, ctx.dp(BAR_INSET)) })
        return bar
    }

    /** The watch bar's full width: the card less its inset on both sides */
    private fun barTrack(holder: Holder) = holder.card.layoutParams.width - holder.card.dp(2 * BAR_INSET)

    private companion object {
        /** The watch bar's inset from the card's edges (inside the focus ring) */
        const val BAR_INSET = 8
        /** Words on a card's picture end this far from its bottom: the bar's inset, its 4 dp, and a 6 dp gap */
        const val ABOVE_BAR = BAR_INSET + 4 + 6
        /** A ranked row's place, beside its poster */
        const val RANK_SP = 64f
    }
}
