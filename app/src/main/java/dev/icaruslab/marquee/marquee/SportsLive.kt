package dev.icaruslab.marquee.marquee

import android.content.Context
import android.content.Intent
import dev.icaruslab.marquee.PlayerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import timber.log.Timber

/**
 * Sports games played like Live TV channels. Live TV's ◀ panel shows two playlists:
 * FOLLOWING (followed games on now) and SPORTS (every game on now, one group per sport). Upcoming games have no feed,
 * so they stay on the Sports page.
 *
 * A game's sources are fetched only when they are about to be needed ("you essentially boil the ocean when I only
 * want 1 or 2 games"): the game picked, the game the remote rests on, and followed games while the panel is in use.
 * The live add-on answers with what it has found by its own wait (STREAM_SOFT_DEADLINE_MS in its config on the
 * server; the maintainer, 2026-12-07: no patching the add-on) and keeps looking, so a picked game plays its first source at once and is asked again to add the rest ("start streaming while
 * we wait for the other sources to come").
 *
 * A source that fails rests for 2, then 5, then 10 minutes and is tried again; one that plays clears its strikes
 * ("we don't want to permanently put sources down"). Like a restaurant you skip for a while after one bad night.
 * Logs hosts and counts only, never addresses.
 */
object SportsLive {
    const val FOLLOWING = "Following"
    const val SPORTS = "Sports"
    const val TAG = "MarqueeSportsLive"
    /** A fetched list is fresh this long (the add-on keeps its own results about as long) */
    private const val FRESH_MS = 60_000L
    /** How often a picked game is asked again for the sources its first answer didn't have yet, and how many times */
    const val GROW_AFTER_MS = 6_000L
    const val GROW_TIMES = 2
    /** A source with no picture this long after it was tuned has failed */
    const val NO_PICTURE_MS = 8_000L
    /** Stalls that make a failure, and the window they count in (one stall is only live TV being live) */
    const val STALLS = 3
    const val STALL_WINDOW_MS = 120_000L
    /** When every source failed, the whole list is tried again after this */
    const val RETRY_ALL_MS = 60_000L
    /** (debug builds can shorten it: debug.marquee.sportsretry, seconds) */
    fun retryAllMs() = debugProp("sportsretry").toLongOrNull()?.times(1000L) ?: RETRY_ALL_MS
    private val REST_MS = longArrayOf(2 * 60_000L, 5 * 60_000L, 10 * 60_000L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** At most two fetches at once, so a slow add-on never piles up calls */
    private val gate = Semaphore(2)

    private val channels = HashMap<String, Live.Channel>()
    private val fetchedAt = HashMap<String, Long>()
    private val fetching = HashSet<String>()
    /** Callers waiting on a fetch already under way (the remote rested on a game, then OK picked it) */
    private val waiters = HashMap<String, MutableList<(Int) -> Unit>>()

    private class Rest(var strikes: Int, var until: Long)
    private val rests = HashMap<String, Rest>()
    private val worked = HashMap<String, Long>()

    /** The game's channel (same object every time, so sources fetched once stay with it) */
    fun channel(id: String): Live.Channel? {
        val (item, sport) = Sports.liveGames().firstOrNull { it.first.id == id } ?: return channels[id]
        return channels.getOrPut(id) { Live.Channel(id, item.name, "$SPORTS / $sport", emptyList(), 0, item.poster) }
    }

    /** FOLLOWING's one group (followed games on now) and SPORTS' groups (a sport each, most games first) */
    fun groups(): List<Live.Group> {
        val games = Sports.liveGames()
        val all = games.mapNotNull { channel(it.first.id) }
        val followed = all.filter { Sports.following(it.id) }
        val bySport = games.groupBy { it.second }.entries.sortedWith(compareByDescending<Map.Entry<String, List<Pair<Item, String>>>> { it.value.size }.thenBy { it.key })
            .map { (sport, gs) -> Live.Group("$SPORTS / $sport", gs.mapNotNull { channel(it.first.id) }) }
        return listOfNotNull(Live.Group("$FOLLOWING / Live", followed).takeIf { followed.isNotEmpty() }) + bySport
    }

    fun fetched(c: Live.Channel) = fetchedAt.containsKey(c.id)
    fun busy(c: Live.Channel) = c.id in fetching
    fun fresh(c: Live.Channel) = System.currentTimeMillis() - (fetchedAt[c.id] ?: 0L) < FRESH_MS

    /**
     * Asks the add-on for [c]'s sources unless a fresh list is in ([force]: ask anyway). New sources are added after the
     * ones it has, in order, so the one playing keeps its place. [done] runs on the main thread with how many it has.
     */
    fun fetch(c: Live.Channel, why: String, force: Boolean = false, done: (Int) -> Unit = {}) {
        if (c.id in fetching) { waiters.getOrPut(c.id) { mutableListOf() } += done; return }
        if (!force && fresh(c)) { done(c.copies.size); return }
        val addon = Sports.liveAddon ?: run { done(c.copies.size); return }
        fetching += c.id
        val t0 = android.os.SystemClock.uptimeMillis()
        scope.launch {
            val found = gate.withPermit {
                withTimeoutOrNull(20_000) {
                    try {
                        Api.read(addon.url("stream", "tv", c.id)) { j -> parse(j) }
                    } catch (err: Exception) { LogFile.failed("SportsLive.fetch", err); null } // why: no answer leaves this part out; the screen shows what it has
                }
            }
            fetching -= c.id
            val ms = android.os.SystemClock.uptimeMillis() - t0
            if (found != null) {
                fetchedAt[c.id] = System.currentTimeMillis()
                // the links change on every answer: a source it has takes the new link, in its place; new ones go after
                val have = c.copies.map { it.key }.toSet()
                c.copies = c.copies.map { old -> found.firstOrNull { it.key == old.key } ?: old } + found.filter { it.key !in have }
            }
            log("fetch ${c.name} ($why): ${found?.size ?: "failed"} in $ms ms, now ${c.copies.size}")
            done(c.copies.size)
            waiters.remove(c.id)?.forEach { it(c.copies.size) }
        }
    }

    /** The add-on's answer as sources: playable links only (not its "Support us" link), in its own order */
    private fun parse(j: JSONObject): List<Live.Copy> {
        val arr = j.optJSONArray("streams") ?: return emptyList()
        val out = ArrayList<Live.Copy>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val url = s.optString("url")
            if (url.isEmpty() || !url.startsWith("http")) continue
            val name = s.optString("name")
            val title = s.optString("title").ifEmpty { s.optString("description") }
            if ("support" in (name + " " + title).lowercase()) continue
            val h = Regex("""(\d{3,4})p""").find("$name $title")?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val key = if (name.isBlank() && title.isBlank()) "source ${i + 1}|" else name + "|" + title.lineSequence().firstOrNull().orEmpty()
            out += Live.Copy(url, if (h > 0) "${h}p" else "", h, key)
        }
        return out.distinctBy { it.key }
    }

