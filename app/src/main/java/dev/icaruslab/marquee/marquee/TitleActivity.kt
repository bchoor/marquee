package dev.icaruslab.marquee.marquee

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import dev.icaruslab.marquee.marquee.skin.countChip
import dev.icaruslab.marquee.marquee.skin.skinTab
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import dev.icaruslab.marquee.BuildConfig
import dev.icaruslab.marquee.R
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import timber.log.Timber
import dev.icaruslab.marquee.marquee.skin.ResumeRow
import dev.icaruslab.marquee.marquee.skin.TitlePart

/**
 * Every title page, one frame (the mock-up's movie, show, episode and collection pages):
 *   the side menu; the title's picture full screen behind a navy fade;
 *   on the left, from the content edge (92 dp, 408 wide): the header (poster | logo or name, meta,
 *   round icons), then the plot and facts (a movie, an episode) or a list (a show's seasons and
 *   episodes, a collection's films);
 *   on the right, 420 dp: the sources, best first, with the filter summary; ▶ at their edge opens
 *   the filter sheet and the panel moves beside it.
 * The pages differ only in what fills those slots ([Mode]); the layout and the keys are the same.
 */
open class TitleActivity : PageActivity() {
    /**
     * The Sources panel over the player (SourcesOverlayActivity): only the panel and its filter sheet are drawn, on a
     * see-through page with no menu, and a pick goes back to the player instead of starting a film. Everything else
     * (the cards, the filter pill and sheet, the order, the sources kept in [SourceCache]) is this page's own.
     */
    protected open val asOverlay: Boolean get() = false
    private var overlayFocused = false
    private enum class Mode { MOVIE, SHOW, EPISODE, COLLECTION }
    private lateinit var mode: Mode
    /**
     * A SerioussportSync replay: the movie page without what only films have. Its picture shows whole
     * in a 16:9 box with the name under it; its Download is for an event, thumbs,
     * trailer, More like this, cast or IMDb score.
     */
    private var sport = false
    /** What the download extension calls this page's thing: a replay is an event, an episode one (2026-12-08), else a film */
    private val dlKind: String get() = when { sport -> "event"; mode == Mode.EPISODE -> "episode"; else -> "movie" }
    /** The extension's item for this page, once found */
    private var dlFound: Downloads.Found? = null
    /** What names this page's download in the server's queue: its item id, and a sent stream's key */
    private var dlKeys: List<String> = emptyList()
    /** The ids the page has for its thing; null when it names none (an episode id that is not "tt…:season:episode") */
    private suspend fun dlIds(): Downloads.Ids? = when (dlKind) {
        "event" -> Downloads.Ids(event = target.id, day = sportIso(), name = target.name)
        "episode" -> videoId.split(':').let { p ->
            if (p.size < 3 || !p[0].startsWith("tt")) null
            else Downloads.Ids(imdb = p[0], season = p[p.size - 2].toIntOrNull() ?: 0, episode = p.last().toIntOrNull() ?: 0)
        }
        else -> target.id.substringBefore(':').let { imdb -> Downloads.Ids(imdb = imdb, tmdb = Tmdb.seedFor(imdb, "movie")?.id?.takeIf { it > 0 } ?: 0) }
    }
    /** The extension's name for the card and the messages */
    private val dlName: String get() = dlFound?.extension?.name ?: Downloads.extensions().firstOrNull { dlKind in it.kinds }?.name ?: "your server"
    /** What the thing is called in "<extension> has no releases for this ___ yet" */
    private val dlNoun: String get() = when (dlKind) { "event" -> "event"; "episode" -> "episode"; else -> "film" }
    /** Where a download lands, for the Download panel */
    private val dlDestination: String get() = "${Emby.serverName} · " + when (dlKind) { "event" -> "Sports"; "episode" -> "TV"; else -> "Movies" }
    /** The page's title: the film, the show (also on an episode page), or the collection */
    private lateinit var item: Item
    /** What Play plays: the film, the show, or the collection's focused film */
    private lateinit var target: Item
    private var videoId = ""
    private var episodeLabel = ""
    /** Play pressed while the sources are still coming: it starts once they're in. Until then the page says so at once */
    private var autoplay = false
        set(v) { field = v; paintStarting() }

    /** The side menu lights the section the page was opened from; content type only when it was opened from nowhere (a link, the test intents) */
    override val area get() = intent.getStringExtra("area") ?: when (mode) { Mode.SHOW, Mode.EPISODE -> HomeActivity.SHOWS; Mode.COLLECTION -> HomeActivity.COLLECTIONS; Mode.MOVIE -> HomeActivity.MOVIES }
    override val topLevel = false
    override val sheetShade = false

    // ---- sources ----
    private val sources = mutableListOf<Source>()
    private val counts = LinkedHashMap<String, Int>()
    private val failed = LinkedHashMap<String, String>()
    private var asking = 0
    private var loadJob: Job? = null
    /** "More" pressed: every source, not only the best few of each resolution */
    private var showAll = false
    /**
     * The filter: every chip starts unticked and you tick what you want; several can be
     * ticked in a group (OR), and a group with none ticked shows everything. What's ticked belongs to this title
     * only ([TitleFilters], the maintainer 2026-11-30: a show's episodes share it, nothing reaches another title); a title
     * not filtered yet starts where Settings > Sources says.
     */
    private val picked = HashMap<String, MutableSet<String>>()
    /** This page only: a stuck filter that would hide every source gives way until you change it here */
    private var givenWay = false
    /** true once you change the filter here; until then a filter that would hide every source gives way */
    private var filtersTouched = false

    // ---- the list (a show's episodes, a collection's films) ----
    private var episodes: List<JSONObject> = emptyList()
    private var seasons: List<Int> = emptyList()
    /** Each season's trailers (YouTube ids), seasons without one left out; the "Trailers" chip lists them all */
    private var trailers: List<Pair<Int, List<Pair<String, String>>>> = emptyList()
    private var season = 1
    /** A skin with tabs (see TitleLook.tabs): the titles TMDB recommends, and the show's cast, each a tab in the season strip */
    private var likes: List<Item> = emptyList()
    /** Each similar title's details and original language, read once the list is in (cached reads) */
    private val likeMeta = HashMap<String, JSONObject>()
    private val likeLang = HashMap<String, String>()
    /** The cast, then the people behind the title (their part as the role: "Directed by" ...): the Cast tab, in that order */
    private var people: List<Tmdb.Person> = emptyList()
    /** Counts each listing of a season, so rows built off the main thread for an older one are dropped */
    private var rowsGen = 0
    /**
     * A show from an extension: one source per episode, so no sources panel. OK on an episode plays it, ◀ ▶ change
     * the season, Back steps out; hold OK > Sources slides the panel in from the right
     */
    private val single by lazy { mode == Mode.SHOW && !asOverlay && Extensions.ownsId(item.id) }
    /** The Modern skin's own page (TitleLook.matinee): a hero, a tab bar, and Down opens the episodes over it */
    private val matinee by lazy { skin.title.matinee && !asOverlay && !sport && (mode == Mode.SHOW || mode == Mode.MOVIE || mode == Mode.COLLECTION) }
    /** No sources panel on the page: it slides in when asked for (hold OK > Sources, Options) */
    private val noPanel get() = single || matinee
    /** The sources panel slid in over the list ([single] shows only) */
    private var panelOut = false
    private var films: List<Collections.Film> = emptyList()
    private val filmMinutes = HashMap<String, Int>()
    private var rowFocus: Job? = null
    private var showMeta: JSONObject? = null
    // ---- a collection (mock A2): rich film rows, the chosen one carrying the buttons ----
    private lateinit var filmRows: FilmRows
    /** The chosen film's own lines, moved with it: the Plays line, the buttons, the library line */
    private lateinit var extras: LinearLayout
    private lateinit var playsBolt: ImageView
    private lateinit var playsLine: TextView
    private lateinit var libBox: LinearLayout
    private lateinit var libIcon: ImageView
    private lateinit var libText: TextView
    private lateinit var libSub: TextView
    private lateinit var libBar: android.widget.ProgressBar
    private lateinit var libPct: TextView
    private var restartButton: IconPill? = null
    private lateinit var collIcons: LinearLayout
    // a collection's head (mock A3): the banner box, its picture, its line of words and buttons, the description
    private lateinit var headBox: FrameLayout
    private lateinit var headPic: FrameLayout
    private lateinit var banner: ImageView
    private lateinit var headLine: LinearLayout
    private lateinit var headText: LinearLayout
    private lateinit var headDesc: TextView
    private var headOpen = true
    private lateinit var stack: FrameLayout
    private lateinit var headRoot: View
    private lateinit var listFade: View
    /** The open head's height, once laid out; how many head fades are running */
    private var openH = 0
    private var headFading = 0
    private var listSliding = false
    /** Runs when the list's fold slide ends (dropped if another move cancels it; that move asks again) */
    private var afterMove: (() -> Unit)? = null
    private var pinButton: IconPill? = null
    private var collZone: Zone? = null
    /** Each film's details (Cinemeta): plot, cast, IMDb rating, running time, trailer */
    private val filmMeta = HashMap<String, JSONObject>()
    /** Films whose details were asked for and answered (or failed): the rest show skeletons */
    private val filmAsked = HashSet<String>()
    /** A film a source tagged Extended: "" when its length isn't measured, else that length */
    private val filmExt = HashMap<String, String>()
    /** "lib" or "dl" for films a source or the server said so of */
    private val filmLib = HashMap<String, String>()
    /** Another film was just chosen and its sources are asked for after a short pause (racing ▲ ▼ asks nothing) */
    private var pendingLoad = false
    private var dlLine = ""
    private var dlPct = -1

    // ---- the views ----
    private lateinit var backdrop: ImageView
    private lateinit var left: LinearLayout
    private lateinit var poster: ImageView
    private lateinit var logo: ImageView
    private lateinit var name: TextView
    private lateinit var kicker: TextView
    private lateinit var epTitle: TextView
    private lateinit var meta: MetaLine
    private lateinit var progress: LinearLayout
    private lateinit var progressText: TextView
    private lateinit var progressBar: View
    private lateinit var sdesc: TextView
    private lateinit var icons: LinearLayout
    private lateinit var plot: TextView
    private lateinit var facts: TextView
    /** TMDB's one line over the movie's story, when it has one */
    private var tagline: TextView? = null
    /** A show's people, under its description */
    private var showCast: TextView? = null
    /** The movie page's cast: photo, name and part, ◀ ▶ along it; OK opens that person's page */
    private var castRow: LinearLayout? = null
    private var castZone: Zone? = null
    private var castShown: List<Tmdb.Person>? = null
    /** TMDB's story and people are on the page: a later fill leaves them */
    private var aboutIn = false
    /** The title's original language from TMDB ("Hindi"), on the meta line once known */
    private var language = ""
    /** The skeleton has been replaced by real faces: only then does ▼ go to the row */
    private var castReady = false
    private lateinit var pills: PillRow
    private lateinit var rowsList: RecyclerView
    private val rows = TitleRows(onFocus = ::rowFocused, onPick = ::rowPicked, onHold = ::rowHeld)
    private lateinit var panel: LinearLayout
    private lateinit var heading: TextView
    private lateinit var headNote: TextView
    /** Download: what the indexers said, in full on its own line under the heading (the heading's note is only the count) */
    private lateinit var statusLine: TextView
    private lateinit var summary: TextView
    /** The row over the sources: Refresh and the filter summary, one zone so ◀ ▶ move between them */
    private lateinit var sourcesHead: LinearLayout
    /** Every source the list could show: Sources asks the server about these every 5 s while the page is up */
    private var downloadWatch: List<Source> = emptyList()
    private lateinit var sourcesList: RecyclerView
    private lateinit var sheet: Sheet
    private var waitBox: View? = null
    private var waitBar: View? = null

    private lateinit var playButton: IconPill
    private var trailerButton: IconPill? = null
    private var listButton: IconPill? = null
    private var downloadButton: IconPill? = null
    private var cancelButton: IconPill? = null
    private var replaceButton: IconPill? = null
    private var upButton: IconPill? = null
    private var watchedButton: IconPill? = null
    private var downButton: IconPill? = null
    /** The movie page's bottom line: In Jellyfin (or the download's state) and which source Play uses */
    /** A download's words and percent (-1: none), shown as its own card in Sources */
    private var fetchNote = ""
    private var fetchPct = -1
    private var trailerYt: String? = null
    // the zones (nav-spec.md): the left column (icons, season pills, the list) beside the panel (filter pill over the sources)
    private lateinit var iconsZone: Zone
    private var pillsZone: Zone? = null
    private var listZone: Zone? = null
    private lateinit var filterZone: Zone
    private lateinit var sourcesZone: Zone

    // ---- Download (a title not in Emby): the panel lists the extension's releases, and OK sends one ----
    private var downloading = false
    private val releases = mutableListOf<Source>()
    private val releaseCounts = LinkedHashMap<String, Int>()
    private var releaseStatus = ""
    private var releaseJob: Job? = null
    private var searching = false
    private var indexersDone = false
    private val movieLock = kotlinx.coroutines.sync.Mutex()
    private var sent = false
    /** The film is in the library already: the release picked in Download replaces that copy */
    private var redownload = false
    private var followJob: Job? = null
    private var embyJob: Job? = null

    private val adapter: SourcesAdapter = SourcesAdapter({ if (downloading) send(it) else play(it) }, onFetch = { askCancel() }) {
        // "More": the other sources join the list below, and the remote moves onto the first of them
        //: the More line goes away, so the
        // remote first steps onto the card above it, never leaving the list, then onto the first new card once it is laid out
        val at = adapter.items.size + (if (adapter.fetch != null) 1 else 0)
        if (at > 0) sourcesList.findViewHolderForAdapterPosition(at - 1)?.itemView?.requestFocus()
        showAll = true
        render()
        sourcesList.post { itemAt(sourcesList, at) }
    }

    /** A card's file read started or ended (FileRuns): its card redraws (pulse, then the exact time and languages) */
    private val runsChanged: () -> Unit = { if (!isFinishing && !isDestroyed) adapter.show() }

