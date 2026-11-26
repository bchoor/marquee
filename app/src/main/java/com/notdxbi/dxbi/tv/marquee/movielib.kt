package com.notdxbi.dxbi.tv.marquee

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Bikram's movielib, for films that aren't in Emby yet: its indexers' releases are listed as sources on the
 * title page, and OK on one sends that exact release to movielib's download client. movielib tracks the
 * download and imports it; Emby picks it up from there. The API key is kept on this TV only and is sent
 * as a header, never in a URL.
 */
object movielib {
    const val DEFAULT_SERVER = "https://movielib.home.example.example.com"
    private const val ADDON_PREFIX = "movielib."

    private val JSON = "application/json".toMediaType()
    private val http by lazy { Api.http.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }
    /** A release search asks every indexer live: it can take a minute or more */
    private val slow by lazy { http.newBuilder().readTimeout(150, TimeUnit.SECONDS).build() }

    val server: String get() = normal(Prefs.text("movielib_url").ifEmpty { DEFAULT_SERVER })
    fun normal(u: String) = u.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }
    private val key get() = Prefs.text("movielib_key")
    val enabled get() = Prefs.ready && key.isNotEmpty()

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
                if (r.code == 401) throw ApiError("movielib rejected the API key")
                if (r.code == 404 && path.startsWith("/release")) throw NotInCache()
                if (!r.isSuccessful) throw ApiError("movielib answered ${r.code}")
                if (text.startsWith("[")) JSONArray(text) else JSONObject(text.ifEmpty { "{}" })
            }
        }

    /** Settings: null when the server and key work, else why not */
    suspend fun test(apiKey: String, base: String = server): String? = try {
        val s = call("/system/status", apiKey = apiKey, base = base) as JSONObject
        if (s.optString("appName").isEmpty() && s.optString("version").isEmpty()) "That doesn't look like movielib" else null
    } catch (e: Exception) { e.message ?: "Couldn't reach movielib" }

    /** A film as movielib knows it: its id there (0 when it isn't added) and whether it has a file */
    class Movie(val json: JSONObject) {
        val id get() = json.optInt("id")
        val hasFile get() = json.optBoolean("hasFile")
    }

    /** Looks the film up by IMDb id; null when movielib doesn't know it */
    suspend fun lookup(imdb: String): Movie? {
        val r = call("/movie/lookup/imdb?imdbId=$imdb")
        val o = (r as? JSONObject) ?: (r as? JSONArray)?.optJSONObject(0) ?: return null
        return if (o.optInt("tmdbId") > 0) Movie(o) else null
    }

    /**
     * Adds the film unmonitored and without a search, so nothing downloads until a release is picked;
     * returns its id in movielib. Quality profile and root folder are movielib's first ones.
     */
    suspend fun add(movie: Movie): Int {
        val profile = (call("/qualityprofile") as JSONArray).objects().firstOrNull()?.optInt("id") ?: throw ApiError("movielib has no quality profile")
        val root = (call("/rootfolder") as JSONArray).objects().firstOrNull()?.optString("path") ?: throw ApiError("movielib has no root folder")
        val body = JSONObject(movie.json.toString())
            .put("qualityProfileId", profile)
            .put("rootFolderPath", root)
            .put("monitored", false)
            .put("minimumAvailability", "released")
            .put("addOptions", JSONObject().put("searchForMovie", false).put("monitor", "none"))
        body.remove("id")
        return (call("/movie", "POST", body) as JSONObject).optInt("id").takeIf { it > 0 } ?: throw ApiError("movielib didn't add it")
    }

    /** Takes back a film added only to look at its releases (no files on disk yet, so none are touched) */
    suspend fun remove(id: Int) { call("/movie/$id?deleteFiles=false&addImportExclusion=false", "DELETE") }

    /** The film's releases from every indexer, as sources; ones movielib can't send, or matched to another film, are left out */
    suspend fun releases(movieId: Int): List<Source> =
        (call("/release?movieId=$movieId", long = true) as JSONArray).objects()
            .filter { it.optBoolean("downloadAllowed", true) }
            .filter { r -> r.optJSONArray("rejections").strings().none { it.contains("wrong movie", true) || it.contains("unknown movie", true) } }
            .map { source(it) }

    /** One release written out the way add-ons describe their streams, so the same ranking, cards and filters read it */
    private fun source(r: JSONObject): Source {
        val indexer = r.optString("indexer").ifEmpty { "Indexer" }
        val addon = Addon("movielib://${r.optInt("indexerId")}", JSONObject().put("id", ADDON_PREFIX + r.optInt("indexerId")).put("name", indexer))
        val size = r.optLong("size").takeIf { it > 0 }?.let { "%.2f GB".format(it / 1e9) }.orEmpty()
        val title = r.optString("title")
        val json = JSONObject()
            .put("name", indexer)
            .put("title", listOf(title, size).filter { it.isNotEmpty() }.joinToString("\n"))
            .put("behaviorHints", JSONObject().put("filename", title))
            .put("movielib", JSONObject()
                .put("guid", r.optString("guid"))
                .put("indexerId", r.optInt("indexerId"))
                .put("protocol", r.optString("protocol"))
                .put("seeders", if (r.has("seeders") && !r.isNull("seeders")) r.optInt("seeders") else -1))
        return Source(addon, json)
    }

    fun isRelease(s: Source) = s.addon.id.startsWith(ADDON_PREFIX)
    fun protocol(s: Source) = s.json.optJSONObject("movielib")?.optString("protocol").orEmpty()

    /** Sends that exact release to movielib's download client for its protocol; returns the client's name */
    suspend fun grab(movieId: Int, s: Source): String {
        val r = s.json.optJSONObject("movielib") ?: throw ApiError("not a movielib release")
        call("/release", "POST", JSONObject().put("guid", r.optString("guid")).put("indexerId", r.optInt("indexerId")).put("movieId", movieId))
        // the film is wanted now: movielib keeps it, upgrades aside, and imports what lands
        try {
            val m = call("/movie/$movieId") as JSONObject
            if (!m.optBoolean("monitored")) call("/movie/$movieId", "PUT", m.put("monitored", true))
        } catch (_: Exception) {}
        return clientFor(r.optString("protocol"))
    }

    private suspend fun clientFor(protocol: String): String = try {
        (call("/downloadclient") as JSONArray).objects()
            .filter { it.optBoolean("enable") && it.optString("protocol").equals(protocol, true) }
            .minByOrNull { it.optInt("priority", 1) }?.optString("name").orEmpty().ifEmpty { "your download client" }
    } catch (_: Exception) { "your download client" }
}
