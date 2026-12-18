package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import dev.icaruslab.marquee.PlayerActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import timber.log.Timber

/**
 * Live TV: the free live channel playlist only (never the paid one, never movies or shows).
 * Copies of one channel (same tvg-id) become one row; the best working copy plays, and the next
 * copy takes over when one fails. Copies the playlist marks [DOWN] are hidden.
 */
object Live {
    /** Background reads (playlist, guide, server and probe checks) run here, not on raw threads, so they can be cancelled */
    private val work = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** The channel playlist: one pasted in Settings, else the build's own (none in the Play build) */
    val playlist: String get() = Prefs.text("live_playlist")
    const val RECENT = "Recent"
    /** A channel shown as a card (Home's Live TV row): its id is the channel's, its poster the channel's logo */
    const val TYPE = "live"

    /** The playlist our own groups (US News, World News…) belong to: the maintainer's words, "our playlist" */
    const val OURS = "Our playlist"

    /** [key] names the source across fetches (a sports game's links change on every fetch; its provider doesn't) */
    class Copy(val url: String, val res: String, val height: Int, val key: String = url)
    /** [copies] can change for a sports game, whose sources are fetched when needed (SportsLive) */
    class Channel(val id: String, val name: String, val group: String, @Volatile var copies: List<Copy>, val down: Int, val logo: String = "") {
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

    // Playlists on/off, favourites, recent channels and options are kept in the app's one SQLite database (Store)

    // ---- playlists switched off ----
    fun isOn(playlist: String) = playlist !in Store.liveOff()
    fun setOn(playlist: String, on: Boolean) {
        Store.setLiveOn(playlist, on)
        groups = allGroups.filter { isOn(it.playlist) }
    }

    // ---- favourites (long OK) ----
    fun isFavorite(c: Channel) = c.id in Store.liveFav()
    /** Turns a channel's favourite on or off; true when it is now a favourite */
    fun toggleFavorite(c: Channel): Boolean {
        val on = !isFavorite(c)
        Store.setLiveFav(c.id, on)
        PrefsSync.favourite(c.id, on, System.currentTimeMillis())
        return on
    }
    /** Favourites in the order they were added */
    fun favorites(): List<Channel> = Store.liveFav().entries.sortedBy { it.value }.mapNotNull { byId(it.key) }.filter { isOn(it.playlist) }

    /** Live TV's own setting: subtitles on every channel (off by default: live captions run late) */
    var alwaysSubtitles: Boolean
        get() = Store.liveOption("always_subs") == "1"
        set(v) = Store.setLiveOption("always_subs", if (v) "1" else "")

    @Volatile var channels: List<Channel> = emptyList(); private set
    /** The groups of the playlists switched on */
    @Volatile var groups: List<Group> = emptyList(); private set
    /** Every group, on or off */
    @Volatile var allGroups: List<Group> = emptyList(); private set

    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    private fun cache(ctx: Context) = File(ctx.filesDir, "live-playlist.m3u")
    private fun cacheExtra(ctx: Context, url: String) = File(ctx.filesDir, "live-playlist-" + Integer.toHexString(url.hashCode()) + ".m3u")

    /** Playlists added in Live TV's right pane (one M3U address a line); each is its own playlist, named by its host */
    fun extras(): List<String> = Store.liveAdded().values.toList()
    fun addExtra(url: String) = Store.addLivePlaylist(extraName(url), url)
    private fun extraName(url: String) = try { java.net.URI(url).host.orEmpty() } catch (err: Exception) { LogFile.failed("Live.extraName", err); "" }.ifEmpty { url } // why: an unreadable value reads as the default

    /** The text kept for each playlist: ours, then the added ones */
    private val texts = LinkedHashMap<String, Pair<String, String>>()

    private fun reparse() = parse(texts.values.joinToString("\n") { (name, text) -> if (name == OURS) text else prefixed(text, name) })

