package com.notdxbi.dxbi.tv.marquee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Where you are in every film and episode, and what you've watched, shared by every TV.
 *
 * The Stremio library keeps one spot per title (the last episode stopped), so a show's other episodes
 * lost their bars. This keeps one spot per film or episode ("tt…" or "tt…:season:episode"):
 * - on this TV, in Prefs, written when the player stops (so the bar is right at once, server or not);
 * - on the Marquee server, when there is one: every 5 s while it plays, per profile and cut (GET/POST /spots),
 *   so another TV resumes where this one is even if it never paused;
 * - on Trakt, for the profile signed in on this TV (start, pause and stop only; Trakt keeps a percent, no cut).
 * The newest wins. With the server down, Trakt's spot stands in. Watched marks come from Trakt plus this TV's.
 */
object WatchState {
    /** [pct] 0..1; [ms] and [durationMs] are 0 when only Trakt knows it (Trakt keeps a percent) */
    class Spot(val pct: Float, val ms: Long, val durationMs: Long, val at: Long)

    /** Each profile keeps its own spots and marks on this TV, in [Store] (the main profile is "") */
    private val profile get() = Plugins.profile
    /** The episodes marked watched on this TV, for the current profile */
    private val mineWatched get() = Store.marks(profile, "mine")
    /** Debug test hook: [id] counts as marked watched on this TV */
    fun markHere(id: String) = Store.addMark(profile, "mine", id)
    /** What Trakt and the server said, for the profile it was read for; another profile starts empty */
    private class Seen(val profile: String) {
        @Volatile var remote: Map<String, Spot> = emptyMap()
        /** The Marquee server's spots for this profile, by "id" or "id#CUT" */
        @Volatile var serverCuts: Map<String, Spot> = emptyMap()
        /** Trakt's id for each paused spot, so a watched title's spot can be taken off */
        @Volatile var remoteIds: Map<String, Long> = emptyMap()
    }
    @Volatile private var seenHolder = Seen("")
    private val seen: Seen get() = seenHolder.let { if (it.profile == Plugins.profile) it else Seen(Plugins.profile).also { n -> seenHolder = n } }
    private var remote: Map<String, Spot>
        get() = seen.remote
        set(v) { seen.remote = v }
    private var serverCuts: Map<String, Spot>
        get() = seen.serverCuts
        set(v) { seen.serverCuts = v }
    private var remoteIds: Map<String, Long>
        get() = seen.remoteIds
        set(v) { seen.remoteIds = v }
    fun playbackId(id: String) = remoteIds[id]
    /** Kept across restarts, so a mark that is new on Trakt (the other TV finished it) is told apart */
    private var remoteWatched: Set<String>
        get() = Store.marks(profile, "trakt")
        set(v) = Store.setMarks(profile, "trakt", v)

    /** This TV's spots for the current profile, by "id" or "id#CUT" (memory: no disk read) */
    private fun local(): Map<String, Spot> = Store.spots(profile)

    // One spot per cut (Bikram, 2026-11-29, as Plex and Emby do): Extended, Director's Cut and so on each keep
    // their own spot under "id#CUT"; the plain or Theatrical cut keeps "id". Other files of the same cut share it.
    // Trakt keeps one percent per title with no cut, so its spot stands in only when this TV has none for any cut.

    /** The cut a source's [edition] names, as spots are keyed: "" for a plain or Theatrical release */
    fun cut(edition: String?): String = edition.orEmpty().takeUnless { it == "THEATRICAL" }.orEmpty()
    private fun key(id: String, cut: String) = if (cut.isEmpty()) id else "$id#$cut"
    private fun localCuts(all: Map<String, Spot>, id: String) = all.keys.filter { it == id || it.startsWith("$id#") }

    /** Every cut's spot of [id], this TV's and the server's (the newer of the two), by key */
    private fun cutSpots(id: String): Map<String, Spot> {
        val all = local()
        val out = serverCuts.filterKeys { it == id || it.startsWith("$id#") }.toMutableMap()
        localCuts(all, id).forEach { k -> all[k]?.let { l -> if ((out[k]?.at ?: 0) <= l.at) out[k] = l } }
        return out
    }

    /** The newest spot for [id] in any cut, or null when it isn't part-way (the bars) */
    fun spot(id: String): Spot? {
        val s = (cutSpots(id).values + listOfNotNull(remote[id])).maxByOrNull { it.at } ?: return null
        return s.takeIf { it.pct > 0f }
    }

    /** The spot for [id] in [cut] (resume): that cut's own or Trakt's, whichever is newer; none when another cut was watched last */
    fun spotFor(id: String, cut: String): Spot? {
        val cuts = cutSpots(id)
        val trakt = remote[id]
        val own = cuts[key(id, cut)]
        val s = when {
            own != null -> if (trakt != null && trakt.at > own.at + 10_000) trakt else own
            cuts.isNotEmpty() -> cuts.values.maxOf { it.at }.let { newest -> trakt?.takeIf { it.at > newest + 10_000 } }
            else -> trakt
        }
        return s?.takeIf { it.pct > 0f }
    }

    /** How far into [id], in ms; a Trakt-only spot uses [runtimeMs] (the episode's length) */
    fun ms(id: String, runtimeMs: Long = 0): Long {
        val s = spot(id) ?: return 0
        return if (s.ms > 0) s.ms else (s.pct * runtimeMs).toLong()
    }

    fun watched(id: String) = id in remoteWatched || id in mineWatched

    /** The episode of [showId] you stopped in most recently, if any */
    fun latestEpisode(showId: String): Pair<String, Long>? {
        val ids = local().keys.map { it.substringBefore('#') } + remote.keys + serverCuts.keys.map { it.substringBefore('#') }
        return ids.filter { it.startsWith("$showId:") }.distinct()
            .mapNotNull { id -> spot(id)?.let { id to it.at } }.maxByOrNull { it.second }
    }

