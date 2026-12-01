package com.notdxbi.dxbi.tv.marquee

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Request
import org.json.JSONObject

/**
 * Where you are in every film and episode, and what you've watched, shared by every TV.
 *
 * The Stremio library keeps one spot per title (the last episode stopped), so a show's other episodes
 * lost their bars. This keeps one spot per film or episode ("tt…" or "tt…:season:episode"):
 * - on this TV, in Prefs, written when the player stops (so the bar is right at once, server or not);
 * - on Trakt, through the Marquee server (POST /trakt/progress), read back from GET /trakt/progress,
 *   which the server re-sends as the event "trakt.progress" whenever Trakt changes (the other TV).
 * The newer of the two wins. Watched marks come from Trakt plus the ones made on this TV.
 */
object WatchState {
    /** [pct] 0..1; [ms] and [durationMs] are 0 when only Trakt knows it (Trakt keeps a percent) */
    class Spot(val pct: Float, val ms: Long, val durationMs: Long, val at: Long)

    private const val KEY = "watch_spots"
    private const val MAX = 400
    @Volatile private var remote: Map<String, Spot> = emptyMap()
    /** Each cut's spot as the Marquee server keeps it for every TV ("id" or "id#CUT") */
    @Volatile private var remoteCuts: Map<String, Spot> = emptyMap()
    /** Kept across restarts, so a mark that is new on Trakt (the other TV finished it) is told apart */
    private var remoteWatched: Set<String>
        get() = Prefs.set("trakt_watched")
        set(v) = Prefs.setSet("trakt_watched", v)

    private fun local(): JSONObject = try { JSONObject(Prefs.text(KEY).ifEmpty { "{}" }) } catch (_: Exception) { JSONObject() }

    // One spot per cut (Bikram, 2026-11-29, as Plex and Emby do): Extended, Director's Cut and so on each keep
    // their own spot under "id#CUT"; the plain or Theatrical cut keeps "id". Other files of the same cut share it.
    // Trakt keeps one percent per title with no cut, so its spot stands in only when this TV has none for any cut.

    /** The cut a source's [edition] names, as spots are keyed: "" for a plain or Theatrical release */
    fun cut(edition: String?): String = edition.orEmpty().takeUnless { it == "THEATRICAL" }.orEmpty()
    private fun key(id: String, cut: String) = if (cut.isEmpty()) id else "$id#$cut"
    private fun localSpot(o: JSONObject?) = o?.let { Spot(it.optDouble("p").toFloat(), it.optLong("ms"), it.optLong("d"), it.optLong("at")) }
    private fun localCuts(all: JSONObject, id: String) = all.keys().asSequence().filter { it == id || it.startsWith("$id#") }.toList()

    /** Every cut's spot of [id], this TV's and the server's, by key */
    private fun cutSpots(id: String): Map<String, Spot> {
        val all = local()
        val out = remoteCuts.filterKeys { it == id || it.startsWith("$id#") }.toMutableMap()
        localCuts(all, id).forEach { k -> localSpot(all.optJSONObject(k))?.let { l -> if ((out[k]?.at ?: 0) <= l.at) out[k] = l } }
        return out
    }

    /** The newest spot for [id] in any cut, or null when it isn't part-way (the bars) */
    fun spot(id: String): Spot? {
        val s = (cutSpots(id).values + listOfNotNull(remote[id])).maxByOrNull { it.at } ?: return null
        return s.takeIf { it.pct > 0f }
    }

    /** The spot for [id] in [cut] (resume): that cut's own, else Trakt's when no cut was watched, else none */
    fun spotFor(id: String, cut: String): Spot? {
        val cuts = cutSpots(id)
        cuts[key(id, cut)]?.let { return it.takeIf { s -> s.pct > 0f } }
        if (cuts.isNotEmpty()) return null
        return remote[id]?.takeIf { it.pct > 0f }
    }

    /** How far into [id], in ms; a Trakt-only spot uses [runtimeMs] (the episode's length) */
    fun ms(id: String, runtimeMs: Long = 0): Long {
        val s = spot(id) ?: return 0
        return if (s.ms > 0) s.ms else (s.pct * runtimeMs).toLong()
    }

    fun watched(id: String) = id in remoteWatched || id in Prefs.set("watched_eps")

    /** The episode of [showId] you stopped in most recently, if any */
    fun latestEpisode(showId: String): Pair<String, Long>? {
        val ids = local().keys().asSequence().map { it.substringBefore('#') }.toList() + remote.keys + remoteCuts.keys.map { it.substringBefore('#') }
        return ids.filter { it.startsWith("$showId:") }.distinct()
            .mapNotNull { id -> spot(id)?.let { id to it.at } }.maxByOrNull { it.second }
    }

