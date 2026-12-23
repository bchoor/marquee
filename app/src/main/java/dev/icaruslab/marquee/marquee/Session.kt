package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil3.load
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import dev.icaruslab.marquee.marquee.skin.CardRow
import dev.icaruslab.marquee.marquee.skin.Skins
import timber.log.Timber

/** What every screen shares while the app runs */
object Session {
    var addons: List<Addon> = emptyList()
        // debug builds: tools/screens/tests/addon-order.sh's stand-in add-ons (the emulator has no Stremio account)
        get() = if (dev.icaruslab.marquee.BuildConfig.DEBUG && Prefs.ready && Prefs.on("test_addons", false)) testAddons else field

    /** The add-on list Home is fetching now: a title lookup made meanwhile (a Nuvio profile's Continue watching) waits for it instead of asking again */
    @Volatile var addonsComing: kotlinx.coroutines.Deferred<List<Addon>>? = null

    private val testAddons by lazy {
        fun one(id: String, name: String, vararg res: String) =
            Addon("http://10.0.2.2:8096/$id/manifest.json", JSONObject().put("id", "test.$id").put("name", name).put("resources", org.json.JSONArray(res.toList())))
        listOf(one("b", "Add-on B", "stream"), one("a", "Add-on A", "stream"), one("cinemeta", "Cinemeta", "catalog", "meta"))
    }

    /** The account's add-ons, fetched again when the app was restarted on a later screen */
    suspend fun ensureAddons(): List<Addon> {
        if (addons.isEmpty()) addons = try { addonsComing?.takeIf { !it.isCancelled }?.await() ?: Api.addons() } catch (err: Exception) { LogFile.failed("Session.ensureAddons", err); emptyList() } // why: no answer leaves this part out; the screen shows what it has
        if (Play.library.isEmpty()) try { Play.library = Play.readLibrary().associateBy { it.optString("_id") }.toMutableMap() } catch (err: Exception) { LogFile.failed("Session.ensureAddons", err) } // why: no library yet: rows draw without progress; Home reads it again
        return addons
    }

    // ---- The year and IMDb rating under every poster and in the hero ----
    /** id to (year, rating), read once from the title's details when a catalog or the library left them out */
    private val captions = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    private val asking = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val captionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val captionLimit = Semaphore(4)

    fun yearOf(item: Item) = item.year.ifEmpty { captions[item.id]?.first.orEmpty() }
    fun ratingOf(item: Item) = item.rating.ifEmpty { captions[item.id]?.second.orEmpty() }

    /** Calls [done] once the year and rating are known (at once when they already are) */
    fun caption(item: Item, done: () -> Unit) {
        if ((item.year.isNotEmpty() && item.rating.isNotEmpty()) || captions.containsKey(item.id) || item.id.isEmpty()) return
        // a second caller for a title already being read (the poster and the cast page's focus line) waits for the same answer
        waiting.getOrPut(item.id) { java.util.concurrent.CopyOnWriteArrayList() }.add(done)
        if (!asking.add(item.id)) return
        captionScope.launch {
            val m = captionLimit.withPermit { withTimeoutOrNull(8_000) { withContext(Dispatchers.IO) { meta(item.type, item.id) } } }
            asking.remove(item.id)
            val calls = waiting.remove(item.id).orEmpty()
            if (m == null) return@launch
            val full = Item.from(m)
            captions[item.id] = full.year to full.rating
            calls.forEach { it() }
        }
    }
    private val waiting = java.util.concurrent.ConcurrentHashMap<String, MutableList<() -> Unit>>()

    // ---- What a poster holds, said in the line under it: a show's seasons, a collection's films ----
    /** A show's aired episodes (season 1 on, released by today) and its season count; [whole] once no add-on's answer is missing */
    class Shape(val episodes: List<String>, val seasons: Int, val whole: Boolean = false)
    private val shapes = java.util.concurrent.ConcurrentHashMap<String, Shape>()
    /** A collection's films out already */
    private val filmCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val shaping = java.util.concurrent.ConcurrentHashMap<String, MutableList<() -> Unit>>()

