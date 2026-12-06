package com.notdxbi.dxbi.tv.marquee

import android.app.Activity
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.notdxbi.dxbi.tv.R
import android.widget.TextView
import coil3.load
import timber.log.Timber

/**
 * Live TV's own layers over the full-screen channel, worked with TiviMate's keys:
 * OK = the info card (the controls with Info open, as with films), long OK = favourite, Left = channel list (Left again = groups), Up = previous channel,
 * Down = recent channels (Down again = the player menu), Right = the side panel, Channel +/- = next/previous.
 * Everything is see-through: the channel keeps playing full screen behind it.
 */
class LiveOverlay(private val act: Activity, parent: FrameLayout, private val host: Host) {
    interface Host {
        fun play(url: String, title: String)
        /** How far behind live, in ms (0 when live) */
        fun behindMs(): Long
        fun showMenu()
        /** The player controls with Info open */
        fun showInfo()
        fun leave()
        /** A Marquee page picked from the side menu, opened over the playing channel */
        fun browse(key: String) { Live.goTo = key; leave() }
        fun flash(text: String)
        /** How long it has played without a stall, in ms (the source checks wait for 20 s of it) */
        fun smoothMs(): Long = 0L
        /** The playing source as the player has it: picture height, sound language, delivery (× real time); null = not known */
        fun now(): Now = Now(null, null, null)
    }
    class Now(val height: Int?, val lang: String?, val delivery: Float?)

    private enum class S { NONE, BANNER, LIST, GROUPS, RECENT, SIDE, RAIL, SOURCES, GUIDE }
    private var s = S.NONE
    private val handler = Handler(Looper.getMainLooper())
    private val eaten = HashSet<Int>()

    var playing: Live.Channel? = null; private set
    private var copy = 0
    private var previous: Live.Channel? = null
    /** The list showing: a group's name, or [FAV] / [Live.RECENT] */
    private var group = ""
    private var listIdx = 0
    /** The groups panel: the row the remote is on, and the playlist shown open */
    private var paneIdx = 0
    private var openPl: String? = null
    private var recentIdx = 0
    /** The Down row: Recent (0) or Favorites (1); the remote on its buttons (0) or its cards (1); first card shown */
    private var downTab = 0
    private var downRow = 1
    private var downBtn = 0
    /** Long OK: fired once per press */
    private var longFired = false
    private var sideIdx = 0
    /** The Sources panel: whose sources, the one the remote is on, and where Back returns */
    private var srcChannel: Live.Channel? = null
    private var srcIdx = 0
    private var srcFrom = S.NONE
    private var guideIdx = 0
    /** Quiet checks of the playing channel's other sources (LiveProbe): results this tune, whether the offer was decided, the source offered */
    private val checks = HashMap<Int, LiveProbe.Result>()
    private var decided = false
    private var offerIdx = -1
    private var tuneGen = 0

    private val SEE = Ui.PANEL
    private val SEE_2 = Ui.LIVE_SEE_2

