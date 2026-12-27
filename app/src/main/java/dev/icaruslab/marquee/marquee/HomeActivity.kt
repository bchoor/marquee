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
    private lateinit var hero: dev.icaruslab.marquee.marquee.skin.HeroPart
    private lateinit var rowsView: RecyclerView
    private lateinit var status: TextView
    private val rows = RowsAdapter({ show(it) }, { when (it.type) {
        RowPlan.TYPE -> {} // a placeholder: its title is not in yet
        CatalogActivity.TYPE -> CatalogActivity.open(this, it)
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
    private var lastLogged = ""
    private var loadedOnce = false
    private var page = HOME
    private var loaded = false
    /** Set by the first key pressed on Home: until then the remote stays on the first row's first card as rows load in */
    private var userMoved = false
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
        got.clear(); answered.clear(); catalogTitles = null; settled = false
        if (LogFile.debugLogging) Timber.tag("MarqueeProfile").d("home rows for ${Extensions.profileLabel(loadedFor)}")
        val job = loadAll()
        loadJob = job
        lifecycleScope.launch { job.join(); if (loadJob === job && !job.isCancelled) settle() }
        // a server that wants a token this TV lacks: offer pairing once per launch
        if (!pairAsked) lifecycleScope.launch { if (MarqueeServer.needsPairing()) { pairAsked = true; showPairDialog { recreate() } } }
    }

    /** A page picked in the menu of another screen (Discover, a title page): shown here, in place */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("page")?.let { k -> rowsView.post { showArea(k) } }
    }

    /** The menu's pages switch in place here; Search keeps the page it came from */
    override fun showArea(key: String): Boolean {
        when (key) {
            SPORTS -> if (skin.sportsDrawer) startActivity(Intent(this, SportsActivity::class.java)) else showPage(key)
            HOME, SHOWS, MOVIES, COLLECTIONS, ANIME, MY_LIST -> showPage(key)
            in Extensions.on.map { Extensions.PAGE + it.first } -> showPage(key)
            "search" -> startActivity(Intent(this, SearchActivity::class.java).putExtra("collections", page == COLLECTIONS))
            "settings" -> startActivity(Intent(this, SettingsActivity::class.java))
            else -> return false
        }
        return true
    }

    override fun back() {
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
            val shows = listOf(l.section.title, l.entry?.name, l.entry?.count ?: Sports.total(l.section), here, shown, l.section == openSection)
            sportsPane.add("${l.section.title}/${l.entry?.key}", shows, focus = i == paneIdx) {
                val fg = if (here) Ui.BG else if (head && l.section != openSection) Ui.MUTED else Ui.TEXT
                val v = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(if (head) 10 else 22), dp(8), dp(10), dp(8)) }
                val text = if (head) (if (l.section == openSection) "▼  " else "▶  ") + l.section.title else l.entry!!.name
                v.addView(label(text, if (head) 13f else 15f, fg, bold = true).apply { ellipsize = TextUtils.TruncateAt.END; maxLines = 1 },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                v.addView(label((l.entry?.count ?: Sports.total(l.section)).toString(), 13f, if (here) Ui.BG else Ui.MUTED))
                v.background = when { here -> round(android.graphics.Color.WHITE, 8, this); shown -> round(Ui.SURFACE_2, 8, this); else -> null }
                v
            }
        }
        sportsPane.show()
        // debug: panel 1's lines and where the remote is, for tools/screens/tests/sports-panels.sh
        if (LogFile.debugLogging) ("panel: " + lines.joinToString(" | ") { l -> if (l.entry == null) "${if (l.section == openSection) "v" else ">"} ${l.section.title}=${Sports.total(l.section)}" else "${l.entry.name}=${l.entry.count}" } +
            " @ " + (lines.getOrNull(paneIdx)?.let { it.entry?.name ?: it.section.title } ?: "") + " focus=$on").let { sig ->
            if (sig != lastPanel) { lastPanel = sig; Timber.tag("MarqueeSports").d(sig) } }
    }
    private var lastPanel = ""
    private var drawnLines: List<PaneLine> = emptyList()

    /** What the rows were loaded with: a change in Settings loads them again */
    private var loadedWith = ""
    private fun catalogSettings() = "${Extensions.on}|${Extensions.profile}|${Prefs.set("addon_no_catalogs").sorted()}|${Prefs.text(HomeCatalogs.PREF)}|${Prefs.embyRows && Emby.signedIn}|${Trakt.available && Trakt.rowsOn}|${Trakt.signedIn}"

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
        // (without TMDB the kept cards could not open, so none are drawn)
        if (p == COLLECTIONS && collectionRows.isEmpty() && Tmdb.enabled) collectionRows += RowPlan.keptCards(COLLECTIONS).values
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
        val shown = rowsFor(page)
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
            page == HOME -> homeRows()
            page == MY_LIST -> myListGrids()
            page == COLLECTIONS -> collectionRows.map { r -> if (r.title == KEEP_GOING) r else Row(r.title, r.items.map(Collections::marked), r.wide, r.kind) }
                .let { rs -> val at = if (rs.firstOrNull()?.title == KEEP_GOING) 1 else 0; rs.take(at) + pinnedRow() + rs.drop(at) }
            page == ANIME -> homeRows().filter { it.kind == ANIME }
            page == SPORTS -> picked?.let { Sports.entryRows(it, sportsCols()) }.orEmpty()
            page.startsWith(SPORTS + "/") -> Sports.folderRows(page.substringAfter('/'), sportsCols())
            // an extension's own page (Hulu): its rows only
            page in Extensions.on.map { Extensions.PAGE + it.first } -> extensionRows[page].orEmpty()
            else -> {
                val type = if (page == MOVIES) "movie" else "series"
                homeRows().filter { it.kind != ANIME }.mapNotNull { r ->
                    r.items.filter { it.type == type || it.type == CatalogActivity.TYPE }.takeIf { l -> l.any { it.type == type } }?.let { r.copy(items = it) }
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



    // ---- Home: one row order, one loader ----
    /**
     * Home's rows in one order that never changes while they load: your own rows (as Settings → Continue watching
     * first puts them), Trakt's, every add-on catalog in the add-ons' order (last visit's order until the add-on
     * list is in), then Jellyfin's library last.
     */
    private fun order(): List<String> =
        (if (Prefs.continueFirst) listOf(CONTINUE, LIVE_ROW, MY_LIST_ROW) else listOf(MY_LIST_ROW, CONTINUE, LIVE_ROW)) +
            listOf(Trakt.RECOMMENDED, Trakt.TRENDING) +
            (catalogTitles ?: RowPlan.read(HOME).map { it.title }.filter { it !in OWN_ROWS && it != Emby.RECENT }) +
            Emby.RECENT

    /** Each row as its own source last answered it, by title */
    private val got = HashMap<String, Row>()
    /** The rows whose source has answered (one that answered with nothing has no row) */
    private val answered = HashSet<String>()
    /** The catalogs' row titles, in order, once the add-on list is in */
    private var catalogTitles: List<String>? = null
    /** Each turned-on extension's rows, for its own page */
    private val extensionRows = HashMap<String, List<Row>>()
    /** Set once every source of this load has answered: rows never answered go, and the layout is kept */
    private var settled = false

    /** A source's answer fills its own row, in its own place; an answer equal to the one shown changes nothing */
    private fun fill(title: String, row: Row?) {
        val r = row?.takeIf { it.items.isNotEmpty() }
        if (title in answered && got[title] == r) return
        answered += title
        if (r == null) got.remove(title) else got[title] = r
        render()
    }

    /**
     * Home's rows: an answered row as it came; one not answered yet shows its last cards, else grey cards when it was
     * there last time or its source is on (a catalog, Jellyfin, Trakt)
     */
    private fun homeRows(): List<Row> {
        val kept = RowPlan.keptCards(HOME)
        val plan = RowPlan.read(HOME).associateBy { it.title }
        val coming = catalogTitles.orEmpty() + listOfNotNull(Emby.RECENT.takeIf { Prefs.embyRows && Emby.signedIn }) +
            (if (Trakt.available && Trakt.rowsOn) listOfNotNull(Trakt.RECOMMENDED.takeIf { Trakt.signedIn }, Trakt.TRENDING) else emptyList())
        return order().distinct().mapNotNull { t ->
            got[t] ?: if (settled || t in answered) null
            else kept[t] ?: (plan[t] ?: RowPlan.Planned(t, false, "", 6).takeIf { t in coming })?.let(RowPlan::placeholder)
        }
    }

    /** The profile's add-on list as last read, kept on the TV */
    private fun addonsFile() = java.io.File(filesDir, "addons-" + Integer.toHexString(Extensions.profile.hashCode()) + ".json")
    private fun keepAddons(addons: List<Addon>) = try {
        addonsFile().writeText(org.json.JSONArray(addons.map { JSONObject().put("url", it.transportUrl).put("manifest", it.manifest) }).toString())
    } catch (err: Exception) { LogFile.failed("HomeActivity.keepAddons", err) }
    /** The catalog row titles from the kept add-on list (null when none is kept) */
    private fun keptAddons(): List<String>? = try {
        val f = addonsFile()
        if (!f.exists()) null else HomeCatalogs.titles(HomeCatalogs.shown(org.json.JSONArray(f.readText()).objects().map { Addon(it.optString("url"), it.optJSONObject("manifest") ?: JSONObject()) }))
    } catch (err: Exception) { LogFile.failed("HomeActivity.keptAddons", err); null }

    /** Trakt ended this profile's sign-in: told once here; Settings keeps a dot in the side menu until it signs in again */
    private fun tellTraktLost() {
        Trakt.toldLost()
        android.app.AlertDialog.Builder(this).setTitle("Trakt disconnected")
            .setMessage("Trakt signed ${Extensions.profileLabel(Extensions.profile)} out on this TV. Progress and My List from Trakt are paused until you sign in again.")
            .setPositiveButton("Reconnect") { _, _ -> startActivity(Intent(this, SettingsActivity::class.java)
                .putExtra("section", SettingsActivity.TRACKING).putExtra(SettingsActivity.TRAKT_SIGN_IN, true)) }
            .setNegativeButton("Later", null).show()
    }

    /** Every source has answered: Home's rows and cards are kept as the next opening's layout */
    private fun settle() {
        settled = true
        render()
        homeRows().let { RowPlan.write(HOME, it); RowPlan.keepCards(HOME, it) }
    }

    /** Continue watching and My List: the library, Trakt's progress and the profile's list, read at once and placed together */
    private suspend fun fillOwn() = kotlinx.coroutines.coroutineScope {
        AccountWatched.retry() // why: watched marks an account didn't take yet go again
        val library = async { try { Play.readLibrary() } catch (err: Exception) { LogFile.failed("HomeActivity.fillOwn", err); null } }
        val progress = async { if (Trakt.signedIn || MarqueeServer.connected) WatchState.refresh() }
        val list = async { if (Play.listSource != "stremio") withTimeoutOrNull(20_000) { Play.refreshList() } }
        val lib = library.await()
        // marks made in the account's other apps: read on its own, so the rows never wait for a long history.
        // A Stremio library's are taken off it now, before its entries become the screens' to change
        val stremio = lib?.takeUnless { Nuvio.signedIn && !Extensions.isStremio(Extensions.profile) }
            ?.let { offMain { AccountWatched.marks(it) } }
        lifecycleScope.launch { if (AccountWatched.read(stremio)) placeOwn() }
        lib?.let { Play.library = it.associateBy { e -> e.optString("_id") }.toMutableMap() }
        progress.await(); list.await()
        placeOwn()
    }

    private fun placeOwn() {
        fill(CONTINUE, Row(CONTINUE, Session.continueWatching(Play.library.values, WatchState.traktCards()), wide = true))
        fill(MY_LIST_ROW, Row(MY_LIST_ROW, Play.list))
    }

    /** The channels watched most recently; the guide read once, then the cards again with what's on now */
    private suspend fun fillLive() {
        val cards = try { Live.recentCards(this) } catch (err: Exception) { LogFile.failed("HomeActivity.fillLive", err); return fill(LIVE_ROW, got[LIVE_ROW]) }
        fill(LIVE_ROW, Row(LIVE_ROW, cards, wide = true, kind = Live.TYPE))
        if (!Epg.ready && !guideAsked && cards.isNotEmpty() && Epg.URL.isNotEmpty()) {
            guideAsked = true
            Epg.load(this) { if (Epg.ready) lifecycleScope.launch { fillLive() } }
        }
    }
    /** The guide was asked for once in this Home's life */
    private var guideAsked = false

    /** Settings → Local library: Jellyfin's Recently added */
    private suspend fun fillLocal() {
        val rows = if (Prefs.embyRows && Emby.signedIn) withTimeoutOrNull(15_000) { try { Emby.rows() } catch (err: Exception) { LogFile.failed("HomeActivity.fillLocal", err); null } } else emptyList()
        fill(Emby.RECENT, rows?.firstOrNull() ?: got[Emby.RECENT].takeIf { rows == null })
    }

    /** Trakt's Recommended and Trending */
    private suspend fun fillTrakt() {
        // the profile's taste for Search and Discover, read in the background (at most twice a day) so neither waits on Trakt
        lifecycleScope.launch { try { Taste.refresh() } catch (err: Exception) { LogFile.failed("HomeActivity.taste", err) } } // why: no answer keeps the taste as it was
        val rows = if (Trakt.available && Trakt.rowsOn) withTimeoutOrNull(20_000) { try { Trakt.rows() } catch (err: Exception) { LogFile.failed("HomeActivity.fillTrakt", err); null } } else emptyList()
        for (t in listOf(Trakt.RECOMMENDED, Trakt.TRENDING)) fill(t, if (rows == null) got[t] else rows.firstOrNull { it.title == t })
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
            val kept = if (Tmdb.enabled) collectionsKept.orEmpty() else emptyMap()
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
        placeOwn(); if (page == SPORTS) refreshPanel(); render()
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
        if (Trakt.lostUntold()) tellTraktLost()
        // a skin picked in Settings: Home is drawn again in it (the page keeps the place it was opened on)
        if (skin !== dev.icaruslab.marquee.marquee.skin.Skins.current) { recreate(); return }
        if (!loaded) { loaded = true; startLoad() } else {
            menu.shown()
            if (!menu.visible(menuKey(page))) page = HOME
            menu.mark(menuKey(page))
            render()
            refocusOpened()
            // back on Home: nothing reloads; the rows another screen or TV may have changed ask again and change in place
            lifecycleScope.launch { fillOwn() }
            lifecycleScope.launch { fillLive() }
            lifecycleScope.launch { fillTrakt() }
            refreshKeepGoing()
            if (Extensions.on.isNotEmpty()) lifecycleScope.launch { loadExtensions(Session.addons) }
        }
        // reads what the server offers (downloads, ratings) before a title page asks
        Downloads.extensions()
        // back on Home: Trakt's rows and watch state again (another TV may have changed them); keys and profiles from the server
        if (loadedOnce) lifecycleScope.launch { Household.pull(); DeadSources.pull(); if (PrefsSync.pull()) render() }
        loadedOnce = true
    }

    /** Signed out: the Stremio or Nuvio chooser */
    internal fun signIn() {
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
        launch { fillOwn(); note("own rows in") }
        launch { fillLive(); note("live in") }
        // the catalog rows' order from the add-on list kept last time, worked out by this version's own rules
        launch { val kept = offMain { keptAddons() }; if (catalogTitles == null && kept != null) { catalogTitles = kept; render() } }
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
        offMain { keepAddons(addons) }
        note("add-ons ${addons.size}")
        loadedWith = catalogSettings()
        launch { fillLocal() }
        launch { fillTrakt() }
        // Settings → Extensions: each turned-on extension's rows, for its own page
        launch { loadExtensions(addons) }
        // Sports: SerioussportSync's events, for the Sports page only (never Home, Shows or Movies)
        launch { Sports.load(addons); if (page == SPORTS || page.startsWith(SPORTS + "/")) showPageAgain() }
        launch { Sports.loadLive(addons); if (page == SPORTS) showPageAgain() }
        // every catalog an add-on offers for its feed, in the profile's order (HomeCatalogs): their places are known
        // now (a catalog gone since last time leaves); every one is asked at once and fills its own row
        val catalogs = HomeCatalogs.shown(addons)
        val titles = HomeCatalogs.titles(catalogs)
        catalogTitles = titles
        render()
        catalogs.mapIndexed { i, c ->
            launch {
                val items = withTimeoutOrNull(20_000) {
                    try {
                        Api.read(c.addon.url("catalog", c.type, c.id, c.extra)) { j -> j.optJSONArray("metas").objects()
                            .map(Item::from).filter { it.id.isNotEmpty() && it.poster.isNotEmpty() }
                            .map { if (it.type.isEmpty()) it.copy(type = c.type) else it } }
                    } catch (err: Exception) { LogFile.failed("HomeActivity.note", err); null }
                }.orEmpty()
                // "See all" closes the row: the whole catalog on its own page
                fill(titles[i], items.takeIf { it.isNotEmpty() }?.let {
                    Row(titles[i], it + CatalogActivity.seeAll(c, titles[i]), kind = HomeCatalogs.kindOf(c), count = it.size, display = c.display) })
                note("row in: ${titles[i]} (${items.size})")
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
            val found = a.homeCatalogs().mapNotNull { c ->
                val items = withTimeoutOrNull(20_000) {
                    try { Api.read(c.addon.url("catalog", c.type, c.id)) { j -> j.optJSONArray("metas").objects().map(::extensionCard) } } catch (err: Exception) { LogFile.failed("HomeActivity.loadExtensions", err); null } // why: an unreadable value reads as the default
                } ?: return@mapNotNull null
                // an episode row (Up next) is wide, with the episode's picture
                Row(c.name, items.map { it.first }, wide = items.isNotEmpty() && items.all { it.second }, kind = kind, display = c.display)
            }
            extensionRows[kind] = found.filter { it.items.isNotEmpty() }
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
        val day = LogFile.field("HomeActivity.extensionCard", item.year) {
            java.time.LocalDate.parse(it.take(10)).format(java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.US))
        }.orEmpty()
        return item.copy(videoId = video, subtitle = label, year = day) to true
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
    private fun show(item: Item) = if (item.type == RowPlan.TYPE) hero.clear() else if (item.type != CatalogActivity.TYPE) hero.show(item) else Unit

    /**
     * The My List page:
     * My List's films, then its shows, each a grid of poster lines as wide as the page fits, never scrolling
     * sideways. Only a grid's first line has its heading, with the grid's count. An empty grid is left out.
     */
    private fun myListGrids(): List<Row> {
        val list = got[MY_LIST_ROW]?.items.orEmpty()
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
        (got[MY_LIST_ROW]?.items.orEmpty().filter { it.type == Collections.TYPE } + Collections.pinned()).distinctBy { it.id }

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
        /** Home's own rows: Continue watching, Live TV and My List */
        private val OWN_ROWS = setOf(CONTINUE, LIVE_ROW, MY_LIST_ROW)
    }
}

private var pairAsked = false