    fun shapeOf(item: Item) = shapes[item.id]
    fun filmsOf(item: Item) = filmCounts[item.id]

    /** Calls [done] once a show's seasons or a collection's films are known; nothing for a film */
    fun shape(item: Item, done: () -> Unit) {
        if (item.id.isEmpty() || shapes[item.id]?.whole == true || filmCounts.containsKey(item.id)) return
        val show = item.type == "series"
        if (!show && item.type != Collections.TYPE) return
        // a second card for a title already being read (the row was redrawn) is told the same answer
        shaping.getOrPut(item.id) { java.util.concurrent.CopyOnWriteArrayList() }.let { calls -> calls.add(done); if (calls.size > 1) return }
        captionScope.launch {
            if (show) {
                val m = captionLimit.withPermit { withTimeoutOrNull(8_000) { withContext(Dispatchers.IO) { meta(item.type, item.id) } } }
                if (m != null) {
                    val whole = metas.get("${item.type}/${item.id}") != null
                    shapes[item.id] = withContext(Dispatchers.Default) { shapeFrom(m, whole) }
                }
            } else {
                val n = withTimeoutOrNull(20_000) { Collections.films(item.id).size }
                if (n != null && n > 0) filmCounts[item.id] = n
            }
            shaping.remove(item.id).orEmpty().forEach { it() }
        }
    }

    private fun shapeFrom(m: JSONObject, whole: Boolean): Shape {
        val today = java.time.LocalDate.now().toString()
        val aired = m.optJSONArray("videos").objects().filter { v ->
            v.optInt("season") > 0 && v.optString("released").let { it.isNotEmpty() && it != "null" && it.take(10) <= today }
        }
        return Shape(aired.map { it.optString("id") }, aired.map { it.optInt("season") }.distinct().size, whole)
    }

    /** How much of a title is watched, 0 to 1: a film's spot, a show's share of aired episodes; 0 once it is all watched */
    fun partWatched(item: Item): Float {
        if (item.type == "series") {
            val eps = shapes[item.id]?.episodes ?: return 0f
            if (eps.isEmpty()) return 0f
            val seen = eps.count { WatchState.watched(it) }
            return if (seen in 1 until eps.size) seen.toFloat() / eps.size else 0f
        }
        if (item.type != "movie" || Collections.watched(item.id)) return 0f
        return (WatchState.spot(item.id)?.pct ?: Collections.progress(item.id)).coerceIn(0f, 1f)
    }

    /** Every aired episode of a show watched */
    fun allWatched(item: Item) = shapes[item.id]?.episodes?.let { e -> e.isNotEmpty() && e.all { WatchState.watched(it) } } == true

    /** A title's details, from the first add-on that has them (Cinemeta) */
    suspend fun meta(type: String, id: String): JSONObject? = details(type, id).meta

    /**
     * [meta] answered in time. [later] is set while an add-on asked before the one that answered is still working:
     * it gives the details with that add-on's answer in its place, or null when it never comes.
     */
    class Details(val meta: JSONObject?, val later: Deferred<JSONObject?>?)

