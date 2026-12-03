package com.notdxbi.dxbi.tv.marquee

import com.notdxbi.dxbi.tv.BuildConfig
import android.content.Context
import android.content.Intent
import com.notdxbi.dxbi.tv.PlayerActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Live TV: the free live channel playlist only (never the paid one, never movies or shows).
 * Copies of one channel (same tvg-id) become one row; the best working copy plays, and the next
 * copy takes over when one fails. Copies the playlist marks [DOWN] are hidden.
 */
object Live {
    /** The channel playlist: one pasted in Settings, else the build's own (none in the Play build) */
    val playlist: String get() = Prefs.text("live_playlist").ifEmpty { BuildConfig.LIVE_PLAYLIST }
    const val RECENT = "Recent"
    /** A channel shown as a card (Home's Live TV row): its id is the channel's, its poster the channel's logo */
    const val TYPE = "live"

    /** The playlist our own groups (US News, World News…) belong to: Bikram's words, "our playlist" */
    const val OURS = "Our playlist"

    class Copy(val url: String, val res: String, val height: Int)
    class Channel(val id: String, val name: String, val group: String, val copies: List<Copy>, val down: Int, val logo: String = "") {
        val best get() = copies.firstOrNull()
        /** The guide's channel id (tvg-id) */
        val tvg get() = id.substringAfter('|')
        val playlist get() = playlistOf(group)
    }
    /** [name] is the playlist's group-title ("Pluto TV / Reality"); [label] what the groups panel shows ("Reality") */
    class Group(val name: String, val channels: List<Channel>) {
        val playlist get() = playlistOf(name)
        val label get() = if (name.contains(" / ")) name.substringAfter(" / ") else name
    }

    /** A group-title "Pluto TV / Reality" is the Pluto TV playlist's Reality group; a plain one ("US News") is ours */
    fun playlistOf(group: String) = if (group.contains(" / ")) group.substringBefore(" / ") else OURS

    /** Every playlist, ours first, with its channel count (on or off) */
    fun playlists(): List<Pair<String, Int>> {
        val all = allGroups
        return all.map { it.playlist }.distinct().sortedBy { if (it == OURS) 0 else 1 }.map { p -> p to all.filter { it.playlist == p }.sumOf { it.channels.size } }
    }

    // ---- playlists switched off (Bikram, 2026-12-03: "turn on and turn off the different playlists") ----
    private fun offSet() = Prefs.text("live_off").split('\n').filter { it.isNotEmpty() }.toSet()
    fun isOn(playlist: String) = playlist !in offSet()
    fun setOn(playlist: String, on: Boolean) {
        val now = if (on) offSet() - playlist else offSet() + playlist
        Prefs.setText("live_off", now.joinToString("\n"))
        groups = allGroups.filter { isOn(it.playlist) }
    }

    // ---- favourites (long OK) ----
    private fun favIds() = Prefs.text("live_fav").split('\n').filter { it.isNotEmpty() }
    fun isFavorite(c: Channel) = c.id in favIds()
    /** Turns a channel's favourite on or off; true when it is now a favourite */
    fun toggleFavorite(c: Channel): Boolean {
        val ids = favIds()
        val on = c.id !in ids
        Prefs.setText("live_fav", (if (on) ids + c.id else ids - c.id).joinToString("\n"))
        return on
    }
    fun favorites(): List<Channel> = favIds().mapNotNull { byId(it) }.filter { isOn(it.playlist) }

    /** Live TV's own setting: subtitles on every channel (off by default: live captions run late) */
    var alwaysSubtitles: Boolean
        get() = Prefs.text("live_subs_always") == "1"
        set(v) = Prefs.setText("live_subs_always", if (v) "1" else "")

    @Volatile var channels: List<Channel> = emptyList(); private set
    /** The groups of the playlists switched on */
    @Volatile var groups: List<Group> = emptyList(); private set
    /** Every group, on or off */
    @Volatile var allGroups: List<Group> = emptyList(); private set
    /** A side-menu page picked while watching: Home opens it once Live has closed */
    @Volatile var goTo: String? = null

    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    private fun cache(ctx: Context) = File(ctx.filesDir, "live-playlist.m3u")
    private fun cacheExtra(ctx: Context, url: String) = File(ctx.filesDir, "live-playlist-" + Integer.toHexString(url.hashCode()) + ".m3u")

    /** Playlists added in Live TV's right pane (one M3U address a line); each is its own playlist, named by its host */
    fun extras(): List<String> = Prefs.text("live_playlists").split('\n').filter { it.isNotEmpty() }
    fun addExtra(url: String) = Prefs.setText("live_playlists", (extras() - url + url).joinToString("\n"))
    private fun extraName(url: String) = try { java.net.URI(url).host.orEmpty() } catch (_: Exception) { "" }.ifEmpty { url }

    /** The text kept for each playlist: ours, then the added ones */
    private val texts = LinkedHashMap<String, Pair<String, String>>()

    private fun reparse() = parse(texts.values.joinToString("\n") { (name, text) -> if (name == OURS) text else prefixed(text, name) })

