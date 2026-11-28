package com.notdxbi.dxbi.tv.marquee

import com.notdxbi.dxbi.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Bikram's Radarr, for films that aren't in Emby yet: its indexers' releases are listed as sources on the
 * title page, and OK on one sends that exact release to Radarr's download client. Radarr tracks the
 * download and imports it; Emby picks it up from there. The API key is kept on this TV only and is sent
 * as a header, never in a URL.
 */
object Radarr {
    const val DEFAULT_SERVER = BuildConfig.RADARR_DEFAULT
    private const val ADDON_PREFIX = "radarr."

    private val JSON = "application/json".toMediaType()
    private val http by lazy { Api.http.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }
    /** A release search asks every indexer live: it can take a minute or more */
    private val slow by lazy { http.newBuilder().readTimeout(150, TimeUnit.SECONDS).build() }

    val server: String get() = normal(Prefs.text("radarr_url").ifEmpty { DEFAULT_SERVER })
    fun normal(u: String) = u.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }
    private val key get() = Prefs.text("radarr_key")
    /** The Play build has no Download button */
    val enabled get() = !BuildConfig.PLAY && Prefs.ready && key.isNotEmpty()

    class NotInCache : Exception("the search expired")

    private suspend fun call(path: String, method: String = "GET", body: Any? = null, long: Boolean = false, apiKey: String = key, base: String = server): Any =
        withContext(Dispatchers.IO) {
            val b = Request.Builder().url(base.trimEnd('/') + "/api/v3" + path)
                .header("X-Api-Key", apiKey)
                .header("Accept", "application/json")
            val payload = body?.toString()?.toRequestBody(JSON)
            when (method) {
                "POST" -> b.post(payload ?: "{}".toRequestBody(JSON))
                "PUT" -> b.put(payload ?: "{}".toRequestBody(JSON))
                "DELETE" -> b.delete()
            }
            (if (long) slow else http).newCall(b.build()).execute().use { r ->
                val text = r.body?.string().orEmpty().trim()
                if (r.code == 401) throw ApiError("Radarr rejected the API key")
                if (r.code == 404 && path.startsWith("/release")) throw NotInCache()
                if (!r.isSuccessful) {
                    // Radarr says why in the body: a list of {propertyName, errorMessage} or {message}
                    val why = try {
                        if (text.startsWith("[")) JSONArray(text).optJSONObject(0)?.optString("errorMessage")
                        else JSONObject(text).optString("message")
                    } catch (_: Exception) { null }?.trim()?.takeIf { it.isNotEmpty() }
                    throw ApiError(why?.let { "Radarr: $it" } ?: "Radarr answered ${r.code}")
                }
                if (text.startsWith("[")) JSONArray(text) else JSONObject(text.ifEmpty { "{}" })
            }
        }

    /** Settings: null when the server and key work, else why not */
    suspend fun test(apiKey: String, base: String = server): String? = try {
        val s = call("/system/status", apiKey = apiKey, base = base) as JSONObject
        if (s.optString("appName").isEmpty() && s.optString("version").isEmpty()) "That doesn't look like Radarr" else null
    } catch (e: Exception) { e.message ?: "Couldn't reach Radarr" }

    /** What Radarr is downloading now: movie id → film title (for the "ready to watch" note) */
    suspend fun queuedTitles(): Map<Int, String> {
        val q = call("/queue?pageSize=100&includeMovie=true") as JSONObject
        return q.optJSONArray("records").objects().filter { it.optInt("movieId") > 0 }.associate { r ->
            r.optInt("movieId") to (r.optJSONObject("movie")?.optString("title")?.ifEmpty { null } ?: r.optString("title"))
        }
    }

    suspend fun hasFile(movieId: Int): Boolean = (call("/movie/$movieId") as JSONObject).optBoolean("hasFile")

    /** A film as Radarr knows it: its id there (0 when it isn't added) and whether it has a file */
    class Movie(val json: JSONObject) {
        val id get() = json.optInt("id")
        val hasFile get() = json.optBoolean("hasFile")
    }

    /** Looks the film up by IMDb id; null when Radarr doesn't know it */
    suspend fun lookup(imdb: String): Movie? {
        val r = call("/movie/lookup/imdb?imdbId=$imdb")
        val o = (r as? JSONObject) ?: (r as? JSONArray)?.optJSONObject(0) ?: return null
        val tmdb = o.optInt("tmdbId")
        if (tmdb <= 0) return null
        // the lookup never says whether the film is already added (its id is always empty, Radarr 7),
        // so ask the library: adding a film that is already there is refused with a 400
        if (o.optInt("id") <= 0) (call("/movie?tmdbId=$tmdb") as? JSONArray)?.optJSONObject(0)?.let { return Movie(it) }
        return Movie(o)
    }

    /**
     * Adds the film unmonitored and without a search, so nothing downloads until a release is picked;
     * returns its id in Radarr. Quality profile and root folder are Radarr's first ones.
     */
    suspend fun add(movie: Movie): Int {
        val profile = (call("/qualityprofile") as JSONArray).objects().firstOrNull()?.optInt("id") ?: throw ApiError("Radarr has no quality profile")
        val root = (call("/rootfolder") as JSONArray).objects().firstOrNull()?.optString("path") ?: throw ApiError("Radarr has no root folder")
        val body = JSONObject(movie.json.toString())
            .put("qualityProfileId", profile)
            .put("rootFolderPath", root)
            .put("monitored", false)
            .put("minimumAvailability", "released")
            .put("addOptions", JSONObject().put("searchForMovie", false).put("monitor", "none"))
        body.remove("id")
        return (call("/movie", "POST", body) as JSONObject).optInt("id").takeIf { it > 0 } ?: throw ApiError("Radarr didn't add it")
    }

    /** Takes back a film added only to look at its releases (no files on disk yet, so none are touched) */
    suspend fun remove(id: Int) { call("/movie/$id?deleteFiles=false&addImportExclusion=false", "DELETE") }

    /** The film's releases from every indexer, as sources; ones Radarr can't send, or matched to another film, are left out */
    suspend fun releases(movieId: Int): List<Source> =
        (call("/release?movieId=$movieId", long = true) as JSONArray).objects()
            .filter { it.optBoolean("downloadAllowed", true) }
            .filter { r -> r.optJSONArray("rejections").strings().none { it.contains("wrong movie", true) || it.contains("unknown movie", true) } }
            .map { source(it) }

    /** One release written out the way add-ons describe their streams, so the same ranking, cards and filters read it */
    private fun source(r: JSONObject): Source {
        val indexer = r.optString("indexer").ifEmpty { "Indexer" }
        val addon = Addon("radarr://${r.optInt("indexerId")}", JSONObject().put("id", ADDON_PREFIX + r.optInt("indexerId")).put("name", indexer))
        val size = r.optLong("size").takeIf { it > 0 }?.let { "%.2f GB".format(it / 1e9) }.orEmpty()
        val title = r.optString("title")
        val json = JSONObject()
            .put("name", indexer)
            .put("title", listOf(title, size).filter { it.isNotEmpty() }.joinToString("\n"))
            .put("behaviorHints", JSONObject().put("filename", title))
            .put("radarr", JSONObject()
                .put("guid", r.optString("guid"))
                .put("indexerId", r.optInt("indexerId"))
                .put("protocol", r.optString("protocol"))
                .put("seeders", if (r.has("seeders") && !r.isNull("seeders")) r.optInt("seeders") else -1))
        return Source(addon, json)
    }

    fun isRelease(s: Source) = s.addon.id.startsWith(ADDON_PREFIX) || s.json.has("push")
    fun protocol(s: Source) = s.json.optJSONObject("radarr")?.optString("protocol").orEmpty()

    private val HASH = Regex("""(?<![0-9a-fA-F])([0-9a-fA-F]{40})(?![0-9a-fA-F])""")

    /** A torrent's info hash: the add-on's own field, else the one in a debrid link (Torrentio's /resolve/…/<hash>/…) */
    fun hash(s: Source): String? =
        s.json.optString("infoHash").takeIf { it.length == 40 }?.lowercase()
            ?: s.url.takeIf { "/resolve/" in it }?.let { HASH.find(it.substringAfter("/resolve/")) }?.groupValues?.get(1)?.lowercase()

    /**
     * An add-on's torrent stream (Torrentio) as a release Radarr can take at once: no indexer search, the
     * magnet goes to the torrent download client (rdt-client fetches it through Real-Debrid). The card
     * stays the add-on's, so it ranks, filters and reads as on the play list.
     */
    fun fromStream(s: Source): Source? {
        val h = hash(s) ?: return null
        val text = s.json.optString("title").ifEmpty { s.json.optString("description") }
        // the torrent's name is the first line; a pack's file name follows on the next
        val name = text.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("👤") && !it.startsWith("💾") }
            ?.ifEmpty { null } ?: s.fileName.ifEmpty { return null }
        val magnet = "magnet:?xt=urn:btih:$h&dn=" + java.net.URLEncoder.encode(name, "UTF-8")
        val json = JSONObject(s.json.toString()).put("push", JSONObject().put("title", name).put("magnet", magnet))
        return Source(s.addon, json)
    }

    /** Hands an add-on's torrent straight to Radarr, which sends it to its torrent client; returns the client's name */
    suspend fun push(movieId: Int, s: Source): String {
        val p = s.json.optJSONObject("push") ?: throw ApiError("not a torrent")
        // the film must be wanted, or Radarr turns a pushed release down
        monitor(movieId)
        val body = JSONObject()
            .put("title", p.optString("title"))
            .put("downloadUrl", p.optString("magnet"))
            .put("magnetUrl", p.optString("magnet"))
            .put("infoHash", p.optString("magnet").substringAfter("btih:").substringBefore('&'))
            .put("protocol", "torrent")
            .put("movieId", movieId)
            .put("indexer", s.addon.name)
            .put("publishDate", java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date()))
        val r = call("/release/push", "POST", body)
        val got = (r as? JSONArray)?.optJSONObject(0) ?: (r as? JSONObject)
        if (got?.optBoolean("rejected") == true) {
            val why = got.optJSONArray("rejections")?.let { a -> (0 until a.length()).mapNotNull { i -> (a.opt(i) as? String) ?: (a.opt(i) as? JSONObject)?.optString("reason") } }.orEmpty()
            throw ApiError(why.firstOrNull { it.isNotEmpty() } ?: "Radarr turned it down")
        }
        return clientFor("torrent")
    }

    private suspend fun monitor(movieId: Int) {
        try {
            val m = call("/movie/$movieId") as JSONObject
            if (!m.optBoolean("monitored")) call("/movie/$movieId", "PUT", m.put("monitored", true))
        } catch (_: Exception) {}
    }

    /** Sends that exact release to Radarr's download client for its protocol; returns the client's name */
    suspend fun grab(movieId: Int, s: Source): String {
        val r = s.json.optJSONObject("radarr") ?: throw ApiError("not a Radarr release")
        call("/release", "POST", JSONObject().put("guid", r.optString("guid")).put("indexerId", r.optInt("indexerId")).put("movieId", movieId))
        // the film is wanted now: Radarr keeps it, upgrades aside, and imports what lands
        monitor(movieId)
        return clientFor(r.optString("protocol"))
    }

    // ---- films sent from this TV: only these are ever asked about (Bikram: no calls for every film) ----
    private fun sentList() = try { JSONObject(Prefs.text("radarr_sent").ifEmpty { "{}" }) } catch (_: Exception) { JSONObject() }
    /** The Radarr id of a film sent from this TV, or 0 */
    fun sentId(imdb: String) = sentList().optInt(imdb)
    fun markSent(imdb: String, movieId: Int) = Prefs.setText("radarr_sent", sentList().put(imdb, movieId).toString())
    fun forget(imdb: String) = Prefs.setText("radarr_sent", sentList().apply { remove(imdb) }.toString())

    /**
     * Where a sent film is: "Downloading 42% · 12 min left · rdt-client", "Queued in NZBGet", "Importing…",
     * or null once it has left the queue. [done] is true when Radarr has the file.
     */
    class Progress(val line: String?, val done: Boolean, val pct: Int = -1)
    suspend fun progress(movieId: Int): Progress {
        val q = call("/queue?movieIds=$movieId&pageSize=5") as JSONObject
        val r = q.optJSONArray("records").objects().firstOrNull { it.optInt("movieId") == movieId }
        if (r == null) {
            val has = try { (call("/movie/$movieId") as JSONObject).optBoolean("hasFile") } catch (_: Exception) { false }
            return Progress(if (has) "✓ Downloaded · ${Emby.serverName} adds it shortly" else null, has)
        }
        val size = r.optDouble("size", 0.0)
        val left = r.optDouble("sizeleft", 0.0)
        val pct = if (size > 0) (((size - left) / size) * 100).toInt().coerceIn(0, 100) else 0
        val client = r.optString("downloadClient")
        val state = r.optString("trackedDownloadState")
        val status = r.optString("status")
        val eta = r.optString("timeleft").takeIf { it.isNotEmpty() && it != "null" }?.let { t ->
            // "00:12:34" or "1.02:03:04"
            val p = t.split(':', '.').mapNotNull { it.toIntOrNull() }
            when {
                p.size >= 4 -> "${p[0]} d ${p[1]} h left"
                p.size == 3 && p[0] > 0 -> "${p[0]} h ${p[1]} min left"
                p.size == 3 -> "${maxOf(1, p[1])} min left"
                else -> null
            }
        }
        // the client's own speed: its time left is what's left at the speed it's getting now
        val speed = r.optString("timeleft").takeIf { it.isNotEmpty() && it != "null" }?.let { t ->
            val days = if ('.' in t.substringBefore(':')) t.substringBefore('.').toIntOrNull() ?: 0 else 0
            val hms = t.substringAfter('.', t).takeIf { '.' in t.substringBefore(':') } ?: t
            val p = hms.split(':').mapNotNull { it.substringBefore('.').toIntOrNull() }
            val secs = days * 86400L + if (p.size == 3) p[0] * 3600L + p[1] * 60L + p[2] else 0L
            if (secs > 0 && left > 0) { lastSpeed = left / secs; speedName(left / secs) } else null
        }
        var bar = -1
        val line = when {
            state.equals("importPending", true) || state.equals("importing", true) -> "📥 Importing into your library…"
            status.equals("warning", true) || state.equals("failedPending", true) -> "⚠ Download stalled in ${client.ifEmpty { "the client" }} · ✕ to stop it"
            status.equals("queued", true) || (pct == 0 && left >= size) -> "⏳ Queued in ${client.ifEmpty { "the download client" }}"
            status.equals("completed", true) -> "📥 Downloaded · importing…"
            else -> { bar = pct; "⬇ " + listOfNotNull("Downloading $pct%", speed, eta, client.ifEmpty { null }).joinToString(" · ") }
        }
        return Progress(line, false, bar)
    }

    /**
     * Stops a film's download: takes it out of Radarr's queue and out of the download client, and puts that
     * release on Radarr's blocklist so it isn't picked again. Returns false when nothing was queued.
     */
    suspend fun cancel(movieId: Int): Boolean {
        val q = call("/queue?movieIds=$movieId&pageSize=20") as JSONObject
        val ids = q.optJSONArray("records").objects().filter { it.optInt("movieId") == movieId }.map { it.optInt("id") }
        for (id in ids) call("/queue/$id?removeFromClient=true&blocklist=true", "DELETE")
        return ids.isNotEmpty()
    }

    /** Deletes the film's files from disk through Radarr (for a redownload); the film stays in Radarr */
    suspend fun dropFiles(movieId: Int) {
        val files = call("/moviefile?movieId=$movieId") as JSONArray
        for (f in files.objects()) call("/moviefile/${f.optInt("id")}", "DELETE")
    }

    /** The last speed a download ran at on this TV (bytes a second), for the picker's time estimates */
    var lastSpeed: Double
        get() = Prefs.text("dl_speed").toDoubleOrNull() ?: 0.0
        set(v) { if (v > 0) Prefs.setText("dl_speed", v.toLong().toString()) }

    /** "~25 min", "~2 h 10 min": how long [bytes] takes at the last speed seen; "" before any download */
    fun estimate(bytes: Double): String {
        val bps = lastSpeed.takeIf { it > 0 } ?: return ""
        if (bytes <= 0) return ""
        val min = maxOf(1, (bytes / bps / 60).toInt())
        return if (min >= 60) "~${min / 60} h ${min % 60} min" else "~$min min"
    }

    /** Where a release downloads from, as the picker's badge: Usenet, a torrent Real-Debrid has cached, or a slow torrent */
    enum class Kind(val label: String) { USENET("USENET"), CACHED("TORRENT · instant"), TORRENT("TORRENT · slow") }
    fun kind(s: Source): Kind = when {
        protocol(s).equals("usenet", true) -> Kind.USENET
        s.json.has("push") && s.instant -> Kind.CACHED
        else -> Kind.TORRENT
    }

    private val DISC = Regex("""\.(m2ts|iso)\b|\bBDMV\b|\bCOMPLETE[ ._-]?(UHD[ ._-]?)?BLU-?RAY\b|\bBD(25|50|66|100)\b|\bDISC\b|\bFULL[ ._-]?DISC\b""", RegexOption.IGNORE_CASE)
    /** A disc image (BDMV folders, m2ts, ISO): Emby and the TV can't play it as one film file */
    fun disc(s: Source) = DISC.containsMatchIn(s.fileName + "\n" + s.json.optString("title"))

    /** 12.4 MB/s, 850 KB/s */
    private fun speedName(bytesPerSec: Double): String = when {
        bytesPerSec >= 1e6 -> String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSec / 1e6)
        else -> "${maxOf(1, (bytesPerSec / 1e3).toInt())} KB/s"
    }

    private suspend fun clientFor(protocol: String): String = try {
        (call("/downloadclient") as JSONArray).objects()
            .filter { it.optBoolean("enable") && it.optString("protocol").equals(protocol, true) }
            .minByOrNull { it.optInt("priority", 1) }?.optString("name").orEmpty().ifEmpty { "your download client" }
    } catch (_: Exception) { "your download client" }
}
