package com.notdxbi.dxbi.tv.marquee

import org.json.JSONObject

/**
 * Sports replay downloads (Bikram, 2026-12-07: "sportlib on home-server"), through your Marquee server, which holds
 * sportlib's address and key. A SerioussportSync replay is named by its league (the id's prefix, "f1"), its day and
 * its name; the server finds sportlib's own event for it, lists that event's releases from every indexer (ranked
 * like a film's), and sends the one picked to sportlib's download client. sportlib imports it into the Sports
 * library, which Jellyfin reads. The cards, filter and progress line are the film Download's own.
 */
object sportlib {
    /** Needs a Marquee server with sportlib set up; the Play build has no Download button */
    val enabled get() = movielib.enabledBuild && MarqueeServer.has("sportlib")

    /** Where a sports download lands, for the Download panel (Bikram, 2026-12-07: "where is it getting downloaded to?") */
    val destination get() = "${Emby.serverName} · Sports"

    class Event(val id: Int, val title: String, val hasFile: Boolean, val filePath: String = "")

    /** sportlib's event for a replay; null when sportlib has none for that league and day */
    suspend fun find(item: Item, day: String): Event? {
        val league = item.id.substringBefore(':')
        val q = "league=" + enc(league) + "&day=" + enc(day) + "&name=" + enc(item.name)
        val o = try { movielib.call("/sportlib/event?$q") as JSONObject } catch (e: ApiError) {
            if (e.message.orEmpty().startsWith("sportlib has no") || e.message.orEmpty().startsWith("sportlib doesn't follow")) return null else throw e
        }
        return Event(o.optInt("eventId"), o.optString("title"), o.optBoolean("hasFile"), o.optString("filePath"))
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

    suspend fun hasFile(eventId: Int): Boolean = (movielib.call("/sportlib/event/$eventId") as JSONObject).optBoolean("hasFile")

    /** The event's releases from every indexer, as sources (a search asks every indexer live: up to a minute or more) */
    suspend fun releases(eventId: Int): List<Source> =
        (movielib.call("/sportlib/releases?event=$eventId", long = true) as JSONObject).optJSONArray("releases").objects().map { movielib.source(it) }

    /** Sends that exact release to sportlib's download client */
    suspend fun grab(eventId: Int, s: Source) {
        val r = s.json.optJSONObject("movielib") ?: throw ApiError("not an indexer release")
        movielib.call("/sportlib/grab", "POST", JSONObject().put("eventId", eventId).put("guid", r.optString("guid")), long = true)
    }

    /** Where a sent event is, as the film Download's line; done once sportlib has imported the file */
    suspend fun progress(eventId: Int): movielib.Progress {
        val q = (movielib.call("/sportlib/queue") as JSONObject).optJSONArray("queue").objects()
        val r = q.firstOrNull { it.optInt("eventId") == eventId && it.optString("state") != "done" }
        if (r == null) {
            val has = try { hasFile(eventId) } catch (_: Exception) { false }
            return movielib.Progress(if (has) "✓ Downloaded · ${Emby.serverName} adds it" else null, has)
        }
        return movielib.progressOf(r)
    }

    /** Stops the event's download; false when nothing was queued */
    suspend fun cancel(eventId: Int): Boolean = (movielib.call("/sportlib/queue/$eventId", "DELETE") as JSONObject).optBoolean("removed", true)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}
