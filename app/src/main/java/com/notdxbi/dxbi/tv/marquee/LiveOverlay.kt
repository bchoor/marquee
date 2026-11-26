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

/**
 * Live TV's own layers over the full-screen channel, worked with TiviMate's keys:
 * OK = info banner, Left = channel list (Left again = groups), Up = previous channel,
 * Down = recent channels (Down again = the player menu), Right = the side panel, Channel +/- = next/previous.
 * Everything is see-through: the channel keeps playing full screen behind it.
 */
class LiveOverlay(private val act: Activity, parent: FrameLayout, private val host: Host) {
    interface Host {
        fun play(url: String, title: String)
        /** How far behind live, in ms (0 when live) */
        fun behindMs(): Long
        fun showMenu()
        fun leave()
        /** A Marquee page picked from the side menu, opened over the playing channel */
        fun browse(key: String) { Live.goTo = key; leave() }
        fun flash(text: String)
    }

    private enum class S { NONE, BANNER, LIST, GROUPS, RECENT, SIDE, RAIL }
    private var s = S.NONE
    private val handler = Handler(Looper.getMainLooper())
    private val eaten = HashSet<Int>()

    var playing: Live.Channel? = null; private set
    private var copy = 0
    private var previous: Live.Channel? = null
    private var group = 0
    private var listIdx = 0
    private var groupIdx = 0
    private var recentIdx = 0
    private var sideIdx = 0
    private var railIdx = 0

    private val SEE = 0xB30B1026.toInt()
    private val SEE_2 = 0x990B1026.toInt()