    suspend fun details(type: String, id: String): Details {
        val key = "$type/$id"
        metas.get(key)?.let { return Details(it, null) }
        val series = type == "series"
        // the answers in the add-ons' order; one still out or failed is stood in for by its last answer kept on the TV
        val answers = mutableListOf<JSONObject>()
        val asked = mutableListOf<Pair<Asking, JSONObject?>>()
        var missing = false // why: a plain local for this one walk of the add-ons, not a flow's state
        var got: JSONObject? = null
        for (a in ensureAddons().filter { it.supports("meta", type, id) }) {
            val url = a.url("meta", type, id)
            val ask = ask(url, series)
            // the wait counts from when the add-on was asked, so a second caller never waits for it all over again
            val left = META_WAIT - (android.os.SystemClock.elapsedRealtime() - ask.since)
            val answer = if (ask.answer.isCompleted) ask.answer.await() else withTimeoutOrNull(left.coerceAtLeast(1)) { ask.answer.await() }
            val kept = if (answer == null || answer.failed) { missing = true; keptMeta(url) } else null
            asked += ask to kept
            (answer?.meta ?: kept)?.let { answers += it }
            got = combine(answers, series)
            // only a missing name, picture or (a show's) episodes asks further: a title no add-on rates never waits on every add-on
            if (got?.let { has(it, "name") && has(it, "background") && (!series || episodes(it)) } == true) break
        }
        // an answer without some add-on's part is never kept: that add-on is asked again next time
        if (!missing) got?.let { keep(key, it) }
        val out = asked.filter { !it.first.answer.isCompleted }
        val later = if (out.isEmpty()) null else askScope.async {
            out.forEach { it.first.answer.await() }
            if (out.all { it.first.answer.await().meta == null }) return@async null
            val all = asked.map { (ask, kept) -> ask.answer.await() to kept }
            combine(all.mapNotNull { (answer, kept) -> answer.meta ?: kept }, series)?.also { if (all.none { it.first.failed }) keep(key, it) }
        }
        if (got != null) return Details(got, later)
        // the emulator walk (debug build, signed out, or "testTmdbSample" on a signed-in emulator): a sample film's details
        // come from the debug assets when no add-on has them (cast-profile.sh)
        if (Api.preview || Tmdb.sampleOnly) withContext(Dispatchers.IO) { Api.previewAsset("meta.json")?.optJSONObject(id) }?.let { metas.put(key, it); return Details(it, null) }
        return Details(null, later)
    }

    /** One add-on's answer: [meta] is null when it doesn't have the title, or when it [failed] to say */
    private class Answer(val meta: JSONObject?, val failed: Boolean = false)
    private class Asking(val answer: Deferred<Answer>, val since: Long)
    /** The add-ons being asked right now, by address: callers share one request, and a slow one runs on after they give up */
    private val asks = java.util.concurrent.ConcurrentHashMap<String, Asking>()
    private val askScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun ask(url: String, series: Boolean): Asking {
        val ask = asks.computeIfAbsent(url) { Asking(askScope.async { answerOf(url, series) }, android.os.SystemClock.elapsedRealtime()) }
        ask.answer.invokeOnCompletion { asks.remove(url, ask) }
        return ask
    }

    private suspend fun answerOf(url: String, series: Boolean): Answer = try {
        var m = Api.read(url, META_TIMEOUT) { it.optJSONObject("meta") }
        // a show's answer with no episodes may be a partial one kept on the TV for a day: ask that add-on again, past the kept copy
        if (series && m != null && !episodes(m)) m = try { Api.read(url, META_TIMEOUT, fresh = true) { it.optJSONObject("meta") } ?: m } catch (err: Exception) { LogFile.failed("Session.meta", err); m } // why: the first answer still reads
        Answer(m)
    } catch (err: Exception) { LogFile.failed("Session.meta", err); Answer(null, failed = (err as? ApiError)?.code !in 400..499) } // why: "not found" is an answer; a timeout or a server error leaves the add-on to be asked again

    private suspend fun keptMeta(url: String): JSONObject? = try { Api.read(url, kept = true) { it.optJSONObject("meta") } } catch (err: Exception) { null } // why: nothing kept from this add-on is the usual case

