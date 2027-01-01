package dev.icaruslab.marquee.marquee

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import timber.log.Timber

/**
 * Browsing rows from TMDB: trending, popular, top rated and the best of a genre, plus
 * "More like this" for a title. Through your Marquee server when one is set (it holds the key), else
 * with the key typed in Settings; with neither, these rows are simply left out. No key is built in.
 *
 * TMDB lists name titles by TMDB id, while sources, the library and ratings go by IMDb id, so
 * each title's IMDb id is looked up once and kept on the TV (it never changes).
 */
object Tmdb {
    private const val API = "https://api.themoviedb.org/3"
    private const val IMG = "https://image.tmdb.org/t/p/"
    /** The key pasted in Settings (the short API Key or the long Read Access Token), else the one built in */
    private val token get() = Prefs.text("tmdb_key").ifEmpty { Keys.tmdb }
    /** marquee-server's /tmdb/3 pass-through: only for a build without a key of its own */
    private val viaServer get() = MarqueeServer.connected && token.isEmpty()
    val enabled get() = token.isNotEmpty() || viaServer || Api.preview || sampleOnly
    /** Debug builds, "testTmdbSample": TMDB answers come from the debug sample even with a key built in (search-cue.sh) */
    val sampleOnly get() = dev.icaruslab.marquee.BuildConfig.DEBUG && Prefs.text("test_tmdb_sample") == "1"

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