    /** An added playlist's groups become "<its name> / <group>" */
    private fun prefixed(text: String, name: String) = text.lineSequence().joinToString("\n") { l ->
        if (!l.startsWith("#EXTINF")) l
        else if (l.contains("group-title=\"")) l.replace(Regex("""group-title="([^"]*)"""")) { m -> "group-title=\"$name / ${m.groupValues[1].ifEmpty { "Other" }.substringAfter(" / ")}\"" }
        else l.replaceFirst("#EXTINF:-1", "#EXTINF:-1 group-title=\"$name / Other\"")
    }

    /**
     * The playlists from the last run (if any; [cached] runs once they are read), then fresh copies from the servers.
     * All are read and parsed off the main thread (Bikram, 2026-12-03: the main thread only draws).
     */
    fun load(ctx: Context, cached: () -> Unit = {}, done: (fresh: Boolean) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val all = listOf(playlist to cache(ctx)) + extras().map { it to cacheExtra(ctx, it) }
        Thread {
            if (channels.isEmpty() && all.any { it.second.exists() }) {
                texts.clear()
                for ((url, file) in all) if (file.exists()) try { texts[url] = (if (url == playlist) OURS else extraName(url)) to file.readText() } catch (_: Exception) {}
                try { reparse() } catch (_: Exception) {}
                if (com.notdxbi.dxbi.tv.BuildConfig.DEBUG) android.util.Log.i("MarqueeLive", "playlist read and parsed (${channels.size} channels) on ${Thread.currentThread().name}")
                main.post { cached() }
            }
            var ok = false
            for ((url, file) in all) {
                val got = try {
                    http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        val body = r.body?.string()
                        if (r.isSuccessful && body != null && body.contains("#EXTINF")) { file.writeText(body); texts[url] = (if (url == playlist) OURS else extraName(url)) to body; true } else false
                    }
                } catch (_: Exception) { false }
                if (url == playlist) ok = got
            }
            try { reparse() } catch (_: Exception) {}
            main.post { done(ok) }
        }.apply { name = "marquee-live-load" }.start()
    }

    private val resRx = Regex("""\[(\d{3,4})p]""")

    fun parse(text: String) {
        data class Entry(val id: String, val name: String, val group: String, val res: String, val height: Int, val down: Boolean, val url: String, val logo: String)
        val entries = ArrayList<Entry>()
        var info: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF")) { info = line; continue }
            if (line.isEmpty() || line.startsWith("#")) continue
            val i = info ?: continue
            info = null
            val title = i.substringAfterLast(',').trim()
            val down = title.contains("[DOWN]")
            val h = resRx.find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val name = title.replace("[DOWN]", "").replace(Regex("""\[[^\]]*]"""), "").trim()
            val group = Regex("""group-title="([^"]*)"""").find(i)?.groupValues?.get(1).orEmpty().ifEmpty { "Other" }
            val id = Regex("""tvg-id="([^"]*)"""").find(i)?.groupValues?.get(1).orEmpty().ifEmpty { name.lowercase() }
            val logo = Regex("""tvg-logo="([^"]*)"""").find(i)?.groupValues?.get(1).orEmpty()
            entries += Entry(id, name, group, if (h > 0) "${h}p" else "", h, down, line, logo)
        }
        val byKey = LinkedHashMap<String, MutableList<Entry>>()
        for (e in entries) byKey.getOrPut(e.group + "|" + e.id) { ArrayList() }.add(e)
        val list = byKey.values.map { es ->
            val up = es.filter { !it.down }.sortedByDescending { it.height }
            Channel(es[0].group + "|" + es[0].id, es[0].name, es[0].group, up.map { Copy(it.url, it.res, it.height) }, es.count { it.down },
                es.firstOrNull { it.logo.isNotEmpty() }?.logo.orEmpty())
        }
        val order = list.map { it.group }.distinct().sortedBy { if (it == "US News") 0 else 1 }
        channels = list
        allGroups = order.map { g -> Group(g, list.filter { it.group == g && it.copies.isNotEmpty() }) }.filter { it.channels.isNotEmpty() }
        groups = allGroups.filter { isOn(it.playlist) }
    }

    fun byId(id: String) = channels.firstOrNull { it.id == id }

    // ---- what was watched ----
    var lastId: String
        get() = Prefs.text("live_last")
        set(v) = Prefs.setText("live_last", v)

    fun recent(): List<Channel> = Prefs.text("live_recent").split('\n').filter { it.isNotEmpty() }.mapNotNull { byId(it) }.filter { isOn(it.playlist) }

    /** Clears the recent channels (Live TV's Down row and Home's Live TV row) */
    fun clearRecent() = Prefs.setText("live_recent", "")

    fun watched(c: Channel) {
        lastId = c.id
        val ids = listOf(c.id) + Prefs.text("live_recent").split('\n').filter { it.isNotEmpty() && it != c.id }
        Prefs.setText("live_recent", ids.take(12).joinToString("\n"))
    }

    /**
     * Home's Live TV row: the channels watched most recently, newest first (up to 10), as cards.
     * Reads the playlist kept on the TV when Live TV has not loaded it yet; runs off the main thread.
     */
    suspend fun recentCards(ctx: Context): List<Item> = offMain {
        if (channels.isEmpty()) cache(ctx).takeIf { it.exists() }?.let { parse(it.readText()) }
        recent().filter { it.copies.isNotEmpty() }.take(10)
            .map { c -> Item(c.id, TYPE, c.name, c.logo, "", "", "", subtitle = c.group) }
    }

    /** Live TV full screen on this channel (a card in Home's Live TV row) */
    fun play(ctx: Context, id: String) {
        lastId = id
        open(ctx)
    }

    /** Opens Live TV full screen on the last channel watched (or the first news channel) */
    fun open(ctx: Context) {
        val stream = JSONObject()
            .put("live", true)
            .put("url", "live:")
            .put("title", "Live TV")
            .put("sourceKey", "live")
            .put("accent", "#FF8A3D")
            .put("clock", true)
            .put("plain", true)
        // A channel already playing is brought back as it is (its buffer kept), never tuned again
        if (PlayerActivity.liveOpen) { ctx.startActivity(Intent(ctx, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)); return }
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_STREAM, stream.toString()))
    }
}
