// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee.skin.classic

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import dev.icaruslab.marquee.marquee.*
import dev.icaruslab.marquee.marquee.skin.CardRow
import timber.log.Timber

/** An episode label on a card ("S2 E7") */
private val EPISODE = Regex("""S\d+ E\d+""")

/** One row of posters (or wide pictures with progress, for Continue watching) */
class ClassicCards(items: List<Item>, override val wide: Boolean, private val onFocus: (Item) -> Unit, private val onOpen: (Item) -> Unit,
                   /** Home's rows use smaller cards, so the first two rows show whole, year and rating included */
                   private val compact: Boolean = false,
                   /** Sports: the name and date go under the picture, never over its art (Bikram, 2026-12-04) */
                   override val below: Boolean = false,
                   /**
                    * Continue watching (Bikram, 2026-12-11, option B): the words under the picture, the bar inside the focus
                    * ring, the episode's name on the focused card, and no grow on focus (a grown card clips at the screen edge)
                    */
                   override val resume: Boolean = false) :
    CardRow<ClassicCards.Holder>() {
    private var items: List<Item> = items
    /** The name and its line go under the picture: Sports and Continue watching */
    private val under = below || resume

    /** The row's cards changed: only the cards whose content changed are drawn again ([swapIn]) */
    override fun set(list: List<Item>) {
        val before = items
        items = list
        swapIn(before, list, Item::id)
    }

    class Holder(view: View, val card: FrameLayout, val image: ImageView, val title: android.widget.TextView, val sub: android.widget.TextView?, val bar: View?,
                 val year: android.widget.TextView?, val rating: android.widget.TextView?, val theaters: View? = null) : RecyclerView.ViewHolder(view) {
        /** A placeholder card's slow pulse, stopped when the holder shows a title again */
        var pulse: android.animation.ObjectAnimator? = null
    }

    override fun getItemCount() = items.size

    /** A thumb set or cleared anywhere (Hold OK menu, title page, Trakt) redraws only the cards of those titles */
    private val thumbWatch: (Set<String>) -> Unit = { ids ->
        items.forEachIndexed { i, it -> if (it.id.substringBefore(':') in ids) notifyItemChanged(i) }
    }
    override fun onAttachedToRecyclerView(rv: RecyclerView) { Trakt.thumbWatchers.add(thumbWatch) }
    override fun onDetachedFromRecyclerView(rv: RecyclerView) { Trakt.thumbWatchers.remove(thumbWatch) }

    // Sports cards (name under the picture) are their own type: rows share one pool, and a recycled wide card would bring its words on the picture
    override fun getItemViewType(position: Int) = if (wide) (if (resume) 3 else if (below) 2 else 1) else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val w = ctx.dp(if (wide) (if (compact) 176 else 200) else (if (compact) 100 else 112))
        val h = ctx.dp(if (wide) (if (compact) 99 else 112) else (if (compact) 150 else 168))
        val card = FrameLayout(ctx).apply {
            layoutParams = if (wide && !under) RecyclerView.LayoutParams(w, h).apply { marginEnd = ctx.dp(12) } else LinearLayout.LayoutParams(w, h)
            // the one focus card: ring on the card's own 8 dp edge (the old ring was 10 dp on an 8 dp card)
            focusCard(8, Ui.SURFACE_2)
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
                if (under) setPadding(ctx.dp(2), ctx.dp(7), ctx.dp(2), 0) else setPadding(ctx.dp(10), 0, ctx.dp(10), ctx.dp(10)) }
            val t2 = ctx.label("", 13f, bold = true).apply { if (under) { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END } }
            sub = ctx.label("", 11f, Ui.MUTED).apply { if (under) { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END } }
            words.addView(t2); words.addView(sub)
            if (!under) card.addView(words, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            card.tag = t2
            if (resume) {
                // inside the 3 dp focus ring, so the ring never covers it (it did, on the card's bottom edge)
                val track = View(ctx).apply { background = round(Ui.HERO_TRACK, 2, ctx) }
                card.addView(track, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, ctx.dp(4), Gravity.BOTTOM).apply { setMargins(ctx.dp(8), 0, ctx.dp(8), ctx.dp(8)) })
                bar = View(ctx).apply { background = round(Ui.ACCENT, 2, ctx) }
                card.addView(bar, FrameLayout.LayoutParams(0, ctx.dp(4), Gravity.BOTTOM or Gravity.START).apply { setMargins(ctx.dp(8), 0, 0, ctx.dp(8)) })
            } else {
                val track = View(ctx).apply { setBackgroundColor(Ui.HERO_TRACK) }
                card.addView(track, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, ctx.dp(3), Gravity.BOTTOM))
                bar = View(ctx).apply { setBackgroundColor(Ui.ACCENT) }
                card.addView(bar, FrameLayout.LayoutParams(0, ctx.dp(3), Gravity.BOTTOM))
            }
        }
        if (wide && under) {
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                layoutParams = RecyclerView.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(12) }
            }
            box.addView(card)
            box.addView((card.tag as View).parent as View, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return Holder(box, card, image, title, sub, bar, null, null)
        }
        if (wide) return Holder(card, card, image, title, sub, bar, null, null)
        // posters: the year on the left under the picture, the IMDb rating on the right
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            layoutParams = RecyclerView.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(12) }
        }
        box.addView(card)
        // a film still in cinemas only: IN THEATERS on its poster
        val theaters = ctx.badge("IN THEATERS", Badge.WARN).apply { visibility = View.GONE }
        card.addView(theaters, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { setMargins(ctx.dp(6), ctx.dp(6), 0, 0) })
        val info = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ctx.dp(2), ctx.dp(7), ctx.dp(2), 0) }
        val year = ctx.label("", 11f, Ui.MUTED)
        info.addView(year, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val rating = ctx.label("", 11f, Ui.ACCENT, bold = true)
        info.addView(rating)
        box.addView(info, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return Holder(box, card, image, title, sub, bar, year, rating, theaters)
    }

    override fun onBindViewHolder(holder: Holder, position: Int): Unit = holder.bound(items[position]) {
        val item = items[position]
        holder.pulse?.cancel(); holder.pulse = null; holder.card.alpha = 1f
        holder.title.text = item.name
        holder.card.contentDescription = item.name
        // a placeholder: an empty card of the row's shape, pulsing until its title is in (RowPlan)
        if (item.type == RowPlan.TYPE) {
            holder.card.contentDescription = "Loading"
            holder.image.setImageDrawable(null)
            (holder.card.tag as? android.widget.TextView)?.text = ""
            holder.sub?.text = ""; holder.year?.text = ""; holder.rating?.text = ""
            holder.bar?.layoutParams = (holder.bar?.layoutParams as? FrameLayout.LayoutParams)?.apply { width = 0 }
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
        // a Live TV channel: its logo whole on the card, its group under its name; OK plays it
        val channel = item.type == Live.TYPE
        holder.image.scaleType = if (channel) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        holder.image.setPadding(if (channel) holder.card.dp(20) else 0, if (channel) holder.card.dp(12) else 0, if (channel) holder.card.dp(20) else 0, if (channel) holder.card.dp(30) else 0)
        if (wide && channel) {
            // the name shows once, in the card's bottom line (never also behind a see-through logo)
            holder.title.text = ""
            (holder.card.tag as android.widget.TextView).text = item.name
            holder.sub?.text = item.subtitle
            holder.bar?.layoutParams = (holder.bar?.layoutParams as FrameLayout.LayoutParams).apply { width = 0 }
            holder.image.load(item.poster.ifEmpty { null })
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
            } else {
                fillWide()
                if (item.type != Collections.TYPE) {
                    Session.caption(item) { if (holder.bindingAdapterPosition == position) fillWide() }
                }
            }
            val track = if (resume) holder.card.layoutParams.width - holder.card.dp(16) else holder.card.layoutParams.width
            holder.bar?.layoutParams = (holder.bar?.layoutParams as FrameLayout.LayoutParams).apply { width = (track * item.progress).toInt() }
            holder.image.load(backdropFor(item))
        } else {
            holder.image.load(item.poster.ifEmpty { null })
            // a talk-show appearance says which episode under its poster ("S2 E7"), so two of one show differ
            val episode = item.subtitle.takeIf { item.videoId.isNotEmpty() && EPISODE.matches(it) }
            fun fill() {
                holder.year?.text = episode ?: Session.yearOf(item)
                holder.rating?.text = Session.withThumb(holder.card.context, Session.scoresLine(item), item)
                holder.theaters?.visibility = if (Tmdb.inTheaters(item)) View.VISIBLE else View.GONE
                Tmdb.checkTheaters(item) { if (holder.bindingAdapterPosition == position) fill() }
            }
            fill()
            Session.caption(item) { if (holder.bindingAdapterPosition == position) fill() }
        }
        holder.card.setOnClickListener { onOpen(item) }
        // the same three keys on every poster in the app: OK opens, ▶ plays, Hold OK the quick menu
        holder.card.setOnLongClickListener { v -> if (!channel) v.context.activity()?.let { QuickMenu.show(it, v, item) }; true }
        holder.card.setOnKeyListener { v, code, e ->
            if (code != android.view.KeyEvent.KEYCODE_MEDIA_PLAY && code != android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return@setOnKeyListener false
            if (e.action == android.view.KeyEvent.ACTION_UP) { if (channel) onOpen(item) else v.context.activity()?.let { QuickMenu.play(it, item) } }
            true
        }
        val grow = if (resume) 1f else Ui.GROW
        holder.card.setOnFocusChangeListener { v, has ->
            if (has) v.unclipParents()
            v.brighten(has)
            v.animate().scaleX(if (has) grow else 1f).scaleY(if (has) grow else 1f).setDuration(120).start()
            v.elevation = if (has) v.dp(6).toFloat() else 0f
            // Continue watching: the focused card names its episode (from memory only; the name was read at bind)
            if (resume && !channel && item.type != Collections.TYPE) paintResume(holder, item, has)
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
            holder.sub?.text = item.left
        } else {
            top.text = item.name
            holder.sub?.text = if (focused) item.left else listOf(tag, item.left).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        holder.sub?.setTextColor(if (focused) Ui.TEXT else Ui.MUTED)
        if (LogFile.debugLogging) Timber.tag("MarqueeCw").d("card ${item.id} focused=$focused: ${top.text} / ${holder.sub?.text}")
    }
}

