package dev.icaruslab.marquee.marquee

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Movie collections (Movies › Collections), from TMDB, like the browsing rows ([Tmdb]). A collection's films are
 * matched to their IMDb ids, so watched state comes straight from the Stremio library. Featured franchises are kept
 * here; the MCU isn't one TMDB collection, so it's a fixed list read from Cinemeta.
 *
 * Each film list is kept on the TV: it opens at once, and still opens when the source doesn't answer.
 * Each row of collections is kept too, so reopening the app doesn't ask for them all again.
 */
object Collections {
    private const val CINEMETA = "https://v3-cinemeta.strem.io"
    private const val IMG = "https://image.tmdb.org/t/p/"
    private const val PREFIX = "ctmdb."
    const val TYPE = "collections"

    class Film(val id: String, val title: String, val released: String, val picture: String, val rating: String) {
        val year get() = released.take(4)
        fun item() = Item(id, "movie", title, "https://images.metahub.space/poster/medium/$id/img", picture, "", year, rating = rating)
    }

    class Featured(val id: String, val name: String, val subtitle: String, val parts: List<String> = emptyList(), val films: List<String> = emptyList())

    val FEATURED = listOf(
        Featured("mq.mcu", "Marvel Cinematic Universe", "In release order", films = listOf(
            "tt0371746", "tt0800080", "tt1228705", "tt0800369", "tt0458339", "tt0848228", "tt1300854", "tt1981115", "tt1843866",
            "tt2015381", "tt2395427", "tt0478970", "tt3498820", "tt1211837", "tt3896198", "tt2250912", "tt3501632", "tt1825683",
            "tt4154756", "tt5095030", "tt4154664", "tt4154796", "tt6320628", "tt3480822", "tt9376612", "tt9032400", "tt10872600",
            "tt9419884", "tt10648342", "tt9114286", "tt10954600", "tt6791350", "tt10676048", "tt6263850", "tt14513804", "tt20969586",
            "tt10676052")),
        Featured("mq.bond", "James Bond 007", "Dr. No to No Time to Die", parts = listOf("ctmdb.645")),
        Featured("mq.wizarding", "Wizarding World", "Harry Potter and Fantastic Beasts", parts = listOf("ctmdb.1241", "ctmdb.435259")),
        Featured("mq.starwars", "Star Wars", "The Skywalker saga", parts = listOf("ctmdb.10")),
        Featured("mq.middleearth", "The Lord of the Rings & The Hobbit", "The Middle-earth films", parts = listOf("ctmdb.119", "ctmdb.121938")),
        Featured("mq.mi", "Mission: Impossible", "Ethan Hunt's missions", parts = listOf("ctmdb.87359")),
        Featured("mq.fast", "Fast & Furious", "The whole family", parts = listOf("ctmdb.9485")),
        Featured("mq.wick", "John Wick", "Four chapters", parts = listOf("ctmdb.404609")),
        Featured("mq.jurassic", "Jurassic Park", "Park and World", parts = listOf("ctmdb.328")),
        Featured("mq.bourne", "Bourne", "Identity to Jason Bourne", parts = listOf("ctmdb.31562")),
    )

    private val films = ConcurrentHashMap<String, List<Film>>()
    private val items = ConcurrentHashMap<String, Item>()
    private val limit = Semaphore(16)
    private var store: SharedPreferences? = null
    private val refresh = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** A kept film list or row is asked for again once it is this old (a film list behind the page) */
    private const val FRESH_MS = 6 * 3_600_000L
    /** How many pages (20 films each) of a TMDB film list a row's collections are read from */
    private const val PAGES = 3

    fun init(context: Context) { store = context.applicationContext.getSharedPreferences("collection_films", Context.MODE_PRIVATE) }

