package com.notdxbi.dxbi.tv.marquee

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** A title: what it is on the left, with Play, Trailer and Watchlist; its sources, best first, on the right */
class TitleActivity : AppCompatActivity() {
    private lateinit var item: Item
    private var videoId = ""
    private var episodeLabel = ""
    private var autoplay = false
    private val sources = mutableListOf<Source>()
    // the Filter button starts where Settings → Sources says
    private var filter = Prefs.defaultRes
    private val toggles = Prefs.defaultMust.toMutableSet()
    /** "More" pressed: every source, not only the best few of each resolution */
    private var showAll = false
    /** Only this add-on's sources (null: all of them) */
    private var addonFilter: String? = null
    /** true once you change a filter here; until then the default filter gives way when it would hide every source */
    private var filtersTouched = false
    private val counts = LinkedHashMap<String, Int>()
    private val failed = LinkedHashMap<String, String>()
    private var asking = 0
    private var loadJob: Job? = null
    private var episodes: List<JSONObject> = emptyList()
    private var season = 1

    private lateinit var backdrop: ImageView
    private lateinit var title: TextView
    private lateinit var metaLine: TextView
    private lateinit var desc: TextView
    /** Series only: the description and cast under the title, folded away while the remote is in the episodes */
    private var blurb: LinearLayout? = null
    private var castLine: TextView? = null
    private var blurbPoster: ImageView? = null
    private var folded = false
    private lateinit var logo: ImageView
    private lateinit var facts: TextView
    /** A movie's (or an episode page's) round ▶ that opens to "Play · 4K DV"; a series keeps it hidden */
    private lateinit var playButton: View
    private lateinit var trailerButton: View
    private lateinit var watchButton: View
    private lateinit var episodesBox: LinearLayout
    private lateinit var seasonsRow: LinearLayout
    private lateinit var episodesList: RecyclerView
    private lateinit var sourcesStatus: TextView
    private lateinit var filterRow: LinearLayout
    /** All · 4K · 1080p, and the switches DV · Atmos · Instant */
    private lateinit var qualityRow: LinearLayout
    private lateinit var mustRow: LinearLayout
    /** Series: the filters open in a sheet from the right, over the page */
    private var sheet: LinearLayout? = null
    private lateinit var sheetCount: TextView
    private lateinit var sheetShow: LinearLayout
    private lateinit var sheetClear: LinearLayout
    private var sourcesFor: TextView? = null
    private var episodeFocus: Job? = null
    /** An episode on its own page (Hold OK on an episode › Episode page): the movie layout, for one episode */
    private var episodePage = false
    private val series get() = item.type == "series" && !episodePage
    private lateinit var addonRow: LinearLayout
    // the filters stay folded away behind one button until they're wanted
    private lateinit var filterButton: android.widget.TextView
    private lateinit var filtersBox: LinearLayout
    private var filtersOpen = false
    private lateinit var backButton: View
    private lateinit var buttonsRow: LinearLayout
    private lateinit var sourcesList: RecyclerView
    /** Where the remote was on each side, to land there again when it comes back */
    private var lastLeft: View? = null
    private var lastRight: View? = null
    // ---- Download (a film not in Emby): the same panel lists movielib's releases, and OK sends one ----
    /** True while the right panel lists releases to download instead of sources to play */
    private var downloading = false
    private val releases = mutableListOf<Source>()
    private val releaseCounts = LinkedHashMap<String, Int>()
    private var releaseStatus = ""
    private var releaseJob: Job? = null
    /** The indexers are being asked; [indexersDone] once they answered (so coming back doesn't ask again) */
    private var searching = false
    private var indexersDone = false
    private val movieLock = kotlinx.coroutines.sync.Mutex()
    /** The wait shown in the middle of the list while it's empty, and the thin bar over it once swarms are listed */
    private var waitBox: View? = null
    private var waitBar: View? = null
    /** The film's id in movielib; [addedHere] when this page added it only to list its releases */
    private var movielibId = 0
    private var addedHere = false
    private var sent = false
    private var downloadButton: View? = null
    /** Under the buttons: "Sent to movielib · …" or "✓ In your library" */
    private var downloadNote: TextView? = null
    private var cancelButton: View? = null
    private var replaceButton: View? = null
    private var downloadBar: android.widget.ProgressBar? = null
    private lateinit var panelHeading: TextView
    private lateinit var addonHead: TextView

    private val adapter: SourcesAdapter = SourcesAdapter({ if (downloading) send(it) else play(it) }) {
        // "More": the other sources join the list below, and the remote moves onto the first of them
        val at = adapter.items.size
        showAll = true
        render()
        sourcesList.post { sourcesList.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus() }
    }
    private var trailerYt: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val x = intent
        item = Item(x.getStringExtra("id").orEmpty(), x.getStringExtra("type").orEmpty(), x.getStringExtra("name").orEmpty(),
            x.getStringExtra("poster").orEmpty(), x.getStringExtra("background").orEmpty(), x.getStringExtra("description").orEmpty(),
            x.getStringExtra("year").orEmpty(), videoId = x.getStringExtra("videoId").orEmpty())
        autoplay = x.getBooleanExtra("autoplay", false)
        episodePage = x.getBooleanExtra("episodePage", false) && item.videoId.isNotEmpty()
        build()

        title.text = item.name
        desc.text = item.description
        backdrop.load(backdropFor(item))
        updateWatchButton()
        playButton.requestFocus()

