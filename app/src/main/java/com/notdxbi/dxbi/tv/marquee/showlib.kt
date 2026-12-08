package com.notdxbi.dxbi.tv.marquee

import org.json.JSONObject

/**
 * TV episode downloads (Bikram, 2026-12-08: "pick a release, like films"), through your Marquee server, which holds
 * showlib's address and key. An episode is named by its series' IMDb id, season and number (the video id
 * "tt123:S:E"); the server finds it in showlib (adding the series unmonitored when it's new), lists the episode's
 * releases from every indexer (ranked like a film's), and sends the one picked to showlib's download client. showlib
 * imports it into the TV library, which Jellyfin reads. The cards, filter and progress line are the film Download's own.
 */
object showlib : Arr {
    /** Needs a Marquee server with showlib set up; the Play build has no Download button */
    override val enabled get() = movielib.enabledBuild && MarqueeServer.has("showlib")
    override val label get() = "showlib"
    override val noun get() = "episode"
    override val destination get() = "${Emby.serverName} · TV"

    /** showlib's episode for a video id "tt123:S:E"; null when showlib has none (it doesn't know the series, or the episode) */
    override suspend fun find(item: Item, key: String): Arr.Found? {
        val p = key.split(':')
        if (p.size < 3 || !p[0].startsWith("tt")) return null
        val q = "imdb=" + p[0] + "&season=" + p[p.size - 2] + "&episode=" + p.last()
        val o = try { movielib.call("/showlib/episode?$q") as JSONObject } catch (e: ApiError) {
            val why = e.message.orEmpty()
            if (why.startsWith("showlib has no") || why.startsWith("showlib doesn't know")) return null else throw e
        }
        return Arr.Found(o.optInt("episodeId"), o.optString("title"), o.optBoolean("hasFile"))
    }

    suspend fun hasFile(episodeId: Int): Boolean = (movielib.call("/showlib/episode/$episodeId") as JSONObject).optBoolean("hasFile")

    /** The episode's releases from every indexer, as sources (a search asks every indexer live: up to a minute or more) */
    override suspend fun releases(id: Int): List<Source> =
        (movielib.call("/showlib/releases?episodeId=$id", long = true) as JSONObject).optJSONArray("releases").objects().map { movielib.source(it) }

    /** Sends that exact release to showlib's download client */
    override suspend fun grab(id: Int, s: Source) {
        val r = s.json.optJSONObject("movielib") ?: throw ApiError("not an indexer release")
        movielib.call("/showlib/grab", "POST", JSONObject().put("episodeId", id).put("guid", r.optString("guid"))
            .put("indexerId", r.optInt("indexerId")).put("protocol", r.optString("protocol")), long = true)
    }

    /** Where a sent episode is, as the film Download's line; done once showlib has imported the file */
    override suspend fun progress(id: Int): movielib.Progress {
        val q = (movielib.call("/showlib/queue") as JSONObject).optJSONArray("queue").objects()
        val r = q.firstOrNull { it.optInt("episodeId") == id && it.optString("state") != "done" }
        if (r == null) {
            val has = try { hasFile(id) } catch (_: Exception) { false }
            return movielib.Progress(if (has) "✓ Downloaded · ${Emby.serverName} adds it" else null, has)
        }
        return movielib.progressOf(r)
    }

    /** Stops the episode's download; false when nothing was queued */
    override suspend fun cancel(id: Int): Boolean = (movielib.call("/showlib/queue/$id", "DELETE") as JSONObject).optBoolean("removed", true)
}