    /**
     * A collection row: the collections that the films of a TMDB list belong to, in the list's order. "popular",
     * "topRated" or "newReleases" (films in cinemas now). One with a single film out is left out.
     */
    suspend fun catalog(id: String): List<Item> = offMain {
        if (!Tmdb.enabled) return@offMain emptyList()
        keptRow(id)?.let { return@offMain it }
        val list = when (id) { "topRated" -> "top_rated"; "newReleases" -> "now_playing"; else -> "popular" }
        // a null is a lookup that got no answer: the row then shows what it has, but isn't kept
        val pages = (1..PAGES).map { page -> async { Tmdb.filmList(list, page) } }.awaitAll()
        val sets = pages.filterNotNull().flatten().map { async { Tmdb.collectionOf(it) } }.awaitAll()
        val answers = sets.filterNotNull().filter { it > 0 }.distinct().map { set -> async { Tmdb.collection(set) } }.awaitAll()
        var found = answers.filterNotNull().filter { parts(it).size > 1 }
        // new releases: the collection with the newest film first
        if (id == "newReleases") found = found.sortedByDescending { c -> parts(c).maxOf { it.optString("release_date") } }
        found.mapNotNull { card(it) }.also { if (null !in pages && null !in sets && null !in answers) keepRow(id, it) }
    }

    fun known(id: String): Item? = items[id]

    /** Collections whose name matches: "thor" finds the Thor Collection */
    suspend fun search(q: String): List<Item> = offMain { Tmdb.searchCollections(q).mapNotNull { card(it) } }

    /** A TMDB collection as a tile (null without a picture), remembered by id */
    private fun card(c: JSONObject): Item? {
        val poster = image(c, "poster_path", "w500")
        val wide = image(c, "backdrop_path", "w780")
        if (poster.isEmpty() && wide.isEmpty()) return null
        val id = PREFIX + c.optInt("id")
        return Item(id, TYPE, c.optString("name"), poster, wide, c.optString("overview"), "").also { items[id] = it }
    }

    private fun image(o: JSONObject, key: String, size: String) = o.optString(key).takeIf { it.startsWith("/") }?.let { IMG + size + it }.orEmpty()

    /** A collection's films that are out already, as TMDB lists them */
    private fun parts(c: JSONObject): List<JSONObject> {
        val today = java.time.LocalDate.now().toString()
        return c.optJSONArray("parts").objects().filter { p -> p.optString("release_date").let { it.isNotEmpty() && it <= today } }
    }

    /**
     * The featured franchises as tiles: the picture is the first part's (or first film's). Without TMDB only the
     * fixed film lists can open, so only those are offered.
     */
    suspend fun featuredItems(): List<Item> = offMain {
        val shown = FEATURED.filter { Tmdb.enabled || it.films.isNotEmpty() }
        // kept tiles stand only while they are the same franchises
        keptRow("featured")?.takeIf { kept -> kept.map { it.id } == shown.map { it.id } }?.let { return@offMain it }
        shown.map { f -> async {
            items[f.id] ?: run {
                val pic = if (f.parts.isNotEmpty()) Tmdb.collectionArt(f.parts.first().removePrefix(PREFIX))
                    else cinemeta(f.films.first())?.let { it.picture to "" }
                Item(f.id, TYPE, f.name, pic?.second.orEmpty(), pic?.first.orEmpty(), f.subtitle, "")
                    // a tile whose picture didn't come is asked again next time
                    .also { if (pic != null) items[f.id] = it }
            }
        } }.awaitAll().also { tiles -> if (tiles.all { items.containsKey(it.id) }) keepRow("featured", tiles) }
    }

    /** The films of a collection that are out already, oldest first: the kept list at once, else asked for now */
    suspend fun films(id: String): List<Film> = offMain {
        val kept = kept(id)
        if (kept != null && System.currentTimeMillis() - kept.first > FRESH_MS) refresh.launch { offMain { load(id) } }
        films[id] ?: kept?.second?.also { films[id] = it } ?: load(id)
    }