    /** The order to try [copies]: not resting first, then ones that played well lately, then picture size, then the add-on's */
    fun order(copies: List<Live.Copy>): List<Int> {
        val now = System.currentTimeMillis()
        return copies.indices.sortedWith(compareBy<Int> { if (resting(copies[it].key, now)) 1 else 0 }
            .thenByDescending { if (now - (worked[copies[it].key] ?: 0L) < 30 * 60_000L) 1 else 0 }
            .thenBy { langRank(copies[it].key) }
            .thenByDescending { copies[it].height })
    }

    /** the maintainer 2026-12-07: an English feed beats a bigger picture; a European game's home language comes next */
    var homeLang: String? = null
    private val HOME = listOf("france|ligue 1" to "french|\\bfr\\b|🇫🇷", "spain|laliga|la liga" to "spanish|🇪🇸", "italy|serie a" to "italian|🇮🇹",
        "germany|bundesliga" to "german|deutsch|🇩🇪", "portugal" to "portuguese|\\bpt\\b|🇵🇹", "netherlands|eredivisie" to "dutch|\\bnl\\b|🇳🇱")
    /** A source's language from its name, as a chip (EN, FR…); null when the name doesn't say */
    private val LANGS = listOf("EN" to "english|\\beng\\b|🇬🇧|🇺🇸|🇨🇦", "FR" to "french|\\bfr\\b|🇫🇷", "ES" to "spanish|español|🇪🇸", "IT" to "italian|🇮🇹",
        "DE" to "german|deutsch|🇩🇪", "PT" to "portuguese|\\bpt\\b|🇵🇹|🇧🇷", "NL" to "dutch|\\bnl\\b|🇳🇱", "RU" to "russian|\\bru\\b|🇷🇺", "AR" to "arabic|🇸🇦")
    fun langOf(key: String) = LANGS.firstOrNull { Regex("(?i)${it.second}").containsMatchIn(key) }?.first
    fun homeOf(game: String) = HOME.firstOrNull { Regex("(?i)${it.first}").containsMatchIn(game) }?.second
    fun langRank(key: String) = if (Regex("(?i)english|\\beng\\b|🇬🇧|🇺🇸|🇨🇦").containsMatchIn(key)) 0 else if (homeLang?.let { Regex("(?i)$it").containsMatchIn(key) } == true) 1 else 2

