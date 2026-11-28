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
    val enabled get() = token.isNotEmpty() || Api.preview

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
        List("Popular Bollywood", "/discover/movie?with_original_language=hi&sort_by=popularity.desc&vote_count.gte=50", "movie"),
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
        // the emulator walk (debug build, signed out): sample answers from the debug assets, so Discover has posters
        if (Api.preview && token.isEmpty()) return@withContext previewCall(path)
        try {
            val url = API + path + (if ('?' in path) "&" else "?") + "language=en-US"
            val req = request(url, token)
            limit.withPermit {
                http.newCall(req).execute().use { r -> if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()) else null }
            }
        } catch (_: Exception) { null }
    }

    private fun previewCall(path: String): JSONObject? {
        val sample = Api.previewAsset("tmdb-discover.json") ?: return null
        return when {
            path.startsWith("/genre/") -> Api.previewAsset("tmdb-genres.json")
            path.contains("/external_ids") -> JSONObject().put("imdb_id", sample.optJSONObject("imdb")?.optString(path.split('/')[2]).orEmpty())
            path.startsWith("/discover/movie") || path.contains("/recommendations") || path.contains("/similar") -> sample
            else -> null
        }
    }

    /** Every Home row, in order; rows that fail to load are left out */
    suspend fun rows(): kotlin.collections.List<Row> = if (!enabled || (Api.preview && token.isEmpty())) emptyList() else coroutineScope {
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

    private suspend fun items(path: String, type: String): kotlin.collections.List<Item> =
        toItems(call(path)?.optJSONArray("results").objects().map { (if (type == "movie") "movie" else "tv") to it })

    // ---- Search by actor ----

    /**
     * Actors whose name matches the search, each with the films and shows they're in, best known first.
     * A misspelt name ("Varun Shawna") finds nobody as a whole, so each word is tried on its own and the
     * names closest to what was typed are kept.
     */
    suspend fun people(text: String): kotlin.collections.List<Row> = coroutineScope {
        if (!enabled || text.trim().length < 3) return@coroutineScope emptyList()
        suspend fun find(q: String) = call("/search/person?query=${java.net.URLEncoder.encode(q, "UTF-8")}&include_adult=false")
            ?.optJSONArray("results").objects()
            .filter { it.optString("known_for_department") == "Acting" && it.optDouble("popularity", 0.0) >= 0.3 }
        val typed = text.trim().lowercase()
        var found = find(typed)
        if (found.isEmpty()) {
            val words = typed.split(Regex("""\s+""")).filter { it.length >= 3 }
            if (words.size > 1) found = words.map { w -> async { find(w) } }.awaitAll().flatten()
                .distinctBy { it.optInt("id") }
                .sortedWith(compareBy<JSONObject> { -closeness(typed, it.optString("name").lowercase()) }.thenByDescending { it.optDouble("popularity", 0.0) })
                .filter { closeness(typed, it.optString("name").lowercase()) >= 0.5 }
        }
        android.util.Log.i("Marquee", "people \"$typed\": ${found.size} found, ${found.take(3).joinToString { it.optString("name") }}")
        found.take(2).map { p ->
            async {
                val credits = call("/person/${p.optInt("id")}/combined_credits")?.optJSONArray("cast").objects()
                    .filter { it.optString("media_type") in setOf("movie", "tv") }
                    // talk shows and award nights list everyone: keep roles, not appearances
                    .filter { it.optString("media_type") == "movie" || it.optInt("episode_count", 0) >= 3 }
                    .distinctBy { it.optString("media_type") + it.optInt("id") }
                    .sortedByDescending { it.optDouble("popularity", 0.0) }
                    .take(20)
                val items = toItems(credits.map { it.optString("media_type") to it })
                items.takeIf { it.isNotEmpty() }?.let { Row("Starring ${p.optString("name")}", it, kind = "person") }
            }
        }.awaitAll().filterNotNull()
    }

    /** How alike two names are, 0 to 1: the share of letters in matching order (longest common subsequence) */
    private fun closeness(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 1..a.length) for (j in 1..b.length)
            d[i][j] = if (a[i - 1] == b[j - 1]) d[i - 1][j - 1] + 1 else maxOf(d[i - 1][j], d[i][j - 1])
        return d[a.length][b.length].toDouble() / maxOf(a.length, b.length)
    }

    // ---- Discover ----

    /** A genre to filter by: TMDB's id and name */
    class Genre(val id: Int, val name: String)

    private val genreLists = ConcurrentHashMap<String, kotlin.collections.List<Genre>>()

    /** TMDB's genres for movies ("movie") or shows ("tv") */
    suspend fun genres(kind: String): kotlin.collections.List<Genre> = genreLists[kind] ?: (call("/genre/$kind/list")?.optJSONArray("genres").objects()
        .map { Genre(it.optInt("id"), it.optString("name")) }
        .also { if (it.isNotEmpty()) genreLists[kind] = it })

    /** What Discover asks TMDB for; years are inclusive, 0 means open */
    data class Filter(val kind: String = "movie", val genre: Int = 0, val from: Int = 0, val to: Int = 0, val score: Double = 0.0, val sort: String = "popularity.desc", val lang: String = "")

    /** One page of titles that pass the filter, with whether more pages follow */
    /** How many titles the last Discover answer matched in all ("1,240 titles") */
    var lastTotal = 0

    suspend fun discover(f: Filter, page: Int): Pair<kotlin.collections.List<Item>, Boolean> {
        if (!enabled) return emptyList<Item>() to false
        val date = if (f.kind == "movie") "primary_release_date" else "first_air_date"
        val today = java.time.LocalDate.now().toString()
        val sort = when (f.sort) { "date.desc" -> "$date.desc"; else -> f.sort }
        val q = buildString {
            append("/discover/${f.kind}?page=$page&sort_by=$sort&include_adult=false")
            if (f.genre > 0) append("&with_genres=${f.genre}")
            // Bollywood: Hindi-language films
            if (f.lang.isNotEmpty()) append("&with_original_language=${f.lang}")
            if (f.from > 0) append("&$date.gte=${f.from}-01-01")
            append("&$date.lte=${if (f.to > 0) "${f.to}-12-31" else today}")
            if (f.score > 0) append("&vote_average.gte=${f.score}")
            // a score needs enough voters to mean something; "top rated" needs more
            append("&vote_count.gte=${when { f.sort.startsWith("vote_average") -> if (f.kind == "movie") 1000 else 300; f.score > 0 -> 150; else -> 20 }}")
        }
        val j = call(q) ?: return emptyList<Item>() to false
        val items = toItems(j.optJSONArray("results").objects().map { f.kind to it })
        lastTotal = j.optInt("total_results")
        return items to (page < j.optInt("total_pages", 1).coerceAtMost(500))
    }

    /** A title picked to find more like it */
    class Seed(val kind: String, val id: Int, val name: String, val year: String, val poster: String)

    /** A title already open in Marquee (by its IMDb id) as a seed for Like these */
    suspend fun seedFor(imdb: String, type: String): Seed? {
        if (!enabled || !imdb.startsWith("tt")) return null
        val kind = if (type == "movie") "movie" else "tv"
        val r = call("/find/$imdb?external_source=imdb_id")?.optJSONArray(if (kind == "movie") "movie_results" else "tv_results").objects().firstOrNull() ?: return null
        imdbMemory["$kind/${r.optInt("id")}"] = imdb
        return Seed(kind, r.optInt("id"), r.optString(if (kind == "movie") "title" else "name"),
            r.optString(if (kind == "movie") "release_date" else "first_air_date").take(4),
            r.optString("poster_path").let { if (it.isEmpty() || it == "null") "" else IMG + "w185" + it })
    }

    /** Movies and shows whose name matches, most popular first */
    suspend fun findSeeds(text: String): kotlin.collections.List<Seed> {
        if (!enabled || text.isBlank()) return emptyList()
        val q = java.net.URLEncoder.encode(text.trim(), "UTF-8")
        return call("/search/multi?query=$q&include_adult=false")?.optJSONArray("results").objects()
            .filter { it.optString("media_type") in setOf("movie", "tv") }
            .take(10)
            .map { r ->
                val kind = r.optString("media_type")
                Seed(kind, r.optInt("id"), r.optString(if (kind == "movie") "title" else "name"),
                    r.optString(if (kind == "movie") "release_date" else "first_air_date").take(4),
                    r.optString("poster_path").let { if (it.isEmpty() || it == "null") "" else IMG + "w185" + it })
            }
    }

    /**
     * Titles like all the seeds together: each seed's recommendations and similar titles (two pages),
     * ranked by how many seeds point at them, then by how high each seed ranks them. Seeds themselves are left out.
     */
    suspend fun likeThese(seeds: kotlin.collections.List<Seed>, kind: String? = null, lang: String = ""): kotlin.collections.List<Item> = coroutineScope {
        if (!enabled || seeds.isEmpty()) return@coroutineScope emptyList()
        val score = HashMap<String, Double>()
        val hits = HashMap<String, Int>()
        val found = HashMap<String, Pair<String, JSONObject>>()
        val answers = seeds.flatMap { s ->
            listOf("recommendations?page=1", "recommendations?page=2", "similar?page=1").map { tail ->
                async { s to call("/${s.kind}/${s.id}/$tail")?.optJSONArray("results").objects() }
            }
        }.awaitAll()
        val seen = HashMap<Seed, MutableSet<String>>()
        for ((s, results) in answers) {
            val mine = seen.getOrPut(s) { HashSet() }
            results.forEachIndexed { i, r ->
                val k = "${s.kind}/${r.optInt("id")}"
                if (seeds.any { "${it.kind}/${it.id}" == k }) return@forEachIndexed
                found[k] = s.kind to r
                score[k] = (score[k] ?: 0.0) + 1.0 / (i + 2)
                if (mine.add(k)) hits[k] = (hits[k] ?: 0) + 1
            }
        }
        val ranked = found.keys.filter { kind == null || it.startsWith("$kind/") }
            // Bollywood: only Hindi-language titles
            .filter { lang.isEmpty() || found.getValue(it).second.optString("original_language") == lang }
            .sortedWith(compareByDescending<String> { hits[it] ?: 0 }.thenByDescending { score[it] ?: 0.0 })
            .take(60).map { found.getValue(it) }
        toItems(ranked)
    }

    /** TMDB results (each with its kind) as posters, with their IMDb ids; anime and titles with no poster are left out */
    private suspend fun toItems(results: kotlin.collections.List<Pair<String, JSONObject>>): kotlin.collections.List<Item> = coroutineScope {
        results
            // anime stays hidden: Japanese animation is left out of these rows
            .filter { (_, r) -> !(r.optString("original_language") == "ja" && r.optJSONArray("genre_ids")?.let { g -> (0 until g.length()).any { g.optInt(it) == 16 } } == true) }
            .filter { (_, r) -> r.optString("poster_path").let { it.isNotEmpty() && it != "null" } }
            .map { (kind, r) ->
            async {
                val type = if (kind == "movie") "movie" else "series"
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