    /** The player stopped: keep where (or that it finished), here and on Trakt */
    fun stopped(item: Item, videoId: String, ms: Long, durationMs: Long, done: Boolean, report: String? = "stopped", cut: String = "") {
        if (videoId.isEmpty() || durationMs <= 0) return
        // a plugin's episode: the plugin keeps its own Up next (Trakt has no ids for it)
        if (Plugins.ownsId(videoId) && (done || report == "stopped")) Plugins.progress(videoId, if (done) durationMs else ms, durationMs)
        val all = local()
        if (done) localCuts(all, videoId).forEach { all.remove(it) } else all.put(key(videoId, cut), JSONObject().put("p", ms.toDouble() / durationMs).put("ms", ms).put("d", durationMs).put("at", System.currentTimeMillis()))
        // the oldest go first once there are many
        if (all.length() > MAX) all.keys().asSequence().toList().sortedBy { all.optJSONObject(it)?.optLong("at") ?: 0 }
            .take(all.length() - MAX).forEach { all.remove(it) }
        Prefs.setText(KEY, all.toString())
        // the TV home screen's Continue watching row follows the same spot
        if (done) WatchNext.remove(videoId) else WatchNext.progress(item, videoId, ms, durationMs)
        if (done) {
            Prefs.setSet("watched_eps", Prefs.set("watched_eps") + videoId)
            remote = remote - videoId
            remoteCuts = remoteCuts.filterKeys { it != videoId && !it.startsWith("$videoId#") }
        } else if (report != null) Trakt.playing(item, videoId, ms, durationMs, report, cut)
    }

    /** Marked watched by hand: no bar left */
    fun markedWatched(videoId: String) {
        val all = local(); localCuts(all, videoId).forEach { all.remove(it) }; Prefs.setText(KEY, all.toString())
        remote = remote - videoId
        remoteCuts = remoteCuts.filterKeys { it != videoId && !it.startsWith("$videoId#") }
        Prefs.setSet("watched_eps", Prefs.set("watched_eps") + videoId)
        WatchNext.remove(videoId)
    }

    /** Marked watched by mistake: no longer watched */
    fun unmarkedWatched(videoId: String) {
        remoteWatched = remoteWatched - videoId
        Prefs.setSet("watched_eps", Prefs.set("watched_eps") - videoId)
    }

    /** Reads Trakt's watch state from the Marquee server; true when it changed what a page shows */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        if (!MarqueeServer.connected) return@withContext false
        try {
            val base = MarqueeServer.normal(MarqueeServer.address)
            MarqueeServer.http.newCall(Request.Builder().url("$base/trakt/progress").cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
                if (!r.isSuccessful) return@use false
                val j = JSONObject(r.body?.string().orEmpty())
                val spots = mutableMapOf<String, Spot>()
                j.optJSONArray("playback")?.let { a ->
                    for (i in 0 until a.length()) {
                        val o = a.optJSONObject(i) ?: continue
                        val at = try { java.time.Instant.parse(o.optString("pausedAt")).toEpochMilli() } catch (_: Exception) { 0L }
                        spots.putIfAbsent(o.optString("id"), Spot((o.optDouble("progress") / 100).toFloat(), 0, 0, at))
                    }
                }
                val cuts = mutableMapOf<String, Spot>()
                j.optJSONArray("spots")?.let { a ->
                    for (i in 0 until a.length()) {
                        val o = a.optJSONObject(i) ?: continue
                        val d = o.optLong("durationMs"); val ms = o.optLong("ms")
                        if (d <= 0 || ms <= 0) continue
                        val at = try { java.time.Instant.parse(o.optString("at")).toEpochMilli() } catch (_: Exception) { 0L }
                        cuts.putIfAbsent(key(o.optString("id"), o.optString("cut")), Spot((ms.toDouble() / d).toFloat(), ms, d, at))
                    }
                }
                val w = j.optJSONArray("watched")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
                // finished elsewhere since we last looked: this TV's bar for it goes
                val fresh = w - remoteWatched
                if (fresh.isNotEmpty()) {
                    val all = local()
                    fresh.forEach { id -> if (id !in spots) localCuts(all, id).forEach { all.remove(it) } }
                    Prefs.setText(KEY, all.toString())
                }
                val changed = fresh.isNotEmpty() || w != remoteWatched || spots.mapValues { it.value.pct } != remote.mapValues { it.value.pct } ||
                    cuts.mapValues { it.value.ms } != remoteCuts.mapValues { it.value.ms }
                remote = spots
                remoteCuts = cuts
                remoteWatched = w
                changed
            }
        } catch (_: Exception) { false }
    }
}