    private val root = FrameLayout(act).apply { isClickable = false; isFocusable = false }
    private val groupsBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SEE); setPadding(act.dp(14), act.dp(28), act.dp(14), act.dp(20)); visibility = View.GONE }
    private val listBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SEE_2); setPadding(act.dp(12), act.dp(24), act.dp(12), act.dp(20)); visibility = View.GONE }
    private val banner = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = round(0xCC0B1026.toInt(), 14, act); setPadding(act.dp(28), act.dp(20), act.dp(28), act.dp(20)); visibility = View.GONE }
    private val sideBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SEE); setPadding(act.dp(18), act.dp(28), act.dp(18), act.dp(20)); visibility = View.GONE }
    private val railBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0xE60B1026.toInt()); setPadding(act.dp(14), act.dp(24), act.dp(14), act.dp(24)); visibility = View.GONE }
    private val recentBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(act.dp(48), act.dp(60), act.dp(48), act.dp(28)) }

    init {
        val w = act.resources.displayMetrics.widthPixels
        root.addView(groupsBox, FrameLayout.LayoutParams((w * 0.2).toInt(), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        root.addView(listBox, FrameLayout.LayoutParams((w * 0.36).toInt(), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        root.addView(railBox, FrameLayout.LayoutParams(act.dp(240), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        root.addView(sideBox, FrameLayout.LayoutParams((w * 0.26).toInt(), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))
        root.addView(banner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(act.dp(40), 0, act.dp(40), act.dp(32)) })
        recentBox.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x000B1026, 0xE60B1026.toInt()))
        root.addView(recentBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        parent.addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    /** Loads the playlist and starts the last channel watched */
    fun start() {
        val first = Live.channels.isEmpty()
        Live.load(act) { fresh ->
            if (playing == null) startFirst()
            else if (!fresh && Live.channels.isEmpty()) host.flash("Couldn't load the live playlist")
        }
        if (!first || Live.channels.isNotEmpty()) startFirst()
    }

    private fun startFirst() {
        if (playing != null || Live.groups.isEmpty()) return
        val c = Live.byId(Live.lastId)?.takeIf { it.copies.isNotEmpty() } ?: Live.groups.first().channels.first()
        group = Live.groups.indexOfFirst { it.name == c.group }.coerceAtLeast(0)
        tune(c)
    }

    fun tune(c: Live.Channel) {
        if (playing?.id != c.id) previous = playing
        playing = c
        copy = 0
        Live.watched(c)
        c.best?.let { host.play(it.url, c.name) }
        showBanner()
    }

    /** The playing copy failed: the next copy takes over (true), or there is none left (false) */
    fun failed(): Boolean {
        val c = playing ?: return false
        if (copy + 1 >= c.copies.size) { host.flash("${c.name}: no working copy right now"); return false }
        copy++
        host.flash("${c.name}: trying copy ${copy + 1} of ${c.copies.size}")
        host.play(c.copies[copy].url, c.name)
        return true
    }

    private fun groupChannels(): List<Live.Channel> = groupAt(group)
    private fun groupAt(i: Int): List<Live.Channel> = if (i >= Live.groups.size) Live.recent() else Live.groups[i].channels
    private fun groupName(i: Int) = if (i >= Live.groups.size) Live.RECENT else Live.groups[i].name
    private val groupCount get() = Live.groups.size + 1

    private fun zap(d: Int) {
        val now = playing ?: return
        var list = groupChannels()
        if (list.none { it.id == now.id }) list = Live.groups.firstOrNull { g -> g.channels.any { it.id == now.id } }?.channels ?: return
        val i = list.indexOfFirst { it.id == now.id }
        tune(list[(i + d + list.size) % list.size])
    }

    /** Back: closes what's open (true), or nothing was open (false) */
    fun back(): Boolean = when (s) {
        S.NONE -> false
        S.GROUPS -> { s = S.LIST; render(); true }
        S.RAIL -> { s = S.GROUPS; render(); true }
        else -> { close(); true }
    }

    fun close() { s = S.NONE; render() }

    /** The remote while the player menu is down. True when the key was Live's */
    fun key(e: KeyEvent): Boolean {
        val code = e.keyCode
        if (e.action == KeyEvent.ACTION_UP) return eaten.remove(code)
        if (e.action != KeyEvent.ACTION_DOWN) return false
        val took = handle(code, e.repeatCount)
        if (took) eaten.add(code)
        return took
    }

    private fun handle(code: Int, repeat: Int): Boolean {
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
        val chUp = code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_PAGE_UP
        val chDown = code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN
        when (s) {
            S.NONE, S.BANNER -> when {
                ok -> { if (repeat == 0) { if (s == S.BANNER) close() else showBanner() } }
                code == KeyEvent.KEYCODE_DPAD_LEFT -> openList()
                code == KeyEvent.KEYCODE_DPAD_RIGHT -> { if (repeat == 0) { sideIdx = 0; s = S.SIDE; render() } }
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
                    code == KeyEvent.KEYCODE_DPAD_LEFT -> { groupIdx = group; s = S.GROUPS }
                    code == KeyEvent.KEYCODE_DPAD_RIGHT -> { close(); return true }
                    else -> return ok || code in DPAD
                }
                render()
            }
            S.GROUPS -> {
                when {
                    code == KeyEvent.KEYCODE_DPAD_UP -> { groupIdx = (groupIdx - 1 + groupCount) % groupCount; group = groupIdx; listIdx = 0 }
                    code == KeyEvent.KEYCODE_DPAD_DOWN -> { groupIdx = (groupIdx + 1) % groupCount; group = groupIdx; listIdx = 0 }
                    code == KeyEvent.KEYCODE_DPAD_RIGHT || ok -> { group = groupIdx; listIdx = groupChannels().indexOfFirst { it.id == playing?.id }.coerceAtLeast(0); s = S.LIST }
                    // Left from the groups: Marquee's side menu, over the channel that keeps playing
                    code == KeyEvent.KEYCODE_DPAD_LEFT -> { railIdx = railItems().indexOfFirst { it.first == "home" }.coerceAtLeast(0); s = S.RAIL }
                    else -> return ok || code in DPAD
                }
                render()
            }
            S.SIDE -> {
                val items = sideItems()
                when {
                    code == KeyEvent.KEYCODE_DPAD_UP -> sideIdx = (sideIdx - 1 + items.size) % items.size
                    code == KeyEvent.KEYCODE_DPAD_DOWN -> sideIdx = (sideIdx + 1) % items.size
                    ok -> { if (repeat == 0) items[sideIdx].go(); return true }
                    code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> { close(); return true }
                    chUp -> { close(); zap(+1); return true }
                    chDown -> { close(); zap(-1); return true }
                    else -> return false
                }
                render()
            }
            S.RAIL -> {
                val items = railItems()
                when {
                    code == KeyEvent.KEYCODE_DPAD_UP -> railIdx = (railIdx - 1).coerceAtLeast(0)
                    code == KeyEvent.KEYCODE_DPAD_DOWN -> railIdx = (railIdx + 1).coerceAtMost(items.size - 1)
                    // only picking a page closes Live
                    ok -> { if (repeat == 0) { close(); host.browse(items[railIdx].first) }; return true }
                    code == KeyEvent.KEYCODE_DPAD_RIGHT -> { s = S.GROUPS }
                    code == KeyEvent.KEYCODE_DPAD_LEFT -> Unit
                    else -> return false
                }
                render()
            }
            S.RECENT -> {
                val list = recentList()
                when {
                    code == KeyEvent.KEYCODE_DPAD_LEFT -> recentIdx = (recentIdx - 1).coerceAtLeast(0)
                    code == KeyEvent.KEYCODE_DPAD_RIGHT -> recentIdx = (recentIdx + 1).coerceAtMost((list.size - 1).coerceAtLeast(0))
                    ok -> { list.getOrNull(recentIdx)?.let { tune(it) }; return true }
                    // Down again: the player menu (play, pause, back to live, audio, subtitles)
                    code == KeyEvent.KEYCODE_DPAD_DOWN -> { close(); host.showMenu(); return true }
                    code == KeyEvent.KEYCODE_DPAD_UP -> { close(); return true }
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
        if (now != null && groupChannels().none { it.id == now.id }) group = Live.groups.indexOfFirst { it.name == now.group }.coerceAtLeast(0)
        listIdx = groupChannels().indexOfFirst { it.id == now?.id }.coerceAtLeast(0)
        s = S.LIST
        render()
    }

    private class Side(val name: String, val note: String, val enabled: Boolean = true, val go: () -> Unit)

    /** The side panel (Right while watching): where to go from the channel */
    private fun sideItems() = listOf(
        Side("Channels", groupName(group)) { openList() },
        Side("Groups", "${groupCount} groups") { openList(); groupIdx = group; s = S.GROUPS; render() },
        Side("TV guide", "Coming with the programme guide", enabled = false) { },
        Side("Recent channels", "${recentList().size} channels") { openRecent() },
        Side("Player menu", "Pause, back to live, audio, subtitles") { close(); host.showMenu() },
        Side("Leave Live TV", "Back to Marquee") { close(); host.leave() },
    )

    /** Marquee's side menu, the pages shown on Home (Live TV itself left out) */
    private fun railItems(): List<Triple<String, Int, String>> = listOfNotNull(
        Triple("search", R.drawable.ic_mq_search, "Search"),
        Triple("discover", R.drawable.ic_mq_discover, "Discover"),
        Triple("home", R.drawable.ic_mq_home, "Home"),
        Triple("shows", R.drawable.ic_mq_tv, "Shows").takeIf { Prefs.showShows },
        Triple("movies", R.drawable.ic_mq_movie, "Movies").takeIf { Prefs.showMovies },
        Triple("collections", R.drawable.ic_mq_collections, "Collections").takeIf { Prefs.showMovies },
        Triple("mylist", R.drawable.ic_mq_add, "My List").takeIf { Prefs.showLibrary },
        Triple("settings", R.drawable.ic_mq_settings, "Settings"),
    )

    private fun recentList() = Live.recent().filter { it.id != playing?.id }.take(8)

    private fun openRecent() { recentIdx = 0; s = S.RECENT; render() }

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
        sideBox.visibility = if (s == S.SIDE) View.VISIBLE else View.GONE
        railBox.visibility = if (s == S.RAIL) View.VISIBLE else View.GONE
        banner.visibility = if (s == S.BANNER) View.VISIBLE else View.GONE
        recentBox.visibility = if (s == S.RECENT) View.VISIBLE else View.GONE
        when (s) {
            S.BANNER -> { drawBanner(); handler.postDelayed(autoHide, 5_000) }
            S.LIST, S.GROUPS -> { drawList(); if (s == S.GROUPS) drawGroups() }
            S.RECENT -> { drawRecent(); handler.postDelayed(autoHide, 8_000) }
            S.SIDE -> drawSide()
            S.RAIL -> drawRail()
            S.NONE -> Unit
        }
    }

    private fun focusBg(v: View, focused: Boolean) { v.background = if (focused) round(Color.WHITE, 8, act) else null }

    private fun drawGroups() {
        groupsBox.removeAllViews()
        groupsBox.addView(act.label("GROUPS", 12f, Ui.MUTED, bold = true).apply { setPadding(act.dp(10), 0, 0, act.dp(10)) })
        for (i in 0 until groupCount) {
            val f = i == groupIdx
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(act.dp(10), act.dp(8), act.dp(10), act.dp(8)) }
            row.addView(act.label(groupName(i), 15f, if (f) Ui.BG else Ui.TEXT, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(act.label(groupAt(i).size.toString(), 13f, if (f) Ui.BG else Ui.MUTED))
            focusBg(row, f)
            groupsBox.addView(row)
        }
    }

    private fun drawList() {
        listBox.removeAllViews()
        val list = groupChannels()
        val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(act.dp(10), 0, act.dp(10), act.dp(12)) }
        head.addView(act.label(groupName(group), 17f, Ui.TEXT, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(act.label("${list.size} channels", 13f, Ui.MUTED))
        listBox.addView(head)
        if (list.isEmpty()) { listBox.addView(act.label("Nothing here yet", 15f, Ui.MUTED).apply { setPadding(act.dp(10), 0, 0, 0) }); return }
        val vis = 9
        val start = (listIdx - 4).coerceIn(0, (list.size - vis).coerceAtLeast(0))
        for (i in start until minOf(list.size, start + vis)) {
            val c = list[i]
            val f = s == S.LIST && i == listIdx
            val fg = if (f) Ui.BG else Ui.TEXT
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dp(10), act.dp(9), act.dp(10), act.dp(9)) }
            row.addView(act.label((i + 1).toString(), 14f, if (f) Ui.BG else Ui.MUTED).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(act.dp(30), LinearLayout.LayoutParams.WRAP_CONTENT))
            val mid = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dp(14), 0, act.dp(8), 0) }
            mid.addView(act.label(c.name, 16f, fg, bold = true).apply { ellipsize = TextUtils.TruncateAt.END })
            mid.addView(act.label(listOf(c.best?.res.orEmpty(), if (c.copies.size > 1) "${c.copies.size} copies" else "").filter { it.isNotEmpty() }.joinToString(" · "), 12f, if (f) 0xFF41475E.toInt() else Ui.MUTED))
            row.addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (c.id == playing?.id) row.addView(act.label("▶", 14f, Ui.ACCENT, bold = true))
            focusBg(row, f)
            listBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = act.dp(2) })
        }
    }

    private fun mark(): TextView {
        val behind = host.behindMs()
        val live = behind < 15_000
        val t = if (live) "LIVE" else "−" + (behind / 60_000).toString() + ":" + ((behind / 1000) % 60).toString().padStart(2, '0')
        return act.label(t, 12f, Color.WHITE, bold = true).apply {
            background = round(if (live) 0xFFE5484D.toInt() else 0x33FFFFFF, 4, act)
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
        val bits = listOfNotNull(c.group, c.copies.getOrNull(copy)?.res?.ifEmpty { null },
            if (c.copies.size > 1) "copy ${copy + 1} of ${c.copies.size}" else null,
            if (c.down > 0) "${c.down} down, hidden" else null)
        mid.addView(act.label(bits.joinToString("  ·  "), 14f, Ui.MUTED).apply { setPadding(0, act.dp(6), 0, 0) })
        banner.addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val clock = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
        banner.addView(act.label(clock, 20f, Ui.TEXT, bold = true))
    }

    private fun drawRail() {
        railBox.removeAllViews()
        railItems().forEachIndexed { i, (_, icon, name) ->
            val f = i == railIdx
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dp(12), act.dp(10), act.dp(12), act.dp(10)) }
            row.addView(ImageView(act).apply { setImageResource(icon); if (f) setColorFilter(Ui.BG) }, LinearLayout.LayoutParams(act.dp(24), act.dp(24)))
            row.addView(act.label(name, 17f, if (f) Ui.BG else Ui.TEXT, bold = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = act.dp(18) })
            focusBg(row, f)
            railBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = act.dp(4); bottomMargin = act.dp(4) })
        }
    }

    private fun drawSide() {
        sideBox.removeAllViews()
        sideBox.addView(act.label("LIVE TV", 12f, Ui.MUTED, bold = true).apply { setPadding(act.dp(12), 0, 0, act.dp(12)) })
        sideItems().forEachIndexed { i, it ->
            val f = i == sideIdx
            val row = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dp(12), act.dp(10), act.dp(12), act.dp(10)) }
            row.addView(act.label(it.name, 17f, if (f) Ui.BG else if (it.enabled) Ui.TEXT else Ui.MUTED, bold = true))
            row.addView(act.label(it.note, 12f, if (f) 0xFF41475E.toInt() else Ui.MUTED))
            focusBg(row, f)
            sideBox.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = act.dp(4) })
        }
    }

    private fun drawRecent() {
        recentBox.removeAllViews()
        val list = recentList()
        recentBox.addView(act.label("RECENT CHANNELS", 12f, Ui.MUTED, bold = true).apply { setPadding(0, 0, 0, act.dp(10)) })
        val strip = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        if (list.isEmpty()) strip.addView(act.label("Channels you watch show here", 15f, Ui.MUTED))
        list.forEachIndexed { i, c ->
            val f = i == recentIdx
            val tile = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dp(16), act.dp(12), act.dp(16), act.dp(12)) }
            tile.addView(act.label(c.name, 15f, if (f) Ui.BG else Ui.TEXT, bold = true))
            tile.addView(act.label(c.group, 12f, if (f) 0xFF41475E.toInt() else Ui.MUTED))
            tile.background = round(if (f) Color.WHITE else 0x26FFFFFF, 8, act)
            strip.addView(tile, LinearLayout.LayoutParams(act.dp(190), LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = act.dp(10) })
        }
        recentBox.addView(strip)
        recentBox.addView(act.label("▼ Menu: pause, back to live, audio, subtitles", 13f, Ui.MUTED).apply { setPadding(0, act.dp(12), 0, 0) })
    }
}
