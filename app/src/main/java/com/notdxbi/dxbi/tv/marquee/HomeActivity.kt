package com.notdxbi.dxbi.tv.marquee

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import com.notdxbi.dxbi.tv.BuildConfig
import com.notdxbi.dxbi.tv.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Home, laid out like Netflix on a TV: a menu on the left that opens with its names when the remote
 * goes into it, a big picture of the focused title, and rows of posters
 */
open class HomeActivity : AppCompatActivity(), QuickMenu.Listener {
    /** Shown over a playing Live TV channel (LiveHomeActivity): see-through, and Live TV or Back returns to the channel */
    protected open val overLive = false
    private val pageBg get() = if (overLive) 0xD90B1026.toInt() else Ui.BG
    private lateinit var backdrop: ImageView
    private lateinit var exitNote: android.widget.TextView
    private val hideExit = Runnable { exitNote.animate().alpha(0f).setDuration(200).withEndAction { exitNote.visibility = View.GONE }.start() }
    private lateinit var heroTitle: TextView
    /** The title's logo in place of its name, when Stremio's art service has one */
    private lateinit var heroLogo: ImageView
    private lateinit var heroMeta: TextView
    /** When Left last landed on a row's first poster (or the first hero button) */
    private var reachedStartAt = 0L
    private lateinit var heroText: TextView
    private lateinit var listButton: ImageView
    private lateinit var rowsView: RecyclerView
    private lateinit var status: TextView
    private lateinit var rail: LinearLayout
    private lateinit var dim: View
    private val railItems = mutableListOf<Pair<String, LinearLayout>>()
    private val rows = RowsAdapter({ show(it) }, { remember(it); Session.open(this, it) })

    /** The card that opened a title (its row's name and the title), so coming back puts the remote on it again */
    private var openedFrom: Pair<String?, String>? = null

    private fun remember(item: Item) {
        val f = currentFocus
        val at = if (f == null || !::rowsView.isInitialized) -1 else rowsView.findContainingViewHolder(f)?.bindingAdapterPosition ?: -1
        openedFrom = rows.rows.getOrNull(at)?.title to item.id
    }

    /** Back from a title or the player: the same card, in the same row (or wherever that title now is) */
    private fun refocusOpened() {
        val (rowTitle, id) = openedFrom ?: return
        openedFrom = null
        rowsView.post {
            var r = rows.rows.indexOfFirst { it.title == rowTitle && it.items.any { i -> i.id == id } }
            if (r < 0) r = rows.rows.indexOfFirst { it.items.any { i -> i.id == id } }
            if (r < 0) return@post
            focusCard(r, rows.rows[r].items.indexOfFirst { it.id == id })
        }
    }
    /** Every row we have; [rows] shows the ones for the page chosen in the menu */
    private val allRows = mutableListOf<Row>()
    private var page = HOME
    private var hero: Item? = null
    private var loaded = false
    private var pictureJob: Job? = null
    private var focusedOnce = false
    private var railOpen = false
    private var splash: Splash? = null
    private lateinit var heroButtons: LinearLayout
    private lateinit var heroPlay: View
    /** Where the remote was on the page before it went into the menu */
    private var lastContent: View? = null
    private val prefs by lazy { getSharedPreferences("marquee", MODE_PRIVATE) }
    /** Anime rows and the Anime page; off unless turned on in Settings */
    private var showAnime: Boolean
        get() = prefs.getBoolean("anime", false)
        set(v) { prefs.edit().putBoolean("anime", v).apply() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(pageBg); clipChildren = false }

