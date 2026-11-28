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
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Discover, as in the UI system (Bikram, 2026-11-27): the browse frame with a page line ("Discover",
 * the Browse | Like these tabs, the filter summary, the count), the hero, and rows of posters, the
 * same rows as Home (Bikram, 2026-11-28: "same polish and similar rows").
 * Browse filters TMDB's Discover by kind, genre, years and score, in three rows: Popular, Top rated
 * and Newest. Like these finds titles like all the ones picked (up to 5), then one row like each of
 * them; its only filter is the kind. The filters are a sheet from the
 * right (▶ at a row's end, or OK or ▶ on the summary). The choices are kept on this TV.
 */
class DiscoverActivity : PageActivity() {
    override val area = "discover"

    private var like = false
    private var filter = Tmdb.Filter()
    /** In Like these: "movie", "tv", BOLLYWOOD, or null for both */
    private var likeKind: String? = null
    private val seeds = mutableListOf<Tmdb.Seed>()

    private val rows = RowsAdapter({ hero.show(it) }, { Session.open(this, it) })
    private lateinit var list: RecyclerView
    private lateinit var hero: Hero
    private lateinit var tabs: Tabs
    private lateinit var summary: TextView
    private lateinit var count: TextView
    private lateinit var seedLine: LinearLayout
    private lateinit var status: TextView
    private lateinit var sheet: Sheet
    private var job: Job? = null
    /** Opened from More like this: the first result takes focus once it shows */
    private var focusRows = false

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
            // the other tab's rows go at once: nothing from Like these stays under Browse (or back), so the
            // remote can never land on rows that are about to be replaced (Bikram, 2026-11-28)
            replaceWith(emptyList()); hero.clear(); count.text = ""
            save(); paint(); reload()
        }
        summary = pill(emptyList(), icon = R.drawable.ic_mq_filter).apply { setOnClickListener { openSheet(sheet) } }
        count = label("", 11f, Ui.MUTED)
        val line = PageLine(this).add(pageTitle("Discover")).add(tabs.view).add(summary).add(count, push = true)

        seedLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }

        hero = Hero(this, tmdbScore = true)
        // the same rows as Home: same posters, same docking, same room under the last row
        list = rowsList(this, rows)
        // what the page is doing ("Loading…", "Nothing matches") shows where the rows start
        status = statusLabel()
        val body = FrameLayout(this).apply {
            addView(list, match())
            addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Ui.EDGE - Ui.RAIL) })
        }
        setFrame(browseLayout(line, hero, body, seedLine))

        sheet = Sheet(this, "Filter titles")
        addSheet(sheet)
        // the zones (nav-spec.md): page line over the picked titles over the rows; ▶ at the line's end or a row's end opens the filters
        lineZone = zone("line", line.view) { right = Exit.ToSheet; sheet = { this@DiscoverActivity.sheet }; entry = { tabs.view.let { t -> (0 until t.childCount).map { t.getChildAt(it) }.firstOrNull { it.isSelected } ?: t } } }
        val seedsZone = zone("seeds", seedLine)
        rowsArea = rowsZone("rows", list) {
            right = Exit.ToSheet
            sheet = { this@DiscoverActivity.sheet }
        }
        stack(lineZone, seedsZone, rowsArea)
        zones(lineZone, lineZone, seedsZone, rowsArea)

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
                focusRows = true
                paint(); reload()
            }
            return
        }
        paint()
        reload()
        tabs.focus()
    }

    private lateinit var lineZone: Zone
    private lateinit var rowsArea: Zone

    // ---- The choices ----

    private val years = listOf("Any year" to (0 to 0), "This year" to (thisYear() to 0), "Last 5 years" to (thisYear() - 4 to 0),
        "2020s" to (2020 to 2029), "2010s" to (2010 to 2019), "2000s" to (2000 to 2009), "1990s" to (1990 to 1999),
        "1980s" to (1980 to 1989), "Before 1980" to (0 to 1979))
    private val scores = listOf("Any score" to 0.0, "6+" to 6.0, "7+" to 7.0, "7.5+" to 7.5, "8+" to 8.0)
    /** Browse's rows: the same filter in three orders */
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
        // nothing picked yet: what this is for, next to the chip that starts it
        if (seeds.isEmpty()) seedLine.addView(label("Add up to 5 titles you liked, and Marquee finds what's like all of them", 12f, Ui.MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) })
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
    }

    /** A chip was picked: the rows behind update at once; a new kind redraws the sheet (its genres differ) */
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
        // new rows: coming back to them starts at the first poster
        if (::rowsArea.isInitialized) forget(rowsArea)
        hero.because = if (like && seeds.isNotEmpty()) "Because you liked ${names(seeds.map { it.name })}." else null
        if (!Tmdb.enabled) { replaceWith(emptyList()); count.text = ""; status.text = "Discover needs a TMDB key: Settings > Trakt & TMDB"; return }
        if (like && seeds.isEmpty()) { replaceWith(emptyList()); count.text = ""; status.text = ""; hero.clear(); return }
        // the rows on screen stay until the new ones arrive, then change in place, row by row (no blank page)
        if (rows.rows.isEmpty()) status.text = if (like) "Finding titles like ${names(seeds.map { it.name })}…" else "Loading…"
        job = lifecycleScope.launch { if (like) loadLike() else loadBrowse() }
    }

    /** Like these: what's like all of them first, then a row like each one */
    private suspend fun loadLike() = coroutineScope {
        val kind = if (likeKind == BOLLYWOOD) "movie" else likeKind
        val lang = if (likeKind == BOLLYWOOD) "hi" else ""
        val asked = buildList {
            if (seeds.size > 1) add("Like all of these" to seeds.toList())
            seeds.forEach { add("Like ${it.name}" to listOf(it)) }
        }.map { (title, s) -> title to async { Tmdb.likeThese(s, kind, lang) } }
        val fresh = mutableListOf<Row>()
        for ((title, answer) in asked) {
            val got = answer.await()
            if (got.isNotEmpty()) { fresh.add(Row(title, got)); replaceWith(fresh.toList(), partial = true) }
        }
        replaceWith(fresh)
        count.text = titles(fresh.flatMap { it.items }.distinctBy { it.id }.size)
        status.text = if (fresh.isEmpty()) "Nothing like those: try Movies & shows" else ""
        if (focusRows) { focusRows = false; list.post { focus(rowsArea) } }
    }

    /** Browse: the filter in three orders, two pages each; Popular first, since it gives the count */
    private suspend fun loadBrowse() = coroutineScope {
        val asked = filter
        suspend fun two(f: Tmdb.Filter): List<Item> {
            val (first, more) = Tmdb.discover(f, 1)
            val total = if (f.sort == "popularity.desc") Tmdb.lastTotal else -1
            val second = if (more) Tmdb.discover(f, 2).first else emptyList()
            if (total >= 0) count.text = if (first.isEmpty()) "" else titles(total)
            return (first + second).distinctBy { it.id }
        }
        val answers = sorts.mapIndexed { i, (title, sort) ->
            title to async { if (i > 0) delay(150); two(asked.copy(sort = sort)) }
        }
        val fresh = mutableListOf<Row>()
        for ((title, answer) in answers) {
            val got = answer.await()
            if (asked != filter || like) return@coroutineScope
            if (got.isNotEmpty()) { fresh.add(Row(title, got)); replaceWith(fresh.toList(), partial = true) }
        }
        replaceWith(fresh)
        if (fresh.isEmpty()) count.text = ""
        status.text = if (fresh.isEmpty()) "Nothing matches: try fewer filters" else ""
    }

    /** "Interstellar and Arrival", "A, B and C" */
    private fun names(n: List<String>) = if (n.size <= 1) n.joinToString() else n.dropLast(1).joinToString(", ") + " and " + n.last()

    private fun titles(n: Int) = "${java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(n)} ${if (n == 1) "title" else "titles"}"

    /** New rows in place of the old ones; [partial]: more are coming, so the old ones still to be replaced stay */
    private fun replaceWith(got: List<Row>, partial: Boolean = false) {
        val before = rows.rows.toList()
        val next = if (partial) got + before.filter { o -> got.none { it.title == o.title } } else got
        rows.rows.clear()
        rows.rows.addAll(next)
        rows.swapIn(before, next, { a, b -> a.title == b.title }, { a, b -> a.items.map { it.id } == b.items.map { it.id } })
        // the hero shows the title under the remote, or the first one
        if (list.focusedChild == null) next.firstOrNull()?.items?.firstOrNull()?.let { hero.show(it) }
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
    }
}
