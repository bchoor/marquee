package com.notdxbi.dxbi.tv.marquee

import org.json.JSONObject

/**
 * Sports replay downloads (Bikram, 2026-12-07: "sportlib on home-server"), through your Marquee server, which holds
 * sportlib's address and key. A SerioussportSync replay is named by its league (the id's prefix, "f1"), its day and
 * its name; the server finds sportlib's own event for it, lists that event's releases from every indexer (ranked
 * like a film's), and sends the one picked to sportlib's download client. sportlib imports it into the Sports
 * library, which Jellyfin reads. The cards, filter and progress line are the film Download's own.
 */
object sportlib : Arr {
    /** Needs a Marquee server with sportlib set up; the Play build has no Download button */
    override val enabled get() = movielib.enabledBuild && MarqueeServer.has("sportlib")
    override val label get() = "sportlib"
    override val noun get() = "event"

    /** Where a sports download lands, for the Download panel (Bikram, 2026-12-07: "where is it getting downloaded to?") */
    override val destination get() = "${Emby.serverName} · Sports"

    /** sportlib's event for a replay; null when sportlib has none for that league and day */
    override suspend fun find(item: Item, key: String): Arr.Found? {
        val day = key
        val league = item.id.substringBefore(':')
        val q = "league=" + enc(league) + "&day=" + enc(day) + "&name=" + enc(item.name)
        val o = try { movielib.call("/sportlib/event?$q") as JSONObject } catch (e: ApiError) {
            if (e.message.orEmpty().startsWith("sportlib has no") || e.message.orEmpty().startsWith("sportlib doesn't follow")) return null else throw e
        }
        return Arr.Found(o.optInt("eventId"), o.optString("title"), o.optBoolean("hasFile"), o.optString("filePath"))
    }

    /**
     * A replay's copy in your library (Bikram, 2026-12-07: "does it show as a source?"): sportlib's event says which
     * file it imported, and Jellyfin's item for that file plays like a film's library copy. Empty until it's imported.
     */
    suspend fun librarySources(item: Item, day: String): List<Source> {
        if (!enabled) return emptyList()
        val ev = find(item, day)?.takeIf { it.hasFile && it.filePath.isNotEmpty() } ?: return emptyList()
        val file = ev.filePath.substringAfterLast('/').substringBeforeLast('.')
        return Emby.byPath(ev.filePath, listOf(ev.title, item.name, file))
    }

    /** Whether the server can stream a replay's feednet releases through streammount (it needs sportlib too) */
    val streamsEnabled get() = MarqueeServer.has("streammount") && MarqueeServer.has("sportlib")

    /**
     * streammount streams for a replay (Bikram, 2026-12-08): the server turns sportlib's feednet releases into streammount play
     * links shaped like an add-on's streams, so they rank and show as feednet cards and OK plays one (nothing is downloaded).
     * The server searches live (a minute or more) and then keeps the answer 10 minutes; empty when sportlib has no event.
     */
    suspend fun streams(item: Item, day: String): List<Source> = offMain {
        if (!streamsEnabled) return@offMain emptyList()
        val ev = find(item, day) ?: return@offMain emptyList()
        val addon = Addon("streammount://sportlib", JSONObject().put("id", "streammount.sportlib").put("name", "streammount"))
        (movielib.call("/sportlib/streams?eventId=${ev.id}", long = true) as JSONObject).optJSONArray("streams").objects()
            .map { Source(addon, it) }.filter { it.url.isNotEmpty() }
    }

    suspend fun hasFile(eventId: Int): Boolean = (movielib.call("/sportlib/event/$eventId") as JSONObject).optBoolean("hasFile")

    /** The event's releases from every indexer, as sources (a search asks every indexer live: up to a minute or more) */
    override suspend fun releases(id: Int): List<Source> =
        (movielib.call("/sportlib/releases?event=$id", long = true) as JSONObject).optJSONArray("releases").objects().map { movielib.source(it) }

    /** Sends that exact release to sportlib's download client */
    override suspend fun grab(id: Int, s: Source) {
        val r = s.json.optJSONObject("movielib") ?: throw ApiError("not an indexer release")
        movielib.call("/sportlib/grab", "POST", JSONObject().put("eventId", id).put("guid", r.optString("guid")), long = true)
    }

    /** Where a sent event is, as the film Download's line; done once sportlib has imported the file */
    override suspend fun progress(id: Int): movielib.Progress {
        val q = (movielib.call("/sportlib/queue") as JSONObject).optJSONArray("queue").objects()
        val r = q.firstOrNull { it.optInt("eventId") == id && it.optString("state") != "done" }
        if (r == null) {
            val has = try { hasFile(id) } catch (_: Exception) { false }
            return movielib.Progress(if (has) "✓ Downloaded · ${Emby.serverName} adds it" else null, has)
        }
        return movielib.progressOf(r)
    }

    /** Stops the event's download; false when nothing was queued */
    override suspend fun cancel(id: Int): Boolean = (movielib.call("/sportlib/queue/$id", "DELETE") as JSONObject).optBoolean("removed", true)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}