        lifecycleScope.launch {
            Session.ensureAddons()
            if (item.type != "series") { videoId = item.id; loadSources() }
            else if (item.videoId.isNotEmpty()) { videoId = item.videoId; episodeLabel = labelFor(item.videoId, null); loadSources() }
            val meta = Session.meta(item.type, item.id)
            if (meta != null) fill(meta)
            else if (item.type == "series" && videoId.isEmpty()) sourcesStatus.text = "Couldn't load the episodes"
        }
    }

    private fun build() {
        makeFilters()
        if (series) buildSeries() else buildMovie()
        // Back folds the filters away before it leaves the page
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    filtersOpen -> { showFilters(false); filterButton.requestFocus() }
                    downloading -> leaveDownload()
                    else -> finish()
                }
            }
        })
        rightPane.rootView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now == null) return@addOnGlobalFocusChangeListener
            if (inside(rightPane, now)) lastRight = now else if (inside(leftPane, now)) lastLeft = now
        }
    }

    /** The filter chips, shared by both layouts: add-ons, then All · 4K · 1080p, then the DV · Atmos · Instant switches */
    private fun makeFilters() {
        addonRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(2), dp(10), dp(2), 0) }
        qualityRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        mustRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filterButton = chip("Filter").apply { setOnClickListener { showFilters(!filtersOpen) } }
        // the resolution is one choice (All, 4K or 1080p); DV, Atmos and Instant are switches that
        // all have to hold (DV and Atmos on: Dolby Vision sources with Atmos sound); All clears them
        for (f in listOf("All", "4K", "1080p") + TOGGLES) {
            (if (f in TOGGLES) mustRow else qualityRow).addView(chip(if (f == "Instant") "⚡ Instant" else f).apply {
                tag = f  // the bolt is the one on the source cards: it means ready to play now
                setOnClickListener {
                    when {
                        f in TOGGLES -> if (!toggles.remove(f)) toggles.add(f)
                        f == "All" -> { filter = "All"; toggles.clear() }
                        else -> filter = if (filter == f) "All" else f
                    }
                    filtersTouched = true; markFilters(); render()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
        markFilters()
    }

    private fun markFilters() {
        for (row in listOf(qualityRow, mustRow)) for (i in 0 until row.childCount) {
            val c = row.getChildAt(i)
            val f = c.tag as String
            c.isSelected = if (f in TOGGLES) f in toggles else f == filter && (f != "All" || toggles.isEmpty())
        }
    }

    private fun buildMovie() {
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        backdrop = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0.6f }
        root.addView(backdrop, match())
        root.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xF20B1026.toInt(), 0x990B1026.toInt())) }, match())

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; setPadding(dp(40), dp(24), dp(24), dp(20)) }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        backButton = iconButton(R.drawable.ic_mq_back, "Back").apply { setOnClickListener { finish() } }
        left.addView(backButton, LinearLayout.LayoutParams(dp(40), dp(40)))
        // the title's own logo art when it has one (as Netflix shows), else its name
        logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true; visibility = View.GONE }
        left.addView(logo, LinearLayout.LayoutParams(dp(380), dp(96)).apply { topMargin = dp(16) })
        title = label("", 30f, bold = true, lines = 3).apply { ellipsize = android.text.TextUtils.TruncateAt.END }
        left.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        metaLine = label("", 13f, Ui.MUTED)
        left.addView(metaLine, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        desc = label("", 14f, lines = 4, reserve = true).apply { setLineSpacing(0f, 1.15f) }
        left.addView(desc, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        // Starring, Director, Writers, Country, Awards
        facts = label("", 12f, Ui.MUTED, lines = 5).apply { setLineSpacing(0f, 1.25f) }
        left.addView(facts, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        // Play and the round icons share one centre line
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
        buttonsRow = buttons
        val gap = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) } }
        // Play is the first round button, focused when the page opens, and opens to "Play · 4K DV" (Bikram, 2026-11-27)
        playButton = iconButton(R.drawable.ic_mq_play, "Play  ·  Finding sources…", bg = Ui.BUTTON_MAIN).apply { setOnClickListener { pick()?.let { play(it) } } }
        litWithPlay()
        // Trailer and My List are round icons on every page (Bikram: the same thing looks the same everywhere)
        trailerButton = iconButton(R.drawable.ic_mq_trailer, "Trailer").apply { visibility = View.GONE; setOnClickListener { trailerYt?.let { Play.trailer(this@TitleActivity, it, item.name) } } }
        watchButton = iconButton(R.drawable.ic_mq_add, "Add to My List").apply { setOnClickListener { toggleWatchlist() } }
        val iconGap = { LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(10) } }
        buttons.addView(playButton, iconGap()); buttons.addView(trailerButton, iconGap())
        // an episode never goes on a list, nor has its own More like this
        if (!episodePage) { buttons.addView(watchButton, iconGap()); if (Tmdb.enabled) buttons.addView(likeButton(), iconGap()) }
        // Download: only for a film Emby doesn't have, when movielib is set up (shown once Emby has answered)
        downloadButton = iconButton(R.drawable.ic_mq_download, "Download").apply { visibility = View.GONE; setOnClickListener { enterDownload() } }
        buttons.addView(downloadButton, iconGap())
        // an episode: no showlib yet, so Download is there, dimmed, and says it's coming (Bikram, 2026-11-27)
        if (episodePage) downloadButton?.apply {
            visibility = View.VISIBLE
            alpha = 0.55f
            contentDescription = "Download  ·  SOON"
            setOnClickListener { Toast.makeText(this@TitleActivity, "Episode downloads are coming soon", Toast.LENGTH_SHORT).show() }
        }
        // while a download sent from here is queued or running: stop it (and pick another release)
        cancelButton = iconButton(R.drawable.ic_mq_close, "Cancel download").apply { visibility = View.GONE; setOnClickListener { askCancel() } }
        buttons.addView(cancelButton, iconGap())
        // in the library already: replace that copy with another release (a wrong file, a better one)
        replaceButton = iconButton(R.drawable.ic_mq_replace, "Replace your copy").apply { visibility = View.GONE; setOnClickListener { askRedownload() } }
        buttons.addView(replaceButton, iconGap())
        left.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        downloadNote = label("", 12f, Ui.MUTED).apply { visibility = View.GONE }
        left.addView(downloadNote, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        downloadBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.PEACH)
            visibility = View.GONE
        }
        left.addView(downloadBar, LinearLayout.LayoutParams(dp(280), dp(4)).apply { topMargin = dp(6) })

        // episodes (series only): season chips, then the episodes of that season
        episodesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; clipChildren = false; clipToPadding = false }
        seasonsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(2), dp(6), dp(2), dp(6)) }
        episodesBox.addView(hScroll(this, seasonsRow))
        episodesList = scrollList(this).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            itemAnimator = null
            setPadding(dp(12), dp(8), dp(40), dp(8))
        }
        episodesBox.addView(episodesList, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(128)))
        left.addView(episodesBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        body.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(20) })

        // sources, on the right
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Ui.PANEL, 12, this@TitleActivity)
            setPadding(dp(12), dp(14), dp(12), dp(8))
        }
        // the words sit on one baseline; the Filter chip is centred on the row's height
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        val words = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = true }
        panelHeading = label("Sources", 18f, bold = true)
        words.addView(panelHeading)
        sourcesStatus = label("", 11f, Ui.MUTED)
        words.addView(sourcesStatus, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        head.addView(words, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        // three zones: the heading and filters stay put, and only the list under them moves
        val zone = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Ui.SURFACE, 10, this@TitleActivity)
            setPadding(dp(8), dp(10), dp(8), dp(4))
            clipChildren = false
            clipToPadding = false
        }
        head.addView(filterButton)
        zone.addView(head)
        right.addView(zone)
        right.addView(sourcesViewport(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        body.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        root.addView(body, match())
        // the same filter sheet as a series page (Bikram: filters must look and work the same everywhere)
        filtersBox = LinearLayout(this)
        filterRow = LinearLayout(this)
        root.addView(buildSheet(), FrameLayout.LayoutParams(dp(330), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))
        setContentView(root)
        rightPane = right
        leftPane = left
    }

    /** More like this: Discover's "Like these", with this title picked */
    private fun likeButton() = iconButton(R.drawable.ic_mq_discover, "More like this").apply {
        setOnClickListener {
            startActivity(android.content.Intent(this@TitleActivity, DiscoverActivity::class.java)
                .putExtra("like_imdb", item.id.substringBefore(':')).putExtra("like_type", item.type).putExtra("like_name", item.name))
        }
    }

    /** The sources list in its own box: cards stay inside it and fade out at its edges */
    private fun sourcesViewport(): View {
        val list = scrollList(this).apply {
            layoutManager = KeylineLayout(context)
            adapter = this@TitleActivity.adapter
            sourcesList = this
            itemAnimator = null
            setPadding(0, dp(8), 0, dp(12))
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(20))
        }
        val viewport = FrameLayout(this).apply { clipChildren = true; clipToPadding = true }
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
        viewport.addView(waitBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // ...and once swarms are listed, a thin moving bar along the top while the indexers are still out
        waitBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.PEACH)
            visibility = View.GONE
        }
        viewport.addView(waitBar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(4), Gravity.TOP))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(viewport, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return box
    }

    /**
     * Series, one screen: the show on one line at the top (Back, name, year · seasons · genres · IMDb, and
     * Play / Trailer / My List), the episodes on the left and the focused episode's sources on the right.
     * ▲ ▼ moves through episodes and the sources follow; ▶ goes into them and ◀ comes back to the same episode.
     * Filters open in a sheet from the right.
     */
    private fun buildSeries() {
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        backdrop = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0.55f }
        root.addView(backdrop, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(230), Gravity.TOP))
        root.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xD90B1026.toInt(), 0x330B1026)) },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(230), Gravity.TOP))
        root.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x000B1026, Ui.BG)) },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(230), Gravity.TOP))

        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; setPadding(dp(30), dp(20), dp(24), dp(18)) }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }

        // the show on one line
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
        backButton = iconButton(R.drawable.ic_mq_back, "Back").apply { setOnClickListener { finish() } }
        header.addView(backButton, LinearLayout.LayoutParams(dp(40), dp(40)))
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        title = label("", 22f, bold = true).apply { letterSpacing = 0.06f }
        names.addView(title)
        metaLine = label("", 12f, Ui.MUTED)
        names.addView(metaLine, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        header.addView(names, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14); marginEnd = dp(10) })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; gravity = Gravity.CENTER_VERTICAL }
        buttonsRow = buttons
        val gap = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) } }
        playButton = pillButton(R.drawable.ic_mq_play, "Play", primary = true, sub = "Finding sources…").apply { setOnClickListener { pick()?.let { play(it) } } }
        // Trailer and My List are icons only on a series (Bikram): the icons say what they do
        trailerButton = iconButton(R.drawable.ic_mq_trailer, "Trailer").apply { visibility = View.GONE; setOnClickListener { trailerYt?.let { Play.trailer(this@TitleActivity, it, item.name) } } }
        watchButton = iconButton(R.drawable.ic_mq_add, "Add to My List").apply { setOnClickListener { toggleWatchlist() } }
        // no Play button on a series (Bikram): OK on an episode plays it, resuming where you left off
        playButton.visibility = View.GONE
        val iconGap = { LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(8) } }
        buttons.addView(playButton, gap()); buttons.addView(trailerButton, iconGap()); buttons.addView(watchButton, iconGap())
        if (Tmdb.enabled) buttons.addView(likeButton(), iconGap())
        header.addView(buttons)
        left.addView(header)
        // the show's description and cast: shown when the page opens, folded away once you move through the episodes
        facts = label("")
        // words on the left (logo, description, Starring and the other facts), the portrait poster on
        // their right, so the picture sits near the middle of the screen; the words are never taller
        // than the poster (Bikram, 2026-11-26): what doesn't fit is cut at a whole line
        val posterH = dp(228)
        val b = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        blurb = b
        val blurbWords = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // the show's logo art over its description (Bikram): it folds away with it
        logo = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = true; visibility = View.GONE }
        blurbWords.addView(logo, LinearLayout.LayoutParams(dp(300), dp(64)).apply { bottomMargin = dp(10) })
        desc = label("", 14f, lines = 4).apply { setLineSpacing(0f, 1.15f) }
        blurbWords.addView(desc, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val c = label("", 12f, Ui.MUTED, lines = 6).apply { setLineSpacing(0f, 1.2f) }
        castLine = c
        blurbWords.addView(c, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        // the facts get whatever height is left under the description, in whole lines
        c.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val t = v as TextView
            val fit = (t.height / t.lineHeight.coerceAtLeast(1)).coerceAtLeast(0)
            if (fit != t.maxLines) t.post { t.maxLines = fit.coerceAtLeast(1); t.visibility = if (fit == 0) View.INVISIBLE else View.VISIBLE }
        }
        b.addView(blurbWords, LinearLayout.LayoutParams(0, posterH, 1f))
        val pv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = round(Ui.SURFACE_2, 10, this@TitleActivity)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        }
        blurbPoster = pv
        b.addView(pv, LinearLayout.LayoutParams(posterH * 2 / 3, posterH).apply { marginStart = dp(24) })
        left.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12); marginStart = dp(54) })

        // episodes: season chips, then the season's episodes one under another
        episodesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = round(Ui.PANEL, 12, this@TitleActivity)
            setPadding(dp(10), dp(10), dp(10), dp(6))
        }
        seasonsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(2), dp(2), dp(2), dp(6)) }
        // season chips scroll inside the left side and never run under the sources panel (room left for the focus grow)
        episodesBox.addView(hScroll(this, seasonsRow).apply { setPadding(paddingLeft, dp(4), paddingRight, dp(4)) })
        episodesList = scrollList(this).apply {
            layoutManager = KeylineLayout(context)
            itemAnimator = null
            setPadding(0, dp(4), 0, dp(8))
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(16))
        }
        episodesBox.addView(episodesList, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        left.addView(episodesBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(14) })
        body.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.5f).apply { marginEnd = dp(14) })

        // the focused episode's sources
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Ui.PANEL, 12, this@TitleActivity)
            setPadding(dp(10), dp(10), dp(10), dp(6))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = round(0xFF1B2142.toInt(), 10, this@TitleActivity)
            setPadding(dp(10), dp(8), dp(8), dp(8))
        }
        val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = true }
        panelHeading = label("Sources", 16f, bold = true)
        top.addView(panelHeading)
        sourcesStatus = label("", 11f, Ui.MUTED)
        top.addView(sourcesStatus, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        words.addView(top)
        sourcesFor = label("", 11f, Ui.MUTED)
        words.addView(sourcesFor, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
        head.addView(words, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        head.addView(filterButton)
        right.addView(head)
        right.addView(sourcesViewport(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(4) })
        body.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        root.addView(body, match())

        filtersBox = LinearLayout(this)
        filterRow = LinearLayout(this)
        root.addView(buildSheet(), FrameLayout.LayoutParams(dp(330), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))
        setContentView(root)
        rightPane = right
        leftPane = left
    }

    /** The filter sheet: Add-on, Quality, Must have (all that are on), then Show N sources / Clear */
    private fun buildSheet(): View {
        val s = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            // the page's picture shows through the sheet (Bikram, 2026-11-27)
            setBackgroundColor(Ui.SHEET)
            elevation = dp(16).toFloat()
            setPadding(dp(22), dp(24), dp(20), dp(20))
            clipChildren = false
            clipToPadding = false
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        head.addView(label("Filter", 20f, bold = true))
        sheetCount = label("", 12f, Ui.MUTED)
        head.addView(sheetCount, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        s.addView(head)
        fun section(name: String, row: LinearLayout) {
            s.addView(label(name, 10f, 0xFF8F97B3.toInt(), bold = true).apply { letterSpacing = 0.08f; if (row === addonRow) addonHead = this },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
            row.setPadding(dp(2), dp(8), dp(2), dp(2))
            // chips scrolled past the sheet's edge are cut off there, not drawn over the page
            s.addView(hScroll(this, row, edge = 16))
        }
        section("ADD-ON", addonRow)
        section("QUALITY", qualityRow)
        section("MUST HAVE · ALL THAT ARE ON", mustRow)
        s.addView(View(this), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
        sheetShow = pillButton(null, "Show sources", primary = true).apply { setOnClickListener { showFilters(false); goToSide(toRight = true) } }
        sheetClear = pillButton(null, "Clear").apply {
            setOnClickListener { filter = "All"; toggles.clear(); addonFilter = null; filtersTouched = true; addonChips(); markFilters(); render() }
        }
        buttons.addView(sheetShow, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10) })
        buttons.addView(sheetClear)
        s.addView(buttons)
        s.addView(keyHint("BACK", "close"), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        sheet = s
        return s
    }

    /** The focused source sits one card down from the top (the one above it in view), moved there at once, not glided */
    private class KeylineLayout(ctx: android.content.Context) : LinearLayoutManager(ctx) {
        override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
            val pos = getPosition(child)
            val above = if (pos > 0) child.height + (child.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin.let { it ?: 0 } else 0
            val dy = child.top - (parent.paddingTop + above)
            if (dy == 0) return false
            parent.scrollBy(0, dy)
            return true
        }
    }

    private lateinit var leftPane: View
    private lateinit var rightPane: View

    private fun inside(parent: View, v: View): Boolean {
        var p: View? = v
        while (p != null) { if (p === parent) return true; p = p.parent as? View }
        return false
    }

    // ---- The remote: ◀ ▶ switch between the two sides, ▲ ▼ move only within the side you're on ----

    /** A line the remote moves along: chips or buttons side by side, or a list */
    private sealed class Line {
        class Views(val views: () -> List<View>) : Line()
        class Strip(val list: RecyclerView, val vertical: Boolean) : Line()
    }

    private fun shownChildren(row: LinearLayout) = (0 until row.childCount).map { row.getChildAt(it) }.filter { it.visibility == View.VISIBLE && it.isFocusable }

    private fun leftLines(): List<Line> = listOfNotNull(
        // a series has Back, the title and its icons on one row, so ◀ ▶ walk that row; a movie has Back above its buttons
        if (series) Line.Views { listOf(backButton) + shownChildren(buttonsRow) } else Line.Views { listOf(backButton) },
        if (series) null else Line.Views { shownChildren(buttonsRow) },
        if (episodesBox.visibility == View.VISIBLE) Line.Views { shownChildren(seasonsRow) } else null,
        if (episodesBox.visibility == View.VISIBLE) Line.Strip(episodesList, vertical = series) else null,
    )

    private fun sheetLines(): List<Line> = listOfNotNull(
        if (addonRow.childCount > 0) Line.Views { shownChildren(addonRow) } else null,
        Line.Views { shownChildren(qualityRow) },
        Line.Views { shownChildren(mustRow) },
        Line.Views { listOf(sheetShow, sheetClear) },
    )

    private fun sheetOpen() = sheet?.visibility == View.VISIBLE

    private fun rightLines(): List<Line> = listOfNotNull(
        Line.Views { listOf(filterButton) },
        if (filtersOpen && sheet == null && addonRow.childCount > 0) Line.Views { shownChildren(addonRow) } else null,
        if (filtersOpen && sheet == null) Line.Views { shownChildren(qualityRow) + shownChildren(mustRow) } else null,
        if ((sourcesList.adapter?.itemCount ?: 0) > 0) Line.Strip(sourcesList, vertical = true) else null,
    )

    private fun itemAt(list: RecyclerView, pos: Int, then: (View) -> Unit = {}) {
        val n = list.adapter?.itemCount ?: 0
        if (pos !in 0 until n) return
        list.findViewHolderForAdapterPosition(pos)?.itemView?.let { if (it.requestFocus()) { then(it); return } }
        list.scrollToPosition(pos)
        list.post { list.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
    }

    /** Lands on a line: its chosen chip (or first), or the list's first item */
    private fun enter(line: Line) {
        when (line) {
            is Line.Views -> line.views().let { v -> (v.firstOrNull { it.isSelected } ?: v.firstOrNull())?.requestFocus() }
            is Line.Strip -> {
                val chosen = (line.list.adapter as? EpisodeRows)?.let { a -> a.items.indexOfFirst { it.optString("id") == a.chosen } } ?: -1
                itemAt(line.list, if (chosen >= 0) chosen else 0)
            }
        }
    }

    private fun goToSide(toRight: Boolean) {
        // ◀ out of the download list puts the play sources back
        if (!toRight && downloading) { leaveDownload(); return }
        val last = if (toRight) lastRight else lastLeft
        if (last != null && last.isAttachedToWindow && last.isShown && last.requestFocus()) return
        if (toRight) rightLines().let { (it.lastOrNull { l -> l is Line.Strip } ?: it.firstOrNull())?.let(::enter) }
        else if (series && episodesBox.visibility == View.VISIBLE) enter(Line.Strip(episodesList, vertical = true))
        else playButton.requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (event.action != KeyEvent.ACTION_DOWN || code !in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT))
            return super.dispatchKeyEvent(event)
        val f = currentFocus ?: return super.dispatchKeyEvent(event)
        // the filter sheet keeps the remote inside it until it closes
        val inSheet = sheetOpen()
        if (inSheet && !inside(sheet!!, f)) { sheetLines().firstOrNull()?.let(::enter); return true }
        val onRight = !inSheet && inside(rightPane, f)
        if (!inSheet && !onRight && !inside(leftPane, f)) return super.dispatchKeyEvent(event)
        val lines = when { inSheet -> sheetLines(); onRight -> rightLines(); else -> leftLines() }
        val li = lines.indexOfFirst { l ->
            when (l) { is Line.Views -> l.views().any { inside(it, f) }; is Line.Strip -> inside(l.list, f) }
        }
        if (li < 0) return super.dispatchKeyEvent(event)
        val line = lines[li]
        // position along the line, and how long it is
        val (pos, count) = when (line) {
            is Line.Views -> line.views().let { v -> v.indexOfFirst { inside(it, f) } to v.size }
            is Line.Strip -> (line.list.findContainingItemView(f)?.let { line.list.getChildAdapterPosition(it) } ?: 0) to (line.list.adapter?.itemCount ?: 0)
        }
        val alongIsVertical = line is Line.Strip && line.vertical
        // a series folds its description away once ▲ ▼ move through the episodes, and brings it back on the title row
        if (series && !onRight && !inSheet && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN))
            leftPane.post { currentFocus?.let { now -> if (inside(leftPane, now)) fold(inside(episodesBox, now)) } }
        fun step(d: Int): Boolean {
            val to = pos + d
            if (to !in 0 until count) return false
            when (line) { is Line.Views -> line.views()[to].requestFocus(); is Line.Strip -> itemAt(line.list, to) }
            return true
        }
        fun lineUp() { if (li > 0) enter(lines[li - 1]) }
        fun lineDown() { if (li < lines.size - 1) enter(lines[li + 1]) }
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> if (alongIsVertical) { if (!step(-1)) lineUp() } else lineUp()
            // Down from the last line on the left (a movie's buttons) goes to the sources: no need to walk past every icon
            KeyEvent.KEYCODE_DPAD_DOWN -> if (alongIsVertical) step(+1) else if (li < lines.size - 1) lineDown() else if (!onRight && !inSheet) goToSide(toRight = true)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (alongIsVertical || !step(-1)) { if (onRight) goToSide(toRight = false) }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (alongIsVertical || !step(+1)) {
                if (!onRight && !inSheet) goToSide(toRight = true)
                // ▶ at the right edge of the sources opens the filter sheet, on every page (Bikram, 2026-11-27)
                else if (onRight && line is Line.Strip && sheet != null && !downloading) showFilters(true)
            }
        }
        return true
    }

    /** The one 0.3 s slide between the show's description and the full season and episode list */
    private fun fold(on: Boolean) {
        val b = blurb ?: return
        if (folded == on) return
        folded = on
        android.transition.TransitionManager.beginDelayedTransition(leftPane as ViewGroup, android.transition.AutoTransition().setDuration(300))
        b.visibility = if (on) View.GONE else View.VISIBLE
    }

    private fun fill(meta: JSONObject) {
        val name = meta.optString("name").ifEmpty { item.name }
        val poster = meta.optString("poster").ifEmpty { item.poster }
        item = item.copy(name = name, poster = poster, background = meta.optString("background").ifEmpty { item.background },
            description = meta.optString("description").ifEmpty { item.description })
        title.text = name
        desc.text = item.description
        val logoUrl = meta.optString("logo")
        if (logoUrl.startsWith("http")) logo.load(logoUrl) {
            // a film's logo stands in for its name; a show keeps its name on the top line
            listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE; if (!series) title.visibility = View.GONE })
        }
        facts.text = android.text.SpannableStringBuilder().apply {
            fun line(name: String, value: String) {
                if (value.isEmpty()) return
                if (length > 0) append("\n")
                val start = length
                append(name).append("  ")
                setSpan(android.text.style.ForegroundColorSpan(Ui.TEXT), start, length, 0)
                setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, length, 0)
                append(value)
            }
            fun names(key: String, n: Int) = meta.optJSONArray(key).strings().take(n).joinToString(", ")
            line("Starring", names("cast", 5))
            line("Director", names("director", 3))
            line("Writers", names("writer", 3))
            line("Country", meta.optString("country").takeIf { it != "null" }.orEmpty())
            line("Awards", meta.optString("awards").takeIf { it != "null" && it != "N/A" }.orEmpty())
        }
        // a show: Starring and the other facts beside its poster
        castLine?.text = facts.text
        blurbPoster?.let { pv -> poster.takeIf { it.startsWith("http") }?.let { pv.load(it) } }
        val seasonCount = meta.optJSONArray("videos").objects().map { it.optInt("season") }.filter { it > 0 }.distinct().size
        // IMDb from the add-on, then Rotten Tomatoes / Metacritic from OMDb once looked up
        fun paintMeta() {
            metaLine.text = (listOf(
                if (episodePage) episodeLabel else "",
                meta.optString("releaseInfo", meta.optString("year")),
                if (series && seasonCount > 0) "$seasonCount season${if (seasonCount == 1) "" else "s"}" else meta.optString("runtime"),
                meta.optJSONArray("genres").strings().take(3).joinToString(", "),
                meta.optString("imdbRating").takeIf { it.isNotEmpty() && it != "null" && Prefs.showImdb }?.let { "IMDb $it" }.orEmpty(),
            ) + Omdb.labels(item.id)).filter { it.isNotEmpty() }.joinToString("  ·  ")
        }
        paintMeta()
        Omdb.fetch(item.id) { if (!isDestroyed) paintMeta() }
        // Cinemeta's running time ("136 min", "2h 16min"), for the sources' bitrate
        meta.optString("runtime").let { r ->
            val h = Regex("""(\d+)\s*h""").find(r)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val m = Regex("""(\d+)\s*m""").find(r)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val mins = h * 60 + m
            if (mins in 1..600 && mins != adapter.runtimeMin) { adapter.runtimeMin = mins; adapter.notifyDataSetChanged() }
        }
        if (item.background.isNotEmpty()) backdrop.load(item.background)
        trailerYt = Session.trailerId(meta)
        trailerButton.visibility = if (trailerYt != null) View.VISIBLE else View.GONE

        if (episodePage) {
            // the episode's own name, words and picture; the show's name stays on top
            val ep = meta.optJSONArray("videos").objects().firstOrNull { it.optString("id") == videoId }
            episodeLabel = labelFor(videoId, ep)
            val about = ep?.optString("overview").orEmpty().ifEmpty { ep?.optString("description").orEmpty() }
            if (about.isNotEmpty()) desc.text = about
            paintMeta()
            ep?.optString("thumbnail")?.takeIf { it.startsWith("http") }?.let { backdrop.load(it) }
            return
        }
        if (item.type == "series") {
            episodes = meta.optJSONArray("videos").objects()
                .filter { it.optInt("season") > 0 }
                .sortedWith(compareBy<JSONObject>({ it.optInt("season") }, { it.optInt("episode") }))
            if (episodes.isEmpty()) return
            // where you left off, else the first episode
            val last = Play.library[item.id]?.optJSONObject("state")?.optString("video_id")?.takeIf { it.isNotEmpty() && it != "null" }
            val start = episodes.firstOrNull { it.optString("id") == videoId }
                ?: episodes.firstOrNull { it.optString("id") == last }
                ?: episodes.first()
            episodesBox.visibility = View.VISIBLE
            val seasons = episodes.map { it.optInt("season") }.distinct()
            seasonsRow.removeAllViews()
            for (s in seasons) seasonsRow.addView(chip("Season $s").apply {
                tag = s
                setOnClickListener { showSeason(s) }
                // moving along the seasons shows each one's episodes
                val grow = onFocusChangeListener
                setOnFocusChangeListener { v, has -> grow?.onFocusChange(v, has); if (has && season != s) showSeason(s) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
            showSeason(start.optInt("season"))
            if (videoId != start.optString("id")) selectEpisode(start)
            else { episodeLabel = labelFor(videoId, start); (episodesList.adapter as? EpisodeRows)?.choose(videoId); forLine() }
            // the remote starts on the episode you're on, unless it has already moved
            val untouched = { currentFocus == null || currentFocus === playButton || currentFocus === backButton }
            if (untouched()) episodesList.post { if (untouched()) enter(Line.Strip(episodesList, vertical = true)) }
        }
    }

    private fun showSeason(s: Int) {
        season = s
        for (i in 0 until seasonsRow.childCount) seasonsRow.getChildAt(i).let { it.isSelected = it.tag == s }
        val list = episodes.filter { it.optInt("season") == s }
        val rowsOf = EpisodeRows(list, videoId, ::episodeState,
            onFocus = { ep -> focusEpisode(ep) },
            onPick = { ep -> pickEpisode(ep) },
            onTrailer = { yt, label -> Play.trailer(this, yt, "${item.name} · Season $s · $label") },
            onHold = { ep, v -> QuickMenu.menu(this, v, listOf(
                QuickMenu.Entry(R.drawable.ic_mq_info, "Episode page") { openEpisode(ep) },
                QuickMenu.Entry(R.drawable.ic_mq_play, "Play") { pickEpisode(ep) })) })
        episodesList.adapter = rowsOf
        val at = list.indexOfFirst { it.optString("id") == videoId }
        if (at > 0) episodesList.scrollToPosition(at)
        // the season's own trailers go at the top, before episode 1: Trailer 1, Trailer 2…
        lifecycleScope.launch {
            val yts = try { Tmdb.seasonTrailers(item.id.substringBefore(':'), s) } catch (_: Exception) { emptyList() }
            if (season != s || episodesList.adapter !== rowsOf || yts.isEmpty()) return@launch
            rowsOf.addTrailers(yts.mapIndexed { i, yt ->
                JSONObject().put("trailer", yt).put("name", "Trailer ${i + 1}").put("thumbnail", "https://img.youtube.com/vi/$yt/mqdefault.jpg")
            })
            // the episode you're on stays in view under the trailers
            if (at > 0 && !episodesList.hasFocus()) episodesList.scrollToPosition(at + yts.size)
        }
    }

    /** One episode on its own page, laid out like a film's */
    private fun openEpisode(ep: JSONObject) {
        startActivity(android.content.Intent(this, TitleActivity::class.java)
            .putExtra("id", item.id).putExtra("type", item.type).putExtra("name", item.name)
            .putExtra("poster", item.poster).putExtra("background", item.background)
            .putExtra("description", item.description).putExtra("videoId", ep.optString("id")).putExtra("episodePage", true))
    }

    /** OK on an episode plays it (resuming where you left off, on the source you used last); its sources load first if needed */
    private fun pickEpisode(ep: JSONObject) {
        episodeFocus?.cancel()
        if (ep.optString("id") == videoId && asking == 0 && sources.isNotEmpty()) { pick()?.let { play(it) }; return }
        autoplay = true
        if (ep.optString("id") != videoId) selectEpisode(ep) else loadSources()
    }

    /** ▲ ▼ through the episodes: the sources follow the one the remote rests on */
    private fun focusEpisode(ep: JSONObject) {
        episodeFocus?.cancel()
        if (ep.optString("id") == videoId) return
        episodeFocus = lifecycleScope.launch { kotlinx.coroutines.delay(350); selectEpisode(ep) }
    }

    private fun selectEpisode(ep: JSONObject) {
        videoId = ep.optString("id")
        episodeLabel = labelFor(videoId, ep)
        (episodesList.adapter as? EpisodeRows)?.choose(videoId)
        // ▶ lands at the top of the new episode's sources
        lastRight = null
        forLine()
        loadSources()
    }

    /** "for S1 · E3 The Quiet Island · best first" over the sources */
    private fun forLine() { sourcesFor?.text = if (episodeLabel.isEmpty()) "" else "for $episodeLabel · best first" }

    /** An episode's line under its name: "50 min left" with how far in, or when it aired (or will) */
    private fun episodeState(ep: JSONObject): Pair<String, Float> {
        val state = Play.library[item.id]?.optJSONObject("state")
        if (state != null && state.optString("video_id") == ep.optString("id")) {
            val at = state.optLong("timeOffset"); val len = state.optLong("duration")
            if (at > 0 && len > 0) return "${((len - at) / 60_000).coerceAtLeast(1)} min left" to (at.toFloat() / len).coerceIn(0f, 1f)
        }
        val day = ep.optString("released").take(10)
        val date = try { java.time.LocalDate.parse(day) } catch (_: Exception) { null } ?: return "" to 0f
        val shown = date.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy"))
        return (if (date.isAfter(java.time.LocalDate.now())) "Coming $shown" else "Aired $shown") to 0f
    }

    private fun labelFor(id: String, ep: JSONObject?): String {
        val parts = id.split(':')
        val se = if (parts.size >= 3) "S${parts[parts.size - 2]} E${parts.last()}" else ""
        val name = if (ep == null) "" else ep.optString("name", ep.optString("title"))
        return listOf(se, name).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** Every add-on with streams is asked at once; the list fills in as each one answers */
    private fun loadSources() {
        loadJob?.cancel()
        sources.clear()
        counts.clear()
        failed.clear()
        addonFilter = null
        render()
        val id = videoId
        showAll = false
        val askers = Session.addons.filter { it.supports("stream", item.type, id) && Prefs.streamsOn(it.id) }
        val emby = Emby.signedIn
        if (askers.isEmpty() && !emby) { sourcesStatus.text = "None of your add-ons has sources for this"; return }
        asking = askers.size + if (emby) 1 else 0
        status()
        setPlay(playWord(), "Finding sources…")
        loadJob = lifecycleScope.launch {
            // Bikram's own Emby copies, matched by IMDb id, listed with the add-ons' sources
            val embyJob = if (!emby) null else launch {
                val embyKey = "emby|${item.type}|$id"
                val got = SourceCache.get(embyKey) ?: withTimeoutOrNull(15_000) {
                    try { Emby.sources(item.type, id) } catch (e: Exception) { failed["Emby"] = e.message ?: "error"; null }
                }
                if (got == null && "Emby" !in failed) failed["Emby"] = "timed out"
                if (got != null) SourceCache.put(embyKey, got)
                android.util.Log.i("MarqueeStreams", "addon=Emby streams=${got?.size ?: 0}")
                asking--
                if (!got.isNullOrEmpty()) counts["Emby"] = got.size
                merge(got.orEmpty())
                addonChips()
                status()
            }
            val jobs = listOfNotNull(embyJob) + askers.map { a ->
                launch {
                    val started = System.currentTimeMillis()
                    var http = "ok"
                    val cacheKey = "${a.id}|${item.type}|$id"
                    SourceCache.get(cacheKey)?.let { hit ->
                        asking--
                        if (hit.isNotEmpty()) counts[a.name] = hit.size
                        merge(hit); addonChips(); status()
                        return@launch
                    }
                    suspend fun ask() = withTimeoutOrNull(30_000) {
                        try { Api.get(a.streamUrl(item.type, id)).optJSONArray("streams").objects().map { Source(a, it) } }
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
                        .filterNot { it.provider.startsWith("searchsrc") && it.otherFilm(item.name) }
                    android.util.Log.i("MarqueeStreams", "addon=${a.name} host=${android.net.Uri.parse(a.base).host} http=$http streams=${got?.size ?: 0} withUrl=${playable.size} ms=${System.currentTimeMillis() - started}")
                    asking--
                    // (Local Files only answers when the Stremio app's own server is running: not a failure worth showing)
                    val local = android.net.Uri.parse(a.base).host.let { it == "127.0.0.1" || it == "localhost" }
                    if (got == null && !local) failed[a.name] = http
                    if (playable.isNotEmpty()) counts[a.name] = playable.size
                    if (got != null) SourceCache.put(cacheKey, playable)
                    merge(playable)
                    addonChips()
                    status()
                }
            }
            // a film Emby doesn't have can be downloaded through movielib: the ⬇ button shows once Emby has answered
            if (item.type != "series") launch { embyJob?.join(); decideDownload() }
            if (autoplay) {
                withTimeoutOrNull(12_000) { jobs.joinAll() }
                autoplay = false
                pick()?.let { play(it) }
            }
            jobs.joinAll()
            if (sources.isEmpty()) setPlay(playWord(), "No sources")
        }
    }

    /** "8 sources", plus any add-on that failed (the ones with nothing for this title stay quiet) */
    private fun status() {
        waiting()
        if (downloading) { sourcesStatus.text = releaseStatus; return }
        val parts = mutableListOf<String>()
        parts += if (sources.isEmpty() && asking == 0) "No sources found" else "${sources.size} sources"
        if (asking > 0) parts += "still asking $asking"
        failed.forEach { (name, why) -> parts += "$name failed ($why)" }
        sourcesStatus.text = parts.joinToString(" · ")
    }

    /** One chip per add-on that had sources: All · swarmio 5 · aggsrc 3 */
    private fun addonChips() {
        val had = addonRow.findFocus() != null
        addonRow.removeAllViews()
        val shownCounts = if (downloading) releaseCounts else counts
        val names = listOf<String?>(null) + shownCounts.keys
        for (n in names) {
            // the add-on's own name only ("aggsrc", not "aggsrc | hosted"), so the chips fit the panel
            addonRow.addView(chip(if (n == null) "All" else "${n.substringBefore(" | ").trim()} ${shownCounts[n]}").apply {
                isSelected = n == addonFilter
                setOnClickListener {
                    addonFilter = n
                    for (i in 0 until addonRow.childCount) addonRow.getChildAt(i).isSelected = addonRow.getChildAt(i) == this
                    render()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
        if (had) addonRow.getChildAt(names.indexOf(addonFilter).coerceAtLeast(0))?.requestFocus()
    }

    private fun merge(got: List<Source>) {
        val best = LinkedHashMap<String, Source>()
        for (s in sources + got) { val old = best[s.key]; if (old == null || s.score > old.score) best[s.key] = s }
        sources.clear()
        sources.addAll(best.values.sortedByDescending { it.score })
        render()
    }

    private fun showFilters(open: Boolean) {
        filtersOpen = open
        val box = sheet ?: filtersBox
        box.visibility = if (open) View.VISIBLE else View.GONE
        // the sources panel beside an open sheet turns almost solid, so the list never shows through twice
        if (sheet != null && ::rightPane.isInitialized) rightPane.background = round(if (open) Ui.SHEET_PANEL else Ui.PANEL, 12, this)
        if (open) (shownChildren(addonRow).firstOrNull { it.isSelected } ?: shownChildren(qualityRow).firstOrNull())?.requestFocus()
        filterLabel()
    }

    /** "Filter", or what's on and how many sources it leaves: "Filter: 4K + DV · 23" */
    private fun filterLabel() {
        val on = listOfNotNull(addonFilter, filter.takeIf { it != "All" }) + TOGGLES.filter { it in toggles }
        // the filter pill says what's on, and its chevron that ▶ opens the sheet: "All · Any quality ›"
        filterButton.text = if (sheet != null) { if (on.isEmpty()) "All · Any quality  ›" else "${on.joinToString(" + ")} · ${adapter.items.size}  ›" }
            else (if (filtersOpen) "▴ " else "▾ ") + if (on.isEmpty()) "Filter" else "Filter: ${on.joinToString(" + ")} · ${adapter.items.size}"
        filterButton.isSelected = on.isNotEmpty()
        if (sheet != null) {
            val all = limited(listed()).size
            sheetCount.text = if (on.isEmpty()) "$all sources" else "$all → ${adapter.items.size} sources"
            setPill(sheetShow, null, "Show ${adapter.items.size} sources")
        }
    }

    private fun limited(list: List<Source>) = Source.limited(list)

    /** What the panel lists: sources to play, or releases to download */
    private fun listed(): List<Source> = if (downloading) releases else sources

    private fun ranked(): List<Source> = limited(listed()).let { l ->
        if (!downloading) l
        // Download (Bikram, 2026-11-27: "for download feednet"): within a resolution, feednet comes before any
        // swarm, cached or not; otherwise the usual order, DTS last
        else l.sortedWith(compareByDescending<Source> { when { it.res >= 2160 -> 4; it.res >= 1080 -> 2; it.res >= 720 -> 1; else -> 0 } }
            .thenBy { if (movielib.kind(it) == movielib.Kind.feednet) 0 else 1 }
            .thenBy { it.audio.startsWith("DTS") })
    }

    private fun render() {
        val must = if (downloading) toggles - "Instant" else toggles
        val all = ranked().filter {
            (addonFilter == null || it.addon.name == addonFilter) && when (filter) {
                "4K" -> it.res >= 2160
                "1080p" -> it.res in 1080..2159
                else -> true
            } && ("DV" !in must || it.dv) && ("Atmos" !in must || it.atmos) && ("Instant" !in must || it.instant)
        }
        // a default filter (Settings > Sources) never hides every source: drop the resolution, then the switches
        if (all.isEmpty() && !filtersTouched && addonFilter == null && listed().isNotEmpty() && (filter != "All" || must.isNotEmpty())) {
            if (filter != "All") filter = "All" else toggles.clear()
            markFilters()
            return render()
        }
        // the best few of each resolution; the rest wait behind "More"
        val per = Prefs.perRes
        val shown = if (downloading) {
            // Download: uncached swarms (slow) and disc images (m2ts, BDMV, ISO) wait behind "More"
            if (showAll) all.sortedBy { if (movielib.disc(it) || movielib.kind(it) == movielib.Kind.swarm) 1 else 0 }
            else all.filter { !movielib.disc(it) && movielib.kind(it) != movielib.Kind.swarm }
        } else if (per <= 0 || showAll) all else {
            val seen = HashMap<Int, Int>()
            all.filter { s -> val tier = when { s.res >= 2160 -> 4; s.res >= 1080 -> 2; s.res >= 720 -> 1; else -> 0 }
                (seen.merge(tier, 1, Int::plus) ?: 0) <= per }
        }
        val before = adapter.items.map { it.key } + if (adapter.more > 0) listOf("\u0000more") else emptyList()
        adapter.items = shown
        adapter.more = all.size - shown.size
        adapter.download = downloading
        adapter.resumeKey = if (!downloading && resumeMs() > 30_000) pick()?.key.orEmpty() else ""
        adapter.swapIn(before, shown.map { it.key } + if (adapter.more > 0) listOf("\u0000more") else emptyList(), { a, b -> a == b })
        filterLabel()
        waiting()
        if (!downloading) pick()?.let { best -> setPlay(playWord(), (listOf(best.resLabel, best.pictureLabel, best.audio).filter { it.isNotEmpty() && it != "SDR" }).joinToString(" · ")) }
    }

    /** While Play / Resume has the focus, the source it will play is lit in the list (and scrolled to) */
    private fun litWithPlay() {
        val before = playButton.onFocusChangeListener
        playButton.setOnFocusChangeListener { v, has ->
            before?.onFocusChange(v, has)
            adapter.lit = has
            val key = pick()?.key
            val at = adapter.items.indexOfFirst { it.key == key }
            if (at >= 0) { adapter.notifyItemChanged(at); if (has && ::sourcesList.isInitialized) sourcesList.scrollToPosition(at) }
        }
    }

    /** Play's words: the pill's on a series, the round button's name on a movie ("Resume · 4K DV") */
    private fun setPlay(word: String, sub: String?) {
        val b = playButton
        if (b is LinearLayout) { setPill(b, null, word, sub); return }
        if (sub != null) playSub = sub
        b.contentDescription = listOf(word, playSub).filter { it.isNotEmpty() }.joinToString("  ·  ")
    }
    private var playSub = ""

    private fun resumeMs(): Long {
        val state = Play.library[item.id]?.optJSONObject("state") ?: return 0
        if (item.type == "series" && state.optString("video_id") != videoId) return 0
        return state.optLong("timeOffset")
    }

    /** What Play plays: when resuming, the source you were watching last (if it's still offered), else the best one */
    private fun pick(): Source? {
        val best = limited(sources).firstOrNull()
        if (resumeMs() <= 30_000) return best
        val last = Prefs.text("last_source:$videoId").ifEmpty { return best }
        return sources.firstOrNull { it.key == last } ?: best
    }

    private fun playWord() = (if (resumeMs() > 30_000) "Resume" else "Play") +
        if (series) videoId.split(':').takeIf { it.size >= 3 }?.let { " S${it[it.size - 2]} · E${it.last()}" }.orEmpty() else ""


    private fun play(source: Source) {
        val at = resumeMs()
        val next = nextEpisode()
        fun go(from: Long) = lifecycleScope.launch { Play.start(this@TitleActivity, item, videoId, episodeLabel, source, Session.addons, from, next) }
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
        val sorted = episodes.sortedWith(compareBy({ it.optInt("season") }, { it.optInt("episode") }))
        val i = sorted.indexOfFirst { it.optString("id") == videoId }
        val n = sorted.getOrNull(i + 1)?.takeIf { i >= 0 } ?: return null
        return Play.Next(n.optString("id"), labelFor(n.optString("id"), n), n.optString("thumbnail"))
    }

    // ---- Download ----

    /** After Emby answers: a film it has is "In your library"; one it doesn't, with movielib set up, gets the ⬇ button */
    private fun decideDownload() {
        val b = downloadButton ?: return
        if (!movielib.enabled || sent) return
        val imdb = item.id.substringBefore(':')
        if (counts.containsKey("Emby")) {
            // already in the library: ⬇ fetches another copy in its place (a wrong file, a better release)
            movielib.forget(imdb)
            // what you have: "✓ In your library · 4K DV · 34.5 GB WEB-DL"
            val mine = sources.firstOrNull { it.local }
            note("✓ In your library" + (mine?.let { m -> listOf(listOf(m.resLabel, m.pictureLabel).filter { it.isNotEmpty() && it != "SDR" }.joinToString(" "), listOf(m.size, m.kind).filter { it.isNotEmpty() }.joinToString(" ")).filter { it.isNotEmpty() }.joinToString(" · ").takeIf { it.isNotEmpty() }?.let { " · $it" } } ?: ""))
            redownload = true
            b.visibility = View.GONE
            replaceButton?.visibility = View.VISIBLE
            return
        }
        // already downloading (from this TV or anywhere else): show how it's going instead of the button,
        // so a second copy is never started by mistake. Only this film is asked about.
        lifecycleScope.launch {
            val id = movielib.sentId(imdb).takeIf { it > 0 }
                ?: try { movielib.lookup(imdb)?.id?.takeIf { it > 0 } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            val p = id?.let { try { movielib.progress(it) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null } }
            if (id != null && p != null && p.line != null && !p.done) {
                movielibId = id; sent = true; b.visibility = View.GONE; note(p.line); bar(p.pct); follow()
            } else {
                // a download that was cancelled or finished elsewhere: offer the button again
                if (movielib.sentId(imdb) > 0) movielib.forget(imdb)
                if (id != null) movielibId = id
                if (p?.done == true) {
                    // movielib has a file Emby hasn't picked up yet: it's a copy you have, so ⟳ replaces it
                    note(p.line.orEmpty())
                    redownload = true
                    b.visibility = View.GONE
                    replaceButton?.visibility = View.VISIBLE
                } else {
                    note("Not in your library · ⬇ to download")
                    b.visibility = View.VISIBLE
                }
            }
        }
    }

    /** The film is in the library already: the release picked in Download replaces the copy movielib has */
    private var redownload = false

    private fun askRedownload() {
        if (downloading) { enterDownload(); return }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Replace your copy?")
            .setMessage("Pick a release in the list. Only when you choose one does Marquee delete the copy you have and download the new one in its place.")
            .setPositiveButton("Pick a release") { _, _ -> enterDownload() }
            .setNegativeButton("Keep my copy", null)
            .show()
    }

    private var followJob: Job? = null

    /** While the page is open, the line under the buttons follows the sent film through movielib's queue (every 5 s) */
    private fun follow() {
        followJob?.cancel()
        val id = movielibId.takeIf { it > 0 } ?: return
        val imdb = item.id.substringBefore(':')
        followJob = lifecycleScope.launch {
            var gone = 0
            while (true) {
                // nothing is asked while another page covers this one
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) { kotlinx.coroutines.delay(5_000); continue }
                val p = try { movielib.progress(id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
                when {
                    p == null -> {}
                    p.done -> { cancelButton?.visibility = View.GONE; bar(-1); note(p.line.orEmpty()); movielib.forget(imdb); return@launch }
                    p.line != null -> { gone = 0; cancelButton?.visibility = View.VISIBLE; replaceButton?.visibility = View.GONE; note(p.line); bar(p.pct) }
                    // not in the queue yet (just sent), or taken out of it: give up after a minute
                    // left the queue without a file (cancelled in movielib or failed): Download comes back
                    ++gone > 12 -> { cancelButton?.visibility = View.GONE; bar(-1); movielib.forget(imdb); sent = false; note("Not downloading any more · ⬇ to download"); downloadButton?.visibility = View.VISIBLE; return@launch }
                }
                kotlinx.coroutines.delay(5_000)
            }
        }
    }

    /** ✕: asks first, then stops the download and brings Download back so another release can be picked */
    private fun askCancel() {
        val id = movielibId.takeIf { it > 0 } ?: return
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Stop this download?")
            .setMessage("Marquee takes it out of movielib and the download client, and movielib won't pick that release again. You can then download another one.")
            .setPositiveButton("Cancel download") { _, _ ->
                lifecycleScope.launch {
                    try { movielib.cancel(id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                        Toast.makeText(this@TitleActivity, "Couldn't cancel it (${e.message})", Toast.LENGTH_LONG).show(); return@launch
                    }
                    followJob?.cancel()
                    movielib.forget(item.id.substringBefore(':'))
                    sent = false
                    cancelButton?.visibility = View.GONE
                    note("Download cancelled · pick another release with ⬇")
                    bar(-1)
                    downloadButton?.apply { visibility = View.VISIBLE; requestFocus() }
                }
            }
            .setNegativeButton("Keep it", null)
            .show()
    }

    private fun bar(pct: Int) { downloadBar?.apply { visibility = if (pct >= 0) View.VISIBLE else View.GONE; if (pct >= 0) progress = pct } }

    private fun note(text: String) { downloadNote?.apply { this.text = text; visibility = if (text.isEmpty()) View.GONE else View.VISIBLE } }

    /**
     * ⬇: the right panel lists what can be downloaded, best first, with the same cards and Filter. The
     * add-on's swarms (swarmio) are there at once, since they go straight to movielib's swarm client;
     * the releases from movielib's own indexers join them when the slower live search answers.
     */
    private fun enterDownload() {
        if (downloading) { goToSide(toRight = true); return }
        downloading = true
        panelHeading.text = if (redownload) "Replace your copy" else "Download"
        addonHead.text = "FROM"
        (0 until mustRow.childCount).map { mustRow.getChildAt(it) }.firstOrNull { it.tag == "Instant" }?.visibility = View.GONE
        addonFilter = null
        showAll = false
        lastRight = null
        // the swarms the add-ons already gave this page, ready to send
        val swarms = sources.mapNotNull { movielib.fromStream(it) }
        val have = releases.map { it.key }.toSet()
        releases.addAll(swarms.filter { it.key !in have })
        countReleases()
        if (!indexersDone) { searching = true; releaseStatus = releaseLine() }
        addonChips(); status(); render()
        if (releases.isNotEmpty()) goToSide(toRight = true)
        if (indexersDone) return
        releaseJob?.cancel()
        releaseJob = lifecycleScope.launch {
            var why: String? = null
            try {
                val got = movielib.releases(movielibMovie())
                val keys = releases.map { it.key }.toSet()
                releases.addAll(got.filter { it.key !in keys })
                indexersDone = true
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { why = e.message ?: "no answer" }
            searching = false
            countReleases()
            releaseStatus = releaseLine(why)
            if (!downloading) return@launch
            addonChips(); status(); render()
            if (releases.isNotEmpty() && currentFocus.let { it == null || it === downloadButton }) goToSide(toRight = true)
        }
    }

    private fun countReleases() {
        val sorted = releases.sortedByDescending { it.score }
        releases.clear(); releases.addAll(sorted)
        releaseCounts.clear()
        for (s in releases) releaseCounts.merge(s.addon.name, 1, Int::plus)
    }

    /** "6 swarms · searching your indexers…", "6 swarms · 14 from your indexers · best first" */
    private fun releaseLine(failed: String? = null): String {
        val swarms = releases.count { it.json.has("push") }
        val indexed = releases.size - swarms
        val parts = mutableListOf<String>()
        if (swarms > 0) parts += "$swarms swarms"
        when {
            searching -> parts += "searching your indexers…"
            failed != null -> parts += "indexers failed ($failed)"
            indexed > 0 -> parts += "$indexed from your indexers"
            else -> parts += "nothing on your indexers"
        }
        if (!searching && releases.isNotEmpty()) parts += "best first"
        return parts.joinToString(" · ")
    }

    /** The film's id in movielib, adding it (unmonitored, no search) when movielib doesn't have it yet */
    private suspend fun movielibMovie(): Int = movieLock.withLock {
        if (movielibId == 0) {
            val m = movielib.lookup(item.id.substringBefore(':')) ?: throw ApiError("movielib doesn't know this film")
            if (m.id > 0) movielibId = m.id else { movielibId = movielib.add(m); addedHere = true }
        }
        movielibId
    }

    /** The spinner in the middle while the list is empty and the indexers are out; a thin bar over the list after */
    private fun waiting() {
        val wait = downloading && searching
        val empty = adapter.items.isEmpty()
        waitBox?.visibility = if (wait && empty) View.VISIBLE else View.GONE
        waitBar?.visibility = if (wait && !empty) View.VISIBLE else View.GONE
    }

    /** Back (or ◀): the play sources come back; a film added here only to look is taken out of movielib again */
    private fun leaveDownload() {
        if (!downloading) return
        downloading = false
        releaseJob?.cancel()
        searching = false
        waiting()
        panelHeading.text = "Sources"
        addonHead.text = "ADD-ON"
        (0 until mustRow.childCount).map { mustRow.getChildAt(it) }.firstOrNull { it.tag == "Instant" }?.visibility = View.VISIBLE
        addonFilter = null
        showAll = false
        lastRight = null
        addonChips(); status(); render()
        (downloadButton?.takeIf { it.isShown } ?: playButton).requestFocus()
    }

    /** OK on a release: movielib sends it to its download client and imports it when it lands; Emby adds it from there */
    private fun send(s: Source) {
        val what = listOf(s.resLabel, s.pictureLabel, s.audio).filter { it.isNotEmpty() && it != "SDR" }.joinToString(" ")
        val facts = listOf(what, s.size, movielib.kind(s).label.lowercase().replaceFirstChar { it.uppercase() }).filter { it.isNotEmpty() }.joinToString(" · ")
        val eta = movielib.estimate(s.sizeBytes)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(if (redownload) "Replace your copy with this?" else "Download this?")
            .setMessage(facts + "\n" + listOf(eta, "lands in Emby when done").filter { it.isNotEmpty() }.joinToString(" · ") +
                if (redownload) "\nYour current copy is deleted first." else "")
            .setPositiveButton(if (redownload) "Replace" else "Download") { _, _ -> sendNow(s) }
            .setNegativeButton("Back", null)
            .show()
    }

    private fun sendNow(s: Source) {
        Toast.makeText(this, "Sending to movielib…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val client = try {
                val id = movielibMovie()
                // movielib only imports an upgrade over a file it has, and its profiles allow none: any copy
                // movielib still has goes first, so the release picked here always imports (even when Emby
                // hadn't shown the copy yet and the page offered ⬇ rather than ⟳)
                movielib.dropFiles(id)
                if (s.json.has("push")) movielib.push(id, s)
                else try { movielib.grab(id, s) } catch (_: movielib.NotInCache) {
                    // movielib forgets a search after a while: search again and send the same release
                    val guid = s.json.optJSONObject("movielib")?.optString("guid")
                    val again = movielib.releases(id).firstOrNull { it.json.optJSONObject("movielib")?.optString("guid") == guid }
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
            Toast.makeText(this@TitleActivity, "Sent to $client via movielib. Emby adds it when it lands.", Toast.LENGTH_LONG).show()
            val what = listOf(s.resLabel, s.pictureLabel).filter { it.isNotEmpty() && it != "SDR" }.joinToString(" ")
            note("Sent to ${client} via movielib${if (what.isNotEmpty()) " · $what" else ""} · waiting for it to start")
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
        if (::playButton.isInitialized) { updateWatchButton(); sources.firstOrNull()?.let { render() } ?: setPlay(playWord(), null) }
    }

    private fun updateWatchButton() {
        val on = Play.inWatchlist(item.id)
        val icon = if (on) R.drawable.ic_mq_check else R.drawable.ic_mq_add
        when (val b = watchButton) {
            is LinearLayout -> setPill(b, icon, "My List")
            is ImageView -> { b.setImageResource(icon); b.contentDescription = if (on) "Remove from My List" else "Add to My List" }
        }
    }

    private fun toggleWatchlist() {
        val on = !Play.inWatchlist(item.id)
        Play.setWatchlist(item, on) { ok ->
            if (ok) updateWatchButton() else Toast.makeText(this, "Couldn't update My List", Toast.LENGTH_SHORT).show()
        }
    }
}

private val TOGGLES = listOf("DV", "Atmos", "Instant")

/**
 * The sources list, one card each:
 *   [  4K  ]  ⚡ INSTANT  EXTENDED  WEB      19.4 GB
 *   [  DV  ]  Dune.Part.Two.2024.2160p.WEB-DL…
 *   [ DD+  ]  swarmio · RD+
 *   [Atmos ]
 */
class SourcesAdapter(private val onPlay: (Source) -> Unit, private val onMore: () -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    /** The title's running time in minutes (Cinemeta's), for the bitrate of sources whose add-on gives none */
    var runtimeMin = 0
    var items: List<Source> = emptyList()
    /** The source Resume plays (the one you were watching): marked "Resume" */
    var resumeKey = ""
    /** True while Play / Resume has the focus: the source it plays gets an orange outline */
    var lit = false
    /** Sources left out by Settings → Sources per resolution: a "More" line at the end shows them */
    var more = 0
    /** Listing releases to download: each card says where it comes from and how long it takes, the first is the best pick */
    var download = false

    init { setHasStableIds(true) }
    override fun getItemId(position: Int) = if (position >= items.size) -1L else items[position].key.hashCode().toLong()
    override fun getItemCount() = items.size + if (more > 0) 1 else 0
    override fun getItemViewType(position: Int) = if (position >= items.size) 1 else 0

    private class MoreHolder(val text: TextView) : RecyclerView.ViewHolder(text)

    class Holder(view: View, val main: LinearLayout, val stripe: View, val res: TextView, val pic: TextView, val badges: LinearLayout, val size: TextView,
                 val name: TextView, val from: TextView) : RecyclerView.ViewHolder(view)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        if (viewType == 1) return MoreHolder(ctx.label("", 13f, Ui.ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(ctx.dp(10), ctx.dp(12), ctx.dp(10), ctx.dp(12))
            isFocusable = true
            isClickable = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(Color.WHITE, 8, ctx))
                addState(intArrayOf(), round(Ui.BUTTON, 8, ctx))
            }
            setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Ui.BG, Ui.ACCENT)))
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(4) }
        }
        val main = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dp(6), ctx.dp(5), ctx.dp(10), ctx.dp(5))
            isFocusable = true
            isClickable = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(Ui.SURFACE_2, 8, ctx, 2, Color.WHITE))
                addState(intArrayOf(), round(Color.TRANSPARENT, 8, ctx))
            }
        }
        // no coloured strip on the left (Bikram: it made the list busy); the provider's colour stays on its name
        val stripe = View(ctx)
        // the tile: resolution, the picture under it, then the sound
        val tile = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = round(Ui.SURFACE_2, 6, ctx)
            setPadding(ctx.dp(3), ctx.dp(3), ctx.dp(3), ctx.dp(3))
        }
        val res = ctx.label("", 14f, bold = true).apply { gravity = Gravity.CENTER }
        val pic = ctx.label("", 10f, Ui.ACCENT, bold = true).apply { gravity = Gravity.CENTER }
        val snd = ctx.label("", 10f, Ui.TEXT, bold = true).apply { gravity = Gravity.CENTER; tag = "snd" }
        val atmos = ctx.label("Atmos", 9f, Ui.MUTED, bold = true).apply { gravity = Gravity.CENTER; tag = "atmos" }
        tile.addView(res); tile.addView(pic); tile.addView(snd); tile.addView(atmos)
        tile.minimumHeight = ctx.dp(52)
        main.addView(tile, LinearLayout.LayoutParams(ctx.dp(68), LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(10) })
        main.tag = tile

        val words = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val badges = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(badges, LinearLayout.LayoutParams(0, wrap, 1f))
        val size = ctx.label("", 11f, Ui.MUTED, bold = true)
        top.addView(size)
        words.addView(top)
        // the file name scrolls when the card is focused
        val name = ctx.label("", 12f).apply {
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isDuplicateParentStateEnabled = false
        }
        words.addView(name, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, wrap).apply { topMargin = ctx.dp(3) })
        // last line: where it's from and the release group, the running time on the right
        val bottom = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // the add-on as its coloured chip (EMBY green, swarmIO purple, aggsrc teal), then the release group
        bottom.addView(ctx.addonChip("").apply { tag = "addon" }, LinearLayout.LayoutParams(wrap, wrap).apply { marginEnd = ctx.dp(8) })
        val from = ctx.label("", 11f, Ui.MUTED, bold = true)
        bottom.addView(from, LinearLayout.LayoutParams(0, wrap, 1f))
        // the running time as a chip, so it stands out
        val runs = ctx.label("", 11f, Ui.TEXT, bold = true).apply {
            tag = "runs"
            background = round(Ui.SURFACE_2, 10, ctx, 1, 0xFF6E7480.toInt())
            setPadding(ctx.dp(7), ctx.dp(2), ctx.dp(7), ctx.dp(2))
        }
        // its bitrate (size over running time) beside it: about what the connection must keep up to play it live
        val rate = ctx.label("", 11f, Ui.TEXT, bold = true).apply {
            tag = "rate"
            background = round(Ui.SURFACE_2, 10, ctx, 1, 0xFF6E7480.toInt())
            setPadding(ctx.dp(7), ctx.dp(2), ctx.dp(7), ctx.dp(2))
        }
        bottom.addView(rate, LinearLayout.LayoutParams(wrap, wrap).apply { marginEnd = ctx.dp(6) })
        bottom.addView(runs)
        words.addView(bottom, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, wrap).apply { topMargin = ctx.dp(2) })
        main.addView(words, LinearLayout.LayoutParams(0, wrap, 1f))
        row.addView(main, LinearLayout.LayoutParams(0, wrap, 1f))

        main.onFocusChangeListener = View.OnFocusChangeListener { _, has -> name.isSelected = has }
        return Holder(row, main, stripe, res, pic, badges, size, name, from)
    }

    override fun onBindViewHolder(vh: RecyclerView.ViewHolder, position: Int) {
        if (vh is MoreHolder) {
            vh.text.text = if (download) "More · $more hidden (uncached swarms, disc images)" else "More · $more other source${if (more == 1) "" else "s"}"
            vh.text.setOnClickListener { onMore() }
            return
        }
        val holder = vh as Holder
        val s = items[position]
        val ctx = holder.itemView.context
        holder.res.text = s.resLabel
        holder.pic.text = s.pictureLabel
        holder.pic.setTextColor(if (s.dv && !s.dv7) Ui.ACCENT else if (s.hdr) 0xFF5AA9FF.toInt() else Ui.MUTED)
        val tile = holder.main.tag as View
        tile.findViewWithTag<TextView>("snd").apply { text = s.soundLabel; visibility = if (s.soundLabel.isEmpty()) View.GONE else View.VISIBLE }
        tile.findViewWithTag<TextView>("atmos").visibility = if (s.atmos) View.VISIBLE else View.GONE
        holder.badges.removeAllViews()
        val resumes = s.key == resumeKey
        if (resumes) holder.badges.addView(ctx.label("▶ RESUME", 10f, Ui.ACCENT, bold = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(6) })
        holder.main.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), round(Ui.SURFACE_2, 8, ctx, 2, Color.WHITE))
            // the resume source is marked by its ▶ RESUME word and a soft fill, never a ring: rings mean focus
            addState(intArrayOf(), if (resumes && lit) round(Ui.SURFACE, 8, ctx) else round(Color.TRANSPARENT, 8, ctx))
        }
        val gap = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(4) } }
        if (download) {
            if (position == 0 && !movielib.disc(s) && movielib.kind(s) != movielib.Kind.swarm) holder.badges.addView(ctx.badge("★ BEST PICK", Badge.GOLD), gap())
            val k = movielib.kind(s)
            holder.badges.addView(ctx.badge(k.label, when (k) { movielib.Kind.feednet -> Badge.SOLID; movielib.Kind.CACHED -> Badge.GO; movielib.Kind.swarm -> Badge.WARN }), gap())
            if (movielib.disc(s)) holder.badges.addView(ctx.badge("DISC IMAGE", Badge.WARN), gap())
        }
        for ((text, kind) in s.badges()) holder.badges.addView(ctx.badge(text, kind), gap())
        holder.size.text = if (download) listOf(s.size, movielib.estimate(s.sizeBytes)).filter { it.isNotEmpty() }.joinToString(" · ") else s.size
        holder.name.text = s.fileName.ifEmpty { s.name }
        val addon = when {
            s.local -> "Emby"
            s.addon.name.contains("swarmio", true) -> "swarmio"
            else -> s.addon.name.substringBefore(" | ").trim()
        }
        (holder.from.parent as View).findViewWithTag<TextView>("addon").apply {
            text = addon.uppercase()
            background = round(Ui.addonColor(if (download) "download" else addon), 4, context)
        }
        // what the add-on got it from (searchsrc, clouddl…) when that's not the add-on itself, then the group
        val service = s.provider.takeIf { !it.startsWith("swarmio") && !it.equals(addon, true) }.orEmpty()
        holder.from.text = listOf(service, s.group).filter { it.isNotEmpty() }.joinToString("  ·  ")
        holder.from.setTextColor(Ui.MUTED)
        (holder.from.parent as View).findViewWithTag<TextView>("runs").apply { text = if (s.duration.isEmpty()) "" else "⏱ ${s.duration}"; visibility = if (s.duration.isEmpty()) View.GONE else View.VISIBLE }
        // Mbps from the file's size and its running time (the title's when the add-on gives none)
        val mins = s.minutes.takeIf { it > 0 } ?: runtimeMin
        val mbps = if (mins > 0 && s.sizeBytes > 0) s.sizeBytes * 8 / (mins * 60.0) / 1e6 else 0.0
        (holder.from.parent as View).findViewWithTag<TextView>("rate").apply {
            text = if (mbps >= 1) "%.0f Mbps".format(mbps) else ""
            visibility = if (mbps >= 1) View.VISIBLE else View.GONE
        }
        holder.main.contentDescription = "${s.resLabel} ${s.pictureLabel} ${s.audio} ${s.from}"
        holder.main.setOnClickListener { onPlay(s) }
    }
}

