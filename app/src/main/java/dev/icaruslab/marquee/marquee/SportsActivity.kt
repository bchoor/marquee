// SPDX-License-Identifier: GPL-3.0-or-later
package dev.icaruslab.marquee.marquee

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import dev.icaruslab.marquee.marquee.skin.skinTab
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Sports in a skin whose [dev.icaruslab.marquee.marquee.skin.Skin.sportsDrawer] is on (Modern): the episodes drawer's
 * layout with no page behind it. Tabs on top (Live, Upcoming, Previously aired), the tab's sports on the left where
 * a show's seasons sit, the games as cards in the middle, and the sources sliding in on the right. OK on a live
 * game plays it in Live TV's player; OK on a source plays that source. The data is the same as Home's Sports page
 * ([Sports]); the remote moves by the page's rows and columns ([PageActivity.grid]), nothing wired per button.
 */
class SportsActivity : PageActivity() {
    override val area = HomeActivity.SPORTS

    private var tab = Sports.Section.LIVE
    private var line: Sports.Entry? = null
    private var picked = false
    private var focusedGame: Sports.Game? = null

    private lateinit var tabRow: LinearLayout
    private lateinit var catBox: LinearLayout
    private lateinit var cards: RecyclerView
    private lateinit var body: LinearLayout
    private lateinit var panel: LinearLayout
    private lateinit var srcBox: LinearLayout
    private lateinit var status: TextView
    private val adapter = GameAdapter()
    private var sourcesOpen = false
    private lateinit var cardsZone: Zone
    private lateinit var catsZone: Zone
    private lateinit var sourcesZone: Zone

