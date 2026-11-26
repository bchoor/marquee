package com.notdxbi.dxbi.tv.marquee

import com.notdxbi.dxbi.tv.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Trakt: sign in on the TV with a code (trakt.tv/activate), then the Watchlist and Recommended
 * rows on Home, My List kept in step with the Trakt watchlist, and what you finish marked watched.
 *
 * The app's Client ID is built in (GitHub secret TRAKT_CLIENT_ID). Trakt's newer apps issue no secret
 * (PKCE apps): the code sign-in then sends the Client ID alone. TRAKT_CLIENT_SECRET is sent only when set.
 *
 * the sign-in Trakt hands back is kept on this TV only (the "marquee" preferences).
 */
object Trakt {
    private const val API = "https://api.trakt.tv"
    /** The Client ID pasted in Settings, else the one built in */
    private val clientId get() = Prefs.text("trakt_client_id").ifEmpty { BuildConfig.TRAKT_CLIENT_ID }
    private val clientSecret get() = BuildConfig.TRAKT_CLIENT_SECRET
    val available get() = clientId.isNotEmpty()

    private var access: String
        get() = Prefs.text("trakt_access")
        set(v) = Prefs.setText("trakt_access", v)
    private var refresh: String
        get() = Prefs.text("trakt_refresh")
        set(v) = Prefs.setText("trakt_refresh", v)
    /** When the sign-in runs out, in seconds since 1970 */
    private var expires: Long
        get() = Prefs.text("trakt_expires").toLongOrNull() ?: 0
        set(v) = Prefs.setText("trakt_expires", v.toString())
    var userName: String
        get() = Prefs.text("trakt_user")
        private set(v) = Prefs.setText("trakt_user", v)

    val signedIn get() = available && Prefs.ready && access.isNotEmpty()
    val rowsOn get() = Prefs.on("trakt_rows", true)

    private val JSON = "application/json".toMediaType()
    private val http by lazy { Api.http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    class Code(val device: String, val user: String, val url: String, val expiresIn: Int, val interval: Int)
    sealed class Poll {
        object Waiting : Poll()
        object SlowDown : Poll()
        object Done : Poll()
        class Failed(val why: String) : Poll()
    }

    private class Answer(val code: Int, val body: String)

    /** The app's own fields for Trakt's sign-in calls: the secret only when this app has one */
    private fun app(j: JSONObject = JSONObject()) = j.put("client_id", clientId).also { if (clientSecret.isNotEmpty()) it.put("client_secret", clientSecret) }

    private suspend fun send(method: String, path: String, body: Any? = null, auth: Boolean = true): Answer = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(API + path)
            .header("Content-Type", "application/json")
            .header("trakt-api-version", "2")
            .header("trakt-api-key", clientId)
        if (auth && access.isNotEmpty()) b.header("Authorization", "Bearer $access")
        when (method) {
            "POST" -> b.post((body ?: JSONObject()).toString().toRequestBody(JSON))
            else -> b.get()
        }
        http.newCall(b.build()).execute().use { r -> Answer(r.code, r.body?.string().orEmpty()) }
    }

    /** A call for the signed-in user: the sign-in is renewed first when it's nearly over, and once on a 401 */
    private suspend fun user(method: String, path: String, body: Any? = null): Answer? {
        if (!signedIn) return null
        return try {
            if (expires in 1 until System.currentTimeMillis() / 1000 + 3600) renew()
            var a = send(method, path, body)
            if (a.code == 401 && renew()) a = send(method, path, body)
            a
        } catch (_: Exception) { null }
    }

    /** One call with a Client ID (trending movies, no sign-in needed): null when it works, else why not */
    suspend fun test(id: String): String? = withContext(Dispatchers.IO) {
        try {
            val r = Request.Builder().url("$API/movies/trending?limit=1").header("trakt-api-version", "2").header("trakt-api-key", id).build()
            http.newCall(r).execute().use { a ->
                when { a.isSuccessful -> null; a.code == 401 || a.code == 403 -> "Trakt doesn't know this Client ID"; else -> "Trakt said ${a.code}" }
            }
        } catch (e: Exception) { "couldn't reach Trakt (${e.message})" }
    }

    // ---- Sign-in with a code ----

    suspend fun startSignIn(): Code {
        val a = send("POST", "/oauth/device/code", JSONObject().put("client_id", clientId), auth = false)
        if (a.code !in 200..299) throw Exception("Trakt said ${a.code}")
        val j = JSONObject(a.body)
        return Code(j.getString("device_code"), j.getString("user_code"), j.optString("verification_url", "https://trakt.tv/activate"),
            j.optInt("expires_in", 600), j.optInt("interval", 5))
    }

