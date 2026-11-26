package com.notdxbi.dxbi.tv.marquee

import android.content.Context
import com.notdxbi.dxbi.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Browsing rows from TMDB: trending, popular, top rated and the best of a genre, plus
 * "More like this" for a title. The read token is built into the app (GitHub secret TMDB_TOKEN);
 * without it these rows are simply left out.
 *
 * TMDB lists name titles by TMDB id, while sources, the library and ratings go by IMDb id, so
 * each title's IMDb id is looked up once and kept on the TV (it never changes).
 */
object Tmdb {
    private const val API = "https://api.themoviedb.org/3"
    private const val IMG = "https://image.tmdb.org/t/p/"
    /** The key pasted in Settings (the short API Key or the long Read Access Token), else the one built in */
    private val token get() = Prefs.text("tmdb_key").ifEmpty { BuildConfig.TMDB_TOKEN }
    val enabled get() = token.isNotEmpty()

    /** One lookup with a pasted key (Fight Club), before it's saved: null when it works, else why not */
    suspend fun test(key: String): String? = withContext(Dispatchers.IO) {
        try {
            http.newCall(request("$API/movie/550", key)).execute().use { r ->
                when { r.isSuccessful -> null; r.code == 401 -> "TMDB rejected it"; else -> "TMDB said ${r.code}" }
            }
        } catch (e: Exception) { "couldn't reach TMDB (${e.message})" }
    }

    /** A long token goes in the Authorization header; a short API Key goes in the address */
    private fun request(url: String, key: String): Request =
        if (key.length > 40) Request.Builder().url(url).header("Authorization", "Bearer $key").header("accept", "application/json").build()
        else Request.Builder().url(url + (if ('?' in url) "&" else "?") + "api_key=$key").header("accept", "application/json").build()

    private val http by lazy { Api.http.newBuilder().callTimeout(12, TimeUnit.SECONDS).build() }
    private val limit = Semaphore(8)
    private val imdbMemory = ConcurrentHashMap<String, String>()
    private var cache: android.content.SharedPreferences? = null

    fun init(context: Context) { cache = context.applicationContext.getSharedPreferences("tmdb_ids", Context.MODE_PRIVATE) }

    /** One Home row: its title, the TMDB path, and Stremio's type for it */
    private class List(val title: String, val path: String, val type: String)

    private const val COMEDY = 35
    private val LISTS = listOf(
        List("Trending Movies", "/trending/movie/week", "movie"),
        List("Trending Shows", "/trending/tv/week", "series"),
        List("Best Comedies", discover("movie", COMEDY), "movie"),
        List("Best Comedy Shows", discover("tv", COMEDY), "series"),
        List("Top Rated Movies", "/movie/top_rated", "movie"),
        List("Top Rated Shows", "/tv/top_rated", "series"),
        List("Best Thrillers", discover("movie", 53), "movie"),
        List("Best Sci-Fi", discover("movie", 878), "movie"),
        List("Best Action", discover("movie", 28), "movie"),
        List("Best Crime Shows", discover("tv", 80), "series"),
        List("Best Documentaries", discover("movie", 99), "movie"),
    )

    /** The genre's best by score, among titles enough people rated */
    private fun discover(kind: String, genre: Int) =
        "/discover/$kind?with_genres=$genre&sort_by=vote_average.desc&vote_count.gte=${if (kind == "movie") 2000 else 500}"

    private suspend fun call(path: String): JSONObject? = withContext(Dispatchers.IO) {
        try {
            val url = API + path + (if ('?' in path) "&" else "?") + "language=en-US"
            val req = request(url, token)
            limit.withPermit {
                http.newCall(req).execute().use { r -> if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()) else null }
            }
        } catch (_: Exception) { null }
    }

    /** Every Home row, in order; rows that fail to load are left out */
    suspend fun rows(): kotlin.collections.List<Row> = if (!enabled) emptyList() else coroutineScope {
        LISTS.map { l -> async { items(l.path, l.type).takeIf { it.isNotEmpty() }?.let { Row(l.title, it, kind = l.type) } } }
            .awaitAll().filterNotNull()
    }

    /** Titles TMDB recommends for one title, by its IMDb id */
    suspend fun moreLikeThis(imdb: String, type: String): kotlin.collections.List<Item> {
        if (!enabled || !imdb.startsWith("tt")) return emptyList()
        val found = call("/find/$imdb?external_source=imdb_id") ?: return emptyList()
        val kind = if (type == "movie") "movie" else "tv"
        val id = found.optJSONArray(if (kind == "movie") "movie_results" else "tv_results").objects().firstOrNull()?.optInt("id") ?: return emptyList()
        imdbMemory["$kind/$id"] = imdb
        return items("/$kind/$id/recommendations", type)
    }

    private val tvIds = ConcurrentHashMap<String, Int>()

    /** One season's trailers and teasers on YouTube (trailers first, oldest first), as YouTube ids */
    suspend fun seasonTrailers(imdb: String, season: Int): kotlin.collections.List<String> {
        if (!enabled || !imdb.startsWith("tt") || season < 1) return emptyList()
        val id = tvIds[imdb] ?: call("/find/$imdb?external_source=imdb_id")?.optJSONArray("tv_results").objects().firstOrNull()?.optInt("id")
            ?.also { tvIds[imdb] = it } ?: return emptyList()
        return call("/tv/$id/season/$season/videos?include_video_language=en,null")?.optJSONArray("results").objects()
            .filter { it.optString("site") == "YouTube" && it.optString("type") in setOf("Trailer", "Teaser") && it.optString("key").isNotEmpty() }
            .sortedWith(compareBy({ if (it.optString("type") == "Trailer") 0 else 1 }, { it.optString("published_at") }))
            .map { it.optString("key") }.distinct()
    }

    private suspend fun items(path: String, type: String): kotlin.collections.List<Item> = coroutineScope {
        val kind = if (type == "movie") "movie" else "tv"
        val results = call(path)?.optJSONArray("results").objects()
            // anime stays hidden: Japanese animation is left out of these rows
            .filter { r -> !(r.optString("original_language") == "ja" && r.optJSONArray("genre_ids")?.let { g -> (0 until g.length()).any { g.optInt(it) == 16 } } == true) }
            .filter { it.optString("poster_path").isNotEmpty() }
        results.map { r ->
            async {
                val imdb = imdbOf(kind, r.optInt("id")) ?: return@async null
                val date = r.optString(if (kind == "movie") "release_date" else "first_air_date")
                val vote = r.optDouble("vote_average", 0.0)
                Item(
                    id = imdb,
                    type = type,
                    name = r.optString(if (kind == "movie") "title" else "name"),
                    poster = IMG + "w342" + r.optString("poster_path"),
                    background = r.optString("backdrop_path").takeIf { it.isNotEmpty() && it != "null" }?.let { IMG + "w1280" + it }.orEmpty(),
                    description = r.optString("overview"),
                    year = date.take(4),
                    rating = if (vote > 0) String.format(java.util.Locale.US, "%.1f", vote) else "",
                )
            }
        }.awaitAll().filterNotNull()
    }

    /** A TMDB title's IMDb id: from memory, the TV's cache, or one lookup */
    private suspend fun imdbOf(kind: String, id: Int): String? {
        val key = "$kind/$id"
        imdbMemory[key]?.let { return it }
        cache?.getString(key, null)?.let { imdbMemory[key] = it; return it }
        val tt = call("/$kind/$id/external_ids")?.optString("imdb_id")?.takeIf { it.startsWith("tt") } ?: return null
        imdbMemory[key] = tt
        cache?.edit()?.putString(key, tt)?.apply()
        return tt
    }
}
