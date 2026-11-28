package com.notdxbi.dxbi.tv.marquee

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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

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
class TitleActivity : PageActivity() {
    private enum class Mode { MOVIE, SHOW, EPISODE, COLLECTION }
    private lateinit var mode: Mode
    /** The page's title: the film, the show (also on an episode page), or the collection */
    private lateinit var item: Item
    /** What Play plays: the film, the show, or the collection's focused film */
    private lateinit var target: Item
    private var videoId = ""
    private var episodeLabel = ""
    private var autoplay = false

    override val area get() = when (mode) { Mode.SHOW, Mode.EPISODE -> HomeActivity.SHOWS; Mode.COLLECTION -> HomeActivity.COLLECTIONS; Mode.MOVIE -> HomeActivity.MOVIES }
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
    /** The filter: one choice per group; Settings > Sources sets where it starts */
    private var res = when (Prefs.defaultRes) { "4K" -> 1; "1080p" -> 2; else -> 0 }
    private var pic = if ("DV" in Prefs.defaultMust) 1 else 0
    private var snd = if ("Atmos" in Prefs.defaultMust) 1 else 0
    /** null: every add-on; YOUR_COPY: Emby; else an add-on's short name */
    private var from: String? = null
    /** Download only: 0 any, 1 feednet, 2 swarm (cached or not: the bolt already says instant) */
    private var kind = 0
    /** true once you change the filter here; until then the default filter gives way when it would hide every source */
    private var filtersTouched = false

    // ---- the list (a show's episodes, a collection's films) ----
    private var episodes: List<JSONObject> = emptyList()
    private var seasons: List<Int> = emptyList()
    private var season = 1
    private var films: List<Collections.Film> = emptyList()
    private val filmMinutes = HashMap<String, Int>()
    private var rowFocus: Job? = null
    private var showMeta: JSONObject? = null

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
    private lateinit var pills: PillRow
    private lateinit var rowsList: RecyclerView
    private val rows = TitleRows(onFocus = ::rowFocused, onPick = ::rowPicked, onHold = ::rowHeld)
    private lateinit var panel: LinearLayout
    private lateinit var heading: TextView
    private lateinit var headNote: TextView
    private lateinit var summary: TextView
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
    private var restartButton: IconPill? = null
    private var upButton: IconPill? = null
    private var downButton: IconPill? = null
    /** The movie page's bottom line: In Jellyfin (or the download's state) and which source Play uses */
    private var libLine: LinearLayout? = null
    private var libText: TextView? = null
    private var libPlays: TextView? = null
    private lateinit var downloadNote: TextView
    private lateinit var downloadBar: android.widget.ProgressBar
    private var trailerYt: String? = null
    // the zones (nav-spec.md): the left column (icons, season pills, the list) beside the panel (filter pill over the sources)
    private lateinit var iconsZone: Zone
    private var pillsZone: Zone? = null
    private var listZone: Zone? = null
    private lateinit var filterZone: Zone
    private lateinit var sourcesZone: Zone

    // ---- Download (a film not in Emby): the panel lists movielib's releases, and OK sends one ----
    private var downloading = false
    private val releases = mutableListOf<Source>()
    private val releaseCounts = LinkedHashMap<String, Int>()
    private var releaseStatus = ""
    private var releaseJob: Job? = null
    private var searching = false
    private var indexersDone = false
    private val movieLock = kotlinx.coroutines.sync.Mutex()
    private var movielibId = 0
    private var movielibTmdb = 0
    /** The server looked and movielib didn't have the film: listing its releases adds it, so leaving takes it back */
    private var movielibAbsent = false
    private var addedHere = false
    private var sent = false
    /** The film is in the library already: the release picked in Download replaces that copy */
    private var redownload = false
    private var followJob: Job? = null
    private var embyJob: Job? = null

    private val adapter: SourcesAdapter = SourcesAdapter({ if (downloading) send(it) else play(it) }) {
        // "More": the other sources join the list below, and the remote moves onto the first of them
        val at = adapter.items.size
        showAll = true
        render()
        sourcesList.post { sourcesList.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val x = intent
        item = Item(x.getStringExtra("id").orEmpty(), x.getStringExtra("type").orEmpty(), x.getStringExtra("name").orEmpty(),
            x.getStringExtra("poster").orEmpty(), x.getStringExtra("background").orEmpty(), x.getStringExtra("description").orEmpty(),
            x.getStringExtra("year").orEmpty(), videoId = x.getStringExtra("videoId").orEmpty())
        // only a fresh page plays by itself: one rebuilt behind the player (the TV switching to the film's
        // frame rate or HDR, or Android reclaiming memory) would start the film again over the one playing,
        // so Back from the player looked like a restart (Bikram, 2026-11-28)
        autoplay = savedInstanceState == null && x.getBooleanExtra("autoplay", false)
        mode = when {
            item.type == Collections.TYPE -> Mode.COLLECTION
            item.type == "series" && x.getBooleanExtra("episodePage", false) && item.videoId.isNotEmpty() -> Mode.EPISODE
            item.type == "series" -> Mode.SHOW
            else -> Mode.MOVIE
        }
        target = item
        build()
        name.text = shownName()
        backdrop.load(backdropFor(item))
        if (mode == Mode.MOVIE) poster.load(backdropFor(item)) else item.poster.takeIf { it.startsWith("http") }?.let { poster.load(it) }
        loadLogo(item.id)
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
            val m = Session.meta(item.type, item.id)
            if (m != null) fill(m) else if (mode == Mode.SHOW && videoId.isEmpty()) headNote.text = "Couldn't load the episodes"
        }
    }

    // ================================================================ the layout

    private fun build() {
        val page = FrameLayout(this)
        backdrop = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        page.addView(backdrop, match())
        page.addView(View(this).apply { background = fade(GradientDrawable.Orientation.LEFT_RIGHT, Ui.TITLE_FADE, Ui.TITLE_FADE_AT) }, match())
        page.addView(View(this).apply { background = fade(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Ui.TITLE_FADE_BOTTOM, android.graphics.Color.TRANSPARENT), floatArrayOf(0f, 0.4f)) }, match())