    /** The first answer, with what it leaves out (a name, pictures, a rating, a show's episodes) taken from the next ones that have it:
     * an add-on can answer with only a plot and a cast, and the page would show no name and no picture */
    private fun combine(answers: List<JSONObject>, series: Boolean): JSONObject? {
        val first = answers.firstOrNull() ?: return null
        if (answers.size == 1) return first
        // a copy: an answer is shared by every caller waiting on it
        val base = JSONObject().apply { first.keys().forEach { put(it, first.opt(it)) } }
        for (m in answers.drop(1)) {
            for (k in META_KEYS) if (!has(base, k) && has(m, k)) base.put(k, m.opt(k))
            if (series && !episodes(base) && episodes(m)) base.put("videos", m.opt("videos"))
        }
        return base
    }

    private fun keep(key: String, m: JSONObject) {
        Timber.tag("MarqueeMeta").i("$key: ${m.optJSONArray("videos")?.length() ?: 0} episodes")
        metas.put(key, m)
    }

    /** How long a page waits for an add-on's details before going on without it, and how long the request itself may run */
    private const val META_WAIT = 10_000L
    private const val META_TIMEOUT = 30_000L

    /** What a title's details need from some add-on before the page can show it whole */
    private val META_KEYS = listOf("name", "background", "poster", "logo", "imdbRating", "releaseInfo")
    /** Whether a show's details list any episodes */
    private fun episodes(m: JSONObject) = (m.optJSONArray("videos")?.length() ?: 0) > 0
    private fun has(m: JSONObject, k: String) = m.opt(k).let { it != null && it != JSONObject.NULL && it.toString().isNotEmpty() && it.toString() != "null" }

    /** The last 150 titles' details, kept while the app runs (the disk cache keeps them a day) */
    private val metas = android.util.LruCache<String, JSONObject>(150)

    /** Under a poster: one score, the IMDb rating */
    fun scoresLine(item: Item): String =
        ratingOf(item).takeIf { it.isNotEmpty() && Prefs.showImdb }?.let { "★ $it" }.orEmpty()

