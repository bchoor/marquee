package dev.icaruslab.marquee.marquee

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
import dev.icaruslab.marquee.R
import dev.icaruslab.marquee.marquee.skin.modern.ModernDiscover
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Discover, as in the UI system: the browse frame with a page line ("Discover",
 * the Browse | Like these tabs, the filter summary, the count), the hero, and rows of posters, the
 * same rows as Home.
 * Browse filters TMDB's Discover by kind, genre, years and score, in three rows: Popular, Top rated
 * and Newest. Like these finds titles like all the ones picked (up to 5) and shows them as one grid, best
 * match first, with no filter. Browse's filters are a sheet from the
 * right (▶ at a row's end, or OK or ▶ on the summary). The choices are kept on this TV.
 * The filter framework: Kind and Genre are multi-select (nothing ticked is all,
 * the ticked ones an include list), like the Sources filter; Years and Score are single options whose
 * first chip, "Any year" / "Any score", is the catch-all and the start.
 * Studio (2026-12-03) narrows Browse to a service's originals: its TMDB networks for shows, its
 * production companies for films; multi-select like Genre.
 */
class DiscoverActivity : PageActivity() {
    override val area = "discover"

    private var like = false
    /** Years and score (its kind and genre are set per query from the ticks below) */
    private var filter = Tmdb.Filter()
    /** Browse: the kinds and genres ticked (by name); none ticked is all */
    private var kinds: Set<String> = emptySet()
    private var genreTicks: Set<String> = emptySet()
    private var studioTicks: Set<String> = emptySet()
    /** Modern's Industry: the groups ticked, by name; none = any industry (no language asked), several = any of them */
    private var industries: Set<String> = emptySet()
    private val tokens get() = skin.filterTokens
    private val seeds = mutableListOf<Tmdb.Seed>()

    private val rows = RowsAdapter({ hero.show(it) }, { Session.open(this, it) }, skinOf = { skin })
    private lateinit var list: RecyclerView
    private lateinit var hero: dev.icaruslab.marquee.marquee.skin.HeroPart
    private lateinit var tabs: Tabs
    private lateinit var summary: TextView
    private lateinit var count: TextView
    private lateinit var seedLine: LinearLayout
    /** Modern Browse: the filter tokens, on the page line's right end */
    private lateinit var tokenLine: LinearLayout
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
            // remote can never land on rows that are about to be replaced
            replaceWith(emptyList()); hero.clear(); count.text = ""
            save(); paint(); reload()
        }
        summary = pill(emptyList(), icon = R.drawable.ic_mq_filter).apply { setOnClickListener { openSheet(sheet) } }
        if (tokens) summary.setPillText(listOf("+ Add filter"))
        count = label("", 11f, Ui.MUTED).also { if (tokens) ModernDiscover.chipLook(it) }
        // Modern Browse: the filters set sit on the page line itself, at its right end, so the rows keep the room
        tokenLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        val line = PageLine(this).add(pageTitle("Discover")).add(tabs.view).add(summary)
            .apply { if (tokens) add(tokenLine, push = true).add(count) else add(count, push = true) }

        seedLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }

        hero = skin.hero(this)  // IMDb, like every other screen
        // the same rows as Home: same posters, same docking, same room under the last row
        list = rowsList(this, rows)
        // what the page is doing ("Loading…", "Nothing matches") shows where the rows start
        status = statusLabel()
        val body = FrameLayout(this).apply {
            addView(list, match())
            addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Ui.EDGE - Ui.RAIL) })
        }
        setFrame(skin.browse(this, line, hero, body, seedLine))

        sheet = Sheet(this, if (tokens) "Add filter" else "Filter titles")
        addSheet(sheet)
        // the zones (nav-spec.md): page line over the picked titles over the rows; ▶ at the line's end or a row's end opens the filters
        lineZone = zone("line", line.view) { right = Exit.ToSheet; sheet = { if (like) null else this@DiscoverActivity.sheet }; entry = { tabs.view.let { t -> (0 until t.childCount).map { t.getChildAt(it) }.firstOrNull { it.isSelected } ?: t } } }
        val seedsZone = zone("seeds", seedLine)
        rowsArea = rowsZone("rows", list) {
            right = Exit.ToSheet
            sheet = { if (like) null else this@DiscoverActivity.sheet }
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

    private val years = listOf("Any year" to (0 to 0), "This year" to (thisYear() to 0), "Last year" to (thisYear() - 1 to thisYear() - 1),
        "Last 3 years" to (thisYear() - 2 to 0), "Last 5 years" to (thisYear() - 4 to 0), "Last 10 years" to (thisYear() - 9 to 0),
        "2020s" to (2020 to 2029), "2010s" to (2010 to 2019), "2000s" to (2000 to 2009), "1990s" to (1990 to 1999),
        "1980s" to (1980 to 1989), "Before 1980" to (0 to 1979))
    private val scores = listOf("Any score" to 0.0, "6+" to 6.0, "7+" to 7.0, "7.5+" to 7.5, "8+" to 8.0)
    /** Browse's rows: the same filter in three orders */
    private val sorts = listOf("Popular" to "popularity.desc", "Top rated" to "vote_average.desc", "Newest" to "date.desc")

    private fun thisYear() = java.time.LocalDate.now().year

    private var movieGenres: List<Tmdb.Genre> = emptyList()
    private var tvGenres: List<Tmdb.Genre> = emptyList()

    /**
     * What Browse asks TMDB for, from the ticked kinds: films (any language) for Movies, Hindi films for
     * Bollywood alone (Movies already has them), shows for Shows; nothing ticked asks for films and shows.
     */
    /** The ticked industries' TMDB original languages, joined for "any of them"; "" any language */
    private val industry get() = ModernDiscover.INDUSTRIES.filter { it.first in industries }.joinToString("|") { it.second }

    private fun queries(): List<Pair<String, String>> = buildList {
        val all = kinds.isEmpty()
        if (all || MOVIES in kinds) add("movie" to industry) else if (BOLLYWOOD in kinds) add("movie" to "hi")
        if (all || SHOWS in kinds) add("tv" to industry)
    }

    private fun genresOf(kind: String) = if (kind == "movie") movieGenres else tvGenres

    /** The Genre chips: every genre of the kinds asked for, by name (films and shows share most), A to Z */
    private fun genreOptions(): List<String> = queries().map { it.first }.distinct().flatMap { genresOf(it).map { g -> g.name } }.distinct().sorted()

    /** The TMDB ids of the ticked genres in [kind], joined for "any of them"; null when ticks match none there */
    private fun genreIds(kind: String): String? {
        if (genreTicks.isEmpty()) return ""
        return genresOf(kind).filter { it.name in genreTicks }.joinToString("|") { it.id.toString() }.ifEmpty { null }
    }

    /** The TMDB ids of the ticked studios in [kind] (networks for shows, companies for films); null when none has any there */
    private fun studioIds(kind: String): String? {
        if (studioTicks.isEmpty()) return ""
        return STUDIOS.filter { it.name in studioTicks }.flatMap { if (kind == "tv") it.networks else it.companies }
            .distinct().joinToString("|").ifEmpty { null }
    }

    private fun genresLoaded() = queries().all { genresOf(it.first).isNotEmpty() }

    /** The summary, the picked titles and the sheet, from the choices */
    private fun paint() {
        // Like these has nothing to filter: one grid of what is like the picks
        summary.visibility = if (like) View.GONE else View.VISIBLE
        paintSummary()
        paintSeeds()
        fillSheet()
    }

    /** Like these: "Like", each picked title with its poster (OK removes it), then + Add a title */
    private fun paintSeeds() {
        seedLine.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        seedLine.visibility = if (like) View.VISIBLE else View.GONE
        tokenLine.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        tokenLine.visibility = if (tokens && !like) View.VISIBLE else View.GONE
        if (!like) { if (tokens) paintTokens(); return }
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

    /** Modern Browse: one token per filter set; OK removes it and the rows reload */
    private fun paintTokens() {
        val all = buildList<Pair<String, () -> Unit>> {
            kinds.forEach { k -> add(k to { kinds = kinds - k; changed(rebuild = true) }) }
            ModernDiscover.INDUSTRIES.map { it.first }.filter { it in industries }.forEach { n -> add(n to { industries = industries - n; changed(rebuild = true) }) }
            genreTicks.sorted().forEach { g -> add(g to { genreTicks = genreTicks - g; changed(rebuild = true) }) }
            studioTicks.sorted().forEach { st -> add(st to { studioTicks = studioTicks - st; changed(rebuild = true) }) }
            years.firstOrNull { it.second == (filter.from to filter.to) && (filter.from != 0 || filter.to != 0) }?.let { y -> add(y.first to { filter = filter.copy(from = 0, to = 0); changed(rebuild = true) }) }
            scores.firstOrNull { it.second == filter.score && filter.score > 0 }?.let { r -> add("Rating ${r.first}" to { filter = filter.copy(score = 0.0); changed(rebuild = true) }) }
        }
        for ((name, remove) in all) tokenLine.addView(ModernDiscover.token(this, name) {
            remove(); (tokenLine.getChildAt(0)?.takeIf { it.isFocusable } ?: summary).requestFocus()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (tokenLine.childCount > 0) marginStart = dp(6) })
        if (all.isEmpty()) tokenLine.addView(ModernDiscover.noFilters(this))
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

    /** The sheet's groups: Browse has kind, genre, years and score; Like these has none */
    private fun fillSheet() {
        sheet.clear()
        if (like) return
        if (tokens) { fillTokenSheet(); return }
        sheet.multi("Kind", KINDS, { kinds }) { now ->
            kinds = now
            // genres the new kinds don't have go: a tick you can't see never filters
            if (genresLoaded()) genreTicks = genreTicks.intersect(genreOptions().toSet())
            changed(rebuild = true)
        }
        if (!genresLoaded()) lifecycleScope.launch {
            val m = Tmdb.genres("movie")
            val t = Tmdb.genres("tv")
            if (m.isNotEmpty() && t.isNotEmpty()) { movieGenres = m; tvGenres = t; if (!like) paint() }
        } else {
            val options = genreOptions()
            sheet.multi("Genre", options, { genreTicks }) { now -> genreTicks = now; changed() }
        }
        sheet.multi("Studio", STUDIOS.map { it.name }, { studioTicks }) { now -> studioTicks = now; changed() }
        sheet.single("Years", years.map { it.first }, { years.indexOfFirst { it.second == (filter.from to filter.to) }.coerceAtLeast(0) }) { i ->
            filter = filter.copy(from = years[i].second.first, to = years[i].second.second); changed()
        }
        sheet.single("Score", scores.map { it.first }, { scores.indexOfFirst { it.second == filter.score }.coerceAtLeast(0) }) { i ->
            filter = filter.copy(score = scores[i].second); changed()
        }
    }

    /** Modern's Add filter panel: Type, Industry, Genre, Studio, Years, Rating; picking a chip adds its token */
    private fun fillTokenSheet() {
        val type = listOf(MOVIES, SHOWS)
        sheet.multi("Type", type, { kinds }) { now ->
            kinds = now
            if (genresLoaded()) genreTicks = genreTicks.intersect(genreOptions().toSet())
            changed(rebuild = true)
        }
        val inds = ModernDiscover.INDUSTRIES
        // none ticked is any industry; ticking several finds titles of any of them
        sheet.multi("Industry", inds.map { it.first }, { industries }) { now -> industries = now; changed(rebuild = true) }
        if (!genresLoaded()) lifecycleScope.launch {
            val m = Tmdb.genres("movie")
            val t = Tmdb.genres("tv")
            if (m.isNotEmpty() && t.isNotEmpty()) { movieGenres = m; tvGenres = t; if (!like) paint() }
        } else sheet.multi("Genre", genreOptions(), { genreTicks }) { now -> genreTicks = now; changed(rebuild = true) }
        sheet.multi("Studio", STUDIOS.map { it.name }, { studioTicks }) { now -> studioTicks = now; changed(rebuild = true) }
        sheet.single("Years", years.map { it.first }, { years.indexOfFirst { it.second == (filter.from to filter.to) }.coerceAtLeast(0) }) { i ->
            filter = filter.copy(from = years[i].second.first, to = years[i].second.second); changed(rebuild = true)
        }
        sheet.single("Rating", scores.map { it.first }, { scores.indexOfFirst { it.second == filter.score }.coerceAtLeast(0) }) { i ->
            filter = filter.copy(score = scores[i].second); changed(rebuild = true)
        }
    }

    /** A chip was picked: the rows behind update at once; a new kind redraws the sheet (its genres differ) */
    private fun changed(rebuild: Boolean = false) {
        save()
        if (rebuild) paint() else paintSummary()
        reload()
    }

    /** The summary pill: what's ticked or chosen in each group, "All" when nothing narrows the titles */
    private fun paintSummary() {
        if (tokens || like) return
        val parts = listOfNotNull(KINDS.filter { it in kinds }.joinToString("/").ifEmpty { null },
                genreTicks.sorted().joinToString("/").ifEmpty { null },
                STUDIOS.map { it.name }.filter { it in studioTicks }.joinToString("/").ifEmpty { null },
                years.firstOrNull { it.second == (filter.from to filter.to) }?.first?.takeIf { filter.from != 0 || filter.to != 0 },
                scores.firstOrNull { it.second == filter.score }?.first?.takeIf { filter.score > 0 })
        summary.setPillText(parts.ifEmpty { listOf("All") }, on = parts.isNotEmpty())
    }


    // ---- Loading ----

    private fun reload() {
        job?.cancel()
        // new rows: coming back to them starts at the first poster
        if (::rowsArea.isInitialized) forget(rowsArea)
        if (!Tmdb.enabled) { replaceWith(emptyList()); count.text = ""; status.text = "Discover needs a TMDB key: Settings > Trakt & TMDB"; return }
        if (like && seeds.isEmpty()) { replaceWith(emptyList()); count.text = ""; status.text = ""; hero.clear(); return }
        // the rows on screen stay until the new ones arrive, then change in place, row by row (no blank page)
        if (rows.rows.isEmpty()) status.text = if (like) "Finding titles like ${names(seeds.map { it.name })}…" else "Loading…"
        job = lifecycleScope.launch { if (like) loadLike() else loadBrowse() }
    }

    /** Like these: one grid of what is like the picks, best match first (a run of rows, like My List's grids) */
    private suspend fun loadLike() {
        val found = Tmdb.likeThese(seeds.toList())
        val widthDp = (if (list.width > 0) list.width / resources.displayMetrics.density else resources.configuration.screenWidthDp - Ui.RAIL.toFloat()).toInt()
        // the rows list starts at the rail, its cards 16 dp in, 48 dp kept at the end
        val cols = ((widthDp - 16 - 48) / skin.posterStep(true)).coerceAtLeast(1)
        val grid = found.chunked(cols).mapIndexed { i, line -> Row(if (i == 0) "Like these" else "Like these ${i + 1}", line, heading = i == 0, count = found.size) }
        replaceWith(grid)
        count.text = titles(found.size)
        status.text = if (grid.isEmpty()) "Nothing like those" else ""
        if (focusRows) { focusRows = false; list.post { focus(rowsArea) } }
    }

    /** Browse: the filter in three orders, two pages each, films and shows taken in turn; Popular gives the count */
    private suspend fun loadBrowse() = coroutineScope {
        // genres first (their ids differ between films and shows)
        if (genreTicks.isNotEmpty() && !genresLoaded()) { movieGenres = Tmdb.genres("movie"); tvGenres = Tmdb.genres("tv") }
        val asked = filter
        val ticks = Triple(kinds, genreTicks, studioTicks)
        // each kind asked for, with its genre and studio ids; a kind none of the ticked genres or studios has is left out
        val each = queries().mapNotNull { (kind, lang) ->
            val g = genreIds(kind) ?: return@mapNotNull null
            val st = studioIds(kind) ?: return@mapNotNull null
            asked.copy(kind = kind, lang = lang, genre = g, studio = st)
        }
        suspend fun two(f: Tmdb.Filter): Tmdb.Page {
            val first = Tmdb.discover(f, 1)
            val second = if (first.more) Tmdb.discover(f, 2).items else emptyList()
            return Tmdb.Page(first.items + second, false, first.total)
        }
        // the profile's taste (Trakt): with no language picked, each row also asks for the languages it watches most,
        // so the row can follow its mix; none when not signed in or a language is picked
        val taste = Taste.now
        val tasteLangs = if (each.any { it.lang.isNotEmpty() }) emptyList() else Taste.languages(taste)
        val answers = sorts.mapIndexed { i, (title, sort) ->
            title to each.map { f -> async { if (i > 0) delay(150); two(f.copy(sort = sort)) } } + // why: the 150 ms stagger (as before) spreads TMDB calls out; it orders nothing
                tasteLangs.flatMap { (l, _) -> each.map { f -> async { if (i > 0) delay(150); two(f.copy(sort = sort, lang = l)) } } } // why: same stagger as the row's own calls
        }
        val fresh = mutableListOf<Row>()
        // Trakt's own picks for the profile that fit the filter, as the first row
        val picks = forYou(each)
        if (picks.isNotEmpty()) { fresh.add(Row(FOR_YOU, picks)); replaceWith(fresh.toList(), partial = true) }
        for ((title, parts) in answers) {
            val all = parts.awaitAll()
            if (asked != filter || ticks != Triple(kinds, genreTicks, studioTicks) || like) return@coroutineScope
            val got = all.take(each.size)
            if (title == sorts[0].first) count.text = got.sumOf { it.total }.let { if (it == 0) "" else titles(it) }
            val base = mix(got.map { it.items })
            val items = if (tasteLangs.isEmpty()) base
                else byTaste(base, tasteLangs.mapIndexed { k, l -> l to mix(all.drop(each.size * (k + 1)).take(each.size).map { it.items }) }, picks)
            if (items.isNotEmpty()) { fresh.add(Row(title, items)); replaceWith(fresh.toList(), partial = true) }
        }
        replaceWith(fresh)
        if (fresh.isEmpty()) count.text = ""
        status.text = if (fresh.isEmpty()) "Nothing matches: try fewer filters" else ""
    }

    /** Trakt's picks for the profile, read once per page */
    private var traktPicks: List<Item>? = null

    /** Trakt's picks that pass the filter's kinds, languages and genres; empty when not signed in to Trakt */
    private suspend fun forYou(each: List<Tmdb.Filter>): List<Item> {
        if (!Trakt.signedIn || each.isEmpty()) return emptyList()
        val all = traktPicks ?: (try { Trakt.forYou() } catch (err: Exception) { LogFile.failed("DiscoverActivity.forYou", err); emptyList() }).also { traktPicks = it } // why: no answer leaves the row out
        val types = each.map { if (it.kind == "movie") "movie" else "series" }.toSet()
        val langs = each.flatMap { it.lang.split('|') }.filter { it.isNotEmpty() }.toSet()
        val genres = genreTicks.map(Taste::key).toSet()
        return all.filter { it.type in types && (langs.isEmpty() || it.lang in langs) && (genres.isEmpty() || it.genres.any { g -> Taste.key(g) in genres }) }
    }

    /**
     * A row in the profile's taste: its languages in turn, each as often as its share of what the profile watched,
     * every [FRESH_EVERY]th card one from outside them (the row's own order otherwise). Nothing is left out: once a
     * language runs out the others fill in. Titles already in [skip] (the For you row) are left out.
     */
    private fun byTaste(base: List<Item>, langs: List<Pair<Pair<String, Double>, List<Item>>>, skip: List<Item>): List<Item> {
        val mine = langs.map { it.first.first }.toSet()
        val pools = langs.map { (l, items) -> l to ArrayDeque(items + base.filter { it.lang == l.first }) }
        val others = ArrayDeque(base.filter { it.lang !in mine })
        val used = skip.map { it.id }.toHashSet()
        val taken = IntArray(pools.size)
        val out = mutableListOf<Item>()
        fun next(q: ArrayDeque<Item>): Item? { while (q.isNotEmpty()) { val it = q.removeFirst(); if (used.add(it.id)) return it }; return null }
        while (true) {
            val pick = if ((out.size + 1) % FRESH_EVERY == 0) next(others)?.copy(subtitle = FRESH) else null
            val got = pick ?: pools.indices.sortedBy { taken[it] / pools[it].first.second }.firstNotNullOfOrNull { k -> next(pools[k].second)?.also { taken[k]++ } }
                ?: next(others) ?: break
            out += got
        }
        return out
    }

    /** Films and shows taken in turn, so neither crowds the other out of a row */
    private fun mix(lists: List<List<Item>>): List<Item> = buildList {
        val longest = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) lists.forEach { l -> l.getOrNull(i)?.let { add(it) } }
    }.distinctBy { it.id }

    /** "Interstellar and Arrival", "A, B and C" */
    private fun names(n: List<String>) = if (n.size <= 1) n.joinToString() else n.dropLast(1).joinToString(", ") + " and " + n.last()

    private fun titles(n: Int) = "${java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(n)} ${if (n == 1) "title" else "titles"}"

    /** New rows in place of the old ones; [partial]: more are coming, so the old ones still to be replaced stay */
    private fun replaceWith(got: List<Row>, partial: Boolean = false) {
        val before = rows.rows.toList()
        val next = if (partial) got + before.filter { o -> got.none { it.title == o.title } } else got
        rows.rows.clear()
        rows.rows.addAll(next)
        rows.swapIn(before, next, Row::title)
        // the first row to arrive takes the place of "Loading…", which would otherwise sit on its title
        if (next.isNotEmpty()) status.text = ""
        // the hero shows the title under the remote, or the first one
        if (list.focusedChild == null) next.firstOrNull()?.items?.firstOrNull()?.let { hero.show(it) }
    }

    // ---- Kept on this TV ----

    private fun save() {
        // new keys for the ticks (2026-11-29), so every TV starts on All
        val j = JSONObject().put("like", like).put("from", filter.from).put("to", filter.to).put("score", filter.score)
            .put("kinds2", JSONArray(kinds.toList())).put("genres2", JSONArray(genreTicks.toList())).put("studios", JSONArray(studioTicks.toList())).put("industries", JSONArray(industries.toList()))
            .put("seeds", JSONArray().apply { seeds.forEach { put(JSONObject().put("kind", it.kind).put("id", it.id).put("name", it.name).put("year", it.year).put("poster", it.poster)) } })
        prefs.edit().putString("discover", j.toString()).apply()
    }

    private fun restore() {
        val j = try { JSONObject(prefs.getString("discover", null) ?: return) } catch (err: Exception) { LogFile.failed("DiscoverActivity.restore", err); return } // why: an unreadable value reads as the default
        like = j.optBoolean("like")
        filter = Tmdb.Filter(from = j.optInt("from"), to = j.optInt("to"), score = j.optDouble("score", 0.0))
        fun names(key: String) = j.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty()
        kinds = names("kinds2").intersect(KINDS.toSet())
        genreTicks = names("genres2")
        studioTicks = names("studios").intersect(STUDIOS.map { it.name }.toSet())
        industries = names("industries").intersect(ModernDiscover.INDUSTRIES.map { it.first }.toSet())
        j.optJSONArray("seeds").objects().forEach { seeds.add(Tmdb.Seed(it.optString("kind"), it.optInt("id"), it.optString("name"), it.optString("year"), it.optString("poster"))) }
    }

    override fun onDestroy() { job?.cancel(); super.onDestroy() }

    private companion object {
        /** Trakt's own picks for the profile, the first row of Browse when signed in */
        const val FOR_YOU = "For you"
        /** Every this many cards of a taste row, one from outside the profile's languages, marked [FRESH] */
        private const val FRESH_EVERY = 4
        const val FRESH = "Something different"
        const val MOVIES = "Movies"
        const val SHOWS = "Shows"
        const val BOLLYWOOD = "Bollywood"
        /** The Kind chips, Browse and Like these alike */
        val KINDS = listOf(MOVIES, SHOWS, BOLLYWOOD)
        const val MAX_SEEDS = 5

        /** A Studio chip: the service's TMDB networks (its original shows) and production companies (its films) */
        class Studio(val name: String, val networks: List<Int>, val companies: List<Int>)
        /** Ids checked against live TMDB (/network/{id}, /company/{id}) before release */
        val STUDIOS = listOf(
            Studio("Netflix", listOf(213), listOf(178464)),
            Studio("HBO", listOf(49, 3186), listOf(7429, 3268)),
            Studio("Disney+", listOf(2739), listOf()),
            Studio("Hulu", listOf(453), listOf()),
            Studio("Prime Video", listOf(1024), listOf(20580)),
            Studio("Apple TV+", listOf(2552), listOf(194232)),
            Studio("Paramount+", listOf(4330), listOf()),
            Studio("Peacock", listOf(3353), listOf()),
            Studio("Starz", listOf(318), listOf()),
            Studio("Showtime", listOf(67), listOf()),
        )
    }
}