    /** An added playlist's groups become "<its name> / <group>" */
    private fun prefixed(text: String, name: String) = text.lineSequence().joinToString("\n") { l ->
        if (!l.startsWith("#EXTINF")) l
        else if (l.contains("group-title=\"")) l.replace(Regex("""group-title="([^"]*)"""")) { m -> "group-title=\"$name / ${m.groupValues[1].ifEmpty { "Other" }.substringAfter(" / ")}\"" }
        else l.replaceFirst("#EXTINF:-1", "#EXTINF:-1 group-title=\"$name / Other\"")
    }

    /** Each playlist's address and the copy of it kept on the TV: ours, then the added ones */
    private fun kept(ctx: Context) = listOf(playlist to cache(ctx)) + extras().map { it to cacheExtra(ctx, it) }

    /**
     * The playlists kept on the TV, read and parsed when nothing is loaded yet; true when they were. The one way
     * in for Home's Live TV row and Live TV itself, so both see the same channels (every playlist, same ids).
     */
    @Synchronized private fun readKept(ctx: Context): Boolean {
        val all = kept(ctx)
        if (channels.isNotEmpty() || all.none { it.second.exists() }) return false
        texts.clear()
        for ((url, file) in all) if (file.exists()) try { texts[url] = (if (url == playlist) OURS else extraName(url)) to file.readText() } catch (err: Exception) { LogFile.failed("Live.readKept", err) }
        try { reparse() } catch (err: Exception) { LogFile.failed("Live.readKept", err) }
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("playlist read and parsed (${channels.size} channels) on ${Thread.currentThread().name}")
        return true
    }

    /**
     * The playlists from the last run (if any; [cached] runs once they are read), then fresh copies from the servers.
     * All are read and parsed off the main thread.
     */
    fun load(ctx: Context, cached: () -> Unit = {}, done: (fresh: Boolean) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val all = kept(ctx)
        work.launch {
            // read now, or already in (Home's Live TV row read them): Live TV can start on them before the fresh copies land
            readKept(ctx)
            if (channels.isNotEmpty()) main.post { cached() }
            var ok = false
            for ((url, file) in all) {
                val got = try {
                    http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        val body = r.body?.string()
                        if (r.isSuccessful && body != null && body.contains("#EXTINF")) { file.writeText(body); texts[url] = (if (url == playlist) OURS else extraName(url)) to body; true } else false
                    }
                } catch (err: Exception) { LogFile.failed("Live.load", err); false } // why: not reachable: the kept copy stays
                if (url == playlist) ok = got
            }
            try { reparse() } catch (err: Exception) { LogFile.failed("Live.load", err) } // why: a bad copy leaves the last good channel list
            main.post { done(ok) }
        }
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
    /** The channel watched last: the newest recent one */
    var lastId: String
        get() = Store.liveRecent().maxByOrNull { it.value }?.key.orEmpty()
        set(v) { if (v.isNotEmpty()) seen(v) }

    fun recent(): List<Channel> = Store.liveRecent().entries.sortedByDescending { it.value }.mapNotNull { byId(it.key) }.filter { isOn(it.playlist) }

    /** Clears the recent channels (Live TV's Down row and Home's Live TV row) */
    fun clearRecent() { val all = Store.liveRecent().keys.toList(); Store.clearLiveRecent(); PrefsSync.recentGone(all) }

    fun watched(c: Channel) = seen(c.id)

    /** A channel watched now: on this TV's recents and the server's (the oldest past the limit leave both) */
    private fun seen(id: String) {
        val at = System.currentTimeMillis()
        val gone = Store.putLiveRecent(id, at)
        PrefsSync.recent(id, at)
        PrefsSync.recentGone(gone)
    }

    /**
     * Home's Live TV row: the channels watched most recently, newest first (up to 10), as cards, each with
     * the programme on now and the share of it aired when the guide has them.
     * Reads the playlist kept on the TV when Live TV has not loaded it yet; runs off the main thread.
     */
    suspend fun recentCards(ctx: Context): List<Item> = offMain {
        readKept(ctx)
        recent().filter { it.copies.isNotEmpty() }.take(10)
            .map { c ->
                // the picture: the playlist's logo, else the guide's for the channel; the programme on now and how far in it is, from the guide
                val now = Epg.nowNext(c.tvg).first
                // "Squawk Box · 32 min left", as Continue watching says what is left
                val left = now?.let { Session.leftText(((it.stop - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)) }.orEmpty()
                Item(c.id, TYPE, c.name, c.logo.ifEmpty { Epg.icon(c.tvg) }, now?.icon.orEmpty(), "", "",
                    progress = now?.elapsed() ?: 0f, subtitle = listOf(now?.title ?: c.group, left).filter { it.isNotEmpty() }.joinToString(" · "), left = left)
            }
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