        left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        left.addView(if (mode == Mode.MOVIE) movieTop() else header())
        when (mode) {
            Mode.MOVIE -> {
                // mock 2026-11-28: banner and meta line, then the story and the people, then the buttons, then the library line
                plot = label("", 13f, Ui.DESC, lines = 4).apply { setLineSpacing(0f, 1.42f) }
                left.addView(plot, column(top = 8))
                facts = label("", 12f, Ui.MUTED, lines = 2).apply { setLineSpacing(0f, 1.45f) }
                left.addView(facts, column(top = 8))
                icons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
                fillIcons()
                left.addView(icons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
                left.addView(libraryLine(), column(top = 12))
            }
            Mode.EPISODE -> {
                plot = label("", 13f, Ui.DESC, lines = 4).apply { setLineSpacing(0f, 1.45f) }
                left.addView(plot, column(top = GAP))
                facts = label("", 12f, Ui.MUTED, lines = 2).apply { setLineSpacing(0f, 1.45f) }
                left.addView(facts, column(top = GAP))
                downloadNote = label("", 12f, Ui.MUTED).apply { visibility = View.GONE }
                left.addView(downloadNote, column(top = GAP))
                downloadBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
                    visibility = View.GONE
                }
                left.addView(downloadBar, LinearLayout.LayoutParams(dp(280), dp(4)).apply { topMargin = dp(6) })
            }
            Mode.SHOW, Mode.COLLECTION -> {
                if (mode == Mode.SHOW) {
                    pills = PillRow(this) { i -> seasons.getOrNull(i)?.let { if (it != season) showSeason(it) } }
                    left.addView(pills.view, column(top = GAP - 4))
                }
                rowsList = scrollList(this).apply {
                    layoutManager = KeylineLayout(context)
                    adapter = rows
                    itemAnimator = null
                }
                left.addView(rowsList, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(if (mode == Mode.SHOW) GAP - 4 else GAP) })
            }
        }
        page.addView(left, FrameLayout.LayoutParams(dp(if (mode == Mode.MOVIE) Ui.TITLE_LEFT_W_MOVIE else Ui.TITLE_LEFT_W), FrameLayout.LayoutParams.MATCH_PARENT).apply {
            marginStart = dp(Ui.EDGE); topMargin = dp(Ui.TITLE_TOP); bottomMargin = dp(Ui.TITLE_BOTTOM)
        })

        panel = sourcesPanel()
        page.addView(panel, panelPlace(beside = false))
        setFrame(page)
        sheet = Sheet(this, "Filter sources")
        addSheet(sheet)
        buildSheet()
        declareZones()
        playButton.takeIf { it.visibility == View.VISIBLE }?.requestFocus()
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

    /** The movie page's last line: "In Jellyfin · 4K DV · Atmos · 61.2 GB" or the download's state, and "Plays: …" at the right */
    private fun libraryLine(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(Ui.FILL, 6, this@TitleActivity); setPadding(dp(10), dp(6), dp(10), dp(6)); visibility = View.GONE }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        libText = label("", 11f, Ui.MUTED)
        row.addView(libText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        libPlays = label("", 11f, Ui.MUTED)
        row.addView(libPlays, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        box.addView(row)
        downloadNote = label("", 11f, Ui.MUTED).apply { visibility = View.GONE }
        box.addView(downloadNote, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        downloadBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
            visibility = View.GONE
        }
        box.addView(downloadBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(4) })
        libLine = box
        return box
    }

    /** Fills the library line from the sources: your copy, the download's state, and what Play will use */
    private fun paintLibrary() {
        val box = libLine ?: return
        val mine = sources.firstOrNull { it.local }
        libText?.text = if (mine == null) "" else SpannableStringBuilder().apply {
            append("In $EMBY"); setSpan(ForegroundColorSpan(Ui.GO), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("   " + listOf(listOf(mine.resLabel, mine.pictureLabel.takeIf { it != "SDR" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" "), mine.soundLabel, mine.size)
                .filter { it.isNotEmpty() }.joinToString(" · "))
        }
        val best = pick()
        libPlays?.text = if (best == null || best.local) "" else "Plays: ${best.addon.name.uppercase()} ${best.resLabel}"
        box.visibility = if (libText?.text.isNullOrEmpty() && libPlays?.text.isNullOrEmpty() && downloadNote.visibility != View.VISIBLE) View.GONE else View.VISIBLE
    }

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
        row.addView(poster, LinearLayout.LayoutParams(dp(Ui.TITLE_POSTER_W), dp(Ui.TITLE_POSTER_H)))
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        // the logo art, or the name in its place at its size
        val slot = FrameLayout(this)
        val slotH = if (mode == Mode.EPISODE) LOGO_H_SMALL else LOGO_H
        name = label("", if (mode == Mode.EPISODE) 22f else 28f, bold = true, lines = 1).apply {
            if (mode != Mode.EPISODE) { letterSpacing = 0.14f; isAllCaps = true }
        }
        slot.addView(name, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START; visibility = View.INVISIBLE }
        slot.addView(logo, FrameLayout.LayoutParams(dp(LOGO_W), dp(slotH), Gravity.BOTTOM or Gravity.START))
        info.addView(slot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(slotH)))
        kicker = label("", 12f, Ui.PEACH, bold = true).apply { letterSpacing = 0.08f; visibility = if (mode == Mode.EPISODE) View.VISIBLE else View.GONE }
        info.addView(kicker, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        epTitle = label("", 20f, bold = true).apply { visibility = if (mode == Mode.EPISODE) View.VISIBLE else View.GONE }
        info.addView(epTitle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) })
        meta = MetaLine(this)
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
        // a show: two lines of its description
        sdesc = label("", 11f, Ui.SDESC, lines = 2).apply { setLineSpacing(0f, 1.35f); visibility = if (mode == Mode.SHOW) View.VISIBLE else View.GONE }
        info.addView(sdesc, LinearLayout.LayoutParams(dp(SDESC_W), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5) })
        icons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        fillIcons()
        info.addView(icons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14) })
        return row
    }

    private fun icon(res: Int, name: String) = iconButton(res, name, sizeDp = Ui.TITLE_ICON, nameSp = 11f)

    /** The round icons, 8 dp apart: what each page has (the mock-up's lists) */
    private fun fillIcons() {
        val list = mutableListOf<IconPill>()
        playButton = icon(R.drawable.ic_mq_play, "Play").apply { setOnClickListener { pick()?.let { play(it) } } }
        if (mode == Mode.MOVIE || mode == Mode.EPISODE) list += playButton else playButton.visibility = View.GONE
        // mock 2026-11-28: Resume, restart, +, thumbs up, thumbs down, Trailer, More like this, Download
        if (mode == Mode.MOVIE) list += icon(R.drawable.ic_mq_replace, "Play from the start").apply {
            visibility = View.GONE
            setOnClickListener { pick()?.let { startOver = true; play(it) } }
            restartButton = this
        }
        if (mode != Mode.EPISODE) list += icon(R.drawable.ic_mq_add, "My List").apply { setOnClickListener { toggleList() }; listButton = this }
        if (mode == Mode.MOVIE || mode == Mode.SHOW) {
            list += icon(R.drawable.ic_mq_thumb_up, "Thumbs up").apply { setOnClickListener { toggleThumb("up") }; upButton = this }
            list += icon(R.drawable.ic_mq_thumb_down, "Thumbs down").apply { setOnClickListener { toggleThumb("down") }; downButton = this }
        }
        if (mode == Mode.MOVIE || mode == Mode.SHOW) list += icon(R.drawable.ic_mq_trailer, "Trailer").apply {
            visibility = View.GONE
            setOnClickListener { trailerYt?.let { Play.trailer(this@TitleActivity, it, item.name) } }
            trailerButton = this
        }
        if (mode != Mode.EPISODE && Tmdb.enabled) list += icon(R.drawable.ic_mq_discover, "More like this").apply { setOnClickListener { moreLikeThis() } }
        if (mode == Mode.MOVIE) {
            list += icon(R.drawable.ic_mq_download, "Download").apply { visibility = View.GONE; setOnClickListener { enterDownload() }; downloadButton = this }
            list += icon(R.drawable.ic_mq_close, "Cancel download").apply { visibility = View.GONE; setOnClickListener { askCancel() }; cancelButton = this }
            list += icon(R.drawable.ic_mq_replace, "Replace your copy").apply { visibility = View.GONE; setOnClickListener { askRedownload() }; replaceButton = this }
        }
        // an episode: no showlib yet, so Download is there, dimmed, with SOON; OK does nothing (Bikram, 2026-11-27)
        if (mode == Mode.EPISODE) list += icon(R.drawable.ic_mq_download, "Download").apply { alpha = 0.45f; soon = true }
        list.forEachIndexed { i, b ->
            icons.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(Ui.TITLE_ICON)).apply { if (i > 0) marginStart = dp(8) })
        }
        updateListButton()
        paintThumbs()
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
        val words = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = true }
        heading = label("Sources", 18f, bold = true)
        words.addView(heading)
        headNote = label("", 11f, Ui.MUTED)
        words.addView(headNote, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        head.addView(words, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        summary = pill(listOf("All", "Any quality"), arrow = false, sizeSp = 10f, quiet = true).apply { setOnClickListener { openSheet(sheet) } }
        head.addView(summary)
        p.addView(head)
        p.addView(sourcesViewport(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        return p
    }

    /** 420 dp at the right; beside an open sheet, 400 dp with its right edge 10 dp off the sheet */
    private fun panelPlace(beside: Boolean) = FrameLayout.LayoutParams(dp(if (beside) Ui.PANEL_W_BESIDE else if (mode == Mode.MOVIE) Ui.PANEL_W_MOVIE else Ui.PANEL_W), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END).apply {
        topMargin = dp(Ui.PANEL_MARGIN); bottomMargin = dp(Ui.PANEL_MARGIN)
        marginEnd = dp(if (beside) Ui.SHEET_W + 10 else Ui.PANEL_MARGIN)
    }

    /** The cards in their own box: they stay inside it and fade out at its edges */
    private fun sourcesViewport(): View {
        val list = scrollList(this).apply {
            layoutManager = KeylineLayout(context)
            adapter = this@TitleActivity.adapter
            sourcesList = this
            itemAnimator = null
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
                indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.PEACH)
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(label("Searching your indexers…", 15f, Ui.TEXT).apply { gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(4)) })
            addView(label("Each one is asked live, so this can take a minute", 12f, Ui.MUTED).apply { gravity = Gravity.CENTER })
        }
        viewport.addView(waitBox, match())
        // ...and once swarms are listed, a thin moving bar along the top while the indexers are still out
        waitBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.PEACH)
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
        // Download: how the release arrives comes first, then the same groups as Sources
        if (downloading) sheet.group("Type", KINDS, { it == kind }) { kind = it; refilter() }
        sheet.group("Resolution", RES, { it == res }) { res = it; refilter() }
        sheet.group("Picture", PIC, { it == pic }) { pic = it; refilter() }
        sheet.group("Sound", SND, { it == snd }) { snd = it; refilter() }
        val froms = fromOptions()
        sheet.group("From", froms.map { it ?: "All" }, { froms[it] == from }) { from = froms[it]; refilter() }
    }

    /** A filter chip picked: the list starts again at its best (its top), not where the last list was scrolled */
    private fun refilter() {
        filtersTouched = true
        forgetSources()
        render()
        sourcesList.scrollToPosition(0)
    }

    /** All, Your copy (when Emby has it), then each add-on that answered, in the user's add-on order (in Download: where the releases come from) */
    private fun fromOptions(): List<String?> {
        // add-ons in the user's own order, never in the order they happened to answer
        val names = if (downloading) releaseCounts.keys.toList()
            else Session.addons.map { it.name }.filter { counts.containsKey(it) }.map { short(it) }.distinct()
        return listOf<String?>(null) + (if (!downloading && counts.containsKey(EMBY)) listOf(YOUR_COPY) else emptyList()) + names
    }


    /** The sheet open: the panel moves beside it and turns almost solid; the left column dims */
    override fun onSheet(open: Boolean) {
        panel.layoutParams = panelPlace(beside = open)
        panel.background = round(if (open) Ui.SHEET_PANEL else Ui.PANEL, 10, this)
        left.alpha = if (open) 0.45f else 1f
        if (open) buildSheet()
        paintHeading()
    }

    private fun on() = res != 0 || pic != 0 || snd != 0 || from != null || (downloading && kind != 0)

    private fun matches(s: Source): Boolean {
        val r = when (res) { 1 -> s.res >= 2160; 2 -> s.res in 1080..2159; 3 -> s.res in 720..1079; else -> true }
        val p = when (pic) { 1 -> s.pictureLabel == "DV"; 2 -> s.pictureLabel.startsWith("HDR"); 3 -> s.pictureLabel == "SDR"; else -> true }
        val a = when (snd) { 1 -> s.atmos; 2 -> s.surround; 3 -> !s.audio.startsWith("DTS"); else -> true }
        val f = when (from) { null -> true; YOUR_COPY -> s.local; else -> short(s.addon.name) == from && !s.local }
        val k = !downloading || kind == 0 || (kind == 1) == (movielib.kind(s) == movielib.Kind.feednet)
        return r && p && a && f && k
    }

    // ================================================================ the keys

    /**
     * The page's zones, declared once: ▶ from anywhere on the left lands where the remote last was on
     * the right (the filter pill or a source), ◀ from the panel where it last was on the left; ◀ from the
     * left column opens the menu; ▶ at the panel's edge opens the filters. In Download, ◀ leaves it.
     */
    private fun declareZones() {
        val toRight = Exit.To { rightZone() }
        val toLeftSide = Exit.Do { if (downloading) leaveDownload() else toLeft() }
        val filters = { sheet }
        iconsZone = zone("icons", icons) {
            right = toRight
            entry = { playButton.takeIf { it.isShown } ?: Zone.firstFocusable(icons) }
        }
        filterZone = zone("filter", summary) { left = Exit.Do { toLeft() }; right = Exit.ToSheet; sheet = filters }
        sourcesZone = zone("sources", sourcesList) {
            left = toLeftSide; right = Exit.ToSheet; sheet = filters
            entry = { sourcesList.findViewHolderForAdapterPosition(0)?.itemView ?: sourcesList.getChildAt(0) }
        }
        stack(filterZone, sourcesZone)
        val leftZones = mutableListOf(iconsZone)
        if (mode == Mode.SHOW) pillsZone = zone("pills", pills.view) { right = toRight }.also { leftZones += it }
        if (mode == Mode.SHOW || mode == Mode.COLLECTION) listZone = zone("list", rowsList) {
            right = toRight
            entry = { rowView(rows.items.indexOfFirst { it.next }.coerceAtLeast(0)) ?: rowsList.getChildAt(0) }
        }.also { leftZones += it }
        if (leftZones.size > 1) stack(*leftZones.toTypedArray()) else iconsZone.down = toRight
        val start = listZone ?: iconsZone
        zones(start, *leftZones.toTypedArray(), filterZone, sourcesZone)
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

    private fun toRight() { focus(rightZone()) }

    private fun toLeft() {
        val z = lastOf(iconsZone, *listOfNotNull(pillsZone, listZone).toTypedArray()) ?: listZone ?: iconsZone
        if (!focus(z)) focus(iconsZone)
    }

    private fun rowView(pos: Int): View? = if (::rowsList.isInitialized) rowsList.findViewHolderForAdapterPosition(pos)?.itemView else null

    private fun itemAt(list: RecyclerView, pos: Int) {
        val n = list.adapter?.itemCount ?: 0
        if (pos !in 0 until n) return
        list.findViewHolderForAdapterPosition(pos)?.itemView?.let { if (it.requestFocus()) return }
        list.scrollToPosition(pos)
        list.post { list.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
    }

    override fun back() {
        if (downloading && !sheetOpen && !menu.isOpen) { leaveDownload(); return }
        super.back()
    }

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
        if (mode == Mode.MOVIE) { if (item.background.isNotEmpty()) poster.load(item.background) }
        else posterUrl.takeIf { it.startsWith("http") }?.let { poster.load(it) }
        if (item.background.isNotEmpty()) backdrop.load(item.background)
        m.optString("logo").takeIf { it.startsWith("http") }?.let { url ->
            logo.load(url) { listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE; name.visibility = View.INVISIBLE }) }
        }
        runtimeMinutes(m.optString("runtime")).let { if (it in 1..600 && it != adapter.runtimeMin) { adapter.runtimeMin = it; adapter.notifyDataSetChanged(); if (sources.isNotEmpty()) render() } }
        trailerYt = Session.trailerId(m)
        trailerButton?.visibility = if (trailerYt != null) View.VISIBLE else View.GONE
        when (mode) {
            Mode.MOVIE -> {
                plot.text = item.description
                facts.text = factLines(listOf("Starring" to names(m, "cast", 3)), listOf("Director" to names(m, "director", 2), "Awards" to awards(m)))
                paintMeta()
                Omdb.fetch(item.id) { if (!isDestroyed) paintMeta() }
            }
            Mode.EPISODE -> {
                val ep = m.optJSONArray("videos").objects().firstOrNull { it.optString("id") == videoId }
                episodeLabel = labelFor(videoId)
                val (s, e) = seasonEpisode(videoId)
                kicker.text = "SEASON $s  ·  EPISODE $e"
                epTitle.text = ep?.optString("name", ep.optString("title")).orEmpty().ifEmpty { "Episode $e" }
                plot.text = ep?.optString("overview").orEmpty().ifEmpty { ep?.optString("description").orEmpty() }.ifEmpty { item.description }
                facts.text = if (ep == null) "" else factLines(listOf("Starring" to names(ep, "cast", 3)), listOf("Directed by" to names(ep, "director", 2), "Written by" to names(ep, "writer", 2)))
                ep?.optString("thumbnail")?.takeIf { it.startsWith("http") }?.let { backdrop.load(it) }
                paintMeta(ep)
            }
            Mode.SHOW -> {
                sdesc.text = item.description
                paintMeta()
                Omdb.fetch(item.id) { if (!isDestroyed) paintMeta() }
                loadEpisodes(m)
            }
            Mode.COLLECTION -> {}
        }
    }

    /** The meta line, as the mock-up writes it for each page */
    private fun paintMeta(ep: JSONObject? = null) {
        val m = showMeta ?: return
        val year = m.optString("releaseInfo", m.optString("year")).takeIf { it != "null" }.orEmpty()
        val cert = m.optString("certification").takeIf { it != "null" }.orEmpty()
        val imdb = m.optString("imdbRating")
        when (mode) {
            Mode.MOVIE -> {
                // a longer cut only when a source is tagged Extended and says how long it runs; never guessed
                val base = runtimeMinutes(m.optString("runtime"))
                val ext = sources.filter { it.edition == "EXTENDED" && it.minutes > base + 2 }.maxOfOrNull { it.minutes } ?: 0
                meta.set(MetaLine.of(year, runtimeText(base), cert, imdb, item) + listOf(if (ext > 0) "EXT ${runtimeText(ext)}" else ""))
            }
            Mode.SHOW -> {
                val n = m.optJSONArray("videos").objects().map { it.optInt("season") }.filter { it > 0 }.distinct().size
                meta.set(MetaLine.of(year, if (n > 0) "$n season${if (n == 1) "" else "s"}" else "", cert, imdb, item))
            }
            Mode.EPISODE -> {
                val mins = episodeMinutes(ep)
                val left = minutesLeft(videoId)
                meta.set(listOf(runtimeText(mins), if (left > 0) "${runtimeText(left)} left" else "",
                    ep?.optString("imdbRating")?.takeIf { it.isNotEmpty() && it != "null" && Prefs.showImdb }?.let { "IMDb $it" }.orEmpty()), lead = false)
            }
            Mode.COLLECTION -> {}
        }
    }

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
        val all = m.optJSONArray("videos").objects()
        // Specials (season 0) go last
        episodes = all.sortedWith(compareBy<JSONObject>({ if (it.optInt("season") == 0) Int.MAX_VALUE else it.optInt("season") }, { it.optInt("episode") }))
        if (episodes.isEmpty()) return
        seasons = episodes.map { it.optInt("season") }.distinct()
        val current = upNextEpisode()
        val start = episodes.firstOrNull { it.optString("id") == videoId } ?: current ?: episodes.first()
        season = start.optInt("season")
        pills.set(seasons.map { if (it == 0) "Specials" else "Season $it" }, seasons.map { if (it == 0) "Specials" else "S$it" }, seasons.indexOf(season))
        showSeason(season)
        if (videoId != start.optString("id")) select(start.optString("id"))
        // the remote starts on the episode you'd play next, unless it has already moved
        val untouched = { currentFocus == null || inside(icons, currentFocus!!) }
        if (untouched()) rowsList.post { if (untouched()) itemAt(rowsList, rows.items.indexOfFirst { it.id == videoId }.coerceAtLeast(0)) }
    }

    /** The episode you're on (the newest of the library's and the per-episode spots), else the first one */
    private fun upNextEpisode(): JSONObject? {
        val state = Play.library[item.id]?.optJSONObject("state")
        val lib = state?.optString("video_id")?.takeIf { it.isNotEmpty() && it != "null" }
        val libAt = try { java.time.Instant.parse(state?.optString("lastWatched")).toEpochMilli() } catch (_: Exception) { 0L }
        val spot = WatchState.latestEpisode(item.id)
        val last = if (spot != null && spot.second > libAt) spot.first else lib
        return episodes.firstOrNull { it.optString("id") == last } ?: episodes.firstOrNull { it.optInt("season") > 0 }
    }

    private fun showSeason(s: Int) {
        season = s
        pills.choose(seasons.indexOf(s))
        val next = upNextEpisode()?.optString("id")
        val order = episodes.map { it.optString("id") }
        val nextAt = order.indexOf(next)
        val list = episodes.filter { it.optInt("season") == s }.map { ep ->
            val id = ep.optString("id")
            val n = ep.optInt("episode")
            // watched: everything before the episode you're on, and what you marked
            val done = WatchState.watched(id) || (nextAt >= 0 && order.indexOf(id) in 0 until nextAt)
            val mins = episodeMinutes(ep)
            val left = minutesLeft(id)
            val day = ep.optString("released").take(10)
            // the air date, when the add-on has one (Bikram, 2026-11-28)
            val aired = try { java.time.LocalDate.parse(day) } catch (_: Exception) { null }
            val shown = aired?.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy")).orEmpty()
            val sub = when {
                aired != null && aired.isAfter(java.time.LocalDate.now()) -> "Coming $shown"
                else -> listOf(shown, runtimeText(mins), if (left > 0) "${runtimeText(left)} left" else "").filter { it.isNotEmpty() }.joinToString("  ·  ")
            }
            TitleRow(id, "E$n  ·  ${ep.optString("name", ep.optString("title")).ifEmpty { "Episode $n" }}", sub,
                ep.optString("thumbnail"), poster = false, progress = progressOf(id), done = done && id != next, next = id == next, json = ep,
                desc = listOf("overview", "description").map { ep.optString(it).trim() }.firstOrNull { it.isNotEmpty() && it != "null" }.orEmpty())
        }
        rows.set(list)
        val at = list.indexOfFirst { it.id == videoId }
        if (at > 0) rowsList.scrollToPosition(at)
        // no plot from the add-on (Cinemeta has none for Seinfeld): TMDB's, through the server
        val bare = episodes.filter { it.optInt("season") == s && listOf("overview", "description").none { k -> ep(it, k) } }
        if (bare.isNotEmpty()) lifecycleScope.launch {
            val plots = try { Tmdb.seasonOverviews(item.id.substringBefore(':'), s) } catch (_: Exception) { emptyMap() }
            if (season != s || plots.isEmpty()) return@launch
            val texts = bare.mapNotNull { e -> plots[e.optInt("episode")]?.let { t -> e.put("overview", t); e.optString("id") to t } }.toMap()
            rows.describe(texts)
        }
        // the season's own trailers go at the top, before episode 1 (Bikram, 2026-11-26)
        lifecycleScope.launch {
            val yts = try { Tmdb.seasonTrailers(item.id.substringBefore(':'), s) } catch (_: Exception) { emptyList() }
            if (season != s || yts.isEmpty()) return@launch
            rows.addTop(yts.mapIndexed { i, yt ->
                TitleRow("trailer:$yt", "Trailer ${i + 1}", "This season  ·  YouTube", "https://img.youtube.com/vi/$yt/mqdefault.jpg", poster = false, trailer = yt)
            })
            if (at > 0 && !rowsList.hasFocus()) rowsList.scrollToPosition(at + yts.size)
        }
    }

    private fun ep(e: JSONObject, k: String) = e.optString(k).trim().let { it.isNotEmpty() && it != "null" }

    // ================================================================ the list: a collection's films

    private suspend fun loadFilms() {
        try { Play.library = Api.library().associateBy { it.optString("_id") }.toMutableMap() } catch (_: Exception) {}
        films = Collections.films(item.id)
        if (films.isEmpty()) { headNote.text = "Couldn't load this collection's films"; return }
        val s = Collections.standing(films)
        progressText.text = if (s.watched >= s.total) "All ${s.total} watched" else "${s.watched} of ${s.total} watched"
        progressBar.layoutParams = (progressBar.layoutParams as FrameLayout.LayoutParams).apply { width = dp(PROGRESS_W) * s.watched / s.total.coerceAtLeast(1) }
        progressBar.requestLayout()
        Collections.known(item.id)?.let { k -> if (item.poster.isEmpty() && k.poster.isNotEmpty()) poster.load(k.poster) }
        paintFilms()
        val next = s.next ?: films.last()
        selectFilm(next)
        rowsList.post { if (currentFocus == null || inside(icons, currentFocus!!)) itemAt(rowsList, films.indexOf(next).coerceAtLeast(0)) }
        // each film's running time, for its row and the collection's total
        films.map { f -> lifecycleScope.async { f.id to runtimeMinutes(Session.meta("movie", f.id)?.optString("runtime").orEmpty()) } }.awaitAll()
            .forEach { (id, m) -> if (m > 0) filmMinutes[id] = m }
        paintFilms()
    }

    private fun paintFilms() {
        val s = Collections.standing(films)
        val total = films.sumOf { filmMinutes[it.id] ?: 0 }
        meta.set(listOf("${films.size} films", Collections.years(films), if (total > 0) runtimeText(total) else ""))
        rows.set(films.map { f ->
            TitleRow(f.id, f.title, listOf(f.year, runtimeText(filmMinutes[f.id] ?: 0)).filter { it.isNotEmpty() }.joinToString("  ·  "),
                "https://images.metahub.space/poster/medium/${f.id}/img", poster = true, progress = Collections.progress(f.id),
                done = Collections.watched(f.id), next = f.id == s.next?.id)
        })
    }

    private fun paintList() {
        if (mode == Mode.COLLECTION) meta.set(listOf("", ""))
    }

    // ================================================================ moving through the list

    /** ▲ ▼ through the rows: the sources follow the one the remote rests on */
    private fun rowFocused(r: TitleRow) {
        rowFocus?.cancel()
        if (r.trailer.isNotEmpty() || r.id == videoId) return
        rowFocus = lifecycleScope.launch { kotlinx.coroutines.delay(350); select(r.id) }
    }

    /** OK on a row plays it (resuming, on the source you used last); a trailer row plays the trailer */
    private fun rowPicked(r: TitleRow) {
        if (r.trailer.isNotEmpty()) { Play.trailer(this, r.trailer, "${item.name} · ${r.title}"); return }
        rowFocus?.cancel()
        if (r.id == videoId && asking == 0 && sources.isNotEmpty()) { pick()?.let { play(it) }; return }
        autoplay = true
        if (r.id != videoId) select(r.id) else loadSources()
    }

    /** Hold OK on a row: its own page first, then the ways to play it */
    private fun rowHeld(r: TitleRow, v: View) {
        if (r.trailer.isNotEmpty()) return
        val started = progressMs(r.id)
        val entries = mutableListOf(
            QuickMenu.Entry(R.drawable.ic_mq_trailer, if (mode == Mode.COLLECTION) "Movie page" else "Episode page") { openPage(r) })
        if (started > 30_000) entries += QuickMenu.Entry(R.drawable.ic_mq_play, "Play from ${clock(started)}") { playRow(r, fromStart = false) }
        entries += QuickMenu.Entry(R.drawable.ic_mq_replace, "Play from the start") { playRow(r, fromStart = true) }
        if (!r.done) entries += QuickMenu.Entry(R.drawable.ic_mq_check, "Mark as watched") { markWatched(r) }
        QuickMenu.menu(this, v, entries)
    }

    private var startOver = false

    private fun playRow(r: TitleRow, fromStart: Boolean) {
        startOver = fromStart
        rowPicked(r)
    }

    private fun openPage(r: TitleRow) {
        if (mode == Mode.COLLECTION) { films.firstOrNull { it.id == r.id }?.let { Session.open(this, it.item()) }; return }
        startActivity(android.content.Intent(this, TitleActivity::class.java)
            .putExtra("id", item.id).putExtra("type", item.type).putExtra("name", item.name)
            .putExtra("poster", item.poster).putExtra("background", item.background)
            .putExtra("description", item.description).putExtra("videoId", r.id).putExtra("episodePage", true))
    }

    private fun markWatched(r: TitleRow) {
        if (mode == Mode.COLLECTION) {
            val film = films.firstOrNull { it.id == r.id }?.item() ?: return
            val entry = Api.libraryItem(Play.library[film.id], film)
            entry.optJSONObject("state")?.put("flaggedWatched", 1)?.put("timesWatched", 1)
            Play.library[film.id] = entry
            lifecycleScope.launch { try { Api.libraryPut(entry) } catch (_: Exception) {} }
            Trakt.watched(film, film.id)
            paintFilms()
        } else {
            WatchState.markedWatched(r.id)
            Trakt.watched(item, r.id)
            showSeason(season)
        }
    }

    private fun select(id: String) {
        if (mode == Mode.COLLECTION) { films.firstOrNull { it.id == id }?.let { selectFilm(it) }; return }
        videoId = id
        episodeLabel = labelFor(id)
        rows.choose(id)
        forgetSources()
        loadSources()
    }

    private fun selectFilm(f: Collections.Film) {
        target = f.item()
        videoId = f.id
        episodeLabel = f.title
        rows.choose(f.id)
        forgetSources()
        adapter.runtimeMin = filmMinutes[f.id] ?: 0
        loadSources()
    }

    // ================================================================ sources

    /** Every add-on with streams is asked at once; the list fills in as each one answers */
    private fun loadSources() {
        loadJob?.cancel()
        sources.clear(); counts.clear(); failed.clear()
        if (!filtersTouched) from = null
        render()
        val id = videoId
        val t = target
        showAll = false
        val askers = Session.addons.filter { it.supports("stream", t.type, id) && Prefs.streamsOn(it.id) }
        val emby = Emby.signedIn
        if (askers.isEmpty() && !emby) { headNote.text = "None of your add-ons has sources for this"; return }
        asking = askers.size + if (emby) 1 else 0
        paintHeading()
        paintPlay()
        loadJob = lifecycleScope.launch {
            // Bikram's own Emby copies, matched by IMDb id, listed with the add-ons' sources
            val embyJob = if (!emby) null else launch {
                val embyKey = "emby|${t.type}|$id"
                val got = SourceCache.get(embyKey) ?: withTimeoutOrNull(15_000) {
                    try { Emby.sources(t.type, id) } catch (e: Exception) { failed[EMBY] = e.message ?: "error"; null }
                }
                if (got == null && EMBY !in failed) failed[EMBY] = "timed out"
                if (got != null) SourceCache.put(embyKey, got)
                asking--
                if (!got.isNullOrEmpty()) counts[EMBY] = got.size
                merge(got.orEmpty())
            }
            val jobs = listOfNotNull(embyJob) + askers.map { a ->
                launch {
                    var http = "ok"
                    val cacheKey = "${a.id}|${t.type}|$id"
                    SourceCache.get(cacheKey)?.let { hit ->
                        asking--
                        if (hit.isNotEmpty()) counts[a.name] = hit.size
                        merge(hit)
                        return@launch
                    }
                    suspend fun ask() = withTimeoutOrNull(30_000) {
                        try { Api.get(a.streamUrl(t.type, id)).optJSONArray("streams").objects().map { Source(a, it) } }
                        catch (e: Exception) { http = e.message ?: "error"; null }
                    }
                    var got = ask()
                    // aggsrc answers empty when the services behind it (searchsrc) were too slow that time: ask once more
                    if (got != null && got.isEmpty() && a.base.contains("aggsrc", ignoreCase = true)) {
                        kotlinx.coroutines.delay(3_000)
                        got = ask() ?: got
                    }
                    if (got == null && http == "ok") http = "timed out"
                    val playable = got.orEmpty().filter { it.url.isNotEmpty() }
                        // searchsrc searches by words: drop another film that merely ends in this title
                        .filterNot { it.provider.startsWith("searchsrc") && it.otherFilm(t.name) }
                    asking--
                    // (Local Files only answers when the Stremio app's own server is running: not a failure worth showing)
                    val local = android.net.Uri.parse(a.base).host.let { it == "127.0.0.1" || it == "localhost" }
                    if (got == null && !local) failed[a.name] = http
                    if (playable.isNotEmpty()) counts[a.name] = playable.size
                    if (got != null) SourceCache.put(cacheKey, playable)
                    merge(playable)
                }
            }
            // a film Emby doesn't have can be downloaded through movielib: the ⬇ button shows once Emby has answered
            if (mode == Mode.MOVIE) launch { embyJob?.join(); decideDownload() }
            if (autoplay) {
                withTimeoutOrNull(12_000) { jobs.joinAll() }
                // (Play pressed while the sources came in has already started it: never a second player on top)
                if (autoplay) { autoplay = false; pick()?.let { play(it) } }
            }
            jobs.joinAll()
            paintPlay()
        }
    }

    private fun merge(got: List<Source>) {
        val best = LinkedHashMap<String, Source>()
        for (s in sources + got) { val old = best[s.key]; if (old == null || s.score > old.score) best[s.key] = s }
        sources.clear()
        sources.addAll(best.values.sortedByDescending { it.score })
        render()
        if (sheetOpen) buildSheet()
    }

    /** What the panel lists: sources to play, or releases to download */
    private fun listed(): List<Source> = if (downloading) releases else sources

    private fun ranked(): List<Source> = Source.limited(listed(), if (downloading) -1 else adapter.runtimeMin).let { l ->
        if (!downloading) l
        // Download (Bikram, 2026-11-27: "for download feednet"): within a resolution, feednet comes before any
        // swarm, cached or not; otherwise the usual order, DTS last
        else l.sortedWith(compareByDescending<Source> { it.resTier }
            .thenBy { if (movielib.kind(it) == movielib.Kind.feednet) 0 else 1 }
            .thenBy { it.audio.startsWith("DTS") })
    }

    private fun render() {
        val all = ranked().filter(::matches)
        // a default filter (Settings > Sources) never hides every source: it gives way
        if (all.isEmpty() && !filtersTouched && listed().isNotEmpty() && on()) {
            res = 0; pic = 0; snd = 0; from = null; kind = 0
            return render()
        }
        // the best few of each resolution; the rest wait behind "More"
        val per = Prefs.perRes
        val shown = if (downloading) {
            // Download: uncached swarms (slow) and disc images (m2ts, BDMV, ISO) wait behind "More"
            // (unless the Type filter asks for swarms: then only disc images wait)
            val slow = { s: Source -> movielib.disc(s) || (kind != 2 && movielib.kind(s) == movielib.Kind.swarm) }
            if (showAll) all.sortedBy { if (slow(it)) 1 else 0 }
            else all.filterNot(slow)
        } else if (per <= 0 || showAll) all else {
            val seen = HashMap<Int, Int>()
            all.filter { s -> (seen.merge(s.resTier, 1, Int::plus) ?: 0) <= per }
        }
        val before = adapter.items.map { it.key } + if (adapter.more > 0) listOf("\u0000more") else emptyList()
        adapter.items = shown
        adapter.more = all.size - shown.size
        adapter.download = downloading
        adapter.swapIn(before, shown.map { it.key } + if (adapter.more > 0) listOf("\u0000more") else emptyList(), { a, b -> a == b })
        paintHeading()
        waiting()
        paintPlay()
    }

    /** "Sources  14 · best first", "for S2 E7 · best first", "3 of 9" while filtered; the summary pill says what's on */
    private fun paintHeading() {
        if (!::summary.isInitialized) return
        waiting()
        val parts = listOfNotNull(KINDS[kind].takeIf { downloading && kind != 0 }) +
            listOf(RES[res], PIC[pic], SND[snd]).filterIndexed { i, _ -> listOf(res, pic, snd)[i] != 0 } + listOfNotNull(from)
        summary.setPillText(if (parts.isEmpty()) listOf("All", "Any quality") else parts, on = parts.isNotEmpty())
        heading.text = when { !downloading -> "Sources"; redownload -> "Replace your copy"; else -> "Download" }
        // Download: the same "3 of 9" while filtered, ahead of what the indexers are doing
        if (downloading) {
            val total = Source.limited(listed()).size
            headNote.text = if (on() && total > 0) "${adapter.items.size + adapter.more} of $total" + (if (searching) "  ·  searching your indexers…" else "") else releaseStatus
            return
        }
        val total = Source.limited(listed()).size
        val note = when {
            sources.isEmpty() && asking > 0 -> "Finding sources…"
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
        val best = pick()
        val left = minutesLeft(videoId)
        playButton.contentDescription = if (resumeMs() > 30_000) "Resume" else "Play"
        restartButton?.visibility = if (resumeMs() > 30_000) View.VISIBLE else View.GONE
        if (mode == Mode.MOVIE) { paintLibrary(); paintMeta() }
        playButton.sub = when {
            best == null && asking > 0 -> "Finding sources…"
            best == null -> if (asking == 0 && sources.isEmpty()) "No sources" else ""
            else -> listOfNotNull(if (left > 0 && resumeMs() > 30_000) "${runtimeText(left)} left" else null, if (best.local) "Your copy" else null,
                listOf(best.resLabel, best.pictureLabel.takeIf { it != "SDR" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" ")).joinToString(" · ")
        }
    }

    private fun resumeMs(): Long {
        if (startOver) return 0
        return progressMs(videoId)
    }

    /** How far into [id] you are (a film, or one episode of the show) */
    private fun progressMs(id: String): Long = progressOn(id).first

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
        val order = Source.limited(sources, adapter.runtimeMin)
        val best = order.firstOrNull { matches(it) } ?: order.firstOrNull()
        if (progressMs(videoId) <= 30_000) return best
        val last = Prefs.text("last_source:$videoId").ifEmpty { return best }
        return sources.firstOrNull { it.key == last } ?: best
    }

    private fun play(source: Source) {
        autoplay = false
        val at = resumeMs()
        startOver = false
        val next = nextEpisode()
        val t = target
        fun go(from: Long) = lifecycleScope.launch { Play.start(this@TitleActivity, t, videoId, episodeLabel, source, Session.addons, from, next) }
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
        val on = if (mode == Mode.COLLECTION) Collections.isPinned(item.id) else Play.inWatchlist(item.id)
        b.setImageResource(if (on) R.drawable.ic_mq_check else R.drawable.ic_mq_add)
        b.contentDescription = if (on) "On My List" else "My List"
    }

    /** Thumbs up green, thumbs down red, while set; OK on the lit one clears it */
    private fun paintThumbs() {
        val t = Trakt.thumb(item.id)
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

    private fun toggleThumb(which: String) {
        Trakt.setThumb(item, if (Trakt.thumb(item.id) == which) "" else which)
        paintThumbs()
    }

    private fun toggleList() {
        if (mode == Mode.COLLECTION) { Collections.togglePin(item); updateListButton(); return }
        Play.setWatchlist(item, !Play.inWatchlist(item.id)) { ok ->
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

    /** After Emby answers: a film it has gets ↻ (replace your copy); one it doesn't, with movielib set up, gets ⬇ */
    private fun decideDownload() {
        val b = downloadButton ?: return
        if (!movielib.enabled || sent) return
        val imdb = item.id.substringBefore(':')
        if (counts.containsKey(EMBY)) {
            movielib.forget(imdb)
            redownload = true
            b.visibility = View.GONE
            replaceButton?.visibility = View.VISIBLE
            return
        }
        // already downloading (from this TV or anywhere else): show how it's going instead of the button,
        // so a second copy is never started by mistake. Only this film is asked about.
        lifecycleScope.launch {
            // the lookup also tells the server's later answers (has it a file yet?) which film this is
            val id = try { movielib.lookup(imdb)?.id?.takeIf { it > 0 } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
                ?: movielib.sentId(imdb).takeIf { it > 0 }
            val p = id?.let { try { movielib.progress(it) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null } }
            if (id != null && p != null && p.line != null && !p.done) {
                movielibId = id; sent = true; b.visibility = View.GONE; note(p.line); bar(p.pct); follow()
            } else {
                if (movielib.sentId(imdb) > 0) movielib.forget(imdb)
                if (id != null) movielibId = id
                if (p?.done == true) {
                    // movielib has a file Emby hasn't picked up yet: it's a copy you have, so ↻ replaces it
                    redownload = true
                    b.visibility = View.GONE
                    replaceButton?.visibility = View.VISIBLE
                    awaitEmby()
                } else b.visibility = View.VISIBLE
            }
        }
    }

    private fun askRedownload() {
        if (downloading) { enterDownload(); return }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Replace your copy?")
            .setMessage("Pick a release in the list. Only when you choose one does Marquee delete the copy you have and download the new one in its place.")
            .setPositiveButton("Pick a release") { _, _ -> enterDownload() }
            .setNegativeButton("Keep my copy", null)
            .show()
    }

    /** While a download sent from here runs, the line under the plot follows it through movielib's queue (every 5 s) */
    private fun follow() {
        followJob?.cancel()
        val id = movielibId.takeIf { it > 0 } ?: return
        val imdb = item.id.substringBefore(':')
        followJob = lifecycleScope.launch {
            // the server says when the queue changes (Bikram: events, not polling); a slow look covers a lost event
            val poke = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val events = MarqueeServer.events(this) { if (it == "movielib.queue" || it == "connected") poke.trySend(Unit) }
            try {
                var gone = 0
                while (true) {
                    if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) { kotlinx.coroutines.delay(5_000); continue }
                    val p = try { movielib.progress(id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
                    when {
                        p == null -> {}
                        p.done -> { cancelButton?.visibility = View.GONE; bar(-1); movielib.forget(imdb); awaitEmby(); return@launch }
                        p.line != null -> { gone = 0; cancelButton?.visibility = View.VISIBLE; replaceButton?.visibility = View.GONE; note(p.line); bar(p.pct) }
                        // left the queue without a file (cancelled in movielib or failed): Download comes back
                        ++gone > 2 -> { cancelButton?.visibility = View.GONE; bar(-1); movielib.forget(imdb); sent = false; note(""); downloadButton?.visibility = View.VISIBLE; return@launch }
                    }
                    kotlinx.coroutines.withTimeoutOrNull(if (gone > 0) 10_000 else 60_000) { poke.receive() }
                }
            } finally { events.cancel() }
        }
    }

    /**
     * movielib has the file: Marquee looks again until Emby lists it, then the sources reload with your copy.
     * Emby's push ("the library changed") makes it look at once; it also looks every 20 s, for 15 minutes.
     */
    private fun awaitEmby() {
        if (!Emby.signedIn) { note(""); return }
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
                    Emby.reload()
                    val got = try { Emby.sources(t.type, id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
                    if (got.isNotEmpty()) {
                        SourceCache.drop("emby|${t.type}|$id")
                        note("")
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
        val id = movielibId.takeIf { it > 0 } ?: return
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Stop this download?")
            .setMessage("Your Marquee server takes it out of movielib and the download client, and movielib won't pick that release again. You can then download another one.")
            .setPositiveButton("Cancel download") { _, _ ->
                lifecycleScope.launch {
                    try { movielib.cancel(id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                        Toast.makeText(this@TitleActivity, "Couldn't cancel it (${e.message})", Toast.LENGTH_LONG).show(); return@launch
                    }
                    followJob?.cancel()
                    movielib.forget(item.id.substringBefore(':'))
                    sent = false
                    cancelButton?.visibility = View.GONE
                    note(""); bar(-1)
                    downloadButton?.apply { visibility = View.VISIBLE; requestFocus() }
                }
            }
            .setNegativeButton("Keep it", null)
            .show()
    }

    private fun bar(pct: Int) { downloadBar.apply { visibility = if (pct >= 0) View.VISIBLE else View.GONE; if (pct >= 0) progress = pct }; paintLibrary() }

    /** A line under the plot only while a download runs */
    private fun note(text: String) { downloadNote.apply { this.text = text; visibility = if (text.isEmpty()) View.GONE else View.VISIBLE }; paintLibrary() }

    /**
     * ⬇: the panel lists what can be downloaded, best first, with the same cards and filter. The add-on's
     * swarms are there at once; the releases from movielib's own indexers join them when they answer.
     */
    private fun enterDownload() {
        if (downloading) { toRight(); return }
        downloading = true
        from = null
        kind = 0
        showAll = false
        forgetSources()
        val swarms = sources.mapNotNull { movielib.fromStream(it) }
        val have = releases.map { it.key }.toSet()
        releases.addAll(swarms.filter { it.key !in have })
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
                val got = indexerReleases()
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

    /** "6 swarms · searching your indexers…", "6 swarms · 14 from your indexers · best first" */
    private fun releaseLine(failed: String? = null): String {
        val swarms = releases.count { it.json.has("push") }
        val indexed = releases.size - swarms
        val parts = mutableListOf<String>()
        if (swarms > 0) parts += "$swarms swarms"
        parts += when {
            searching -> "searching your indexers…"
            failed != null -> "indexers failed ($failed)"
            indexed > 0 -> "$indexed from your indexers"
            else -> "nothing on your indexers"
        }
        if (!searching && releases.isNotEmpty()) parts += "best first"
        return parts.joinToString("  ·  ")
    }

    /** The film's TMDB id, and its movielib id when movielib has it already (0 until the releases are listed) */
    private suspend fun movielibMovie(): Int = movieLock.withLock {
        if (movielibTmdb == 0) {
            val m = movielib.lookup(item.id.substringBefore(':')) ?: throw ApiError("TMDB doesn't know this film")
            movielibTmdb = m.tmdb
            if (m.id > 0) movielibId = m.id else movielibAbsent = m.checked
        }
        movielibId
    }

    /** The indexers' releases, through the server; the server adds the film to movielib (unmonitored) when it isn't there */
    private suspend fun indexerReleases(): List<Source> {
        movielibMovie()
        val (id, got) = movielib.releases(movielibTmdb)
        movieLock.withLock {
            if (movielibId == 0 && id > 0) { movielibId = id; addedHere = movielibAbsent }
        }
        return got
    }

    private fun waiting() {
        val wait = downloading && searching
        val empty = adapter.items.isEmpty()
        waitBox?.visibility = if (wait && empty) View.VISIBLE else View.GONE
        waitBar?.visibility = if (wait && !empty) View.VISIBLE else View.GONE
    }

    /** Back (or ◀): the play sources come back */
    private fun leaveDownload() {
        if (!downloading) return
        downloading = false
        releaseJob?.cancel()
        searching = false
        from = null
        kind = 0
        showAll = false
        forgetSources()
        render()
        sourcesList.scrollToPosition(0)
        (downloadButton?.takeIf { it.isShown } ?: replaceButton?.takeIf { it.isShown } ?: playButton).requestFocus()
    }

    private fun send(s: Source) {
        val what = listOf(s.resLabel, s.pictureLabel, s.audio).filter { it.isNotEmpty() && it != "SDR" }.joinToString(" ")
        val facts = listOf(what, s.size, movielib.kind(s).label.lowercase().replaceFirstChar { it.uppercase() }).filter { it.isNotEmpty() }.joinToString(" · ")
        val eta = movielib.estimate(s.sizeBytes)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(if (redownload) "Replace your copy with this?" else "Download this?")
            .setMessage(facts + "\n" + listOf(eta, "lands in ${Emby.serverName} when done").filter { it.isNotEmpty() }.joinToString(" · ") +
                if (redownload) "\nYour current copy is deleted first." else "")
            .setPositiveButton(if (redownload) "Replace" else "Download") { _, _ -> sendNow(s) }
            .setNegativeButton("Back", null)
            .show()
    }

    private fun sendNow(s: Source) {
        Toast.makeText(this, "Sending to your Marquee server…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val client = try {
                // a swarm picked before the indexers answered: the film is in movielib once they have
                if (movielibMovie() == 0) releaseJob?.join()
                val id = movielibMovie().takeIf { it > 0 } ?: throw ApiError("movielib couldn't add this film")
                // movielib only imports an upgrade over a file it has, and its profiles allow none: any copy it
                // still has goes first, so the release picked here always imports
                if (redownload) movielib.dropFiles(id)
                if (s.json.has("push")) movielib.push(id, s)
                else try { movielib.grab(id, s) } catch (_: movielib.NotInCache) {
                    // movielib forgets a search after a while: search again and send the same release
                    val guid = s.json.optJSONObject("movielib")?.optString("guid")
                    val again = indexerReleases().firstOrNull { it.json.optJSONObject("movielib")?.optString("guid") == guid }
                        ?: throw ApiError("that release is gone now")
                    movielib.grab(id, again)
                }
            } catch (e: Exception) {
                Toast.makeText(this@TitleActivity, "Couldn't send it (${e.message})", Toast.LENGTH_LONG).show()
                return@launch
            }
            sent = true
            redownload = false
            addedHere = false
            Toast.makeText(this@TitleActivity, "Sent to $client via movielib. ${Emby.serverName} adds it when it lands.", Toast.LENGTH_LONG).show()
            note("Sent to $client via movielib · waiting for it to start")
            movielib.markSent(item.id.substringBefore(':'), movielibMovie())
            follow()
            leaveDownload()
            downloadButton?.visibility = View.GONE
            replaceButton?.visibility = View.GONE
            playButton.requestFocus()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // nothing was picked: the film this page added to movielib goes again (unmonitored, so it downloaded nothing)
        if (addedHere && movielibId > 0) {
            val id = movielibId
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { try { movielib.remove(id) } catch (_: Exception) {} }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::playButton.isInitialized) return
        updateListButton()
        paintPlay()
        // Trakt's watch state may have changed meanwhile (the other TV): read it, then repaint once more
        lifecycleScope.launch { if (WatchState.refresh() && mode == Mode.SHOW && episodes.isNotEmpty()) showSeason(season) }
        // back from the player: the rows' progress and ticks
        when (mode) {
            Mode.SHOW -> if (episodes.isNotEmpty()) showSeason(season)
            Mode.COLLECTION -> if (films.isNotEmpty()) paintFilms()
            else -> paintMeta(showMeta?.optJSONArray("videos").objects().firstOrNull { it.optString("id") == videoId })
        }
    }

    companion object {
        private const val GAP = 10
        private const val LOGO_W = 300
        private const val LOGO_H = 52
        private const val LOGO_H_SMALL = 34
        private const val SDESC_W = 250
        private const val PROGRESS_W = 120
        private val EMBY get() = Emby.serverName
        private const val YOUR_COPY = "Your copy"
        private val RES = listOf("Any", "4K", "1080p", "720p")
        private val PIC = listOf("Any", "Dolby Vision", "HDR", "SDR")
        private val SND = listOf("Any", "Atmos", "5.1+", "No DTS")
        /** Download's Type group */
        private val KINDS = listOf("Any", "feednet", "swarm")

        /** An add-on's own name: "aggsrc", not "aggsrc | hosted" */
        fun short(name: String) = when {
            name.contains("swarmio", true) -> "swarmio"
            else -> name.substringBefore(" | ").trim()
        }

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