    /** Asks for a collection's films and keeps them; a list with a lookup unanswered is shown but not kept */
    private suspend fun load(id: String): List<Film> = coroutineScope {
        val f = FEATURED.firstOrNull { it.id == id }
        val asked: List<Film?> = when {
            f != null && f.films.isNotEmpty() -> f.films.map { async { cinemeta(it) } }.awaitAll()
            else -> (f?.parts ?: listOf(id)).map { async { partFilms(it) } }.awaitAll().flatten()
        }
        val today = java.time.LocalDate.now().toString()
        val out = asked.filterNotNull().filter { Regex("""tt\d+""").matches(it.id) && it.released.isNotEmpty() && it.released.take(10) <= today }
            .distinctBy { it.id }.sortedBy { it.released }
        if (out.isNotEmpty() && asked.none { it == null }) { films[id] = out; keep(id, out) }
        out
    }

    /** One TMDB collection's films; a null stands for a lookup that got no answer */
    private suspend fun partFilms(id: String): List<Film?> = coroutineScope {
        val c = Tmdb.collection(id.removePrefix(PREFIX).toIntOrNull() ?: return@coroutineScope emptyList()) ?: return@coroutineScope listOf(null)
        c.optString("overview").takeIf { it.isNotEmpty() }?.let { d -> items[id]?.let { if (it.description.isEmpty()) items[id] = it.copy(description = d) } }
        parts(c).map { p -> async {
            Tmdb.filmImdb(p.optInt("id"))?.let { tt ->
                // no rating: the chip on a film is IMDb's, from the film's details, never TMDB's score
                Film(tt, p.optString("title"), p.optString("release_date"), image(p, "backdrop_path", "w780").ifEmpty { image(p, "poster_path", "w500") }, "")
            }
        } }.awaitAll()
    }

    /** A row's tiles as kept, while still fresh */
    private fun keptRow(row: String): List<Item>? = try {
        store?.getString("row:$row", null)?.let { text ->
            val o = JSONObject(text)
            if (System.currentTimeMillis() - o.optLong("at") > FRESH_MS) null
            else tiles(o.optJSONArray("tiles") ?: JSONArray()).onEach { items[it.id] = it }.takeIf { it.isNotEmpty() }
        }
    } catch (err: Exception) { LogFile.failed("Collections.keptRow", err); null } // why: an unreadable kept row is asked for again

    private fun keepRow(row: String, list: List<Item>) {
        if (list.isEmpty()) return
        store?.edit()?.putString("row:$row", JSONObject().put("at", System.currentTimeMillis()).put("tiles", json(list)).toString())?.apply()
    }

    /** Collection tiles as they are kept, for rows and pins */
    private fun json(list: List<Item>) = JSONArray(list.map { i ->
        JSONObject().put("id", i.id).put("name", i.name).put("poster", i.poster).put("background", i.background).put("description", i.description)
    })

    private fun tiles(a: JSONArray) = a.objects().map { o ->
        Item(o.optString("id"), TYPE, o.optString("name"), o.optString("poster"), o.optString("background"), o.optString("description"), "")
    }

    private fun kept(id: String): Pair<Long, List<Film>>? = try {
        store?.getString(id, null)?.let { text ->
            val o = JSONObject(text)
            o.optLong("at") to o.optJSONArray("films").objects().map { Film(it.optString("i"), it.optString("t"), it.optString("r"), it.optString("p"), it.optString("g")) }
        }?.takeIf { it.second.isNotEmpty() }
    } catch (err: Exception) { LogFile.failed("Collections.kept", err); null } // why: an unreadable kept list is asked for again

    private fun keep(id: String, list: List<Film>) {
        val a = JSONArray(list.map { JSONObject().put("i", it.id).put("t", it.title).put("r", it.released).put("p", it.picture).put("g", it.rating) })
        store?.edit()?.putString(id, JSONObject().put("at", System.currentTimeMillis()).put("films", a).toString())?.apply()
    }