    override fun onDestroy() {
        FileRuns.stop(runsChanged)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // downloads among the sources: asked about every 5 s while the page is up, so DOWNLOADING n% stays current
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                while (true) {
                    kotlinx.coroutines.delay(5_000)
                    if (!downloading && downloadWatch.isNotEmpty()) Downloads.refresh(lifecycleScope, downloadWatch) { render() }
                }
            }
        }
        if (BuildConfig.DEBUG) { MainWatch.watch(15_000); MainWatch.frames(window, 15_000); Timber.tag("Marquee").i("page created at ${android.os.SystemClock.uptimeMillis()}") }
        // DOWN marks other TVs made (through the Marquee server) before the sources are ranked
        lifecycleScope.launch { if (DeadSources.pull()) render() }
        val x = intent
        item = Item(x.getStringExtra("id").orEmpty(), x.getStringExtra("type").orEmpty(), x.getStringExtra("name").orEmpty(),
            x.getStringExtra("poster").orEmpty(), x.getStringExtra("background").orEmpty(), x.getStringExtra("description").orEmpty(),
            x.getStringExtra("year").orEmpty(), videoId = x.getStringExtra("videoId").orEmpty())
        // the emulator test starts a film already on My List (debug builds only)
        if (BuildConfig.DEBUG && x.getBooleanExtra("testOnList", false)) Play.library[item.id] = Api.libraryItem(null, item).put("removed", false).put("temp", false)
        // and one left part-way ("testResumeMs"), so Play shows as Resume (tools/screens/tests/resume-icon.txt)
        if (BuildConfig.DEBUG && x.hasExtra("testResumeMs")) Play.library[item.id] = Api.libraryItem(null, item).put("removed", true).put("temp", false).also {
            it.getJSONObject("state").put("timeOffset", x.getLongExtra("testResumeMs", 0)).put("video_id", item.id).put("duration", 8_520_000L)
        }
        // and a show whose episode "testWatched" was finished, so the next one is up next (tools/screens/tests/show-episodes.txt)
        if (BuildConfig.DEBUG) x.getStringExtra("testWatched")?.let { ep ->
            WatchState.markHere(ep)
            Play.library[item.id] = Api.libraryItem(null, item).put("removed", false).put("temp", false).also {
                it.getJSONObject("state").put("timeOffset", 0).put("video_id", ep).put("lastWatched", Api.now())
            }
        }
        // only a fresh page plays by itself: one rebuilt behind the player (the TV switching to the film's
        // frame rate or HDR, or Android reclaiming memory) would start the film again over the one playing,
        // so Back from the player looked like a restart
        autoplay = savedInstanceState == null && x.getBooleanExtra("autoplay", false)
        mode = when {
            item.type == Collections.TYPE -> Mode.COLLECTION
            item.type == "series" && x.getBooleanExtra("episodePage", false) && item.videoId.isNotEmpty() -> Mode.EPISODE
            item.type == "series" -> Mode.SHOW
            else -> Mode.MOVIE
        }
        sport = mode == Mode.MOVIE && Sports.isReplay(item)
        target = item
        build()
        if (asOverlay) {
            menu.view.visibility = View.GONE
            // the remote starts on the filter pill; it moves onto the first card once there is one (see render)
            sourcesList.post { focus(filterZone) }
        }
        name.text = shownName()
        name.scrollOnce(true)
        backdrop.load(backdropFor(item))
        if (mode == Mode.COLLECTION) {
            banner.load(backdropFor(item))
            headDesc.text = item.description
            headDesc.visibility = if (headOpen && item.description.isNotBlank()) View.VISIBLE else View.GONE
        }
        if (mode != Mode.COLLECTION) {
            if (mode == Mode.MOVIE) poster.load(backdropFor(item)) else item.poster.takeIf { it.startsWith("http") }?.let { poster.load(it) }
            loadLogo(item.id)
        }
        if (mode == Mode.SHOW) sdesc.text = item.description else if (mode != Mode.COLLECTION) plot.text = item.description
        paintList()

        lifecycleScope.launch {
            Session.ensureAddons()
            when (mode) {
                Mode.MOVIE -> { videoId = item.id; loadSources() }
                Mode.EPISODE, Mode.SHOW -> if (item.videoId.isNotEmpty()) { videoId = item.videoId; episodeLabel = labelFor(item.videoId); loadSources() }
                Mode.COLLECTION -> {}
            }
            if (mode == Mode.COLLECTION) { loadFilms(); return@launch }
            if (Trakt.loadThumbs()) paintThumbs()
            val d = Session.details(item.type, item.id)
            var m = d.meta
            m?.let { fill(it) }
            // an add-on ahead is still working: what it brings replaces what is shown
            if (d.later != null) d.later.await()?.let { m = it; fill(it) }
            if (m == null && mode == Mode.SHOW) { rows.set(emptyList()); if (videoId.isEmpty()) headNote.text = "Couldn't load the episodes" }
        }
    }

    // ================================================================ the layout

    private fun build() {
        val page = FrameLayout(this)
        backdrop = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        page.addView(backdrop, match())
        // over the player only the panel is drawn: no picture, no fades, no left column (the video shows through)
        if (asOverlay) backdrop.visibility = View.GONE else {
            page.addView(View(this).apply { background = fade(GradientDrawable.Orientation.LEFT_RIGHT, Ui.TITLE_FADE, Ui.TITLE_FADE_AT) }, match())
            page.addView(View(this).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.TITLE_FADE_BOTTOM, android.graphics.Color.TRANSPARENT), floatArrayOf(0f, 0.4f)) }, match())
        }

        left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        // a collection (mock A3): its banner and description over the films, folding to one page line
        if (mode == Mode.COLLECTION) {
            // the head lies over the films; the list never changes size, it only slides (see foldHead)
            stack = FrameLayout(this).apply { clipChildren = true }
            left.addView(stack, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        } else left.addView(when (mode) { Mode.MOVIE -> movieTop(); else -> header() })
        when (mode) {
            Mode.MOVIE -> {
                // mock 2026-11-28: banner and meta line, then the story and the people, then the buttons, then the library line
                // the maintainer, 2026-12-06: the whole story (TMDB's overview), its tagline, and the cast as a row of faces
                if (!sport) {
                    tagline = label("", 12f, Ui.MUTED, lines = 1, reserve = true).apply { setTypeface(typeface, android.graphics.Typeface.ITALIC) }
                    left.addView(tagline, column(top = 8))
                }
                // every line keeps its height from the start: the story, its people and the cast fill in, nothing moves
                plot = label("", 13f, Ui.DESC, lines = if (sport) 3 else 5, reserve = !sport).apply { setLineSpacing(0f, 1.35f) }
                left.addView(plot, column(top = if (sport) 8 else 6))
                // two lines: Directed by · Writer, then the Studio (the cast row below carries the cast); a sports replay has none
                facts = label("", 12f, Ui.MUTED, lines = 2, reserve = true)
                if (!sport) left.addView(facts, column(top = 8))
                icons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
                fillIcons()
                left.addView(icons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
                // its space is kept from the start, as a skeleton row the cast fills in place, so nothing on the page moves
                // a little room on every side, so a focused card grows whole inside the row
                if (!sport) {
                castRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false; setPadding(dp(4), dp(3), dp(4), dp(3)) }
                repeat(6) { i -> castRow!!.addView(View(this).apply { background = round(Ui.SURFACE_2, CAST_FACE / 2, this@TitleActivity) },
                    LinearLayout.LayoutParams(dp(CAST_FACE), dp(CAST_FACE)).apply {
                        // where a real face sits: the cell's own 5 dp top padding (the emulator showed faces dropping 10 px on load)
                        topMargin = dp(5)
                        marginStart = dp(if (i > 0) 4 + CAST_W - CAST_FACE else (CAST_W - CAST_FACE) / 2) }) }
                left.addView(hScroll(this, castRow!!, edge = 0).apply { tag = "cast" },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(CAST_H + 6)).apply { topMargin = dp(8) })
                }
            }
            Mode.EPISODE -> {
                plot = label("", 13f, Ui.DESC, lines = 6, reserve = true).apply { setLineSpacing(0f, 1.42f) }
                left.addView(plot, column(top = GAP))
                facts = label("", 12f, Ui.MUTED, lines = 3, reserve = true).apply { setLineSpacing(0f, 1.45f) }
                left.addView(facts, column(top = GAP))
            }
            Mode.SHOW, Mode.COLLECTION -> {
                if (mode == Mode.SHOW) {
                    pills = PillRow(this, pick = { i -> if (!single) seasons.getOrNull(i)?.let { if (it != season) showSeason(it) } },
                        hold = { i, v -> seasonHeld(if (single) seasons.indexOf(season) else i, v) })
                    left.addView(pills.view, column(top = GAP - 4))
                }
                rowsList = scrollList(this).apply {
                    itemAnimator = null
                    if (mode == Mode.COLLECTION) {
                        filmRows = FilmRows(buildExtras())
                        layoutManager = CentreLayout(context)
                        adapter = filmRows
                        if (dev.icaruslab.marquee.BuildConfig.DEBUG) filmRows.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                            fun log(what: String) { if (CentreLayout.watchFrom > 0) Timber.tag("Marquee").i("fold: adapter $what at +${android.os.SystemClock.uptimeMillis() - CentreLayout.watchFrom} ms") }
                            override fun onChanged() = log("all changed")
                            override fun onItemRangeChanged(a: Int, n: Int) = log("changed $a+$n")
                            override fun onItemRangeChanged(a: Int, n: Int, payload: Any?) = log("changed $a+$n")
                            override fun onItemRangeInserted(a: Int, n: Int) = log("inserted $a+$n")
                            override fun onItemRangeRemoved(a: Int, n: Int) = log("removed $a+$n")
                        })
                        // the films above and below fade out at the list's edges (mock A2)
                        isVerticalFadingEdgeEnabled = true
                        setFadingEdgeLength(dp(56))
                        // room below the last film, so it can sit in the middle. The first film sits at the top, under
                        // the collection's head (mock A3). Item spacing, not padding: the fade is drawn at the padding
                        // line, so padding would fade the chosen film itself (seen on a TV, v0.1.97)
                        addItemDecoration(object : RecyclerView.ItemDecoration() {
                            override fun getItemOffsets(out: android.graphics.Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                                val p = parent.getChildAdapterPosition(view)
                                out.top = 0
                                out.bottom = if (p >= 0 && p == state.itemCount - 1) endRoom() else 0
                            }
                        })
                        addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
                            if (bottom - top != oldBottom - oldTop) v.post { (v as RecyclerView).invalidateItemDecorations() }
                        }
                    } else {
                        layoutManager = KeylineLayout(context)
                        adapter = rows
                        // a show's episodes as grey rows until its details come
                        if (mode == Mode.SHOW) rows.skeletons(4)
                    }
                }
                if (mode == Mode.COLLECTION) {
                    stack.addView(rowsList, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply { topMargin = shutTop() })
                    // while the head is open the list's own bottom fade is below the page: this one stands in for it
                    listFade = View(this).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BG, android.graphics.Color.TRANSPARENT), floatArrayOf(0f, 1f)) }
                    stack.addView(listFade, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(56), Gravity.BOTTOM))
                    stack.addView(collHead(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
                } else left.addView(rowsList, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                    topMargin = dp(if (mode == Mode.SHOW) GAP - 4 else GAP)
                })
            }
        }
        val coll = mode == Mode.COLLECTION
        // with no sources panel the episodes take the page's whole width
        if (matinee) buildMatinee(page) else page.addView(left, FrameLayout.LayoutParams(if (single) FrameLayout.LayoutParams.MATCH_PARENT else dp(if (coll) Ui.COLL_LIST_W else if (mode == Mode.MOVIE) Ui.TITLE_LEFT_W_MOVIE else Ui.TITLE_LEFT_W), FrameLayout.LayoutParams.MATCH_PARENT).apply {
            marginStart = dp(Ui.EDGE)
            if (single) marginEnd = dp(Ui.EDGE)
            topMargin = dp(if (coll) Ui.LINE_TOP else Ui.TITLE_TOP)
            bottomMargin = dp(if (coll) Ui.COLL_LIST_BOTTOM else Ui.TITLE_BOTTOM)
        })

        if (asOverlay) left.visibility = View.GONE
        panel = sourcesPanel()
        if (matinee) { mSourcesBox.addView(panel, match()); panel.translationX = 0f } else page.addView(panel, panelPlace(beside = false))
        if (noPanel && !matinee) panel.visibility = View.GONE
        setFrame(page)
        sheet = Sheet(this, "Filter sources")
        addSheet(sheet)
        buildSheet()
        declareZones()
        if (!asOverlay) fitCheck(mode.name.lowercase(), page)
        if (matinee) mResume.requestFocus() else if (!asOverlay) playButton.takeIf { it.visibility == View.VISIBLE }?.requestFocus()
        // a collection: the chosen film's card has the white ring while the remote is on its buttons, and sits in the middle
        if (coll) rowsList.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            val inList = now != null && inside(rowsList, now)
            if (LogFile.debugLogging) Timber.tag("Marquee").d("fold: focus ${now?.javaClass?.simpleName} ${(now as? TextView)?.text ?: now?.contentDescription ?: ""} inList=$inList")
            filmRows.ring(inList, rowsList)
            if (inList) rowsList.post { centre() }
        }
    }

    /**
     * A collection's head (mock A3). While the first film is chosen: the collection's artwork as a banner, with
     * COLLECTION, its name, films, years and how many watched, and its own buttons (My List, More like this),
     * then its description. Further in, it folds to one page line so the films get the room.
     */
    private fun collHead(): View {
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        headRoot = head
        // the open head's height sets where the list rests while the first film is chosen
        head.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            if (headOpen && headFading == 0 && bottom - top > 0) { openH = bottom - top; if (!listSliding) rowsList.translationY = openShift().toFloat() }
        }
        headBox = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        headPic = FrameLayout(this).apply {
            background = round(Ui.SURFACE_2, 10, this@TitleActivity)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        }
        banner = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        headPic.addView(banner, match())
        headPic.addView(View(this).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BANNER_FADE, android.graphics.Color.TRANSPARENT), floatArrayOf(0f, 0.75f)) }, match())
        headBox.addView(headPic, match())
        headLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        headText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headText.addView(label("COLLECTION", 11f, Ui.PAPER, bold = true).apply { letterSpacing = 0.1f })
        val look = skin.title
        name = label("", look.collNameSp, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        headText.addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        meta = MetaLine(this, look.collMetaSp, look.fullLanguage)
        headText.addView(meta.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        headLine.addView(headText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // the collection's own buttons, as before: My List (pins the collection) and More like this
        collIcons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        val pin = icon(Icons.MY_LIST, "My List").apply { setOnClickListener { Collections.togglePin(item); updatePinButton() }; pinButton = this }
        collIcons.addView(pin, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(Ui.TITLE_ICON)))
        if (Tmdb.enabled) collIcons.addView(icon(R.drawable.ic_mq_like, "More like this").apply { setOnClickListener { moreLikeThis() } },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(Ui.TITLE_ICON)).apply { marginStart = dp(8) })
        headLine.addView(collIcons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(14) })
        headBox.addView(headLine, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        head.addView(headBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(Ui.COLL_BANNER_H)))
        headDesc = label("", look.collDescSp, Ui.DESC, lines = look.collDescLines).apply { setLineSpacing(0f, 1.4f) }
        head.addView(headDesc, column(top = 10))
        placeRetry = { words, retry ->
            headText.addView(words, column(top = 8))
            collIcons.addView(retry, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
            val off = { headText.removeView(words); collIcons.removeView(retry) }
            off
        }
        updatePinButton()
        foldHead(open = true, force = true)
        return head
    }

    /**
     * The head open (banner, description) while the first film is chosen, else folded to one line.
     * Only slides and fades (stock ViewPropertyAnimator, on hardware layers), so the TV never lays the page out
     * mid-move: the list keeps one size and slides; the head fades out, is laid out once while hidden, and fades in.
     */
    private fun foldHead(open: Boolean, force: Boolean = false) {
        if (matinee) return
        if (mode != Mode.COLLECTION || (open == headOpen && !force)) return
        headOpen = open
        if (force) {
            shapeHead(open)
            backdrop.visibility = if (open) View.INVISIBLE else View.VISIBLE
            listFade.alpha = if (open) 1f else 0f
            return
        }
        val ease = android.view.animation.DecelerateInterpolator(1.5f)
        // the films slide to their place (open: under the banner; folded: under the line)
        rowsList.animate().cancel()
        listSliding = true
        afterMove = null
        // the fold check (tools/screens/fold.sh, debug builds): how often the list was laid out while the head moved,
        // after the first frame (that one takes the chosen card's new size), up to the slide's end
        val debug = dev.icaruslab.marquee.BuildConfig.DEBUG
        var base = -1
        var watchers: List<Pair<View, View.OnLayoutChangeListener>> = emptyList()
        if (debug) {
            CentreLayout.watchFrom = android.os.SystemClock.uptimeMillis()
            LayoutWatch.from = CentreLayout.watchFrom
            rowsList.postOnAnimation { rowsList.post { base = CentreLayout.passes } }
            // which view changed size or place in the move, so a layout the check counts names its cause
            val views = ArrayList<View>()
            fun walk(v: View) { views.add(v); if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
            walk(rowsList); walk(headRoot)
            watchers = views.map { v ->
                val l = View.OnLayoutChangeListener { w, l, t, r, b, ol, ot, or, ob ->
                    if (CentreLayout.watchFrom > 0 && (r - l != or - ol || b - t != ob - ot || l != ol || t != ot)) {
                        val name = try { resources.getResourceEntryName(w.id) } catch (err: Exception) { LogFile.failed("TitleActivity.walk", err); "" } // why: an unreadable value reads as the default
                        Timber.tag("Marquee").i("fold: view ${w.javaClass.simpleName}$name ${or - ol}x${ob - ot}@$ol,$ot -> ${r - l}x${b - t}@$l,$t at +${android.os.SystemClock.uptimeMillis() - CentreLayout.watchFrom} ms")
                    }
                }
                v.addOnLayoutChangeListener(l); v to l
            }
        }
        rowsList.animate().translationY(if (open) openShift().toFloat() else 0f).setDuration(FOLD_MS).setInterpolator(ease)
            .withEndAction {
                listSliding = false
                if (debug) {
                    CentreLayout.watchFrom = 0
                    LayoutWatch.from = 0
                    for ((v, l) in watchers) v.removeOnLayoutChangeListener(l)
                    if (base >= 0) Timber.tag("Marquee").i("fold ${if (open) "open" else "shut"}: list layouts during the move ${CentreLayout.passes - base}")
                }
                // what waited for the move (the chosen card's source line) runs once it has ended, not on a parallel timer
                afterMove?.let { afterMove = null; it() }
            }.start()
        listFade.animate().cancel()
        listFade.animate().alpha(if (open) 1f else 0f).setDuration(FOLD_MS).withLayer().start()
        fadeBackdrop(show = !open)
        // the head: out, re-shaped once while hidden, back in
        headFading = 1
        headRoot.animate().cancel()
        headRoot.animate().alpha(0f).setDuration(FOLD_MS / 2).setInterpolator(ease).withLayer().withEndAction {
            shapeHead(headOpen)
            headRoot.animate().alpha(1f).setDuration(FOLD_MS / 2).setInterpolator(ease).withLayer().withEndAction { headFading = 0 }.start()
        }.start()
    }

    /** Lays the head out open (banner, name, meta, description) or folded (one line); never while it shows */
    private fun shapeHead(open: Boolean) {
        headPic.visibility = if (open) View.VISIBLE else View.GONE
        headBox.layoutParams = (headBox.layoutParams as LinearLayout.LayoutParams).apply {
            height = dp(if (open) Ui.COLL_BANNER_H else Ui.TITLE_ICON)
        }
        headLine.gravity = if (open) Gravity.BOTTOM else Gravity.CENTER_VERTICAL
        headLine.setPadding(if (open) dp(14) else 0, 0, if (open) dp(14) else 0, if (open) dp(10) else 0)
        headText.orientation = if (open) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        headText.gravity = if (open) Gravity.START else Gravity.CENTER_VERTICAL
        headText.layoutParams = (headText.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (open) 0 else LinearLayout.LayoutParams.WRAP_CONTENT; weight = if (open) 1f else 0f
        }
        name.textSize = if (open) skin.title.collNameSp else 18f
        for (v in listOf(name, meta.view)) v.layoutParams = (v.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = if (open) 0 else dp(10); topMargin = if (open) dp(2) else 0
        }
        headDesc.visibility = if (open && item.description.isNotBlank()) View.VISIBLE else View.GONE
        if (films.isNotEmpty()) paintHeadMeta() else fitName()
    }

    /** Where the list's top sits: under the folded line */
    private fun shutTop() = dp(Ui.TITLE_ICON + HEAD_GAP_SHUT)

    /** How far down the list rests while the head is open (under the description) */
    private fun openShift() = (if (openH > 0) openH + dp(HEAD_GAP_OPEN) - shutTop() else dp(Ui.COLL_BANNER_H)).coerceAtLeast(0)

    /** On the folded line a long collection name is cut short ("…"), so the collection's buttons stay on the page, clear of Sources */
    private fun fitName() {
        if (headOpen) { name.maxWidth = Int.MAX_VALUE; return }
        // set now when the line is laid out (so the fold animates to the right size), else once it is
        if (headLine.width == 0) { headLine.post { if (!headOpen && headLine.width > 0) fitName() }; return }
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        fun natural(v: View) = v.apply { measure(any, any) }.measuredWidth
        // the folded line has no side padding: its full width less the kicker, the meta, the buttons and the gaps
        val room = headLine.width - natural(collIcons) - dp(14) - natural(headText.getChildAt(0)) - natural(meta.view) - dp(20)
        name.maxWidth = room.coerceAtLeast(dp(80))
    }

    /** The page backdrop fades in as the banner folds away, and out as it opens again */
    private fun fadeBackdrop(show: Boolean) {
        backdrop.animate().cancel()
        if (show) {
            if (backdrop.visibility != View.VISIBLE) { backdrop.alpha = 0f; backdrop.visibility = View.VISIBLE }
            backdrop.animate().alpha(1f).setDuration(FOLD_MS).withLayer().start()
        } else backdrop.animate().alpha(0f).setDuration(FOLD_MS).withLayer().withEndAction { backdrop.visibility = View.INVISIBLE; backdrop.alpha = 1f }.start()
    }

    /** "8 films · 2001 – 2011 · 0 of 8 watched"; the years only on the open head (the folded line has less room) */
    private fun paintHeadMeta() {
        val s = Collections.standing(films)
        val years = films.mapNotNull { it.year.take(4).toIntOrNull() }
        val span = if (headOpen && years.isNotEmpty()) (if (years.min() == years.max()) "${years.min()}" else "${years.min()} – ${years.max()}") else ""
        meta.set(listOf(Collections.count(films.size), span, if (s.total > 0 && s.watched >= s.total) "All ${s.total} watched" else "${s.watched} of ${s.total} watched"))
        fitName()
    }

    private fun updatePinButton() {
        val b = pinButton ?: return
        b.show(Icons.myList(Collections.isPinned(item.id)))
    }

    /**
     * The chosen film's own lines (mock A2), one set moved from film to film: which source Resume plays,
     * the buttons, and the library line (only when the film is in the library or on its way).
     */
    private fun buildExtras(): View {
        extras = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val plays = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        playsBolt = ImageView(this).apply { setImageResource(R.drawable.ic_mq_bolt); visibility = View.GONE }
        plays.addView(playsBolt, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(5) })
        playsLine = label("", 10f, Ui.MUTED)
        plays.addView(playsLine, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        extras.addView(plays, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        icons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        fillIcons()
        extras.addView(icons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        libBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        libBox.addView(View(this).apply { setBackgroundColor(Ui.TAG) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
        val lib = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        libIcon = ImageView(this)
        lib.addView(libIcon, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(7) })
        libText = label("", 11f, Ui.ACCENT, bold = true)
        lib.addView(libText)
        libSub = label("", 11f, Ui.MUTED)
        lib.addView(libSub, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(7) })
        libBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
            visibility = View.GONE
        }
        lib.addView(libBar, LinearLayout.LayoutParams(0, dp(3), 1f).apply { marginStart = dp(7) })
        libPct = label("", 11f, Ui.ACCENT, bold = true).apply { visibility = View.GONE }
        lib.addView(libPct, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(7) })
        libBox.addView(lib, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        extras.addView(libBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        return extras
    }

    /** The room above the first film and below the last: enough for either to sit in the middle */
    private fun endRoom() = (rowsList.height / 2 - dp(CHOSEN_HALF)).coerceAtLeast(0)

    /** Puts film [pos] in the middle at once (the first film at the top) */
    private fun jumpTo(pos: Int) =
        (rowsList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(pos, if (pos == 0) 0 else endRoom())

    /** The chosen film's card in the middle of the list (mock A2: the films above and below fade at the edges) */
    private fun centre() {
        if (mode != Mode.COLLECTION) return
        val pos = filmRows.items.indexOfFirst { it.id == filmRows.chosen }
        if (pos < 0) return
        val lm = rowsList.layoutManager as LinearLayoutManager
        val v = lm.findViewByPosition(pos)
        if (v == null) { jumpTo(pos); return }
        val dy = (v.top + v.bottom) / 2 - rowsList.height / 2
        if (dy != 0) rowsList.smoothScrollBy(0, dy, android.view.animation.DecelerateInterpolator(1.5f), FOLD_MS.toInt())
    }

    private fun column(top: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

    /** The movie page's top (mock 2026-11-28): the 16:9 backdrop with the logo (or name) on it, the meta line under it */
    private fun movieTop(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val banner = FrameLayout(this).apply {
            background = round(Ui.SURFACE_2, 8, this@TitleActivity)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        }
        poster = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        banner.addView(poster, match())
        if (sport) return sportTop(col, banner)
        if (!skin.title.movieBanner) return movieHero(col)
        banner.addView(View(this).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.TITLE_FADE_BOTTOM, android.graphics.Color.TRANSPARENT), floatArrayOf(0f, 0.45f)) }, match())
        name = label("", 26f, bold = true, lines = 1).apply { setShadowLayer(dp(6).toFloat(), 0f, dp(2).toFloat(), Ui.BG) }
        banner.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            marginStart = dp(14); marginEnd = dp(14); bottomMargin = dp(10)
        })
        logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START; visibility = View.INVISIBLE }
        banner.addView(logo, FrameLayout.LayoutParams(dp(LOGO_W - 60), dp(LOGO_H), Gravity.BOTTOM or Gravity.START).apply { marginStart = dp(14); bottomMargin = dp(10) })
        col.addView(banner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(Ui.MOVIE_BANNER_H)))
        meta = MetaLine(this, 12f)
        col.addView(meta.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        // the other pages' parts, never shown here
        kicker = label(""); epTitle = label(""); sdesc = label("")
        progress = LinearLayout(this); progressText = label(""); progressBar = View(this)
        return col
    }

    /**
     * A film's top in a skin without the banner box: the logo (or the name) and the meta line straight on the page's
     * own picture, as a show's header has them. [poster] is still loaded, never shown.
     */
    private fun movieHero(col: LinearLayout): View {
        val look = skin.title
        val slot = FrameLayout(this)
        name = label("", look.nameSp, bold = true, lines = 1).apply { setShadowLayer(dp(6).toFloat(), 0f, dp(2).toFloat(), Ui.BG) }
        slot.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START; visibility = View.INVISIBLE }
        slot.addView(logo, FrameLayout.LayoutParams(dp(look.logoW), dp(look.logoH), Gravity.BOTTOM or Gravity.START))
        col.addView(slot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(look.logoH)).apply { topMargin = dp(MOVIE_HERO_TOP) })
        meta = MetaLine(this, look.metaSp, look.fullLanguage)
        col.addView(meta.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        kicker = label(""); epTitle = label(""); sdesc = label("")
        progress = LinearLayout(this); progressText = label(""); progressBar = View(this)
        return col
    }

    /**
     * A sports replay's top: the event's picture whole (16:9 box, fitted, never cropped: the 128 dp film banner showed
     * only a strip of it), then the name as text and the meta line. SerioussportSync's logo is a blank image, so none.
     */
    private fun sportTop(col: LinearLayout, banner: FrameLayout): View {
        poster.scaleType = ImageView.ScaleType.FIT_CENTER
        col.addView(banner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(Ui.TITLE_LEFT_W_MOVIE * 9 / 16)))
        name = label("", 22f, bold = true, lines = 1)
        col.addView(name, column(top = 10))
        logo = ImageView(this).apply { visibility = View.GONE }
        meta = MetaLine(this, 12f)
        col.addView(meta.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        kicker = label(""); epTitle = label(""); sdesc = label("")
        progress = LinearLayout(this); progressText = label(""); progressBar = View(this)
        return col
    }

    /** The movie page's last line: "In Jellyfin · 4K DV · Atmos · 61.2 GB" or the download's state, and "Plays: …" at the right */
    /** The header: the poster, and beside it (to its foot) the logo or name, the lines under it and the round icons */
    private fun header(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM; clipChildren = false; clipToPadding = false }
        poster = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = round(Ui.SURFACE_2, 7, this@TitleActivity)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            elevation = dp(8).toFloat()
        }
        val look = skin.title
        // a skin without the poster box keeps the view (the page still loads it) but never shows it
        if (look.poster) row.addView(poster, LinearLayout.LayoutParams(dp(Ui.TITLE_POSTER_W), dp(Ui.TITLE_POSTER_H)))
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        // the logo art, or the name in its place at its size
        val slot = FrameLayout(this)
        val slotH = if (mode == Mode.EPISODE) look.logoHSmall else look.logoH
        name = label("", if (mode == Mode.EPISODE) look.episodeNameSp else look.nameSp, bold = true, lines = 1).apply {
            if (mode != Mode.EPISODE) { letterSpacing = 0.14f; isAllCaps = true }
        }
        slot.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START; visibility = View.INVISIBLE }
        slot.addView(logo, FrameLayout.LayoutParams(dp(look.logoW), dp(slotH), Gravity.BOTTOM or Gravity.START))
        info.addView(slot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(slotH)))
        kicker = label("", 12f, Ui.PAPER, bold = true).apply { letterSpacing = 0.08f; visibility = if (mode == Mode.EPISODE) View.VISIBLE else View.GONE }
        info.addView(kicker, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        epTitle = label("", 20f, bold = true).apply { visibility = if (mode == Mode.EPISODE) View.VISIBLE else View.GONE }
        info.addView(epTitle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        meta = MetaLine(this, look.metaSp, look.fullLanguage)
        info.addView(meta.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        // a collection: how far you are
        progress = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = if (mode == Mode.COLLECTION) View.VISIBLE else View.GONE }
        progressText = label("", 12f, Ui.TEXT, bold = true)
        progress.addView(progressText)
        val track = FrameLayout(this).apply { background = round(Ui.TRACK, 9, this@TitleActivity); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND }
        progressBar = View(this).apply { setBackgroundColor(Ui.ACCENT) }
        track.addView(progressBar, FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT))
        progress.addView(track, LinearLayout.LayoutParams(dp(PROGRESS_W), dp(4)).apply { marginStart = dp(10) })
        info.addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        // a show: its description (TMDB's whole overview when it has one), and who's in it
        val plotW = if (look.plotW > 0) dp(look.plotW) else LinearLayout.LayoutParams.MATCH_PARENT
        sdesc = label("", look.plotSp, Ui.SDESC, lines = look.plotLines, reserve = mode == Mode.SHOW).apply { setLineSpacing(0f, 1.35f); visibility = if (mode == Mode.SHOW) View.VISIBLE else View.GONE }
        info.addView(sdesc, LinearLayout.LayoutParams(plotW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5) })
        if (mode == Mode.SHOW) {
            showCast = label("", look.plotSp, Ui.MUTED, lines = 3, reserve = true)
            info.addView(showCast, LinearLayout.LayoutParams(plotW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        icons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        fillIcons()
        info.addView(icons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (look.poster) marginStart = dp(14) })
        return row
    }

    private fun icon(res: Int, name: String) = iconButton(res, name, sizeDp = Ui.TITLE_ICON, nameSp = 11f)

    /** The round icons, 8 dp apart: what each page has (the mock-up's lists) */
    private fun fillIcons() {
        val list = mutableListOf<IconPill>()
        if (mode == Mode.COLLECTION) { filmIcons(list); return }
        playButton = icon(Icons.PLAY, "Play").apply { setOnClickListener { pick()?.let { play(it) } } }
        if (mode == Mode.MOVIE || mode == Mode.EPISODE) list += playButton else playButton.visibility = View.GONE
        // mock 2026-11-28: Resume, restart, +, thumbs up, thumbs down, Trailer, More like this, Download
        if (mode == Mode.MOVIE || (mode == Mode.SHOW && matinee)) list += icon(Icons.RESTART, "Play from the start").apply {
            visibility = View.GONE
            setOnClickListener { pick()?.let { startOver = true; play(it) } }
            restartButton = this
        }
        if (mode != Mode.EPISODE) list += icon(Icons.MY_LIST, "My List").apply { setOnClickListener { toggleList() }; listButton = this }
        if (mode == Mode.MOVIE) list += icon(Icons.watched(false).icon, "Watched").apply { setOnClickListener { markMovieWatched() }; watchedButton = this }
        if ((mode == Mode.MOVIE && !sport) || mode == Mode.SHOW) {
            list += icon(R.drawable.ic_mq_thumb_up, "Thumbs up").apply { setOnClickListener { toggleThumb("up") }; upButton = this }
            list += icon(R.drawable.ic_mq_thumb_down, "Thumbs down").apply { setOnClickListener { toggleThumb("down") }; downButton = this }
        }
        if ((mode == Mode.MOVIE && !sport) || mode == Mode.SHOW) list += icon(R.drawable.ic_mq_trailer, "Trailer").apply {
            visibility = View.GONE
            setOnClickListener { officialTrailer(item, trailerYt) }
            trailerButton = this
        }
        if (mode != Mode.EPISODE && !sport && Tmdb.enabled && !matinee) list += icon(R.drawable.ic_mq_discover, "More like this").apply { setOnClickListener { moreLikeThis() } }
        if (mode == Mode.MOVIE || (mode == Mode.EPISODE && Downloads.enabled("episode"))) {
            // a sports replay and an episode download through the extension that takes their kind; no "replace your copy" for them
            list += icon(R.drawable.ic_mq_download, "Download").apply { visibility = View.GONE; setOnClickListener { enterDownload() }; downloadButton = this }
            list += icon(R.drawable.ic_mq_close, "Cancel download").apply { visibility = View.GONE; setOnClickListener { askCancel() }; cancelButton = this }
            if (mode == Mode.MOVIE && !sport) list += icon(Icons.REPLACE, "Replace your copy").apply { visibility = View.GONE; setOnClickListener { askRedownload() }; replaceButton = this }
        }
        // an episode with no extension for it on the server: Download is there, dimmed, with SOON; OK does nothing
        if (mode == Mode.EPISODE && !Downloads.enabled("episode")) list += icon(R.drawable.ic_mq_download, "Download").apply { alpha = 0.45f; soon = true }
        list.forEachIndexed { i, b ->
            icons.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(Ui.TITLE_ICON)).apply { if (i > 0) marginStart = dp(8) })
        }
        updateListButton()
        paintThumbs()
        paintWatched()
    }

    /**
     * A collection's buttons, on the chosen film (mock A2): Resume or Play, ↺ from the start (icon only,
     * only when part-watched), + My List, Download, Trailer, ⓘ the movie page. Hold OK opens the quick menu.
     */
    private fun filmIcons(list: MutableList<IconPill>) {
        playButton = icon(Icons.PLAY, "Play").apply { setOnClickListener { playFilm(fromStart = false) } }
        list += playButton
        list += icon(Icons.RESTART, "").apply { visibility = View.GONE; setOnClickListener { playFilm(fromStart = true) }; restartButton = this }
        list += icon(Icons.MY_LIST, "My List").apply { setOnClickListener { toggleList() }; listButton = this }
        list += icon(R.drawable.ic_mq_download, "Download").apply { visibility = View.GONE; setOnClickListener { enterDownload() }; downloadButton = this }
        list += icon(R.drawable.ic_mq_close, "Cancel download").apply { visibility = View.GONE; setOnClickListener { askCancel() }; cancelButton = this }
        // no Replace your copy here: its ↺ looked the same as From the start (mock A2 has no such button)
        list += icon(R.drawable.ic_mq_trailer, "Trailer").apply {
            visibility = View.GONE
            setOnClickListener { officialTrailer(target, trailerYt) }
            trailerButton = this
        }
        list += icon(R.drawable.ic_mq_info, "Movie page").apply { setOnClickListener { Session.open(this@TitleActivity, target) } }
        list.forEachIndexed { i, b ->
            b.setOnLongClickListener { v -> holdMenu(v); true }
            icons.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(FILM_ICON)).apply { if (i > 0) marginStart = dp(6) })
        }
        updateListButton()
    }

    /** Hold OK on a film, as before: its page, play from where you are or from the start, Mark as watched */
    private fun holdMenu(v: View) {
        val film = films.firstOrNull { it.id == target.id } ?: return
        val started = progressMs(film.id)
        val entries = mutableListOf(QuickMenu.Entry(R.drawable.ic_mq_trailer, "Movie page") { Session.open(this, film.item()) })
        if (started > 30_000) entries += QuickMenu.Entry(Icons.RESUME, "Play from ${clock(started)}") { playFilm(fromStart = false) }
        entries += QuickMenu.Entry(Icons.RESTART, "Play from the start") { playFilm(fromStart = true) }
        if (!Collections.watched(film.id)) entries += QuickMenu.Entry(Icons.watched(false), "Mark as watched") { markFilmWatched(film) }
        QuickMenu.menu(this, v, entries)
    }

    /** Resume (or ↺ from the start) on the chosen film: its sources may still be coming, then it plays when they are in */
    private fun playFilm(fromStart: Boolean) {
        startOver = fromStart
        val p = if (pendingLoad) null else pick()
        if (p != null) { play(p); return }
        autoplay = true
        rowFocus?.cancel()
        loadSources()
    }

    /** ◀ ▶ along the chosen film's buttons, ▲ ▼ to the film before or after (mock A2); past the ends, the zone's exits */
    private fun cardStep(f: View, dir: Int): Boolean? {
        if (!inside(icons, f)) return null
        return when (dir) {
            View.FOCUS_UP -> moveFilm(-1)
            View.FOCUS_DOWN -> moveFilm(1)
            else -> {
                val shown = (0 until icons.childCount).map { icons.getChildAt(it) }.filter { it.isShown && it.isFocusable }
                val i = shown.indexOf(f)
                if (i < 0) return null
                val next = shown.getOrNull(if (dir == View.FOCUS_LEFT) i - 1 else i + 1) ?: return false
                next.requestFocus()
                true
            }
        }
    }

    /** The film before or after becomes the chosen one: the remote lands on its Resume/Play, its sources follow after a pause */
    private fun moveFilm(by: Int): Boolean = traced("mq.moveFilm") { stepFilm(by) }

    private fun stepFilm(by: Int): Boolean {
        val i = films.indexOfFirst { it.id == target.id }
        val f = films.getOrNull(i + by) ?: return false
        selectFilm(f, load = false)
        if (LogFile.debugLogging) Timber.tag("MarqueeHold").d("film ${i + by + 1} of ${films.size}")
        prefetchAfter(f)
        playButton.requestFocus()
        rowFocus?.cancel()
        rowFocus = lifecycleScope.launch { kotlinx.coroutines.delay(350); if (target.id == f.id && pendingLoad) loadSources() }
        return true
    }

    /** The sources panel: "Sources" and its note on one baseline, the filter summary at the right, then the cards */
    private fun sourcesPanel(): LinearLayout {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Ui.PANEL, 10, this@TitleActivity)
            setPadding(dp(12), dp(12), dp(12), dp(4))
            clipChildren = false
            clipToPadding = false
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        sourcesHead = head
        val words = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = true }
        heading = label("Sources", 18f, bold = true)
        words.addView(heading)
        headNote = label("", 11f, Ui.MUTED)
        words.addView(headNote, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        head.addView(words, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        summary = pill(listOf("All", "Any quality"), arrow = false, sizeSp = 10f, quiet = true).apply { setOnClickListener { openSheet(sheet) } }
        // Refresh asks every add-on again, past the 10-minute list, and lets this title's DOWN sources be tried again
        val refresh = pill(listOf("Refresh"), arrow = false, sizeSp = 10f, quiet = true).apply { setOnClickListener { refreshSources() } }
        head.addView(refresh, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        head.addView(summary)
        // the summary pill's middle lines up with the note's (the count, what the indexers are doing), not the big heading's
        head.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val noteMid = words.top + headNote.top + headNote.height / 2f
            val dy = noteMid - (summary.top + summary.height / 2f)
            if (kotlin.math.abs(summary.translationY - dy) > 0.5f) summary.translationY = dy
            if (kotlin.math.abs(refresh.translationY - dy) > 0.5f) refresh.translationY = dy
        }
        p.addView(head)
        statusLine = label("", 13f, Ui.MUTED, lines = 3).apply { visibility = View.GONE; setPadding(0, dp(6), 0, 0) }
        p.addView(statusLine)
        p.addView(sourcesViewport(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        return p
    }

    /** 420 dp at the right; beside an open sheet, 400 dp with its right edge 10 dp off the sheet */
    private fun panelPlace(beside: Boolean) = FrameLayout.LayoutParams(dp(when { mode == Mode.COLLECTION -> Ui.COLL_PANEL_W; beside -> Ui.PANEL_W_BESIDE; mode == Mode.MOVIE -> Ui.PANEL_W_MOVIE; else -> Ui.PANEL_W }), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END).apply {
        topMargin = dp(Ui.PANEL_MARGIN); bottomMargin = dp(Ui.PANEL_MARGIN)
        marginEnd = dp(if (beside) Ui.SHEET_W + 10 else Ui.PANEL_MARGIN)
    }

    /** The cards in their own box: they stay inside it and fade out at its edges */
    private fun sourcesViewport(): View {
        val list = scrollList(this).apply {
            layoutManager = KeylineLayout(context)
            adapter = this@TitleActivity.adapter
            sourcesList = this
            // Android's stock list animation, so a card that a late add-on moves slides to its place; no change cross-fade, so a card whose text changes repaints in place
            itemAnimator = object : androidx.recyclerview.widget.DefaultItemAnimator() {
                override fun onMoveFinished(item: RecyclerView.ViewHolder) {
                    if (LogFile.debugLogging) Timber.tag("MarqueeOrder").d("anim move ${this@TitleActivity.adapter.sourceAt(item.bindingAdapterPosition)?.key}")
                }
            }.apply { supportsChangeAnimations = false }
            setPadding(0, dp(2), 0, dp(12))
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(20))
        }
        val viewport = FrameLayout(this)
        viewport.addView(list, match())
        // Download: the indexers can take a minute; say so in the middle of the empty list
        waitBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            addView(android.widget.ProgressBar(context).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.PAPER)
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(label("Searching your indexers…", 15f, Ui.TEXT).apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(4)) })
            addView(label("Each one is asked live, so this can take a minute", 12f, Ui.MUTED).apply { gravity = Gravity.CENTER })
        }
        viewport.addView(waitBox, match())
        // ...and once releases are listed, a thin moving bar along the top while the indexers are still out
        waitBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.PAPER)
            visibility = View.GONE
        }
        viewport.addView(waitBar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(4), Gravity.TOP))
        return viewport
    }

    /** The focused card or row sits one down from the top (the one above it in view), moved there at once */
    private class KeylineLayout(ctx: android.content.Context) : LinearLayoutManager(ctx) {
        override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
            val pos = getPosition(child)
            val above = if (pos > 0) child.height + ((child.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0) else 0
            val dy = child.top - (parent.paddingTop + above)
            if (dy == 0) return false
            parent.scrollBy(0, dy)
            return true
        }

        private var list: RecyclerView? = null
        override fun onAttachedToWindow(view: RecyclerView) { super.onAttachedToWindow(view); list = view }
        override fun onDetachedFromWindow(view: RecyclerView, recycler: RecyclerView.Recycler) { super.onDetachedFromWindow(view, recycler); list = null }

        /** A focused card that grew (or sits last, under the keyline) is moved up until its bottom is in view, never past the top */
        override fun onLayoutCompleted(state: RecyclerView.State?) {
            super.onLayoutCompleted(state)
            val rv = list ?: return
            val f = focusedChild ?: return
            val gap = (f.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
            val over = minOf(f.bottom + gap - (height - paddingBottom), f.top - paddingTop)
            if (over > 0) rv.post { rv.scrollBy(0, over) }
        }
    }

    /** A collection's films: the page centres the chosen card itself ([centre]), so the list never scrolls on its own to a focused button */
    private class CentreLayout(ctx: android.content.Context) : LinearLayoutManager(ctx) {
        companion object {
            var passes = 0; var watchFrom = 0L
            private val WHY = setOf("consumePendingUpdateOperations", "scrollStep", "onMeasure", "performTraversals", "doFrame", "dispatchLayout", "onLayout", "requestChildFocus", "onFocusChanged")
        }
        override fun onLayoutChildren(recycler: RecyclerView.Recycler?, state: RecyclerView.State?) {
            passes++
            if (watchFrom > 0) {
                // which path asked for it: a frame's layout, or pending adapter changes picked up by a scroll step
                val via = Throwable().stackTrace.map { it.methodName }.filter { it in WHY }.distinct().joinToString(">")
                // the views that asked for this layout: flagged, with no flagged child (the request starts there)
                val asked = ArrayList<String>()
                fun walk(v: View) {
                    // a hidden view keeps its flag until it shows again, so it never asked for this one
                    if (!v.isLayoutRequested || v.visibility == View.GONE) return
                    val kids = (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).map { g.getChildAt(it) }.filter { it.isLayoutRequested && it.visibility != View.GONE } }.orEmpty()
                    if (kids.isEmpty()) asked.add(v.javaClass.simpleName + ((v as? TextView)?.text?.let { " '" + it.take(24) + "'" } ?: "")) else kids.forEach { walk(it) }
                }
                for (i in 0 until childCount) getChildAt(i)?.let { walk(it) }
                Timber.tag("Marquee").i("fold: list layout at +${android.os.SystemClock.uptimeMillis() - watchFrom} ms via $via; asked by ${asked.joinToString().ifEmpty { "the list or a parent" }}")
            }
            super.onLayoutChildren(recycler, state)
        }
        override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean) = true
    }

    private fun inside(parent: View, v: View): Boolean {
        var p: View? = v
        while (p != null) { if (p === parent) return true; p = p.parent as? View }
        return false
    }

    // ================================================================ the filter sheet

    private fun buildSheet() {
        sheet.clear()
        sheet.title(if (downloading) "Filter releases" else "Filter sources")
        // From first, then the cut and the source (they shape the rest), then resolution, picture, sound
        val froms = fromOptions()
        chips("From", froms)
        // only the chips some listed source is on, like From (a ticked chip still shows, see chips())
        listOf("Edition" to EDITIONS, "Source" to ORIGINS, "Resolution" to RES, "Picture" to PIC, "Sound" to SND).forEach { (g, all) ->
            val there = listed().mapNotNull { chipOf(g, it) }.toSet()
            chips(g, all.filter { it in there })
        }
    }

    /** One group of tick chips; OK ticks one or unticks it, any number per group */
    private fun chips(group: String, options: List<String>) =
        // a ticked chip always shows, so it can be unticked, even when no source here has it
        sheet.multi(group, options + (pickedIn(group) - options.toSet()), { pickedIn(group) }) { now ->
            // the filter had given way (nothing ticked): the other groups stay as shown here, for this page
            if (givenWay) { groups().forEach { picked[it] = mutableSetOf(); TitleFilters.set(filterKey(), it, emptySet()) }; givenWay = false }
            picked[group] = now.toMutableSet()
            TitleFilters.set(filterKey(), group, now)
            refilter()
        }

    /** What's ticked in a group: as set for this title, else where Settings > Sources starts it (none while it gives way) */
    private fun pickedIn(group: String): Set<String> = if (givenWay) emptySet() else picked.getOrPut(group) {
        (TitleFilters.get(filterKey(), group) ?: when (group) {
            "Resolution" -> when (Prefs.defaultRes) { "4K" -> setOf("4K"); "1080p" -> setOf("1080p"); else -> emptySet() }
            "Picture" -> if ("DV" in Prefs.defaultMust) setOf("Dolby Vision") else emptySet()
            "Sound" -> if ("Atmos" in Prefs.defaultMust) setOf("Atmos") else emptySet()
            else -> emptySet()
        }).toMutableSet()
    }

    /** Whose filter this is: the show (every episode shares it) or the film; in a collection, the chosen film */
    private fun filterKey(): String = if (mode == Mode.COLLECTION) videoId else item.id

    /** A filter chip picked: the list starts again at its best (its top), not where the last list was scrolled */
    private fun refilter() {
        filtersTouched = true
        forgetSources()
        render()
        sourcesList.scrollToPosition(0)
    }

    /**
     * The From chips, built from the sources listed (so they change while an add-on is still answering): your own
     * server first, then each add-on in the order of Settings → Add-ons. In Download: where the releases come from.
     */
    private fun fromOptions(): List<String> {
        if (downloading) return releaseCounts.keys.toList()
        return sources.sortedWith(compareBy({ if (it.local) 0 else 1 }, { it.addonRank }, { it.provider })).map { it.provider }.distinct()
    }

    /** The sheet open: the panel moves beside it and turns almost solid; the left column dims. Modern's sources stay exactly where they are, the sheet opens at the right */
    override fun onSheet(open: Boolean) {
        if (!matinee) panel.layoutParams = panelPlace(beside = open)
        else sheet.view.setBackgroundColor(if (open) Ui.SHEET_PANEL else Ui.SHEET) // the sheet covers the panel's edge cleanly, nothing shows through
        panel.background = round(if (open) Ui.SHEET_PANEL else Ui.PANEL, 10, this)
        left.alpha = if (open) 0.45f else 1f
        if (open) buildSheet()
        paintHeading()
    }

    private fun optionsOf(group: String): List<String> = when (group) {
        "From" -> fromOptions(); "Edition" -> EDITIONS; "Source" -> ORIGINS
        "Resolution" -> RES; "Picture" -> PIC; else -> SND
    }

    /** Groups shown in this screen's sheet */
    private fun groups() = listOf("From", "Edition", "Source", "Resolution", "Picture", "Sound")

    private fun on() = groups().any { pickedIn(it).isNotEmpty() }

    /** The chip a source is on in a group; null when it is on none */
    private fun chipOf(group: String, s: Source): String? = when (group) {
        "Edition" -> editionChip(s); "Source" -> originChip(s); "Resolution" -> resChip(s); "Picture" -> picChip(s); else -> soundChip(s)
    }

    private fun matches(s: Source): Boolean {
        // a group with nothing ticked lets everything through; with ticks, only sources on a ticked chip
        fun ok(group: String, chip: String?) = pickedIn(group).let { it.isEmpty() || chip in it }
        val from = if (!downloading) s.provider else if (s.local) YOUR_COPY else short(s.addon.name)
        return ok("From", from) &&
            ok("Edition", editionChip(s)) && ok("Source", originChip(s)) && ok("Resolution", resChip(s)) &&
            ok("Picture", picChip(s)) && ok("Sound", soundChip(s))
    }

    // ================================================================ the keys

    /**
     * The page's zones, declared once: ▶ from anywhere on the left lands where the remote last was on
     * the right (the filter pill or a source), ◀ from the panel where it last was on the left; ◀ from the
     * left column opens the menu; ▶ at the panel's edge opens the filters. In Download, ◀ leaves it.
     */
    private fun declareZones() {
        if (matinee) { matineeZones(); return }
        val toRight = Exit.To { rightZone() }
        val toLeftSide = Exit.Do { if (downloading) leaveDownload() else toLeft() }
        val filters = { sheet }
        iconsZone = if (mode == Mode.COLLECTION) zone("film", rowsList) {
            // the chosen film's buttons: ◀ past the first opens the menu, ▶ past the last goes to the sources
            right = toRight
            entry = { playButton.takeIf { it.isShown } ?: Zone.firstFocusable(icons) }
            step = { f, dir, _ -> cardStep(f, dir) }
        } else zone("icons", icons) {
            right = toRight
            entry = { playButton.takeIf { it.isShown } ?: Zone.firstFocusable(icons) }
        }
        // the movie's cast row under its buttons: ▼ from the buttons when it's there, ▲ back
        castZone = castRow?.let { row -> zone("cast", row) { right = toRight; up = Exit.To { iconsZone } } }
        // the zone is the whole head row, so ◀ from the summary reaches Refresh (it sat outside every zone in 0.2.82)
        filterZone = zone("filter", sourcesHead) { left = Exit.Do { toLeft() }; right = Exit.ToSheet; sheet = filters; entry = { summary } }
        sourcesZone = zone("sources", sourcesList) {
            left = toLeftSide; right = Exit.ToSheet; sheet = filters
            entry = { sourcesList.findViewHolderForAdapterPosition(0)?.itemView ?: sourcesList.getChildAt(0) }
        }
        stack(filterZone, sourcesZone)
        val leftZones = mutableListOf(iconsZone)
        // the strip lands on the season you're in
        if (mode == Mode.SHOW) pillsZone = zone("pills", pills.view) { right = toRight; entry = { pills.chosenView() } }.also { leftZones += it }
        if (mode == Mode.SHOW) listZone = zone("list", rowsList) {
            right = toRight
            entry = { rowView(rows.items.indexOfFirst { it.next }.coerceAtLeast(0)) ?: rowsList.getChildAt(0) }
        }.also { leftZones += it }
        if (mode == Mode.COLLECTION) {
            // the collection's buttons on the page line sit above the films: ▲ from the first film, ▼ back
            val z = zone("collection", collIcons) { right = toRight }
            collZone = z
            z.down = Exit.To { iconsZone }
            iconsZone.up = Exit.To { z }
            leftZones += z
        }
        if (leftZones.size > 1 && mode != Mode.COLLECTION) stack(*leftZones.toTypedArray()) else if (mode != Mode.COLLECTION) iconsZone.down = toRight
        castZone?.let { cz -> iconsZone.down = Exit.To { if (castReady) cz else rightZone() } }
        // ▲ from the buttons jumps to the sources; ▼ stays on the cast, ◀ the menu, ▶ past the last button the sources
        if (mode != Mode.COLLECTION) iconsZone.up = toRight
        // ▼ from the season chips is Android's own pick, the row nearest below the chip, not the list's remembered spot
        // (a held ▼ still stops at the chips, as at every zone's edge)
        listZone?.let { lz ->
            val upNext = lz.entry
            lz.entry = { currentFocus?.takeIf { pills.contains(it) }?.focusSearch(View.FOCUS_DOWN)?.takeIf { lz.contains(it) } ?: upNext() }
            pillsZone?.down = Exit.To { lz.apply { last = null; lastPos = androidx.recyclerview.widget.RecyclerView.NO_POSITION } }
        }
        if (single) {
            // no panel to the right: ◀ ▶ change the season, Back from the list goes to the season line, then leaves
            val seasonKeys: (View, Int, android.view.KeyEvent) -> Boolean? = { _, dir, e ->
                if (dir == View.FOCUS_LEFT || dir == View.FOCUS_RIGHT) { if (e.repeatCount == 0) seasonStep(if (dir == View.FOCUS_LEFT) -1 else 1); true } else null
            }
            iconsZone.right = Exit.Stay
            iconsZone.up = Exit.Stay
            pillsZone?.right = Exit.Stay
            pillsZone?.step = seasonKeys
            listZone?.right = Exit.Stay
            listZone?.step = seasonKeys
            listZone?.back = Exit.To { pillsZone!! }
            sourcesZone.left = Exit.Do { closePanel() }
            filterZone.left = Exit.Do { closePanel() }
        }
        val start = if (asOverlay) filterZone else listZone ?: iconsZone
        zones(start, *(leftZones + listOfNotNull(castZone)).toTypedArray(), filterZone, sourcesZone)
    }

    /** Where ▶ lands on the panel: where the remote last was there, else the first source, else the filter pill */
    private fun rightZone(): Zone {
        val hasSources = adapter.itemCount > 0
        return lastOf(filterZone, sourcesZone)?.takeIf { it !== sourcesZone || hasSources } ?: if (hasSources) sourcesZone else filterZone
    }

    /** The sources were replaced (another episode, Download): coming back starts at the first */
    private fun forgetSources() { if (::sourcesZone.isInitialized) forget(sourcesZone) }

    /** The name in the header: a collection drops its " Collection" (mock: MISSION: IMPOSSIBLE) */
    private fun shownName() = if (mode == Mode.COLLECTION) item.name.replace(Regex("""\s+collection$""", RegexOption.IGNORE_CASE), "") else item.name

    private fun toRight() { if (noPanel && !panelOut) openPanel() else focus(rightZone()) }

    /** [single] shows: the sources panel slides in from the right over the list, and takes the remote */
    private fun openPanel() {
        if (matinee) { matineeSources(true); return }
        if (panelOut) return
        panelOut = true
        panel.visibility = View.VISIBLE
        panel.translationX = dp(Ui.PANEL_W + Ui.PANEL_MARGIN).toFloat()
        panel.animate().translationX(0f).setDuration(200).start()
        panel.post { focus(rightZone()) }
    }

    /** Back or ◀ on the slid-in panel: it slides out and the remote goes back to the episode */
    private fun closePanel() {
        if (matinee) { matineeSources(false); return }
        if (!panelOut) return
        panelOut = false
        panel.animate().translationX(dp(Ui.PANEL_W + Ui.PANEL_MARGIN).toFloat()).setDuration(160).withEndAction { if (!panelOut) panel.visibility = View.GONE }.start()
        (if (matinee && !drawerOpen) tabsZone else listZone)?.let { focus(it) }
    }

    /** ◀ ▶ on a [single] show: the season before or after, the remote on its UP NEXT row (else its first) */
    private fun seasonStep(by: Int) {
        val to = seasons.filter { it >= 0 }.let { it.getOrNull(it.indexOf(season) + by) } ?: return
        val inList = currentFocus?.let { inside(rowsList, it) } == true
        showSeason(to)
        if (inList) rowsList.post { itemAt(rowsList, rows.items.indexOfFirst { it.next }.coerceAtLeast(0)) }
    }

    private fun toLeft() {
        val z = lastOf(iconsZone, *listOfNotNull(pillsZone, listZone, collZone).toTypedArray()) ?: listZone ?: iconsZone
        if (!focus(z)) focus(iconsZone)
    }

    private fun rowView(pos: Int): View? = when {
        ::mList.isInitialized -> mList.findViewHolderForAdapterPosition(pos)?.itemView
        ::rowsList.isInitialized -> rowsList.findViewHolderForAdapterPosition(pos)?.itemView
        else -> null
    }

    /** Runs [block] once, just before the next frame is drawn (after the layout that frame needs) */
    private fun afterLayout(v: View, block: () -> Unit) {
        val vto = v.viewTreeObserver
        vto.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                v.viewTreeObserver.removeOnPreDrawListener(this)
                block()
                return true
            }
        })
        v.invalidate()
    }

    private fun itemAt(list: RecyclerView, pos: Int) {
        val n = list.adapter?.itemCount ?: 0
        if (pos !in 0 until n) return
        list.findViewHolderForAdapterPosition(pos)?.itemView?.let { if (it.requestFocus()) return }
        list.scrollToPosition(pos)
        list.post { list.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
    }

    override fun back() {
        if (panelOut && !sheetOpen && !menu.isOpen) { closePanel(); return }
        if (drawerOpen && !sheetOpen && !menu.isOpen) { closeDrawer(); return }
        if (downloading && !sheetOpen && !menu.isOpen) { leaveDownload(); return }
        super.back()
    }

    // ================================================================ Matinee: the Modern skin's own page

    private lateinit var mResume: LinearLayout
    private lateinit var mResumeRow: ResumeRow
    private lateinit var mHeroButtons: LinearLayout
    private lateinit var mTabs: LinearLayout
    private lateinit var mDrawer: FrameLayout
    private lateinit var mDrawerTabs: LinearLayout
    private lateinit var mSeasonList: LinearLayout
    /** The drawer's left anchors: seasons (and their blocks of 100) on Episodes, the parts of the cast on Cast */
    private lateinit var mAnchors: dev.icaruslab.marquee.marquee.skin.Anchors
    private lateinit var mSeasonScroll: View
    private lateinit var mSourcesBox: FrameLayout
    private lateinit var mBody: LinearLayout
    private lateinit var mEmpty: TextView
    /** The drawer's middle: the rows, or the sources in their place */
    private lateinit var mListBox: FrameLayout
    /** The drawer's list: the episodes (a show), the films (a collection) */
    private lateinit var mList: RecyclerView
    private val mHeroParts = mutableListOf<View>()
    private var mYour: LinearLayout? = null
    private var mYourPic: ImageView? = null
    private var mYourTitle: TextView? = null
    private var mYourDesc: TextView? = null
    private var drawerOpen = false
    /** The open tab: [EPISODES] (or the film's sources), [LIKE], [CAST], [TRAILERS] */
    private var tabNow = EPISODES
    private var tabsZone: Zone? = null
    private var seasonsZone: Zone? = null
    private var drawerTabsZone: Zone? = null

    // no Trailers tab: the trailer button sits in the icon row
    private fun matineeTabs() = if (mode == Mode.COLLECTION) listOf(EPISODES) else listOf(EPISODES, LIKE, CAST)
    private fun matineeTabName(t: Int) = when (t) {
        EPISODES -> when (mode) { Mode.MOVIE -> "Sources"; Mode.COLLECTION -> "Films"; else -> "Episodes" }
        LIKE -> "Similar titles"; CAST -> "Cast"; else -> "Trailers"
    }

    private fun View.detach(): View = also { (parent as? android.view.ViewGroup)?.removeView(this) }

    /**
     * Lays the page out as the mock (boards 2, 3, 7): the parts today's page already fills (name or logo, story,
     * meta line, people, buttons, the episode list) are moved into the hero and the drawer, so everything that
     * reads, parses and plays stays one code path; only where things sit differs.
     */
    private fun buildMatinee(page: FrameLayout) {
        val look = skin.title
        if (!::rowsList.isInitialized) rowsList = scrollList(this).apply { itemAnimator = null; layoutManager = KeylineLayout(context); adapter = rows }
        // a collection keeps its own film list (unused here); the drawer lists its films as rows, like episodes
        if (mode == Mode.COLLECTION) rows.big = true
        // the remote's episode grows taller with more of its story (its width stays)
        if (mode == Mode.SHOW) rows.grow = true
        mList = if (mode == Mode.COLLECTION) scrollList(this).apply { itemAnimator = null; layoutManager = KeylineLayout(context); adapter = rows } else rowsList
        // the hero: name, story, meta line, people, then the buttons and the big Resume
        val hero = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val slot = (if (mode == Mode.COLLECTION) headText else name.parent as View).detach()
        hero.addView(slot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(look.logoH)))
        val story = (when (mode) { Mode.SHOW -> sdesc; Mode.COLLECTION -> headDesc.also { it.visibility = View.VISIBLE }; else -> plot }).detach() as TextView
        story.textSize = look.plotSp + 1
        story.maxLines = 3
        hero.addView(story, column(top = 12))
        hero.addView(meta.view.detach(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        val people = (when (mode) { Mode.SHOW -> showCast; Mode.COLLECTION -> null; else -> facts })?.detach()
        if (people != null) {
            // the hero's people line: Starring and Director (a film) or Created by (a show); Cast has the rest
            (people as? TextView)?.let { it.maxLines = 3; it.minLines = 3; it.textSize = look.plotSp }
            hero.addView(people, column(top = 8))
        }
        mHeroButtons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        playButton.visibility = View.GONE
        mHeroButtons.addView(icons.detach(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        // a small Resume (or Play) button; beside it, quietly, how far you are and the source it plays
        //
        // the Resume row template (skin/ResumeRow.kt): the button, how far you are, the source it plays
        mResumeRow = ResumeRow(this)
        mResume = mResumeRow.button.apply {
            setOnClickListener { resumeNow() }
            setOnLongClickListener { openPanel(); true }
        }
        val row = mResumeRow.view
        mHeroButtons.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        hero.addView(mHeroButtons, column(top = 22))
        // the hero's place for a collection that could not load: Try again where Resume sits, the message above it
        if (mode == Mode.COLLECTION) placeRetry = { words, retry ->
            val parts = (0 until mResumeRow.view.childCount).map { mResumeRow.view.getChildAt(it) }
            parts.forEach { it.visibility = View.GONE }
            mResumeRow.view.addView(retry)
            mHeroButtons.addView(words, mHeroButtons.indexOfChild(mResumeRow.view), column(top = 12))
            val off = {
                val had = retry.hasFocus()
                mHeroButtons.removeView(words)
                mResumeRow.view.removeView(retry)
                parts.forEach { it.visibility = View.VISIBLE }
                if (had) mResume.requestFocus()
            }
            off
        }
        page.addView(hero, FrameLayout.LayoutParams(dp(HERO_W), FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(Ui.EDGE); topMargin = dp(HERO_TOP)
        })
        mHeroParts += hero
        // the episode you're on, at the right (a show)
        if (mode == Mode.SHOW || mode == Mode.COLLECTION) {
            val your = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.INVISIBLE }
            your.addView(label(if (mode == Mode.COLLECTION) "YOUR FILM" else "YOUR EPISODE", 11f, Ui.ACCENT, bold = true).apply { letterSpacing = 0.1f })
            val pic = FrameLayout(this).apply { background = round(Ui.SURFACE_2, 8, this@TitleActivity); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND }
            mYourPic = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            pic.addView(mYourPic, match())
            your.addView(pic, LinearLayout.LayoutParams(dp(YOUR_W), dp(YOUR_W * 9 / 16)).apply { topMargin = dp(6) })
            mYourTitle = label("", 16f, bold = true, lines = 1, reserve = true)
            your.addView(mYourTitle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            mYourDesc = label("", 14f, Ui.TEXT, lines = 3, reserve = true).apply { alpha = 0.85f }
            your.addView(mYourDesc, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            page.addView(your, FrameLayout.LayoutParams(dp(YOUR_W), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                marginEnd = dp(YOUR_END); bottomMargin = dp(TAB_BAR_H + 24)
            })
            mYour = your
            mHeroParts += your
        }
        // the tab bar at the foot of the page
        mTabs = tabStrip(drawer = false)
        page.addView(mTabs, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(TAB_BAR_H), Gravity.BOTTOM).apply { marginStart = dp(Ui.EDGE) })
        mHeroParts += mTabs
        // the drawer: the same tabs at the top, the seasons at the left, the list, and Options
        mDrawer = FrameLayout(this).apply { background = round(Ui.BG, 0, this@TitleActivity).apply { alpha = DRAWER_ALPHA }; visibility = View.GONE; isClickable = true }
        mDrawerTabs = tabStrip(drawer = true)
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = round(Ui.SURFACE, 0, this@TitleActivity) }
        top.addView(mDrawerTabs, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        top.addView(label(item.name.uppercase(), 14f, Ui.MUTED, bold = true).apply { letterSpacing = 0.06f },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(Ui.EDGE / 2) })
        mDrawer.addView(top, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(TAB_BAR_H)).apply { })
        top.setPadding(dp(Ui.EDGE), 0, 0, 0)
        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        mSeasonList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(4), dp(4), dp(4), dp(4)) }
        mSeasonScroll = vScroll(this, mSeasonList)
        mAnchors = dev.icaruslab.marquee.marquee.skin.Anchors(mSeasonList)
        // the Cast list scrolled by hand lights the part it is in
        mList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { if (tabNow == CAST && rv.hasFocus()) castAnchorAt((rv.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()) }
        })
        body.addView(mSeasonScroll, LinearLayout.LayoutParams(dp(SEASONS_W), LinearLayout.LayoutParams.MATCH_PARENT))
        val listBox = FrameLayout(this)
        mListBox = listBox
        listBox.addView(mList.detach(), match())
        mEmpty = label("Nothing here yet", 15f, Ui.MUTED).apply { visibility = View.GONE }
        listBox.addView(mEmpty, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
        body.addView(listBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(16) })
        // the sources sit to the right, ghosted and half off the screen; ▶ slides everything left so they light up
        mSourcesBox = FrameLayout(this).apply { alpha = GHOST }
        body.addView(mSourcesBox, LinearLayout.LayoutParams(dp(Ui.PANEL_W), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginStart = dp(16) })
        mBody = body
        if (mode == Mode.MOVIE) {
            // a film: no episodes, so its Sources tab opens the drawer on the sources alone, from the left edge
            // (under the tabs) across the screen; the filter sidebar slides in from the right as ever
            listBox.visibility = View.GONE
            mSourcesBox.alpha = 1f
            // not the whole width: cards that long read badly on a big screen
            mSourcesBox.layoutParams = LinearLayout.LayoutParams(dp(FILM_SOURCES_W), LinearLayout.LayoutParams.MATCH_PARENT)
            // and never under the filter sheet: the cards end a gap short of where the sheet opens, so both show side by side
            mSourcesBox.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val at = IntArray(2).also { v.getLocationInWindow(it) }[0] - body.translationX.toInt()
                val w = (resources.displayMetrics.widthPixels - dp(Ui.SHEET_W) - dp(SHEET_GAP) - at).coerceIn(dp(SHEET_GAP), dp(FILM_SOURCES_W))
                val lp = v.layoutParams
                if (lp.width != w) v.post { lp.width = w; v.layoutParams = lp }
            }
        }
        // the body slides left inside a frame that ends at the menu's edge, so what slides out never shows under the menu
        val clip = FrameLayout(this).apply { clipChildren = true; clipToPadding = true }
        clip.addView(body, FrameLayout.LayoutParams(resources.displayMetrics.widthPixels - dp(Ui.EDGE) + dp(slide()), FrameLayout.LayoutParams.MATCH_PARENT))
        mDrawer.addView(clip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            marginStart = dp(Ui.EDGE); topMargin = dp(TAB_BAR_H + 16); bottomMargin = dp(16)
        })
        page.addView(mDrawer, match())
        paintSeasonList()
    }

    /** How far the drawer slides for the sources: past the seasons (a show), or (a collection) most of the sources' width, so the film cards get the room */
    private fun slide() = if (mode == Mode.COLLECTION) Ui.PANEL_W - COLL_PEEK else SLIDE

    private fun findTexts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is android.view.ViewGroup -> (0 until v.childCount).flatMap { findTexts(v.getChildAt(it)) }
        else -> emptyList()
    }

    /** A row of tabs: on the page they open the drawer on that tab; in the drawer the remote on one shows it */
    private fun tabStrip(drawer: Boolean): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (!drawer) background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.BG, android.graphics.Color.TRANSPARENT), floatArrayOf(0.4f, 1f))
        clipChildren = false; clipToPadding = false
        matineeTabs().forEachIndexed { i, t ->
            val tab = skinTab(matineeTabName(t)).apply {
                tag = t
                // the page's bar only shows which tab is open: the remote comes into the drawer's own tabs (the grid's TABS row)
                if (drawer) setOnFocusChangeListener { _, has -> if (has && t != tabNow) openTab(t) } else isFocusable = false
                setOnClickListener { if (drawer) openTab(t) else openDrawer(t) }
            }
            addView(tab, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (i > 0) marginStart = dp(10) })
        }
    }

    private fun tabView(strip: LinearLayout, t: Int): View? = (0 until strip.childCount).map { strip.getChildAt(it) }.firstOrNull { it.tag == t }

    /** Down or OK on a tab: the drawer opens over the page on it (a film's Sources: the sources slide in instead) */
    private fun openDrawer(t: Int) {
        showDrawer(t)
        mDrawer.post { focus(if (panelOut) rightZone() else if (rows.itemCount > 0) listZone!! else drawerTabsZone!!) }
    }

    /** The drawer over the page, open on tab [t]; the remote stays where it is (the grid moves it) */
    private fun showDrawer(t: Int) {
        if (drawerOpen) { if (t != tabNow) openTab(t); return }
        drawerOpen = true
        mDrawer.alpha = 0f
        mDrawer.visibility = View.VISIBLE
        mDrawer.animate().alpha(1f).setDuration(160).start()
        for (v in mHeroParts) v.visibility = View.INVISIBLE
        openTab(t)
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        mDrawer.animate().alpha(0f).setDuration(140).withEndAction { if (!drawerOpen) mDrawer.visibility = View.GONE }.start()
        for (v in mHeroParts) v.visibility = View.VISIBLE
        if (mode == Mode.SHOW) mYour?.visibility = if (mYourTitle?.text.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
        // the remote goes back to Resume, the row over the tabs
        playZone?.let { focus(it) }
    }

    /** Shows tab [t] in the drawer: a show's episodes (the season you're in), or the other tabs' rows */
    private fun openTab(t: Int) {
        tabNow = t
        for (strip in listOf(mTabs, mDrawerTabs)) for (i in 0 until strip.childCount) strip.getChildAt(i).let { it.isSelected = it.tag == t }
        mSeasonScroll.visibility = if ((t == EPISODES && mode == Mode.SHOW) || t == CAST) View.VISIBLE else View.GONE
        // the other tabs' rows are as wide as a film's sources, never the whole screen
        (mListBox.layoutParams as LinearLayout.LayoutParams).let { lp ->
            val (w, weight) = if (t == EPISODES) 0 to 1f else dp(FILM_SOURCES_W) to 0f
            if (lp.width != w || lp.weight != weight) { lp.width = w; lp.weight = weight; mListBox.layoutParams = lp }
        }
        // a film's first tab is its sources; any other tab puts the rows back
        sourcesShown(mode == Mode.MOVIE && t == EPISODES)
        if (panelOut) return
        if (t == EPISODES && mode == Mode.COLLECTION) paintMatineeFilms()
        else if (t == EPISODES) { showSeason(season); paintSeasonList() } else {
            rowsGen++
            rows.set(tabRows(t))
            if (t == CAST) paintCastAnchors()
        }
        mEmpty.visibility = if (rows.itemCount == 0 && t != EPISODES) View.VISIBLE else View.GONE
    }

    /** The rows of a tab that isn't a season: TMDB's similar titles, the cast, the trailers */
    private fun tabRows(t: Int): List<TitleRow> = when (t) {
        // the Collections card without play: poster, story, how far you are; OK opens the title's own page
        // the hero's meta line on each card: year, runtime, score, the language spelled out, genres (once its details are in)
        LIKE -> likes.map {
            val m = likeMeta[it.id]
            fun text(k: String) = m?.optString(k)?.takeIf { v -> v.isNotEmpty() && v != "null" }.orEmpty()
            TitleRow("$LIKE_ID${it.id}", it.name, listOf(if (it.type == "movie") "Film" else "Show", watchedText(it.id)).filter { y -> y.isNotEmpty() }.joinToString("  ·  "),
                it.poster, poster = true, card = true, desc = it.description, progress = progressOf(it.id),
                meta = MetaLine.of(text("releaseInfo").ifEmpty { it.year }, text("runtime"), "", text("imdbRating"), it),
                lang = likeLang[it.id].orEmpty(), genres = MetaLine.genres(m),
                // two lines under the story, as a collection's film: Starring, then Director (a show's writer when it has no director)
                people = m?.let { d -> listOf("Starring" to names(d, "cast", 3), "Director" to names(d, "director", 2),
                    "Writer" to if (names(d, "director", 1).isEmpty() && it.type != "movie") names(d, "writer", 2) else "") }.orEmpty()
                    .filter { p -> p.second.isNotEmpty() }.take(2).joinToString("\n") { p -> "${p.first} ${p.second}" })
        }
        // the cast under Starring, then each part of the people behind it under its own heading
        CAST -> people.withIndex().groupBy { (_, p) -> if (p.role in CREW_PARTS) p.role else "Starring" }.flatMap { (part, list) ->
            listOf(TitleRow("head:$part", part, "", "", poster = true, heading = true)) +
                list.map { (i, p) -> TitleRow("$CAST_ID$i", p.name, if (part == "Starring") p.role else "", p.photo, poster = true) }
        }
        TRAILERS -> if (mode == Mode.MOVIE) listOfNotNull(trailerYt?.let { TitleRow("trailer:0:$it", "Official trailer", item.name, "https://img.youtube.com/vi/$it/mqdefault.jpg", poster = false, trailer = it) })
            else trailers.flatMap { (n, ids) -> ids.mapIndexed { i, (yt, title) -> TitleRow("trailer:$n:$yt", title.ifEmpty { "Season $n · Trailer ${i + 1}" }, "Season $n", "https://img.youtube.com/vi/$yt/mqdefault.jpg", poster = false, trailer = yt) } }
        else -> emptyList()
    }

    /** The seasons at the drawer's left: one line each, and the season you're in split in blocks of 100 when longer */
    private fun paintSeasonList() {
        if (!::mSeasonList.isInitialized) return
        if (tabNow != EPISODES) return
        val list = ArrayList<dev.icaruslab.marquee.marquee.skin.Anchors.Anchor>()
        var chosen = 0
        for (s in seasons.filter { it >= 0 }) {
            val n = episodes.count { it.optInt("season") == s }
            if (s == season) chosen = list.size
            // the remote on a season shows it, as on a tab
            list += dev.icaruslab.marquee.marquee.skin.Anchors.Anchor(if (s == 0) "Specials" else "Season $s", n,
                focus = { if (s != season) { showSeason(s); paintSeasonList() } }, pick = { if (s != season) { showSeason(s); paintSeasonList() } }, hold = { v -> seasonHeld(seasons.indexOf(s), v) })
            // a long season: its blocks of 100 under it, each a jump in the one list
            if (s == season && n > BLOCK) for (start in 0 until n step BLOCK) {
                list += dev.icaruslab.marquee.marquee.skin.Anchors.Anchor("${start + 1}–${minOf(start + BLOCK, n)}", small = true,
                    focus = { (mList.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(start, 0) }, pick = { itemAt(mList, start) })
            }
        }
        mAnchors.set(list, chosen)
    }

    /** Cast: one anchor per part (Starring, Directed by, ...) with its count; the remote on one jumps the one list to it */
    private fun paintCastAnchors() {
        if (!::mAnchors.isInitialized) return
        val heads = rows.items.withIndex().filter { it.value.heading }
        mAnchors.set(heads.mapIndexed { i, (at, head) ->
            val end = heads.getOrNull(i + 1)?.index ?: rows.items.size
            dev.icaruslab.marquee.marquee.skin.Anchors.Anchor(head.title, end - at - 1,
                // ▶ from the part goes to its first person, wherever the list could scroll to
                focus = { listZone?.let { forget(it); it.lastPos = at + 1 }; (mList.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(at, 0); mAnchors.choose(i) },
                pick = { itemAt(mList, at + 1) })
        }, 0)
    }

    /** The anchor of the part the Cast list shows at its top */
    private fun castAnchorAt(pos: Int) {
        if (pos < 0 || !::mAnchors.isInitialized) return
        val i = rows.items.take(pos + 1).count { it.heading } - 1
        if (i >= 0) mAnchors.choose(i)
    }

    /** The episode you're on, at the hero's right: its still, how far in, its name and story */
    private fun paintYour() {
        val your = mYour ?: return
        if (mode == Mode.COLLECTION) {
            val f = films.firstOrNull { it.id == videoId } ?: return
            mYourPic?.load("https://images.metahub.space/background/medium/${f.id}/img")
            mYourTitle?.text = listOf(f.title, f.year).filter { it.isNotEmpty() }.joinToString("  ·  ")
            mYourDesc?.text = filmMeta[f.id]?.optString("description")?.trim()?.takeIf { it != "null" }.orEmpty()
            if (!drawerOpen) your.visibility = View.VISIBLE
            return
        }
        val ep = upNextEpisode() ?: return
        val id = ep.optString("id")
        ep.optString("thumbnail").takeIf { it.startsWith("http") }?.let { mYourPic?.load(it) }
        mYourTitle?.text = "S${ep.optInt("season")} E${ep.optInt("episode")}  ·  ${ep.optString("name", ep.optString("title")).ifEmpty { "Episode ${ep.optInt("episode")}" }}"
        val story = listOf("overview", "description").map { ep.optString(it).trim() }.firstOrNull { it.isNotEmpty() && it != "null" }.orEmpty()
        // progress lives beside Resume only; the card is a plain frame with the story
        mYourDesc?.text = story
        if (!drawerOpen) your.visibility = View.VISIBLE
    }

    /** The big button: Resume or Play, with the episode it plays (a show) */
    private fun paintResume() {
        if (!matinee || !::mResumeRow.isInitialized) return
        // the sources in are another episode's, one the remote only passed over: Resume stays as it was
        if (mode == Mode.SHOW && resumeId.isNotEmpty() && videoId != resumeId) return
        val resume = resumeMs() > 30_000
        val words = if (resume) "Resume" else "Play"
        // what it plays: the episode (a show), and the source it will use: quality and add-on
        val ep = when {
            mode == Mode.SHOW && videoId.isNotEmpty() -> seasonEpisode(videoId).let { (s, e) -> "S$s E$e" }
            // a collection: the film it plays, its name cut short so the button stays small
            mode == Mode.COLLECTION -> films.firstOrNull { it.id == videoId }?.title?.let { if (it.length > 22) it.take(21) + "…" else it }.orEmpty()
            else -> ""
        }
        val src = sourceWords()
        val pct = if (videoId.isEmpty()) 0f else progressOf(videoId)
        val left = minutesLeft(videoId)
        mResumeRow.set(listOf(words, ep).filter { it.isNotEmpty() }.joinToString("  ·  "), if (resume) pct else 0f,
            if (left > 0) Session.leftText(left.toLong()) else "${(pct * 100).toInt()}% watched", src)
        // a collection's focused film card names the same source
        if (mode == Mode.COLLECTION) rows.set(matineeFilmRows())
    }

    /** The source Resume plays, in words: "4K DV Atmos  ·  27.1 GB  ·  Add-on A" */
    private fun sourceWords(): String {
        val b = pick() ?: return ""
        val q = listOf(b.resLabel.takeIf { it != "?" }.orEmpty(), when { b.dv && !b.dv7 -> "DV"; b.hdr -> "HDR"; else -> "" },
            if (b.audio.contains("Atmos")) "Atmos" else "").filter { it.isNotEmpty() }.joinToString(" ")
        // a title you have downloaded says so, with where it is
        return listOf(if (redownload) "✓ Downloaded · $dlDestination" else "", q, b.size, b.addon.name).filter { it.isNotEmpty() }.joinToString("  ·  ")
    }

    /** OK on the big button: the episode you're on (or the film), on its best source; it waits for one if none yet */
    private fun resumeNow() {
        // the remote passed over another episode since: Resume plays its own, on its best source once they are in
        if (mode == Mode.SHOW && resumeId.isNotEmpty() && videoId != resumeId) { autoplay = true; select(resumeId); return }
        val best = pick()
        if (best != null) { play(best); return }
        autoplay = true
        if (videoId.isEmpty()) upNextEpisode()?.optString("id")?.let { select(it) } else loadSources()
    }

    /**
     * The sources, to the right of the episodes: ghosted until ▶ (or a film's Sources tab) slides the drawer left,
     * the seasons to a muted sliver, the episodes muted, the sources lit. ◀ or Back slides it back.
     */
    private fun matineeSources(on: Boolean) {
        if (on) {
            if (!drawerOpen) { openDrawer(EPISODES); if (mode == Mode.MOVIE) return }
            if (mode != Mode.MOVIE) {
                val r = (currentFocus?.let { mList.findContainingViewHolder(it) }?.bindingAdapterPosition ?: -1).let { rows.items.getOrNull(it) }
                if (r != null && !tabRow(r) && r.trailer.isEmpty() && r.id != videoId) select(r.id, hover = true)
            }
            sourcesShown(true)
            mBody.post { focus(rightZone()) }
        } else {
            if (!panelOut) return
            sourcesShown(false)
            if (mode == Mode.MOVIE) closeDrawer() else listZone?.let { focus(it) }
        }
    }

    private fun sourcesShown(on: Boolean) {
        panelOut = on
        val film = mode == Mode.MOVIE
        // a show's other tabs hide the sources, a film's too. Each move and fade runs on a GPU layer (smooth)
        mSourcesBox.visibility = if (tabNow == EPISODES) View.VISIBLE else View.GONE
        panel.visibility = View.VISIBLE
        panel.translationX = 0f
        if (on) mEmpty.visibility = View.GONE
        // a film's Sources tab is the panel alone; its other tabs are the rows alone
        if (film) { mListBox.visibility = if (on) View.GONE else View.VISIBLE; return }
        val d = 220L
        mBody.animate().translationX(if (on) -dp(slide()).toFloat() else 0f).setDuration(d).withLayer().start()
        mSeasonScroll.animate().alpha(if (on) 0.3f else 1f).setDuration(d).withLayer().start()
        // the episodes dim, all but the one whose sources these are
        val mine = rows.items.indexOfFirst { it.id == videoId }.let { rowView(it) }
        for (i in 0 until mList.childCount) mList.getChildAt(i).let { it.animate().alpha(if (on && it != mine) MUTED_LIST else 1f).setDuration(d).withLayer().start() }
        mSourcesBox.animate().alpha(if (on) 1f else GHOST).setDuration(d).withLayer().start()
    }

    /** The episode Resume plays (a show): set by everything but the remote passing over a row */
    private var resumeId = ""

    /** Resume's own row (the grid's PLAY), where the remote goes when the drawer closes */
    private var playZone: Zone? = null

    /**
     * The Modern page's keys: the skin's [TitleLook.rows] laid out as a grid (Frame.kt [grid]). Each part is one zone
     * with what that part does (the tabs open the drawer, the sources slide); how the remote moves between parts comes
     * only from where the skin put them, never from a move wired here.
     */
    private fun matineeZones() {
        val buttons = zone("buttons", icons)
        iconsZone = buttons
        val play = zone("play", mResumeRow.view) { entry = { noFilms?.second ?: mResume } }
        playZone = play
        val drawerBack = Exit.Do { closeDrawer() }
        // the tabs: the drawer's strip (the bar under the hero only shows which one is open)
        val tabs = zone("tabs", mDrawerTabs) { entry = { tabView(mDrawerTabs, tabNow) }; back = drawerBack }
        tabsZone = tabs
        drawerTabsZone = tabs
        val list = zone("list", mList) {
            entry = { rowView(rows.items.indexOfFirst { it.id == videoId }.takeIf { it >= 0 } ?: rows.items.indexOfFirst { it.next }.coerceAtLeast(0))?.takeIf { it.isFocusable } ?: Zone.firstFocusable(mList) }
            back = drawerBack
        }
        listZone = list
        val seasonsZ = zone("seasons", mSeasonList) {
            back = drawerBack
            entry = { (0 until mSeasonList.childCount).map { mSeasonList.getChildAt(it) }.firstOrNull { it.isSelected } ?: Zone.firstFocusable(mSeasonList) }
        }
        seasonsZone = seasonsZ
        // the sources and their filter line are one part: ▲ from the first source reaches the filter line, ▲ again the row above
        val filters = { sheet }
        val src = zone("sources", panel) {
            right = Exit.ToSheet; sheet = filters
            entry = { sourcesList.findViewHolderForAdapterPosition(0)?.itemView ?: summary }
            onEnter = { sourcesIn() }
            onLeave = { sourcesOut() }
        }
        filterZone = src
        sourcesZone = src
        val part = mapOf(TitlePart.BUTTONS to buttons, TitlePart.PLAY to play, TitlePart.TABS to tabs,
            TitlePart.SEASONS to seasonsZ, TitlePart.LIST to list, TitlePart.SOURCES to src)
        val rowsOf = skin.title.rows.map { parts ->
            val cells = parts.mapNotNull { part[it] }
            // the tab row opens the drawer as the remote comes in, and closes it as the remote leaves upward
            if (TitlePart.TABS in parts) GridRow(cells, home = tabs, enter = { showDrawer(tabNow) }, leaveUp = { closeDrawer() })
            else GridRow(cells, home = if (TitlePart.LIST in parts) list else null)
        }
        grid(play, rowsOf)
    }

    /** The remote comes into the sources: a show's slide in, for the episode the remote was on (that only browses it) */
    private fun sourcesIn() {
        if (panelOut) return
        if (mode != Mode.MOVIE) {
            val r = (currentFocus?.let { mList.findContainingViewHolder(it) }?.bindingAdapterPosition ?: -1).let { rows.items.getOrNull(it) }
            if (r != null && !tabRow(r) && r.trailer.isEmpty() && r.id != videoId) select(r.id, hover = true)
        }
        sourcesShown(true)
    }

    /** The remote leaves the sources sideways: a show's slide back (a film's stay: they are its Sources tab) */
    private fun sourcesOut() { if (panelOut && mode != Mode.MOVIE) sourcesShown(false) }

    // ================================================================ filling in

    private fun loadLogo(id: String) {
        val tt = id.substringBefore(':')
        if (!tt.startsWith("tt")) return
        logo.load("https://images.metahub.space/logo/medium/$tt/img") {
            listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE; name.visibility = View.INVISIBLE })
        }
    }

    private fun fill(m: JSONObject) {
        showMeta = m
        val posterUrl = m.optString("poster").ifEmpty { item.poster }
        item = item.copy(name = m.optString("name").ifEmpty { item.name }, poster = posterUrl,
            background = m.optString("background").ifEmpty { item.background }, description = m.optString("description").ifEmpty { item.description })
        if (mode != Mode.COLLECTION) target = item
        name.text = shownName()
        name.scrollOnce(true)
        if (mode == Mode.MOVIE) { if (item.background.isNotEmpty()) poster.load(item.background) }
        else posterUrl.takeIf { it.startsWith("http") }?.let { poster.load(it) }
        if (item.background.isNotEmpty()) backdrop.load(item.background)
        // (a sports replay's logo is SerioussportSync's blank image: it hid the name)
        m.optString("logo").takeIf { it.startsWith("http") && !sport }?.let { url ->
            logo.load(url) { listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE; name.visibility = View.INVISIBLE }) }
        }
        runtimeMinutes(m.optString("runtime")).let { if (it in 1..600 && it != adapter.runtimeMin) { adapter.runtimeMin = it; adapter.show(); if (sources.isNotEmpty()) render() } }
        trailerYt = Session.trailerId(m)
        trailerButton?.visibility = if (trailerYt != null) View.VISIBLE else View.GONE
        when (mode) {
            Mode.MOVIE -> {
                // the page fills again as details refresh: TMDB's story and people stay once in (they flipped back and forth)
                if (aboutIn) { paintMeta(); loadAbout(m); return }
                plot.text = item.description
                if (!sport) facts.text = if (matinee) factLines(listOf("Starring" to names(m, "cast", 3)), listOf("Director" to names(m, "director", 2)))
                    else factLines(listOf("Director" to names(m, "director", 2), "Starring" to names(m, "cast", 3)))
                paintMeta()
                loadLikes()
            }
            Mode.EPISODE -> {
                val ep = m.optJSONArray("videos").objects().firstOrNull { it.optString("id") == videoId }
                episodeLabel = labelFor(videoId)
                val (s, e) = seasonEpisode(videoId)
                kicker.text = "SEASON $s  ·  EPISODE $e"
                epTitle.text = ep?.optString("name", ep.optString("title")).orEmpty().ifEmpty { "Episode $e" }
                if (!aboutIn) plot.text = ep?.optString("overview").orEmpty().ifEmpty { ep?.optString("description").orEmpty() }.ifEmpty { item.description }
                if (!aboutIn) facts.text = if (ep == null) "" else factLines(listOf("Starring" to names(ep, "cast", 3)), listOf("Directed by" to names(ep, "director", 2), "Written by" to names(ep, "writer", 2)))
                ep?.optString("thumbnail")?.takeIf { it.startsWith("http") }?.let { backdrop.load(it) }
                paintMeta(ep)
            }
            Mode.SHOW -> {
                if (!aboutIn) sdesc.text = item.description
                paintMeta()
                loadEpisodes(m)
            }
            Mode.COLLECTION -> {}
        }
        // TMDB knows films and shows by IMDb id; a sports event has none
        if (mode != Mode.COLLECTION && !sport) loadAbout(m)
    }

    /**
     * TMDB's whole story and fuller cast over Cinemeta's short ones, when TMDB answers:
     * fetched off the main thread, painted when it lands, only if the page still shows the same title.
     */
    private fun loadAbout(m: JSONObject) {
        val imdb = item.id.substringBefore(':')
        val (s, e) = if (mode == Mode.EPISODE) seasonEpisode(videoId).let { (a, b) -> (a.toIntOrNull() ?: 0) to (b.toIntOrNull() ?: 0) } else 0 to 0
        if (mode == Mode.EPISODE && e == 0) return
        val shown = item.id + "|" + videoId
        lifecycleScope.launch {
            val show = if (mode == Mode.EPISODE) Tmdb.about(imdb, item.type) else null
            val a = Tmdb.about(imdb, item.type, s, e) ?: return@launch
            if (item.id + "|" + videoId != shown || isFinishing) return@launch
            aboutIn = true
            (show ?: a).language.takeIf { it.isNotEmpty() && it != language }?.let { language = it; paintMeta(if (mode == Mode.EPISODE) m.optJSONArray("videos").objects().firstOrNull { e -> e.optString("id") == videoId } else null) }
            fun names(list: List<String>, n: Int) = list.take(n).joinToString(", ")
            when (mode) {
                Mode.MOVIE -> {
                    if (a.overview.length > plot.text.length) plot.text = a.overview
                    tagline?.text = a.tagline
                    val cast = a.cast.map { it.name }
                    val directors = names(a.directors.ifEmpty { m.optJSONArray("director").strings() }, 2)
                    val studio = listOf("Studio" to names(a.studios, 2))
                    // why: Modern puts Starring and Directed by on their own lines, Classic pairs Directed by with Writer; the Title rewrite merges the skins' people lines
                    facts.text = if (matinee) factLines(listOf("Starring" to names(cast.ifEmpty { m.optJSONArray("cast").strings() }, 3)), listOf("Directed by" to directors), studio)
                    else factLines(listOf("Directed by" to directors,
                        if (a.cast.isEmpty()) "Starring" to names(m.optJSONArray("cast").strings(), 3) else "Writer" to names(a.writers, 2)), studio)
                    if (cast.isNotEmpty()) fillCast(a.cast)
                    if (matinee && a.cast.isNotEmpty()) people = a.cast + a.crew
                }
                Mode.EPISODE -> {
                    if (a.overview.length > plot.text.length) plot.text = a.overview
                    val ep = m.optJSONArray("videos").objects().firstOrNull { it.optString("id") == videoId }
                    val starring = show?.cast?.map { it.name }.orEmpty().ifEmpty { ep?.optJSONArray("cast").strings() }
                    facts.text = factLines(listOf("Starring" to names(starring, 4)),
                        listOf("Guest" to names(a.guests.map { it.name }, 4)),
                        listOf("Directed by" to names(a.directors.ifEmpty { ep?.optJSONArray("director").strings() }, 2), "Written by" to names(a.writers.ifEmpty { ep?.optJSONArray("writer").strings() }, 2)))
                }
                Mode.SHOW -> {
                    if (matinee && a.cast.isNotEmpty() && people.isEmpty()) people = a.cast + a.crew
                    if (a.overview.length > sdesc.text.length) sdesc.text = a.overview
                    val madeBy = listOf("Created by" to names(a.creators, 2), "Directed by" to names(a.directors, 2))
                    val studio = listOf("Studio" to names(a.studios, 2))
                    // why: Modern puts Starring on its own line, Classic's hero is narrower; the Title rewrite merges the skins' people lines
                    showCast?.text = if (matinee) factLines(listOf("Starring" to names(a.cast.map { it.name }, 4)), madeBy, studio)
                    else factLines(listOf("Starring" to names(a.cast.map { it.name }, 6)), madeBy, studio)
                }
                Mode.COLLECTION -> {}
            }
        }
    }

    /** The movie's cast as faces: a round photo, the name, the part; OK opens the person's own page */
    private fun fillCast(cast: List<Tmdb.Person>) {
        val row = castRow ?: return
        // the same cast again (the page fills more than once): left alone, never rebuilt
        if (cast == castShown) return
        castShown = cast
        castReady = true
        row.removeAllViews() // why: a handful of fixed views, rebuilt whole when their content changes
        cast.forEachIndexed { i, p ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                // the words never reach the ring: room inside on every side
                setPadding(dp(6), dp(5), dp(6), dp(4))
                // the one focus card: filled and ringed only under the remote, on its own 8 dp edge
                focusCard(8, Ui.CLEAR, Ui.SURFACE_2)
                contentDescription = p.name
                isFocusable = true
                isClickable = true
                // their own page
                setOnClickListener { PersonActivity.open(this@TitleActivity, p) }
            }
            val face = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = round(Ui.SURFACE_2, CAST_FACE / 2, this@TitleActivity)
                clipToOutline = true
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                if (p.photo.isNotEmpty()) load(p.photo)
            }
            cell.addView(face, LinearLayout.LayoutParams(dp(CAST_FACE), dp(CAST_FACE)))
            cell.addView(label(p.name, 10f, Ui.TEXT, bold = true, lines = 1).apply { gravity = Gravity.CENTER_HORIZONTAL },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            cell.addView(label(p.role, 9f, Ui.MUTED, lines = 1).apply { gravity = Gravity.CENTER_HORIZONTAL },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(1) })
            row.addView(cell, LinearLayout.LayoutParams(dp(CAST_W), dp(CAST_H)).apply { if (i > 0) marginStart = dp(4) })
        }
    }

    /** The meta line, as the mock-up writes it for each page */
    private fun paintMeta(ep: JSONObject? = null) {
        val m = showMeta ?: return
        val year = m.optString("releaseInfo", m.optString("year")).takeIf { it != "null" }.orEmpty()
        val cert = m.optString("certification").takeIf { it != "null" }.orEmpty()
        val imdb = m.optString("imdbRating")
        when (mode) {
            Mode.MOVIE -> if (sport) {
                // the day, the league, the country (SerioussportSync's runtime is a flat guess, so none)
                meta.set(listOf(sportDay(year).ifEmpty { item.year }, MetaLine.genres(m).firstOrNull().orEmpty(), m.optString("country").takeIf { it != "null" }.orEmpty()))
            } else {
                // a longer cut only when a source is tagged Extended and says how long it runs; never guessed
                val base = runtimeMinutes(m.optString("runtime"))
                val ext = sources.filter { it.edition == "EXTENDED" && it.minutes > base + 2 }.maxOfOrNull { it.minutes } ?: 0
                meta.set(MetaLine.of(year, runtimeText(base), cert, imdb, item) + listOf(if (ext > 0) "EXT ${runtimeText(ext)}" else ""), genres = MetaLine.genres(m), language = language)
            }
            Mode.SHOW -> {
                val n = m.optJSONArray("videos").objects().map { it.optInt("season") }.filter { it > 0 }.distinct().size
                meta.set(MetaLine.of(year, if (n > 0) "$n season${if (n == 1) "" else "s"}" else "", cert, imdb, item), genres = MetaLine.genres(m), language = language)
            }
            Mode.EPISODE -> {
                val mins = episodeMinutes(ep)
                val left = minutesLeft(videoId)
                meta.set(listOf(runtimeText(mins), if (left > 0) Session.leftText(left.toLong()) else "",
                    ep?.optString("imdbRating")?.takeIf { it.isNotEmpty() && it != "null" && Prefs.showImdb }?.let { "IMDb $it" }.orEmpty()), lead = false, genres = MetaLine.genres(m), language = language)
            }
            Mode.COLLECTION -> {}
        }
    }

    /** A replay's day as "2025-12-07", for its download extension: the add-on's release date, else the card's "Sun, Dec 7, 2025" */
    private fun sportIso(): String {
        val m = showMeta
        for (k in listOf("released", "releaseInfo")) {
            val v = m?.optString(k).orEmpty().take(10)
            if (runCatching { java.time.LocalDate.parse(v) }.isSuccess) return v
        }
        return runCatching {
            java.time.LocalDate.parse(item.year, java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", java.util.Locale.US)).toString()
        }.getOrDefault("")
    }

    /** "2025-12-07" as "Sun, Dec 7, 2025"; "" when it isn't a date */
    private fun sportDay(s: String): String = try {
        java.time.LocalDate.parse(s.take(10)).format(java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", java.util.Locale.US))
    } catch (err: Exception) { LogFile.failed("TitleActivity.sportDay", err); "" } // why: an unreadable value reads as the default

    /** "Starring Timothée Chalamet, Zendaya" / "Director Denis Villeneuve · Awards Won 2 Oscars": names bold, the rest muted */
    private fun factLines(vararg lines: List<Pair<String, String>>): CharSequence = SpannableStringBuilder().apply {
        for (line in lines) {
            val parts = line.filter { it.second.isNotEmpty() }
            if (parts.isEmpty()) continue
            if (length > 0) append("\n")
            parts.forEachIndexed { i, (k, v) ->
                if (i > 0) append("  ·  ")
                val a = length
                append(k)
                setSpan(ForegroundColorSpan(Ui.TEXT), a, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(StyleSpan(android.graphics.Typeface.BOLD), a, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(" ").append(v)
            }
        }
    }

    private fun names(o: JSONObject, key: String, n: Int) = o.optJSONArray(key).strings().take(n).joinToString(", ")
    private fun awards(m: JSONObject) = m.optString("awards").takeIf { it.isNotEmpty() && it != "null" && it != "N/A" }.orEmpty()

    // ================================================================ the list: a show's episodes

    private fun loadEpisodes(m: JSONObject) {
        // a second, fuller list (a late add-on) goes in under the remote: the season shown and the chosen episode stay
        val again = episodes.isNotEmpty()
        val all = m.optJSONArray("videos").objects()
        // Specials (season 0) go last
        episodes = all.sortedWith(compareBy<JSONObject>({ if (it.optInt("season") == 0) Int.MAX_VALUE else it.optInt("season") }, { it.optInt("episode") }))
        if (episodes.isEmpty()) { if (!again) rows.set(emptyList()); return }
        // the tabs a skin adds (More like this, Cast) stay; Trailers comes back below once found again
        seasons = episodes.map { it.optInt("season") }.distinct() + seasons.filter { it < 0 && it != TRAILERS }
        if (again && (season < 0 || episodes.any { it.optInt("season") == season })) {
            val onPills = !matinee && pills.view.hasFocus()
            paintPills()
            if (onPills) pills.chosenView()?.requestFocus()
            if (season >= 0) showSeason(season, full = true, keepPlace = true)
            loadSeasonTrailers()
            return
        }
        val current = upNextEpisode()
        val start = episodes.firstOrNull { it.optString("id") == videoId } ?: current ?: episodes.first()
        season = start.optInt("season")
        trailers = emptyList()
        paintPills()
        showSeason(season)
        loadSeasonTrailers()
        loadLikes()
        paintYour()
        if (videoId != start.optString("id")) select(start.optString("id"))
        // the remote starts on the episode you'd play next, unless it has already moved
        val untouched = { currentFocus == null || inside(icons, currentFocus!!) }
        if (untouched()) rowsList.post { if (untouched()) itemAt(rowsList, rows.items.indexOfFirst { it.id == videoId }.coerceAtLeast(0)) }
    }

    /** The episode you're on (the newest of the library's and the per-episode spots), else the first one */
    private fun upNextEpisode(): JSONObject? {
        val state = Play.library[item.id]?.optJSONObject("state")
        val lib = state?.optString("video_id")?.takeIf { it.isNotEmpty() && it != "null" }
        val libAt = LogFile.field("TitleActivity.upNextEpisode", state?.optString("lastWatched")) { java.time.Instant.parse(it).toEpochMilli() } ?: 0L
        val spot = WatchState.latestEpisode(item.id)
        val last = if (spot != null && spot.second > libAt) spot.first else lib
        var at = episodes.indexOfFirst { it.optString("id") == last }
        // no spot yet: the first episode, which the loop below also steps past once it is marked watched
        // (it returned here, so a fresh show's first episode stayed up next after "Mark as watched")
        if (at < 0) at = episodes.indexOfFirst { it.optInt("season") > 0 }
        if (at < 0) return null
        // watched and not part-way again: you're on the first one after it not marked watched too (it stopped one
        // past, so marking that one watched left it up next and its tick never showed; the maintainer, 2026-11-30)
        while (episodes[at].optString("id").let { WatchState.watched(it) && progressMs(it) <= 0 } &&
            episodes.getOrNull(at + 1)?.optInt("season")?.let { it > 0 } == true) at++
        return episodes[at]
    }

    private fun paintPills() {
        if (matinee) paintSeasonList()
        if (single) {
            // one line for the season you're in, with arrows where ◀ ▶ lead (mock 2026-12-11)
            val list = seasons.filter { it >= 0 }
            val i = list.indexOf(season)
            val n = episodes.count { it.optInt("season") == season }
            val words = "${if (i > 0) "‹   " else ""}${if (season == 0) "Specials" else "Season $season"}  ·  $n episodes${if (i in 0 until list.size - 1) "   ›" else ""}"
            pills.set(listOf(words), listOf(words), 0)
            return
        }
        pills.set(seasons.map { tabName(it, short = false) }, seasons.map { tabName(it, short = true) }, seasons.indexOf(season))
    }

    /** Every season's trailers, fetched off the main thread: the "Trailers" chip joins the strip once any season has one */
    private fun loadSeasonTrailers() {
        val mine = seasons
        val imdb = item.id.substringBefore(':')
        lifecycleScope.launch {
            val found = mine.filter { it > 0 }.map { n -> async { n to (try { Tmdb.seasonTrailers(imdb, n) } catch (err: Exception) { LogFile.failed("TitleActivity.loadSeasonTrailers", err); emptyList() }) } } // why: no answer leaves this part out; the screen shows what it has
                .awaitAll().filter { it.second.isNotEmpty() }
            if (found.isEmpty() || seasons.filter { it >= 0 } != mine.filter { it >= 0 }) return@launch
            trailers = found
            addTab(TRAILERS)
            if (drawerOpen && tabNow == TRAILERS) openTab(TRAILERS)
        }
    }

    /** A skin with tabs: Trakt's related titles (TMDB's when Trakt has none), read off the main thread, as the "More like this" tab */
    private fun loadLikes() {
        if (!matinee || likes.isNotEmpty()) return
        lifecycleScope.launch {
            val found = try { val imdb = item.id.substringBefore(':'); Trakt.related(imdb, item.type).ifEmpty { Tmdb.moreLikeThis(imdb, item.type) } } catch (err: Exception) { LogFile.failed("TitleActivity.loadLikes", err); emptyList() } // why: no answer leaves this part out; the screen shows what it has
            if (found.isEmpty()) return@launch
            likes = found
            if (drawerOpen && tabNow == LIKE) openTab(LIKE)
            // the cards' meta lines fill in as each title's details arrive, a few at a time
            for (chunk in found.chunked(4)) {
                val got = chunk.map { it to async { Session.meta(it.type, it.id) to Tmdb.language(it.id, it.type) } }.map { (it, d) -> it to d.await() }
                for ((it, d) in got) { d.first?.let { m -> likeMeta[it.id] = m }; if (d.second.isNotEmpty()) likeLang[it.id] = d.second }
                if (drawerOpen && tabNow == LIKE && !panelOut) rows.set(tabRows(LIKE))
            }
        }
    }

    /** Adds a tab after the seasons, in the order Trailers, More like this, Cast; the chip under the remote keeps it */
    private fun addTab(t: Int) {
        if (t in seasons) return
        seasons = seasons.filter { it >= 0 } + (seasons.filter { it < 0 } + t).sortedDescending()
        val had = pills.view.hasFocus()
        paintPills()
        if (had) pills.chosenView()?.requestFocus()
    }

    private fun tabName(s: Int, short: Boolean) = when (s) {
        0 -> "Specials"; TRAILERS -> "Trailers"; LIKE -> "More like this"; CAST -> "Cast"
        else -> if (short) "S$s" else "Season $s"
    }

    /**
     * Lists season [s]. Only the rows around the one you're on (or UP NEXT) are built at once; the others keep their
     * rows from before (coming back from the player), or show as grey skeletons until all are built off the main thread
     *. [full] rebuilds every row (marks changed); [keepPlace] leaves the list where it is
     */
    private fun showSeason(s: Int, full: Boolean = false, keepPlace: Boolean = false) {
        season = s
        if (single) paintPills() else pills.choose(seasons.indexOf(s))
        // another tab (Cast, More like this) owns the list: coming back to the page, or a watch-state refresh, never swaps in episodes
        if (s != TRAILERS && tabNow != EPISODES && drawerOpen) return
        if (s == TRAILERS) {
            rowsGen++
            // every season's trailers in season order, the same rows as an episode's
            rows.set(trailers.flatMap { (n, ids) ->
                // TMDB's own name for each video, so what plays is clear
                ids.mapIndexed { i, (yt, title) -> TitleRow("trailer:$n:$yt", title.ifEmpty { "Season $n · Trailer ${i + 1}" }, "Season $n", "https://img.youtube.com/vi/$yt/mqdefault.jpg", poster = false, trailer = yt) }
            })
            return
        }
        val gen = ++rowsGen
        val next = upNextEpisode()?.optString("id")
        val eps = episodes.filter { it.optInt("season") == s }
        val had = rows.items.filter { !it.skeleton && !it.next }.associateBy { it.id }
        val around = eps.indexOfFirst { it.optString("id") == videoId }.takeIf { it >= 0 } ?: eps.indexOfFirst { it.optString("id") == next }.coerceAtLeast(0)
        val near = if (eps.size <= NEAR * 4) eps.indices else (around - NEAR).coerceAtLeast(0) until (around + NEAR).coerceAtMost(eps.size)
        val list = eps.mapIndexed { i, ep ->
            val id = ep.optString("id")
            if (i in near || id == next) episodeRow(ep, next) else had[id] ?: TitleRow(id, "", "", "", poster = false, skeleton = true)
        }
        rows.set(list)
        // another season's rows: the remote comes back in on the playing episode, else its Up next, else its first, never the old row's number
        val at = list.indexOfFirst { it.id == videoId }.takeIf { it >= 0 } ?: list.indexOfFirst { it.id == next }.coerceAtLeast(0)
        val lz = listZone
        val playing = list.indexOfFirst { it.id == videoId }
        // why: the skin branch was already here; only a late list's keepPlace is new
        if (!keepPlace) { if (matinee && lz != null) restart(lz, at) else if (playing > 0) rowsList.scrollToPosition(playing) }
        if (!full && list.none { it.skeleton }) { seasonScores(s); return }
        // the rest, built off the main thread; a newer listing meanwhile wins
        lifecycleScope.launch {
            val all = withContext(kotlinx.coroutines.Dispatchers.Default) { try { eps.map { episodeRow(it, next) } } catch (err: Exception) { LogFile.failed("TitleActivity.showSeason", err); null } } ?: eps.map { episodeRow(it, next) } // why: if building off the main thread fails, the rows are built again here
            if (gen != rowsGen) return@launch
            rows.set(all)
            seasonScores(s)
        }
    }

    /** One episode's row: its name, air date, length, what's left, watched or UP NEXT */
    private fun episodeRow(ep: JSONObject, next: String?): TitleRow {
        val id = ep.optString("id")
        val n = ep.optInt("episode")
        // watched: what Trakt or this TV marked, nothing guessed, so a mark can be undone
        val done = WatchState.watched(id)
        val mins = episodeMinutes(ep)
        val left = minutesLeft(id)
        val day = ep.optString("released").take(10)
        // the air date, when the add-on has one
        val aired = LogFile.field("TitleActivity.episodeRow", day) { java.time.LocalDate.parse(it) }
        val shown = aired?.format(DAY).orEmpty()
        val sub = when {
            aired != null && aired.isAfter(java.time.LocalDate.now()) -> "Coming $shown"
            else -> listOf(shown, runtimeText(mins), if (left > 0) Session.leftText(left.toLong()) else "").filter { it.isNotEmpty() }.joinToString("  ·  ")
        }
        return TitleRow(id, "E$n  ·  ${ep.optString("name", ep.optString("title")).ifEmpty { "Episode $n" }}", sub,
            ep.optString("thumbnail"), poster = false, progress = progressOf(id), done = done && id != next, next = id == next, json = ep,
            desc = listOf("overview", "description").map { ep.optString(it).trim() }.firstOrNull { it.isNotEmpty() && it != "null" }.orEmpty())
    }

    /**
     * From TMDB in one call for the season (through the server, which caches it): each episode's score, and the
     * plot where the add-on has none (Cinemeta has none for Seinfeld). TMDB knows shows by IMDb id only
     */
    private fun seasonScores(s: Int) {
        if (!item.id.startsWith("tt")) return
        lifecycleScope.launch {
            val tm = try { Tmdb.season(item.id.substringBefore(':'), s) } catch (err: Exception) { LogFile.failed("TitleActivity.seasonScores", err); emptyMap() } // why: no answer leaves this part out; the screen shows what it has
            if (season != s || tm.isEmpty()) return@launch
            val mine = episodes.filter { it.optInt("season") == s }
            val bare = mine.filter { listOf("overview", "description").none { k -> ep(it, k) } }
            val texts = bare.mapNotNull { e -> tm[e.optInt("episode")]?.overview?.takeIf { it.isNotEmpty() }?.let { t -> e.put("overview", t); e.optString("id") to t } }.toMap()
            if (texts.isNotEmpty()) rows.describe(texts)
            rows.score(mine.mapNotNull { e -> tm[e.optInt("episode")]?.score?.takeIf { it.isNotEmpty() }?.let { e.optString("id") to it } }.toMap())
        }
    }

    private fun ep(e: JSONObject, k: String) = e.optString(k).trim().let { it.isNotEmpty() && it != "null" }

    // ================================================================ the list: a collection's films

    private suspend fun loadFilms() {
        try { Play.library = Api.library().associateBy { it.optString("_id") }.toMutableMap() } catch (err: Exception) { LogFile.failed("TitleActivity.loadFilms", err) } // why: no answer leaves this part out; the screen shows what it has
        headNote.text = ""
        films = Collections.films(item.id)
        if (films.isEmpty()) { filmsFailed(); return }
        filmsArrived()
        val next = Collections.standing(films).next ?: films.last()
        selectFilm(next)
        paintFilmsNow()
        if (LogFile.debugLogging) Timber.tag("Marquee").d("films shown at ${android.os.SystemClock.uptimeMillis()}")
        // the film you'd watch next is chosen, in the middle, with the remote on its Resume/Play
        val untouched = { currentFocus.let { it == null || !inside(panel, it) } }
        jumpTo(films.indexOf(next).coerceAtLeast(0))
        prefetchAfter(next)
        rowsList.post { if (untouched()) { if (!playButton.requestFocus()) rowsList.post { if (untouched()) playButton.requestFocus() } } }
        // the ring follows focus changes, and the remote may already sit on Play with no change to report: paint it once
        rowsList.postDelayed({ currentFocus?.let { filmRows.ring(inside(rowsList, it), rowsList) } }, 300)
        // each film's details (plot, cast, IMDb, running time, trailer),
        // painted as each comes in: until then its card shows skeletons, and the remote never waits on them
        val slow = debugProp("slow").toLongOrNull() ?: 0L // debug builds: hold the details back N seconds (the skeleton check)
        films.map { f -> lifecycleScope.async {
            if (slow > 0) kotlinx.coroutines.delay(slow * 1000)
            val m = Session.meta("movie", f.id)
            filmAsked.add(f.id)
            if (m != null) {
                filmMeta[f.id] = m
                runtimeMinutes(m.optString("runtime")).let { if (it > 0) filmMinutes[f.id] = it }
            }
            if (!isDestroyed) traced("mq.detailsIn") { paintFilms() }
        } }.awaitAll()
        adapter.runtimeMin = filmMinutes[target.id] ?: 0
        paintTrailer()
        paintFilms()
    }

    /** Nothing to list: say so where the remote is, with a way to ask again */
    /** The page's "couldn't load" line and its Try again, kept up until films arrive */
    private var noFilms: Pair<TextView, View>? = null
    /** Each layout says where the two go on its page, and hands back how to take them off again */
    private lateinit var placeRetry: (TextView, View) -> () -> Unit
    private var removeRetry: () -> Unit = {}

    private fun filmsFailed() {
        noFilms?.let { it.first.text = FILMS_FAILED; return }
        val words = label(FILMS_FAILED, 14f, Ui.TEXT)
        val retry = pillButton(Icons.RESTART, "Try again", primary = true).apply {
            isFocusable = true
            setOnClickListener { words.text = "Loading…"; lifecycleScope.launch { loadFilms() } }
        }
        removeRetry = placeRetry(words, retry)
        noFilms = words to retry
        retry.requestFocus()
    }

    private fun filmsArrived() {
        if (noFilms == null) return
        noFilms = null
        removeRetry()
    }

    private var filmsPending = false

    /** An episode's sources without the files that name another episode or another day ([Source.otherEpisode]); a film's as they are */
    private suspend fun thisEpisode(list: List<Source>): List<Source> {
        val (s, e) = seasonEpisode(videoId).let { (s, e) -> (s.toIntOrNull() ?: 0) to (e.toIntOrNull() ?: 0) }
        if (s == 0 || e == 0) return list
        // the air date as Cinemeta has it (Jeopardy: "2026-12-02T03:00:00.000Z" for Dec 1's show) on the Pacific calendar;
        // an episode page asks for sources before its episodes are filled in, so the show's meta (cached) is read then
        val eps = episodes.ifEmpty { Session.meta(item.type, item.id)?.optJSONArray("videos").objects() }
        val airDay = eps.firstOrNull { it.optString("id") == videoId }?.optString("released").orEmpty().let { r ->
            LogFile.field("TitleActivity.thisEpisode", r) { java.time.Instant.parse(it).atZone(java.time.ZoneId.of("America/Los_Angeles")).toLocalDate().toString() }.orEmpty()
        }
        return withContext(Dispatchers.Default) { list.filterNot { it.otherEpisode(s, e, airDay) } }
    }

    /** Repaints the films once on the next frame, however many details, ratings and sources came in meanwhile */
    /** One add-on's sources for [id]: fetched on the IO threads, parsed on the others, never on the main thread */
    private suspend fun askAddon(a: Addon, type: String, id: String): List<Source> =
        Api.read(a.streamUrl(type, id)) { j -> j.optJSONArray("streams").objects().mapNotNull { s -> try { Source(a, s) } catch (err: Exception) { LogFile.failed("TitleActivity.askAddon", err); null } } } // why: an unreadable value reads as the default

    /** Add-on answers asked for ahead of time (the films after the chosen one), by the same key as [SourceCache] */
    private val ahead = HashMap<String, Deferred<List<Source>?>>()

    /**
     * The next two films' sources are asked for in the background, so a Down finds them
     * waiting. Nothing is painted: the answers wait in [ahead] for the page to ask.
     */
    private fun prefetchAfter(f: Collections.Film) {
        val i = films.indexOf(f)
        for (n in films.drop(i + 1).take(2)) {
            val t = n.item()
            for (a in Session.addons.filter { it.supports("stream", t.type, n.id) && Prefs.streamsOn(it.id) }) {
                val key = "${a.id}|${t.type}|${n.id}"
                if (SourceCache.get(key) != null || key in ahead) continue
                ahead[key] = lifecycleScope.async { withTimeoutOrNull(30_000) { try { askAddon(a, t.type, n.id) } catch (err: Exception) { LogFile.failed("TitleActivity.prefetchAfter", err); null } } } // why: no answer leaves this part out; the screen shows what it has
            }
        }
    }

    private fun paintFilms() {
        if (filmsPending) return
        filmsPending = true
        rowsList.postOnAnimation { filmsPending = false; if (!isDestroyed) paintFilmsNow() }
    }

    private fun paintFilmsNow() = traced("mq.paintFilms") {
        paintHeadMeta()
        if (matinee) { paintMatineeFilms(); return@traced }
        filmRows.set(films.map { f ->
            val m = filmMeta[f.id]
            fun text(k: String) = m?.optString(k)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }.orEmpty()
            FilmRow(f.id, f.title, f.year, "https://images.metahub.space/poster/medium/${f.id}/img",
                imdb = text("imdbRating").ifEmpty { f.rating }.takeIf { it != "null" }.orEmpty().takeIf { Prefs.showImdb }.orEmpty(),
                runtime = runtimeText(filmMinutes[f.id] ?: 0), ext = filmExt[f.id],
                starring = m?.let { names(it, "cast", 3) }.orEmpty(), desc = text("description"),
                progress = progressOf(f.id), watched = watchedText(f.id), done = Collections.watched(f.id), lib = filmLib[f.id].orEmpty(),
                loading = f.id !in filmAsked)
        })
    }

    /**
     * A collection's films as the Modern drawer's rows, like episodes: the film's still, its year, length and
     * rating, its story, how far in. The film Resume plays is the one marked next.
     */
    private fun paintMatineeFilms() {
        rows.set(matineeFilmRows())
        paintYour()
    }

    /**
     * The film cards (the Classic card's data: poster, year, rating, length, EXT, people, story, progress, library),
     * each saying on focus what OK does. The film whose sources are in also names the source it plays.
     */
    private fun matineeFilmRows(): List<TitleRow> { val upNext = (Collections.standing(films).next ?: films.lastOrNull())?.id; return films.map { f ->
        val m = filmMeta[f.id]
        fun text(k: String) = m?.optString(k)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }.orEmpty()
        val imdb = text("imdbRating").ifEmpty { f.rating }.takeIf { it != "null" && Prefs.showImdb }.orEmpty()
        val ext = filmExt[f.id]?.let { if (it.isEmpty()) "EXT" else "EXT $it" }.orEmpty()
        val sub = listOf(f.year, if (imdb.isNotEmpty()) "IMDb $imdb" else "", runtimeText(filmMinutes[f.id] ?: 0), ext)
            .filter { it.isNotEmpty() }.joinToString("  ·  ")
        val people = m?.let { listOf("Starring" to names(it, "cast", 3), "Director" to names(it, "director", 2)) }.orEmpty()
            .filter { it.second.isNotEmpty() }.joinToString("\n") { "${it.first} ${it.second}" }
        val left = watchedText(f.id)
        val src = if (::target.isInitialized && target.id == f.id) sourceWords() else ""
        TitleRow(f.id, f.title, sub, "https://images.metahub.space/poster/medium/${f.id}/img", poster = true,
            progress = progressOf(f.id), done = Collections.watched(f.id), next = f.id == upNext, desc = text("description"),
            people = people, tag = filmLib[f.id].orEmpty(), action = if (left.isNotEmpty()) "Resume" else "Play", left = left, src = src)
    } }

    /** TMDB's official trailer for the title, else the add-on's ([fallback]) */
    private fun officialTrailer(title: Item, fallback: String?) = lifecycleScope.launch {
        val yt = Tmdb.trailer(title.id.substringBefore(':'), if (mode == Mode.SHOW) "series" else "movie").ifEmpty { fallback.orEmpty() }
        if (yt.isNotEmpty()) Play.trailer(this@TitleActivity, yt, title.name)
    }

    /** The chosen film's trailer, from its details */
    private fun paintTrailer() {
        trailerYt = Session.trailerId(filmMeta[target.id])
        trailerButton?.visibility = if (trailerYt != null) View.VISIBLE else View.GONE
    }

    /**
     * The chosen film's library line (mock A2), and its tag on the other rows: downloading (the server's
     * queue, as Download follows it) or in the library (a source from it). No line when there is no copy.
     */
    private fun paintLib() {
        if (mode != Mode.COLLECTION || !::libBox.isInitialized) return
        val local = sources.firstOrNull { it.local }
        val state = when {
            dlPct >= 0 || dlLine.isNotEmpty() -> {
                libIcon.setImageResource(R.drawable.ic_mq_download); libIcon.setColorFilter(Ui.ACCENT)
                libText.setTextColor(Ui.ACCENT)
                if (dlPct >= 0) {
                    libText.text = "Downloading to ${Emby.serverName}"
                    // the speed, time left and client, as the server measures them
                    libSub.text = dlLine.removePrefix("⬇ ").split(" · ").drop(1).joinToString(" · ")
                    libBar.progress = dlPct
                    libPct.text = "$dlPct%"
                } else { libText.text = dlLine; libSub.text = "" }
                libBar.visibility = if (dlPct >= 0) View.VISIBLE else View.GONE
                libPct.visibility = libBar.visibility
                libBox.visibility = View.VISIBLE
                if (sent || dlPct >= 0) "dl" else filmLib[target.id].orEmpty()
            }
            local != null -> {
                libIcon.setImageResource(R.drawable.ic_mq_check); libIcon.setColorFilter(Ui.GO)
                libText.setTextColor(Ui.GO)
                libText.text = "In ${Emby.serverName}"
                libSub.text = listOf(listOf(local.resLabel, local.pictureLabel.takeIf { it != "SDR" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" "), local.duration)
                    .filter { it.isNotEmpty() }.joinToString(" · ")
                libBar.visibility = View.GONE; libPct.visibility = View.GONE
                libBox.visibility = View.VISIBLE
                "lib"
            }
            else -> { libBox.visibility = View.GONE; if (asking > 0 || pendingLoad) filmLib[target.id].orEmpty() else "" }
        }
        if (state != filmLib[target.id].orEmpty()) {
            if (state.isEmpty()) filmLib.remove(target.id) else filmLib[target.id] = state
            paintFilms()
        }
    }

    /** "Plays 4K DV · TrueHD · Atmos · Extended · Add-on A · last used · ▶ to change": the source Resume and ↺ use, named by its provider */
    private fun paintPlays(best: Source?) {
        if (!::playsLine.isInitialized) return
        playsBolt.visibility = if (best != null && best.instant && !best.local) View.VISIBLE else View.GONE
        if (best == null) {
            playsLine.text = when { asking > 0 || pendingLoad -> "Finding sources…"; sources.isEmpty() -> "No sources"; else -> "" }
            return
        }
        val what = listOf(listOf(best.resLabel, best.pictureLabel.takeIf { it != "SDR" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" "),
            best.soundLabel, best.edition.lowercase().replaceFirstChar { it.uppercase() }).filter { it.isNotEmpty() }.joinToString(" · ")
        val from = best.provider
        val why = if (best.key == Prefs.text("last_source:$videoId")) "last used" else "best"
        playsLine.text = SpannableStringBuilder("Plays  ").apply {
            val a = length
            append(what)
            setSpan(ForegroundColorSpan(Ui.TEXT), a, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(android.graphics.Typeface.BOLD), a, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("  ·  $from  ·  $why")
            val b = length
            append("  ·  ▶ to change")
            setSpan(ForegroundColorSpan(Ui.PAPER), b, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** The chosen film's EXT tag: only when a source is tagged Extended, with its length only when that source measures it */
    private fun noteExtended() {
        if (mode != Mode.COLLECTION || downloading) return
        val ext = sources.filter { it.edition == "EXTENDED" }.takeIf { it.isNotEmpty() } ?: return
        val len = ext.firstOrNull { it.minutes > 0 }?.minutes?.let { runtimeText(it) }.orEmpty()
        val was = filmExt[target.id]
        if (was != null && (was.isNotEmpty() || len.isEmpty())) return
        filmExt[target.id] = len
        paintFilms()
    }

    private fun paintList() {
        if (mode == Mode.COLLECTION) meta.set(listOf("", ""))
    }

    // ================================================================ moving through the list

    /** ▲ ▼ through the rows: the sources follow the one the remote rests on */
    private fun rowFocused(r: TitleRow) {
        rowFocus?.cancel()
        if (r.trailer.isNotEmpty() || r.id == videoId || tabRow(r)) return
        rowFocus = lifecycleScope.launch { kotlinx.coroutines.delay(350); select(r.id, hover = true) }
    }

    /** OK on a row plays it (resuming, on the source you used last); a trailer row plays the trailer */
    private fun rowPicked(r: TitleRow) {
        if (r.trailer.isNotEmpty()) { Play.trailer(this, r.trailer, "${item.name} · ${r.title}"); return }
        if (r.id.startsWith(LIKE_ID)) { likes.firstOrNull { it.id == r.id.removePrefix(LIKE_ID) }?.let { Session.open(this, it) }; return }
        if (r.id.startsWith(CAST_ID)) { people.getOrNull(r.id.removePrefix(CAST_ID).toIntOrNull() ?: -1)?.let { PersonActivity.open(this, it) }; return }
        rowFocus?.cancel()
        if (r.id == videoId && asking == 0 && sources.isNotEmpty()) { pick()?.let { play(it) }; return }
        autoplay = true
        if (r.id != videoId) select(r.id) else loadSources()
    }

    /** Hold OK on a row: its own page first, then the ways to play it */
    /** A row in a skin's More like this or Cast tab: no episode, no sources */
    private fun tabRow(r: TitleRow) = r.id.startsWith(LIKE_ID) || r.id.startsWith(CAST_ID)

    private fun rowHeld(r: TitleRow, v: View) {
        if (r.trailer.isNotEmpty() || tabRow(r)) return
        episodeMenu(r, v)
    }

    /** An episode's quick menu: its page, its sources (no panel on the page), play from, mark watched */
    private fun episodeMenu(r: TitleRow, v: View) {        val started = progressMs(r.id)
        val entries = mutableListOf(
            QuickMenu.Entry(R.drawable.ic_mq_trailer, if (mode == Mode.COLLECTION) "Movie page" else "Episode page") { openPage(r) })
        // no panel on the page: its sources slide in from the right
        if (noPanel) entries.add(0, QuickMenu.Entry(Icons.REPLACE, "Sources") { if (r.id != videoId) select(r.id); openPanel() })
        if (started > 30_000) entries += QuickMenu.Entry(Icons.RESUME, "Play from ${clock(started)}") { playRow(r, fromStart = false) }
        entries += QuickMenu.Entry(Icons.RESTART, "Play from the start") { playRow(r, fromStart = true) }
        if (!r.done) entries += QuickMenu.Entry(Icons.watched(false), "Mark as watched") { markWatched(r) }
        else if (mode == Mode.SHOW) entries += QuickMenu.Entry(Icons.watched(true), "Mark as unwatched") { markUnwatched(r) }
        QuickMenu.menu(this, v, entries)
    }

    private var startOver = false

    private fun playRow(r: TitleRow, fromStart: Boolean) {
        startOver = fromStart
        rowPicked(r)
    }

    private fun openPage(r: TitleRow) {
        if (mode == Mode.COLLECTION) { films.firstOrNull { it.id == r.id }?.let { Session.open(this, it.item()) }; return }
        startActivity(android.content.Intent(this, skin.titlePage)
            .putExtra("id", item.id).putExtra("type", item.type).putExtra("name", item.name)
            .putExtra("poster", item.poster).putExtra("background", item.background)
            .putExtra("description", item.description).putExtra("videoId", r.id).putExtra("episodePage", true).putExtra("area", area))
    }

    private fun markFilmWatched(f: Collections.Film) {
        Play.markedFilm(f.item())
        paintFilms()
        paintPlay()
    }

    private fun markWatched(r: TitleRow) {
        if (mode == Mode.COLLECTION) {
            films.firstOrNull { it.id == r.id }?.let { markFilmWatched(it) }
        } else {
            WatchState.markedWatched(r.id)
            Play.markedByHand(item, listOf(r.id), true)
            // the library's one spot, when it is this episode, goes too: it kept the bar and kept
            // the episode as the one you're on, so it never showed as watched
            Play.library[item.id]?.takeIf { it.optJSONObject("state")?.optString("video_id") == r.id }?.let { e ->
                val entry = Api.libraryItem(e, item)
                entry.getJSONObject("state").put("timeOffset", 0)
                Play.library[item.id] = entry
                lifecycleScope.launch { try { Api.libraryPut(entry) } catch (err: Exception) { LogFile.failed("library save", err) } }
            }
            // the episode that was up next is done: the remote moves to the next unwatched one, in its season
            val moved = upNextEpisode()?.takeIf { r.next && it.optString("id") != r.id }
            if (moved != null) {
                season = moved.optInt("season")
                showSeason(season, full = true)
                select(moved.optString("id"))
                rowsList.post { itemAt(rowsList, rows.items.indexOfFirst { it.id == moved.optString("id") }.coerceAtLeast(0)) }
            } else showSeason(season, full = true)
            paintPlay()
        }
    }

    /** Hold OK on a season (its chip, or its line in the drawer): the whole season watched or not, in one go */
    private fun seasonHeld(i: Int, v: View) {
        val s = seasons.getOrNull(i)?.takeIf { it >= 0 } ?: return
        QuickMenu.menu(this, v, listOf(
            QuickMenu.Entry(Icons.watched(false), "Mark season watched") { markSeason(s, true) },
            QuickMenu.Entry(Icons.watched(true), "Mark season unwatched") { markSeason(s, false) }))
    }

    /** Every episode of season [s] watched or not, here and on Trakt; UP NEXT then moves to the first one not watched.
     *  In the drawer the remote and the list stay on the season that was held. */
    private fun markSeason(s: Int, on: Boolean) {
        val ids = episodes.filter { it.optInt("season") == s }.map { it.optString("id") }
        for (id in ids) {
            if (on) WatchState.markedWatched(id) else WatchState.unmarkedWatched(id)
        }
        Play.markedByHand(item, ids, on)
        // the library's one spot, when it is in this season, loses its place (as one episode's mark does)
        if (on) Play.library[item.id]?.takeIf { it.optJSONObject("state")?.optString("video_id") in ids }?.let { e ->
            val entry = Api.libraryItem(e, item)
            entry.getJSONObject("state").put("timeOffset", 0)
            Play.library[item.id] = entry
            lifecycleScope.launch { try { Api.libraryPut(entry) } catch (err: Exception) { LogFile.failed("library save", err) } }
        }
        if (LogFile.debugLogging) Timber.tag("Marquee").d("show: season $s ${if (on) "watched" else "unwatched"}, ${ids.size} episodes")
        val next = upNextEpisode()
        if (next != null) {
            season = if (matinee) s else next.optInt("season") // why: the drawer's season menu leaves the remote on its season
            showSeason(season, full = true)
            select(next.optString("id"))
            if (!matinee) rowsList.post { itemAt(rowsList, rows.items.indexOfFirst { it.id == next.optString("id") }.coerceAtLeast(0)) } // why: the drawer's season menu leaves the remote on its season
        } else showSeason(season, full = true)
        paintPlay()
    }

    /** Marked watched by mistake: no longer watched, here and on Trakt */
    private fun markUnwatched(r: TitleRow) {
        WatchState.unmarkedWatched(r.id)
        Play.markedByHand(item, listOf(r.id), false)
        if (LogFile.debugLogging) Timber.tag("Marquee").d("show: ${r.id} unwatched, trakt on=false")
        showSeason(season, full = true)
        paintPlay()
    }

    /** [hover]: the remote only passed over it (its sources show); Resume keeps playing what it played */
    private fun select(id: String, hover: Boolean = false) {
        if (mode == Mode.COLLECTION) { films.firstOrNull { it.id == id }?.let { selectFilm(it) }; return }
        if (!hover) resumeId = id
        videoId = id; aboutIn = false
        episodeLabel = labelFor(id)
        rows.choose(id)
        forgetSources()
        loadSources()
    }

    /** [f] becomes the chosen film: its card grows and takes the buttons; [load] false waits to ask for its sources */
    private fun selectFilm(f: Collections.Film, load: Boolean = true) {
        resetDownload()
        target = f.item()
        videoId = f.id; aboutIn = false
        val folding = mode == Mode.COLLECTION && !matinee && (films.indexOf(f) <= 0) != headOpen
        // the fold check reads which film the remote reached, so a walk that never folds says so
        if (LogFile.debugLogging && mode == Mode.COLLECTION) Timber.tag("Marquee").d("fold: chose film ${films.indexOf(f)} of ${films.size}, folding $folding")
        foldHead(open = films.indexOf(f) <= 0)
        episodeLabel = f.title
        startOver = false
        filmRows.choose(f.id, rowsList)
        // the Modern page: Your film and the drawer's marker follow the chosen film
        if (matinee) paintFilms()
        forgetSources()
        adapter.runtimeMin = filmMinutes[f.id] ?: 0
        paintTrailer()
        updateListButton()
        // while the head folds or opens, the chosen card's lines (which source plays) wait for the move to end,
        // so the list is not laid out mid-move
        if (load && folding) {
            loadJob?.cancel()
            val id = f.id
            afterMove = { if (videoId == id) loadSources() }
        } else if (load) loadSources() else {
            loadJob?.cancel()
            sources.clear(); counts.clear(); failed.clear()
            forgetOrders()
            asking = 0
            pendingLoad = true
            render()
        }
    }

    /** Another film chosen: the last one's Download state goes. Listing a title's releases downloads nothing
     * */
    private fun resetDownload() {
        followJob?.cancel(); embyJob?.cancel(); releaseJob?.cancel()
        downloading = false; searching = false; indexersDone = false
        releases.clear(); releaseCounts.clear(); releaseStatus = ""
        dlFound = null; dlKeys = emptyList(); sent = false; redownload = false
        downloadButton?.visibility = View.GONE; cancelButton?.visibility = View.GONE; replaceButton?.visibility = View.GONE
        dlLine = ""; dlPct = -1
    }

    // ================================================================ sources

    /** Every add-on with streams is asked at once; the list fills in as each one answers */
    private fun loadSources() = traced("mq.loadSources") { askSources() }

    /** Drops this title's kept answers (every add-on and the library) and its DOWN marks, then asks everything again */
    private fun refreshSources() {
        val id = videoId
        val t = target
        SourceCache.drop("emby|${t.type}|$id")
        for (a in Session.addons) SourceCache.drop("${a.id}|${t.type}|$id")
        ahead.clear()
        sources.forEach { DeadSources.clear(it.key) }
        Timber.tag("MarqueeSources").i("refresh: ${sources.size} sources dropped, asking again")
        askSources()
    }

    private fun askSources() {
        loadJob?.cancel()
        pendingLoad = false
        sources.clear(); counts.clear(); failed.clear()
        forgetOrders()
        givenWay = false
        original = ""
        val imdb = videoId.substringBefore(':'); val type = target.type
        originalAsk = lifecycleScope.async { Tmdb.language(imdb, type) }
        // another title (a collection's next film) brings its own filter; a title filtered before never gives way
        picked.clear()
        filtersTouched = TitleFilters.has(filterKey())
        render()
        paintStarting()
        val id = videoId
        val t = target
        showAll = false
        // debug builds only: tools/screens/tests/providers.sh's stand-ins: add-ons A, B and C (one 4K release from A and from B,
        // two 1080p files from C) and, with "1", a Jellyfin copy; "twins": add-on C's one file name at two sizes (twin-sources.sh)
        if (BuildConfig.DEBUG && Prefs.text("test_providers").isNotEmpty()) {
            val base = "http://10.0.2.2:8096"
            fun addon(id: String, name: String) = Addon("$base/$id/manifest.json", JSONObject().put("id", id).put("name", name))
            fun src(a: Addon, name: String, title: String, file: String, hash: Boolean = false) = Source(a, JSONObject().put("url", "$base/film.mp4")
                .put("name", name).put("title", title).put("behaviorHints", JSONObject().put("filename", file))
                .apply { if (hash) put("infoHash", "0123456789abcdef0123456789abcdef01234567").put("fileIdx", 0) })
            val a = addon("a", "Add-on A")
            val uhd = "Film.2160p.WEB-DL.DV.mkv"
            val list = listOf(
                src(a, "Add-on A\n4k DV", "$uhd\n💾 20 GB", uhd, hash = true),
                src(addon("b", "Add-on B"), "[BB⚡] Add-on B 4K", "$uhd\n💾 20 GB", uhd),
                src(addon("c", "Add-on C"), "Add-on C\n1080p", "Film.1080p.WEB.mkv\n💾 8 GB", "Film.1080p.WEB.mkv"),
                src(addon("c", "Add-on C"), "Add-on C FHD - Film [1080p]", "Film.1080p.BluRay.mkv\n💾 9 GB", "Film.1080p.BluRay.mkv"),
            ) + if (Prefs.text("test_providers") != "1") emptyList() else listOf(Source(Emby.addon, JSONObject().put("url", "$base/film.mp4")
                .put("name", "Jellyfin").put("title", "Film.1080p.Remux.mkv").put("behaviorHints", JSONObject().put("filename", "Film.1080p.Remux.mkv"))))
            // "download" (tools/screens/tests/download-first.sh): only one stream not ready yet; the stand-in server on 8098 fetches it
            val slowOne = Source(addon("slow", "Slow add-on"), JSONObject().put("url", "http://10.0.2.2:8098/resolve/89abcdef0123456789abcdef0123456789abcdef/Film.2160p.mkv")
                .put("name", "[XB download] Slow add-on\n4k DV").put("title", "Film.2160p.BluRay.REMUX.DV.mkv\n💾 58 GB")
                .put("infoHash", "89abcdef0123456789abcdef0123456789abcdef")
                .put("behaviorHints", JSONObject().put("filename", "Film.2160p.BluRay.REMUX.DV.mkv")))
            fun twin(gb: Int, file: String) = Source(addon("c", "Add-on C"), JSONObject().put("url", "http://10.0.2.2:8197/$file").put("name", "Add-on C\n1080p")
                .put("title", "Film.1080p.WEB.mkv\n💾 $gb GB").put("behaviorHints", JSONObject().put("filename", "Film.1080p.WEB.mkv")))
            loadJob = lifecycleScope.launch {
                merge(when (Prefs.text("test_providers")) { "download" -> listOf(slowOne); "twins" -> listOf(twin(9, "big.mp4"), twin(5, "small.mp4")); else -> list }) // why: debug builds only (BuildConfig.DEBUG gate), stand-ins for tools/screens/tests
                Timber.tag("MarqueeProvider").i("keys: ${sources.joinToString(" ") { it.key }}")
                paintPlay()
                if (autoplay) { autoplay = false; pick()?.let { play(it) } }
            }
            return
        }
        // debug builds only: tools/screens/tests/daily-show.sh's stand-in add-on, its rows through the same episode filter.
        // Jeopardy (tt0159881) gets dated files, another episode S03E05-style names, a film three plain files; no 720p, which
        // Settings > Sources hides next to a 1080p by default (it would take cards off screen that the filter kept)
        if (BuildConfig.DEBUG && Prefs.text("test_daily").isNotEmpty()) {
            val a = Addon("http://10.0.2.2:8096/daily/manifest.json", JSONObject().put("id", "test.daily").put("name", "Daily"))
            val (s, e) = seasonEpisode(id).let { (s, e) -> (s.toIntOrNull() ?: 0) to (e.toIntOrNull() ?: 0) }
            fun se(s: Int, e: Int) = "S%02dE%02d".format(s, e)
            val files = when {
                id.startsWith("tt0159881:") -> listOf("Jeopardy 2026.12.01 1080p HDTV H264", "Jeopardy.2026.12.01.1080p.WEB.h264", "Jeopardy 2026.11.30 1080p HDTV",
                    "Jeopardy 2026.12.02 1080p HDTV", "Jeopardy 2025.12.01 1080p HDTV", "Jeopardy.Special.1080p.HDTV")
                s > 0 -> listOf("Show.${se(s, e)}.1080p.WEB", "Show.${se(s, e + 1)}.1080p.WEB", "Show.${se(s - 1, e)}.1080p.WEB", "Show.S%02d.Complete.1080p".format(s))
                else -> listOf("Film.2160p.WEB.mkv", "Film.1080p.BluRay.mkv", "Film.1080p.WEB.mkv")
            }.map { f -> Source(a, JSONObject().put("url", "http://10.0.2.2:8096/$f").put("name", "Daily").put("title", f).put("behaviorHints", JSONObject().put("filename", f))) }
            loadJob = lifecycleScope.launch {
                // "raw": the rows as the add-on sent them, for the fail-first run
                val kept = if (Prefs.text("test_daily") == "raw") files else thisEpisode(files)
                merge(kept)
                Timber.tag("MarqueeDaily").i("video=$id sent=${files.size} kept=${kept.size}: ${kept.joinToString(" | ") { it.fileName }}")
                paintPlay()
            }
            return
        }
        // debug builds only: tools/screens/tests/addon-order.sh's stand-in add-ons. Add-on A answers at once
        // (4K DV, 1080p); Add-on B answers 6 s later (4K SDR), as a slow add-on higher in the order would
        if (BuildConfig.DEBUG && Prefs.on("test_addons", false)) {
            val (slow, fast) = Session.addons
            fun src(a: Addon, name: String, file: String) = Source(a, JSONObject().put("url", "http://10.0.2.2:8096/$file").put("name", name).put("title", file))
            loadJob = lifecycleScope.launch {
                // testAddonsEmpty (autoplay-first.sh): Add-on A answers with nothing, so autoplay waits for Add-on B
                merge(if (Prefs.on("test_addons_empty", false)) emptyList() else listOf(src(fast, "A 4K", "a.2160p.DV.mkv"), src(fast, "A 1080p", "a.1080p.mkv")) +
                    // testAddonsMany (will-focus.sh W4): enough cards that the list scrolls
                    if (!Prefs.on("test_addons_many", false)) emptyList() else listOf("1080p", "720p", "480p").flatMap { r -> (1..3).map { n -> src(fast, "A $r $n", "a.$r.$n.mkv") } })
                Timber.tag("MarqueeOrder").i("answered a, listed: ${sources.joinToString(" ") { it.key }}")
                paintPlay()
                playFirstAnswer()
                kotlinx.coroutines.delay(6_000)
                merge(listOf(src(slow, "B 4K", "b.2160p.mkv")))
                Timber.tag("MarqueeOrder").i("answered b, listed: ${sources.joinToString(" ") { it.key }}")
                paintPlay()
                playFirstAnswer()
            }
            return
        }
        // debug builds only: tools/screens/tests/file-runs.sh's cards, shaped as an add-on's streams with no running time
        if (BuildConfig.DEBUG) Prefs.text("test_no_runtime").takeIf { it.isNotEmpty() }?.let { base ->
            val a = Addon("$base/manifest.json", JSONObject().put("id", "test.noruntime").put("name", "marquee-server"))
            loadJob = lifecycleScope.launch {
                // two cards with no running time (the second's release name says FRENCH) and a card whose title carries flags and a running time
                merge(listOf("long.mkv" to "Test.Event.long.mkv", "short.mkv" to "Test.Event.FRENCH.short.mkv").map { (f, n) -> Source(a, JSONObject().put("url", "$base/$f").put("name", "Stand-in\nno runtime").put("title", "$n\n💾 14 MB")) } +
                    Source(Addon("$base/t/manifest.json", JSONObject().put("id", "test.flags").put("name", "Flags")), JSONObject().put("url", "$base/flags.mkv").put("name", "Flags\n1080p").put("title", "Test.Event.Flags.1080p.mkv\n⏱ 1h 30m 👤 5 💾 1 GB\n🇬🇧 / 🇮🇹")))
                paintPlay()
            }
            return
        }
        // debug builds only (R8 drops it from the release): tools/playback/playback.sh's two test sources
        if (BuildConfig.DEBUG) Prefs.text("test_sources").takeIf { it.isNotEmpty() }?.let { base ->
            // "testOrder" (fallback.sh): one stand-in per letter, all alike so the list keeps this order; each its own add-on name for the log
            val order = Prefs.text("test_order").split(',').filter { it.isNotEmpty() }
            loadJob = lifecycleScope.launch {
                if (order.isNotEmpty()) {
                    merge(order.map { n -> Source(Addon("$base/manifest.json", JSONObject().put("id", "test-$n").put("name", "Stand-in $n")),
                        JSONObject().put("url", "$base/s/$n").put("name", "Stand-in $n").put("title", "standin.$n.1080p.mp4")) })
                } else {
                    val a = Addon("$base/manifest.json", JSONObject().put("id", "test").put("name", "Test"))
                    merge(listOf("1080p", "720p").map { r -> Source(a, JSONObject().put("url", "$base/test.mp4?$r").put("name", "Test $r").put("title", "test.$r.mp4")) })
                }
                paintPlay()
                // opened by a home-screen card (tools/screens/tests/watch-next.sh): it plays, as with real sources
                if (autoplay) { autoplay = false; pick()?.let { play(it) } }
            }
            return
        }
        val askers = Session.addons.filter { it.supports("stream", t.type, id) && Prefs.streamsOn(it.id) }
        val emby = Emby.signedIn
        // a replay also lists the streams its download extension offers, as an add-on's
        val replays = sport && Downloads.enabled("event")
        if (askers.isEmpty() && !emby && !replays) { autoplay = false; headNote.text = "None of your add-ons has sources for this"; return }
        asking = askers.size + (if (emby) 1 else 0) + (if (replays) 1 else 0)
        paintHeading()
        paintPlay()
        loadJob = lifecycleScope.launch {
            val altJob = if (!replays) null else launch {
                val day = sportIso()
                val altKey = "replays|${t.id}|$day"
                val got = SourceCache.get(altKey) ?: withTimeoutOrNull(150_000) {
                    try { Downloads.replays(t, day) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { failed["Replays"] = e.message ?: "error"; null }
                }
                if (got == null && "Replays" !in failed) failed["Replays"] = "timed out"
                if (got != null) SourceCache.put(altKey, got)
                merge(got.orEmpty()) { asking--; if (!got.isNullOrEmpty()) counts["Replays"] = got.size }
                playFirstAnswer()
            }
            // the maintainer's own Emby copies, matched by IMDb id, listed with the add-ons' sources
            val embyJob = if (!emby) null else launch {
                val embyKey = "emby|${t.type}|$id"
                val got = SourceCache.get(embyKey) ?: withTimeoutOrNull(15_000) {
                    try { librarySources(t, id) } catch (e: Exception) { failed[EMBY] = e.message ?: "error"; null }
                }
                if (got == null && EMBY !in failed) failed[EMBY] = "timed out"
                if (got != null) SourceCache.put(embyKey, got)
                merge(got.orEmpty()) { asking--; if (!got.isNullOrEmpty()) counts[EMBY] = got.size }
                playFirstAnswer()
            }
            val jobs = listOfNotNull(embyJob, altJob) + askers.map { a ->
                launch {
                    var http = "ok"
                    val cacheKey = "${a.id}|${t.type}|$id"
                    SourceCache.get(cacheKey)?.let { hit ->
                        merge(hit) { asking--; if (hit.isNotEmpty()) counts[a.name] = hit.size }
                        playFirstAnswer()
                        return@launch
                    }
                    suspend fun ask() = withTimeoutOrNull(30_000) {
                        try { askAddon(a, t.type, id) } catch (e: Exception) { http = e.message ?: "error"; null }
                    }
                    // the film after the chosen one was asked for already, in the background: its answer
                    val got = ahead.remove(cacheKey)?.let { try { it.await() } catch (err: Exception) { LogFile.failed("TitleActivity.ask", err); null } } ?: ask() // why: a failed early ask is asked again (ask())
                    if (got == null && http == "ok") http = "timed out"
                    // add-ons that search by words may list another film that merely ends in this title: drop it
                    suspend fun playableOf(list: List<Source>?) = thisEpisode(withContext(Dispatchers.Default) { list.orEmpty().filter { it.url.isNotEmpty() && !it.otherFilm(t.name) } })
                    val playable = playableOf(got)
                    // (Local Files only answers when the Stremio app's own server is running: not a failure worth showing)
                    val local = android.net.Uri.parse(a.base).host.let { it == "127.0.0.1" || it == "localhost" }
                    if (got == null && !local) failed[a.name] = http
                    if (playable.isNotEmpty()) SourceCache.put(cacheKey, playable)
                    merge(playable) { asking--; if (playable.isNotEmpty()) counts[a.name] = playable.size }
                    playFirstAnswer()
                    // SerioussportSync answers in a few seconds with what it has ready, and asked again at once it searches
                    // live before answering: its later rows join this list as they come, no reopening
                    if (got != null && Sports.owns(a)) {
                        asking++
                        paintHeading()
                        val more = playableOf(ask())
                        val all = if (more.isEmpty()) emptyList() else (playable + more).distinctBy { it.same }
                        if (all.isNotEmpty()) SourceCache.put(cacheKey, all)
                        merge(more) { asking--; if (all.isNotEmpty()) counts[a.name] = all.size }
                        paintPlay()
                        playFirstAnswer()
                    }
                }
            }
            // a title Emby doesn't have can be downloaded through an extension: the ⬇ button shows once Emby has answered
            if (mode == Mode.MOVIE || mode == Mode.COLLECTION || mode == Mode.EPISODE) launch { embyJob?.join(); decideDownload() }
            if (autoplay) {
                // the first add-on with sources has started it already (playFirstAnswer); this is for none having any
                withTimeoutOrNull(12_000) { jobs.joinAll() }
                // (Play pressed while the sources came in has already started it: never a second player on top)
                if (autoplay) {
                    autoplay = false
                    val p = pick()
                    if (p != null) play(p) else android.widget.Toast.makeText(this@TitleActivity, "No sources to play", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            jobs.joinAll()
            paintPlay()
        }
    }

    /**
     * Adds an answer to the list. Matching copies and ranking them run off the screen thread; only the result is
     * painted there. Answers take turns, so none is lost when several arrive at once. [landed] runs on the screen
     * thread just before the paint.
     */
    private suspend fun merge(got: List<Source>, landed: () -> Unit = {}) = merging.withLock {
        // asked beside the add-ons; a slow answer ranks by your own language until it is in
        original = withTimeoutOrNull(2_000) { originalAsk?.await() }.orEmpty()
        val spoken = original
        val had = sources.toList()
        val runtime = adapter.runtimeMin
        val keeps = listOf("", Prefs.text("last_source:$videoId")).distinct()
        val (list, ranks) = withContext(Dispatchers.Default) {
            val best = LinkedHashMap<String, Source>()
            // one card per file, whichever add-on found it: a copy that plays beats one marked DOWN, then the better score
            fun better(a: Source, b: Source): Boolean {
                val da = DeadSources.isDead(a.key); val db = DeadSources.isDead(b.key)
                return if (da != db) !da else a.score > b.score
            }
            for (s in had + got) { val old = best[s.same]; if (old == null || better(s, old)) best[s.same] = s }
            val list = best.values.sortedByDescending { it.score }
            list to keeps.associateWith { Source.limited(list, runtime, it, spoken) }
        }
        // debug builds: says the answer reached the page, however fast (tools/screens/mainthread.sh)
        if (BuildConfig.DEBUG) Timber.tag("Marquee").i("mq.merge ${got.size}: ${list.size} listed")
        traced("mq.merge ${got.size}") {
            sources.clear()
            sources.addAll(list)
            forgetOrders()
            ranks.forEach { (keep, order) -> order(keep, runtime) { order } }
            landed()
            render()
            if (sheetOpen) buildSheet()
        }
    }

    private val merging = kotlinx.coroutines.sync.Mutex()

    /** The listed title's original language ("Korean", "" unknown), for the ranking: [language] is the hero's, and a collection has none */
    private var original = ""
    private var originalAsk: kotlinx.coroutines.Deferred<String>? = null

    /** [Source.limited] of [sources], worked out once: a paint asks for it many times over */
    private val orders = HashMap<Pair<Int, String>, List<Source>>()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun forgetOrders() = orders.clear()

    /** Kept until the screen thread's current work ends: settings and DOWN marks may differ after that */
    private fun order(keep: String = "", runtime: Int = adapter.runtimeMin, make: () -> List<Source> = { Source.limited(sources, runtime, keep, original) }): List<Source> =
        orders.getOrPut(runtime to keep) {
            if (orders.isEmpty()) handler.postAtFrontOfQueue { forgetOrders() }
            make()
        }

    /** What the panel lists: sources to play, or releases to download */
    private fun listed(): List<Source> = if (downloading) releases else sources

    /** Over the player: the source playing now, as this list has it */
    private fun playingSource(): Source? =
        if (asOverlay && !downloading && dev.icaruslab.marquee.PlaybackBus.player != null) Play.playingSource?.let { Source.copyOf(sources, it.key, it.sizeBytes.toLong()) } else null

    private fun ranked(): List<Source> =
        if (!downloading) order(playingSource()?.key ?: Prefs.text("last_source:$videoId"))
        // Download: the usual order, DTS last
        else Source.limited(releases, original = original).sortedWith(compareByDescending<Source> { it.resTier }
            .thenBy { it.audio.startsWith("DTS") })

    private fun render() {
        // debug builds: the From filter's chips (tools/screens/tests/providers.sh)
        if (BuildConfig.DEBUG && LogFile.debugLogging && Prefs.text("test_providers").isNotEmpty()) Timber.tag("MarqueeProvider").d("from: ${fromOptions().joinToString("|")}")
        val playing = playingSource()
        // pinned to the top, in this order, never hidden behind "More":
        // the one playing, the one Play will use, your library copies (Emby/Jellyfin), then downloads under way (a stream
        // being fetched; a title's own download is its own card right after the library ones); the rest keep their order
        val will = if (!downloading && playing == null) pick() else null
        var pinned = 0
        val all = ranked().let { l ->
            val top = l.filter { it === playing } +
                (if (downloading) emptyList() else l.filter { it !== playing && it === will && matches(it) } +
                    l.filter { it !== playing && it !== will && it.local && matches(it) })
            val dl = l.filter { it !in top && it !== playing && Downloads.status(it) != null && matches(it) }
            pinned = top.size
            top + dl + l.filter { it !== playing && it !in top && it !in dl && matches(it) }
        }
        downloadWatch = all
        // a default filter (Settings > Sources) never hides every source: it gives way
        if (all.isEmpty() && !filtersTouched && listed().isNotEmpty() && on()) {
            givenWay = true
            return render()
        }
        // the best few of each resolution; the rest wait behind "More"
        val per = Prefs.perRes
        val shown = if (downloading) {
            // Download: disc images (m2ts, BDMV, ISO) wait behind "More"
            val slow = { s: Source -> Downloads.disc(s) }
            if (showAll) all.sortedBy { if (slow(it)) 1 else 0 }
            else all.filterNot(slow)
        } else if (per <= 0 || showAll) all else {
            val seen = HashMap<Int, Int>()
            all.filter { s -> s === playing || s === will || s.local || Downloads.status(s) != null || (seen.merge(s.resTier, 1, Int::plus) ?: 0) <= per }
        }
        val wasWill = adapter.willPlay
        val wasFirst = adapter.firstDrawn()
        // the card the remote is on, if it is in the list
        val onCard = (if (::sourcesList.isInitialized) sourcesList.focusedChild else null)?.let { sourcesList.getChildAdapterPosition(it) }?.let { adapter.sourceAt(it) }
        // debug log: whether the list showed its top before the update
        val atTop = ::sourcesList.isInitialized && !sourcesList.canScrollVertically(-1) && !sourcesList.canScrollHorizontally(-1)
        adapter.items = shown
        adapter.more = all.size - shown.size
        adapter.download = downloading
        // WILL PLAY on the source Play starts, on every page (it was on collections only)
        adapter.willPlay = will
        adapter.fetchAt = pinned
        adapter.playing = playing
        adapter.compact = mode == Mode.COLLECTION
        adapter.show()
        // cards with no length of their own: each file's front is read, one at a time, top card first (FileRuns)
        if (!downloading) FileRuns.queue(shown, runsChanged)
        // downloads under way: their cards say DOWNLOADING 42% once the server answers (Downloads.kt)
        if (!downloading) Downloads.refresh(lifecycleScope, all) { render() }
        // over the player: the remote goes to the first card once, when the sources first show
        if (asOverlay && !overlayFocused && shown.isNotEmpty()) {
            overlayFocused = true
            sourcesList.post { if (!sheetOpen && currentFocus.let { it == null || it === summary }) focus(sourcesZone) }
        }
        // sources arriving late never move the remote off WILL PLAY: a remote on the WILL PLAY card (or on the top
        // card) stays on the WILL PLAY card, with the list at its top so the card is in view; a remote that moved
        // to another card stays on it (the card slides to its new place)
        if (onCard != null && (onCard == wasWill || onCard == wasFirst) && will != null) {
            val at = shown.indexOfFirst { it === will }
            if (at >= 0) {
                // the layout that lays out the new cards starts at the top (same frame, never drawn scrolled)
                (sourcesList.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
                afterLayout(sourcesList) { itemAt(sourcesList, at) }
            }
        }
        // the remote elsewhere on the page (Play, the buttons, a sheet): after every update the list is at its top, sorted
        // best first, with WILL PLAY in view, however it was scrolled before; the remote comes back into it at the top
        else if (onCard == null && ::sourcesList.isInitialized) {
            forgetSources()
            val at = will?.let { w -> shown.indexOfFirst { it === w } } ?: -1
            // now, not posted: the next layout (the one that lays out the new cards) starts at the top
            sourcesList.stopScroll()
            (sourcesList.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
            // once laid out: a WILL PLAY card further down than the screen shows is brought into view
            if (at > 0) afterLayout(sourcesList) {
                val lm = sourcesList.layoutManager as? LinearLayoutManager
                if (lm != null && at > lm.findLastCompletelyVisibleItemPosition()) sourcesList.scrollToPosition(at)
            }
        }
        if (BuildConfig.DEBUG && ::sourcesList.isInitialized) afterLayout(sourcesList) {
            val now = sourcesList.focusedChild?.let { sourcesList.getChildAdapterPosition(it) }?.let { adapter.sourceAt(it) }
            val top = (sourcesList.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition()
            Timber.tag("MarqueeOrder").i("focus was=${onCard?.key} now=${now?.key} will was=${wasWill?.key} now=${will?.key} top was=$atTop first=$top")
        }
        paintHeading()
        waiting()
        paintPlay()
        paintLib()
        noteExtended()
    }

    /** "Sources  14 · best first", "for S2 E7 · best first", "3 of 9" while filtered; the summary pill says what's on */
    private fun paintHeading() {
        if (!::summary.isInitialized) return
        waiting()
        paintResume()
        // each group with ticks: what's ticked, in the chips' order
        val parts = groups().mapNotNull { g ->
            val p = pickedIn(g)
            if (p.isEmpty()) null else (optionsOf(g).filter { it in p } + (p - optionsOf(g).toSet())).joinToString("/")
        }
        summary.setPillText(if (parts.isEmpty()) listOf("All", "Any quality") else parts, on = parts.isNotEmpty())
        // debug builds: whose filter and what's ticked (tools/screens/tests/title-filter.sh)
        if (LogFile.debugLogging) Timber.tag("MarqueeFilter").d("key=${filterKey()} on=${parts.joinToString(",")}")
        heading.text = when { !downloading -> if (autoplay) "Starting…" else "Sources"; redownload -> "Replace your copy"; else -> "Download" }
        // Download: the same "3 of 9" while filtered, ahead of what the indexers are doing
        if (downloading) {
            val total = Source.limited(listed()).size
            headNote.text = if (on() && total > 0) "${adapter.items.size + adapter.more} of $total" else ""
            statusLine.text = releaseStatus
            statusLine.visibility = if (releaseStatus.isEmpty()) View.GONE else View.VISIBLE
            return
        }
        statusLine.visibility = View.GONE
        val total = order().size
        val note = when {
            sources.isEmpty() && (asking > 0 || pendingLoad) -> "Finding sources…"
            sources.isEmpty() && failed.isNotEmpty() -> "None found  ·  " + failed.entries.joinToString("  ·  ") { "${short(it.key)} failed" }
            sources.isEmpty() -> "None found"
            on() -> "${adapter.items.size + adapter.more} of $total"
            mode == Mode.MOVIE -> "$total  ·  best first"
            else -> "for ${forWhat()}  ·  best first"
        }
        headNote.text = if (asking > 0 && sources.isNotEmpty()) "$note  ·  asking $asking more" else note
    }

    /** "S2 E7" for an episode, the film's name in a collection */
    private fun forWhat(): String = if (mode == Mode.COLLECTION) episodeLabel else seasonEpisode(videoId).let { (s, e) -> "S$s E$e" }

    /** Play's words: "Play" or "Resume", then "· 28m left · Your copy · 4K DV" */
    private fun paintPlay() {
        paintResume()
        val best = pick()
        val left = minutesLeft(videoId)
        if (mode == Mode.COLLECTION) {
            val at = progressMs(videoId)
            playButton.contentDescription = if (at > 30_000) "Resume" else "Play"
            playButton.setImageResource(Icons.play(at > 30_000))
            playButton.sub = when {
                best == null && (asking > 0 || pendingLoad) -> "Finding sources…"
                best == null -> if (sources.isEmpty()) "No sources" else ""
                left > 0 && at > 30_000 -> Session.leftText(left.toLong())
                else -> ""
            }
            restartButton?.visibility = if (at > 30_000) View.VISIBLE else View.GONE
            paintPlays(best)
            return
        }
        playButton.contentDescription = if (resumeMs() > 30_000) "Resume" else "Play"
        playButton.setImageResource(Icons.play(resumeMs() > 30_000))
        restartButton?.visibility = if (resumeMs() > 30_000) View.VISIBLE else View.GONE
        if (mode == Mode.MOVIE) paintMeta()
        playButton.sub = when {
            best == null && asking > 0 -> "Finding sources…"
            best == null -> if (asking == 0 && sources.isEmpty()) "No sources" else ""
            else -> listOfNotNull(if (left > 0 && resumeMs() > 30_000) Session.leftText(left.toLong()) else null, if (redownload) "✓ Downloaded · $dlDestination" else null, if (best.local) "Your copy" else null,
                listOf(best.resLabel, best.pictureLabel.takeIf { it != "SDR" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")).joinToString(" · ")
        }
    }

    /** Where Play starts [source]: its cut's own spot (each cut keeps its own, the maintainer 2026-11-29), 0 when only
     *  another cut was watched; with no source yet, the spot of any cut */
    private fun resumeMs(source: Source? = pick()): Long {
        if (startOver) return 0
        if (source == null) return progressMs(videoId)
        val (at, len) = progressOn(videoId)
        WatchState.spotFor(videoId, WatchState.cut(source.edition))?.let { s -> return if (s.ms > 0) s.ms else (s.pct * len).toLong() }
        return if (WatchState.spot(videoId) != null) 0 else at
    }

    /** How far into [id] you are (a film, or one episode of the show) */
    private fun progressMs(id: String): Long = progressOn(id).first

    /** "1h 12m left" for a part-watched film, else "" */
    private fun watchedText(id: String): String {
        val (at, len) = progressOn(id)
        if (at <= 0 || len <= at) return ""
        // the one time-left label, as on the Continue watching cards
        return Session.leftText((len - at) / 60_000)
    }

    private fun progressOf(id: String): Float {
        val (at, len) = progressOn(id)
        return if (at > 0 && len > 0) (at.toFloat() / len).coerceIn(0f, 1f) else 0f
    }

    private fun minutesLeft(id: String): Int {
        val (at, len) = progressOn(id)
        return if (at > 0 && len > at) ((len - at) / 60_000).toInt().coerceAtLeast(1) else 0
    }

    /** How far into [id] you are and its length, in ms: the per-film/episode spot (this TV or Trakt), else
     *  the library's one spot when it is that film or episode */
    private fun progressOn(id: String): Pair<Long, Long> {
        val key = if (mode == Mode.COLLECTION) id else target.id
        val state = Play.library[key]?.optJSONObject("state")
        val libLen = state?.optLong("duration") ?: 0
        val libAt = if (state == null || (mode != Mode.COLLECTION && state.optString("video_id") != id)) 0 else state.optLong("timeOffset")
        val runtime = if (mode == Mode.COLLECTION) (filmMinutes[id] ?: 0) * 60_000L
            else episodeMinutes(episodes.firstOrNull { it.optString("id") == id }) * 60_000L
        WatchState.spot(id)?.let { s ->
            val len = s.durationMs.takeIf { it > 0 } ?: libLen.takeIf { libAt > 0 && it > 0 } ?: runtime
            val at = if (s.ms > 0) s.ms else (s.pct * len).toLong()
            if (at > 0) return at to len
        }
        return libAt to libLen
    }

    /** What Play plays: when resuming, the source you were watching last (if it's still offered), else the best one */
    private fun pick(): Source? {
        val order = order()
        val best = order.firstOrNull { matches(it) } ?: order.firstOrNull()
        // the source you used last for this film or episode, whenever it's still offered, else the best
        // (it used to apply only when resuming, so an episode whose progress was lost forgot its source too)
        val size = Prefs.text("last_source_size:$videoId").toLongOrNull() ?: -1L
        return Prefs.text("last_source:$videoId").takeIf { it.isNotEmpty() && !DeadSources.isDead(it) }?.let { Source.copyOf(sources, it, size) } ?: best
    }

    /**
     * Autoplay starts as soon as one add-on answers with sources: the best of what has come
     * in, without waiting for slower add-ons. Their sources still fill the panel behind the player.
     */
    private fun playFirstAnswer() {
        if (!autoplay || sources.isEmpty()) return
        val p = pick() ?: return
        if (LogFile.debugLogging) Timber.tag("MarqueeOrder").d("autoplay ${p.key} of ${sources.size}")
        play(p)
    }

    private fun play(source: Source) {
        autoplay = false
        // over the player: the pick goes back to it (it plays from where the video is now)
        if (asOverlay) {
            // the source playing now: the panel closes and the video goes on where it is
            if (source === playingSource()) { finish(); return }
            if (dev.icaruslab.marquee.PlaybackBus.player != null) Play.switchTo = source else Play.pickWithoutPlayer(source)
            finish()
            return
        }
        val at = resumeMs(source)
        startOver = false
        val next = nextEpisode()
        val t = target
        // the sources a dead one falls back on, in the order Play would take them (pick's own order)
        val order = order().let { l -> l.filter { matches(it) }.ifEmpty { l } }
        fun go(from: Long) = lifecycleScope.launch {
            Play.candidates = order
            Play.titleMs = adapter.runtimeMin * 60_000L
            Play.start(this@TitleActivity, t, videoId, episodeLabel, source, Session.addons, from, next)
        }
        // Settings → Resume where I left off: Always, Ask or Never
        when {
            at <= 30_000 || Prefs.resume == 0 -> go(at)
            Prefs.resume == 2 -> go(0)
            else -> androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Resume from ${at / 60_000} min?")
                .setPositiveButton("Resume") { _, _ -> go(at) }
                .setNegativeButton("Start over") { _, _ -> go(0) }
                .show()
        }
    }

    /** The episode after this one (the next season's first after a season's last), for autoplay */
    private fun nextEpisode(): Play.Next? {
        if (item.type != "series" || episodes.isEmpty()) return null
        val sorted = episodes.filter { it.optInt("season") > 0 }
        val i = sorted.indexOfFirst { it.optString("id") == videoId }
        val n = sorted.getOrNull(i + 1)?.takeIf { i >= 0 } ?: return null
        return Play.Next(n.optString("id"), labelFor(n.optString("id")), n.optString("thumbnail"))
    }

    private fun seasonEpisode(id: String): Pair<String, String> = id.split(':').let { p -> if (p.size >= 3) p[p.size - 2] to p.last() else "" to "" }

    private fun labelFor(id: String): String {
        val ep = episodes.firstOrNull { it.optString("id") == id } ?: showMeta?.optJSONArray("videos").objects().firstOrNull { it.optString("id") == id }
        val (s, e) = seasonEpisode(id)
        val se = if (s.isNotEmpty()) "S$s E$e" else ""
        val epName = ep?.optString("name", ep.optString("title")).orEmpty()
        return listOf(se, epName).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    private fun episodeMinutes(ep: JSONObject?): Int =
        runtimeMinutes(ep?.optString("runtime").orEmpty()).takeIf { it > 0 } ?: runtimeMinutes(showMeta?.optString("runtime").orEmpty())

    // ================================================================ the icons

    private fun updateListButton() {
        val b = listButton ?: return
        // a collection: + is the chosen film's My List (the collection's pin is in the hold menu)
        b.show(Icons.myList(Play.inWatchlist(target.id)))
    }

    /** Thumbs up green, thumbs down red, while set; OK on the lit one clears it */
    private fun paintThumbs() {
        val t = Trakt.thumb(item.id)
        // once rated, only the chosen thumb shows; OK on it clears the rating and brings both back
        upButton?.visibility = if (t == "down") View.GONE else View.VISIBLE
        downButton?.visibility = if (t == "up") View.GONE else View.VISIBLE
        upButton?.apply {
            lit(if (t == "up") Ui.THUMB_UP else null, Ui.BG)
            setImageResource(if (t == "up") R.drawable.ic_mq_thumb_up_on else R.drawable.ic_mq_thumb_up)
            contentDescription = if (t == "up") "Liked" else "Thumbs up"
        }
        downButton?.apply {
            lit(if (t == "down") Ui.THUMB_DOWN else null, android.graphics.Color.WHITE)
            setImageResource(if (t == "down") R.drawable.ic_mq_thumb_down_on else R.drawable.ic_mq_thumb_down)
            contentDescription = if (t == "down") "Disliked" else "Thumbs down"
        }
    }

    private fun paintWatched() {
        watchedButton?.apply {
            val on = Collections.watched(item.id)
            show(Icons.watched(on))
        }
    }

    /** Watched: the film counts as seen (here, Trakt, Jellyfin) and leaves My List; OK again undoes it (it stays off My List) */
    private fun markMovieWatched() {
        val was = Collections.watched(item.id)
        (if (was) Play::markUnwatched else Play::markWatched)(item) { ok ->
            runOnUiThread {
                if (!ok) Toast.makeText(this, "Couldn't mark as watched", Toast.LENGTH_SHORT).show()
                paintWatched(); updateListButton()
            }
        }
        // shown at once: the library and watched set are updated before the save goes out, which can be slow
        paintWatched(); updateListButton()
    }

    private fun toggleThumb(which: String) {
        Trakt.setThumb(item, if (Trakt.thumb(item.id) == which) "" else which)
        paintThumbs()
    }

    private fun toggleList() {
        val t = target
        Play.setWatchlist(t, !Play.inWatchlist(t.id)) { ok ->
            if (ok) updateListButton() else Toast.makeText(this, "Couldn't update My List", Toast.LENGTH_SHORT).show()
        }
    }

    /** More like this: Discover's "Like these" with this title (a collection: its next film) */
    private fun moreLikeThis() {
        val t = if (mode == Mode.COLLECTION) (Collections.standing(films).next ?: films.firstOrNull())?.item() ?: return else item
        startActivity(android.content.Intent(this, DiscoverActivity::class.java)
            .putExtra("like_imdb", t.id.substringBefore(':')).putExtra("like_type", t.type).putExtra("like_name", t.name))
    }

    // ================================================================ Download

    /**
     * After Emby answers: the download extension's own item
     * for the page's thing says whether it is downloaded, on its way, or neither (⬇). One the extension has no item for still gets ⬇;
     * the panel then says why. A film your library has gets ↻ (replace your copy); an episode your library has gets no Download at all.
     */
    private fun decideDownload() {
        val b = downloadButton ?: return
        if (!Downloads.enabled(dlKind) || sent) return
        val inLibrary = counts.containsKey(EMBY)
        if (mode == Mode.EPISODE && inLibrary) return
        if (dlKind == "movie" && inLibrary) {
            redownload = true
            b.visibility = View.GONE
            replaceButton?.visibility = View.VISIBLE
            paintPlay()
            return
        }
        val video = videoId
        val film = target.id
        lifecycleScope.launch {
            val found = try { dlIds()?.let { Downloads.item(dlKind, it) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (err: Exception) { LogFile.failed("TitleActivity.decideDownload", err); null } // why: no answer leaves this part out; the screen shows what it has
            // another episode or film was chosen meanwhile
            if (videoId != video || target.id != film) return@launch
            if (found == null) { b.visibility = View.VISIBLE; return@launch }
            dlFound = found
            dlKeys = listOf(found.id)
            // already downloading (from this TV or anywhere else): show how it's going instead of the button,
            // so a second copy is never started by mistake. Only this title is asked about.
            val p = try { Downloads.progress(dlKeys, found) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (err: Exception) { LogFile.failed("TitleActivity.decideDownload", err); null } // why: no answer leaves this part out; the screen shows what it has
            val line = p?.line
            when {
                p != null && line != null && !p.done -> { sent = true; b.visibility = View.GONE; note(line); bar(p.pct); follow() }
                p?.done == true || found.hasFile -> {
                    if (dlKind == "movie") {
                        // the extension has a file Emby hasn't picked up yet: it's a copy you have, so ↻ replaces it
                        redownload = true
                        b.visibility = View.GONE
                        replaceButton?.visibility = View.VISIBLE
                        paintPlay()
                        awaitEmby()
                    } else if (!counts.containsKey(EMBY)) { b.visibility = View.GONE; note("✓ In $dlDestination") }
                }
                else -> b.visibility = View.VISIBLE
            }
        }
    }

    /** Your library's copy: a film's or an episode's by IMDb id, a sports replay's once its extension says it has the file */
    private suspend fun librarySources(t: Item, id: String): List<Source> =
        if (sport) Downloads.librarySources(t, sportIso()) else Emby.sources(t, id)

    private fun askRedownload() {
        if (downloading) { enterDownload(); return }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Replace your copy?")
            .setMessage("Pick a release in the list. Only when you choose one does Marquee delete the copy you have and download the new one in its place.")
            .setPositiveButton("Pick a release") { _, _ -> enterDownload() }
            .setNegativeButton("Keep my copy", null)
            .show()
    }

    /** While a download sent from here runs, the line under the plot follows it through the server's queue */
    private fun follow() {
        followJob?.cancel()
        val keys = dlKeys.takeIf { it.isNotEmpty() } ?: return
        val found = dlFound
        followJob = lifecycleScope.launch {
            // the server says when the queue changes; a look every 10 s keeps the percent moving
            val poke = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val events = MarqueeServer.events(this) { if (it == "download" || it == "connected") poke.trySend(Unit) }
            try {
                var gone = 0
                while (true) {
                    if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) { kotlinx.coroutines.delay(5_000); continue }
                    val p = try { Downloads.progress(keys, found) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (err: Exception) { LogFile.failed("TitleActivity.follow", err); null } // why: no answer leaves this part out; the screen shows what it has
                    when {
                        p == null -> {}
                        // the extension has the file: its copy joins the sources once Jellyfin lists it
                        p.done -> { cancelButton?.visibility = View.GONE; bar(-1); awaitEmby(); return@launch }
                        p.line != null -> { gone = 0; cancelButton?.visibility = View.VISIBLE; replaceButton?.visibility = View.GONE; note(p.line.orEmpty()); bar(p.pct) }
                        // left the queue without a file (cancelled or failed): Download comes back
                        ++gone > 2 -> { cancelButton?.visibility = View.GONE; bar(-1); sent = false; note(""); downloadButton?.visibility = View.VISIBLE; return@launch }
                    }
                    kotlinx.coroutines.withTimeoutOrNull(10_000) { poke.receive() }
                }
            } finally { events.cancel() }
        }
    }

    /**
     * The extension has the file: Marquee looks again until Emby lists it, then the sources reload with your copy.
     * Emby's push ("the library changed") makes it look at once; it also looks every 20 s, for 15 minutes.
     */
    private fun awaitEmby() {
        if (!Emby.signedIn) { note("✓ Downloaded · $dlDestination"); return }
        val t = target
        val id = videoId
        note("✓ Downloaded · waiting for ${Emby.serverName} to add it")
        embyJob?.cancel()
        embyJob = lifecycleScope.launch {
            val poke = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val socket = Emby.watchLibrary { poke.trySend(Unit) }
            try {
                val until = System.currentTimeMillis() + 15 * 60_000
                while (System.currentTimeMillis() < until) {
                    val got = try { librarySources(t, id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (err: Exception) { LogFile.failed("TitleActivity.awaitEmby", err); emptyList() } // why: no answer leaves this part out; the screen shows what it has
                    if (got.isNotEmpty()) {
                        SourceCache.drop("emby|${t.type}|$id")
                        // the download card goes as the library copy comes in, in its place at the top: one card, never two
                        bar(-1); note("")
                        loadSources()
                        return@launch
                    }
                    kotlinx.coroutines.withTimeoutOrNull(20_000) { poke.receive() }
                }
                note("✓ Downloaded · ${Emby.serverName} hasn't added it yet")
            } finally { socket?.close() }
        }
    }

    private fun askCancel() {
        if (dlKeys.isEmpty()) return
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Stop this download?")
            .setMessage("Your Marquee server stops it and takes it out of the download queue. You can then download another one.")
            .setPositiveButton("Cancel download") { _, _ ->
                lifecycleScope.launch {
                    try { Downloads.cancelFor(dlKeys, dlFound) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                        Toast.makeText(this@TitleActivity, "Couldn't cancel it (${e.message})", Toast.LENGTH_LONG).show(); return@launch
                    }
                    followJob?.cancel()
                    sent = false
                    cancelButton?.visibility = View.GONE
                    note(""); bar(-1)
                    downloadButton?.apply { visibility = View.VISIBLE; requestFocus() }
                }
            }
            .setNegativeButton("Keep it", null)
            .show()
    }

    private fun bar(pct: Int) {
        if (mode == Mode.COLLECTION) { dlPct = pct; paintLib(); return }
        fetchPct = pct; paintFetch() }

    /** A line under the plot only while a download runs */
    private fun note(text: String) {
        if (mode == Mode.COLLECTION) { dlLine = text; paintLib(); return }
        fetchNote = text; paintFetch() }

    /**
     * A download is a card in Sources, after WILL PLAY and your library copies. Once the library has the file its source takes the top, and this card goes: one card, never two.
     */
    private fun paintFetch() {
        val f = if (fetchNote.isEmpty() && fetchPct < 0) null else SourcesAdapter.Fetch(dlName, fetchNote, fetchPct)
        if (f == adapter.fetch) return
        adapter.fetch = f
        adapter.show()
    }

    /**
     * ⬇: the panel lists what can be downloaded, best first, with the same cards and filter. The add-on's
     * own streams the extension can fetch are there at once; the extension's own releases join them when they answer.
     */
    private fun enterDownload() {
        if (downloading) { toRight(); return }
        downloading = true
        givenWay = false
        showAll = false
        forgetSources()
        // only a film's add-on streams can be handed to an extension that takes streams; a replay's or an episode's are its own extension's releases only
        val pushed = if (dlKind != "movie") emptyList() else sources.mapNotNull { fromStream(it) }
        val have = releases.map { it.key }.toSet()
        releases.addAll(pushed.filter { it.key !in have })
        countReleases()
        if (!indexersDone) { searching = true; releaseStatus = releaseLine() }
        render()
        sourcesList.scrollToPosition(0)
        if (releases.isNotEmpty()) toRight()
        if (indexersDone) return
        releaseJob?.cancel()
        releaseJob = lifecycleScope.launch {
            var why: String? = null
            try {
                val got = extensionReleases()
                val keys = releases.map { it.key }.toSet()
                releases.addAll(got.filter { it.key !in keys })
                indexersDone = true
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { why = e.message ?: "no answer" }
            searching = false
            countReleases()
            releaseStatus = releaseLine(why)
            if (!downloading) return@launch
            render()
            if (releases.isNotEmpty() && currentFocus.let { it == null || it === downloadButton }) toRight()
        }
    }

    private fun countReleases() {
        val sorted = releases.sortedByDescending { it.score }
        releases.clear(); releases.addAll(sorted)
        releaseCounts.clear()
        for (s in releases) releaseCounts.merge(short(s.addon.name), 1, Int::plus)
    }

    /** "6 from add-ons · searching…", "6 from add-ons · 14 from Extension · best first" */
    private fun releaseLine(failed: String? = null): String {
        val pushed = releases.count { it.json.has("send") }
        val listed = releases.size - pushed
        val parts = mutableListOf<String>()
        if (pushed > 0) parts += "$pushed from add-ons"
        parts += when {
            searching -> "searching $dlName…"
            failed != null -> failed
            listed > 0 -> "$listed from $dlName"
            else -> "$dlName has no releases for this $dlNoun yet"
        }
        if (!searching && releases.isNotEmpty()) parts += "best first"
        // where it lands
        parts += "Saves to $dlDestination"
        return parts.joinToString("  ·  ")
    }

    /** An add-on's stream as a release an extension that takes streams can fetch at once: the card stays the add-on's, so it ranks, filters and reads as on the play list */
    private fun fromStream(s: Source): Source? {
        if (s.local || !Downloads.canSend || Downloads.keyOf(s) == null) return null
        return Source(s.addon, JSONObject(s.json.toString()).put("send", true))
    }

    /** The extension's item for this page (found once, kept); throws when it has none */
    private suspend fun dlItem(): Downloads.Found = movieLock.withLock {
        dlFound?.let { return@withLock it }
        val ids = dlIds() ?: throw ApiError("$dlName doesn't have this $dlNoun yet")
        val f = Downloads.item(dlKind, ids) ?: throw ApiError(if (sport) "$dlName has no event for this replay yet" else "$dlName doesn't have this $dlNoun yet")
        dlFound = f
        if (dlKeys.isEmpty()) dlKeys = listOf(f.id)
        f
    }

    /** The extension's releases, through the server */
    private suspend fun extensionReleases(): List<Source> = Downloads.releases(dlItem())

    private fun waiting() {
        val wait = downloading && searching
        val empty = adapter.items.isEmpty()
        waitBox?.visibility = if (wait && empty) View.VISIBLE else View.GONE
        waitBar?.visibility = if ((wait && !empty) || (autoplay && !downloading)) View.VISIBLE else View.GONE
    }

    /** Starting: a spinner on the episode's picture, the moving bar over the sources and "Starting…" for their heading, until the player opens */
    private fun paintStarting() {
        if (!::heading.isInitialized) return
        rows.starting(if (autoplay) videoId else "")
        paintHeading()
    }

    /** Back (or ◀): the play sources come back */
    private fun leaveDownload() {
        if (!downloading) return
        downloading = false
        releaseJob?.cancel()
        searching = false
        givenWay = false
        showAll = false
        forgetSources()
        render()
        sourcesList.scrollToPosition(0)
        (downloadButton?.takeIf { it.isShown } ?: replaceButton?.takeIf { it.isShown } ?: playButton).requestFocus()
    }

    private fun send(s: Source) {
        val what = listOf(s.resLabel, s.pictureLabel, s.audio).filter { it.isNotEmpty() && it != "SDR" }.joinToString(" ")
        val facts = listOf(what, s.size).filter { it.isNotEmpty() }.joinToString(" · ")
        val eta = Downloads.estimate(s.sizeBytes)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(if (redownload) "Replace your copy with this?" else "Download this?")
            .setMessage(facts + "\n" + listOf(eta, "lands in $dlDestination when done").filter { it.isNotEmpty() }.joinToString(" · ") +
                if (redownload) "\nYour current copy is deleted first." else "")
            .setPositiveButton(if (redownload) "Replace" else "Download") { _, _ -> sendNow(s) }
            .setNegativeButton("Back", null)
            .show()
    }

    /** Sends the release picked: a release goes to its extension, an add-on's stream to the extension that takes streams */
    private fun sendNow(s: Source) {
        Toast.makeText(this, "Sending to your Marquee server…", Toast.LENGTH_SHORT).show()
        val film = target.id
        lifecycleScope.launch {
            val streamKey = if (s.json.has("send")) Downloads.keyOf(s) else null
            val to = try {
                if (streamKey != null) Downloads.send(film, s.json)
                else {
                    // a release picked before the extension answered: its item is there once it has
                    if (dlFound == null) releaseJob?.join()
                    val f = dlItem()
                    // a copy the extension still has goes first, so the release picked here always imports
                    if (redownload) Downloads.remove(f, files = true)
                    Downloads.grab(f, s)
                    f.extension.name
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Toast.makeText(this@TitleActivity, "Couldn't send it (${e.message})", Toast.LENGTH_LONG).show()
                return@launch
            }
            if (target.id != film) {
                // a collection: another film was chosen while it sent; it's sent all the same
                filmLib[film] = "dl"; paintFilms()
                return@launch
            }
            sent = true
            redownload = false
            dlKeys = listOfNotNull(dlFound?.id, streamKey)
            Toast.makeText(this@TitleActivity, "Sent to $to. $dlDestination when it lands.", Toast.LENGTH_LONG).show()
            note("Sent to $to · waiting for it to start")
            follow()
            leaveDownload()
            downloadButton?.visibility = View.GONE
            replaceButton?.visibility = View.GONE
            playButton.requestFocus()
        }
    }

    /** Watched marks changed elsewhere: the page's ticks again */
    private fun paintMarks() {
        if (mode == Mode.SHOW && episodes.isNotEmpty()) showSeason(season, full = true)
        if (mode == Mode.COLLECTION && films.isNotEmpty()) paintFilms()
    }

    override fun onResume() {
        super.onResume()
        if (!::playButton.isInitialized || asOverlay) return
        // back from the player: sources found dead meanwhile say so on their cards, and move to the end
        if (sources.isNotEmpty() && !downloading) render()
        updateListButton()
        if (mode == Mode.COLLECTION) updatePinButton()
        paintPlay()
        // Trakt's watch state may have changed meanwhile (the other TV): read it, then repaint once more
        lifecycleScope.launch { if (WatchState.refresh()) paintMarks() }
        lifecycleScope.launch { if (AccountWatched.read()) paintMarks() }
        // back from the player: the rows' progress and ticks, rebuilt only around the episode played (the page is kept)
        when (mode) {
            Mode.SHOW -> if (episodes.isNotEmpty()) showSeason(season)
            Mode.COLLECTION -> if (films.isNotEmpty()) paintFilms()
            else -> paintMeta(showMeta?.optJSONArray("videos").objects().firstOrNull { it.optString("id") == videoId })
        }
    }

    companion object {
        /** The "season" the Trailers chip stands for */
        private const val TRAILERS = -1
        /** A skin's tabs after the seasons (TitleLook.tabs), and their rows' ids */
        private const val LIKE = -2
        private const val CAST = -3
        private const val LIKE_ID = "like:"
        /** Matinee: the first tab (a show's episodes, a film's sources), and its sizes in dp */
        private const val EPISODES = 0
        private const val BLOCK = 100
        private const val HERO_W = 480
        private const val FILM_SOURCES_W = 600
        /** The room between a film's source cards and the open filter sheet */
        private const val SHEET_GAP = 14
        private const val HERO_TOP = 64
        private const val YOUR_W = 280
        private const val YOUR_END = 56
        private const val TAB_BAR_H = 72
        private const val SEASONS_W = 230
        /** How far the drawer slides left to light the sources: the seasons keep a sliver */
        private const val FILMS_FAILED = "Couldn't load this collection's films"
        const val SLIDE = SEASONS_W - 48
        /** How much of a collection's sources shows at the right edge before ▶ slides them in */
        private const val COLL_PEEK = 260
        private const val GHOST = 0.35f
        private const val MUTED_LIST = 0.45f
        private const val DRAWER_ALPHA = 245
        private const val CAST_ID = "cast:"
        /** The parts Tmdb.about gives the people behind a title, in the order the Cast tab lists them */
        private val CREW_PARTS = listOf("Created by", "Directed by", "Written by", "Produced by", "Music by", "Cinematography by")
        /** Rows built at once on each side of the one you're on; a season up to 4x this is built whole */
        private const val NEAR = 10
        private val DAY = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy")
        private const val GAP = 10
        private const val LOGO_W = 300
        private const val LOGO_H = 52
        /** A film's logo in a skin without the banner box: room above it, where the banner was */
        private const val MOVIE_HERO_TOP = 36
        /** The movie page's cast row: a face, and a cell wide enough for most names */
        private const val CAST_FACE = 48
        private const val CAST_W = 78
        private const val CAST_H = 88
        private const val PROGRESS_W = 120
        /** A collection: the chosen film's buttons, and about half its card's height (for centring) */
        private const val FILM_ICON = 28
        private const val CHOSEN_HALF = 100
        /** Room between a collection's head and its films: open (under the description), folded (under the line) */
        private const val HEAD_GAP_OPEN = 12
        private const val HEAD_GAP_SHUT = 4
        /** How long the collection head takes to fold or open, and the list to glide to the chosen film */
        private const val FOLD_MS = 280L
        private val EMBY get() = Emby.serverName
        private const val YOUR_COPY = "Your copy"
        // the filter's chips; every source lands on one chip per group, or none (then a group with ticks hides it)
        private val EDITIONS = listOf("Theatrical", "Extended", "Director's Cut", "IMAX", "Other")
        private val ORIGINS = listOf("Remux", "Blu-ray", "WEB-DL", "WEBRip", "HDTV")
        private val RES = listOf("4K", "1080p", "720p")
        private val PIC = listOf("Dolby Vision", "HDR", "SDR")
        private val SND = listOf("Atmos", "TrueHD", "DD+", "DD", "DTS", "Other")

        /** A plain release (no cut in its name) is the theatrical cut */
        fun editionChip(s: Source): String = when {
            s.edition == "EXTENDED" -> "Extended"
            s.edition == "DIRECTOR'S CUT" -> "Director's Cut"
            s.imax -> "IMAX"
            s.edition == "" || s.edition == "THEATRICAL" -> "Theatrical"
            else -> "Other"
        }
        fun originChip(s: Source): String? = when (s.kind) {
            "Remux" -> "Remux"; "BluRay" -> "Blu-ray"; "HDTV" -> "HDTV"
            "WEB" -> if (s.webRip) "WEBRip" else "WEB-DL"
            else -> null
        }
        fun resChip(s: Source): String? = when { s.res >= 2160 -> "4K"; s.res >= 1080 -> "1080p"; s.res >= 720 -> "720p"; else -> null }
        fun picChip(s: Source): String = when { s.pictureLabel == "DV" -> "Dolby Vision"; s.pictureLabel == "SDR" -> "SDR"; else -> "HDR" }
        fun soundChip(s: Source): String = when {
            s.atmos -> "Atmos"
            s.audio == "TrueHD" -> "TrueHD"
            s.audio == "DD+" -> "DD+"
            s.audio == "DD" -> "DD"
            s.audio.startsWith("DTS") -> "DTS"
            else -> "Other"
        }

        /** An add-on's own name: "Name", not "Name | host" */
        fun short(name: String) = name.substringBefore(" | ").trim()

        /** Cinemeta's running time ("136 min", "2h 16min", "50") in minutes */
        fun runtimeMinutes(r: String): Int {
            val h = Regex("""(\d+)\s*h""").find(r)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val m = Regex("""(\d+)\s*m""").find(r)?.groupValues?.get(1)?.toIntOrNull()
                ?: if (h == 0) Regex("""^\s*(\d+)\s*$""").find(r)?.groupValues?.get(1)?.toIntOrNull() ?: 0 else 0
            return (h * 60 + m).takeIf { it in 1..6000 } ?: 0
        }

        /** "2h 46m", "50m", "18h 2m" */
        fun runtimeText(min: Int) = when {
            min <= 0 -> ""
            min < 60 -> "${min}m"
            else -> "${min / 60}h ${min % 60}m"
        }

        /** "22:14" or "1:02:14" */
        fun clock(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
