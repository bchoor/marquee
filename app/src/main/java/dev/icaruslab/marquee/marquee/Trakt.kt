package dev.icaruslab.marquee.marquee

import dev.icaruslab.marquee.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import timber.log.Timber

/**
 * Trakt, called by the app itself, one account per profile. Each profile signs in on each TV with a device
 * code (trakt.tv/activate); its tokens stay on this TV. The Trakt app's client ID and secret are not part of
 * Marquee: the household registers its own Trakt app and enters them once in Settings (a Marquee server, when
 * there is one, passes them on to the other TVs, see [Household]).
 */
object Trakt {
    private val JSON = "application/json".toMediaType()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http by lazy { Api.http.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

    /** api.trakt.tv, or a stand-in in a debug build's test */
    // a stand-in address for checks, debug builds only (BuildConfig.DEBUG first, so release builds drop it)
    private val api get() = if (BuildConfig.DEBUG) Prefs.text("test_trakt_api").ifEmpty { "https://api.trakt.tv" } else "https://api.trakt.tv"
    private val site get() = if (BuildConfig.DEBUG) Prefs.text("test_trakt_api").ifEmpty { "https://trakt.tv" } else "https://trakt.tv"

    val clientId get() = Prefs.text("trakt_client_id").trim().ifEmpty { Keys.traktId }
    private val clientSecret get() = Prefs.text("trakt_client_secret").trim()
    /** The Trakt app is set up on this TV: without it Marquee never calls Trakt */
    /** A PKCE Trakt app has no secret: the ID alone is enough, as on marquee-server (trakt.go app()) */
    val available get() = clientId.isNotEmpty()
    /** The client credentials for an OAuth body; the secret only when there is one */
    private fun JSONObject.app() = put("client_id", clientId).apply { if (clientSecret.isNotEmpty()) put("client_secret", clientSecret) }
    val rowsOn get() = Prefs.on("trakt_rows", true)

    /** Sets the household's Trakt app (Settings, or a test); "" clears it */
    fun setApp(id: String, secret: String) {
        Prefs.setText("trakt_client_id", id.trim())
        Prefs.setText("trakt_client_secret", secret.trim())
        Household.changed()
    }

    // ---- Each profile's sign-in, kept on this TV ----

    private class Token(val access: String, val refresh: String, val expires: Long, val user: String)

    private fun tokenKey(profile: String) = "trakt_token:$profile"
    private fun token(profile: String): Token? = Prefs.text(tokenKey(profile)).takeIf { it.isNotEmpty() }?.let {
        try { JSONObject(it).let { o -> Token(o.getString("access"), o.optString("refresh"), o.optLong("expires"), o.optString("user")) } } catch (err: Exception) { LogFile.failed("Trakt.token", err); null } // why: an unreadable value reads as the default
    }
    /** A new token is on disk before the call returns (always off the main thread), so a sign-in survives the app
     *  being stopped right after it; a sign-out (main thread) is written in the background */
    private fun keep(profile: String, t: Token?) {
        val v = t?.let { JSONObject().put("access", it.access).put("refresh", it.refresh).put("expires", it.expires).put("user", it.user).toString() }.orEmpty()
        if (t != null) Prefs.setTextNow(tokenKey(profile), v) else Prefs.setText(tokenKey(profile), v)
    }

    /** The current profile is signed in to Trakt on this TV */
    val signedIn get() = available && token(Extensions.profile) != null
    /** Debug logs only: whether [profile] has a sign-in on this TV */
    fun signedInAs(profile: String) = available && token(profile) != null
    /** The current profile's Trakt name; "" when it isn't signed in here */
    val userName get() = if (available) token(Extensions.profile)?.user.orEmpty() else ""

    /** [profile]'s Trakt name; "" when it isn't signed in here */
    fun nameOf(profile: String) = token(profile)?.user.orEmpty()

    /** A profile's Trakt picture ("" = the main profile); "" when none is known */
    fun avatar(profile: String) = Prefs.text("trakt_avatar:$profile")

    private fun fromOAuth(o: JSONObject, user: String = ""): Token? {
        val access = o.optString("access_token").takeIf { it.isNotEmpty() } ?: return null
        val life = o.optLong("expires_in", 7 * 86400L)
        val created = o.optLong("created_at", System.currentTimeMillis() / 1000)
        return Token(access, o.optString("refresh_token"), (created + life) * 1000, user)
    }

    private fun request(path: String, bearer: String? = null) = Request.Builder().url(api + path)
        .header("trakt-api-version", "2").header("trakt-api-key", clientId).header("Content-Type", "application/json")
        .cacheControl(CacheControl.FORCE_NETWORK).apply { bearer?.let { header("Authorization", "Bearer $it") } }

    private class Answer(val code: Int, val body: String)

    private fun send(method: String, path: String, body: JSONObject? = null, bearer: String? = null): Answer {
        val b = request(path, bearer).method(method, body?.toString()?.toRequestBody(JSON) ?: if (method == "GET" || method == "DELETE") null else "{}".toRequestBody(JSON)).build()
        http.newCall(b).execute().use { r -> return Answer(r.code, r.body?.string().orEmpty()) }
    }

    /**
     * A person's films and shows on Trakt, by the person's IMDb id (nm…): each title's TMDB id ("movie/<id>", "tv/<id>")
     * to its IMDb id. Trakt gives both ids with every credit, so a whole career is two calls,
     * not one TMDB lookup per title. Empty when Trakt has no key or doesn't answer. No sign-in needed.
     */
    suspend fun personIds(person: String): Map<String, String> = withContext(Dispatchers.IO) {
        if (!available) return@withContext emptyMap()
        coroutineScope {
            listOf("movies" to "movie", "shows" to "show").map { (path, key) ->
                async {
                    if (BuildConfig.DEBUG) Timber.tag("MarqueeCalls").i("trakt /people/$path")
                    val a = try { send("GET", "/people/$person/$path") } catch (err: Exception) { LogFile.failed("Trakt.personIds", err); null } // why: no answer leaves this part out; the screen shows what it has
                    if (a?.code != 200) return@async emptyList<Pair<String, String>>()
                    val j = try { JSONObject(a.body) } catch (err: Exception) { LogFile.failed("Trakt.personIds", err); return@async emptyList<Pair<String, String>>() } // why: an unreadable value reads as the default
                    // crew comes grouped by department ("directing": [...])
                    val crew = j.optJSONObject("crew")?.let { c -> c.keys().asSequence().toList().flatMap { c.optJSONArray(it).objects() } }.orEmpty()
                    val all = j.optJSONArray("cast").objects() + crew
                    all.mapNotNull { c ->
                        val ids = c.optJSONObject(key)?.optJSONObject("ids") ?: return@mapNotNull null
                        val tmdb = ids.optInt("tmdb", 0); val tt = ids.optString("imdb")
                        if (tmdb > 0 && tt.startsWith("tt")) "${if (key == "movie") "movie" else "tv"}/$tmdb" to tt else null
                    }
                }
            }.awaitAll().flatten().toMap()
        }
    }

    private val refreshing = Mutex()

    /**
     * [profile]'s access token; renewed only when Trakt refused it ([stale]: the token that was refused, 401).
     * Each renewal retires the refresh token, so there is one renewal at a time, and a call that waited for one
     * takes the token it got. A network error or a busy Trakt keeps the sign-in; only Trakt refusing the refresh
     * token itself ends it, and the TV then says so ([lost]).
     */
    private suspend fun bearer(profile: String, stale: String? = null): String? = refreshing.withLock {
        val t = token(profile) ?: return null
        // a renewal that finished while this call waited already gave a fresh token
        if (stale == null || t.access != stale) return t.access
        if (t.refresh.isEmpty()) return t.access
        val a = try {
            send("POST", "/oauth/token", JSONObject().put("refresh_token", t.refresh).app()
                .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob").put("grant_type", "refresh_token"))
        } catch (err: Exception) { LogFile.failed("Trakt.bearer", err); Timber.tag("MarqueeTrakt").i("renew: no answer, kept"); return t.access }
        when {
            a.code == 200 -> fromOAuth(JSONObject(a.body), t.user)?.also { keep(profile, it) }?.access ?: t.access
            a.code == 400 || a.code == 401 -> {
                Timber.tag("MarqueeTrakt").i("renew refused (${a.code}): ${Extensions.profileLabel(profile)} signed out")
                keep(profile, null)
                Prefs.setText(LOST + profile, System.currentTimeMillis().toString())
                null
            }
            else -> { Timber.tag("MarqueeTrakt").i("renew: Trakt answered ${a.code}, kept"); t.access }
        }
    }

    /** When Trakt ended [profile]'s sign-in on this TV (millis), until it signs in again or signs out; 0 when it didn't */
    fun lost(profile: String = Extensions.profile): Long = if (available) Prefs.text(LOST + profile).toLongOrNull() ?: 0L else 0L
    private const val LOST = "trakt_lost:"
    /** The sign-out has not been told yet on this profile; telling it once marks it told */
    fun lostUntold(profile: String = Extensions.profile) = lost(profile).let { it > 0 && Prefs.text(TOLD + profile) != it.toString() }
    fun toldLost(profile: String = Extensions.profile) = Prefs.setText(TOLD + profile, lost(profile).toString())
    private const val TOLD = "trakt_lost_told:"

    /** A call as [profile]; null when it isn't signed in. A 401 refreshes the token and tries once more */
    private suspend fun user(method: String, path: String, body: JSONObject? = null, profile: String = Extensions.profile): Answer? {
        if (!available) return null
        val b = bearer(profile) ?: return null
        val a = send(method, path, body, b)
        if (a.code != 401) return a
        val again = bearer(profile, stale = b) ?: return a
        return send(method, path, body, again)
    }

    // ---- Sign-in (Settings → Trakt) ----

    class Code(val user: String, val url: String, val device: String, val intervalS: Int)

    /** Starts a device-code sign-in for the current profile: the code to enter, and where */
    suspend fun startSignIn(): Code? = if (!available) null else withContext(Dispatchers.IO) {
        try {
            val a = send("POST", "/oauth/device/code", JSONObject().put("client_id", clientId))
            if (a.code != 200) return@withContext null
            JSONObject(a.body).let { Code(it.optString("user_code"), it.optString("verification_url").ifEmpty { "$site/activate" }, it.optString("device_code"), it.optInt("interval", 5).coerceIn(1, 30)) }
                .takeIf { it.user.isNotEmpty() }
        } catch (err: Exception) { LogFile.failed("Trakt.startSignIn", err); null } // why: no answer leaves this part out; the screen shows what it has
    }

    /** One check of a sign-in: "pending", "done", or "stop" (refused, expired or cancelled on trakt.tv) */
    suspend fun pollSignIn(c: Code, profile: String = Extensions.profile): String = withContext(Dispatchers.IO) {
        try {
            val a = send("POST", "/oauth/device/token", JSONObject().put("code", c.device).app())
            when (a.code) {
                200 -> {
                    val t = fromOAuth(JSONObject(a.body)) ?: return@withContext "stop"
                    keep(profile, t)
                    Prefs.setText(LOST + profile, "")
                    loadAccount(profile)
                    "done"
                }
                400, 429 -> "pending"
                else -> "stop"
            }
        } catch (err: Exception) { LogFile.failed("Trakt.pollSignIn", err); "pending" } // why: no answer yet: the sign-in keeps polling
    }

    /** Forgets the current profile's sign-in on this TV */
    fun signOut(p: String = Extensions.profile) {
        Prefs.setText(LOST + p, "")
        val t = token(p) ?: return
        keep(p, null)
        scope.launch { try { send("POST", "/oauth/revoke", JSONObject().put("token", t.access).app()) } catch (err: Exception) { LogFile.failed("sign-out revoke", err) } }
    }

    /** Reads [profile]'s Trakt name and picture (/users/settings) */
    private suspend fun loadAccount(profile: String): Boolean {
        val a = try { user("GET", "/users/settings", profile = profile) } catch (err: Exception) { LogFile.failed("Trakt.loadAccount", err); null } ?: return false // why: no answer leaves this part out; the screen shows what it has
        if (a.code != 200) return false
        val u = JSONObject(a.body).optJSONObject("user") ?: return false
        val name = u.optString("name").takeIf { it.isNotEmpty() && it != "null" } ?: u.optString("username")
        val pic = u.optJSONObject("images")?.optJSONObject("avatar")?.optString("full").orEmpty().takeIf { it.startsWith("http") }.orEmpty()
        token(profile)?.let { keep(profile, Token(it.access, it.refresh, it.expires, name.ifEmpty { "Trakt" })) }
        if (pic != avatar(profile)) { Prefs.setText("trakt_avatar:$profile", pic); Household.changed() }
        return true
    }

    /** Re-reads the current profile's account; true when what Settings shows changed */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        if (!signedIn) return@withContext false
        val before = userName
        loadAccount(Extensions.profile)
        before != userName
    }

    /** Re-reads the pictures of [profiles] signed in on this TV (the launch picker shows what was kept, so it never waits) */
    fun refreshAvatars(profiles: List<String>) {
        if (!available) return
        scope.launch { for (p in profiles) if (token(p) != null) loadAccount(p) }
    }

    // ---- Home rows ----

    /** Home's Trakt rows: Recommended (signed in) and Trending, movies and shows mixed */
    suspend fun rows(): List<Row> = if (!available || !rowsOn) emptyList() else withContext(Dispatchers.IO) {
        flush()
        val specs = buildList {
            if (signedIn) add(Triple(RECOMMENDED, false, listOf("/recommendations/movies?limit=20&ignore_collected=true&ignore_watchlisted=true" to "movie",
                "/recommendations/shows?limit=20&ignore_collected=true&ignore_watchlisted=true" to "series")))
            add(Triple(TRENDING, true, listOf("/movies/trending?limit=20" to "movie", "/shows/trending?limit=20" to "series")))
        }
        coroutineScope {
            specs.map { (title, public, paths) -> async {
                val lists = paths.map { (path, type) -> async { list(path, type, public) } }.awaitAll()
                val items = mix(lists).distinctBy { it.id }
                if (items.isEmpty()) null else Row(title, items, kind = "trakt")
            } }.awaitAll().filterNotNull()
        }
    }

    /** The profile's watchlist (My List when signed in to Trakt), newest first; null when Trakt didn't answer */
    suspend fun watchlist(): List<Item>? = if (!signedIn) null else withContext(Dispatchers.IO) {
        flush()
        val a = try { user("GET", "/sync/watchlist") } catch (err: Exception) { LogFile.failed("Trakt.watchlist", err); null } ?: return@withContext null // why: no answer leaves this part out; the screen shows what it has
        if (a.code != 200) return@withContext null
        val arr = try { JSONArray(a.body) } catch (err: Exception) { LogFile.failed("Trakt.watchlist", err); return@withContext null } // why: an unreadable value reads as the default
        (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            val type = when (e.optString("type")) { "movie" -> "movie"; "show" -> "series"; else -> return@mapNotNull null }
            val m = e.optJSONObject(if (type == "movie") "movie" else "show") ?: return@mapNotNull null
            card(m, type)?.let { it to e.optString("listed_at") }
        }.sortedByDescending { it.second }.map { it.first }
    }

    /**
     * Titles Trakt lists as related to one film or show, by its IMDb id, best first (Trakt's own order). Empty when
     * Trakt has no key, doesn't answer or knows no related titles. No sign-in needed.
     */
    suspend fun related(imdb: String, type: String): List<Item> = if (!available || !imdb.startsWith("tt")) emptyList() else withContext(Dispatchers.IO) {
        list("/${if (type == "series") "shows" else "movies"}/$imdb/related?limit=$RELATED_MAX", type, public = true)
    }

    /** How many related titles are asked for */
    private const val RELATED_MAX = 30

    /**
     * What the profile watched, films and shows, each with its language and genres (Trakt's full records), for
     * [Taste]; null when not signed in or Trakt didn't answer
     */
    suspend fun watched(): List<Item>? = if (!signedIn) null else withContext(Dispatchers.IO) {
        val got = listOf("movies" to "movie", "shows" to "series").map { (path, type) ->
            val a = try { user("GET", "/sync/watched/$path?extended=full,noseasons") } catch (err: Exception) { LogFile.failed("Trakt.watched", err); null } // why: no answer leaves the taste as it was
            if (a?.code != 200) return@withContext null
            val arr = try { JSONArray(a.body) } catch (err: Exception) { LogFile.failed("Trakt.watched", err); return@withContext null } // why: an unreadable answer leaves the taste as it was
            arr.objects().mapNotNull { e -> e.optJSONObject(if (type == "movie") "movie" else "show")?.let { card(it, type) } }
        }
        got.flatten()
    }

    /** Trakt's own picks for the profile, films and shows taken in turn, with their language and genres; empty when not signed in */
    suspend fun forYou(): List<Item> = if (!signedIn) emptyList() else withContext(Dispatchers.IO) {
        coroutineScope {
            listOf("movies" to "movie", "shows" to "series").map { (path, type) ->
                async { list("/recommendations/$path?limit=40&ignore_collected=true&ignore_watchlisted=true&extended=full", type, public = false) }
            }.awaitAll().let { mix(it) }.distinctBy { it.id }
        }
    }

    /** Movies and shows taken in turn, so one row shows both */
    private fun mix(lists: List<List<Item>>): List<Item> {
        val out = mutableListOf<Item>()
        for (i in 0 until (lists.maxOfOrNull { it.size } ?: 0)) for (l in lists) l.getOrNull(i)?.let { out += it }
        return out
    }

    const val RECOMMENDED = "Recommended"
    const val TRENDING = "Trending"

    private suspend fun list(path: String, type: String, public: Boolean): List<Item> {
        val a = try { if (public) send("GET", path) else user("GET", path) } catch (err: Exception) { LogFile.failed("Trakt.list", err); null } ?: return emptyList() // why: no answer leaves this part out; the screen shows what it has
        if (a.code != 200) return emptyList()
        val arr = try { JSONArray(a.body) } catch (err: Exception) { LogFile.failed("Trakt.list", err); return emptyList() } // why: an unreadable value reads as the default
        val key = if (type == "series") "show" else "movie"
        return (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            card(e.optJSONObject(key) ?: e, type)
        }.take(40)
    }

    /** A Trakt film or show as a card (IMDb id, Metahub art); null without an IMDb id */
    private fun card(m: JSONObject, type: String): Item? {
        val tt = m.optJSONObject("ids")?.optString("imdb").orEmpty()
        if (!tt.startsWith("tt")) return null
        return Item(id = tt, type = type, name = m.optString("title"), poster = "https://images.metahub.space/poster/medium/$tt/img",
            background = "https://images.metahub.space/background/medium/$tt/img", description = m.optString("overview").takeIf { it != "null" }.orEmpty(),
            year = m.optInt("year").takeIf { it > 0 }?.toString().orEmpty(),
            lang = m.optString("language").takeIf { it != "null" }.orEmpty(),
            genres = m.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.optString(it) } }.orEmpty())
    }

    // ---- Changes sent to Trakt, kept until Trakt takes them ----

    /** Waiting sends, each with its profile, one row each in [Store]: a refused or failed one stays and goes with the next */
    private val sending = Mutex()

    private fun queue(method: String, path: String, body: JSONObject, profile: String = Extensions.profile) {
        if (!available || token(profile) == null) return
        Store.queueAdd(JSONObject().put("profile", profile).put("method", method).put("path", path).put("body", body))
        scope.launch { flush() }
    }

    /** Sends what is waiting, oldest first; stops at the first that fails for now (no network, Trakt busy) */
    suspend fun flush() = sending.withLock {
        while (true) {
            val (n, job) = Store.queueFirst { !it.has("account") } ?: return@withLock
            val profile = job.optString("profile")
            val ok = try {
                val a = if (token(profile) == null) null else user(job.optString("method"), job.optString("path"), job.optJSONObject("body"), profile)
                // taken, or refused for good (a title Trakt doesn't know): either way it is done with
                if (a != null && a.code >= 400) Timber.tag("MarqueeTrakt").w("${job.optString("path")} answered ${a.code}")
                a == null || a.code < 300 || (a.code in 400..499 && a.code != 401 && a.code != 408 && a.code != 429)
            } catch (err: Exception) { LogFile.failed("Trakt.flush", err); false } // why: an unsent job stays queued and goes on the next run
            if (!ok) return@withLock
            if (LogFile.debugLogging) Timber.tag("MarqueeTrakt").d("sent row $n ${job.optString("path")} as ${profile.ifEmpty { "main" }}: ${job.optJSONObject("body")?.toString()?.take(120)}")
            Store.queueDone(n)
        }
    }

    private fun ids(item: Item) = JSONObject().put("ids", JSONObject().put("imdb", item.id.substringBefore(':')))

    private fun episode(videoId: String): Pair<Int, Int>? {
        val parts = videoId.split(':')
        val s = parts.getOrNull(1)?.toIntOrNull() ?: return null
        val e = parts.getOrNull(2)?.toIntOrNull() ?: return null
        return s to e
    }

    /** A film, or a show with one episode, as Trakt's sync bodies take it */
    private fun body(item: Item, videoId: String?): JSONObject? {
        if (item.type == "movie") return JSONObject().put("movies", JSONArray().put(ids(item)))
        val show = ids(item)
        if (videoId != null) {
            val (s, e) = episode(videoId) ?: return null
            show.put("seasons", JSONArray().put(JSONObject().put("number", s).put("episodes", JSONArray().put(JSONObject().put("number", e)))))
        }
        return JSONObject().put("shows", JSONArray().put(show))
    }

    /** My List's + and ✓ also add to and take off the Trakt watchlist */
    fun setWatchlist(item: Item, on: Boolean) {
        if (!item.id.startsWith("tt")) return
        body(item, null)?.let { queue("POST", if (on) "/sync/watchlist" else "/sync/watchlist/remove", it) }
    }

    /** A film, or an episode ("tt…:season:episode"), marked watched by hand; [on] false takes the mark off */
    fun watched(item: Item, videoId: String, on: Boolean = true) {
        if (!item.id.startsWith("tt")) return
        val b = body(item, if (item.type == "movie") null else videoId) ?: return
        queue("POST", if (on) "/sync/history" else "/sync/history/remove", b)
        // a watched title has no paused spot left on Trakt
        if (on) WatchState.playbackId(if (item.type == "movie") item.id.substringBefore(':') else videoId)?.let { queue("DELETE", "/sync/playback/$it", JSONObject()) }
    }

    /** Played to the end: a scrobble stop past 80% records the watch and takes the paused spot with it, in one call */
    fun finished(item: Item, videoId: String, ms: Long, durationMs: Long) =
        playing(item, videoId, maxOf(ms, durationMs * 9 / 10), durationMs, "stopped")

    /** Removed from Continue watching: the title's paused spots (their Trakt ids) go from Trakt too */
    fun dropPaused(playbackIds: Collection<Long>) { for (id in playbackIds) queue("DELETE", "/sync/playback/$id", JSONObject()) }

    /** The title Trakt was last told is playing (start), so the 5 s reports send it once */
    @Volatile private var started = ""

    /**
     * The player's report to Trakt: "playing" sends /scrobble/start once, "paused" /scrobble/pause and
     * "stopped" /scrobble/stop. The 5 s heartbeat goes to the Marquee server only ([WatchState]).
     * [profile] is the profile that played it (the crash catch-up sends for the one that was on).
     */
    fun playing(item: Item, videoId: String, ms: Long, durationMs: Long, state: String, profile: String = Extensions.profile) {
        if (!item.id.startsWith("tt") || durationMs <= 0) return
        val path = when (state) {
            "playing" -> if (started == "$profile|$videoId") return else "/scrobble/start".also { started = "$profile|$videoId" }
            "paused" -> "/scrobble/pause".also { started = "" }
            "stopped" -> "/scrobble/stop".also { started = "" }
            else -> return
        }
        val b = JSONObject().put("progress", (100.0 * ms / durationMs).coerceIn(0.1, 99.0))
        if (item.type == "movie") b.put("movie", ids(item)) else {
            val (s, e) = episode(videoId) ?: return
            b.put("show", ids(item)).put("episode", JSONObject().put("season", s).put("number", e))
        }
        queue("POST", path, b, profile)
    }

    // ---- Thumbs up / down (Trakt ratings 10 and 1) ----

    /** Thumbs by IMDb id, kept on this TV per profile so they show at once; Trakt's list wins when it answers */
    private var thumbsOf: String? = null
    private val thumbMap = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val thumbs: MutableMap<String, String> get() {
        if (thumbsOf != Extensions.profile) {
            thumbMap.clear()
            try { val o = JSONObject(Prefs.text(thumbsKey()).ifEmpty { "{}" }); o.keys().forEach { k -> thumbMap[k] = o.optString(k) } } catch (err: Exception) { LogFile.failed("Trakt.playing", err) } // why: unreadable thumbs: the profile starts with none
            thumbsOf = Extensions.profile
        }
        return thumbMap
    }
    private fun thumbsKey() = if (Extensions.profile.isEmpty()) "thumbs" else "thumbs:${Extensions.profile}"
    private fun saveThumbs() = Prefs.setText(thumbsKey(), JSONObject(thumbs.toMap()).toString())

    /** "up", "down" or "" for a film or a whole show */
    fun thumb(id: String): String = thumbs[id.substringBefore(':')].orEmpty()

    /** Poster rows that show thumbs: told (on the main thread) which IMDb ids changed, so only those cards redraw */
    val thumbWatchers = java.util.concurrent.CopyOnWriteArraySet<(Set<String>) -> Unit>()
    /** Also told when a title's watched mark changes, since the same card line shows both */
    fun thumbsChanged(ids: Set<String>) {
        if (ids.isEmpty()) return
        android.os.Handler(android.os.Looper.getMainLooper()).post { thumbWatchers.forEach { it(ids) } }
    }

    /** Sets thumbs up or down, or clears it (""): here at once, and on Trakt as a rating */
    fun setThumb(item: Item, value: String) {
        val tt = item.id.substringBefore(':')
        if (!tt.startsWith("tt")) return
        if (value.isEmpty()) thumbs.remove(tt) else thumbs[tt] = value
        saveThumbs()
        thumbsChanged(setOf(tt))
        val one = ids(item).apply { if (value.isNotEmpty()) put("rating", if (value == "up") 10 else 1) }
        val b = JSONObject().put(if (item.type == "movie") "movies" else "shows", JSONArray().put(one))
        queue("POST", if (value.isEmpty()) "/sync/ratings/remove" else "/sync/ratings", b)
    }

    /** Reads the profile's thumbs from Trakt; false when it couldn't */
    suspend fun loadThumbs(): Boolean = withContext(Dispatchers.IO) {
        if (!signedIn) return@withContext false
        val fresh = HashMap<String, String>()
        for (kind in listOf("movies", "shows")) {
            val a = try { user("GET", "/sync/ratings/$kind") } catch (err: Exception) { LogFile.failed("Trakt.loadThumbs", err); null } // why: no answer leaves this part out; the screen shows what it has
            if (a == null || a.code != 200) return@withContext false
            val arr = try { JSONArray(a.body) } catch (err: Exception) { LogFile.failed("Trakt.loadThumbs", err); return@withContext false } // why: an unreadable value reads as the default
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                val tt = (e.optJSONObject("movie") ?: e.optJSONObject("show"))?.optJSONObject("ids")?.optString("imdb").orEmpty()
                val r = e.optInt("rating")
                if (tt.startsWith("tt") && (r >= 7 || r in 1..4)) fresh[tt] = if (r >= 7) "up" else "down"
            }
        }
        val before = thumbs.toMap()
        thumbs.let { it.clear(); it.putAll(fresh) }; saveThumbs()
        thumbsChanged((before.keys + fresh.keys).filter { before[it] != fresh[it] }.toSet())
        true
    }

    // ---- Watch state (WatchState.refresh) ----

    /** [cards]: the paused spots as Continue watching cards (newest first), with when each was paused, so a title only Trakt knows still shows */
    /** [complete]: false when the history is longer than was read, so a title missing from [watched] says nothing */
    class Progress(val playback: List<Triple<String, Float, Long>>, val playbackIds: Map<String, Long>, val watched: Set<String>, val cards: List<Pair<Item, Long>> = emptyList(), val complete: Boolean = true)

    /** The profile's paused spots (id, 0..1, when) and watched films and episodes; null when Trakt didn't answer */
    suspend fun progress(): Progress? = withContext(Dispatchers.IO) {
        if (!signedIn) return@withContext null
        flush()
        try {
            val spots = mutableListOf<Triple<String, Float, Long>>()
            val pids = HashMap<String, Long>()
            val cards = mutableListOf<Pair<Item, Long>>()
            for (kind in listOf("movies", "episodes")) {
                // extended=full: each title's runtime, so its card says the time left like every other card
                val a = user("GET", "/sync/playback/$kind?limit=200&extended=full") ?: return@withContext null
                if (a.code != 200) return@withContext null
                val arr = JSONArray(a.body)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optJSONObject("movie")?.optJSONObject("ids")?.optString("imdb")
                        ?: o.optJSONObject("show")?.optJSONObject("ids")?.optString("imdb")?.let { tt ->
                            o.optJSONObject("episode")?.let { "$tt:${it.optInt("season")}:${it.optInt("number")}" }
                        }
                    if (id == null || !id.startsWith("tt")) continue
                    val at = LogFile.field("Trakt.progress", o.optString("paused_at")) { java.time.Instant.parse(it).toEpochMilli() } ?: 0L
                    spots += Triple(id, (o.optDouble("progress") / 100).toFloat(), at)
                    val pct = (o.optDouble("progress") / 100).toFloat().coerceIn(0f, 1f)
                    val isEp = kind == "episodes"
                    val base = card(o.optJSONObject(if (isEp) "show" else "movie") ?: JSONObject(), if (isEp) "series" else "movie")
                    if (base != null) {
                        val episode = if (isEp) o.optJSONObject("episode") else null
                        val ep = episode?.let { "S${it.optInt("season")} E${it.optInt("number")}" }.orEmpty()
                        // the time left from the runtime Trakt gives (minutes); "" when it gives none
                        val runtime = (episode ?: o.optJSONObject("movie"))?.optInt("runtime") ?: 0
                        val left = if (runtime > 0) Session.leftText(Math.round(runtime * (1 - pct)).toLong()) else ""
                        val name = episode?.optString("title")?.takeIf { it.isNotEmpty() && it != "null" }.orEmpty()
                        cards += base.copy(progress = pct, videoId = if (isEp) id else "", subtitle = listOf(ep, left).filter { it.isNotEmpty() }.joinToString(" · "),
                            left = left, episode = name) to at
                    }
                    pids[id] = o.optLong("id")
                }
            }
            val watched = HashSet<String>()
            val m = user("GET", "/sync/watched/movies") ?: return@withContext null
            if (m.code != 200) return@withContext null
            JSONArray(m.body).let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.optJSONObject("movie")?.optJSONObject("ids")?.optString("imdb")?.takeIf { it.startsWith("tt") }?.let(watched::add) }
            // episodes from the history, page by page
            // why: set by the one loop below, not the state of a flow
            var complete = false
            for (page in 1..40) {
                val a = user("GET", "/sync/history/episodes?limit=500&page=$page") ?: return@withContext null
                if (a.code != 200) return@withContext null
                val arr = JSONArray(a.body)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val tt = o.optJSONObject("show")?.optJSONObject("ids")?.optString("imdb").orEmpty()
                    val e = o.optJSONObject("episode") ?: continue
                    if (tt.startsWith("tt")) watched += "$tt:${e.optInt("season")}:${e.optInt("number")}"
                }
                if (arr.length() < 500) { complete = true; break }
            }
            Progress(spots.sortedByDescending { it.third }, pids, watched, cards.sortedByDescending { it.second }, complete)
        } catch (err: Exception) { LogFile.failed("Trakt.progress", err); null } // why: no answer leaves this part out; the screen shows what it has
    }
}
