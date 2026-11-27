package com.notdxbi.dxbi.tv.marquee

import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Discover: a grid instead of endless rows. Browse filters movies or shows by genre, years, score and
 * order (TMDB's Discover); Like these finds titles like the ones you pick, all of them together.
 * The choices are kept on this TV for next time.
 */
class DiscoverActivity : AppCompatActivity() {
    private var like = false
    private var filter = Tmdb.Filter()
    /** In Like these: "movie", "tv", or null for both */
    private var likeKind: String? = null
    private val seeds = mutableListOf<Tmdb.Seed>()

    private val items = mutableListOf<Item>()
    private lateinit var adapter: CardsAdapter
    private lateinit var grid: RecyclerView
    private lateinit var status: TextView
    private lateinit var band: DetailsBand
    private lateinit var modes: LinearLayout
    private lateinit var chips: LinearLayout
    private lateinit var seedRow: LinearLayout
    /** One pill on the page line says what the filters are; OK or ▶ at the grid's right edge opens them in a sheet */
    private lateinit var summary: TextView
    private lateinit var sheet: LinearLayout
    private var span = 4
    private var job: Job? = null
    private var page = 1
    private var more = false
    private var loading = false
    /** Opened from More like this: the first result takes focus once it shows */
    private var focusGrid = false

    private val prefs get() = getSharedPreferences("marquee", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restore()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(dp(40), dp(24), dp(24), 0)
            clipChildren = true
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(iconButton(R.drawable.ic_mq_back, "Back").apply { setOnClickListener { finish() } }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(14) })
        top.addView(label("Discover", 26f, bold = true), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(24) })
        modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        top.addView(modes)
        summary = chip("").apply { isFocusable = true; setOnClickListener { openSheet(true) } }
        top.addView(summary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        root.addView(top)

        // the filters live in a sheet from the right, as on the title pages (Bikram, 2026-11-27: they took too much room)
        chips = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(4), dp(10), dp(4), dp(6)) }
        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundColor(Ui.SHEET)
            elevation = dp(16).toFloat()
            setPadding(dp(22), dp(24), dp(20), dp(20))
            clipChildren = false
            clipToPadding = false
            addView(label("Filter", 20f, bold = true))
            addView(vScroll(context, chips), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(keyHint("BACK", "close"), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
        seedRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; setPadding(dp(4), dp(6), dp(40), dp(6)) }
        root.addView(hScroll(this, seedRow))

        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(8), 0, dp(4)) }
        status = label("", 14f, Ui.MUTED)
        line.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(18) })
        root.addView(line)
        // the poster the remote rests on: plot, genres and cast, as on Home
        band = DetailsBand(this, "Rest on a poster to see its details here")
        root.addView(band.view)

        adapter = CardsAdapter(items, false, { band.show(it) }, { Session.open(this, it) })
        val cardW = dp(112) + dp(22)
        span = ((resources.displayMetrics.widthPixels - dp(64)) / cardW).coerceAtLeast(4)
        grid = scrollList(this).apply {
            layoutManager = GridLayoutManager(context, span)
            adapter = this@DiscoverActivity.adapter
            itemAnimator = null
            // cards scrolled up stop at the grid's top edge instead of drawing over the filters
            setPadding(dp(8), dp(12), dp(8), dp(160))
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(out: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                    out.set(dp(11), dp(8), dp(11), dp(14))
                }
            })
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val last = (rv.layoutManager as GridLayoutManager).findLastVisibleItemPosition()
                    if (!like && more && !loading && last >= items.size - span * 2) loadPage()
                }
            })
        }
        root.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val frame = FrameLayout(this)
        frame.addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        frame.addView(sheet, FrameLayout.LayoutParams(dp(330), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))
        setContentView(frame)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (sheet.visibility == View.VISIBLE) openSheet(false) else finish() }
        })

        val from = intent.getStringExtra("like_imdb")
        if (from != null) {
            // opened from a title's More like this: Like these with just that title
            like = true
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
        modes.getChildAt(if (like) 1 else 0)?.requestFocus()
    }

    private fun openSheet(open: Boolean) {
        sheet.visibility = if (open) View.VISIBLE else View.GONE
        if (open) chips.post { (0 until chips.childCount).map { chips.getChildAt(it) }.firstOrNull { it.isSelected && it.isFocusable }?.requestFocus() ?: chips.getChildAt(0)?.requestFocus() }
        else summary.requestFocus()
    }

    /** ▶ at the grid's right edge opens the filters; the sheet keeps the remote until Back */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && sheet.visibility == View.VISIBLE) {
            val f = currentFocus
            var p: View? = f
            while (p != null && p !== sheet) p = p.parent as? View
            if (p == null) { openSheet(true); return true }
            if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return true
        }
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && sheet.visibility != View.VISIBLE) {
            val card = currentFocus?.let { grid.findContainingItemView(it) }
            val at = card?.let { grid.getChildAdapterPosition(it) } ?: -1
            if (at >= 0 && (at % span == span - 1 || at == items.size - 1)) { openSheet(true); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    // ---- The choices ----

    private val years = listOf("Any year" to (0 to 0), "This year" to (thisYear() to 0), "Last 5 years" to (thisYear() - 4 to 0),
        "2020s" to (2020 to 2029), "2010s" to (2010 to 2019), "2000s" to (2000 to 2009), "1990s" to (1990 to 1999),
        "1980s" to (1980 to 1989), "Before 1980" to (0 to 1979))
    private val scores = listOf("Any score" to 0.0, "6+" to 6.0, "7+" to 7.0, "7.5+" to 7.5, "8+" to 8.0)
    private val sorts = listOf("Popular" to "popularity.desc", "Top rated" to "vote_average.desc", "Newest" to "date.desc")
    private var genres: List<Tmdb.Genre> = emptyList()

    private fun thisYear() = java.time.LocalDate.now().year

    private fun yearName() = years.firstOrNull { it.second == (filter.from to filter.to) }?.first ?: "Any year"
    private fun scoreName() = scores.firstOrNull { it.second == filter.score }?.first ?: "Any score"

    /** The mode switch, the filter chips and (in Like these) the picked titles */
    private fun paint() {
        modes.removeAllViews()
        for ((i, name) in listOf("Browse", "Like these").withIndex()) {
            modes.addView(chip(name).apply {
                isFocusable = true
                isSelected = (i == 1) == like
                setOnClickListener { if (like != (i == 1)) { like = i == 1; save(); paint(); reload(); modes.getChildAt(i)?.requestFocus() } }
            }, gap())
        }
        chips.removeAllViews()
        val kinds = if (like) listOf("Movies & shows" to null, "Movies" to "movie", "Shows" to "tv", "Bollywood" to BOLLYWOOD) else listOf("Movies" to "movie", "Shows" to "tv", "Bollywood" to BOLLYWOOD)
        val kindNow = if (like) likeKind else if (filter.lang == "hi") BOLLYWOOD else filter.kind
        for ((name, k) in kinds) chips.addView(chip(name).apply {
            isFocusable = true
            isSelected = k == kindNow
            setOnClickListener {
                if (like) likeKind = k
                else if (k == BOLLYWOOD) { if (filter.lang != "hi") { if (filter.kind != "movie") { filter = filter.copy(genre = 0); genres = emptyList() }; filter = filter.copy(kind = "movie", lang = "hi") } }
                else if (k != null && (k != filter.kind || filter.lang.isNotEmpty())) { if (k != filter.kind) genres = emptyList(); filter = filter.copy(kind = k, genre = if (k != filter.kind) 0 else filter.genre, lang = "") }
                save(); paint(); reload()
                chips.getChildAt(kinds.indexOfFirst { it.second == k })?.requestFocus()
            }
        }, gap())
        if (!like) chips.addView(pick("Genre", genres.firstOrNull { it.id == filter.genre }?.name ?: "Any genre") { pickGenre() }, gap())
        chips.addView(pick("Years", yearName()) {
            choose("Years", years.map { it.first }, years.indexOfFirst { it.second == (filter.from to filter.to) }) { i ->
                filter = filter.copy(from = years[i].second.first, to = years[i].second.second)
            }
        }, gap())
        chips.addView(pick("Score", scoreName()) {
            choose("TMDB score", scores.map { it.first }, scores.indexOfFirst { it.second == filter.score }) { i -> filter = filter.copy(score = scores[i].second) }
        }, gap())
        if (!like) chips.addView(pick("Order", sorts.firstOrNull { it.second == filter.sort }?.first ?: "Popular") {
            choose("Order", sorts.map { it.first }, sorts.indexOfFirst { it.second == filter.sort }) { i -> filter = filter.copy(sort = sorts[i].second) }
        }, gap())
        if (filter.genre != 0 || filter.from != 0 || filter.to != 0 || filter.score != 0.0 || filter.sort != "popularity.desc")
            chips.addView(chip("Clear").apply {
                isFocusable = true
                setOnClickListener { filter = Tmdb.Filter(kind = filter.kind, lang = filter.lang); save(); paint(); reload(); chips.getChildAt(0)?.requestFocus() }
            }, gap())

        // the pill: what's chosen, and its chevron that ▶ opens it
        val kindName = kinds.firstOrNull { it.second == kindNow }?.first ?: kinds.first().first
        summary.text = (listOf(kindName) + if (like) listOfNotNull(yearName().takeIf { it != "Any year" }, scoreName().takeIf { it != "Any score" })
            else listOfNotNull(genres.firstOrNull { it.id == filter.genre }?.name, yearName().takeIf { it != "Any year" }, scoreName().takeIf { it != "Any score" },
                sorts.firstOrNull { it.second == filter.sort && it.second != "popularity.desc" }?.first)).joinToString(" · ") + "  ›"
        summary.isSelected = filter.genre != 0 || filter.from != 0 || filter.to != 0 || filter.score != 0.0
        seedRow.removeAllViews()
        (seedRow.parent as View).visibility = if (like) View.VISIBLE else View.GONE
        if (like) {
            seedRow.addView(label(if (seeds.isEmpty()) "Pick titles you liked:" else "Like:", 14f, Ui.MUTED, bold = true), gap())
            for (s in seeds.toList()) seedRow.addView(chip("${s.name}${if (s.year.isNotEmpty()) " (${s.year})" else ""}  ✕").apply {
                isFocusable = true
                contentDescription = "Remove ${s.name}"
                setOnClickListener { seeds.remove(s); save(); paint(); reload(); seedRow.getChildAt(1)?.requestFocus() }
            }, gap())
            if (seeds.size < 5) seedRow.addView(chip("+ Add a title").apply { isFocusable = true; setOnClickListener { addSeed() } }, gap())
        }
    }

    private fun gap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10); bottomMargin = dp(8) }

    private fun pick(what: String, now: String, open: () -> Unit) = chip("$now ▾").apply {
        isFocusable = true
        contentDescription = "$what: $now"
        setOnClickListener { open() }
    }

    /** A list to pick one from; the choice reloads the grid */
    private fun choose(title: String, names: List<String>, now: Int, chosen: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(names.toTypedArray(), now) { d, i -> d.dismiss(); chosen(i); save(); paint(); reload() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pickGenre() {
        lifecycleScope.launch {
            if (genres.isEmpty()) genres = Tmdb.genres(filter.kind)
            val names = listOf("Any genre") + genres.map { it.name }
            choose("Genre", names, (genres.indexOfFirst { it.id == filter.genre } + 1).coerceAtLeast(0)) { i ->
                filter = filter.copy(genre = if (i == 0) 0 else genres[i - 1].id)
            }
        }
    }

    /** Type a name (with the Google TV app's keyboard, or the remote), then pick the right one */
    private fun addSeed() {
        val input = EditText(this).apply {
            hint = "A movie or show you liked"
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            isSingleLine = true
        }
        val box = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        val d = AlertDialog.Builder(this).setTitle("Add a title").setView(box)
            .setPositiveButton("Search") { _, _ -> findSeed(input.text.toString()) }
            .setNegativeButton("Cancel", null).create()
        input.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_SEARCH) { d.dismiss(); findSeed(input.text.toString()); true } else false }
        d.show()
        input.requestFocus()
    }

    private fun findSeed(text: String) {
        if (text.isBlank()) return
        lifecycleScope.launch {
            status.text = "Looking for “$text”…"
            val found = Tmdb.findSeeds(text)
            status.text = ""
            if (found.isEmpty()) { status.text = "Nothing found for “$text”"; return@launch }
            val names = found.map { "${it.name}${if (it.year.isNotEmpty()) " (${it.year})" else ""} · ${if (it.kind == "movie") "Movie" else "Show"}" }
            AlertDialog.Builder(this@DiscoverActivity).setTitle("Which one?")
                .setItems(names.toTypedArray()) { _, i ->
                    val s = found[i]
                    if (seeds.none { it.kind == s.kind && it.id == s.id }) seeds.add(s)
                    save(); paint(); reload()
                    seedRow.getChildAt(seedRow.childCount - 1)?.requestFocus()
                }
                .setNegativeButton("Cancel", null).show()
        }
    }

    // ---- Loading ----

    private fun reload() {
        job?.cancel()
        // the posters on screen stay until the new ones arrive, then change in place (no blank page)
        replacing = true
        page = 1; more = false; loading = false
        if (!Tmdb.enabled) { replaceWith(emptyList()); status.text = "Discover needs a TMDB key: Settings > Trakt & TMDB"; return }
        if (like) {
            if (seeds.isEmpty()) { replaceWith(emptyList()); status.text = "Add one or more titles, and Marquee finds what's like all of them"; return }
            loading = true
            status.text = "Finding titles like ${seeds.joinToString(", ") { it.name }}…"
            job = lifecycleScope.launch {
                val got = (if (likeKind == BOLLYWOOD) Tmdb.likeThese(seeds, "movie", "hi") else Tmdb.likeThese(seeds, likeKind)).filter(::passes)
                loading = false
                replaceWith(got)
                status.text = if (got.isEmpty()) "Nothing like those passed the filters" else "${got.size} titles, most alike first"
                if (focusGrid) { focusGrid = false; grid.post { grid.getChildAt(0)?.requestFocus() ?: modes.getChildAt(1)?.requestFocus() } }
            }
        } else loadPage()
    }

    /** Year and score filters, for Like these (TMDB's Discover applies them itself) */
    private fun passes(i: Item): Boolean {
        val y = i.year.take(4).toIntOrNull()
        if (filter.from > 0 && (y == null || y < filter.from)) return false
        if (filter.to > 0 && (y == null || y > filter.to)) return false
        if (filter.score > 0 && (i.rating.toDoubleOrNull() ?: 0.0) < filter.score) return false
        return true
    }

    /** Set by reload: the next answer replaces what's shown instead of adding to it */
    private var replacing = false

    private fun replaceWith(got: List<Item>) {
        replacing = false
        val before = items.toList()
        items.clear()
        items.addAll(got)
        adapter.swapIn(before, items, { a, b -> a.id == b.id }, { a, b -> a == b })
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
            status.text = when {
                items.isEmpty() -> "Nothing matches: try fewer filters"
                else -> "${if (filter.lang == "hi") "Bollywood" else if (filter.kind == "movie") "Movies" else "Shows"} · ${listOfNotNull(genres.firstOrNull { it.id == filter.genre }?.name, yearName().takeIf { filter.from != 0 || filter.to != 0 }, scoreName().takeIf { filter.score > 0 }?.let { "score $it" }).joinToString(" · ").ifEmpty { "everything" }}"
            }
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

    private companion object { const val BOLLYWOOD = "bollywood" }
}