    /**
     * [line] with your thumb after it, when you set one: a small muted dark-green up
     * or dark-red down, the height of the text. Nothing set, nothing drawn.
     */
    fun withThumb(ctx: android.content.Context, line: CharSequence, item: Item, sizeSp: Float = 11f): CharSequence {
        if (item.type == Live.TYPE || item.type == Collections.TYPE) return line
        val t = Trakt.thumb(item.id)
        val seen = Collections.watched(item.id) || allWatched(item)
        if (t.isEmpty() && !seen) return line
        val px = (sizeSp * ctx.resources.displayMetrics.scaledDensity).toInt()
        val out = android.text.SpannableStringBuilder(line)
        fun add(res: Int, tint: Int) {
            val d = icon(ctx, res)?.mutate() ?: return
            d.setBounds(0, 0, px, px); d.setTint(tint)
            if (out.isNotEmpty()) out.append("  ")
            val a = out.length
            out.append("•")
            out.setSpan(android.text.style.ImageSpan(d, android.text.style.DynamicDrawableSpan.ALIGN_CENTER), a, out.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (t.isNotEmpty()) add(if (t == "up") dev.icaruslab.marquee.R.drawable.ic_mq_thumb_up_on else dev.icaruslab.marquee.R.drawable.ic_mq_thumb_down_on, if (t == "up") Ui.THUMB_UP_MUTED else Ui.THUMB_DOWN_MUTED)
        // an eye once watched, so a poster says it without opening anything; a thumb already says it, so one icon at most
        if (seen && t.isEmpty()) add(dev.icaruslab.marquee.R.drawable.ic_mq_watched_on, Ui.WATCHED_MUTED)
        return out
    }

    fun trailerId(meta: JSONObject?): String? {
        meta ?: return null
        meta.optJSONArray("trailerStreams").objects().firstOrNull()?.optString("ytId")?.ifEmpty { null }?.let { return it }
        return meta.optJSONArray("trailers").objects().firstOrNull { it.optString("type", "Trailer") == "Trailer" }?.optString("source")?.ifEmpty { null }
    }

    fun open(activity: Activity, item: Item, autoplay: Boolean = false) {
        activity.startActivity(Intent(activity, Skins.current.titlePage)
            .putExtra("id", item.id).putExtra("type", item.type).putExtra("name", item.name)
            .putExtra("poster", item.poster).putExtra("background", item.background.ifEmpty { item.poster })
            .putExtra("description", item.description).putExtra("year", item.year)
            .putExtra("videoId", item.videoId).putExtra("autoplay", autoplay)
            .putExtra("area", (activity as? PageActivity)?.areaKey))
    }

    /**
     * A library entry's kind. A show left part-way keeps an episode id ("tt0121955:3:5") as its spot, and that is
     * what makes it a show: the entry's own "type" is whatever wrote it first (another Stremio app, an older
     * build), and a show whose entry was not typed "series" opened on the movie page from Continue watching.
     */
    fun typeOf(e: JSONObject): String {
        val video = e.optJSONObject("state")?.optString("video_id").orEmpty()
        return if (Regex("""tt\d+:\d+:\d+""").matches(video)) "series" else e.optString("type")
    }

    /**
     * Continue watching: the account library's entries in progress (Stremio or Nuvio) together with Trakt's paused
     * titles when the profile is signed in to Trakt, each title once, the newest spot first.
     */
    const val UP_NEXT = "Up next"
    fun continueWatching(library: Collection<JSONObject>, trakt: List<Pair<Item, Long>> = emptyList()): List<Item> {
        fun ms(t: String) = try { java.time.Instant.parse(t).toEpochMilli() } catch (err: Exception) { LogFile.failed("Session.ms", err); 0L } // why: an unreadable value reads as the default
        val mine = library
            .filter { !it.optBoolean("removed") && ((it.optJSONObject("state")?.optLong("timeOffset") ?: 0) > 0 || it.optBoolean("upNext")) }
            .map { e ->
                val s = e.optJSONObject("state")!!
                val video = s.optString("video_id").takeIf { it != "null" }.orEmpty()
                val parts = video.split(':')
                val ep = if (typeOf(e) == "series" && parts.size >= 3) "S${parts[parts.size - 2]} E${parts.last()}" else ""
                // a show whose last episode was finished: its next one, not started
                val left = if (e.optBoolean("upNext")) UP_NEXT else leftText((s.optLong("duration") - s.optLong("timeOffset")) / 60_000)
                Item(e.optString("_id"), typeOf(e), e.optString("name"), e.optString("poster"), "", "", "",
                    progress = (s.optLong("timeOffset").toFloat() / s.optLong("duration").coerceAtLeast(1)).coerceIn(0f, 1f),
                    videoId = video, subtitle = listOf(ep, left).filter { it.isNotEmpty() }.joinToString(" · "), left = left) to ms(s.optString("lastWatched"))
            }
        // Trakt's spot stands in for a title the library doesn't have, or has older
        val byId = mine.associateBy { it.first.id }
        val extra = trakt.filter { (i, at) -> byId[i.id]?.let { at > it.second + 10_000 } ?: true }.distinctBy { it.first.id }
        return (mine.filter { m -> extra.none { it.first.id == m.first.id } } + extra)
            .sortedByDescending { it.second }.take(20).map { it.first }
    }

    /**
     * The one time-left label:
     * "7 min left" under an hour, "1h 12m left" or "2h left" from an hour up
     */
    fun leftText(minutes: Long): String {
        val m = minutes.coerceAtLeast(1)
        return when { m < 60 -> "$m min left"; m % 60 == 0L -> "${m / 60}h left"; else -> "${m / 60}h ${m % 60}m left" }
    }

    /** "S2 E5" for a show's episode card, else "" */
    fun episodeTag(item: Item): String {
        val parts = item.videoId.split(':')
        return if (item.type == "series" && parts.size >= 3) "S${parts[parts.size - 2]} E${parts.last()}" else ""
    }

    /** Episode names by episode id ("tt0903747:1:2"), read once from the show's details */
    private val episodeNames = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val askingEpisode = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** The card's episode name when known (memory only, for focus changes), else "" */
    fun episodeName(item: Item): String = item.episode.ifEmpty { episodeNames[item.videoId].orEmpty() }

    /** Each episode's own TMDB score by episode id, read from the season once ("" when nobody voted) */
    private val episodeScores = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val askingScore = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun episodeScore(item: Item): String = episodeScores[item.videoId].orEmpty()

    /** Reads the episode's TMDB score off the main thread, then calls [done]; nothing when known or not an episode */
    fun findEpisodeScore(item: Item, done: () -> Unit) {
        if (episodeTag(item).isEmpty() || episodeScores.containsKey(item.videoId) || !askingScore.add(item.videoId)) return
        val parts = item.videoId.split(':')
        val season = parts[parts.size - 2].toIntOrNull() ?: return
        val number = parts.last().toIntOrNull() ?: return
        captionScope.launch {
            val score = try { Tmdb.season(item.id.substringBefore(':'), season)[number]?.score.orEmpty() } catch (err: Exception) { LogFile.failed("Session.findEpisodeScore", err); null } // why: no answer leaves this part out; the screen shows what it has
            askingScore.remove(item.videoId)
            if (score != null) { episodeScores[item.videoId] = score; withContext(Dispatchers.Main) { done() } }
        }
    }

    /** Reads the episode's name from the show's details off the main thread, then calls [done]; nothing when known or not an episode */
    fun findEpisode(item: Item, done: () -> Unit) {
        if (episodeTag(item).isEmpty() || episodeName(item).isNotEmpty() || !askingEpisode.add(item.videoId)) return
        captionScope.launch {
            val name = captionLimit.withPermit { withTimeoutOrNull(8_000) { withContext(Dispatchers.IO) {
                val m = meta(item.type, item.id.substringBefore(':')) ?: return@withContext null
                val parts = item.videoId.split(':')
                val season = parts[parts.size - 2].toIntOrNull(); val number = parts.last().toIntOrNull()
                m.optJSONArray("videos").objects().firstOrNull { v -> v.optString("id") == item.videoId ||
                    (v.optInt("season", -1) == season && (v.optInt("episode", -1) == number || v.optInt("number", -1) == number)) }
                    ?.let { v -> v.optString("name").ifEmpty { v.optString("title") }.takeIf { it.isNotEmpty() && it != "null" } }
            } } }
            askingEpisode.remove(item.videoId)
            if (name != null) { episodeNames[item.videoId] = name; done() }
        }
    }

    /** "Resume" (with the episode, for a show) when the title was left part-way, else "Play" */
    fun playWord(item: Item): String {
        val state = Play.library[item.id]?.optJSONObject("state") ?: return "Play"
        if (state.optLong("timeOffset") <= 30_000) return "Play"
        val parts = state.optString("video_id").split(':')
        return if (item.type == "series" && parts.size >= 3) "Resume S${parts[parts.size - 2]} · E${parts.last()}" else "Resume"
    }

    fun watchlist(library: Collection<JSONObject>): List<Item> = library
        .filter { !it.optBoolean("removed") && !it.optBoolean("temp") }
        .sortedByDescending { it.optString("_mtime") }
        .take(40)
        .map { e -> Item(e.optString("_id"), e.optString("type"), e.optString("name"), e.optString("poster"), "", "", "") }
}

/** The rows on Home, one under the other */
class RowsAdapter(private val onFocus: (Item) -> Unit, private val onOpen: (Item) -> Unit,
                  /** Home's posters (100 dp), on every page of rows */
                  private val compact: Boolean = true,
                  /** The skin the cards are drawn in: the page's own (Search keeps Classic), read when the first row is made */
                  skinOf: () -> dev.icaruslab.marquee.marquee.skin.Skin = { Skins.current },
                  /** The remote's poster opens into a Spotlight card (Modern's Search and a person's page) */
                  private val spotlight: Boolean = false) : RecyclerView.Adapter<RowsAdapter.Holder>() {
    val rows = mutableListOf<Row>()
    private val skin by lazy(skinOf)
    private val pool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(0, 40); setMaxRecycledViews(1, 16); setMaxRecycledViews(2, 16); setMaxRecycledViews(3, 16); setMaxRecycledViews(6, 24) }

    /**
     * Each row's own sideways place (its first card on screen and that card's offset), kept as the row scrolls, and put
     * back whenever the row is bound or comes back on screen, so Up finds the card you left
     */
    private val places = HashMap<String, Pair<Int, Int>>()

    /** A new answer's number: a row bound for a newer one starts at its first card, never at the old answer's place */
    private var generation = 0
    /** A whole new set of rows (a new search, a tab): every row starts at its first card */
    fun startOver() { generation++; places.clear() }

    init { setHasStableIds(true) }
    override fun getItemId(position: Int) = rows[position].title.hashCode().toLong()

    private fun keep(holder: Holder) {
        val lm = holder.list.layoutManager as? LinearLayoutManager ?: return
        if (holder.shows.isEmpty() || holder.list.childCount == 0) return
        val first = lm.findFirstVisibleItemPosition().takeIf { it >= 0 } ?: return
        val v = lm.findViewByPosition(first) ?: return
        places[holder.shows] = first to (v.left - holder.list.paddingLeft)
    }
    private fun putBack(holder: Holder) {
        val (first, off) = places[holder.shows] ?: return
        val lm = holder.list.layoutManager as? LinearLayoutManager ?: return
        val now = lm.findFirstVisibleItemPosition()
        val v = if (now >= 0) lm.findViewByPosition(now) else null
        if (now == first && v != null && v.left - holder.list.paddingLeft == off) return
        lm.scrollToPositionWithOffset(first, off)
    }
    override fun onViewRecycled(holder: Holder) { keep(holder) }
    override fun onViewDetachedFromWindow(holder: Holder) { keep(holder) }
    override fun onViewAttachedToWindow(holder: Holder) { putBack(holder) }

    class Holder(view: LinearLayout, val title: android.widget.TextView, val list: RecyclerView) : RecyclerView.ViewHolder(view) {
        /** The row this holder shows: the same row again keeps its cards and only redraws the changed ones */
        var shows = ""
        /** The [generation] it was bound for */
        var generation = -1
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(0, 0, 0, ctx.dp(6))
            clipChildren = false
            clipToPadding = false
        }
        // the row's name sits 12 dp above its cards (6 here and 6 of the list's room for the focus)
        val title = skin.rowHeading(ctx)
        val list = scrollList(ctx).apply {
            layoutManager = CardRowLayout(ctx).apply { initialPrefetchItemCount = 6 }
            setRecycledViewPool(pool)
            // room for the focused card to grow and show its whole ring
            setPadding(ctx.dp(16), ctx.dp(6), ctx.dp(48), ctx.dp(6))
            itemAnimator = null
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        box.addView(title)
        box.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val holder = Holder(box, title, list)
        // the row's place is noted whenever it settles after the remote moved it
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { if (dx != 0 && rv.isAttachedToWindow) keep(holder) }
        })
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int): Unit = holder.bound(rows[position].let { listOf(it.title, it.wide, it.kind, it.items, it.heading, it.count, it.display) }) {
        val row = rows[position]
        // a grid's later lines have no heading: their cards sit right under the line above
        holder.title.visibility = if (row.heading) View.VISIBLE else View.GONE
        // "Movies  4": the row's name, and how many it holds (a grid: the whole grid) in small muted figures
        holder.title.text = android.text.SpannableStringBuilder(row.title).apply {
            if (row.items.isNotEmpty() && row.items[0].type != RowPlan.TYPE) {
                val a = length
                append("   ${if (row.count >= 0) row.count else row.items.size}")
                setSpan(android.text.style.ForegroundColorSpan(Ui.MUTED), a, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(android.text.style.AbsoluteSizeSpan(12, true), a, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        // the same row with new cards: only the changed cards are drawn again, and the row keeps its place
        val cards = holder.list.adapter as? CardRow<*>
        // Sports and Live TV: the name and its line under the picture, as Continue watching (never on the watch bar)
        val below = row.kind == Sports.KIND || row.kind == Live.TYPE
        val resume = row.title == HomeActivity.CONTINUE
        if (cards != null && holder.shows == row.title && cards.display == row.display && (cards.wide == row.wide || row.display == "tiles") && cards.below == below && cards.resume == resume) cards.set(row.items)
        else {
            if (holder.shows != row.title) keep(holder)
            holder.list.adapter = skin.cards(row.items, row.wide, onFocus, onOpen, compact = compact, below = below, resume = resume, display = row.display, spotlight = spotlight)
        }
        holder.shows = row.title
        if (holder.generation == generation) putBack(holder)
        else { holder.generation = generation; (holder.list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0) }
    }
}

/**
 * The rows list of every browse page (Home, Search, Discover), so they all look and move the same:
 * the focused row docks at the top with its title, rows scrolled past the edges are cut off there,
 * and there is room under the last row for it to dock too.
 */
fun rowsList(ctx: android.content.Context, rows: RowsAdapter): RecyclerView = scrollList(ctx).apply {
    layoutManager = DockedRows(ctx)
    adapter = rows
    itemAnimator = null
    setPadding(0, 0, 0, ctx.dp(320))
    descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
    setItemViewCacheSize(4)
}

private class DockedRows(ctx: android.content.Context) : LinearLayoutManager(ctx) {
    /**
     * Docked rows: scrolling to a row always puts it at the top. A plain scrollToPosition lets LinearLayoutManager
     * pick the end as its anchor when the row it is asked for is not laid out yet and another row is (a Search tab
     * that swaps every row out). The end is the list's height minus the room under the last row, and under a tall
     * hero that room is taller than the list (Modern Search: 267 dp of list, 320 dp of room), so nothing was laid
     * out and the rows stayed blank until the remote moved.
     */
    override fun scrollToPosition(position: Int) = scrollToPositionWithOffset(position, 0)
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        // a row already whole on screen stays where it is: the page scrolls only when the row would be cut off
        if (child.top >= parent.paddingTop && child.bottom <= parent.height) return false
        val dy = child.top - parent.paddingTop
        if (dy == 0) return false
        if (immediate) parent.scrollBy(0, dy) else parent.smoothScrollBy(0, dy)
        return true
    }
}

/** One title's kind, as the hero's meta line and a mixed row's cards say it: "Movie" or "Show", null for anything else */
fun kindWord(type: String): String? = when (type) {
    "movie" -> "Movie"
    "series" -> "Show"
    else -> null
}

fun typeName(type: String): String = when (type) {
    "movie" -> "Movies"
    "series" -> "Shows"
    else -> type.replaceFirstChar { it.uppercase() }
}

/** A small focusable word (a filter or a season) that shows when it is the chosen one */
fun android.content.Context.chip(text: String): android.widget.TextView = label(text, 13f, bold = true).apply {
    setPadding(dp(12), dp(6), dp(12), dp(6))
    background = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), round(android.graphics.Color.WHITE, 16, this@chip))
        addState(intArrayOf(android.R.attr.state_selected), round(Ui.BUTTON_MAIN, 16, this@chip))
        addState(intArrayOf(), round(Ui.BUTTON, 16, this@chip))
    }
    setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_selected), intArrayOf()), intArrayOf(Ui.BG, Ui.ACCENT, Ui.TEXT)))
    focusGrow(1.05f)
}

/** The activity behind a view's context (a view's context can be a wrapper around it) */
fun android.content.Context.activity(): Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}