    private suspend fun call(path: String): JSONObject? = withContext(Dispatchers.IO) {
        // C8 check (debug builds): which TMDB paths are asked, without their query
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) Timber.tag("MarqueeCalls").i("tmdb ${path.substringBefore('?')}")
        // the emulator walk (debug build, signed out): sample answers from the debug assets, so Discover has posters
        if ((Api.preview && token.isEmpty() && !viaServer) || sampleOnly) return@withContext previewCall(path)
        val tail = path + (if ('?' in path) "&" else "?") + "language=en-US"
        // the server first (the key stays there); the key typed on this TV only when there's no server or it can't answer
        if (viaServer) get(Request.Builder().url(MarqueeServer.normal(MarqueeServer.address) + "/tmdb/3" + tail).header("accept", "application/json").build())
            ?.let { return@withContext it }
        if (token.isEmpty()) null else get(request(API + tail, token))
    }

    private suspend fun get(req: Request): JSONObject? = try {
        limit.withPermit {
            http.newCall(req).execute().use { r -> if (r.isSuccessful) JSONObject(r.body?.string().orEmpty()) else null }
        }
    } catch (err: Exception) { LogFile.failed("Tmdb.get", err); null } // why: no answer leaves this part out; the screen shows what it has

    private fun previewCall(path: String): JSONObject? {
        val sample = Api.previewAsset("tmdb-discover.json") ?: return null
        return when {
            path.startsWith("/genre/") -> Api.previewAsset("tmdb-genres.json")
            // the sample person's own IMDb id (Trakt's people calls take it)
            Regex("^/person/\\d+/external_ids$").matches(path) -> JSONObject().put("imdb_id", "nm3918035")
            path.contains("/external_ids") -> JSONObject().put("imdb_id", sample.optJSONObject("imdb")?.optString(path.split('/')[2]).orEmpty())
            // films and shows alike (the same sample), so Discover's count shows both kinds were asked for
            path.startsWith("/discover/") || path.contains("/recommendations") || path.contains("/similar") -> sample
            // a show's id and one season's episodes (the card check's episode scores)
            // a person: one name search answer and their credits (the Search screen's person rows)
            path.startsWith("/search/person") -> Api.previewAsset("tmdb-person.json")?.optJSONObject("search")
            // Search's suggestions: the sample person, then sample films and shows whose name holds the letters typed
            path.startsWith("/search/multi") -> {
                val q = java.net.URLDecoder.decode(path.substringAfter("query=").substringBefore('&'), "UTF-8").lowercase()
                val out = org.json.JSONArray()
                Api.previewAsset("tmdb-person.json")?.optJSONObject("search")?.optJSONArray("results").objects()
                    .filter { q in it.optString("name").lowercase() }.forEach { out.put(JSONObject(it.toString()).put("media_type", "person")) }
                sample.optJSONArray("results").objects().filter { q in it.optString("title").lowercase() }
                    .forEachIndexed { i, r -> out.put(JSONObject(r.toString()).put("media_type", if (i % 2 == 0) "movie" else "tv")) }
                JSONObject().put("results", out)
            }
            path.matches(Regex("^/person/\\d+/combined_credits$")) -> Api.previewAsset("tmdb-person.json")?.let { it.optJSONObject("credits_" + path.split('/')[2]) ?: it.optJSONObject("credits") }
            // a person's own page: their details by id (cast-profile checks: an actor, a director, an actor who directed)
            path.matches(Regex("^/person/\\d+$")) -> Api.previewAsset("tmdb-person.json")?.optJSONObject("details")?.optJSONObject(path.split('/')[2])
            // a season's trailers (debug sample: two seasons have some, one with a teaser)
            Regex("^/tv/\\d+/season/\\d+/videos$").matches(path.substringBefore('?')) ->
                Api.previewAsset("tmdb-videos.json")?.optJSONArray(path.substringBefore('?').split('/')[4])?.let { JSONObject().put("results", it) }
            path.startsWith("/find/") -> JSONObject().put("tv_results", org.json.JSONArray().put(JSONObject().put("id", 1396)))
                .put("movie_results", org.json.JSONArray().put(JSONObject().put("id", 693134)))
            // a film's story and cast (cast-profile checks: the faces that open the person's page)
            Regex("^/movie/\\d+$").matches(path.substringBefore('?')) -> Api.previewAsset("tmdb-person.json")?.optJSONObject("movie")
            Regex("^/tv/\\d+/season/\\d+$").matches(path.substringBefore('?')) -> Api.previewAsset("tmdb-season.json")
            else -> null
        }
    }

    /** A film or show by its IMDb id, as a card to open (Search's character suggestions), or null when TMDB has neither */
    suspend fun title(imdb: String): Item? = offMain {
        if (!enabled || !imdb.startsWith("tt")) return@offMain null
        val found = call("/find/$imdb?external_source=imdb_id") ?: return@offMain null
        val (kind, r) = listOf("tv", "movie").firstNotNullOfOrNull { k -> found.optJSONArray("${k}_results").objects().firstOrNull()?.let { k to it } } ?: return@offMain null
        val poster = r.optString("poster_path").takeIf { it.isNotEmpty() && it != "null" }?.let { IMG + "w342" + it }.orEmpty()
        Item(id = imdb, type = if (kind == "movie") "movie" else "series", name = r.optString(if (kind == "movie") "title" else "name"),
            poster = poster, background = r.optString("backdrop_path").takeIf { it.isNotEmpty() && it != "null" }?.let { IMG + "w1280" + it }.orEmpty(),
            description = r.optString("overview"), year = r.optString(if (kind == "movie") "release_date" else "first_air_date").take(4))
    }

    /** Titles TMDB recommends for one title, by its IMDb id, films and shows mixed */
    suspend fun moreLikeThis(imdb: String, type: String): kotlin.collections.List<Item> = offMain {
        if (!enabled || !imdb.startsWith("tt")) return@offMain emptyList()
        val found = call("/find/$imdb?external_source=imdb_id") ?: return@offMain emptyList()
        val kind = if (type == "movie") "movie" else "tv"
        val id = found.optJSONArray(if (kind == "movie") "movie_results" else "tv_results").objects().firstOrNull()?.optInt("id") ?: return@offMain emptyList()
        imdbMemory["$kind/$id"] = imdb
        val same = async { items("/$kind/$id/recommendations", type) }
        val other = async { otherKind(kind, id) }
        // films and shows mixed: the other kind's closest titles woven in near the top, one after each of the first ones
        val (a, b) = same.await() to other.await()
        return@offMain (0 until maxOf(a.size, b.size)).flatMap { i -> listOfNotNull(a.getOrNull(i), b.getOrNull(i)) }
    }

    /**
     * The other kind's titles (a film's shows, a show's films) found under at least [SHARED] of this title's TMDB
     * keywords, the most found first. TMDB's recommendations stay inside one kind; the keywords cross over. Each
     * keyword is asked on its own, so a rare one (a place, a name) counts as much as a common one.
     */
    private suspend fun otherKind(kind: String, id: Int): kotlin.collections.List<Item> = coroutineScope {
        val mine = call("/$kind/$id/keywords")?.optJSONArray(if (kind == "movie") "keywords" else "results").objects().map { it.optInt("id") }.take(KEYWORDS_MAX)
        if (mine.size < SHARED) return@coroutineScope emptyList()
        val other = if (kind == "movie") "tv" else "movie"
        val found = mine.map { k -> async { call("/discover/$other?with_keywords=$k&sort_by=popularity.desc")?.optJSONArray("results").objects() } }.awaitAll().flatten()
        val hits = found.groupingBy { it.optInt("id") }.eachCount()
        toItems(found.distinctBy { it.optInt("id") }.filter { (hits[it.optInt("id")] ?: 0) >= SHARED }
            .sortedByDescending { hits[it.optInt("id")] ?: 0 }.take(OTHER_MAX).map { other to it })
    }

    /** Keywords a title of the other kind must share to count as like this one, how many keywords are asked, how many such titles at most */
    private const val SHARED = 4
    private const val KEYWORDS_MAX = 30
    private const val OTHER_MAX = 6

    private val tvIds = ConcurrentHashMap<String, Int>()

    private val titleTrailers = ConcurrentHashMap<String, String>()

    /**
     * A film's or show's own official trailer on YouTube: in the
     * title's own language first (a Hindi film's in Hindi), else English; official before fan uploads; the oldest
     * first, so a re-release or a later season's trailer never stands for the title. "" when TMDB has none.
     */
    // ---- Collections ([Collections]) ----

    /** One TMDB collection (name, story, pictures, its films), null when TMDB can't answer */
    suspend fun collection(id: Int): JSONObject? = if (!enabled) null else call("/collection/$id")

    /** The TMDB ids of the films on one page of a film list ("popular", "top_rated", "now_playing"), null when no answer */
    suspend fun filmList(list: String, page: Int): kotlin.collections.List<Int>? =
        if (!enabled) null else call("/movie/$list?page=$page")?.let { j -> j.optJSONArray("results").objects().map { it.optInt("id") } }

    /** The collection a film belongs to: 0 when none, null when no answer */
    suspend fun collectionOf(film: Int): Int? =
        if (!enabled) null else call("/movie/$film")?.let { it.optJSONObject("belongs_to_collection")?.optInt("id") ?: 0 }

    suspend fun searchCollections(q: String): kotlin.collections.List<JSONObject> =
        if (!enabled) emptyList() else call("/search/collection?query=" + java.net.URLEncoder.encode(q, "UTF-8").replace("+", "%20"))
            ?.optJSONArray("results").objects()

    /** A film's IMDb id by its TMDB id: "" when TMDB has none for it, null when TMDB didn't answer */
    suspend fun filmImdb(film: Int): String? = imdbOf("movie", film) ?: call("/movie/$film/external_ids")?.let { "" }

    /** A TMDB collection's pictures (wide, then poster), for a Collections tile: null when TMDB can't answer */
    suspend fun collectionArt(id: String): Pair<String, String>? = if (!enabled) null else offMain {
        val j = call("/collection/$id") ?: return@offMain null
        fun pic(key: String, size: String) = j.optString(key).takeIf { it.startsWith("/") }?.let { IMG + size + it }.orEmpty()
        (pic("backdrop_path", "w780") to pic("poster_path", "w342")).takeIf { it.first.isNotEmpty() || it.second.isNotEmpty() }
    }

    suspend fun trailer(imdb: String, type: String): String = offMain {
        val key = "$type/$imdb"
        titleTrailers[key]?.let { return@offMain it }
        if (!enabled || !imdb.startsWith("tt")) return@offMain ""
        val kind = if (type == "movie") "movie" else "tv"
        val id = call("/find/$imdb?external_source=imdb_id")?.optJSONArray(if (kind == "movie") "movie_results" else "tv_results")
            .objects().firstOrNull()?.optInt("id") ?: return@offMain ""
        val lang = call("/$kind/$id")?.optString("original_language").orEmpty().ifEmpty { "en" }
        val found = (call("/$kind/$id/videos?include_video_language=$lang,en") ?: return@offMain "").optJSONArray("results").objects()
            .filter { it.optString("site") == "YouTube" && it.optString("type") == "Trailer" && it.optString("key").isNotEmpty() }
            .sortedWith(compareBy({ if (it.optString("iso_639_1") == lang) 0 else 1 }, { if (it.optBoolean("official")) 0 else 1 }, { it.optString("published_at") }))
            .firstOrNull()?.optString("key").orEmpty()
        titleTrailers[key] = found
        found
    }

    /** One person in a title's credits: name, who they play (or their job), their photo, and how often (a show) */
    data class Person(val name: String, val role: String, val photo: String, val id: Int = 0)

    /** A title's (or an episode's) story and people from TMDB, for its page */
    class About(val overview: String, val tagline: String, val cast: kotlin.collections.List<Person>,
                val directors: kotlin.collections.List<String>, val writers: kotlin.collections.List<String>,
                val creators: kotlin.collections.List<String>, val guests: kotlin.collections.List<Person>, val language: String = "",
                /** The people behind it, each with their part as [Person.role] ("Directed by", "Written by", ...), in that order */
                val crew: kotlin.collections.List<Person> = emptyList(),
                /** The studios or networks behind it, the one it aired on first, then who produced it */
                val studios: kotlin.collections.List<String> = emptyList())

    private val abouts = ConcurrentHashMap<String, About>()

    /**
     * The full overview, tagline, cast (in billing order, up to 20) and crew of a film or show, by IMDb id; with
     * [season] and [episode] that episode's own overview, guest stars and crew. One TMDB call each, kept. Null without TMDB.
     */
    suspend fun about(imdb: String, type: String, season: Int = 0, episode: Int = 0): About? = offMain {
        if (!enabled || !imdb.startsWith("tt")) return@offMain null
        val key = "$type/$imdb/$season/$episode"
        abouts[key]?.let { return@offMain it }
        val kind = if (type == "movie") "movie" else "tv"
        val id = (if (kind == "tv") tvIds[imdb] else null) ?: call("/find/$imdb?external_source=imdb_id")
            ?.optJSONArray(if (kind == "movie") "movie_results" else "tv_results").objects().firstOrNull()?.optInt("id")
            ?.also { if (kind == "tv") tvIds[imdb] = it } ?: return@offMain null
        val path = when {
            kind == "movie" -> "/movie/$id?append_to_response=credits"
            episode > 0 -> "/tv/$id/season/$season/episode/$episode?append_to_response=credits"
            else -> "/tv/$id?append_to_response=aggregate_credits"
        }
        val m = call(path) ?: return@offMain null
        fun text(o: JSONObject?, k: String) = o?.optString(k)?.trim()?.takeIf { it != "null" }.orEmpty()
        fun photo(o: JSONObject) = text(o, "profile_path").takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w185$it" }.orEmpty()
        val credits = m.optJSONObject("credits") ?: m.optJSONObject("aggregate_credits")
        val cast = credits?.optJSONArray("cast").objects().sortedBy { it.optInt("order", 999) }.take(20).map { c ->
            // a show's cast plays several roles over the years: the first is the one they're known for
            val role = text(c, "character").ifEmpty { c.optJSONArray("roles").objects().firstOrNull()?.let { text(it, "character") }.orEmpty() }
            Person(text(c, "name"), role, photo(c), c.optInt("id"))
        }.filter { it.name.isNotEmpty() }
        val crew = (credits?.optJSONArray("crew").objects() + m.optJSONArray("crew").objects())
        fun job(vararg jobs: String) = crew.filter { c -> text(c, "job") in jobs || c.optJSONArray("jobs").objects().any { text(it, "job") in jobs } }
            .map { text(it, "name") }.filter { it.isNotEmpty() }.distinct()
        // the people behind it, by part: who made it first, then who wrote, produced, scored and shot it (four each at most)
        val parts = listOf("Directed by" to setOf("Director"), "Written by" to setOf("Screenplay", "Writer", "Teleplay", "Novel", "Story"),
            "Produced by" to setOf("Producer"), "Music by" to setOf("Original Music Composer", "Music"), "Cinematography by" to setOf("Director of Photography"))
        val made = m.optJSONArray("created_by").objects().map { Person(text(it, "name"), "Created by", photo(it), it.optInt("id")) }.filter { it.name.isNotEmpty() }
        val crewPeople = made + parts.flatMap { (part, jobs) ->
            crew.filter { c -> text(c, "job") in jobs || c.optJSONArray("jobs").objects().any { text(it, "job") in jobs } }
                .distinctBy { it.optInt("id") }.take(4).map { Person(text(it, "name"), part, photo(it), it.optInt("id")) }.filter { it.name.isNotEmpty() }
        }
        val about = About(text(m, "overview"), text(m, "tagline"), cast,
            job("Director"), job("Screenplay", "Writer", "Teleplay"),
            m.optJSONArray("created_by").objects().map { text(it, "name") }.filter { it.isNotEmpty() },
            m.optJSONArray("guest_stars").objects().sortedBy { it.optInt("order", 999) }.take(12).map { Person(text(it, "name"), text(it, "character"), photo(it)) },
            languageName(text(m, "original_language")), crewPeople,
            (m.optJSONArray("networks").objects() + m.optJSONArray("production_companies").objects()).map { text(it, "name") }.filter { it.isNotEmpty() }.distinct())
        abouts[key] = about
        about
    }

    /** "hi" → "Hindi", "en" → "English": a language code as its English name, "" when unknown */
    fun languageName(code: String): String = code.takeIf { it.length in 2..3 && it != "xx" }
        ?.let { java.util.Locale(it).getDisplayLanguage(java.util.Locale.ENGLISH) }?.takeIf { it.isNotEmpty() && !it.equals(code, true) }.orEmpty()

    private val codesByName: Map<String, String> by lazy {
        java.util.Locale.getISOLanguages().associateBy({ java.util.Locale(it).getDisplayLanguage(java.util.Locale.ENGLISH).lowercase() }, { it })
    }

    /** "French" → "FR": an English language name as its two-letter code, the name itself when unknown */
    fun languageCode(name: String): String = codesByName[name.trim().lowercase()]?.uppercase() ?: name.trim().uppercase()

    private val languages = ConcurrentHashMap<String, String>()

    /** A film's or show's original language by IMDb id ("Hindi"), one TMDB lookup each, kept; "" without TMDB */
    suspend fun language(imdb: String, type: String): String = offMain {
        languages["$type/$imdb"]?.let { return@offMain it }
        if (!enabled || !imdb.startsWith("tt")) return@offMain ""
        val kind = if (type == "movie") "movie" else "tv"
        val r = call("/find/$imdb?external_source=imdb_id")?.optJSONArray(if (kind == "movie") "movie_results" else "tv_results").objects().firstOrNull()
            ?: return@offMain ""
        // /find answers with the title's original_language already: no second call
        val name = languageName(r.optString("original_language"))
        languages["$type/$imdb"] = name
        name
    }

    /** A season video that isn't a look at the show: announcements, cast news, critics' quotes */
    private val notATrailer = Regex("announce|critics|review", RegexOption.IGNORE_CASE)

    /** One season's trailers and teasers on YouTube (trailers first, oldest first), as YouTube id and TMDB's own name */
    suspend fun seasonTrailers(imdb: String, season: Int): kotlin.collections.List<Pair<String, String>> = offMain {
        if (!enabled || !imdb.startsWith("tt") || season < 1) return@offMain emptyList()
        val id = tvIds[imdb] ?: call("/find/$imdb?external_source=imdb_id")?.optJSONArray("tv_results").objects().firstOrNull()?.optInt("id")
            ?.also { tvIds[imdb] = it } ?: return@offMain emptyList()
        return@offMain call("/tv/$id/season/$season/videos?include_video_language=en,null")?.optJSONArray("results").objects()
            .filter { it.optString("site") == "YouTube" && it.optString("type") in setOf("Trailer", "Teaser") && it.optString("key").isNotEmpty() }
            .filterNot { notATrailer.containsMatchIn(it.optString("name")) }
            .sortedWith(compareBy({ if (it.optString("type") == "Trailer") 0 else 1 }, { it.optString("published_at") }))
            .map { it.optString("key") to it.optString("name") }.distinctBy { it.first }
    }

    /** One episode as TMDB has it: its plot ("" when none) and its score ("8.4", "" when nobody has voted) */
    class Episode(val overview: String, val score: String)

    private val seasons = java.util.concurrent.ConcurrentHashMap<String, Map<Int, Episode>>()

    /**
     * One season's episodes by number, in ONE call per season (the server caches it): the plots for shows whose
     * add-on has none (Seinfeld on Cinemeta) and each episode's TMDB score. Kept for the session.
     */
    suspend fun season(imdb: String, season: Int): Map<Int, Episode> = offMain {
        if (!enabled || !imdb.startsWith("tt")) return@offMain emptyMap()
        seasons["$imdb:$season"]?.let { return@offMain it }
        val id = tvIds[imdb] ?: call("/find/$imdb?external_source=imdb_id")?.optJSONArray("tv_results").objects().firstOrNull()?.optInt("id")
            ?.also { tvIds[imdb] = it } ?: return@offMain emptyMap()
        val eps = call("/tv/$id/season/$season")?.optJSONArray("episodes").objects().associate { e ->
            val score = e.optDouble("vote_average", 0.0).takeIf { it > 0 && e.optInt("vote_count") > 0 }?.let { String.format(java.util.Locale.US, "%.1f", it) }.orEmpty()
            e.optInt("episode_number") to Episode(e.optString("overview").trim().takeIf { it != "null" }.orEmpty(), score)
        }
        if (eps.isNotEmpty()) seasons["$imdb:$season"] = eps
        return@offMain eps
    }

    private suspend fun items(path: String, type: String): kotlin.collections.List<Item> =
        toItems(call(path)?.optJSONArray("results").objects().map { (if (type == "movie") "movie" else "tv") to it })

    // ---- Search by person ----

    /** The rows for the people a search names, and whether the search reads as a person's name */
    class People(val rows: kotlin.collections.List<Row>, val strong: Boolean)

    // a role that isn't a part in the story: goes to Appearances
    private val CAMEO = Regex("""\b(cameo|special appearance|uncredited|himself|herself|themselves|self|guest|host|archive)\b""", RegexOption.IGNORE_CASE)
    private val TALK = setOf(10767, 10763, 10764) // TMDB genres: talk, news, reality
    private const val DOCUMENTARY = 99

    /**
     * One suggestion under the Search keyboard: the words to search, and what it is ("Film", "Show", "Person",
     * "Character"). A person carries their TMDB [id] and [photo] (OK opens their page); a character carries the
     * [imdb] id of the film or show they are in (OK opens it).
     */
    data class Suggestion(val text: String, val kind: String, val id: Int = 0, val photo: String = "", val imdb: String = "")

    /**
     * The original language of the films and shows TMDB finds for [q], by title and year ([langKey]), for taste
     * ranking of titles that came without one (add-ons' search answers carry no language). Empty when TMDB can't answer.
     */
    suspend fun languagesFor(q: String): Map<String, String> = offMain {
        if (!enabled) return@offMain emptyMap()
        val words = java.net.URLEncoder.encode(q.trim(), "UTF-8")
        // why: search/multi spends its 20 slots on people and shows too, so films the add-ons list (Raja 1995) fall off; each kind gets its own 20
        coroutineScope { listOf("movie" to "title", "tv" to "name").map { (kind, name) -> async {
            call("/search/$kind?query=$words&include_adult=false")?.optJSONArray("results").objects().map { r ->
                langKey(r.optString(name), r.optString(if (kind == "movie") "release_date" else "first_air_date").take(4)) to r.optString("original_language")
            }
        } }.awaitAll() }.flatten().toMap().filterValues { it.isNotEmpty() && it != "null" }
    }

    /** A title and year as one key, whatever the punctuation or case ("Dil Se.." 1998 = "dil se 1998") */
    fun langKey(name: String, year: String) = name.lowercase().filter { it.isLetterOrDigit() } + "|" + year.take(4)

    /** What TMDB finds for the letters typed so far, best first: films, shows and people together (search/multi) */
    suspend fun suggest(text: String, max: Int): List<Suggestion> = offMain {
        if (!enabled || text.trim().length < 2) return@offMain emptyList()
        call("/search/multi?query=${java.net.URLEncoder.encode(text.trim(), "UTF-8")}&include_adult=false")
            ?.optJSONArray("results").objects()
            .mapNotNull { r ->
                when (r.optString("media_type")) {
                    "movie" -> Suggestion(r.optString("title"), "Film")
                    "tv" -> Suggestion(r.optString("name"), "Show")
                    "person" -> Suggestion(r.optString("name"), "Person", id = r.optInt("id"),
                        photo = r.optString("profile_path").takeIf { it.isNotEmpty() && it != "null" }?.let { IMG + "w185" + it }.orEmpty())
                    else -> null
                }?.takeIf { it.text.isNotBlank() }
            }
            .distinctBy { it.text.lowercase() }
            .take(max)
    }

    /**
     * People whose name matches the search (actors and directors), each as rows of their work:
     * Starring (billed in the top 3, or in 4+ episodes of a show), Supporting (billed 4th to 8th),
     * Directed by (only if they directed anything), Appearances (cameos, playing themselves, talk shows,
     * one or two episodes; a talk show shows its episode). Movies and shows mixed, newest first, with
     * films not out yet first. A misspelt name ("Varun Shawna") finds nobody as a whole, so each word
     * is tried on its own and the names closest to what was typed are kept.
     */
    suspend fun people(text: String): People = offMain {
        if (!enabled || text.trim().length < 3) return@offMain People(emptyList(), false)
        if (dev.icaruslab.marquee.BuildConfig.DEBUG) Prefs.text("test_people_ms").toLongOrNull()?.takeIf { it > 0 }?.let { kotlinx.coroutines.delay(it) }
        // worked out here, off the main thread: TMDB finds the person and their billing, Trakt gives every title's
        // IMDb id in two calls. marquee-server's /search/people is no longer asked.
        suspend fun find(q: String) = call("/search/person?query=${java.net.URLEncoder.encode(q, "UTF-8")}&include_adult=false")
            ?.optJSONArray("results").objects()
            .filter { it.optString("known_for_department") in setOf("Acting", "Directing") && it.optDouble("popularity", 0.0) >= 0.3 }
        val typed = text.trim().lowercase()
        var found = find(typed)
        if (found.isEmpty()) {
            val words = typed.split(Regex("""\s+""")).filter { it.length >= 3 }
            if (words.size > 1) found = words.map { w -> async { find(w) } }.awaitAll().flatten()
                .distinctBy { it.optInt("id") }
                .sortedWith(compareBy<JSONObject> { -closeness(typed, it.optString("name").lowercase()) }.thenByDescending { it.optDouble("popularity", 0.0) })
                .filter { closeness(typed, it.optString("name").lowercase()) >= 0.5 }
        }
        val strong = found.firstOrNull()?.let { isName(typed, it) } == true
        Timber.tag("Marquee").i("people \"$typed\": ${found.size} found, strong=$strong, ${found.take(3).joinToString { it.optString("name") }}")
        // a clear match shows that one person; otherwise up to two
        val shown = if (strong) found.take(1) + found.drop(1).take(1).filter { isName(typed, it) } else found.take(2)
        People(shown.map { p -> async { personRows(p) } }.awaitAll().flatten(), strong)
    }

    /** The typed text names this person: nearly their whole name, or one of their names with them well known ("nolan") */
    private fun isName(typed: String, p: JSONObject): Boolean {
        val name = p.optString("name").lowercase()
        if (closeness(typed, name) >= 0.85) return true
        val words = name.split(Regex("""[\s.-]+""")).toSet()
        return typed.split(Regex("""\s+""")).all { it in words } && p.optDouble("popularity", 0.0) >= 5.0
    }

    /**
     * A person's work as rows: Starring, Supporting, Directed by, Appearances (the grouping above). [named]: the rows
     * read "Name · Starring" (Search), else just "Starring" (the person's own page). [roles] gets each card's part
     * ("Chuck Noland") or job, by the card's IMDb id (and episode).
     */
    private suspend fun personRows(p: JSONObject, named: Boolean = true, roles: MutableMap<String, String>? = null): kotlin.collections.List<Row> = coroutineScope {
        val name = p.optString("name")
        // every title's IMDb id from Trakt while TMDB's credits load: then no title needs its own lookup
        val ids = async { traktIds(p.optInt("id")) }
        val credits = call("/person/${p.optInt("id")}/combined_credits") ?: return@coroutineScope emptyList()
        ids.await()
        val today = java.time.LocalDate.now().toString()
        fun date(r: JSONObject) = r.optString(if (r.optString("media_type") == "movie") "release_date" else "first_air_date")
        fun genres(r: JSONObject) = r.optJSONArray("genre_ids")?.let { g -> (0 until g.length()).map { g.optInt(it) } }.orEmpty()
        // films not out yet first, then newest to oldest; titles with no date at all are left out (mostly rumours)
        fun newest(list: kotlin.collections.List<JSONObject>) = list.filter { date(it).isNotEmpty() }.sortedByDescending { date(it) }
        val cast = credits.optJSONArray("cast").objects()
            .filter { it.optString("media_type") in setOf("movie", "tv") }
            .distinctBy { it.optString("media_type") + it.optInt("id") }
        val directing = p.optString("known_for_department") == "Directing"
        val starring = mutableListOf<JSONObject>(); val supporting = mutableListOf<JSONObject>(); val appearances = mutableListOf<JSONObject>()
        for (c in cast) {
            val movie = c.optString("media_type") == "movie"
            val order = c.optInt("order", -1)
            val episodes = c.optInt("episode_count", 0)
            when {
                // a director's acting credits are mostly playing themselves (Nolan: festival films, making-ofs)
                directing -> appearances
                CAMEO.containsMatchIn(c.optString("character")) -> appearances
                DOCUMENTARY in genres(c) -> appearances
                !movie && (genres(c).any { it in TALK } || episodes <= 2) -> appearances
                movie && order >= 8 -> appearances
                movie && order in 0..2 -> starring
                !movie && episodes >= 4 -> starring
                else -> supporting
            }.add(c)
        }
        val directed = credits.optJSONArray("crew").objects()
            .filter { it.optString("job") == "Director" && it.optString("media_type") in setOf("movie", "tv") }
            .distinctBy { it.optString("media_type") + it.optInt("id") }
        fun coming(r: JSONObject, it: Item): Item {
            roles?.put(it.id + it.videoId, r.optString("character").takeIf { c -> c.isNotBlank() && c != "null" }?.let { c -> "as $c" }
                ?: r.optString("job").takeIf { j -> j.isNotBlank() && j != "null" }.orEmpty())
            return if (date(r) > today) it.copy(subtitle = "Coming") else it
        }
        val rows = mutableListOf<Row>()
        val star = async { toItems(newest(starring).take(40).map { it.optString("media_type") to it }, ::coming) }
        val sup = async { toItems(newest(supporting).take(30).map { it.optString("media_type") to it }, ::coming) }
        val dir = async { toItems(newest(directed).take(30).map { it.optString("media_type") to it }, ::coming) }
        val app = async { appearanceItems(newest(appearances).take(20), roles) }
        val parts = listOf("Starring" to star.await(), "Supporting" to sup.await(), "Directed by" to dir.await(), "Appearances" to app.await())
            .let { if (directing) it.sortedBy { (t, _) -> if (t == "Directed by") 0 else 1 } else it }
        for ((t, items) in parts) if (items.isNotEmpty()) rows.add(Row(if (named) "$name · $t" else t, items, kind = "person"))
        rows
    }

    /** A person's own page: who they are, their story, their work as rows, and each card's part */
    data class Profile(val name: String, val department: String, val born: String, val place: String, val died: String,
                       val bio: String, val photo: String, val rows: kotlin.collections.List<Row>, val roles: Map<String, String>)

    private val profiles = ConcurrentHashMap<Int, Profile>()

    /**
     * The person with TMDB id [id]: TMDB's details (one call) and their work grouped as Search groups it (the same
     * [personRows]: Trakt's ids, TMDB's billing). Kept for the session. Null without TMDB or an answer.
     */
    suspend fun profile(id: Int): Profile? = offMain {
        if (!enabled || id <= 0) return@offMain null
        profiles[id]?.let { return@offMain it }
        val p = call("/person/$id") ?: return@offMain null
        fun text(k: String) = p.optString(k).trim().takeIf { it != "null" }.orEmpty()
        val roles = ConcurrentHashMap<String, String>()
        val rows = personRows(p, named = false, roles = roles)
        val photo = text("profile_path").takeIf { it.startsWith("/") }?.let { IMG + "h632" + it }.orEmpty()
        Profile(text("name"), text("known_for_department"), text("birthday"), text("place_of_birth"), text("deathday"),
            text("biography"), photo, rows, roles.toMap())
            .also { if (rows.isNotEmpty()) profiles[id] = it }
    }

    /** Appearances as posters; a show also names the episode she or he was in (TMDB's credit details), and OK plays it */
    private suspend fun appearanceItems(list: kotlin.collections.List<JSONObject>, roles: MutableMap<String, String>? = null): kotlin.collections.List<Item> = coroutineScope {
        val entries = list.mapIndexed { i, c ->
            async {
                if (c.optString("media_type") != "tv" || i >= 12) return@async listOf(c)
                val eps = call("/credit/${c.optString("credit_id")}")?.optJSONObject("media")?.optJSONArray("episodes").objects()
                    .filter { it.optInt("season_number") > 0 && it.optInt("episode_number") > 0 }
                    .sortedByDescending { it.optString("air_date") }
                    .take(3)
                if (eps.isEmpty()) listOf(c)
                else eps.map { e -> JSONObject(c.toString()).put("_s", e.optInt("season_number")).put("_e", e.optInt("episode_number")).put("_air", e.optString("air_date")) }
            }
        }.awaitAll().flatten()
        toItems(entries.map { it.optString("media_type") to it }) { r, item ->
            val out = if (!r.has("_s")) item
            else item.copy(videoId = "${item.id}:${r.optInt("_s")}:${r.optInt("_e")}", subtitle = "S${r.optInt("_s")} E${r.optInt("_e")}",
                year = r.optString("_air").take(4).ifEmpty { item.year })
            roles?.put(out.id + out.videoId, r.optString("character").takeIf { c -> c.isNotBlank() && c != "null" }?.let { c -> "as $c" }.orEmpty())
            out
        }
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
    suspend fun genres(kind: String): kotlin.collections.List<Genre> = genreLists[kind] ?: offMain { call("/genre/$kind/list")?.optJSONArray("genres").objects()
        .map { Genre(it.optInt("id"), it.optString("name")) }
        .also { if (it.isNotEmpty()) genreLists[kind] = it } }

    /** What Discover asks TMDB for; years are inclusive, 0 means open */
    data class Filter(val kind: String = "movie", val genre: String = "", val from: Int = 0, val to: Int = 0, val score: Double = 0.0, val sort: String = "popularity.desc", val lang: String = "",
        /** Studio: TMDB network ids (shows) or company ids (films) joined with "|" (any of them) */
        val studio: String = "")

    /** One page of Discover: its titles, whether more pages follow, and how many titles match in all */
    class Page(val items: kotlin.collections.List<Item>, val more: Boolean, val total: Int)

    /** One page of titles that pass the filter; [Filter.genre] is TMDB ids joined with "|" (any of them) */
    suspend fun discover(f: Filter, page: Int): Page = offMain {
        if (!enabled) return@offMain Page(emptyList(), false, 0)
        val date = if (f.kind == "movie") "primary_release_date" else "first_air_date"
        val today = java.time.LocalDate.now().toString()
        val sort = when (f.sort) { "date.desc" -> "$date.desc"; else -> f.sort }
        val q = buildString {
            append("/discover/${f.kind}?page=$page&sort_by=$sort&include_adult=false")
            if (f.genre.isNotEmpty()) append("&with_genres=${f.genre}")
            // Studio: a network's original shows, a studio's films
            if (f.studio.isNotEmpty()) append(if (f.kind == "tv") "&with_networks=${f.studio}" else "&with_companies=${f.studio}")
            // an industry: its original languages, "|" = any of them (TMDB discover's OR)
            if (f.lang.isNotEmpty()) append("&with_original_language=${f.lang}")
            if (f.from > 0) append("&$date.gte=${f.from}-01-01")
            append("&$date.lte=${if (f.to > 0) "${f.to}-12-31" else today}")
            if (f.score > 0) append("&vote_average.gte=${f.score}")
            // a score needs enough voters to mean something; "top rated" needs more
            append("&vote_count.gte=${when { f.sort.startsWith("vote_average") -> if (f.kind == "movie") 1000 else 300; f.score > 0 -> 150; else -> 20 }}")
        }
        val j = call(q) ?: return@offMain Page(emptyList(), false, 0)
        val items = toItems(j.optJSONArray("results").objects().map { f.kind to it })
        return@offMain Page(items, page < j.optInt("total_pages", 1).coerceAtMost(500), j.optInt("total_results"))
    }

    /** A title picked to find more like it */
    class Seed(val kind: String, val id: Int, val name: String, val year: String, val poster: String)

    /** A title already open in Marquee (by its IMDb id) as a seed for Like these */
    suspend fun seedFor(imdb: String, type: String): Seed? = offMain {
        if (!enabled || !imdb.startsWith("tt")) return@offMain null
        val kind = if (type == "movie") "movie" else "tv"
        val r = call("/find/$imdb?external_source=imdb_id")?.optJSONArray(if (kind == "movie") "movie_results" else "tv_results").objects().firstOrNull() ?: return@offMain null
        imdbMemory["$kind/${r.optInt("id")}"] = imdb
        return@offMain Seed(kind, r.optInt("id"), r.optString(if (kind == "movie") "title" else "name"),
            r.optString(if (kind == "movie") "release_date" else "first_air_date").take(4),
            r.optString("poster_path").let { if (it.isEmpty() || it == "null") "" else IMG + "w185" + it })
    }

    /**
     * Titles like all the seeds together: each seed's recommendations and similar titles (two pages),
     * ranked by how many seeds point at them, then by how high each seed ranks them. Seeds themselves are left out.
     */
    suspend fun likeThese(seeds: kotlin.collections.List<Seed>): kotlin.collections.List<Item> = offMain {
        if (!enabled || seeds.isEmpty()) return@offMain emptyList()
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
        // the titles that match most picks first, then by how high each pick ranks them
        val ranked = found.keys
            .sortedWith(compareByDescending<String> { hits[it] ?: 0 }.thenByDescending { score[it] ?: 0.0 })
            .take(60).map { found.getValue(it) }
        toItems(ranked)
    }

    /** TMDB results (each with its kind) as posters, with their IMDb ids; anime and titles with no poster are left out */
    private suspend fun toItems(results: kotlin.collections.List<Pair<String, JSONObject>>,
                                adjust: (JSONObject, Item) -> Item = { _, it -> it }): kotlin.collections.List<Item> = coroutineScope {
        // genre names by id, for taste ranking (each kind's list is read once and kept)
        val names = results.map { it.first }.distinct().associateWith { k -> genres(k).associate { g -> g.id to g.name } }
        results
            // anime stays hidden: Japanese animation is left out of these rows
            .filter { (_, r) -> !(r.optString("original_language") == "ja" && r.optJSONArray("genre_ids")?.let { g -> (0 until g.length()).any { g.optInt(it) == 16 } } == true) }
            .filter { (_, r) -> r.optString("poster_path").let { it.isNotEmpty() && it != "null" } }
            .map { (kind, r) ->
            async {
                val type = if (kind == "movie") "movie" else "series"
                val imdb = imdbOf(kind, r.optInt("id")) ?: return@async null
                val date = r.optString(if (kind == "movie") "release_date" else "first_air_date")
                traced("mq.parse") { Item(
                    id = imdb,
                    type = type,
                    name = r.optString(if (kind == "movie") "title" else "name"),
                    poster = IMG + "w500" + r.optString("poster_path"),
                    background = r.optString("backdrop_path").takeIf { it.isNotEmpty() && it != "null" }?.let { IMG + "w1280" + it }.orEmpty(),
                    description = r.optString("overview"),
                    year = date.take(4),
                    // no TMDB score: the star under a poster is IMDb's (Session.caption fills it from the title's details),
                    // the same number as the banner
                    rating = "",
                    lang = r.optString("original_language").takeIf { it != "null" }.orEmpty(),
                    genres = r.optJSONArray("genre_ids")?.let { g -> (0 until g.length()).mapNotNull { names[kind]?.get(g.optInt(it)) } }.orEmpty(),
                ).let { adjust(r, it) } }
            }
        }.awaitAll().filterNotNull()
    }

    /** A person's titles' IMDb ids from Trakt (by the person's own IMDb id), kept like the ones looked up one by one */
    private suspend fun traktIds(person: Int) {
        if (!Trakt.available) return
        val nm = call("/person/$person/external_ids")?.optString("imdb_id")?.takeIf { it.startsWith("nm") } ?: return
        val found = Trakt.personIds(nm).filterKeys { !imdbMemory.containsKey(it) }
        if (found.isEmpty()) return
        imdbMemory.putAll(found)
        cache?.edit()?.apply { for ((k, v) in found) putString(k, v) }?.apply()
        Timber.tag("Marquee").i("people: ${found.size} IMDb ids from Trakt")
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

    // ---- IN THEATERS on a film's poster ----
    private const val DAY = 86_400_000L
    /** IMDb id to (in cinemas only, when checked); a film is checked again after a day */
    private val theaters = ConcurrentHashMap<String, Pair<Boolean, Long>>()
    private val theatersAsking = ConcurrentHashMap.newKeySet<String>()
    private val theatersScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)

    /** Whether the film is known to be in cinemas only (false until checked) */
    fun inTheaters(item: Item) = theaters[item.id]?.first == true

    /** Checks a film from this year or last once a day, then calls [done]; other titles are never asked about */
    fun checkTheaters(item: Item, done: () -> Unit) {
        val year = Session.yearOf(item).take(4).toIntOrNull() ?: return
        if (item.type != "movie" || !enabled || !item.id.startsWith("tt") || year < java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) - 1) return
        theaters[item.id]?.let { if (System.currentTimeMillis() - it.second < DAY) return }
        if (!theatersAsking.add(item.id)) return
        theatersScope.launch {
            val out = offMain { theatersNow(item.id) }
            theatersAsking.remove(item.id)
            if (out != null) { theaters[item.id] = out to System.currentTimeMillis(); if (out) done() }
        }
    }

    /** TMDB release dates: a theatrical one (type 2 or 3) has come, and no digital, disc or TV one (4, 5, 6) yet, in any country; null when TMDB can't answer */
    private suspend fun theatersNow(imdb: String): Boolean? {
        val now = System.currentTimeMillis()
        val film = (call("/find/$imdb?external_source=imdb_id") ?: return null).optJSONArray("movie_results").objects().firstOrNull() ?: return false
        val first = dayOf(film.optString("release_date")) ?: return false
        if (first > now || now - first > 183 * DAY) return false
        val types = (call("/movie/${film.optInt("id")}/release_dates") ?: return null).optJSONArray("results").objects()
            .flatMap { it.optJSONArray("release_dates").objects() }
            .filter { (dayOf(it.optString("release_date")) ?: Long.MAX_VALUE) <= now }
            .map { it.optInt("type") }
        return types.any { it == 2 || it == 3 } && types.none { it == 4 || it == 5 || it == 6 }
    }

    private fun dayOf(date: String): Long? = try {
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(date.take(10))?.time
    } catch (err: Exception) { LogFile.failed("Tmdb.dayOf", err); null } // why: an unreadable value reads as the default
}