    private suspend fun cinemeta(tt: String): Film? = limit.withPermit {
        try {
            Api.read("$CINEMETA/meta/movie/$tt.json", 20_000) { j ->
                j.optJSONObject("meta")?.let { m -> Film(tt, m.optString("name"), m.optString("released"), m.optString("background"), m.optString("imdbRating")) }
            }
        } catch (err: Exception) { LogFile.failed("Collections.cinemeta", err); null } // why: no answer leaves this part out; the screen shows what it has
    }

    // ---- What you've watched, from the Stremio library ----
    // why: a library entry's own flags, under the model's unmarked
    fun watched(tt: String) = WatchState.watched(tt) || !WatchState.unmarked(tt) && Play.library[tt]?.optJSONObject("state")?.let { it.optInt("timesWatched") > 0 || it.optInt("flaggedWatched") > 0 } == true

    fun progress(tt: String): Float = Play.library[tt]?.optJSONObject("state")?.let { s ->
        if (watched(tt)) 0f else (s.optLong("timeOffset").toFloat() / s.optLong("duration").coerceAtLeast(1)).coerceIn(0f, 1f)
    } ?: 0f

    class Standing(val watched: Int, val total: Int, val next: Film?, val lastWatched: String)

    fun standing(list: List<Film>): Standing {
        val done = list.count { watched(it.id) }
        val next = list.firstOrNull { !watched(it.id) }
        val last = list.mapNotNull { Play.library[it.id]?.optJSONObject("state")?.optString("lastWatched") }.maxOrNull().orEmpty()
        return Standing(done, list.size, next, last)
    }

    fun count(films: Int) = if (films == 1) "1 film" else "$films films"

    fun years(list: List<Film>) = if (list.isEmpty()) "" else list.first().year.let { a -> list.last().year.let { b -> if (a == b) a else "$a–$b" } }

    /** Keep going: started (one film watched or under way) but not finished, the one watched last first */
    suspend fun keepGoing(candidates: List<Item>): List<Item> = offMain {
        candidates.distinctBy { it.id }.map { c -> async { c to films(c.id) } }.awaitAll()
            .mapNotNull { (c, list) ->
                val s = standing(list)
                val started = s.watched > 0 || list.any { progress(it.id) > 0f }
                if (!started || s.watched >= s.total || s.total == 0) null else Triple(c, s, list)
            }
            .sortedByDescending { it.second.lastWatched }
            .map { (c, s, _) -> c.copy(progress = s.watched.toFloat() / s.total, subtitle = "${s.watched} / ${s.total}" + (s.next?.let { " · Next: ${it.title}" } ?: "")) }
    }

    // ---- Pinned collections: your own list, kept on this TV (the Stremio library holds titles only) ----

    fun pinned(): List<Item> = try {
        tiles(JSONArray(Prefs.text("pinned_collections").ifEmpty { "[]" })).onEach { items.putIfAbsent(it.id, it) }
    } catch (err: Exception) { LogFile.failed("Collections.pinned", err); emptyList() } // why: an unreadable value reads as the default

    fun isPinned(id: String) = pinned().any { it.id == id }

    /** Pins or unpins; the newest pin comes first. Answers whether it's pinned now. */
    fun togglePin(item: Item): Boolean {
        val now = pinned()
        val on = now.none { it.id == item.id }
        val next = if (on) listOf(item) + now else now.filter { it.id != item.id }
        Prefs.setText("pinned_collections", json(next).toString())
        return on
    }

    /** Tiles elsewhere: a ✓ on finished ones, "n / total" on started ones */
    fun marked(item: Item): Item {
        val list = films[item.id] ?: return item
        val s = standing(list)
        return when {
            s.total > 0 && s.watched >= s.total -> item.copy(subtitle = "✓ Watched all ${s.total}", progress = 1f)
            s.watched > 0 -> item.copy(subtitle = "${s.watched} / ${s.total}", progress = s.watched.toFloat() / s.total)
            else -> item.copy(subtitle = item.subtitle.ifEmpty { count(s.total) })
        }
    }

}