    /** The player stopped: keep where (or that it finished), here and on Trakt */
    // synchronized: a closed player keeps its spot on the marquee-close thread while the main thread may keep another
    @Synchronized
    fun stopped(item: Item, videoId: String, ms: Long, durationMs: Long, done: Boolean, report: String? = "stopped", cut: String = "") {
        if (videoId.isEmpty() || durationMs <= 0) return
        // a plugin's episode: the plugin keeps its own Up next (Trakt has no ids for it)
        if (Plugins.ownsId(videoId) && (done || report == "stopped")) Plugins.progress(videoId, if (done) durationMs else ms, durationMs)
        // one row: this spot written, or the finished one's cuts taken off (Store keeps the newest 400)
        if (done) Store.removeSpots(profile, localCuts(local(), videoId))
        else Store.putSpot(profile, key(videoId, cut), Spot((ms.toDouble() / durationMs).toFloat(), ms, durationMs, System.currentTimeMillis()))
        // the TV home screen's Continue watching row follows the same spot
        if (done) WatchNext.remove(videoId) else WatchNext.progress(item, videoId, ms, durationMs)
        // every report (each 5 s while it plays) goes to the Marquee server, so another TV can resume from it
        Beat.send(videoId, cut, if (done) 0 else ms, durationMs)
        if (done) {
            Store.addMark(profile, "mine", videoId)
            remote = remote - videoId
            serverCuts = serverCuts.filterKeys { it != videoId && !it.startsWith("$videoId#") }
        } else if (report != null) Trakt.playing(item, videoId, ms, durationMs, report)
        Changed.bump()
    }

    /** Marked watched by hand: no bar left */
    @Synchronized
    fun markedWatched(videoId: String) {
        Store.removeSpots(profile, localCuts(local(), videoId))
        remote = remote - videoId
        serverCuts = serverCuts.filterKeys { it != videoId && !it.startsWith("$videoId#") }
        Beat.send(videoId, "", 0, 1)
        Store.addMark(profile, "mine", videoId)
        WatchNext.remove(videoId)
        Changed.bump()
    }

    /** Marked watched by mistake: no longer watched */
    fun unmarkedWatched(videoId: String) {
        remoteWatched = remoteWatched - videoId
        Store.removeMark(profile, "mine", videoId)
        Changed.bump()
    }

    /** Reads the profile's watch state from the Marquee server's spots and from Trakt; true when it changed what a page shows */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        val mine = seen // a profile switch meanwhile must not get this profile's answers
        val fromServer = Beat.read()?.let { list ->
            val m = mutableMapOf<String, Spot>()
            list.forEach { o -> m[key(o.optString("id"), o.optString("cut"))] = Spot((o.optLong("ms").toDouble() / o.optLong("durationMs").coerceAtLeast(1)).toFloat(), o.optLong("ms"), o.optLong("durationMs"), o.optLong("at")) }
            m
        }
        val serverChanged = fromServer != null && fromServer.mapValues { it.value.ms } != mine.serverCuts.mapValues { it.value.ms }
        if (fromServer != null) mine.serverCuts = fromServer
        val p = Trakt.progress() ?: return@withContext serverChanged.also { if (it) Changed.bump() }
        val spots = mutableMapOf<String, Spot>()
        p.playback.forEach { (id, pct, at) -> spots.putIfAbsent(id, Spot(pct, 0, 0, at)) }
        val w = p.watched
        // finished elsewhere since we last looked: this TV's bar for it goes
        val fresh = w - remoteWatched
        if (fresh.isNotEmpty()) {
            val all = Store.spots(mine.profile)
            Store.removeSpots(mine.profile, fresh.filter { it !in spots }.flatMap { localCuts(all, it) })
        }
        val changed = serverChanged || fresh.isNotEmpty() || w != remoteWatched || spots.mapValues { it.value.pct } != mine.remote.mapValues { it.value.pct }
        mine.remote = spots
        mine.remoteIds = p.playbackIds
        remoteWatched = w
        if (changed) Changed.bump()
        changed
    }

    /** The 5 s heartbeat to the Marquee server: this profile's spot in each film or episode, per cut */
    private object Beat {
        private val JSON = "application/json".toMediaType()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private fun url() = MarqueeServer.normal(MarqueeServer.address) + "/spots?profile=" + java.net.URLEncoder.encode(Plugins.profile, "UTF-8")

        /** [ms] 0 forgets it (finished or marked watched) */
        fun send(id: String, cut: String, ms: Long, durationMs: Long) {
            if (!MarqueeServer.connected || !id.startsWith("tt")) return
            val body = JSONObject().put("id", id).put("cut", cut).put("ms", ms).put("durationMs", durationMs).put("at", System.currentTimeMillis()).toString()
            val u = url()
            scope.launch { try { MarqueeServer.http.newCall(Request.Builder().url(u).post(body.toRequestBody(JSON)).build()).execute().close() } catch (_: Exception) {} }
        }

        /** This profile's spots on the server, or null when there is no server or it didn't answer */
        fun read(): List<JSONObject>? {
            if (!MarqueeServer.connected) return null
            return try {
                MarqueeServer.http.newCall(Request.Builder().url(url()).cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
                    if (!r.isSuccessful) return null
                    val a = JSONObject(r.body?.string().orEmpty()).optJSONArray("spots") ?: return null
                    (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optLong("ms") > 0 && it.optLong("durationMs") > 0 }
                }
            } catch (_: Exception) { null }
        }
    }
}