/**
 * A season's episodes, one under another:
 *   [ still ]  3 · The Quiet Island
 *   [▬▬▬    ]  22 min left
 *              The crew lands somewhere that is not on any chart.
 * The one whose sources are showing has a tangerine ring; the remote's has a white one.
 */
private const val EPISODE = 0
private const val TRAILER = 1

class EpisodeRows(list: List<JSONObject>, var chosen: String, private val state: (JSONObject) -> Pair<String, Float>,
                  private val onFocus: (JSONObject) -> Unit, private val onPick: (JSONObject) -> Unit,
                  private val onTrailer: (String, String) -> Unit,
                  /** Hold OK on an episode: its quick menu (Episode page first) */
                  private val onHold: (JSONObject, View) -> Unit = { _, _ -> }) : RecyclerView.Adapter<EpisodeRows.Holder>() {
    val items: MutableList<JSONObject> = list.toMutableList()

    /** The season's trailers, at the top of its episodes (Bikram, 2026-11-26) */
    fun addTrailers(trailers: List<JSONObject>) {
        items.addAll(0, trailers)
        notifyItemRangeInserted(0, trailers.size)
    }

    override fun getItemViewType(position: Int) = if (items[position].optString("trailer").isNotEmpty()) TRAILER else EPISODE
    class Holder(val row: LinearLayout, val image: ImageView, val number: TextView, val bar: View, val name: TextView, val meta: TextView, val blurb: TextView) : RecyclerView.ViewHolder(row)

    override fun getItemCount() = items.size

    /** Moves the ring to this episode without rebuilding the rows (the remote keeps its place) */
    fun choose(id: String) {
        val old = items.indexOfFirst { it.optString("id") == chosen }
        chosen = id
        if (old >= 0) notifyItemChanged(old)
        items.indexOfFirst { it.optString("id") == id }.takeIf { it >= 0 }?.let { notifyItemChanged(it) }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val trailer = viewType == TRAILER
        // a trailer looks like what it is: a peach card with a TRAILER tag and a play mark on its still
        val tint = (Ui.PEACH and 0x00FFFFFF) or 0x1F000000
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(6), ctx.dp(5), ctx.dp(8), ctx.dp(5))
            isFocusable = true
            isClickable = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(0xFF232A4F.toInt(), 10, ctx, 2, Color.WHITE))
                addState(intArrayOf(android.R.attr.state_selected), round(Color.TRANSPARENT, 10, ctx, 2, Ui.ACCENT))
                addState(intArrayOf(), round(if (trailer) tint else Color.TRANSPARENT, 10, ctx))
            }
            if (trailer) background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(0xFF3A2E3F.toInt(), 10, ctx, 2, Color.WHITE))
                addState(intArrayOf(), round(tint, 10, ctx, 1, (Ui.PEACH and 0x00FFFFFF) or 0x66000000))
            }
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ctx.dp(3) }
        }
        val thumb = FrameLayout(ctx).apply {
            background = round(Ui.SURFACE_2, 6, ctx)
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        }
        val number = ctx.label("", 16f, 0x59FFFFFF, bold = true).apply { gravity = Gravity.CENTER }
        thumb.addView(number, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val image = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        thumb.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val bar = View(ctx).apply { setBackgroundColor(Ui.ACCENT) }
        thumb.addView(bar, FrameLayout.LayoutParams(0, ctx.dp(3), Gravity.BOTTOM or Gravity.START))
        if (trailer) {
            thumb.addView(ctx.label("▶", 16f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
                setPadding(ctx.dp(3), 0, 0, 0)
            }, FrameLayout.LayoutParams(ctx.dp(26), ctx.dp(26), Gravity.CENTER))
            thumb.addView(ctx.label("TRAILER", 8f, Ui.BG, bold = true).apply {
                letterSpacing = 0.08f
                background = round(Ui.PEACH, 3, ctx)
                setPadding(ctx.dp(4), ctx.dp(1), ctx.dp(4), ctx.dp(1))
            }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { setMargins(ctx.dp(3), ctx.dp(3), 0, 0) })
        }
        row.addView(thumb, LinearLayout.LayoutParams(ctx.dp(84), ctx.dp(47)).apply { marginEnd = ctx.dp(10) })
        val words = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val name = ctx.label("", 13f, if (trailer) Ui.PEACH else Ui.TEXT, bold = true)
        val meta = ctx.label("", 11f, Ui.MUTED)
        val blurb = ctx.label("", 10f, 0xFF9AA1B8.toInt())
        words.addView(name)
        words.addView(meta, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(3) })
        words.addView(blurb, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(3) })
        row.addView(words, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return Holder(row, image, number, bar, name, meta, blurb)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val ep = items[position]
        val ctx = holder.row.context
        val yt = ep.optString("trailer")
        if (yt.isNotEmpty()) {
            holder.row.isSelected = false
            holder.number.text = ""
            holder.name.text = ep.optString("name")
            holder.meta.text = "This season · YouTube"
            holder.meta.visibility = View.VISIBLE
            holder.blurb.visibility = View.GONE
            holder.bar.layoutParams = (holder.bar.layoutParams as FrameLayout.LayoutParams).apply { width = 0 }
            holder.image.setImageDrawable(null)
            holder.image.load(ep.optString("thumbnail"))
            holder.row.contentDescription = holder.name.text
            holder.row.setOnFocusChangeListener(null)
            holder.row.setOnLongClickListener(null)
            holder.row.setOnClickListener { onTrailer(yt, ep.optString("name")) }
            return
        }
        val n = ep.optInt("episode")
        holder.row.isSelected = ep.optString("id") == chosen
        holder.number.text = n.toString()
        holder.name.text = "$n · ${ep.optString("name", ep.optString("title")).ifEmpty { "Episode $n" }}"
        val (line, done) = state(ep)
        holder.meta.text = line
        holder.meta.visibility = if (line.isEmpty()) View.GONE else View.VISIBLE
        val about = ep.optString("overview").ifEmpty { ep.optString("description") }
        holder.blurb.text = about
        holder.blurb.visibility = if (about.isEmpty()) View.GONE else View.VISIBLE
        holder.bar.layoutParams = (holder.bar.layoutParams as FrameLayout.LayoutParams).apply { width = (ctx.dp(84) * done).toInt() }
        holder.image.setImageDrawable(null)
        ep.optString("thumbnail").takeIf { it.startsWith("http") }?.let { holder.image.load(it) }
        holder.row.contentDescription = holder.name.text
        holder.row.setOnFocusChangeListener { _, has -> if (has) onFocus(ep) }
        holder.row.setOnClickListener { onPick(ep) }
        holder.row.setOnLongClickListener { v -> onHold(ep, v); true }
    }
}

/** Each add-on's answer for a title, kept 10 minutes: coming back to a page lists its sources at once */
object SourceCache {
    private const val KEEP_MS = 10 * 60_000L
    private val map = object : LinkedHashMap<String, Pair<Long, List<Source>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<Source>>>) = size > 60
    }
    @Synchronized fun get(key: String): List<Source>? = map[key]?.takeIf { System.currentTimeMillis() - it.first < KEEP_MS }?.second
    @Synchronized fun put(key: String, list: List<Source>) { map[key] = System.currentTimeMillis() to list }
}
