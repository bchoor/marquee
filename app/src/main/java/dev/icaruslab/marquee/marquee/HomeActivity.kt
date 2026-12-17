package dev.icaruslab.marquee.marquee

import android.content.Context
import android.content.Intent
import coil3.asDrawable
import coil3.request.transformations
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import dev.icaruslab.marquee.BuildConfig
import org.json.JSONObject
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * Home, Shows, Movies, Collections and My List: the browse frame. The side menu, the hero (the focused title's logo, meta, plot and keys, its art top right)
 * and rows of posters. The menu switches these pages in place.
 */
open class HomeActivity : PageActivity(), QuickMenu.Listener {
    override val area = HOME
    /** Home's area is fixed, but a title opened here lights the page showing now (Sports, Movies…), as its own menu does */
    override val areaKey get() = menuKey(page)
    override val atHome get() = page == HOME
    /** Shown over a playing Live TV channel (LiveHomeActivity): see-through, and Live TV or Back returns to the channel */
    protected open val overLive = false
    override val pageBackground get() = if (overLive) Ui.OVER_LIVE else Ui.BG
    private lateinit var hero: dev.icaruslab.marquee.marquee.skin.HeroPart
    private lateinit var rowsView: RecyclerView
    private lateinit var status: TextView
    private val rows = RowsAdapter({ show(it) }, { when (it.type) {
        RowPlan.TYPE -> {} // a placeholder: its title is not in yet
        Live.TYPE -> Live.play(this, it.id)
        // a sports game on now plays full screen like a Live TV channel, the ◀ panel around it
        else -> if (Sports.isLiveGame(it)) SportsLive.open(this, it.id) else { remember(it); Session.open(this, it, autoplay = it.videoId.isNotEmpty() && Extensions.ownsId(it.videoId)) }
        // (an extension's Up next card plays its episode)
    } }, skinOf = { skin })

    /** The card that opened a title (its row's name and the title), so coming back puts the remote on it again */
    private var openedFrom: Pair<String?, String>? = null

    private fun remember(item: Item) {
        userMoved = true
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
    /** The Trakt rows on Home, as the Marquee server last sent them */
    private var traktTitles = listOf<String>()
    private var lastLogged = ""
    private var loadedOnce = false
    private var page = HOME
    private var loaded = false
    /** Set by the first key pressed on Home: until then the remote stays on the first row's first card as rows load in */
    private var userMoved = false
    /** Home's Live TV row: the channels watched most recently (none over Live TV, whose own Down strip has them) */
    private var liveCards: List<Item> = emptyList()
    /** The profile Home's rows were loaded for */
    private var loadedFor = ""
    private var loadJob: Job? = null
    private val prefs by lazy { getSharedPreferences("marquee", MODE_PRIVATE) }
    /** Anime rows and the Anime page; off unless turned on in Settings */
    private val showAnime: Boolean get() = prefs.getBoolean("anime", false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // debug builds: every main-thread message over 16 ms for the page's first 15 s (tools/screens/smooth.sh)
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) MainWatch.watch(15_000)
        // "testSkin": the skin's key ("modern", "classic"), as Settings would keep it (debug builds; the emulator checks)
        if (BuildConfig.DEBUG) intent.getStringExtra("testSkin")?.let { dev.icaruslab.marquee.marquee.skin.Skins.pick(it) }
        hero = skin.hero(this)
        status = label("Loading your catalogs…", 14f, Ui.MUTED)
        // rows scrolled past the list's edges are cut off there (never drawn over the hero or the menu)
        rowsView = rowsList(this, rows)
        val main = FrameLayout(this).apply {
            addView(rowsView, match())
            addView(status, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(Ui.EDGE - Ui.RAIL) })
        }
        // Sports: panel 1 (its sections and sports) left of the rows, which are panel 2; shown on Sports only
        sportsPanel = FrameLayout(this).apply {
            visibility = View.GONE
            isFocusable = true
            isClickable = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setPadding(dp(Ui.EDGE - Ui.RAIL), dp(4), dp(10), dp(12))
            addView(sportsPane.view, match())
            setOnClickListener { panelOk() }
            setOnFocusChangeListener { _, _ -> drawPanel() }
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(sportsPanel, LinearLayout.LayoutParams(dp(SPORTS_PANEL_W), LinearLayout.LayoutParams.MATCH_PARENT))
            addView(main, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }
        setFrame(skin.browse(this, null, hero, body))
        zones(rowsZone, panelZone)
        // a page the menu no longer has (an old link to the removed Hub) opens Home
        intent.getStringExtra("page")?.takeIf { it in listOf(HOME, SHOWS, MOVIES, COLLECTIONS, ANIME, MY_LIST, SPORTS) || it in Extensions.on.map { p -> Extensions.PAGE + p.first } }?.let { page = it; menu.mark(it) }
        if (BuildConfig.DEBUG) testHook(intent)
    }

    /** Loads every row; once all are in, each page's layout is kept (a load cut short by a profile change keeps nothing) */
    private fun startLoad() {
        loadedFor = Extensions.profile
        startTopWait()
        if (LogFile.debugLogging) Timber.tag("MarqueeProfile").d("home rows for ${Extensions.profileLabel(loadedFor)}")
        val job = loadAll()
        loadJob = job
        lifecycleScope.launch { job.join(); if (loadJob === job && !job.isCancelled) settle() }
        // a server that wants a token this TV lacks: offer pairing once per launch
        if (!pairAsked) lifecycleScope.launch { if (MarqueeServer.needsPairing()) { pairAsked = true; showPairDialog { recreate() } } }
    }

    /**
     * Debug builds only, for tools/screens/playback.sh on the emulator: "testPlay" (a video URL) plays it
     * through Play.start as Breaking Bad S1 E"testEp", resuming where WatchState says; "testOpen" opens the
     * show page. Every way playback ends can then be checked against what was kept.
     */
    private fun testHook(i: Intent) {
        // "testLibrary", "testLive": a Continue watching row and recently watched channels (tools/screens/tests/home-live.sh)
        TestSeed.apply(this, i)
        // "testLiveOpen": opens Live TV on the seeded playlist (tools/screens/tests/live-unload.sh)
        if (i.getBooleanExtra("testLiveOpen", false)) Live.open(this)
        // "testQuickRows": the Hold OK menu with this many stand-in rows, to check it scrolls (tools/screens/tests/pane-scroll.sh)
        i.getIntExtra("testQuickRows", 0).takeIf { it > 0 }?.let { n -> window.decorView.postDelayed({
            QuickMenu.menu(this, window.decorView, (1..n).map { k -> QuickMenu.Entry(dev.icaruslab.marquee.R.drawable.ic_mq_play, "Row $k") {} }) }, 1500) }
        // "testNewTv": this TV forgets the household's Trakt app, profiles, sign-ins and DOWN marks, as a new TV (keeps the server address)
        if (i.getBooleanExtra("testNewTv", false)) Store.clearForNewTv()
        if (i.getBooleanExtra("testNewTv", false)) Prefs.removeWhere { k -> k in setOf("trakt_client_id", "trakt_client_secret", "profile_main_name", "profiles",
            "household_at", "household_server", "profile", "trakt_queue", "dead_sources", "interrupted_play") || k.startsWith("watch_spots") || k.startsWith("watched_eps") || k.startsWith("thumbs") || k.startsWith("trakt_token:") || k.startsWith("trakt_avatar:") || k.startsWith("profile_label:") || k.startsWith("trakt_watched") }
        // "testServer": the Marquee server address, to check the Trakt send queue against a stand-in server
        i.getStringExtra("testServer")?.let { Prefs.setText("server_url", it) }
        // "testServerToken": the server's token, for a stand-in server that asks for one (tools/screens/tests/unmapped-menu.sh)
        i.getStringExtra("testServerToken")?.let { Prefs.setText("server_token", it) }
        // "testTrakt": a stand-in Trakt API (tools/screens/tests/trakt-app.sh); "testTraktId"/"testTraktSecret": the Trakt app's keys,
        // which a debug build can take over adb (a release build takes them only in Settings)
        i.getStringExtra("testTrakt")?.let { Prefs.setText("test_trakt_api", it) }
        if (i.hasExtra("testTraktId")) Trakt.setApp(i.getStringExtra("testTraktId").orEmpty(), i.getStringExtra("testTraktSecret").orEmpty())
        // "testListAdd" / "testListRemove": an IMDb id put on or taken off My List, wherever it lives for the profile (home-hub.sh C6-C8)
        for ((k, on) in listOf("testListAdd" to true, "testListRemove" to false)) i.getStringExtra(k)?.let { id ->
            Play.setWatchlist(Item(id, "movie", "Test film", "", "", "", ""), on) { ok -> Timber.tag("MarqueeHome").i("my list ${if (on) "add" else "remove"} $id via ${Play.listSource}: $ok") }
        }
        // "testSpot": "id:video:positionMs:durationMs", a spot kept as the player keeps it, for the profile's Nuvio progress (home-hub.sh C19)
        i.getStringExtra("testSpot")?.split(':')?.takeIf { it.size >= 4 }?.let { p ->
            val video = p.subList(1, p.size - 2).joinToString(":")
            val entry = JSONObject().put("_id", p[0]).put("type", if (video.contains(':')) "series" else "movie")
                .put("state", JSONObject().put("timeOffset", p[p.size - 2].toLong()).put("duration", p.last().toLong()).put("video_id", video))
            Play.toNuvio(entry)
        }
        // "testTmdbKey": a TMDB key, so a debug build without one shows the TMDB rows (tools/screens/tests/settings-rework.sh)
        i.getStringExtra("testTmdbKey")?.let { Prefs.setText("tmdb_key", it) }
        // "testTraktSignIn": the current profile signs in by device code (the stand-in takes the code at once)
        if (i.getBooleanExtra("testTraktSignIn", false)) lifecycleScope.launch {
            val c = Trakt.startSignIn() ?: run { Timber.tag("MarqueeTrakt").i("sign-in: no code"); return@launch }
            repeat(10) { kotlinx.coroutines.delay(c.intervalS * 1000L); if (Trakt.pollSignIn(c) == "done") { Timber.tag("MarqueeTrakt").i("signed in: ${Extensions.profileLabel(Extensions.profile)} as ${Trakt.userName}"); return@launch } }
        }
        // "testMark": a film marked watched, put on the watchlist and given thumbs up, as the current profile (trakt-app.sh T7)
        if (i.hasExtra("testMark")) Item("tt0111161", "movie", "Test film", "", "", "", "").let { f -> Trakt.watched(f, f.id); Trakt.setWatchlist(f, true); Trakt.setThumb(f, "up") }
        // "testResumeAt": reads the watch state again, then logs where that episode would resume for the current profile (trakt-sync.sh H1, H2)
        i.getStringExtra("testResumeAt")?.let { vid -> lifecycleScope.launch {
            WatchState.refresh()
            val s = WatchState.spotFor(vid, "")
            Timber.tag("MarqueeTrakt").i("resume ${Extensions.profileLabel(Extensions.profile)} $vid ms=${s?.ms ?: 0} pct=${s?.let { "%.2f".format(it.pct * 100) } ?: "0"}")
        } }
        // "testSources": a base URL whose test.mp4 the title page offers as two test sources
        i.getStringExtra("testSources")?.let { Prefs.setText("test_sources", it); Prefs.setText("test_order", i.getStringExtra("testOrder").orEmpty()) }
        // "testReset": no dead sources and no remembered source (tools/playback/fallback.sh starts each case clean)
        if (i.hasExtra("testReset")) { DeadSources.reset(); Prefs.setText("last_source:tt0903747:1:1", ""); Prefs.setText("test_dead_after", "") }
        // "testDeadAfterMs": how long the first source tried waits for its first picture before it counts as dead (20 s without it)
        if (i.hasExtra("testDeadAfterMs")) Prefs.setText("test_dead_after", i.getIntExtra("testDeadAfterMs", 0).toString())
        // "testAddons": stand-in add-ons and their sources, the first answering 6 s late (tools/screens/tests/addon-order.sh);
        // starts on the default order
        if (i.hasExtra("testAddonsMany")) Prefs.setOn("test_addons_many", i.getBooleanExtra("testAddonsMany", false))
        if (i.hasExtra("testAddons")) { Prefs.setOn("test_addons", i.getBooleanExtra("testAddons", false)); Prefs.setText("addon_order", "") }
        // "testAddonsEmpty": Add-on A's stand-in answers with no sources (tools/screens/tests/autoplay-first.sh)
        // "testDaily": the daily-show stand-in add-on (tools/screens/tests/daily-show.sh): "1" filtered, "raw" not, "" off
        if (i.hasExtra("testDaily")) Prefs.setText("test_daily", i.getStringExtra("testDaily").orEmpty())
        // "testNoRuntime": a stand-in source base URL; a title then lists two cards with no length of their own (tools/screens/tests/file-runs.sh); "" off
        if (i.hasExtra("testNoRuntime")) Prefs.setText("test_no_runtime", i.getStringExtra("testNoRuntime").orEmpty())
        if (i.hasExtra("testAddonsEmpty")) Prefs.setOn("test_addons_empty", i.getBooleanExtra("testAddonsEmpty", false))
        // "testProviders": stand-in sources from three add-ons (tools/screens/tests/providers.sh), "1" with
        // a Jellyfin copy, "2" without, "" off; "testDead": source keys marked DOWN; "testPick": the From filter's ticked chips
        if (i.hasExtra("testProviders")) { Prefs.setText("test_providers", i.getStringExtra("testProviders").orEmpty()); DeadSources.reset() }
        // "testDownloadSentMs": how long a download sent from this TV is remembered while the server doesn't list it (30 min without it)
        if (dev.icaruslab.marquee.BuildConfig.DEBUG && i.hasExtra("testDownloadSentMs")) Downloads.sentFor = i.getLongExtra("testDownloadSentMs", 30 * 60_000L)
        i.getStringExtra("testDead")?.split(',')?.filter { it.isNotEmpty() }?.forEach { DeadSources.mark(it) }
        // "testPickTitle": whose From filter testPick sets (the test film tt0111161 when not given)
        i.getStringExtra("testPick")?.let { TitleFilters.set(i.getStringExtra("testPickTitle") ?: "tt0111161", "From", it.split(',').filter { c -> c.isNotEmpty() }.toSet()) }
        // "testExtensions": the extensions turned on, "id=Name,..." ("" none); "testProfile": this TV's profile (tools/screens/tests/extensions.sh)
        i.getStringExtra("testExtensions")?.let { Prefs.setSet("extensions_on", it.split(',').filter { p -> p.contains('=') }.toSet()) }
        i.getStringExtra("testProfile")?.let { Prefs.setText("profile", it) }
        // "testProfiles": profiles left on this TV by an older version, "a,b" ("" none); they are never shown (tools/screens/tests/accounts.sh P5)
        i.getStringExtra("testProfiles")?.let { Prefs.setSet("profiles", it.split(',').filter { p -> p.isNotEmpty() }.toSet()) }
        // "testMainName": the main profile's name on screen ("" shows Main)
        i.getStringExtra("testMainName")?.let { Prefs.setText("profile_main_name", it) }
        // "testNuvio": a stand-in Nuvio discovery file ("" Nuvio's own), forgetting any Nuvio sign-in first; "testNuvioLogin": opens the Nuvio sign-in;
        // "testNuvioSignOut": signs this TV out of Nuvio as Settings does (tools/screens/tests/nuvio-account.sh)
        // "testStremio": a stand-in Stremio API, signed in with a test key ("" signs out of it) (tools/screens/tests/accounts.sh)
        i.getStringExtra("testStremio")?.let { Prefs.setText("test_stremio", it); Api.authKey = if (it.isEmpty()) null else "test-key"; Session.addons = emptyList() }
        i.getStringExtra("testNuvio")?.let { Nuvio.signOut(); Prefs.setText("nuvio_backend", ""); Prefs.setText("nuvio_anon", ""); Prefs.setText("test_nuvio", it) }
        if (i.hasExtra("testNuvioSignOut")) Nuvio.signOut()
        // "testJellyfinReset": this TV forgets its Jellyfin sign-in and Marquee server address, as a new TV (tools/screens/tests/qr-signin.sh)
        if (i.hasExtra("testJellyfinReset")) { Emby.signOut(); Prefs.setText("emby_declined", ""); Prefs.setText("server_url", "") }
        if (i.hasExtra("testNuvioLogin")) startActivity(Intent(this, NuvioLoginActivity::class.java))
        // sports-playback.sh: "testFollow" (game ids) follows them,
        // "testSportsGame" plays that game like a channel once the live games are in
        i.getStringExtra("testFollow")?.split(',')?.filter { it.isNotBlank() }?.forEach { Sports.setFollowing(it, true) }
        i.getStringExtra("testSportsGame")?.let { id -> lifecycleScope.launch {
            repeat(60) { if (Sports.liveGames().any { it.first.id == id }) { SportsLive.open(this@HomeActivity, id); return@launch }; kotlinx.coroutines.delay(500) }
        } }
        // "testSettings": opens Settings
        // "testSignedOut": what a signed-out launch opens (debug builds otherwise show the preview) (tools/screens/tests/accounts.sh P1)
        if (i.hasExtra("testSignedOut")) { signIn(); return }
        if (i.hasExtra("testSettings")) startActivity(Intent(this, SettingsActivity::class.java).apply { i.extras?.let { putExtras(it) } })
        val show = Item("tt0903747", "series", "Breaking Bad", "", "", "", "")
        i.getStringExtra("testPlay")?.let { url ->
            val vid = "tt0903747:1:${i.getIntExtra("testEp", 1)}"
            val src = Source(Addon("http://10.0.2.2:8096/manifest.json", JSONObject().put("id", "test").put("name", "Test")),
                JSONObject().put("url", url).put("name", "Test 1080p").put("title", i.getStringExtra("testFile") ?: "test.1080p.mp4"))
            lifecycleScope.launch { Play.start(this@HomeActivity, show, vid, "S1 E${i.getIntExtra("testEp", 1)}", src, emptyList(), i.getLongExtra("testFrom", WatchState.ms(vid)),
                // "testNext": the episode after it, so finishing it can be checked (tools/screens/tests/watch-next.sh)
                if (i.hasExtra("testNext")) Play.Next("tt0903747:1:${i.getIntExtra("testEp", 1) + 1}", "S1 E${i.getIntExtra("testEp", 1) + 1}", "") else null) }
        }
        if (i.hasExtra("testOpen")) Session.open(this, show)
        // "testTitle": "play" or "open" the page of S1 E1 with the test sources (the page plays them as it would, with its fallback order)
        i.getStringExtra("testTitle")?.let { Session.open(this, show.copy(videoId = "tt0903747:1:1"), autoplay = it == "play") }
        // "testMovie": a film id, played (from "testFrom") as a film instead of the episode
        i.getStringExtra("testMovie")?.let { id ->
            val film = Item(id, "movie", "Test film", "", "", "", "")
            val src = Source(Addon("http://10.0.2.2:8096/manifest.json", JSONObject().put("id", "test").put("name", "Test")),
                JSONObject().put("url", i.getStringExtra("testMovieUrl").orEmpty()).put("name", "Test 1080p").put("title", "test.1080p.mp4"))
            lifecycleScope.launch { Play.start(this@HomeActivity, film, id, "", src, emptyList(), i.getLongExtra("testFrom", 0)) }
        }
    }

    /** A page picked in the menu of another screen (Discover, a title page): shown here, in place */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("page")?.let { k -> rowsView.post { showArea(k) } }
    }

    /** The menu's pages switch in place here; Search keeps the page it came from; over Live TV, Live TV returns to the channel */
    override fun showArea(key: String): Boolean {
        when (key) {
            SPORTS -> if (skin.sportsDrawer) startActivity(Intent(this, SportsActivity::class.java)) else showPage(key)
            HOME, SHOWS, MOVIES, COLLECTIONS, ANIME, MY_LIST -> showPage(key)
            in Extensions.on.map { Extensions.PAGE + it.first } -> showPage(key)
            "search" -> startActivity(Intent(this, SearchActivity::class.java).putExtra("collections", page == COLLECTIONS))
            "live" -> if (overLive) backToLive() else return false
            // over Live TV, Settings is see-through too, so the channel keeps playing
            "settings" -> startActivity(Intent(this, if (overLive) LiveSettingsActivity::class.java else SettingsActivity::class.java))
            else -> return false
        }
        return true
    }

    /**
     * Over Live TV, Back from the open menu returns to the channel (instead of asking to exit).
     */
    override fun back() {
        if (overLive && menu.isOpen) { backToLive(); return }
        super.back()
        if (LogFile.debugLogging) Timber.tag("MarqueeHome").d("back: page=$page menu open=${menu.isOpen}")
    }

    /** The rows (nav-spec.md). ◀ at a row's start opens the menu (on Sports, panel 1 first); nothing else leaves them. */
    private val rowsZone: Zone by lazy { rowsZone("rows", rowsView) { left = Exit.To { panelZone } } }

    // ---- Sports' two panels ----
    private lateinit var sportsPanel: FrameLayout
    private val sportsPane by lazy { PaneList(this, "sports") }
    /** The section shown open (only one at a time), and whether the remote opened it (else the first with games is) */
    private var openSection = Sports.Section.LIVE
    private var sectionPicked = false
    /** The line of panel 1 the remote is on, and the line whose games panel 2 shows */
    private var paneIdx = 0
    private var picked: Sports.Entry? = null

    /** A line of panel 1: a section's header (no entry) or one of its sports or folders */
    private class PaneLine(val section: Sports.Section, val entry: Sports.Entry?)

    private fun paneLines(): List<PaneLine> = Sports.Section.values().filter { it != Sports.Section.FOLLOWING || Sports.total(it) > 0 }.flatMap { s ->
        listOf(PaneLine(s, null)) + if (s == openSection) Sports.entries(s).map { PaneLine(s, it) } else emptyList()
    }

    /** Panel 1: ▲ ▼ move along it, panel 2 showing the sport under the remote; ◀ the menu; ▶ panel 2 */
    private val panelZone: Zone by lazy { zone("sports-panel", sportsPanel) {
        entry = { sportsPanel }
        right = Exit.To { rowsZone }
        step = { _, dir, _ ->
            val n = paneLines().size
            when (dir) {
                View.FOCUS_UP -> (paneIdx > 0).also { if (it) movePane(paneIdx - 1) }
                View.FOCUS_DOWN -> (paneIdx < n - 1).also { if (it) movePane(paneIdx + 1) }
                else -> false
            }
        }
    } }

    /** The remote moved in panel 1: on a sport (or folder), panel 2 shows it, from what is already loaded */
    private fun movePane(i: Int) {
        paneIdx = i
        paneLines().getOrNull(i)?.entry?.let { pick(it) }
        drawPanel()
    }

    private fun pick(e: Sports.Entry?) {
        picked = e
        rowsView.scrollToPosition(0)
        render()
        rows.rows.firstOrNull()?.items?.firstOrNull()?.let { show(it) }
        status.visibility = if (rows.rows.isEmpty()) View.VISIBLE else View.GONE
        if (rows.rows.isEmpty()) status.text = sportsEmpty()
    }

    /** OK in panel 1: on a header, that section opens (the others shut) on its first sport; on a sport, panel 2 */
    private fun panelOk() {
        val line = paneLines().getOrNull(paneIdx) ?: return
        if (line.entry != null) { focus(rowsZone); return }
        openSection = line.section
        sectionPicked = true
        val lines = paneLines()
        val first = lines.indexOfFirst { it.section == openSection && it.entry != null }
        paneIdx = if (first >= 0) first else lines.indexOfFirst { it.section == openSection && it.entry == null }
        pick(lines.getOrNull(first)?.entry)
        drawPanel()
    }

    /** New events in: the open section (the first with games until the remote opens one), and the same line kept */
    private fun refreshPanel() {
        // the line the remote was on, as last drawn (a follow may have added or removed lines since)
        val was = drawnLines.getOrNull(paneIdx)
        // the remote waited on a header while its section had no sports: it lands on the first one once they load
        val hadPick = picked != null
        if (!sectionPicked && !userMoved) openSection = Sports.Section.values().firstOrNull { Sports.entries(it).isNotEmpty() } ?: Sports.Section.LIVE
        // the last followed game unfollowed (or over): FOLLOWING goes, LIVE opens
        if (openSection == Sports.Section.FOLLOWING && Sports.total(openSection) == 0) openSection = Sports.Section.LIVE
        val lines = paneLines()
        val p = picked
        picked = Sports.entries(openSection).firstOrNull { it.section == p?.section && it.key == p?.key } ?: Sports.entries(openSection).firstOrNull()
        val stay = if (was == null) -1 else lines.indexOfFirst { it.section == was.section && it.entry?.key == was.entry?.key }
        paneIdx = when {
            stay >= 0 && (was?.entry == null || was?.section == openSection) && (hadPick || picked == null) -> stay
            else -> lines.indexOfFirst { it.entry != null && it.entry.key == picked?.key }.takeIf { it >= 0 } ?: 0
        }
        drawPanel()
    }

    private fun sportsEmpty() = when {
        Sports.present == false -> "Add SerioussportSync or Nuvio Live Sports to your account to see sports"
        Sports.present == null -> "Loading sports…"
        else -> "Nothing in ${openSection.title.lowercase()} right now"
    }

    /** Panel 1, painted from memory: the line under the remote white, the one panel 2 shows tinted when the remote is in panel 2 */
    private fun drawPanel() {
        if (!::sportsPanel.isInitialized || sportsPanel.visibility != View.VISIBLE) return
        val lines = paneLines()
        drawnLines = lines
        val on = sportsPanel.hasFocus()
        sportsPane.clear()
        lines.forEachIndexed { i, l ->
            val here = on && i == paneIdx
            val shown = !on && l.entry != null && l.entry.key == picked?.key && l.section == picked?.section
            val head = l.entry == null
            val fg = if (here) Ui.BG else if (head && l.section != openSection) Ui.MUTED else Ui.TEXT
            val v = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(if (head) 10 else 22), dp(8), dp(10), dp(8)) }
            val text = if (head) (if (l.section == openSection) "▼  " else "▶  ") + l.section.title else l.entry!!.name
            v.addView(label(text, if (head) 13f else 15f, fg, bold = true).apply { ellipsize = TextUtils.TruncateAt.END; maxLines = 1 },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            v.addView(label((l.entry?.count ?: Sports.total(l.section)).toString(), 13f, if (here) Ui.BG else Ui.MUTED))
            v.background = when { here -> round(android.graphics.Color.WHITE, 8, this); shown -> round(Ui.SURFACE_2, 8, this); else -> null }
            sportsPane.add(v, focus = i == paneIdx)
        }
        sportsPane.show()
        // debug: panel 1's lines and where the remote is, for tools/screens/tests/sports-panels.sh
        if (LogFile.debugLogging) ("panel: " + lines.joinToString(" | ") { l -> if (l.entry == null) "${if (l.section == openSection) "v" else ">"} ${l.section.title}=${Sports.total(l.section)}" else "${l.entry.name}=${l.entry.count}" } +
            " @ " + (lines.getOrNull(paneIdx)?.let { it.entry?.name ?: it.section.title } ?: "") + " focus=$on").let { sig ->
            if (sig != lastPanel) { lastPanel = sig; Timber.tag("MarqueeSports").d(sig) } }
    }
    private var lastPanel = ""
    private var drawnLines: List<PaneLine> = emptyList()

    private fun backToLive() {
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    /** What the rows were loaded with: a change in Settings loads them again */
    private var loadedWith = ""
    private fun catalogSettings() = "${Extensions.on}|${Extensions.profile}|${Prefs.set("addon_no_catalogs").sorted()}|${Prefs.embyRows && Emby.signedIn}|${Trakt.available && Trakt.rowsOn}|${Trakt.signedIn}"

    private fun showPage(p: String) {
        page = p
        menu.mark(menuKey(p))
        sportsPanel.visibility = if (p == SPORTS) View.VISIBLE else View.GONE
        if (p == SPORTS) refreshPanel()
        // the live rows go stale within minutes: opening Sports reads them again (drawn when they arrive)
        if (p == SPORTS && Sports.liveStale()) lifecycleScope.launch {
            Sports.loadLive(Session.addons)
            if (page == SPORTS) showPageAgain()
        }
        // and SerioussportSync's past events after 10 min, so new events show without restarting
        if (p == SPORTS && Sports.present != null && Sports.stale()) lifecycleScope.launch {
            Sports.load(Session.addons)
            if (page == SPORTS) showPageAgain()
        }
        // the page as it last showed for this profile, at once; fresh rows replace it as they come
        if (p == COLLECTIONS && collectionRows.isEmpty()) collectionRows += RowPlan.keptCards(COLLECTIONS).values
        // nothing kept yet (the first opening): the rows to come show as placeholder cards at once, each filled as it lands
        if (p == COLLECTIONS && collectionRows.isEmpty() && !collectionsLoading)
            collectionRows += COLLECTION_ROWS.map { RowPlan.placeholder(RowPlan.Planned(it, true, COLLECTIONS, 6)) }
        if (p == COLLECTIONS && collectionRows.isNotEmpty() && collectionsKept == null) {
            collectionsKept = collectionRows.associateBy { it.title }
            loadCollections()
        }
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
        // Sports: the remote starts in panel 1
        if (p == SPORTS) {
            if (first != null) { show(first); rowsView.scrollToPosition(0) } else { status.visibility = View.VISIBLE; status.text = sportsEmpty() }
            sportsPanel.post { if (page == SPORTS) sportsPanel.requestFocus() }
        }
        else if (first != null) { show(first); rowsView.scrollToPosition(0); rowsView.post { focusRow(0) } }
        else {
            status.visibility = View.VISIBLE
            status.text = when (p) {
                MY_LIST -> MY_LIST_EMPTY
                COLLECTIONS -> "Couldn't load collections. Open the page again to retry."
                ANIME -> "None of your add-ons has anime catalogs"
                else -> if (p.startsWith(SPORTS + "/")) "No ${Sports.name(p.substringAfter('/'))} events yet" else "Nothing here yet"
            }
        }
    }

    /** Fills the rows for the chosen page (with the rows still loading as placeholders, in their place) */
    private fun render() {
        // Sports' panel 1 shows on Sports however the page was reached (the menu, a link, rows arriving)
        val onSports = page == SPORTS
        if ((sportsPanel.visibility == View.VISIBLE) != onSports) {
            sportsPanel.visibility = if (onSports) View.VISIBLE else View.GONE
            if (onSports) refreshPanel()
        }
        val shown = withPlaceholders(page, rowsFor(page))
        val before = rows.rows.toList()
        rows.rows.clear()
        rows.rows.addAll(shown)
        rows.swapIn(before, shown, Row::title)
        if (shown.isNotEmpty()) status.visibility = View.GONE
        // debug: the page's rows and each one's first title, for tools/screens/tests/home-hub.sh
        if (LogFile.debugLogging) ("$page: " + shown.joinToString(" | ") { r -> r.title + ":" + if (r.title == MY_LIST_ROW || r.kind == MY_LIST) r.items.joinToString(",") { it.name } else if (r.title == CONTINUE) r.items.joinToString(",") { "${it.name}@${(it.progress * 100).toInt()}" } else r.items.firstOrNull()?.name.orEmpty() }).let { sig ->
            if (sig != lastLogged) { lastLogged = sig; Timber.tag("MarqueeHome").d("page $sig") } }
        // until the first key the remote stays on the top row's first card, placeholder or not
        // Sports pages: every card of every row, for tools/screens/tests/sports.sh
        if (LogFile.debugLogging && (page == SPORTS || page.startsWith(SPORTS + "/"))) Timber.tag("MarqueeSports").d(
            "rows $page: " + shown.joinToString(" | ") { r -> r.title + "=" + r.items.joinToString(",") { it.name } })
        if (!userMoved && shown.isNotEmpty()) landFirst()
    }

    /** The rows a page shows, from what has loaded so far */
    private fun rowsFor(page: String): List<Row> = watchedHidden(when {
            // Home: your own rows, always in this order, then every add-on catalog in the add-ons' order (Stremio's Board, Nuvio's Home)
            page == HOME -> allRows.filter { it.title in LIBRARY_ROWS && !extensionRow(it) } + HOME_ROWS.filter { it !in LIBRARY_ROWS }.mapNotNull { t -> allRows.firstOrNull { it.title == t && !extensionRow(it) } } +
                allRows.filter { catalogRow(it) }
            page == MY_LIST -> myListGrids()
            page == COLLECTIONS -> collectionRows.map { r -> if (r.title == KEEP_GOING) r else Row(r.title, r.items.map(Collections::marked), r.wide, r.kind) }
                .let { rs -> val at = if (rs.firstOrNull()?.title == KEEP_GOING) 1 else 0; rs.take(at) + pinnedRow() + rs.drop(at) }
            page == ANIME -> allRows.filter { it.kind == ANIME }
            page == SPORTS -> picked?.let { Sports.entryRows(it, sportsCols()) }.orEmpty()
            page.startsWith(SPORTS + "/") -> Sports.folderRows(page.substringAfter('/'), sportsCols())
            // an extension's own page (Hulu): its rows only
            page in Extensions.on.map { Extensions.PAGE + it.first } -> allRows.filter { it.kind == page }
            else -> {
                val type = if (page == MOVIES) "movie" else "series"
                allRows.filter { it.kind != ANIME && !it.kind.startsWith(Extensions.PAGE) }.mapNotNull { r ->
                    r.items.filter { it.type == type }.takeIf { it.isNotEmpty() }?.let { r.copy(items = it) }
                }
            }
        })

    /** Sports finished loading while its page shows: the page again (its first card focused when it was empty) */
    private fun showPageAgain() {
        if (page == SPORTS) { render(); refreshPanel(); render(); if (!userMoved) sportsPanel.post { if (page == SPORTS && !userMoved) sportsPanel.requestFocus() }; if (rows.rows.isEmpty()) { status.visibility = View.VISIBLE; status.text = sportsEmpty() } else status.visibility = View.GONE; return }
        if (rows.rows.isEmpty()) showPage(page) else render()
    }

    private fun menuKey(p: String) = if (p.startsWith(SPORTS + "/")) SPORTS else p

    /** Wide cards a Sports grid line holds: the list starts at the rail, cards 16 dp in, 48 dp kept at the end, a card 176 dp + 12 dp gap */
    // From the screen's width only, never the list's measured width: the list is 0 wide before its first layout, and a
    // column count that changes between two renders re-cuts every line and drops the remote out of the rows
    private fun sportsCols(): Int {
        val widthDp = resources.configuration.screenWidthDp - Ui.RAIL - SPORTS_PANEL_W
        return ((widthDp - 16 - 48 + 12) / 188).coerceAtLeast(1)
    }



    // ---- Rows in their final order from the first frame ----
    /** False while Home's rows are still coming in: rows of the page's last layout that are not in yet show as placeholders */
    private var settled = false

    /** The pages whose layout is kept for their next opening */
    private val planned = listOf(HOME, SHOWS, MOVIES, ANIME)

    /**
     * While loading, the page's rows as it last showed them (kept on the TV): each one that is in takes its own
     * place, each one not in yet is a row of placeholder cards. A row that was not there last time goes in after
     * the row it follows. Once loading ends the plain rows show, and their order is kept for next time.
     */
    private fun withPlaceholders(page: String, real: List<Row>): List<Row> {
        if (settled || page !in planned) return real
        // (a layout kept by an older version may name rows that no longer go on this page)
        // (a row is kept once by its name: a layout kept with a name twice draws that row twice)
        val plan = RowPlan.read(page).filter { page != HOME || it.title in HOME_ROWS || it.kind in CATALOG_KINDS }.distinctBy { it.title }
        if (plan.isEmpty()) return real
        val byTitle = real.associateBy { it.title }
        // a row not in yet shows the cards it showed last time for this profile, else placeholder cards; the rows on the
        // first screen wait as placeholders instead, so nothing visible is redrawn when their own answer lands
        val kept = RowPlan.keptCards(page)
        val out = plan.mapIndexed { i, p -> byTitle[p.title] ?: kept[p.title]?.takeIf { i >= FIRST_SCREEN_ROWS } ?: RowPlan.placeholder(p) }.toMutableList()
        real.forEachIndexed { i, r ->
            if (out.any { it.title == r.title }) return@forEachIndexed
            val after = real.subList(0, i).lastOrNull { prev -> out.any { it.title == prev.title } }
            val at = if (after == null) out.size.coerceAtMost(1) else out.indexOfFirst { it.title == after.title } + 1
            out.add(at.coerceAtLeast(1).coerceAtMost(out.size), r)
        }
        return out
    }

    /** Loading ended: placeholders that never filled go, and each page's rows are kept as its next opening's layout */
    private fun settle() {
        if (settled) return
        settled = true
        for (p in planned) rowsFor(p).let { RowPlan.write(p, it); RowPlan.keepCards(p, it) }
        render()
    }

    /** Settings → Hide what I've watched: catalog rows leave out titles the library marks as watched */
    private fun watchedHidden(list: List<Row>): List<Row> {
        if (!Prefs.hideWatched) return list
        fun watched(id: String) = Play.library[id]?.optJSONObject("state")?.let { it.optInt("timesWatched") > 0 || it.optInt("flaggedWatched") > 0 } == true
        return list.mapNotNull { r ->
            if (r.title == CONTINUE || r.title == MY_LIST_ROW || r.title == LIVE_ROW || r.kind == MY_LIST || r.kind == Sports.KIND) r
            else r.items.filter { !watched(it.id) }.takeIf { it.isNotEmpty() }?.let { r.copy(items = it) }
        }
    }

    // ---- Movies › Collections ----
    private val collectionRows = mutableListOf<Row>()
    private var collectionsLoading = false
    /** The Collections rows kept from last time, shown until each row's fresh answer is in (null: none drawn) */
    private var collectionsKept: Map<String, Row>? = null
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
        if (collectionsKept == null) collectionsKept = emptyMap()
        lifecycleScope.launch {
            var keep: List<Item> = emptyList()
            var f: List<Item> = emptyList()
            val lists = linkedMapOf<String, List<Item>>(*COLLECTION_ROWS.drop(1).map { it to emptyList<Item>() }.toTypedArray())
            val kept = collectionsKept.orEmpty()
            // a row not answered yet keeps last time's cards
            var done = false
            // (placeholder cards go once loading is over and the row's answer never came)
            fun row(name: String, items: List<Item>) = items.ifEmpty { kept[name]?.items?.takeUnless { done && it.all { i -> i.type == RowPlan.TYPE } }.orEmpty() }
                .takeIf { it.isNotEmpty() }?.let { Row(name, it, wide = true, kind = COLLECTIONS) }
            fun publish() {
                val first = collectionRows.isEmpty()
                collectionRows.clear()
                (if (done) keep.takeIf { it.isNotEmpty() }?.let { Row(KEEP_GOING, it, wide = true, kind = COLLECTIONS) } else row(KEEP_GOING, keep))?.let { collectionRows += it }
                row("Featured", f)?.let { collectionRows += it }
                for ((name, items) in lists) row(name, items)?.let { collectionRows += it }
                // kept as it stands now, so a page left before every answer is in still opens from it next time
                RowPlan.keepCards(COLLECTIONS, collectionRows)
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
            done = true
            publish()
            collectionsLoading = false
            if (page == COLLECTIONS && collectionRows.isEmpty()) showPage(COLLECTIONS)
        }
    }

    override fun listChanged() {
        placeLibraryRows(); if (page == SPORTS) refreshPanel(); render()
        // an unfollow can take away the card the remote was on: it goes to the grid's first card, or back to panel 1
        // when the grid is gone, so the panel never goes dark
        if (page == SPORTS) rowsView.post {
            val f = currentFocus
            if (f == null || !f.isShown || f is androidx.recyclerview.widget.RecyclerView) {
                if (rows.rows.any { it.items.isNotEmpty() }) focusCard(0, 0) else focus(panelZone)
            }
            // Android may hand the remote to the panel itself; it was painted before that, with no line lit,
            // so it looked gone until a key repainted it: paint it again now the remote has landed
            drawPanel()
            if (LogFile.debugLogging) Timber.tag("MarqueeSports").d("focus after list change: " + when {
                sportsPanel.hasFocus() -> "panel"; rowsView.hasFocus() -> "rows"; else -> "none" })
        }
    }

    override fun onResume() {
        super.onResume()
        // debug builds: when Home's next frame is drawn, back from the player (tools/screens/tests/player-exit.sh C1)
        if (LogFile.debugLogging) android.view.Choreographer.getInstance().postFrameCallback { Timber.tag("MarqueeExit").d("home drawn at ${android.os.SystemClock.uptimeMillis()}") }
        // the Play build opens signed out: Stremio add-ons are optional there
        if (!Api.signedIn && !BuildConfig.PLAY && !Api.preview) { signIn(); return }
        if (loaded && loadedWith.isNotEmpty() && loadedWith != catalogSettings()) { recreate(); return }
        // a skin picked in Settings: Home is drawn again in it (the page keeps the place it was opened on)
        if (skin !== dev.icaruslab.marquee.marquee.skin.Skins.current) { recreate(); return }
        if (!loaded) { loaded = true; startLoad() } else {
            menu.shown()
            if (!menu.visible(menuKey(page))) page = HOME
            menu.mark(menuKey(page))
            render()
            placeLibraryRows()
            refocusOpened()
            lifecycleScope.launch { refreshLibrary(); refreshLive(); refreshKeepGoing() }
            // My List from Trakt or the Nuvio profile: another TV (or Nuvio's own app) may have changed it
            if (Play.listSource != "stremio") lifecycleScope.launch { Play.refreshList(); placeLibraryRows() }
            if (Extensions.on.isNotEmpty()) lifecycleScope.launch { loadExtensions(Session.addons) }
        }
        // reads what the server offers (downloads, ratings) before a title page asks
        Downloads.extensions()
        // back on Home: Trakt's rows and watch state again (another TV may have changed them); keys and profiles from the server
        if (loadedOnce) { refreshTrakt(); lifecycleScope.launch { Household.pull(); DeadSources.pull(); if (PrefsSync.pull()) render() } }
        if (Trakt.signedIn || MarqueeServer.connected) lifecycleScope.launch { val changed = WatchState.refresh(); topIn("trakt"); if (changed) placeLibraryRows() }
        loadedOnce = true
        // a page picked from Live TV's side menu opens once Live has closed
        Live.goTo?.let { k -> Live.goTo = null; rowsView.post { go(k) } }
    }

    /** Signed out: the Stremio or Nuvio chooser */
    private fun signIn() {
        startActivity(Intent(this, SetupActivity::class.java))
        finish()
    }

    private fun loadAll() = lifecycleScope.launch {
        status.visibility = View.VISIBLE
        status.text = "Loading your catalogs…"
        // the page's rows as placeholders from the first frame, before anything has answered
        render()
        val t0 = android.os.SystemClock.uptimeMillis()
        fun note(what: String) { if (LogFile.debugLogging) Timber.tag("MarqueeHome").d("load +${android.os.SystemClock.uptimeMillis() - t0}ms $what") }
        // the add-on list, the library and the recent channels are read at once: none needs another, and the
        // top rows (Continue watching, Live TV, My List) are placed as soon as the library is in
        // (a failure is kept as the answer, so it never cancels the reads beside it)
        val asking = async { try { Result.success(if (BuildConfig.PLAY && !Api.signedIn) emptyList<Addon>() else Api.addons()) } catch (e: Exception) { Result.failure(e) } }
        // this load's add-ons, not the last profile's, answer a lookup made meanwhile
        Session.addons = emptyList()
        Session.addonsComing = async { asking.await().getOrDefault(emptyList()) }
        launch { refreshLibrary(); note("library placed") }
        launch { refreshLive(); note("live placed") }
        val addons = asking.await().getOrElse { e ->
            if (!Api.signedIn && BuildConfig.PLAY) emptyList<Addon>() // the session ended: carry on signed out
            else {
                if (!Api.signedIn) { signIn(); return@launch }
                status.text = if (Nuvio.signedIn) "Couldn't reach Nuvio (${e.message}). Open Home again to retry." else "Couldn't reach Stremio (${e.message}). Open Home again to retry."
                loaded = false
                return@launch
            }
        }
        Session.addons = addons
        note("add-ons ${addons.size}")
        loadedWith = catalogSettings()
        // Settings → Local library: Jellyfin's Recently added
        if (Prefs.embyRows && Emby.signedIn) launch {
            val got = withTimeoutOrNull(15_000) { try { Emby.rows() } catch (_: Exception) { null } }.orEmpty()
            if (got.isEmpty()) return@launch
            addFront(got)
        }
        // Trakt's Recommended and Trending
        if (LogFile.debugLogging) Timber.tag("MarqueeTrakt").d("home load: ${Extensions.profileLabel(Extensions.profile)} signed in ${Trakt.signedIn}")
        if (Trakt.available && Trakt.rowsOn) launch {
            val trakt = withTimeoutOrNull(20_000) { try { Trakt.rows() } catch (_: Exception) { null } }.orEmpty()
            traktTitles = trakt.map { it.title }
            if (LogFile.debugLogging) Timber.tag("MarqueeTrakt").d("home rows: " + trakt.joinToString(" | ") { "${it.title}:${it.items.firstOrNull()?.name}" })
            if (trakt.isNotEmpty()) addFront(trakt)
        }
        // My List from Trakt's watchlist or the Nuvio profile's list (the Stremio library's is placed with the library)
        if (Play.listSource != "stremio") launch {
            withTimeoutOrNull(20_000) { Play.refreshList() }
            topIn("list")
        }
        // Settings → Extensions: each turned-on extension's rows, for its own page
        launch { loadExtensions(addons) }
        // Sports: SerioussportSync's events, for the Sports page only (never Home, Shows or Movies)
        launch { Sports.load(addons); if (page == SPORTS || page.startsWith(SPORTS + "/")) showPageAgain() }
        launch { Sports.loadLive(addons); if (page == SPORTS) showPageAgain() }
        val all = addons.filter { Prefs.catalogsOn(it.id) && !Extensions.owns(it) && !Sports.owns(it) && !Sports.live(it) }.flatMap { it.homeCatalogs() }
            .filter { it.type == "movie" || it.type == "series" || it.type == "anime" }
        // every catalog an add-on offers for its feed (none that needs a search or other required extra), in the
        // add-ons' order, for Home, Movies and Shows; each genre row (Top game shows) right after the first catalog
        // whose genres offer it
        val genreFrom = GENRE_ROWS.mapNotNull { (genre, title) -> all.firstOrNull { it.type == "series" && genre in it.genres }?.let { it to it.genre(genre, title) } }
        val catalogs = all.take(MAX_CATALOGS).flatMap { c -> listOf(c) + genreFrom.filter { it.first === c }.map { it.second } }
        // every catalog is asked at once; each row shows as soon as its own answer is in, in its add-on's place
        // (after the rows of the catalogs before it), never held by a slower one
        fun kindOf(c: Catalog) = if (c.type == "anime" || c.addon.name.contains("anime", ignoreCase = true)) ANIME else c.type
        // "Popular · Movies", "Top · Shows": a row says whether it holds films or shows (a genre row names itself)
        fun baseTitle(c: Catalog) = if (c.extra.isNotEmpty()) c.name else "${c.name} · ${if (kindOf(c) == ANIME && c.type != "anime") "Anime" else typeName(c.type)}"
        // a name two catalogs share: the later one in the add-ons' order carries its add-on's name, whichever answers first
        val titles = catalogs.mapIndexed { i, c -> baseTitle(c).let { t -> if (catalogs.take(i).any { baseTitle(it) == t }) "$t · ${c.addon.name}" else t } }
        val landed = arrayOfNulls<Row>(catalogs.size)
        catalogs.mapIndexed { i, c ->
            launch {
                val items = withTimeoutOrNull(20_000) {
                    try {
                        Api.read(c.addon.url("catalog", c.type, c.id, c.extra)) { j -> j.optJSONArray("metas").objects()
                            .map(Item::from).filter { it.id.isNotEmpty() && it.poster.isNotEmpty() }
                            .map { if (it.type.isEmpty()) it.copy(type = c.type) else it } }
                    } catch (_: Exception) { null }
                }
                if (items.isNullOrEmpty()) { note("catalog ${titles[i]}: none"); return@launch }
                val title = titles[i].let { t -> if (allRows.any { it.title == t }) "$t · ${c.addon.name}" else t }
                val row = Row(title, items, kind = kindOf(c), display = c.display)
                landed[i] = row
                val before = (i - 1 downTo 0).firstNotNullOfOrNull { k -> landed[k]?.let { r -> allRows.indexOfFirst { it === r } }?.takeIf { it >= 0 } }
                val after = (i + 1 until landed.size).firstNotNullOfOrNull { k -> landed[k]?.let { r -> allRows.indexOfFirst { it === r } }?.takeIf { it >= 0 } }
                allRows.add(before?.plus(1) ?: after ?: allRows.size, row)
                render()
                landFirst()
                note("row in: $title")
            }
        }.joinAll()
        note("catalogs done")
        if (rowsFor(page).isEmpty() && page == HOME) status.text = if (!Api.signedIn) "Marquee comes empty. Add a channel playlist, your Jellyfin server, a Marquee server or a TMDB key in Settings, or sign in to Stremio there to use your add-ons."
            else "None of your add-ons had a catalog to show"
        // My List opened directly (or left empty once loading ended): its own empty text, never "Loading…" forever
        if (rowsFor(page).isEmpty() && page == MY_LIST) { status.visibility = View.VISIBLE; status.text = MY_LIST_EMPTY }
    }

    /**
     * The rows of each turned-on extension (Up next, its shows), for its page in the side menu; never on Home.
     * Asked again each time Home comes back, so Up next moves on after an episode.
     */
    private suspend fun loadExtensions(addons: List<Addon>) {
        val mine = addons.filter { Extensions.owns(it) }
        Extensions.noteRows(mine.map { Extensions.extensionOf(it) }.toSet(),
            mine.filter { (it.manifest.optJSONArray("catalogs")?.length() ?: 0) > 0 }.map { Extensions.extensionOf(it) }.toSet())
        menu.shown()
        for (a in mine) {
            val kind = Extensions.PAGE + Extensions.extensionOf(a)
            val got = a.homeCatalogs().mapNotNull { c ->
                val items = withTimeoutOrNull(20_000) {
                    try { Api.read(c.addon.url("catalog", c.type, c.id)) { j -> j.optJSONArray("metas").objects().map(::extensionCard) } } catch (_: Exception) { null }
                } ?: return@mapNotNull null
                // an episode row (Up next) is wide, with the episode's picture
                Row(c.name, items.map { it.first }, wide = items.isNotEmpty() && items.all { it.second }, kind = kind, display = c.display)
            }
            val at = allRows.indexOfFirst { it.kind == kind }
            allRows.removeAll { it.kind == kind }
            allRows.addAll(if (at < 0) allRows.size else at.coerceAtMost(allRows.size), got.filter { it.items.isNotEmpty() })
            render()
        }
    }

    /** An extension's card, and whether it is an episode (landscape): "S2 E964  ·  Dec 1" under the show's name */
    private fun extensionCard(m: JSONObject): Pair<Item, Boolean> {
        val episode = m.optString("posterShape") == "landscape"
        val item = Item.from(m)
        if (!episode) return item to false
        val video = m.optJSONObject("behaviorHints")?.optString("defaultVideoId").orEmpty()
        val label = Regex("""^S\d+ E\d+""").find(item.description)?.value.orEmpty()
        val day = try {
            java.time.LocalDate.parse(item.year.take(10)).format(java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.US))
        } catch (_: Exception) { "" }
        return item.copy(videoId = video, subtitle = label, year = day) to true
    }

    /** Rows that go above the add-ons' rows: Emby, Trakt and TMDB, each set after the ones already placed */
    private val frontTitles = mutableSetOf<String>()
    /** Back on Home: Trakt's rows again, swapped in where the old ones were */
    private fun refreshTrakt() = lifecycleScope.launch {
        if (!loaded || !Trakt.available || !Trakt.rowsOn) return@launch
        val got = withTimeoutOrNull(20_000) { try { Trakt.rows() } catch (_: Exception) { null } } ?: return@launch
        fun sig(list: List<Row>) = list.joinToString("|") { r -> r.title + ":" + r.items.joinToString(",") { it.id } }
        val current = allRows.filter { it.title in traktTitles }
        if (sig(got) == sig(current)) return@launch
        val at = allRows.indexOfFirst { it.title in traktTitles }
        allRows.removeAll { it.title in traktTitles }
        frontTitles -= traktTitles.toSet()
        traktTitles = got.map { it.title }
        if (at < 0) { addFront(got); return@launch }
        allRows.addAll(at.coerceAtMost(allRows.size), got)
        frontTitles += traktTitles
        render()
    }

    override fun onPause() {
        super.onPause()
    }

    private fun addFront(got: List<Row>) {
        val fresh = got.filter { g -> allRows.none { it.title == g.title } }
        if (fresh.isEmpty()) return
        val at = allRows.indexOfLast { it.title == CONTINUE || it.title == MY_LIST_ROW || it.title == LIVE_ROW || it.title in frontTitles } + 1
        frontTitles += fresh.map { it.title }
        allRows.addAll(at, fresh)
        render()
        landFirst()
    }

    /** Set once the library was read (or could not be): until then the top rows are not placed from a partial one */
    private var libraryRead = false

    private suspend fun refreshLibrary() {
        val lib = try { Play.readLibrary() } catch (_: Exception) { libraryRead = true; topIn("library"); return }
        Play.library = lib.associateBy { it.optString("_id") }.toMutableMap()
        libraryRead = true
        topIn("library")
    }

    /** The channels watched most recently, for the Live TV row (Home only, never over Live TV) */
    private suspend fun refreshLive() {
        if (overLive) return
        liveCards = try { Live.recentCards(this) } catch (_: Exception) { topIn("live"); return }
        topIn("live")
        // the guide not read yet: read once (the copy kept on the TV), then the cards again with what's on now
        if (!Epg.ready && !guideAsked && liveCards.isNotEmpty() && Epg.URL.isNotEmpty()) {
            guideAsked = true
            Epg.load(this) { if (Epg.ready) lifecycleScope.launch { refreshLive() } }
        }
    }
    /** The guide was asked for once in this Home's life */
    private var guideAsked = false

    /**
     * The top rows are made from several answers (the library, Trakt's progress, its watchlist, the recent channels).
     * Placing each as it came redrew the rows two or three times; they now wait for every answer this profile has
     * coming (at most [TOP_WAIT_MS]) and are placed once.
     */
    private val topWaiting = mutableSetOf<String>()
    private var topWait = 0
    private fun startTopWait() {
        topWaiting.clear()
        topWaiting += "library"
        if (Trakt.signedIn || MarqueeServer.connected) topWaiting += "trakt"
        if (Play.listSource != "stremio") topWaiting += "list"
        if (Store.liveRecent().isNotEmpty()) topWaiting += "live"
        val load = ++topWait
        lifecycleScope.launch { kotlinx.coroutines.delay(TOP_WAIT_MS); if (load == topWait && topWaiting.isNotEmpty()) { topWaiting.clear(); placeLibraryRows() } }
    }
    private fun topIn(source: String) { topWaiting.remove(source); if (topWaiting.isEmpty()) placeLibraryRows() }

    /** An extension's row belongs on its own page: a row of the same name as one of Home's is not Home's */
    private fun extensionRow(r: Row) = r.kind.startsWith(Extensions.PAGE)
    /** An add-on catalog's row (not Trakt's, Jellyfin's, the library's or an extension's) */
    private fun catalogRow(r: Row) = r.kind in CATALOG_KINDS && r.title !in HOME_ROWS
    private fun libraryRow(r: Row) = (r.title == CONTINUE || r.title == MY_LIST_ROW || r.title == LIVE_ROW) && !extensionRow(r)

    /** Continue watching, the Live TV row right under it, and My List go first; they change only when what's in them changed */
    private fun placeLibraryRows() {
        if (!libraryRead || topWaiting.isNotEmpty()) return
        val cw = Session.continueWatching(Play.library.values, WatchState.traktCards()).takeIf { it.isNotEmpty() }?.let { Row(CONTINUE, it, wide = true) }
        val live = liveCards.takeIf { it.isNotEmpty() }?.let { Row(LIVE_ROW, it, wide = true, kind = Live.TYPE) }
        // My List: the profile's account list combined with its Trakt watchlist (Play.list)
        val mine = Play.list.takeIf { it.isNotEmpty() }?.let { Row(MY_LIST_ROW, it) }
        val wanted = (if (Prefs.continueFirst) listOf(cw, live, mine) else listOf(mine, cw, live)).filterNotNull()
        val current = allRows.filter { libraryRow(it) }
        fun sig(list: List<Row>) = list.joinToString("|") { r -> r.title + ":" + r.items.joinToString(",") { "${it.id}/${it.videoId}/${(it.progress * 100).toInt()}" } }
        if (sig(wanted) == sig(current)) return
        allRows.removeAll { libraryRow(it) }
        allRows.addAll(0, wanted)
        render()
        landFirst()
    }

    /**
     * Until the first key, the remote stays on the first card of the top row (Continue watching) with that
     * row at the top, however the rows load in or move
     */
    private fun landFirst() {
        if (userMoved || rows.rows.isEmpty()) return
        rowsView.postDelayed({ if (!userMoved) { if (page == SPORTS) sportsPanel.requestFocus() else focusRow(0) } }, 150)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && !covered()) userMoved = true
        return super.dispatchKeyEvent(event)
    }

    private fun focusRow(index: Int) = focusCard(index, 0)


    private fun focusCard(row: Int, col: Int) = focusCard(rowsView, row, col)

    /** The hero follows the remote: the focused title's logo, meta, plot and art */
    private fun show(item: Item) = if (item.type == RowPlan.TYPE) hero.clear() else hero.show(item)

    /**
     * The My List page:
     * My List's films, then its shows, each a grid of poster lines as wide as the page fits, never scrolling
     * sideways. Only a grid's first line has its heading, with the grid's count. An empty grid is left out.
     */
    private fun myListGrids(): List<Row> {
        val list = allRows.firstOrNull { it.title == MY_LIST_ROW }?.items.orEmpty()
        // the rows list starts at the rail, its cards 16 dp in, 48 dp kept at the end; a poster is 100 dp + 12 dp gap
        val widthDp = (if (::rowsView.isInitialized && rowsView.width > 0) rowsView.width / resources.displayMetrics.density else resources.configuration.screenWidthDp - Ui.RAIL.toFloat()).toInt()
        val cols = ((widthDp - 16 - 48 + 12) / 112).coerceAtLeast(1)
        fun grid(title: String, items: List<Item>) = items.chunked(cols).mapIndexed { i, line ->
            Row(if (i == 0) title else "$title ${i + 1}", line, kind = MY_LIST, heading = i == 0, count = items.size)
        }
        val titles = list.filter { it.type != Collections.TYPE }
        val (films, shows) = titles.partition { it.type == "movie" }
        return grid(MY_LIST_MOVIES, films) + grid(MY_LIST_SHOWS, shows) + grid(MY_LIST_COLLECTIONS, savedCollections().map(Collections::marked))
    }

    /** The collections on My List: the ones the account's list holds, then the ones added on this TV, each once */
    private fun savedCollections(): List<Item> =
        (allRows.firstOrNull { it.title == MY_LIST_ROW }?.items.orEmpty().filter { it.type == Collections.TYPE } + Collections.pinned()).distinctBy { it.id }

    /** Collections' own My List row: the saved collections, newest first */
    private fun pinnedRow(): List<Row> = savedCollections().takeIf { it.isNotEmpty() }
        ?.let { listOf(Row(PINNED, it.map(Collections::marked), wide = true, kind = COLLECTIONS)) }.orEmpty()

    /** Keeps the focused row at the top, as Netflix does */
    companion object {
        const val CONTINUE = "Continue watching"
        const val MY_LIST_ROW = "My List"
        const val MY_LIST_MOVIES = "Movies"
        const val MY_LIST_COLLECTIONS = "Collections"
        const val MY_LIST_SHOWS = "TV Shows"
        const val MY_LIST_EMPTY = "My List is empty. Hold OK on any title, then My List."
        const val LIVE_ROW = "Live TV"
        const val PINNED = "My List"
        const val HOME = "home"
        const val SHOWS = "shows"
        const val MOVIES = "movies"
        const val ANIME = "anime"
        const val MY_LIST = "mylist"
        const val COLLECTIONS = "collections"
        /** The Collections page's own rows, in order (Keep going and My List join them) */
        val COLLECTION_ROWS = listOf("Featured", "Popular", "Top rated", "New releases")
        const val SPORTS = "sports"
        /** Sports' panel 1, in dp */
        private const val SPORTS_PANEL_W = 240
        const val KEEP_GOING = "Keep going"
        /** The most add-on catalogs loaded (Home, Movies and Shows): far more rows than anyone scrolls */
        private const val MAX_CATALOGS = 40
        /** The kinds of an add-on catalog's row (its type, or anime) */
        private val CATALOG_KINDS = setOf("movie", "series", ANIME)
        /** Rows of one genre, asked from the first show catalog that offers it, by the genre's name in the add-on's list */
        private val GENRE_ROWS = listOf("Game-Show" to "Top game shows")
        /** The rows a screen shows at first: they wait as placeholders for fresh cards, never drawn from the kept ones */
        private const val FIRST_SCREEN_ROWS = 3
        private const val TOP_WAIT_MS = 2500L
        /** Home's rows, in order */
        val HOME_ROWS = listOf(CONTINUE, LIVE_ROW, MY_LIST_ROW, Emby.RECENT, Trakt.RECOMMENDED, Trakt.TRENDING)
        /** Home's first rows, in the order Settings → Continue watching first puts them */
        private val LIBRARY_ROWS = setOf(CONTINUE, LIVE_ROW, MY_LIST_ROW)
    }
}

private var pairAsked = false