    /** One check whether the code was entered; on success the sign-in is saved */
    suspend fun poll(code: Code): Poll {
        val a = try {
            send("POST", "/oauth/device/token", app(JSONObject().put("code", code.device)), auth = false)
        } catch (e: Exception) { return Poll.Waiting }
        return when (a.code) {
            200 -> { save(JSONObject(a.body)); loadUserName(); Poll.Done }
            400 -> Poll.Waiting
            429 -> Poll.SlowDown
            404 -> Poll.Failed("the code wasn't recognised")
            409 -> Poll.Failed("the code was already used")
            410 -> Poll.Failed("the code ran out: try again")
            418 -> Poll.Failed("the sign-in was declined")
            else -> Poll.Failed("Trakt said ${a.code}")
        }
    }

    private fun save(j: JSONObject) {
        access = j.optString("access_token")
        refresh = j.optString("refresh_token")
        expires = j.optLong("created_at", System.currentTimeMillis() / 1000) + j.optLong("expires_in", 86_400)
    }

    private suspend fun renew(): Boolean {
        if (refresh.isEmpty()) return false
        val a = try {
            send("POST", "/oauth/token", app(JSONObject().put("refresh_token", refresh))
                .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob").put("grant_type", "refresh_token"), auth = false)
        } catch (_: Exception) { return false }
        if (a.code !in 200..299) return false
        save(JSONObject(a.body))
        return true
    }

    private suspend fun loadUserName() {
        val a = user("GET", "/users/settings") ?: return
        if (a.code == 200) userName = JSONObject(a.body).optJSONObject("user")?.optString("username").orEmpty()
    }

    fun signOut() {
        val token = access
        access = ""; refresh = ""; expires = 0; userName = ""
        if (token.isNotEmpty()) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    send("POST", "/oauth/revoke", app(JSONObject().put("token", token)), auth = false)
                }
            } catch (_: Exception) { }
        }
    }

    // ---- Rows ----

    /** Watchlist, then Recommended movies and shows; empty when not signed in */
    suspend fun rows(): List<Row> = if (!signedIn || !rowsOn) emptyList() else coroutineScope {
        val watch = async { list("/sync/watchlist/movies?sort=added", "movie") + list("/sync/watchlist/shows?sort=added", "series") }
        val recMovies = async { list("/recommendations/movies?limit=30&ignore_collected=true&ignore_watchlisted=true", "movie") }
        val recShows = async { list("/recommendations/shows?limit=30&ignore_collected=true&ignore_watchlisted=true", "series") }
        listOfNotNull(
            watch.await().takeIf { it.isNotEmpty() }?.let { Row("Trakt Watchlist", it, kind = "trakt") },
            recMovies.await().takeIf { it.isNotEmpty() }?.let { Row("Recommended Movies", it, kind = "movie") },
            recShows.await().takeIf { it.isNotEmpty() }?.let { Row("Recommended Shows", it, kind = "series") },
        )
    }

    private suspend fun list(path: String, type: String): List<Item> {
        val a = user("GET", path) ?: return emptyList()
        if (a.code != 200) return emptyList()
        val key = if (type == "movie") "movie" else "show"
        return try {
            JSONArray(a.body).objects().mapNotNull { e ->
                val m = e.optJSONObject(key) ?: e
                val imdb = m.optJSONObject("ids")?.optString("imdb")?.takeIf { it.startsWith("tt") } ?: return@mapNotNull null
                Item(
                    id = imdb,
                    type = type,
                    name = m.optString("title"),
                    poster = "https://images.metahub.space/poster/medium/$imdb/img",
                    background = "https://images.metahub.space/background/medium/$imdb/img",
                    description = m.optString("overview").takeIf { it != "null" }.orEmpty(),
                    year = m.optInt("year").takeIf { it > 0 }?.toString().orEmpty(),
                )
            }.distinctBy { it.id }
        } catch (_: Exception) { emptyList() }
    }

    // ---- Keeping Trakt in step ----

    private fun ids(item: Item) = JSONObject().put("ids", JSONObject().put("imdb", item.id.substringBefore(':')))

    /** My List's + and ✓ also add to and take off the Trakt watchlist */
    fun setWatchlist(item: Item, on: Boolean) {
        if (!signedIn || !item.id.startsWith("tt")) return
        val body = JSONObject().put(if (item.type == "movie") "movies" else "shows", JSONArray().put(ids(item)))
        scope.launch { user("POST", if (on) "/sync/watchlist" else "/sync/watchlist/remove", body) }
    }

    /** A finished film, or an episode ("tt…:season:episode"), marked watched */
    fun watched(item: Item, videoId: String) {
        if (!signedIn || !item.id.startsWith("tt")) return
        val body = if (item.type == "movie") JSONObject().put("movies", JSONArray().put(ids(item)))
        else {
            val parts = videoId.split(':')
            val season = parts.getOrNull(1)?.toIntOrNull() ?: return
            val episode = parts.getOrNull(2)?.toIntOrNull() ?: return
            JSONObject().put("shows", JSONArray().put(ids(item).put("seasons", JSONArray().put(
                JSONObject().put("number", season).put("episodes", JSONArray().put(JSONObject().put("number", episode)))))))
        }
        scope.launch { user("POST", "/sync/history", body) }
    }
}