        // the focused title's picture, top right, fading into the background
        val picture = FrameLayout(this)
        backdrop = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        picture.addView(backdrop, match())
        picture.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(pageBg, 0x000B1026)) },
            FrameLayout.LayoutParams(dp(280), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        picture.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(pageBg, 0x000B1026)) },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(160), Gravity.BOTTOM))
        root.addView(picture, FrameLayout.LayoutParams(dp(660), dp(372), Gravity.TOP or Gravity.END))

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        // a short hero, so the first two rows show whole, year and rating included (Bikram, 2026-11-27)
        content.addView(heroPanel(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(if (overLive) 232 else 190)))
        status = label("Loading your catalogs…", 14f, Ui.MUTED).apply { setPadding(dp(16), 0, 0, dp(8)) }
        content.addView(status)
        rowsView = scrollList(this).apply {
            layoutManager = TopRowsLayout(context)
            adapter = rows
            itemAnimator = null
            // rows scrolled past the list's edges are cut off there (never drawn over the hero or the rail)
            setPadding(0, 0, 0, dp(320))
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            setItemViewCacheSize(4)
        }
        content.addView(rowsView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply { marginStart = dp(RAIL_SHUT) })

        // the page behind darkens while the menu is open
        dim = View(this).apply { setBackgroundColor(0x99000000.toInt()); visibility = View.GONE }
        root.addView(dim, match())
        rail = menu()
        root.addView(rail, FrameLayout.LayoutParams(dp(RAIL_SHUT), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        // the animated splash covers Home until its first row is in
        if (savedInstanceState == null && Api.authKey != null && !overLive) splash = Splash(this).also { root.addView(it.view, match()); it.start() }
        // "Press Back again to exit": shows after Back from the open menu
        exitNote = label("Press Back again to exit Marquee", 16f, Ui.TEXT, bold = true).apply {
            background = round(0xF2141A36.toInt(), 24, this@HomeActivity, 1, Ui.ACCENT)
            setPadding(dp(26), dp(14), dp(26), dp(14))
            visibility = View.GONE
            elevation = dp(12).toFloat()
        }
        root.addView(exitNote, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(56) })
        setContentView(root)

        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            val inRail = now != null && inside(rail, now)
            if (now != null && !inRail) lastContent = now
            openRail(inRail)
        }
        // Back: first to the menu (as Netflix does), then out of the app
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    !railOpen -> railItems.firstOrNull { it.first == page }?.second?.requestFocus()
                    overLive -> backToLive()
                    exitNote.visibility == View.VISIBLE -> {
                        // a clean close: the next launch starts fresh
                        finishAffinity()
                        exitNote.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 300)
                    }
                    else -> {
                        exitNote.alpha = 0f
                        exitNote.visibility = View.VISIBLE
                        exitNote.animate().alpha(1f).setDuration(150).start()
                        exitNote.removeCallbacks(hideExit)
                        exitNote.postDelayed(hideExit, 3_000)
                    }
                }
            }
        })
    }

    /** Over Live TV: close, and the channel playing behind is full screen again */
    private var nowPlaying: LinearLayout? = null

    /** "Now playing · CNBC UK", with the programme on now under it */
    private fun paintNowPlaying() {
        val b = nowPlaying ?: return
        val c = Live.byId(Live.lastId)
        if (c == null) { b.visibility = View.GONE; return }
        b.visibility = View.VISIBLE
        setPill(b, null, "Now playing · ${c.name}", Epg.nowNext(c.tvg).first?.title.orEmpty())
    }

    private fun backToLive() {
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    private fun inside(parent: View, v: View): Boolean {
        var p: View? = v
        while (p != null) { if (p === parent) return true; p = p.parent as? View }
        return false
    }

    // ---- The menu ----
    private fun menu(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(24), dp(14), dp(24))
        fun add(key: String, icon: Int, name: String, indent: Boolean = false, action: () -> Unit) {
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(if (indent) 22 else 12), dp(if (indent) 6 else 10), dp(12), dp(if (indent) 6 else 10))
                isFocusable = true
                isClickable = true
                contentDescription = name
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), round(0x33FFFFFF, 8, context))
                    addState(intArrayOf(), round(0x00000000, 8, context))
                }
                addView(ImageView(context).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(if (indent) 20 else 24), dp(if (indent) 20 else 24)))
                addView(context.label(name, if (indent) 15f else 17f, bold = true).apply { visibility = View.GONE },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(18) })
                setOnClickListener { action() }
            }
            railItems.add(key to item)
            addView(item, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4); bottomMargin = dp(4) })
        }
        add("search", R.drawable.ic_mq_search, "Search") { startActivity(Intent(this@HomeActivity, SearchActivity::class.java).putExtra("collections", page == COLLECTIONS)) }
        add("discover", R.drawable.ic_mq_discover, "Discover") { startActivity(Intent(this@HomeActivity, DiscoverActivity::class.java)) }
        add(HOME, R.drawable.ic_mq_home, "Home") { showPage(HOME) }
        add("live", R.drawable.ic_mq_live, "Live TV") { if (overLive) backToLive() else Live.open(this@HomeActivity) }
        add(SHOWS, R.drawable.ic_mq_tv, "Shows") { showPage(SHOWS) }
        add(MOVIES, R.drawable.ic_mq_movie, "Movies") { showPage(MOVIES) }
        add(COLLECTIONS, R.drawable.ic_mq_collections, "Collections") { showPage(COLLECTIONS) }
        add(ANIME, R.drawable.ic_mq_anime, "Anime") { showPage(ANIME) }
        add(MY_LIST, R.drawable.ic_mq_add, "My List") { showPage(MY_LIST) }
        add("settings", R.drawable.ic_mq_settings, "Settings") { settings() }
        pagesShown()
        paintRail()
    }

    /** The side menu's pages, as chosen in Settings */
    private fun pagesShown() {
        for ((key, on) in listOf(MOVIES to Prefs.showMovies, COLLECTIONS to Prefs.showMovies, SHOWS to Prefs.showShows, ANIME to showAnime, MY_LIST to Prefs.showLibrary))
            railItems.firstOrNull { it.first == key }?.second?.visibility = if (on) View.VISIBLE else View.GONE
    }

    /** What the rows were loaded with: a change in Settings loads them again */
    private var loadedWith = ""
    private fun catalogSettings() = "${Prefs.homeRows}|${Prefs.set("addon_no_catalogs").sorted()}|${Prefs.embyRows && Emby.signedIn}|${Trakt.signedIn && Trakt.rowsOn}|${Prefs.on("tmdb_rows", true)}"

    private fun openRail(open: Boolean) {
        if (open == railOpen) return
        railOpen = open
        rail.layoutParams = rail.layoutParams.apply { width = dp(if (open) RAIL_OPEN else RAIL_SHUT) }
        rail.background = if (open) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFA0B1026.toInt(), 0xEE0B1026.toInt(), 0x000B1026))
            else GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xE60B1026.toInt(), 0x000B1026))
        dim.visibility = if (open) View.VISIBLE else View.GONE
        for ((_, item) in railItems) item.getChildAt(1).visibility = if (open) View.VISIBLE else View.GONE
        paintRail()
    }

    /** The page you're on is gold; the rest white (names grey until the remote is on them) */
    private fun paintRail() {
        for ((key, item) in railItems) {
            val here = key == page
            (item.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (here) Ui.ACCENT else android.graphics.Color.WHITE)
            (item.getChildAt(1) as TextView).setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(android.graphics.Color.WHITE, if (here) Ui.ACCENT else Ui.MUTED)))
            (item.getChildAt(1) as TextView).isDuplicateParentStateEnabled = true
        }
    }

    private fun showPage(p: String) {
        page = p
        paintRail()
        if (p == COLLECTIONS && collectionRows.isEmpty()) {
            render()
            status.visibility = View.VISIBLE
            status.text = "Loading collections…"
            loadCollections()
            return
        }
        render()
        val first = rows.rows.firstOrNull()?.items?.firstOrNull()
        // the new page's first title goes up top, and the remote lands on it once the rows are laid out
        if (first != null) { show(first); rowsView.scrollToPosition(0); rowsView.post { lastContent = null; focusRow(0) } }
        else {
            status.visibility = View.VISIBLE
            status.text = when (p) {
                MY_LIST -> "My List is empty. Press ＋ My List on any title to add it."
                COLLECTIONS -> "Couldn't load collections. Open the page again to retry."
                ANIME -> "None of your add-ons has anime catalogs"
                else -> "Nothing here yet"
            }
        }
    }

    /** Fills the rows for the chosen page */
    private fun render() {
        val shown = watchedHidden(when (page) {
            HOME -> allRows.filter { showAnime || it.kind != ANIME }
            MY_LIST -> allRows.filter { it.title == MY_LIST_ROW } + pinnedRow()
            COLLECTIONS -> collectionRows.map { r -> if (r.title == KEEP_GOING) r else Row(r.title, r.items.map(Collections::marked), r.wide, r.kind) }
                .let { rs -> val at = if (rs.firstOrNull()?.title == KEEP_GOING) 1 else 0; rs.take(at) + pinnedRow() + rs.drop(at) }
            ANIME -> allRows.filter { it.kind == ANIME }
            else -> {
                val type = if (page == MOVIES) "movie" else "series"
                allRows.filter { it.kind != ANIME }.mapNotNull { r ->
                    r.items.filter { it.type == type }.takeIf { it.isNotEmpty() }?.let { Row(r.title, it, r.wide, r.kind) }
                }
            }
        })
        val before = rows.rows.toList()
        rows.rows.clear()
        rows.rows.addAll(shown)
        rows.swapIn(before, shown, { a, b -> a.title == b.title }, { a, b -> a.wide == b.wide && a.items.map { it.id } == b.items.map { it.id } })
        if (shown.isNotEmpty()) status.visibility = View.GONE
    }

    /** Settings → Hide what I've watched: catalog rows leave out titles the library marks as watched */
    private fun watchedHidden(list: List<Row>): List<Row> {
        if (!Prefs.hideWatched) return list
        fun watched(id: String) = Play.library[id]?.optJSONObject("state")?.let { it.optInt("timesWatched") > 0 || it.optInt("flaggedWatched") > 0 } == true
        return list.mapNotNull { r ->
            if (r.title == CONTINUE || r.title == MY_LIST_ROW) r
            else r.items.filter { !watched(it.id) }.takeIf { it.isNotEmpty() }?.let { Row(r.title, it, r.wide, r.kind) }
        }
    }

    // ---- Movies › Collections ----
    private val collectionRows = mutableListOf<Row>()
    private var collectionsLoading = false
    private var candidates: List<Item> = emptyList()

    /** Back from a film or a collection: Keep going and the ✓ marks catch up, without moving the remote */
    private fun refreshKeepGoing() = lifecycleScope.launch {
        if (candidates.isEmpty()) return@launch
        val keep = Collections.keepGoing(candidates)
        val at = collectionRows.indexOfFirst { it.title == KEEP_GOING }
        if (at >= 0) collectionRows.removeAt(at)
        if (keep.isNotEmpty()) collectionRows.add(0, Row(KEEP_GOING, keep, wide = true, kind = COLLECTIONS))
        if (page == COLLECTIONS) render()
    }

    /**
     * Rows show as each one arrives (Featured, then each catalog), instead of after every lookup is
     * done; Keep going needs every collection's films, so it comes last and slides in on top.
     */
    private fun loadCollections() {
        if (collectionsLoading) return
        collectionsLoading = true
        lifecycleScope.launch {
            var keep: List<Item> = emptyList()
            var f: List<Item> = emptyList()
            val lists = linkedMapOf<String, List<Item>>("Popular" to emptyList(), "Top rated" to emptyList(), "New releases" to emptyList())
            fun publish() {
                val first = collectionRows.isEmpty()
                collectionRows.clear()
                if (keep.isNotEmpty()) collectionRows += Row(KEEP_GOING, keep, wide = true, kind = COLLECTIONS)
                if (f.isNotEmpty()) collectionRows += Row("Featured", f, wide = true, kind = COLLECTIONS)
                for ((name, items) in lists) if (items.isNotEmpty()) collectionRows += Row(name, items, wide = true, kind = COLLECTIONS)
                if (page != COLLECTIONS || collectionRows.isEmpty()) return
                // the first rows land the remote on them; later ones join in place without moving it
                if (first) showPage(COLLECTIONS) else render()
            }
            val featured = async { Collections.featuredItems().also { f = it; publish() } }
            val catalogs = listOf("popular" to "Popular", "topRated" to "Top rated", "newReleases" to "New releases").map { (id, name) ->
                async { Collections.catalog(id).also { lists[name] = it; publish() } }
            }
            featured.await(); catalogs.awaitAll()
            // started collections: the featured ones and the first of each catalog
            candidates = f + lists.values.flatMap { it.take(20) }
            keep = Collections.keepGoing(candidates)
            publish()
            collectionsLoading = false
            if (page == COLLECTIONS && collectionRows.isEmpty()) showPage(COLLECTIONS)
        }
    }

    /** Collection tiles on the hero: how far you are, and Play next */
    private fun showCollection(item: Item) {
        heroText.text = item.description
        heroMeta.text = "Collection"
        setPill(heroPlay as LinearLayout, R.drawable.ic_mq_play, "Play")
        listButton.visibility = View.VISIBLE
        updateListButton()
        backdrop.load(backdropFor(item))
        pictureJob?.cancel()
        pictureJob = lifecycleScope.launch {
            val films = Collections.films(item.id)
            if (hero?.id != item.id || films.isEmpty()) return@launch
            val s = Collections.standing(films)
            heroMeta.text = listOf("Collection", "${s.total} films", Collections.years(films),
                if (s.watched >= s.total) "All watched" else "${s.watched} of ${s.total} watched",
                s.next?.let { "Up next: ${it.title} (${it.year})" }.orEmpty()).filter { it.isNotEmpty() }.joinToString("  ·  ")
            if (heroText.text.isNullOrEmpty()) heroText.text = Collections.known(item.id)?.description.orEmpty()
        }
    }

    private fun playNext(item: Item) = lifecycleScope.launch {
        val next = Collections.standing(Collections.films(item.id)).next ?: run { Session.open(this@HomeActivity, item); return@launch }
        Session.open(this@HomeActivity, next.item(), autoplay = true)
    }

    // ---- The hero ----
    private fun heroPanel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.BOTTOM
        setPadding(dp(16), dp(16), 0, dp(10))
        // the logo when there is one, else the name in big letters, in the same space
        val head = FrameLayout(context)
        heroTitle = label("", 28f, bold = true, lines = 1)
        head.addView(heroTitle, FrameLayout.LayoutParams(dp(480), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        heroLogo = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_START; adjustViewBounds = false; visibility = View.INVISIBLE }
        head.addView(heroLogo, FrameLayout.LayoutParams(dp(300), dp(52), Gravity.BOTTOM or Gravity.START))
        addView(head, LinearLayout.LayoutParams(dp(480), dp(52)))
        heroMeta = label("", 13f, Ui.MUTED, reserve = true)
        addView(heroMeta, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        heroText = label("", 14f, lines = 2, reserve = true).apply { setLineSpacing(0f, 1.15f) }
        addView(heroText, LinearLayout.LayoutParams(dp(440), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        // no buttons up here (Bikram, 2026-11-27: out of reach once the rows scroll): the keys say what they do
        addView(keyHints("OK" to "Details", "PLAY" to "Play now", "Hold OK" to "Trailer & more"),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
        heroButtons = buttons
        // kept off the page: the quick menu and ▶ do their jobs now; the collection hero still names Play next
        heroPlay = pillButton(R.drawable.ic_mq_play, "Play", primary = true)
        listButton = iconButton(R.drawable.ic_mq_add, "Add to My List")
        // over Live TV: the channel playing behind, one press away (Bikram, 2026-11-26)
        if (overLive) {
            nowPlaying = pillButton(R.drawable.ic_mq_live, "Now playing", sub = "").apply { setOnClickListener { backToLive() } }
            buttons.addView(nowPlaying, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            paintNowPlaying()
            addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
    }

    override fun listChanged() { placeLibraryRows(); render() }

    /** The hero's head: the title's logo from Stremio's art service, or its name while there is none */
    private fun showHead(item: Item) {
        heroTitle.text = item.name
        heroTitle.visibility = View.VISIBLE
        heroLogo.visibility = View.INVISIBLE
        val id = item.id.substringBefore(':')
        if (!id.startsWith("tt")) return
        heroLogo.load("https://images.metahub.space/logo/medium/$id/img") {
            listener(onSuccess = { _, _ -> if (hero?.id == item.id) { heroLogo.visibility = View.VISIBLE; heroTitle.visibility = View.INVISIBLE } })
        }
    }

    override fun onResume() {
        super.onResume()
        paintNowPlaying()
        // the Play build opens signed out: Stremio add-ons are optional there
        if (Api.authKey == null && !BuildConfig.PLAY && !Api.preview) { signIn(); return }
        if (loaded && loadedWith.isNotEmpty() && loadedWith != catalogSettings()) { recreate(); return }
        if (!loaded) { loaded = true; loadAll() } else {
            pagesShown()
            if (railItems.none { it.first == page && it.second.visibility == View.VISIBLE }) page = HOME
            paintRail()
            render()
            placeLibraryRows()
            refocusOpened()
            lifecycleScope.launch { refreshLibrary(); refreshKeepGoing() }
        }
        hero?.let { show(it) }
        // a page picked from Live TV's side menu opens once Live has closed
        Live.goTo?.let { k -> Live.goTo = null; railItems.firstOrNull { it.first == k && it.second.visibility == View.VISIBLE }?.second?.let { v -> v.post { v.performClick() } } }
    }

    private fun signIn() {
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun loadAll() = lifecycleScope.launch {
        status.visibility = View.VISIBLE
        status.text = "Loading your catalogs…"
        val addons = if (BuildConfig.PLAY && Api.authKey == null) emptyList<Addon>() else try { Api.addons() } catch (e: Exception) {
            if (Api.authKey == null && BuildConfig.PLAY) emptyList<Addon>() // the session ended: carry on signed out
            else {
                if (Api.authKey == null) { signIn(); return@launch }
                status.text = "Couldn't reach Stremio (${e.message}). Open Home again to retry."
                splash?.done()
                loaded = false
                return@launch
            }
        }
        Session.addons = addons
        refreshLibrary()
        loadedWith = catalogSettings()
        // Settings → Local library: Emby's recently added rows, after Continue watching and My List
        if (Prefs.embyRows && Emby.signedIn) launch {
            val got = withTimeoutOrNull(15_000) { try { Emby.rows() } catch (_: Exception) { null } }.orEmpty()
            if (got.isEmpty()) return@launch
            addFront(got)
        }
        // Trakt (your watchlist, picks for you), then TMDB's browsing rows: after Continue watching and My List
        if (Trakt.signedIn && Trakt.rowsOn || Tmdb.enabled && Prefs.on("tmdb_rows", true)) launch {
            val trakt = withTimeoutOrNull(20_000) { try { Trakt.rows() } catch (_: Exception) { null } }.orEmpty()
            if (trakt.isNotEmpty()) addFront(trakt)
            if (!Prefs.on("tmdb_rows", true)) return@launch
            val tmdb = withTimeoutOrNull(25_000) { try { Tmdb.rows() } catch (_: Exception) { null } }.orEmpty()
            if (tmdb.isNotEmpty()) addFront(tmdb)
        }
        val catalogs = addons.filter { Prefs.catalogsOn(it.id) }.flatMap { it.homeCatalogs() }
            .filter { it.type == "movie" || it.type == "series" || it.type == "anime" }.take(Prefs.homeRows)
        // every catalog is asked at once; rows still appear in the add-ons' order
        val asked = catalogs.map { c ->
            c to async {
                withTimeoutOrNull(20_000) {
                    try {
                        Api.get(c.addon.url("catalog", c.type, c.id)).optJSONArray("metas").objects()
                            .map(Item::from).filter { it.id.isNotEmpty() && it.poster.isNotEmpty() }
                            .map { if (it.type.isEmpty()) it.copy(type = c.type) else it }
                    } catch (_: Exception) { null }
                }
            }
        }
        for ((c, answer) in asked) {
            val items = answer.await() ?: continue
            if (items.isEmpty()) continue
            val kind = if (c.type == "anime" || c.addon.name.contains("anime", ignoreCase = true)) ANIME else c.type
            var title = "${c.name} ${if (kind == ANIME && c.type != "anime") "Anime" else typeName(c.type)}"
            if (allRows.any { it.title == title }) title = "$title · ${c.addon.name}"
            val row = Row(title, items, kind = kind)
            allRows.add(row)
            if (page == HOME && (showAnime || row.kind != ANIME)) {
                rows.rows.add(row)
                rows.notifyItemInserted(rows.rows.size - 1)
                status.visibility = View.GONE
            } else if (row.kind == ANIME && page == ANIME || page == MOVIES || page == SHOWS) render()
            firstFocus()
        }
        if (allRows.isEmpty()) status.text = if (Api.authKey == null) "Marquee comes empty. Add a channel playlist, your Emby server or a TMDB key in Settings, or sign in to Stremio there to use your add-ons."
            else "None of your add-ons had a catalog to show"
        splash?.done()
    }

    /** Rows that go above the add-ons' rows: Emby, Trakt and TMDB, each set after the ones already placed */
    private val frontTitles = mutableSetOf<String>()
    private fun addFront(got: List<Row>) {
        val fresh = got.filter { g -> allRows.none { it.title == g.title } }
        if (fresh.isEmpty()) return
        val at = allRows.indexOfLast { it.title == CONTINUE || it.title == MY_LIST_ROW || it.title in frontTitles } + 1
        frontTitles += fresh.map { it.title }
        allRows.addAll(at, fresh)
        render()
        firstFocus()
    }

    private suspend fun refreshLibrary() {
        val lib = try { Api.library() } catch (_: Exception) { return }
        Play.library = lib.associateBy { it.optString("_id") }.toMutableMap()
        placeLibraryRows()
    }

    /** Continue watching and My List go first, and change only when what's in them changed */
    private fun placeLibraryRows() {
        val wanted = listOfNotNull(
            Session.continueWatching(Play.library.values).takeIf { it.isNotEmpty() }?.let { Row(CONTINUE, it, wide = true) },
            Session.watchlist(Play.library.values).takeIf { it.isNotEmpty() }?.let { Row(MY_LIST_ROW, it) },
        ).let { if (Prefs.continueFirst) it else it.reversed() }
        val current = allRows.filter { it.title == CONTINUE || it.title == MY_LIST_ROW }
        fun sig(list: List<Row>) = list.joinToString("|") { r -> r.title + ":" + r.items.joinToString(",") { "${it.id}/${it.videoId}/${(it.progress * 100).toInt()}" } }
        if (sig(wanted) == sig(current)) return
        allRows.removeAll { it.title == CONTINUE || it.title == MY_LIST_ROW }
        allRows.addAll(0, wanted)
        render()
        firstFocus()
    }

    private fun firstFocus() {
        if (rows.rows.isNotEmpty()) splash?.done()
        if (focusedOnce || rows.rows.isEmpty()) return
        focusedOnce = true
        rowsView.postDelayed({ focusRow(0) }, 150)
    }

    private fun focusRow(index: Int) = focusCard(index, 0)

    /** The first row's poster straight below [v] on screen (Down from a hero button lands under it) */
    private fun cardBelow(v: View): Int {
        val list = rowList(rowsView.layoutManager?.findViewByPosition(0)) ?: return 0
        val at = IntArray(2).also { v.getLocationOnScreen(it) }[0] + v.width / 2
        var best = 0; var gap = Int.MAX_VALUE
        for (k in 0 until list.childCount) {
            val c = list.getChildAt(k)
            val x = IntArray(2).also { c.getLocationOnScreen(it) }[0] + c.width / 2
            val pos = list.getChildAdapterPosition(c)
            if (pos != RecyclerView.NO_POSITION && kotlin.math.abs(x - at) < gap) { gap = kotlin.math.abs(x - at); best = pos }
        }
        return best
    }

    private fun rowList(box: View?): RecyclerView? =
        (box as? ViewGroup)?.let { b -> (0 until b.childCount).map { b.getChildAt(it) }.firstOrNull { it is RecyclerView } as? RecyclerView }

    /** Puts the remote on poster [col] of row [row] (or the row's last one), with that row at the top */
    private fun focusCard(row: Int, col: Int) {
        if (row !in rows.rows.indices) return
        val target = col.coerceIn(0, (rows.rows[row].items.size - 1).coerceAtLeast(0))
        fun inRow(list: RecyclerView): Boolean {
            val v = list.findViewHolderForAdapterPosition(target)?.itemView ?: return false
            return v.requestFocus()
        }
        val box = rowsView.layoutManager?.findViewByPosition(row)
        val list = rowList(box)
        if (list != null && box!!.top == rowsView.paddingTop && inRow(list)) return
        (rowsView.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(row, 0)
        rowsView.post {
            val l = rowList(rowsView.layoutManager?.findViewByPosition(row)) ?: return@post
            if (inRow(l)) return@post
            l.scrollToPosition(target)
            l.post { if (!inRow(l)) l.getChildAt(0)?.requestFocus() }
        }
    }

    private fun railItemForPage(): View? =
        railItems.firstOrNull { it.first == page && it.second.visibility == View.VISIBLE }?.second ?: railItems.firstOrNull { it.first == HOME }?.second

    private fun backToContent() {
        val last = lastContent
        if (last != null && last.isAttachedToWindow && last.isShown && last.requestFocus()) return
        if (rows.rows.isNotEmpty()) focusRow(0) else nowPlaying?.takeIf { it.isShown }?.requestFocus()
    }

    /**
     * The remote moves one step at a time, always where you'd expect: along a row, to the same spot in
     * the row above or below, up from the first row to the big picture's buttons, and into the menu only
     * with Left from a row's first poster (or the first button). It never slips past an edge.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        val f = currentFocus ?: return super.dispatchKeyEvent(event)
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_DPAD_UP && code != KeyEvent.KEYCODE_DPAD_DOWN && code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT)
            return super.dispatchKeyEvent(event)
        if (inside(rail, f)) {
            val shown = railItems.map { it.second }.filter { it.visibility == View.VISIBLE }
            val i = shown.indexOfFirst { inside(it, f) }
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> if (i > 0) shown[i - 1].requestFocus()
                KeyEvent.KEYCODE_DPAD_DOWN -> if (i in 0 until shown.size - 1) shown[i + 1].requestFocus()
                KeyEvent.KEYCODE_DPAD_RIGHT -> backToContent()
            }
            return true
        }
        if (inside(heroButtons, f)) {
            val buttons = (0 until heroButtons.childCount).map { heroButtons.getChildAt(it) }.filter { it.isShown }
            val i = buttons.indexOfFirst { inside(it, f) }
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> {}
                KeyEvent.KEYCODE_DPAD_DOWN -> focusCard(0, cardBelow(f))
                KeyEvent.KEYCODE_DPAD_LEFT -> if (i > 0) { if (i == 1) reachedStartAt = event.eventTime; buttons[i - 1].requestFocus() }
                    else if (event.repeatCount == 0 && event.eventTime - reachedStartAt > 400) railItemForPage()?.requestFocus()
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (i in 0 until buttons.size - 1) buttons[i + 1].requestFocus()
            }
            return true
        }
        if (inside(rowsView, f)) {
            val box = rowsView.findContainingItemView(f) ?: return super.dispatchKeyEvent(event)
            val r = rowsView.getChildAdapterPosition(box)
            val list = rowList(box) ?: return super.dispatchKeyEvent(event)
            val card = list.findContainingItemView(f) ?: return super.dispatchKeyEvent(event)
            val c = list.getChildAdapterPosition(card)
            if (r == RecyclerView.NO_POSITION || c == RecyclerView.NO_POSITION) return true
            val count = list.adapter?.itemCount ?: 0
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> if (r == 0) nowPlaying?.takeIf { it.isShown }?.requestFocus() else focusCard(r - 1, c)
                KeyEvent.KEYCODE_DPAD_DOWN -> if (r < rows.rows.size - 1) focusCard(r + 1, c)
                KeyEvent.KEYCODE_DPAD_LEFT -> if (c == 0) {
                    // the menu opens on a fresh press only: holding or racing Left stops at the first poster
                    if (event.repeatCount == 0 && event.eventTime - reachedStartAt > 400) railItemForPage()?.requestFocus()
                } else {
                    if (c == 1) reachedStartAt = event.eventTime
                    val prev = list.findViewHolderForAdapterPosition(c - 1)?.itemView
                    if (prev == null || !prev.requestFocus()) { list.scrollToPosition(c - 1); list.post { list.findViewHolderForAdapterPosition(c - 1)?.itemView?.requestFocus() } }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (c < count - 1) {
                    val next = list.findViewHolderForAdapterPosition(c + 1)?.itemView
                    if (next == null || !next.requestFocus()) { list.scrollToPosition(c + 1); list.post { list.findViewHolderForAdapterPosition(c + 1)?.itemView?.requestFocus() } }
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Words looked up for titles that came without them (Continue watching, My List), kept so they don't flicker */
    private val descriptions = HashMap<String, String>()

    /** The hero follows the remote: title, words and picture of whatever is focused */
    private fun show(item: Item) {
        hero = item
        showHead(item)
        if (item.type == Collections.TYPE) { showCollection(item); return }
        setPill(heroPlay as LinearLayout, R.drawable.ic_mq_play, Session.playWord(item))
        listButton.visibility = View.VISIBLE
        fun meta() {
            val r = Session.ratingOf(item)
            val o = Omdb.known(item.id)
            heroMeta.text = listOf(Session.yearOf(item), if (item.type == "series") "Series" else if (item.type == "movie") "Movie" else "",
                if (r.isEmpty() || !Prefs.showImdb) "" else "★ $r IMDb",
                if (o == null || o.rt.isEmpty() || !Prefs.showRt) "" else "🍅 ${o.rt}",
                if (o == null || o.mc.isEmpty() || !Prefs.showMc) "" else "Metacritic ${o.mc}",
                item.subtitle).filter { it.isNotEmpty() }.joinToString("  ·  ")
        }
        meta()
        Session.caption(item) { if (hero?.id == item.id) meta() }
        Omdb.fetch(item.id) { if (hero?.id == item.id) meta() }
        heroText.text = item.description.ifEmpty { descriptions[item.id].orEmpty() }
        updateListButton()
        pictureJob?.cancel()
        pictureJob = lifecycleScope.launch {
            delay(220) // not while the remote is racing along a row
            backdrop.load(backdropFor(item))
            if (item.description.isEmpty() && !descriptions.containsKey(item.id)) {
                val meta = Session.meta(item.type, item.id) ?: return@launch
                descriptions[item.id] = meta.optString("description")
                if (hero?.id == item.id) heroText.text = descriptions[item.id]
            }
        }
    }

    /** Your pinned collections, newest pin first */
    private fun pinnedRow(): List<Row> = Collections.pinned().takeIf { it.isNotEmpty() }
        ?.let { listOf(Row(PINNED, it.map(Collections::marked), wide = true, kind = COLLECTIONS)) }.orEmpty()

    /** ＋ My List, or ✓ My List once it's on the list (for a collection: pinned) */
    private fun updateListButton() {
        val on = hero?.let { if (it.type == Collections.TYPE) Collections.isPinned(it.id) else Play.inWatchlist(it.id) } == true
        listButton.setImageResource(if (on) R.drawable.ic_mq_check else R.drawable.ic_mq_add)
        listButton.contentDescription = if (on) "Remove from My List" else "Add to My List"
    }

    private fun toggleList() {
        val item = hero ?: return
        if (item.type == Collections.TYPE) {
            Collections.togglePin(item)
            updateListButton()
            return
        }
        val on = !Play.inWatchlist(item.id)
        Play.setWatchlist(item, on) { ok ->
            if (!ok) { Toast.makeText(this, "Couldn't update My List", Toast.LENGTH_SHORT).show(); return@setWatchlist }
            updateListButton()
            placeLibraryRows()
        }
    }

    // over Live TV, Settings is see-through too, so the channel keeps playing (Bikram, 2026-11-26)
    private fun settings() = startActivity(Intent(this, if (overLive) LiveSettingsActivity::class.java else SettingsActivity::class.java))

    /** Keeps the focused row at the top, as Netflix does */
    private class TopRowsLayout(ctx: Context) : LinearLayoutManager(ctx) {
        override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
            val dy = child.top - parent.paddingTop
            if (dy == 0) return false
            if (immediate) parent.scrollBy(0, dy) else parent.smoothScrollBy(0, dy)
            return true
        }
    }

    companion object {
        const val CONTINUE = "Continue watching"
        const val MY_LIST_ROW = "My List"
        const val PINNED = "Pinned collections"
        const val HOME = "home"
        const val SHOWS = "shows"
        const val MOVIES = "movies"
        const val ANIME = "anime"
        const val MY_LIST = "mylist"
        const val COLLECTIONS = "collections"
        const val KEEP_GOING = "Keep going"
        const val RAIL_SHUT = 76
        const val RAIL_OPEN = 230
    }
}