    private val tabs = listOf(Sports.Section.LIVE to "Live", Sports.Section.UPCOMING to "Upcoming", Sports.Section.RERUNS to "Previously aired")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) MainWatch.watch(15_000)
        setFrame(views())

        val tabsZ = zone("tabs", tabRow) { entry = { tabRow.getChildAt(tabs.indexOfFirst { it.first == tab }.coerceAtLeast(0)) } }
        catsZone = zone("sports", catBox) { entry = { (0 until catBox.childCount).map { catBox.getChildAt(it) }.firstOrNull { it.isSelected } ?: Zone.firstFocusable(catBox) } }
        cardsZone = zone("games", cards) { entry = { Zone.firstFocusable(cards) } }
        sourcesZone = zone("sources", panel) {
            entry = { Zone.firstFocusable(srcBox) }
            onEnter = { sourcesIn() }
            onLeave = { sourcesOut() }
            back = Exit.Do { sourcesOut(); focus(cardsZone) }
        }
        grid(tabsZ, listOf(GridRow(listOf(tabsZ), home = tabsZ), GridRow(listOf(catsZone, cardsZone, sourcesZone), home = catsZone)))

        // the live events and the past ones are read again when stale, drawn when they arrive
        lifecycleScope.launch {
            if (Sports.liveStale()) Sports.loadLive(Session.addons)
            paint()
        }
        lifecycleScope.launch {
            if (Sports.present == null || Sports.stale()) { Sports.load(Session.addons); paint() }
        }
        paint()
    }

    private fun views(): View {
        tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            tabs.forEach { (section, name) ->
                addView(skinTab(name).apply {
                    // the remote on a tab shows it, as on a title page's tabs
                    setOnFocusChangeListener { _, has -> if (has) showTab(section) }
                    setOnClickListener { showTab(section) }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
            }
        }
        catBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cards = scrollList(this).apply {
            layoutManager = LinearLayoutManager(this@SportsActivity)
            adapter = this@SportsActivity.adapter
            itemAnimator = null
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(40))
        }
        status = label("", 16f, Ui.MUTED, lines = 2).apply { visibility = View.GONE }
        val cardsBox = FrameLayout(this).apply {
            addView(cards, match())
            addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply { topMargin = dp(12); marginStart = dp(8) })
        }
        srcBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = round(Ui.SURFACE, 16, this@SportsActivity)
            visibility = View.GONE
            alpha = 0f
            addView(label("SOURCES", 14f, Ui.MUTED, bold = true).apply { letterSpacing = 0.12f })
            addView(vScroll(this@SportsActivity, srcBox), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        }
        // the three parts side by side; the sources sit off the right edge until the remote goes in, then all slide left
        body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            addView(vScroll(this@SportsActivity, catBox), LinearLayout.LayoutParams(dp(CAT_W), LinearLayout.LayoutParams.MATCH_PARENT))
            addView(cardsBox, LinearLayout.LayoutParams(dp(CARDS_W), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginStart = dp(12) })
            addView(panel, LinearLayout.LayoutParams(dp(SRC_W), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginStart = dp(16); bottomMargin = dp(24) })
        }
        val slider = FrameLayout(this).apply {
            clipChildren = false
            addView(body, FrameLayout.LayoutParams(dp(CAT_W + CARDS_W + SRC_W + 28), FrameLayout.LayoutParams.MATCH_PARENT))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            addView(tabRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(28); marginStart = dp(Ui.RAIL + 24) })
            addView(slider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(18); marginStart = dp(Ui.RAIL + 24) })
        }
    }

    /** What is on screen now, from what [Sports] holds (the first tab with games on a first look) */
    private fun paint() {
        if (!picked) tab = tabs.map { it.first }.firstOrNull { Sports.entries(it).isNotEmpty() } ?: Sports.Section.LIVE
        paintTabs()
        paintLines()
    }

    private fun showTab(s: Sports.Section) {
        if (s == tab && picked) return
        picked = true
        tab = s
        line = null
        paintTabs()
        paintLines()
    }

    private fun paintTabs() { tabs.forEachIndexed { i, t -> tabRow.getChildAt(i).isSelected = t.first == tab } }

    /** The tab's sports on the left; the one shown keeps the remote's place when the lists are drawn again */
    private fun paintLines() {
        val entries = Sports.entries(tab)
        val keep = line?.key
        val had = catBox.hasFocus()
        catBox.removeAllViews()
        val chosen = entries.firstOrNull { it.key == keep } ?: entries.firstOrNull()
        for (e in entries) {
            catBox.addView(label("${e.name}  ·  ${e.count}", 17f, if (e == chosen) Ui.ACCENT else Ui.TEXT, bold = true).apply {
                isFocusable = true
                isSelected = e.key == chosen?.key
                setPadding(dp(12), dp(8), dp(12), dp(8))
                focusCard(8, android.graphics.Color.TRANSPARENT, Ui.SURFACE_2)
                // the remote on a sport shows its games (a press is not needed)
                setOnFocusChangeListener { v, has -> if (has && e.key != line?.key) v.post { if (v.hasFocus()) choose(e) } }
                setOnClickListener { focus(cardsZone) }
            })
        }
        choose(chosen)
        if (had) catsZone.entry()?.requestFocus()
    }

    private fun choose(e: Sports.Entry?) {
        line = e
        for (i in 0 until catBox.childCount) (catBox.getChildAt(i) as TextView).let { v ->
            v.isSelected = e != null && v.text.toString().startsWith(e.name + "  ·")
            v.setTextColor(if (v.isSelected) Ui.ACCENT else Ui.TEXT)
        }
        val list = e?.let { Sports.games(it) }.orEmpty()
        adapter.set(list)
        // another sport's games: the remote comes back in on the first game, not the old one's place
        if (::cardsZone.isInitialized) restart(cardsZone)
        status.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        status.text = when {
            Sports.present == false -> "Add SerioussportSync or Nuvio Live Sports to your account to see sports"
            Sports.present == null -> "Loading sports…"
            else -> when (tab) {
                Sports.Section.LIVE -> "Nothing is on right now"
                Sports.Section.UPCOMING -> "Nothing starts today or tomorrow"
                else -> "No past events yet"
            }
        }
        if (list.isEmpty()) hidePanel()
    }

    // ---- the cards ----

    private fun open(g: Sports.Game, source: Int = -1) {
        if (Sports.isLiveGame(g.item)) SportsLive.open(this, g.item.id, source)
        else Session.open(this, g.item, autoplay = g.item.videoId.isNotEmpty() && Extensions.ownsId(g.item.videoId))
    }

    private fun gameFocused(g: Sports.Game) {
        focusedGame = g
        // only a game on now has sources to pick from
        if (Sports.isLiveGame(g.item)) { if (!sourcesOpen && panel.visibility != View.VISIBLE) { panel.visibility = View.VISIBLE; panel.alpha = 0f } } else hidePanel()
    }

    private fun hidePanel() { if (!sourcesOpen) panel.visibility = View.GONE }

    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    private fun clock(t: Instant) = timeFmt.format(t.atZone(ZoneId.systemDefault()))

    private fun span(d: Duration): String {
        val m = d.abs().toMinutes()
        return if (m < 60) "$m min" else "${m / 60}h ${"%02d".format(m % 60)}m"
    }

    /** The card's status line and its time line, from what the add-on sent */
    private fun words(g: Sports.Game): Pair<String, String> = when (g.kind) {
        Sports.Section.LIVE -> "● LIVE  ·  ${g.sport.uppercase()}" to (g.start?.let { "Started ${clock(it)}  ·  ${span(Duration.between(it, Instant.now()))} ago" } ?: "On now")
        Sports.Section.UPCOMING -> {
            val t = g.start
            val day = t?.atZone(ZoneId.systemDefault())?.toLocalDate()
            "UPCOMING  ·  ${g.sport.uppercase()}" to (if (t == null) "" else clock(t) + "  ·  " +
                (if (Duration.between(Instant.now(), t).toHours() < 12) "in ${span(Duration.between(Instant.now(), t))}" else if (day == LocalDate.now().plusDays(1)) "tomorrow" else "today"))
        }
        else -> g.sport.uppercase() to g.day
    }

    private inner class GameAdapter : RecyclerView.Adapter<GameAdapter.VH>() {
        private var items: List<Sports.Game> = emptyList()

        fun indexOf(id: String) = items.indexOfFirst { it.item.id == id }

        fun set(list: List<Sports.Game>) {
            val old = items
            items = list
            swapIn(old, list, { it.item.id })
        }

        inner class VH(val card: LinearLayout, val art: ImageView, val kind: TextView, val name: TextView, val time: TextView, val about: TextView) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): VH {
            val art = ImageView(this@SportsActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = round(Ui.SURFACE_2, 8, this@SportsActivity)
                clipToOutline = true
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            }
            val kind = label("", 12f, Ui.ACCENT, bold = true).apply { letterSpacing = 0.1f }
            val name = label("", 19f, bold = true)
            val time = label("", 14f, Ui.MUTED)
            val about = label("", 12f, Ui.MUTED, lines = 2)
            val texts = LinearLayout(this@SportsActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(kind); addView(name); addView(time); addView(about)
            }
            val card = LinearLayout(this@SportsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                isFocusable = true
                setPadding(dp(10), dp(10), dp(14), dp(10))
                focusCard(12, Ui.SURFACE, Ui.SURFACE_2)
                addView(art, LinearLayout.LayoutParams(dp(ART_W), dp(ART_H)))
                addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14); gravity = Gravity.CENTER_VERTICAL })
            }
            card.layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5); bottomMargin = dp(5) }
            return VH(card, art, kind, name, time, about)
        }

        override fun onBindViewHolder(h: VH, i: Int) {
            val g = items[i]
            val (k, t) = words(g)
            h.kind.text = if (Sports.following(g.item.id)) "★  $k" else k
            h.name.text = g.item.name
            h.time.text = t
            h.about.text = g.item.description
            h.about.visibility = if (g.item.description.isBlank()) View.GONE else View.VISIBLE
            val pic = g.item.background.ifEmpty { g.item.poster }
            if (pic.isNotEmpty()) h.art.load(pic) else h.art.setImageDrawable(null)
            h.card.setOnClickListener { open(g) }
            // long OK follows a game (kept on this TV, as on Home's Sports page)
            h.card.setOnLongClickListener {
                if (!Sports.isGame(g.item)) return@setOnLongClickListener false
                Sports.setFollowing(g.item.id, !Sports.following(g.item.id))
                notifyItemChanged(i)
                true
            }
            h.card.setOnFocusChangeListener { _, has -> if (has) gameFocused(g) }
        }

        override fun getItemCount() = items.size
    }

    // ---- the sources ----

    private fun sourcesIn() {
        val g = focusedGame ?: return
        val c = SportsLive.channel(g.item.id) ?: return
        sourcesOpen = true
        panel.visibility = View.VISIBLE
        body.animate().translationX(-dp(CAT_W + 12).toFloat()).setDuration(SLIDE_MS).withLayer().start()
        // the sports slide away under the menu; the games dim, all but the one whose sources these are
        catBox.animate().alpha(0f).setDuration(SLIDE_MS).withLayer().start()
        panel.animate().alpha(1f).setDuration(SLIDE_MS).withLayer().start()
        val mine = adapter.indexOf(g.item.id)
        for (i in 0 until cards.childCount) cards.getChildAt(i).let { v -> v.animate().alpha(if (cards.getChildAdapterPosition(v) == mine) 1f else DIM).setDuration(SLIDE_MS).withLayer().start() }
        paintSources(c, g)
        // the add-on is asked only now, for this one game (it answers with what it has by its wait, then again)
        SportsLive.fetch(c, "picked") { if (sourcesOpen && focusedGame?.item?.id == g.item.id) paintSources(c, g) }
    }

    private fun sourcesOut() {
        if (!sourcesOpen) return
        sourcesOpen = false
        body.animate().translationX(0f).setDuration(SLIDE_MS).withLayer().start()
        catBox.animate().alpha(1f).setDuration(SLIDE_MS).withLayer().start()
        panel.animate().alpha(0f).setDuration(SLIDE_MS).withLayer().start()
        for (i in 0 until cards.childCount) cards.getChildAt(i).animate().alpha(1f).setDuration(SLIDE_MS).withLayer().start()
    }

    /** The game's sources, best first as the player would try them; a line plays that source */
    private fun paintSources(c: Live.Channel, g: Sports.Game) {
        val had = panel.hasFocus()
        srcBox.removeAllViews()
        val order = SportsLive.order(c.copies)
        if (order.isEmpty()) srcBox.addView(sourceLine(if (SportsLive.busy(c)) "Finding sources…" else "No sources yet") { })
        for (i in order) {
            val s = c.copies[i]
            val lang = SportsLive.langOf(s.key)
            val name = s.key.substringBefore('|').take(28)
            srcBox.addView(sourceLine(listOf(s.res.ifEmpty { "—" }, name, lang.orEmpty()).filter { it.isNotEmpty() }.joinToString("   ")) { open(g, i) })
        }
        if (had) Zone.firstFocusable(srcBox)?.requestFocus()
    }

    private fun sourceLine(text: String, pick: () -> Unit) = label(text, 15f, bold = true).apply {
        isFocusable = true
        setPadding(dp(12), dp(9), dp(12), dp(9))
        focusCard(8, android.graphics.Color.TRANSPARENT, Ui.SURFACE_2)
        setOnClickListener { pick() }
    }

    private companion object {
        const val CAT_W = 200
        const val CARDS_W = 500
        const val SRC_W = 330
        const val ART_W = 160
        const val ART_H = 90
        const val SLIDE_MS = 220L
        const val DIM = 0.35f
    }
}
