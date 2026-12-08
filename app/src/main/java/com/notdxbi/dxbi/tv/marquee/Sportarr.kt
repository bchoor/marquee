package com.notdxbi.dxbi.tv.marquee

import org.json.JSONObject

/**
 * Sports replay downloads (Bikram, 2026-12-07: "Sportarr on h4ultra"), through your Marquee server, which holds
 * Sportarr's address and key. A SerioussportSync replay is named by its league (the id's prefix, "f1"), its day and
 * its name; the server finds Sportarr's own event for it, lists that event's releases from every indexer (ranked
 * like a film's), and sends the one picked to Sportarr's download client. Sportarr imports it into the Sports
 * library, which Jellyfin reads. The cards, filter and progress line are the film Download's own.
 */
object Sportarr : Arr {
    /** Needs a Marquee server with Sportarr set up; the Play build has no Download button */
    override val enabled get() = Radarr.enabledBuild && MarqueeServer.has("sportarr")
    override val label get() = "Sportarr"
    override val noun get() = "event"

    /** Where a sports download lands, for the Download panel (Bikram, 2026-12-07: "where is it getting downloaded to?") */
    override val destination get() = "${Emby.serverName} · Sports"

    /** Sportarr's event for a replay; null when Sportarr has none for that league and day */
    override suspend fun find(item: Item, key: String): Arr.Found? {
        val day = key
        val league = item.id.substringBefore(':')
        val q = "league=" + enc(league) + "&day=" + enc(day) + "&name=" + enc(item.name)
        val o = try { Radarr.call("/sportarr/event?$q") as JSONObject } catch (e: ApiError) {
            if (e.message.orEmpty().startsWith("Sportarr has no") || e.message.orEmpty().startsWith("Sportarr doesn't follow")) return null else throw e
        }
        return Arr.Found(o.optInt("eventId"), o.optString("title"), o.optBoolean("hasFile"), o.optString("filePath"))
    }

    /**
     * A replay's copy in your library (Bikram, 2026-12-07: "does it show as a source?"): Sportarr's event says which
     * file it imported, and Jellyfin's item for that file plays like a film's library copy. Empty until it's imported.
     */
    suspend fun librarySources(item: Item, day: String): List<Source> {
        if (!enabled) return emptyList()
        val ev = find(item, day)?.takeIf { it.hasFile && it.filePath.isNotEmpty() } ?: return emptyList()
        val file = ev.filePath.substringAfterLast('/').substringBeforeLast('.')
        return Emby.byPath(ev.filePath, listOf(ev.title, item.name, file))
    }

    /** Whether the server can stream a replay's usenet releases through AltMount (it needs Sportarr too) */
    val streamsEnabled get() = MarqueeServer.has("altmount") && MarqueeServer.has("sportarr")

    /**
     * AltMount streams for a replay (Bikram, 2026-12-08): the server turns Sportarr's usenet releases into AltMount play
     * links shaped like an add-on's streams, so they rank and show as USENET cards and OK plays one (nothing is downloaded).
     * The server searches live (a minute or more) and then keeps the answer 10 minutes; empty when Sportarr has no event.
     */
    suspend fun streams(item: Item, day: String): List<Source> = offMain {
        if (!streamsEnabled) return@offMain emptyList()
        val ev = find(item, day) ?: return@offMain emptyList()
        val addon = Addon("altmount://sportarr", JSONObject().put("id", "altmount.sportarr").put("name", "AltMount"))
        (Radarr.call("/sportarr/streams?eventId=${ev.id}", long = true) as JSONObject).optJSONArray("streams").objects()
            .map { Source(addon, it) }.filter { it.url.isNotEmpty() }
    }

    suspend fun hasFile(eventId: Int): Boolean = (Radarr.call("/sportarr/event/$eventId") as JSONObject).optBoolean("hasFile")

    /** The event's releases from every indexer, as sources (a search asks every indexer live: up to a minute or more) */
    override suspend fun releases(id: Int): List<Source> =
        (Radarr.call("/sportarr/releases?event=$id", long = true) as JSONObject).optJSONArray("releases").objects().map { Radarr.source(it) }

    /** Sends that exact release to Sportarr's download client */
    override suspend fun grab(id: Int, s: Source) {
        val r = s.json.optJSONObject("radarr") ?: throw ApiError("not an indexer release")
        Radarr.call("/sportarr/grab", "POST", JSONObject().put("eventId", id).put("guid", r.optString("guid")), long = true)
    }

    /** Where a sent event is, as the film Download's line; done once Sportarr has imported the file */
    override suspend fun progress(id: Int): Radarr.Progress {
        val q = (Radarr.call("/sportarr/queue") as JSONObject).optJSONArray("queue").objects()
        val r = q.firstOrNull { it.optInt("eventId") == id && it.optString("state") != "done" }
        if (r == null) {
            val has = try { hasFile(id) } catch (_: Exception) { false }
            return Radarr.Progress(if (has) "✓ Downloaded · ${Emby.serverName} adds it" else null, has)
        }
        return Radarr.progressOf(r)
    }

    /** Stops the event's download; false when nothing was queued */
    override suspend fun cancel(id: Int): Boolean = (Radarr.call("/sportarr/queue/$id", "DELETE") as JSONObject).optBoolean("removed", true)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}
