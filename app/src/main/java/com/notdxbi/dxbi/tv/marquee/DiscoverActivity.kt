package com.notdxbi.dxbi.tv.marquee

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Discover, as in the UI system (Bikram, 2026-11-27): the browse frame with a page line ("Discover",
 * the Browse | Like these tabs, the filter summary, the count), the hero, and a grid of posters.
 * Browse filters TMDB's Discover by kind, genre, years, score and order; Like these finds titles like
 * all the ones picked (up to 5), and its only filter is the kind. The filters are a sheet from the
 * right (▶ at the grid's right edge, or OK or ▶ on the summary). The choices are kept on this TV.
 */
class DiscoverActivity : PageActivity() {
    override val area = "discover"

    private var like = false
    private var filter = Tmdb.Filter()
    /** In Like these: "movie", "tv", BOLLYWOOD, or null for both */
    private var likeKind: String? = null
    private val seeds = mutableListOf<Tmdb.Seed>()

    private val items = mutableListOf<Item>()
    private lateinit var adapter: CardsAdapter
    private lateinit var grid: RecyclerView
    private lateinit var hero: Hero
    private lateinit var tabs: Tabs
    private lateinit var summary: TextView
    private lateinit var count: TextView
    private lateinit var seedLine: LinearLayout
    private lateinit var status: TextView
    private lateinit var sheet: Sheet
    private var span = 6
    private var job: Job? = null
    private var page = 1
    private var more = false
    private var loading = false
    /** Opened from More like this: the first result takes focus once it shows */
    private var focusGrid = false

    private val prefs get() = getSharedPreferences("marquee", MODE_PRIVATE)

    /** + Add a title: Search in pick mode brings the title back */
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode != RESULT_OK || d == null) return@registerForActivityResult
        val id = d.getStringExtra(SearchActivity.PICKED_ID).orEmpty()
        val name = d.getStringExtra(SearchActivity.PICKED_NAME).orEmpty()
        lifecycleScope.launch {
            val s = Tmdb.seedFor(id, d.getStringExtra(SearchActivity.PICKED_TYPE).orEmpty())
            if (s == null) { status.text = "$name isn't on TMDB, so Marquee can't find titles like it"; return@launch }
            if (seeds.none { it.kind == s.kind && it.id == s.id } && seeds.size < MAX_SEEDS) seeds.add(s)
            save(); paint(); reload()
            seedLine.post { seedLine.getChildAt(seedLine.childCount - 1)?.requestFocus() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restore()

        tabs = Tabs(this, listOf("Browse", "Like these"), if (like) 1 else 0) { i ->
            if (like == (i == 1)) return@Tabs
            like = i == 1
            save(); paint(); reload()
        }
        summary = pill(emptyList(), icon = R.drawable.ic_mq_filter).apply { setOnClickListener { openSheet(sheet) } }
        count = label("", 11f, Ui.MUTED)
        val line = PageLine(this).add(pageTitle("Discover")).add(tabs.view).add(summary).add(count, push = true)

        seedLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }

        hero = Hero(this, tmdbScore = true)
        adapter = CardsAdapter(items, false, { hero.show(it) }, { Session.open(this, it) })
        // six columns of 112 dp posters, 12 dp apart, from the content edge (92 dp) to 19 dp from the right
        val cell = dp(POSTER + GAP)
        val bodyW = resources.displayMetrics.widthPixels - dp(Ui.RAIL)
        span = ((resources.displayMetrics.widthPixels - dp(Ui.EDGE) - dp(GRID_END) + dp(GAP)) / cell).coerceAtLeast(4)
        grid = scrollList(this).apply {
            layoutManager = GridLayoutManager(context, span)
            adapter = this@DiscoverActivity.adapter
            itemAnimator = null
            // the first column at the content edge; room above for the focused poster to grow
            setPadding(dp(Ui.EDGE - Ui.RAIL), dp(FOCUS_ROOM), (bodyW - dp(Ui.EDGE - Ui.RAIL) - span * cell).coerceAtLeast(0), dp(120))
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(out: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                    out.set(0, 0, 0, dp(ROW_GAP))
                }
            })
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val last = (rv.layoutManager as GridLayoutManager).findLastVisibleItemPosition()
                    if (!like && more && !loading && last >= items.size - span * 2) loadPage()
                }
            })
        }
        // what the page is doing ("Loading…", "Nothing matches") shows where the grid starts
        status = statusLabel()
        val body = FrameLayout(this).apply {
            addView(grid, match())
            addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Ui.EDGE - Ui.RAIL); topMargin = dp(FOCUS_ROOM) })
        }
        setFrame(browseLayout(line, hero, body, seedLine))

        sheet = Sheet(this, "Filter titles")
        addSheet(sheet)
        // the zones (nav-spec.md): page line over the picked titles over the grid; ▶ at the line's end or a grid row's end opens the filters
        lineZone = zone("line", line.view) { right = Exit.ToSheet; sheet = { this@DiscoverActivity.sheet }; entry = { tabs.view.let { t -> (0 until t.childCount).map { t.getChildAt(it) }.firstOrNull { it.isSelected } ?: t } } }
        val seedsZone = zone("seeds", seedLine)
        gridZone = zone("grid", grid) {
            right = Exit.ToSheet
            sheet = { this@DiscoverActivity.sheet }
            entry = { grid.findViewHolderForAdapterPosition(0)?.itemView ?: grid.getChildAt(0) }
            // a row's first and last posters are its edges: ◀ the menu, ▶ the filters
            step = { f, dir, _ ->
                val pos = grid.findContainingItemView(f)?.let { grid.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
                when {
                    pos == RecyclerView.NO_POSITION -> null
                    dir == View.FOCUS_LEFT -> if (pos % span == 0) false else { focusAt(grid, pos - 1); true }
                    dir == View.FOCUS_RIGHT -> if (pos % span == span - 1 || pos >= items.size - 1) false else { focusAt(grid, pos + 1); true }
                    dir == View.FOCUS_UP -> if (pos < span) false else { focusAt(grid, pos - span); true }
                    else -> if (pos + span > items.size - 1) {
                        // the last full row: ▼ goes to the last poster when the row below is short, else nothing
                        val lastRowStart = (items.size - 1) / span * span
                        if (pos < lastRowStart) { focusAt(grid, items.size - 1); true } else true
                    } else { focusAt(grid, pos + span); true }
                }
            }
        }
        stack(lineZone, seedsZone, gridZone)
        zones(lineZone, lineZone, seedsZone, gridZone)

        val from = intent.getStringExtra("like_imdb")
        if (from != null) {
            // opened from a title's More like this: Like these with just that title
            like = true
            tabs.choose(1)
            status.text = "Finding titles like ${intent.getStringExtra("like_name").orEmpty()}…"
            paint()
            lifecycleScope.launch {
                val s = Tmdb.seedFor(from, intent.getStringExtra("like_type").orEmpty())
                if (s != null) { seeds.clear(); seeds.add(s); save() }
                focusGrid = true
                paint(); reload()
            }
            return
        }
        paint()
        reload()
        tabs.focus()
    }

    private lateinit var lineZone: Zone
    private lateinit var gridZone: Zone

    // ---- The choices ----

    private val years = listOf("Any year" to (0 to 0), "This year" to (thisYear() to 0), "Last 5 years" to (thisYear() - 4 to 0),
        "2020s" to (2020 to 2029), "2010s" to (2010 to 2019), "2000s" to (2000 to 2009), "1990s" to (1990 to 1999),
        "1980s" to (1980 to 1989), "Before 1980" to (0 to 1979))
    private val scores = listOf("Any score" to 0.0, "6+" to 6.0, "7+" to 7.0, "7.5+" to 7.5, "8+" to 8.0)
    private val sorts = listOf("Popular" to "popularity.desc", "Top rated" to "vote_average.desc", "Newest" to "date.desc")
    private var genres: List<Tmdb.Genre> = emptyList()

    private fun thisYear() = java.time.LocalDate.now().year

    private val browseKinds get() = listOf("Movies" to "movie", "Shows" to "tv", "Bollywood" to BOLLYWOOD)
    private val likeKinds get() = listOf("Movies & shows" to null, "Movies" to "movie", "Shows" to "tv", "Bollywood" to BOLLYWOOD)
    private fun browseKind() = if (filter.lang == "hi") BOLLYWOOD else filter.kind

    /** The summary, the picked titles and the sheet, from the choices */
    private fun paint() {
        summary.setPillText(summaryParts())
        paintSeeds()
        fillSheet()
    }

    /** Like these: "Like", each picked title with its poster (OK removes it), then + Add a title */
    private fun paintSeeds() {
        seedLine.removeAllViews()
        seedLine.visibility = if (like) View.VISIBLE else View.GONE
        if (!like) return
        if (seeds.isNotEmpty()) seedLine.addView(label("Like", 11f, Ui.MUTED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(3) })
        for (s in seeds.toList()) seedLine.addView(seedChip(s) {
            seeds.remove(s); save(); paint(); reload()
            (seedLine.getChildAt(1) ?: seedLine.getChildAt(0))?.requestFocus()
        }, seedParams())
        if (seeds.size < MAX_SEEDS) seedLine.addView(addChip(), seedParams())
    }

    private fun seedParams() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(Ui.SECOND_H)).apply { marginStart = if (seedLine.childCount == 0) 0 else dp(8) }

    private fun seedChip(s: Tmdb.Seed, remove: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(1), 0, dp(10), 0)
        background = ringed(Ui.CHIP, Ui.CHIP, 16, context)
        contentDescription = "Remove ${s.name}"
        addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = round(Ui.SURFACE_2, 3, context)
            clipToOutline = true
            load(s.poster.ifEmpty { null })
        }, LinearLayout.LayoutParams(dp(18), dp(26)))
        addView(label(s.name, 12f, bold = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(7) })
        if (s.year.isNotEmpty()) addView(label(s.year, 10f, Ui.MUTED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
        addView(label("✕", 11f, Ui.MUTED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        setOnClickListener { remove() }
        focusGrow(Ui.PILL_GROW)
    }

    /** "+ Add a title": a dashed peach outline */
    private fun addChip() = label("+ Add a title", 12f, Ui.PEACH, bold = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(11), 0, dp(11), 0)
        fun dashed(ring: Boolean) = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(if (ring) Ui.FILL_FOCUSED else Color.TRANSPARENT)
            if (ring) setStroke(dp(2), Color.WHITE) else setStroke(dp(1), Ui.PEACH, dp(3).toFloat(), dp(2).toFloat())
        }
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), dashed(true))
            addState(intArrayOf(), dashed(false))
        }
        setOnClickListener { picker.launch(android.content.Intent(this@DiscoverActivity, SearchActivity::class.java).putExtra(SearchActivity.PICK, true)) }
        focusGrow(Ui.PILL_GROW)
    }

    /** The sheet's groups: Browse has kind, genre, years, score and order; Like these only the kind */
    private fun fillSheet() {
        sheet.clear()
        if (like) {
            sheet.group("Kind", likeKinds.map { it.first }, { likeKinds[it].second == likeKind }) { i ->
                likeKind = likeKinds[i].second; changed()
            }
            return
        }
        sheet.group("Kind", browseKinds.map { it.first }, { browseKinds[it].second == browseKind() }) { i ->
            val k = browseKinds[i].second
            if (k == browseKind()) return@group
            val kind = if (k == BOLLYWOOD) "movie" else k
            if (kind != filter.kind) genres = emptyList()
            filter = filter.copy(kind = kind, lang = if (k == BOLLYWOOD) "hi" else "", genre = if (kind != filter.kind) 0 else filter.genre)
            changed(rebuild = true)
        }
        if (genres.isEmpty()) lifecycleScope.launch {
            val kind = filter.kind
            val got = Tmdb.genres(kind)
            if (got.isNotEmpty() && kind == filter.kind && !like) { genres = got; paint() }
        } else sheet.group("Genre", listOf("Any genre") + genres.map { it.name }, { if (it == 0) filter.genre == 0 else genres[it - 1].id == filter.genre }) { i ->
            filter = filter.copy(genre = if (i == 0) 0 else genres[i - 1].id); changed()
        }
        sheet.group("Years", years.map { it.first }, { years[it].second == (filter.from to filter.to) }) { i ->
            filter = filter.copy(from = years[i].second.first, to = years[i].second.second); changed()
        }
        sheet.group("Score", scores.map { it.first }, { scores[it].second == filter.score }) { i -> filter = filter.copy(score = scores[i].second); changed() }
        sheet.group("Order", sorts.map { it.first }, { sorts[it].second == filter.sort }) { i -> filter = filter.copy(sort = sorts[i].second); changed() }
    }

    /** A chip was picked: the grid behind updates at once; a new kind redraws the sheet (its genres differ) */
    private fun changed(rebuild: Boolean = false) {
        save()
        if (rebuild) { paint() } else {
            summary.setPillText(summaryParts())
        }
        reload()
    }

    private fun summaryParts(): List<String> = if (like) listOf(likeKinds.first { it.second == likeKind }.first)
        else listOfNotNull(browseKinds.first { it.second == browseKind() }.first,
            genres.firstOrNull { it.id == filter.genre }?.name,
            years.firstOrNull { it.second == (filter.from to filter.to) }?.first?.takeIf { filter.from != 0 || filter.to != 0 },
            scores.firstOrNull { it.second == filter.score }?.first?.takeIf { filter.score > 0 })


    // ---- Loading ----

    private fun reload() {
        job?.cancel()
        // a new list: coming back to the grid starts at its first poster
        if (::gridZone.isInitialized) forget(gridZone)
        // the posters on screen stay until the new ones arrive, then change in place (no blank page)
        replacing = true
        page = 1; more = false; loading = false
        hero.because = if (like && seeds.isNotEmpty()) "Because you liked ${names(seeds.map { it.name })}." else null
        if (!Tmdb.enabled) { replaceWith(emptyList()); count.text = ""; status.text = "Discover needs a TMDB key: Settings > Trakt & TMDB"; return }
        if (like) {
            if (seeds.isEmpty()) { replaceWith(emptyList()); count.text = ""; status.text = "Add up to 5 titles you liked, and Marquee finds what's like all of them"; hero.clear(); return }
            loading = true
            if (items.isEmpty()) status.text = "Finding titles like ${names(seeds.map { it.name })}…"
            job = lifecycleScope.launch {
                val got = if (likeKind == BOLLYWOOD) Tmdb.likeThese(seeds, "movie", "hi") else Tmdb.likeThese(seeds, likeKind)
                loading = false
                replaceWith(got)
                count.text = titles(got.size)
                status.text = if (got.isEmpty()) "Nothing like those: try Movies & shows" else ""
                if (focusGrid) { focusGrid = false; grid.post { focus(gridZone) } }
            }
        } else loadPage()
    }

    /** "Interstellar and Arrival", "A, B and C" */
    private fun names(n: List<String>) = if (n.size <= 1) n.joinToString() else n.dropLast(1).joinToString(", ") + " and " + n.last()

    private fun titles(n: Int) = "${java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(n)} ${if (n == 1) "title" else "titles"}"

    /** Set by reload: the next answer replaces what's shown instead of adding to it */
    private var replacing = false

    private fun replaceWith(got: List<Item>) {
        replacing = false
        val before = items.toList()
        items.clear()
        items.addAll(got)
        adapter.swapIn(before, items, { a, b -> a.id == b.id }, { a, b -> a == b })
        // the hero shows the title under the remote, or the first one
        if (grid.focusedChild == null) got.firstOrNull()?.let { hero.show(it) }
    }

    private fun loadPage() {
        loading = true
        if (items.isEmpty()) status.text = "Loading…"
        val asked = filter
        val n = page
        job = lifecycleScope.launch {
            val (got, next) = Tmdb.discover(asked, n)
            if (asked != filter || like) return@launch
            loading = false
            more = next
            page = n + 1
            if (replacing) replaceWith(got.distinctBy { it.id }) else {
                val start = items.size
                val fresh = got.filter { g -> items.none { it.id == g.id } }
                items.addAll(fresh)
                adapter.notifyItemRangeInserted(start, fresh.size)
            }
            count.text = if (items.isEmpty()) "" else titles(Tmdb.lastTotal)
            status.text = if (items.isEmpty()) "Nothing matches: try fewer filters" else ""
            // a short page can't scroll, so ask for the next straight away
            if (more && items.size < 40) loadPage()
        }
    }

    // ---- Kept on this TV ----

    private fun save() {
        val j = JSONObject().put("like", like).put("kind", filter.kind).put("genre", filter.genre).put("from", filter.from).put("to", filter.to)
            .put("score", filter.score).put("sort", filter.sort).put("lang", filter.lang).put("likeKind", likeKind ?: "")
            .put("seeds", JSONArray().apply { seeds.forEach { put(JSONObject().put("kind", it.kind).put("id", it.id).put("name", it.name).put("year", it.year).put("poster", it.poster)) } })
        prefs.edit().putString("discover", j.toString()).apply()
    }

    private fun restore() {
        val j = try { JSONObject(prefs.getString("discover", null) ?: return) } catch (_: Exception) { return }
        like = j.optBoolean("like")
        filter = Tmdb.Filter(j.optString("kind", "movie"), j.optInt("genre"), j.optInt("from"), j.optInt("to"), j.optDouble("score", 0.0), j.optString("sort", "popularity.desc"), j.optString("lang"))
        likeKind = j.optString("likeKind").ifEmpty { null }
        j.optJSONArray("seeds").objects().forEach { seeds.add(Tmdb.Seed(it.optString("kind"), it.optInt("id"), it.optString("name"), it.optString("year"), it.optString("poster"))) }
    }

    override fun onDestroy() { job?.cancel(); super.onDestroy() }

    private companion object {
        const val BOLLYWOOD = "bollywood"
        const val MAX_SEEDS = 5
        const val POSTER = 112
        const val GAP = 12
        const val ROW_GAP = 16
        const val GRID_END = 19
        /** Room above the first row for a focused poster to grow into */
        const val FOCUS_ROOM = 6
    }
}