    /** The order as a log line: "Feed Y 720p | Feed X 1080p (resting 14 s)" (provider names only) */
    fun describe(copies: List<Live.Copy>): String {
        val now = System.currentTimeMillis()
        return order(copies).joinToString(" | ") { i -> copies[i].key.substringBefore('|').take(40) + (rests[copies[i].key]?.takeIf { it.until > now }?.let { " (resting ${(it.until - now) / 1000} s)" } ?: "") }
    }

    fun resting(key: String, now: Long = System.currentTimeMillis()) = (rests[key]?.until ?: 0L) > now

    /** A source failed: it rests 2, 5, then 10 minutes, and is tried again after */
    fun failed(key: String, why: String) {
        val r = rests.getOrPut(key) { Rest(0, 0) }
        // debug builds can shorten the rests (debug.marquee.sportsrest, seconds for the first) for sports-playback.sh
        val k = r.strikes.coerceAtMost(REST_MS.size - 1)
        val ms = debugProp("sportsrest").toLongOrNull()?.let { it * 1000L * REST_MS[k] / REST_MS[0] } ?: REST_MS[k]
        r.strikes++
        r.until = System.currentTimeMillis() + ms
        log("rest ${host(key)} ($why): strike ${r.strikes}, ${ms / 1000} s")
    }

    /** A source showed a picture: its strikes are cleared */
    fun played(key: String) {
        if (rests.remove(key) != null) log("rest cleared ${host(key)}")
        worked[key] = System.currentTimeMillis()
    }

    /** Opens the game full screen, Live TV's player and panels around it */
    fun open(ctx: Context, id: String, source: Int = -1) {
        val stream = JSONObject()
            .put("live", true)
            .put("url", "live:")
            .put("title", "Sports")
            .put("sourceKey", "live")
            .put("accent", "#FF8A3D")
            .put("clock", true)
            .put("plain", true)
            .put("sportsGame", id)
            .put("sportsAt", source)
        log("open ${channel(id)?.name ?: id}")
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_STREAM, stream.toString()))
    }

    /** A source key without its address: the provider's name only */
    private fun host(key: String) = key.substringBefore('|').take(40)

    fun log(s: String) { if (LogFile.debugLogging) Timber.tag(TAG).d(s) }
}