    private val root = FrameLayout(act).apply { isClickable = false; isFocusable = false }
    private val groupsBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SEE); setPadding(act.dp(14), act.dp(28), act.dp(14), act.dp(20)); visibility = View.GONE }
    private val listBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SEE_2); setPadding(act.dp(12), act.dp(24), act.dp(12), act.dp(20)); clipToPadding = false; visibility = View.GONE }
    private val banner = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = round(Ui.SHEET, 14, act); setPadding(act.dp(28), act.dp(20), act.dp(28), act.dp(20)); visibility = View.GONE }
    private val sideBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SEE); setPadding(act.dp(18), act.dp(28), act.dp(18), act.dp(20)); visibility = View.GONE }
    /** Marquee's own side menu (Frame.kt), the one every page uses: one component, so a change is made once */
    private val menu = SideMenu(act, "live") { key -> close(); if (key != "live") host.browse(key) }
    private val guideBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.SHEET); setPadding(act.dp(40), act.dp(28), act.dp(40), act.dp(24)); visibility = View.GONE }
    private val recentBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(act.dp(48), act.dp(60), act.dp(48), act.dp(28)) }
    /** "Better source found": top right, over the channel, for 10 s */
    private val offerBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; background = round(Ui.SHEET_PANEL, 14, act); setPadding(act.dp(24), act.dp(18), act.dp(24), act.dp(18)); visibility = View.GONE }

    // every pane the remote moves through scrolls one way: Ui's PaneList keeps the remote's row whole on screen
    private val sidePane = PaneList(act, "right")
    private val srcPane = PaneList(act, "sources")
    private val groupsPane = PaneList(act, "groups")
    private val listPane = PaneList(act, "channels")
    private val guidePane = PaneList(act, "guide")
    private val downPane = PaneList(act, "down", horizontal = true)

    init {
        val w = act.resources.displayMetrics.widthPixels
        root.addView(groupsBox, FrameLayout.LayoutParams((w * 0.2).toInt(), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        root.addView(listBox, FrameLayout.LayoutParams((w * 0.36).toInt(), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        root.addView(menu.view, FrameLayout.LayoutParams(act.dp(Ui.RAIL_OPEN), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        menu.view.visibility = View.GONE
        root.addView(sideBox, FrameLayout.LayoutParams((w * 0.26).toInt(), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))
        root.addView(guideBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(banner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(act.dp(40), 0, act.dp(40), act.dp(32)) })
        recentBox.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Ui.NAVY_CLEAR, Ui.MENU_SHUT))
        root.addView(recentBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(offerBox, FrameLayout.LayoutParams(act.dp(420), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, act.dp(36), act.dp(40), 0) })
        parent.addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    /** Loads the playlist and starts the last channel watched */
    fun start() {
        handler.removeCallbacks(probeTick)
        handler.postDelayed(probeTick, 1_000)
        val first = Live.channels.isEmpty()
        Live.load(act, cached = { if (playing == null) startFirst() }) { fresh ->
            if (playing == null) startFirst()
            else if (!fresh && Live.channels.isEmpty()) host.flash("Couldn't load the live playlist")
        }
        if (!first || Live.channels.isNotEmpty()) startFirst()
        // what's on: the guide is read in the background, and open lists redraw once it's in
        Epg.load(act) { if (s != S.NONE) render() }
    }

    private fun startFirst() {
        if (playing != null || Live.groups.isEmpty()) return
        val c = Live.byId(Live.lastId)?.takeIf { it.copies.isNotEmpty() } ?: Live.groups.first().channels.first()
        group = c.group
        tune(c)
    }

    fun tune(c: Live.Channel, at: Int = 0) {
        if (playing?.id != c.id) previous = playing
        playing = c
        copy = at.coerceIn(0, (c.copies.size - 1).coerceAtLeast(0))
        newSource()
        Live.watched(c)
        c.copies.getOrNull(copy)?.let { host.play(it.url, c.name) }
        showBanner()
    }

    /** The playing copy failed: the next copy takes over (true), or there is none left (false) */
    fun failed(): Boolean {
        val c = playing ?: return false
        if (copy + 1 >= c.copies.size) { host.flash("${c.name}: no working source right now"); return false }
        copy++
        newSource()
        host.flash("${c.name}: trying source ${copy + 1} of ${c.copies.size}")
        host.play(c.copies[copy].url, c.name)
        return true
    }

    private fun groupChannels(): List<Live.Channel> = channelsOf(group)
    private fun channelsOf(k: String): List<Live.Channel> = when (k) {
        FAV -> Live.favorites()
        Live.RECENT -> Live.recent()
        else -> Live.groups.firstOrNull { it.name == k }?.channels.orEmpty()
    }
    private fun groupName(k: String) = when (k) { FAV -> "Favorites"; Live.RECENT -> Live.RECENT; else -> Live.groups.firstOrNull { it.name == k }?.label ?: k }

    /** A row of the groups panel: the guide button, Favorites / Recent / a group (its key), or a playlist's header */
    private class PaneRow(val kind: Int, val key: String, val text: String, val count: Int)

    /**
     * The groups panel (Bikram, 2026-12-03): the TV guide button, Favorites, Recent, then each playlist switched on;
     * only the open playlist shows its groups ("almost like an accordion").
     */
    private fun paneRows(): List<PaneRow> {
        val rows = arrayListOf(PaneRow(GUIDE_ROW, "", "TV guide", -1), PaneRow(KEY_ROW, FAV, "Favorites", Live.favorites().size), PaneRow(KEY_ROW, Live.RECENT, Live.RECENT, Live.recent().size))
        for ((pl, _) in Live.playlists()) {
            val gs = Live.groups.filter { it.playlist == pl }
            if (gs.isEmpty()) continue
            rows += PaneRow(HEAD_ROW, pl, pl, gs.sumOf { it.channels.size })
            if (pl == openPl) gs.forEach { rows += PaneRow(KEY_ROW, it.name, it.label, it.channels.size) }
        }
        return rows
    }

    /** The groups panel opens on the list's own row, its playlist open */
    private fun openPane() {
        if (group != FAV && group != Live.RECENT) openPl = Live.playlistOf(group)
        paneIdx = paneRows().indexOfFirst { it.kind == KEY_ROW && it.key == group }.coerceAtLeast(0)
        s = S.GROUPS
    }

    private fun zap(d: Int) {
        val now = playing ?: return
        var list = groupChannels()
        if (list.none { it.id == now.id }) list = Live.groups.firstOrNull { g -> g.channels.any { it.id == now.id } }?.channels ?: Live.groups.firstOrNull()?.channels ?: return
        val i = list.indexOfFirst { it.id == now.id }
        tune(list[(i + d + list.size) % list.size])
    }

    /** The player's Info for the playing channel: its logo, the programme on now, its sub-title, and what's next */
    fun info(): com.notdxbi.dxbi.tv.PlayerControls.Info? {
        val c = playing ?: return null
        val (now, next) = Epg.nowNext(c.tvg)
        return com.notdxbi.dxbi.tv.PlayerControls.Info(
            poster = c.logo,
            title = listOfNotNull(c.name, now?.title).joinToString(" · "),
            parts = listOfNotNull(now?.let { "${Epg.clock(it.start)}–${Epg.clock(it.stop)}" }, next?.let { "Next · ${it.title} · ${Epg.clock(it.start)}" }),
            desc = now?.sub.orEmpty(),
            people = "",
            logo = true)
    }

    /** Back: closes what's open (true), or nothing was open (false) */
    fun back(): Boolean = if (offerIdx >= 0 && (s == S.NONE || s == S.BANNER)) { hideOffer("stays on source ${copy + 1}"); true } else when (s) {
        // Back while watching opens Marquee's side menu over the channel (Bikram, 2026-11-27); a page picked there leaves Live
        S.NONE, S.BANNER -> { openRail(fromPlayback = true); true }
        S.GROUPS -> { s = S.LIST; render(); true }
        S.RAIL -> { if (railFromPlayback) close() else { s = S.GROUPS; render() }; true }
        S.SOURCES -> { if (srcFrom == S.LIST) { s = S.LIST; render() } else close(); true }
        else -> { close(); true }
    }

    fun close() { s = S.NONE; render() }

    /** True when Back opened the side menu over the playing channel: Back or Right shuts it again */
    private var railFromPlayback = false

    private fun openRail(fromPlayback: Boolean) {
        railFromPlayback = fromPlayback
        showRail()
        render()
    }

    private fun showRail() {
        s = S.RAIL
        menu.shown()
        menu.open(true)
        menu.view.visibility = View.VISIBLE
        menu.focus()
    }

    /** The remote while the player menu is down. True when the key was Live's */
    private var okHeld = false
    fun key(e: KeyEvent): Boolean {
        val code = e.keyCode
        // OK acts when let go; held, it turns the channel's favourite on or off instead (Bikram, 2026-12-03: "a long OK")
        // (decided when OK goes down: an OK that opened a panel must not act again in it when let go)
        val isOk = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
        // the "Better source found" offer takes OK while nothing else is open
        if (isOk && offerIdx >= 0 && (s == S.NONE || s == S.BANNER) && e.action == KeyEvent.ACTION_DOWN) {
            if (e.repeatCount == 0) acceptOffer()
            eaten.add(code)
            return true
        }
        if (isOk && e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) okHeld = longTarget() != null
        if (isOk && okHeld) {
            if (e.action == KeyEvent.ACTION_DOWN) {
                if (e.repeatCount == 0) longFired = false
                else if (!longFired) { longFired = true; longTarget()?.let { favorite(it) } }
                eaten.add(code)
                return true
            }
            if (e.action == KeyEvent.ACTION_UP) {
                eaten.remove(code)
                okHeld = false
                if (!longFired) handle(code, 0)
                longFired = false
                return true
            }
        }
        if (e.action == KeyEvent.ACTION_UP) return eaten.remove(code)
        if (e.action != KeyEvent.ACTION_DOWN) return false
        val took = handle(code, e.repeatCount)
        if (took) eaten.add(code)
        return took
    }

    /** The channel a long OK would favourite where the remote is now (null: OK is plain here) */
    private fun longTarget(): Live.Channel? = when (s) {
        S.NONE, S.BANNER -> playing
        S.LIST -> groupChannels().getOrNull(listIdx)
        S.GUIDE -> groupChannels().getOrNull(guideIdx)
        S.RECENT -> if (downRow == 1) downList().getOrNull(recentIdx) else null
        else -> null
    }

    private fun favorite(c: Live.Channel) {
        val on = Live.toggleFavorite(c)
        android.widget.Toast.makeText(act, if (on) "★ ${c.name} added to Favorites" else "☆ ${c.name} removed from Favorites", android.widget.Toast.LENGTH_SHORT).show()
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("favorite ${c.id} $on")
        if (s != S.NONE && s != S.BANNER) render()
    }

    private fun handle(code: Int, repeat: Int): Boolean {
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
        val chUp = code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_UP
        val chDown = code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN
        when (s) {
            S.NONE, S.BANNER -> when {
                // Single OK shows the info card, as with films; long OK is the favourite (Bikram, 2026-12-03 9:51 AM PT)
                ok -> { if (repeat == 0) { close(); host.showInfo() } }
                code == KeyEvent.KEYCODE_DPAD_LEFT -> openList()
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> { if (repeat == 0) { sideIdx = sideItems().indexOfFirst { it.go != null }.coerceAtLeast(0); s = S.SIDE; render() } }
                code == KeyEvent.KEYCODE_DPAD_UP -> { if (repeat == 0) previous?.let { tune(it) } }
                code == KeyEvent.KEYCODE_DPAD_DOWN -> { if (repeat == 0) openRecent() }
                chUp -> zap(+1)
                chDown -> zap(-1)
                else -> return false
            }
            S.LIST -> {
                val list = groupChannels()
                val n = list.size
                when {
                    code == KeyEvent.KEYCODE_DPAD_UP && n > 0 -> listIdx = (listIdx - 1 + n) % n
                    code == KeyEvent.KEYCODE_DPAD_DOWN && n > 0 -> listIdx = (listIdx + 1) % n
                    chUp && n > 0 -> listIdx = (listIdx - 8).coerceAtLeast(0)
                    chDown && n > 0 -> listIdx = (listIdx + 8).coerceAtMost(n - 1)
                    ok && n > 0 -> { val c = list[listIdx]; if (c.id == playing?.id) { close(); return true } else { tune(c); s = S.LIST } }
                    code == KeyEvent.KEYCODE_DPAD_LEFT -> openPane()
                    // Right on a channel: its sources
                    code == KeyEvent.KEYCODE_DPAD_RIGHT && n > 0 -> { if (repeat == 0) openSources(list[listIdx], S.LIST); return true }
                    code == KeyEvent.KEYCODE_DPAD_RIGHT -> { close(); return true }
                    else -> return ok || code in DPAD
                }
                render()
            }
            S.SOURCES -> {
                val c = srcChannel ?: run { close(); return true }
                val n = c.copies.size
                when {
                    code == KeyEvent.KEYCODE_DPAD_UP && n > 0 -> srcIdx = (srcIdx - 1 + n) % n
                    code == KeyEvent.KEYCODE_DPAD_DOWN && n > 0 -> srcIdx = (srcIdx + 1) % n
                    ok && n > 0 -> { if (repeat == 0) { val again = c.id == playing?.id && srcIdx == copy; if (!again) tune(c, srcIdx); close() }; return true }
                    code == KeyEvent.KEYCODE_DPAD_LEFT -> { back(); return true }
                    code == KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
                    else -> return false
                }
                render()
            }
            S.GUIDE -> {
                val list = groupChannels()
                val n = list.size
                when {
                    code == KeyEvent.KEYCODE_DPAD_UP && n > 0 -> guideIdx = (guideIdx - 1 + n) % n
                    code == KeyEvent.KEYCODE_DPAD_DOWN && n > 0 -> guideIdx = (guideIdx + 1) % n
                    chUp && n > 0 -> guideIdx = (guideIdx - 8).coerceAtLeast(0)
                    chDown && n > 0 -> guideIdx = (guideIdx + 8).coerceAtMost(n - 1)
                    ok && n > 0 -> { if (repeat == 0) { tune(list[guideIdx]); close() }; return true }
                    code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
                    else -> return false
                }
                render()
            }
            S.GROUPS -> {
                val rows = paneRows()
                val n = rows.size
                fun moveTo(i: Int) { paneIdx = i; rows[i].takeIf { it.kind == KEY_ROW }?.let { group = it.key; listIdx = 0 } }
                when {
                    code == KeyEvent.KEYCODE_DPAD_UP -> moveTo((paneIdx - 1 + n) % n)
                    code == KeyEvent.KEYCODE_DPAD_DOWN -> moveTo((paneIdx + 1) % n)
                    code == KeyEvent.KEYCODE_DPAD_RIGHT || ok -> {
                        val r = rows.getOrNull(paneIdx) ?: return true
                        when (r.kind) {
                            GUIDE_ROW -> { if (repeat == 0) openGuide(); return true }
                            // a playlist's header: opens it and shuts the open one
                            HEAD_ROW -> { if (repeat == 0) { openPl = if (openPl == r.key) null else r.key; paneIdx = paneRows().indexOfFirst { it.kind == HEAD_ROW && it.key == r.key } } }
                            else -> { group = r.key; listIdx = groupChannels().indexOfFirst { it.id == playing?.id }.coerceAtLeast(0); s = S.LIST }
                        }
                    }
                    // Left from the groups: Marquee's side menu, over the channel that keeps playing
                    code == KeyEvent.KEYCODE_DPAD_LEFT -> { railFromPlayback = false; showRail() }
                    else -> return ok || code in DPAD
                }
                render()
            }
            S.SIDE -> {
                val items = sideItems()
                when {
                    code == KeyEvent.KEYCODE_DPAD_UP -> sideIdx = (sideIdx - 1 + items.size) % items.size
                    code == KeyEvent.KEYCODE_DPAD_DOWN -> sideIdx = (sideIdx + 1) % items.size
                    ok -> { if (repeat == 0) items.getOrNull(sideIdx)?.go?.invoke(); return true }
                    code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> { close(); return true }
                    chUp -> { close(); zap(+1); return true }
                    chDown -> { close(); zap(-1); return true }
                    else -> return false
                }
                render()
            }
            S.RAIL -> {
                // the main side menu's own keys; OK picks a page (only that closes Live), Right goes back to the page
                if (menu.focused() == null) menu.focus()
                when {
                    ok -> { if (repeat == 0) menu.press(); return true }
                    menu.key(code) { if (railFromPlayback) { close() } else { s = S.GROUPS } } -> Unit
                    else -> return false
                }
                render()
            }
            S.RECENT -> {
                val list = downList()
                val btns = downButtons()
                when {
                    downRow == 0 && code == KeyEvent.KEYCODE_DPAD_LEFT -> downBtn = (downBtn - 1).coerceAtLeast(0)
                    downRow == 0 && code == KeyEvent.KEYCODE_DPAD_RIGHT -> downBtn = (downBtn + 1).coerceAtMost(btns.size - 1)
                    downRow == 0 && ok -> { if (repeat == 0) btns.getOrNull(downBtn)?.second?.invoke(); return true }
                    // Down from the buttons: to the cards, or straight to the player menu when there are none, as from the
                    // cards (Bikram, 2026-12-03: "a consistent affordance")
                    downRow == 0 && code == KeyEvent.KEYCODE_DPAD_DOWN -> { if (list.isNotEmpty()) downRow = 1 else { toMenu("button ${btns.getOrNull(downBtn)?.first}"); return true } }
                    downRow == 0 && code == KeyEvent.KEYCODE_DPAD_UP -> { close(); return true }
                    code == KeyEvent.KEYCODE_DPAD_LEFT -> recentIdx = (recentIdx - 1).coerceAtLeast(0)
                    code == KeyEvent.KEYCODE_DPAD_RIGHT -> recentIdx = (recentIdx + 1).coerceAtMost((list.size - 1).coerceAtLeast(0))
                    ok -> { list.getOrNull(recentIdx)?.let { tune(it) }; return true }
                    // Down again: the player menu (play, pause, back to live, audio, subtitles)
                    code == KeyEvent.KEYCODE_DPAD_DOWN -> { toMenu("card"); return true }
                    // Up from the cards: the row's buttons
                    code == KeyEvent.KEYCODE_DPAD_UP -> { downRow = 0; downBtn = downTab }
                    chUp -> { close(); zap(+1); return true }
                    chDown -> { close(); zap(-1); return true }
                    else -> return false
                }
                render()
            }
        }
        return true
    }

    private val DPAD = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)

    private fun openList() {
        val now = playing
        if (now != null && groupChannels().none { it.id == now.id }) group = now.group
        listIdx = groupChannels().indexOfFirst { it.id == now?.id }.coerceAtLeast(0)
        s = S.LIST
        render()
    }

    private fun openSources(c: Live.Channel, from: S) {
        srcChannel = c
        srcFrom = from
        srcIdx = if (c.id == playing?.id) copy else 0
        s = S.SOURCES
        render()
    }

    private fun openGuide() {
        val now = playing
        if (now != null && groupChannels().none { it.id == now.id }) group = now.group
        guideIdx = groupChannels().indexOfFirst { it.id == now?.id }.coerceAtLeast(0)
        s = S.GUIDE
        render()
    }

    /** A row of the right pane: [head] is the heading drawn above it; [go] null when it only shows something */
    private class Side(val name: String, val note: String, val state: String = "", val head: String? = null, val go: (() -> Unit)?)

    /**
     * The right pane (Right while watching; Bikram, 2026-12-03: "manage our playlist and guides ... turn on and turn
     * off the different playlists"): every playlist with its channels and on/off, adding one, the guide, and settings.
     */
    private fun sideItems(): List<Side> {
        val out = ArrayList<Side>()
        Live.playlists().forEachIndexed { i, (pl, n) ->
            val on = Live.isOn(pl)
            out += Side(pl, "$n channels", if (on) "ON" else "OFF", head = if (i == 0) "PLAYLISTS" else null) {
                Live.setOn(pl, !on)
                if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("playlist $pl ${!on}")
                if (group != FAV && group != Live.RECENT && Live.groups.none { it.name == group }) group = playing?.group ?: ""
                render()
            }
        }
        out += Side("+ Add playlist", "Paste an M3U address", head = if (out.isEmpty()) "PLAYLISTS" else null) { addPlaylist() }
        val at = Epg.updatedAt(act)
        out += Side("TV guide", (if (Epg.ready) "${Epg.channelCount} channels · " else "") + (if (at > 0) "Updated ${Epg.clock(at)}" else "Not loaded yet"), "Refresh", head = "GUIDE") {
            Epg.load(act, force = true) { if (s == S.SIDE) render() }
            host.flash("Refreshing the TV guide…")
        }
        val subs = Live.alwaysSubtitles
        out += Side("Always show subtitles", "On every channel", if (subs) "ON" else "OFF", head = "SETTINGS") {
            Live.alwaysSubtitles = !subs
            render()
        }
        return out
    }

    /** "+ Add playlist": an M3U address, pasted; it becomes its own playlist */
    private fun addPlaylist() {
        val input = android.widget.EditText(act).apply { hint = "https://…/playlist.m3u"; isSingleLine = true; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI }
        val box = FrameLayout(act).apply { setPadding(act.dp(20), act.dp(8), act.dp(20), 0); addView(input) }
        android.app.AlertDialog.Builder(act).setTitle("Add playlist").setMessage("The address of an M3U channel playlist (http or https).").setView(box)
            .setPositiveButton("Add") { _, _ ->
                val u = input.text.toString().trim().replace(Regex("""\s"""), "")
                if (!u.startsWith("http://") && !u.startsWith("https://")) { host.flash("That isn't an http or https address"); return@setPositiveButton }
                Live.addExtra(u)
                Live.load(act) { fresh -> host.flash(if (fresh) "Playlist added" else "Playlist saved; it will load when it can be reached"); if (s == S.SIDE) render() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** The Down row's cards: recent channels (the playing one left out) or favourites */
    private fun downList() = if (downTab == 1) Live.favorites() else Live.recent().filter { it.id != playing?.id }

    /** The Down row's buttons (Bikram, 2026-12-03: one row for the guide, favourites and recent; a way to clear them) */
    private fun downButtons(): List<Pair<String, () -> Unit>> = listOfNotNull(
        Live.RECENT to { downTab = 0; recentIdx = 0; downRow = 1; render() },
        "Favorites" to { downTab = 1; recentIdx = 0; downRow = 1; render() },
        "TV guide" to { openGuide() },
        ("Clear" to { clearRecent() }).takeIf { downTab == 0 },
    )

    /** Down from the Down row: the player menu (play, pause, back to live, audio, subtitles) */
    private fun toMenu(from: String) {
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("down row to player menu from $from")
        close(); host.showMenu()
    }

    private fun clearRecent() {
        android.app.AlertDialog.Builder(act).setTitle("Clear recent channels?")
            .setPositiveButton("Yes") { _, _ -> Live.clearRecent(); recentIdx = 0; downRow = 0; if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("recent cleared"); render() }
            .setNegativeButton("No", null).show()
    }

    private fun openRecent() { downTab = 0; recentIdx = 0; downRow = if (downList().isEmpty()) 0 else 1; downBtn = 0; s = S.RECENT; render() }

    private val autoHide = Runnable { if (s == S.BANNER || s == S.RECENT) close() }

    fun showBanner() { if (s == S.LIST || s == S.GROUPS) { render(); return }; s = S.BANNER; render() }

    /** Redraws the banner's LIVE / behind mark (the player calls it as the position moves) */
    fun refresh() { if (s == S.BANNER) render() }

    private fun render() {
        handler.removeCallbacks(autoHide)
        groupsBox.visibility = if (s == S.GROUPS) View.VISIBLE else View.GONE
        listBox.visibility = if (s == S.LIST || s == S.GROUPS) View.VISIBLE else View.GONE
        // the list slides right to make room for the groups, and back when they close
        val shift = if (s == S.GROUPS) groupsBox.layoutParams.width.toFloat() else 0f
        if (listBox.translationX != shift) {
            if (listBox.visibility == View.VISIBLE && s != S.NONE) listBox.animate().translationX(shift).setDuration(160).start()
            else { listBox.animate().cancel(); listBox.translationX = shift }
        }
        sideBox.visibility = if (s == S.SIDE || s == S.SOURCES) View.VISIBLE else View.GONE
        guideBox.visibility = if (s == S.GUIDE) View.VISIBLE else View.GONE
        // the Sources panel opened from the list keeps the list beside it
        if (s == S.SOURCES && srcFrom == S.LIST) { listBox.visibility = View.VISIBLE; drawList() }
        if (s != S.RAIL) menu.view.visibility = View.GONE
        banner.visibility = if (s == S.BANNER) View.VISIBLE else View.GONE
        recentBox.visibility = if (s == S.RECENT) View.VISIBLE else View.GONE
        when (s) {
            S.BANNER -> { drawBanner(); handler.postDelayed(autoHide, 5_000) }
            S.LIST, S.GROUPS -> { drawList(); if (s == S.GROUPS) drawGroups() }
            S.RECENT -> { drawRecent(); handler.postDelayed(autoHide, 8_000) }
            S.SIDE -> drawSide()
            S.SOURCES -> drawSources()
            S.GUIDE -> drawGuide()
            S.RAIL, S.NONE -> Unit
        }
    }

    private fun focusBg(v: View, focused: Boolean) { v.background = if (focused) round(Color.WHITE, 8, act) else null }

    private fun drawGroups() {
        groupsBox.removeAllViews()
        groupsPane.clear()
        val rows = paneRows()
        fun row(i: Int): View {
            val r = rows[i]
            val f = i == paneIdx
            val fg = if (f) Ui.BG else Ui.TEXT
            val v = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dp(if (r.kind == KEY_ROW && r.key != FAV && r.key != Live.RECENT) 22 else 10), act.dp(8), act.dp(10), act.dp(8)) }
            val text = when (r.kind) {
                GUIDE_ROW -> "▦  TV guide"
                HEAD_ROW -> (if (r.key == openPl) "▼  " else "▶  ") + r.text.uppercase()
                else -> if (r.key == FAV) "★  Favorites" else r.text
            }
            v.addView(act.label(text, if (r.kind == HEAD_ROW) 13f else 15f, if (r.kind == HEAD_ROW && !f) Ui.MUTED else fg, bold = true).apply { ellipsize = TextUtils.TruncateAt.END; maxLines = 1 },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (r.count >= 0 && !(r.kind == HEAD_ROW && r.key == openPl)) v.addView(act.label(r.count.toString(), 13f, if (f) Ui.BG else Ui.MUTED))
            focusBg(v, f)
            return v
        }
        for (i in rows.indices) groupsPane.add(row(i), focus = i == paneIdx)
        groupsBox.addView(groupsPane.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        groupsPane.show()
    }

    private fun drawList() {
        listBox.removeAllViews()
        val list = groupChannels()
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(act.dp(10), 0, act.dp(10), act.dp(12)) }
        head.addView(act.label(groupName(group), 17f, Ui.TEXT, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(act.label("${list.size} channels", 13f, Ui.MUTED))
        listBox.addView(head)
        if (list.isEmpty()) { listBox.addView(act.label("Nothing here yet", 15f, Ui.MUTED).apply { setPadding(act.dp(10), 0, 0, 0) }); return }
        listPane.clear()
        fun row(i: Int): View {
            val c = list[i]
            val f = s == S.LIST && i == listIdx
            val fg = if (f) Ui.BG else Ui.TEXT
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dp(10), act.dp(9), act.dp(10), act.dp(9)) }
            row.addView(act.label((i + 1).toString(), 14f, if (f) Ui.BG else Ui.MUTED).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(act.dp(30), LinearLayout.LayoutParams.WRAP_CONTENT))
            val mid = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dp(14), 0, act.dp(8), 0) }
            mid.addView(act.label(c.name + if (Live.isFavorite(c)) " ★" else "", 16f, fg, bold = true).apply { ellipsize = TextUtils.TruncateAt.END })
            // the programme on now, from the guide
            val (now, _) = Epg.nowNext(c.tvg)
            mid.addView(act.label(now?.title ?: if (Epg.ready) "No guide for this channel" else "", 13f, if (f) Ui.ON_WHITE_ACCENT else if (now != null) Ui.PEACH else Ui.MUTED).apply { setPadding(0, act.dp(3), 0, 0) })
            if (f && now != null) mid.addView(progress(now, true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, act.dp(3)).apply { topMargin = act.dp(6) })
            row.addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (c.id == playing?.id) row.addView(act.label("▶", 14f, Ui.ACCENT, bold = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = act.dp(8) })
            row.addView(count(c, f))
            focusBg(row, f)
            return row
        }
        val gap = act.dp(2)
        for (i in list.indices)
            listPane.add(row(i), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap }, focus = s == S.LIST && i == listIdx)
        listBox.addView(listPane.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        listPane.show()
    }

    /** The round badge with how many sources a channel has (red when none works) */
    private fun count(c: Live.Channel, focused: Boolean): TextView = act.label(c.copies.size.toString(), 12f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        minWidth = act.dp(26); minHeight = act.dp(26)
        setPadding(act.dp(7), 0, act.dp(7), 0)
        background = round(if (c.copies.isEmpty()) Ui.LIVE_RED else if (focused) Ui.BG else Ui.LIVE_CHIP, 13, act)
    }

    /** How far into its programme the channel is */
    private fun progress(p: Epg.Prog, focused: Boolean): View {
        val frac = ((System.currentTimeMillis() - p.start).toFloat() / (p.stop - p.start).coerceAtLeast(1)).coerceIn(0f, 1f)
        return LinearLayout(act).apply {
            background = round(if (focused) Ui.LIVE_BAR_ON else Ui.LIVE_BAR, 2, act)
            addView(View(act).apply { background = round(Ui.ACCENT, 2, act) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, frac))
            addView(View(act), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f - frac))
        }
    }

    private fun mark(): TextView {
        val behind = host.behindMs()
        val live = behind < 15_000
        val t = if (live) "LIVE" else "−" + (behind / 60_000).toString() + ":" + ((behind / 1000) % 60).toString().padStart(2, '0')
        return act.label(t, 12f, Color.WHITE, bold = true).apply {
            background = round(if (live) Ui.LIVE_RED else Ui.MENU_FOCUS, 4, act)
            setPadding(act.dp(8), act.dp(2), act.dp(8), act.dp(2))
        }
    }

    private fun drawBanner() {
        banner.removeAllViews()
        val c = playing ?: return
        val num = (Live.groups.firstOrNull { it.name == c.group }?.channels?.indexOfFirst { it.id == c.id } ?: -1) + 1
        banner.addView(act.label(if (num > 0) num.toString() else "", 34f, Ui.ACCENT, bold = true), LinearLayout.LayoutParams(act.dp(80), LinearLayout.LayoutParams.WRAP_CONTENT))
        val mid = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(act.label(c.name, 22f, Ui.TEXT, bold = true))
        top.addView(mark(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = act.dp(14) })
        mid.addView(top)
        val (now, next) = Epg.nowNext(c.tvg)
        if (now != null) mid.addView(act.label("Now · ${now.title} · ${Epg.clock(now.start)}–${Epg.clock(now.stop)}", 16f, Ui.PEACH, bold = true).apply { setPadding(0, act.dp(8), 0, 0) })
        if (next != null) mid.addView(act.label("Next · ${next.title} · ${Epg.clock(next.start)}", 14f, Ui.MUTED).apply { setPadding(0, act.dp(4), 0, 0) })
        val bits = listOfNotNull(c.group, c.copies.getOrNull(copy)?.res?.ifEmpty { null },
            if (c.copies.size > 1) "source ${copy + 1} of ${c.copies.size}" else null,
            if (c.down > 0) "${c.down} down, hidden" else null)
        mid.addView(act.label(bits.joinToString("  ·  "), 13f, Ui.MUTED).apply { setPadding(0, act.dp(6), 0, 0) })
        banner.addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val clock = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        banner.addView(act.label(clock, 20f, Ui.TEXT, bold = true))
    }

    private fun drawSide() {
        sideBox.removeAllViews()
        sidePane.clear()
        sideItems().forEachIndexed { i, it ->
            it.head?.let { h -> sidePane.add(act.label(h, 12f, Ui.MUTED, bold = true).apply { setPadding(act.dp(12), act.dp(if (i == 0) 0 else 14), 0, act.dp(8)) }) }
            val f = i == sideIdx
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dp(12), act.dp(8), act.dp(12), act.dp(8)) }
            val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            words.addView(act.label(it.name, 16f, if (f) Ui.BG else Ui.TEXT, bold = true).apply { ellipsize = TextUtils.TruncateAt.END; maxLines = 1 })
            words.addView(act.label(it.note, 12f, if (f) Ui.NOTE_ON_WHITE else Ui.MUTED))
            row.addView(words, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (it.state.isNotEmpty()) row.addView(act.label(it.state, 12f, if (f) Ui.BG else if (it.state == "ON") Ui.ACCENT else Ui.MUTED, bold = true))
            focusBg(row, f)
            sidePane.add(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = act.dp(2) }, focus = f)
        }
        sideBox.addView(sidePane.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        sidePane.show()
    }

    /** A source's line in the Sources panel: Source 2 · 1080p · English · 2.4×, or "checking…" until its check is done */
    private fun sourceLine(c: Live.Channel, i: Int): String {
        val u = c.copies[i].url
        val head = "Source ${i + 1}"
        if (c.id == playing?.id && i == copy) {
            val now = host.now()
            val h = now.height ?: c.copies[i].height
            return listOf(head, if (h > 0) "${h}p" else "", LiveProbe.langName(lang(now.lang)), now.delivery?.let { "%.1f×".format(java.util.Locale.US, it) } ?: "").filter { it.isNotEmpty() }.joinToString(" · ")
        }
        val r = (if (c.id == playing?.id) checks[i] else null) ?: LiveProbe.known(u)
        return when {
            r == null && LiveProbe.refuses(u) -> "$head · not checked (host allows one stream)"
            r == null -> "$head · checking…"
            r.error != null -> "$head · no answer"
            else -> listOf(head, r.res, LiveProbe.langName(r.lang), r.delivery?.let { "%.1f×".format(java.util.Locale.US, it) } ?: "").filter { it.isNotEmpty() }.joinToString(" · ")
        }
    }

    private fun lang(l: String?) = l?.takeUnless { it.isEmpty() || it == "und" }

    /** A new channel or source: its checks start over (results already known are kept by LiveProbe) */
    private fun newSource() {
        tuneGen++
        checks.clear()
        decided = false
        LiveProbe.cancel("new source")
        if (offerIdx >= 0) hideOffer("closed for a new source")
    }

    /**
     * Every second: after 20 s without a stall, the next unchecked source is checked (one at a time); a stall stops a
     * running check. When all are done, a clearly better one is offered once.
     */
    private val probeTick: Runnable = object : Runnable {
        override fun run() {
            handler.postDelayed(this, 1_000)
            val c = playing ?: return
            if (c.copies.size < 2) return
            val smooth = host.smoothMs()
            if (LiveProbe.busy) { if (smooth == 0L) LiveProbe.cancel("stall"); return }
            if (smooth < 20_000) return
            val next = c.copies.indices.firstOrNull { it != copy && it !in checks && LiveProbe.known(c.copies[it].url) == null && !LiveProbe.refuses(c.copies[it].url) }
            if (next == null) { if (!decided) { decided = true; offer(c) }; return }
            val gen = tuneGen
            val label = "source ${next + 1} of ${c.copies.size}"
            if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("probe $label starts after ${smooth / 1000} s smooth")
            LiveProbe.start(c.copies[next].url, label) { r ->
                if (gen != tuneGen) return@start
                checks[next] = r
                if (s == S.SOURCES) render()
            }
        }
    }

    /**
     * Offers a source only when it is clearly better (Bikram, 2026-12-06: "better connection quality, better resolution,
     * then we ask"; "there's also language"): a bigger picture delivered at 1.5× real time or more, or, at the same
     * picture, the sound in the app's audio language when the playing one isn't.
     */
    private fun offer(c: Live.Channel) {
        val now = host.now()
        val nowH = now.height ?: c.copies.getOrNull(copy)?.height ?: 0
        val nowLang = lang(now.lang)
        val pref = Prefs.audioLanguage
        val prefOk = pref != null && LiveProbe.sameLang(nowLang, pref)
        val good = c.copies.indices.filter { it != copy }.mapNotNull { i ->
            (checks[i] ?: LiveProbe.known(c.copies[i].url))?.takeIf { it.error == null && (it.delivery ?: 0f) >= 1.5f }?.let { i to it }
        }
        // a bigger picture, unless it would take away the sound in the app's language
        val bigger = good.filter { (_, r) -> r.height > nowH && !(prefOk && lang(r.lang) != null && !LiveProbe.sameLang(r.lang, pref)) }
            .maxWithOrNull(compareBy<Pair<Int, LiveProbe.Result>>({ it.second.height }, { if (LiveProbe.sameLang(it.second.lang, pref)) 1 else 0 }, { it.second.delivery ?: 0f }))
        val speech = if (bigger == null && pref != null && !prefOk) good.filter { (_, r) -> r.height >= nowH && LiveProbe.sameLang(r.lang, pref) }.maxByOrNull { it.second.delivery ?: 0f } else null
        val nowText = listOf(if (nowH > 0) "${nowH}p" else "?", LiveProbe.langName(nowLang).ifEmpty { "?" }, now.delivery?.let { "%.1f×".format(java.util.Locale.US, it) } ?: "?").joinToString(" · ")
        val pick = bigger ?: speech
        if (pick == null) {
            if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("probe none better (now $nowText, ${good.size} of ${c.copies.size - 1} others at 1.5× or more)")
            return
        }
        val (i, r) = pick
        val title = listOf("Source ${i + 1}", r.res, LiveProbe.langName(r.lang)).filter { it.isNotEmpty() }.joinToString(" · ")
        val why = if (pick === bigger) "bigger picture (${r.res} vs ${if (nowH > 0) "${nowH}p" else "?"}), ${"%.1f×".format(java.util.Locale.US, r.delivery ?: 0f)} real time"
            else "${LiveProbe.langName(r.lang)} sound, ${"%.1f×".format(java.util.Locale.US, r.delivery ?: 0f)} real time"
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("probe offer source ${i + 1}: $title · ${"%.1f×".format(java.util.Locale.US, r.delivery ?: 0f)} (now source ${copy + 1}: $nowText)")
        offerIdx = i
        offerBox.removeAllViews()
        offerBox.addView(act.label("Better source found", 18f, Ui.TEXT, bold = true))
        offerBox.addView(act.label(title, 16f, Ui.PEACH, bold = true).apply { setPadding(0, act.dp(8), 0, 0) })
        offerBox.addView(act.label(why, 13f, Ui.MUTED, lines = 2).apply { setPadding(0, act.dp(4), 0, 0) })
        val keys = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, act.dp(14), 0, 0) }
        keys.addView(act.label("OK  Switch", 14f, Ui.BG, bold = true).apply { background = round(Color.WHITE, 6, act); setPadding(act.dp(12), act.dp(6), act.dp(12), act.dp(6)) })
        keys.addView(act.label("Back  Stay", 14f, Ui.MUTED).apply { setPadding(act.dp(18), 0, 0, 0) })
        offerBox.addView(keys)
        offerBox.visibility = View.VISIBLE
        handler.removeCallbacks(offerGone)
        handler.postDelayed(offerGone, 10_000)
    }

    private val offerGone = Runnable { hideOffer("expired, stays on source ${copy + 1}") }

    private fun hideOffer(why: String) {
        if (offerIdx < 0) return
        offerIdx = -1
        handler.removeCallbacks(offerGone)
        offerBox.visibility = View.GONE
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("probe offer $why")
    }

    private fun acceptOffer() {
        val c = playing ?: return
        val i = offerIdx
        hideOffer("taken, switching to source ${i + 1}")
        if (i in c.copies.indices) tune(c, i)
    }

    /** Live is closing: no more checks */
    fun release() {
        handler.removeCallbacks(probeTick)
        handler.removeCallbacks(offerGone)
        LiveProbe.cancel("left live")
    }

    private fun drawSources() {
        sideBox.removeAllViews()
        val c = srcChannel ?: return
        sideBox.addView(act.label("SOURCES · ${c.name.uppercase()}", 12f, Ui.MUTED, bold = true).apply { setPadding(act.dp(12), 0, 0, act.dp(12)) })
        srcPane.clear()
        val lines = c.copies.indices.map { sourceLine(c, it) }
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("sources panel | " + lines.joinToString(" | "))
        for (i in c.copies.indices) {
            val f = i == srcIdx
            val on = c.id == playing?.id && i == copy
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dp(12), act.dp(10), act.dp(12), act.dp(10)) }
            val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            words.addView(act.label(lines[i], 17f, if (f) Ui.BG else Ui.TEXT, bold = true).apply { ellipsize = TextUtils.TruncateAt.END; maxLines = 1 })
            words.addView(act.label(if (on) "Playing now" else if (i == 0) "Best picture" else "Backup", 12f, if (f) Ui.NOTE_ON_WHITE else Ui.MUTED))
            row.addView(words, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (on) row.addView(act.label("▶", 14f, Ui.ACCENT, bold = true))
            focusBg(row, f)
            srcPane.add(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = act.dp(4) }, focus = f)
        }
        sideBox.addView(srcPane.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        srcPane.show()
        sideBox.addView(act.label("OK switches. A failed source moves to the next one by itself.", 12f, Ui.MUTED, lines = 3).apply { setPadding(act.dp(12), act.dp(14), act.dp(8), 0) })
    }

    /** The TV guide: the group's channels and the next 2 hours, see-through over the channel */
    private fun drawGuide() {
        guideBox.removeAllViews()
        val list = groupChannels()
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, act.dp(12)) }
        head.addView(act.label("TV guide · ${groupName(group)}", 20f, Ui.TEXT, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(act.label(Epg.clock(System.currentTimeMillis()), 16f, Ui.MUTED))
        guideBox.addView(head)
        val nameW = act.dp(200)
        val t0 = System.currentTimeMillis() / (30 * 60_000L) * (30 * 60_000L)
        val span = 2 * 60 * 60_000L
        val times = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(nameW, 0, 0, act.dp(6)) }
        for (k in 0 until 4) times.addView(act.label(Epg.clock(t0 + k * 30 * 60_000L), 12f, Ui.MUTED), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        guideBox.addView(times)
        if (!Epg.ready) { guideBox.addView(act.label("Loading the guide…", 15f, Ui.MUTED)); return }
        guidePane.clear()
        val nowT = System.currentTimeMillis()
        for (i in list.indices) {
            val c = list[i]
            val f = i == guideIdx
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(act.label((if (c.id == playing?.id) "▶ " else "") + c.name, 14f, if (f) Ui.BG else Ui.TEXT, bold = true).apply {
                setPadding(act.dp(10), act.dp(9), act.dp(10), act.dp(9))
                background = round(if (f) Color.WHITE else Ui.CHIP, 6, act)
            }, LinearLayout.LayoutParams(nameW - act.dp(6), LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = act.dp(6) })
            val cells = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            val progs = Epg.around(c.tvg, t0, t0 + span)
            if (progs.isEmpty()) cells.addView(act.label("No guide for this channel", 13f, Ui.MUTED).apply { setPadding(act.dp(10), act.dp(9), act.dp(10), act.dp(9)); background = round(Ui.GUIDE_EMPTY, 6, act) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            var at = t0
            for (p in progs) {
                val a = maxOf(p.start, t0); val b = minOf(p.stop, t0 + span)
                if (a > at) cells.addView(View(act), LinearLayout.LayoutParams(0, 1, (a - at).toFloat()))
                val on = p.start <= nowT && nowT < p.stop
                cells.addView(act.label(p.title, 13f, if (f && on) Ui.BG else if (on) Ui.PEACH else Ui.TEXT, bold = on).apply {
                    setPadding(act.dp(10), act.dp(9), act.dp(10), act.dp(9))
                    background = round(if (f && on) Color.WHITE else if (on) Ui.BUTTON_MAIN else Ui.TAG, 6, act)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, (b - a).toFloat()).apply { marginEnd = act.dp(3) })
                at = b
            }
            if (progs.isNotEmpty() && at < t0 + span) cells.addView(View(act), LinearLayout.LayoutParams(0, 1, (t0 + span - at).toFloat()))
            row.addView(cells, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            guidePane.add(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = act.dp(4) }, focus = f)
        }
        guideBox.addView(guidePane.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        guidePane.show()
        guideBox.addView(act.label("OK tunes · Back closes", 12f, Ui.MUTED).apply { setPadding(0, act.dp(10), 0, 0) })
    }

    private fun drawRecent() {
        recentBox.removeAllViews()
        val list = downList()
        recentIdx = recentIdx.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        val btns = downButtons()
        downBtn = downBtn.coerceIn(0, btns.size - 1)
        val top = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, act.dp(10)) }
        btns.forEachIndexed { i, (name, _) ->
            val f = downRow == 0 && i == downBtn
            val picked = (i == 0 && downTab == 0) || (i == 1 && downTab == 1)
            top.addView(act.label(name, 14f, if (f) Ui.BG else if (picked) Ui.TEXT else Ui.MUTED, bold = true).apply {
                setPadding(act.dp(14), act.dp(6), act.dp(14), act.dp(6))
                background = round(if (f) Color.WHITE else if (picked) Ui.BUTTON_MAIN else Ui.BUTTON, 16, act)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = act.dp(8) })
        }
        top.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        if (list.isNotEmpty()) top.addView(act.label("${recentIdx + 1} / ${list.size}", 13f, Ui.MUTED))
        recentBox.addView(top)
        downPane.clear()
        if (list.isEmpty()) recentBox.addView(act.label(if (downTab == 1) "Hold OK on a channel to add it to Favorites" else "Channels you watch show here", 15f, Ui.MUTED))
        // narrower cards; the strip scrolls so the card the remote is on is always whole on screen (Bikram, 2026-12-03)
        val cardW = act.dp(140); val gap = act.dp(10)
        for (i in list.indices) {
            val c = list[i]
            val f = downRow == 1 && i == recentIdx
            val tile = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dp(10), act.dp(10), act.dp(10), act.dp(10)) }
            tile.addView(ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_CENTER; if (c.logo.isNotEmpty()) load(c.logo) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, act.dp(44)))
            tile.addView(act.label(c.name + if (Live.isFavorite(c)) " ★" else "", 14f, if (f) Ui.BG else Ui.TEXT, bold = true).apply { ellipsize = TextUtils.TruncateAt.END; maxLines = 1; setPadding(0, act.dp(6), 0, 0) })
            tile.addView(act.label(Live.Group(c.group, emptyList()).label, 12f, if (f) Ui.NOTE_ON_WHITE else Ui.MUTED).apply { ellipsize = TextUtils.TruncateAt.END; maxLines = 1 })
            tile.background = round(if (f) Color.WHITE else Ui.BUTTON, 8, act)
            downPane.add(tile, LinearLayout.LayoutParams(cardW, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = gap }, focus = f)
        }
        if (list.isNotEmpty()) { recentBox.addView(downPane.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)); downPane.show() }
        // the row's own keys where the remote is (Bikram, 2026-12-03: the player's keys belong to OK, not this row)
        val keys = if (downRow == 1 && list.isNotEmpty()) listOf("OK" to "Tune", "Hold OK" to "Favorite", "▲" to "Buttons", "▼" to "Player", "BACK" to "Close")
            else listOf("OK" to "Open", "▼" to if (list.isNotEmpty()) "Channels" else "Player", "▲" to "Close")
        recentBox.addView(act.keyHints(*keys.toTypedArray()).apply { setPadding(0, act.dp(12), 0, 0) })
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("down row hint " + keys.joinToString(" · ") { "${it.first} ${it.second}" })
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("down row tab $downTab cards ${list.size} at $recentIdx")
    }

    private companion object {
        const val FAV = "\u0000fav"
        const val GUIDE_ROW = 0
        const val KEY_ROW = 1
        const val HEAD_ROW = 2
    }
}
