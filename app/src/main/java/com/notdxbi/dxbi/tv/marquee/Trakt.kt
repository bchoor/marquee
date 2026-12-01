package com.notdxbi.dxbi.tv.marquee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Trakt, through your Marquee server. The server holds the one household Trakt account: it signs in,
 * builds the curated Home rows (Watchlist, your own Trakt lists, Recommended, Trending) and takes the
 * watchlist and watched changes. Marquee never talks to Trakt itself and keeps no Trakt key or sign-in.
 */
object Trakt {
    /** Rows come only from a Marquee server */
    val available get() = MarqueeServer.connected
    /** Kept for the callers: with a server, rows are asked for (the server answers none until it is signed in) */
    val signedIn get() = available
    val rowsOn get() = Prefs.on("trakt_rows", true)

    /** The server's Trakt account, as it last said: "" = not signed in there */
    var userName: String
        get() = Prefs.text("trakt_server_user")
        private set(v) = Prefs.setText("trakt_server_user", v)

    private val JSON = "application/json".toMediaType()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val base get() = MarqueeServer.normal(MarqueeServer.address)

    /** Asks the server whether it is signed in to Trakt; true when the answer changed what Settings shows */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        if (!available) return@withContext false
        try {
            MarqueeServer.http.newCall(Request.Builder().url("$base/trakt/status").cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
                val name = if (!r.isSuccessful) "" else JSONObject(r.body?.string().orEmpty()).let {
                    if (it.optBoolean("signedIn")) it.optString("user").ifEmpty { "Trakt" } else ""
                }
                (name != userName).also { userName = name }
            }
        } catch (_: Exception) { false }
    }

    /** A profile's Trakt picture ("" = the main profile), as the server last said; "" when it has none */
    fun avatar(profile: String) = Prefs.text("trakt_avatar:$profile")

    /** Asks the server for each profile's Trakt picture (the launch picker shows what was kept, so it never waits) */
    fun refreshAvatars(profiles: List<String>) {
        if (!available) return
        scope.launch {
            for (p in profiles) try {
                MarqueeServer.http.newCall(Request.Builder().url("$base/trakt/status").header("X-Marquee-Profile", p)
                    .cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
                    if (r.isSuccessful) Prefs.setText("trakt_avatar:$p", JSONObject(r.body?.string().orEmpty()).optString("avatar"))
                }
            } catch (_: Exception) { }
        }
    }

    /** The server's curated rows, in its order; empty without a server */
    suspend fun rows(): List<Row> = if (!available || !rowsOn) emptyList() else withContext(Dispatchers.IO) {
        scope.launch { refresh() }
        // always the server's latest: an event says they changed, so no cached copy
        MarqueeServer.http.newCall(Request.Builder().url("$base/trakt/rows").cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
            if (!r.isSuccessful) return@use emptyList()
            val rows = JSONObject(r.body?.string().orEmpty()).optJSONArray("rows") ?: JSONArray()
            (0 until rows.length()).mapNotNull { i ->
                val row = rows.optJSONObject(i) ?: return@mapNotNull null
                val items = row.optJSONArray("items") ?: return@mapNotNull null
                val list = (0 until items.length()).mapNotNull { j -> items.optJSONObject(j)?.let(::item) }
                if (list.isEmpty()) null else Row(row.optString("title"), list, kind = row.optString("kind"))
            }
        }
    }

    private fun item(m: JSONObject) = Item(
        id = m.optString("id"),
        type = m.optString("type"),
        name = m.optString("name"),
        poster = m.optString("poster"),
        background = m.optString("background"),
        description = m.optString("description"),
        year = m.optString("year"),
    )

    /**
     * Starts the server's Trakt sign-in for this TV's profile (Settings → Profile): the code and the page to
     * enter it on. The server waits for it by itself; [refresh] shows when it went through.
     */
    suspend fun startSignIn(): Pair<String, String>? = if (!available) null else withContext(Dispatchers.IO) {
        try {
            MarqueeServer.http.newCall(Request.Builder().url("$base/trakt/signin").post("{}".toRequestBody(JSON)).build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                JSONObject(r.body?.string().orEmpty()).let { it.optString("userCode") to it.optString("verificationUrl") }.takeIf { it.first.isNotEmpty() }
            }
        } catch (_: Exception) { null }
    }

    private fun post(path: String, body: JSONObject) {
        if (!available) return
        scope.launch {
            try {
                MarqueeServer.http.newCall(Request.Builder().url(base + path).post(body.toString().toRequestBody(JSON)).build()).execute().close()
            } catch (_: Exception) {}
        }
    }

    private fun mark(item: Item) = JSONObject().put("id", item.id.substringBefore(':')).put("type", if (item.type == "movie") "movie" else "series")

    /** My List's + and ✓ also add to and take off the Trakt watchlist */
    fun setWatchlist(item: Item, on: Boolean) {
        if (!item.id.startsWith("tt")) return
        post("/trakt/watchlist", mark(item).put("on", on))
    }

    /** A finished film, or an episode ("tt…:season:episode"), marked watched */
    fun watched(item: Item, videoId: String, on: Boolean = true) {
        if (!item.id.startsWith("tt")) return
        val body = mark(item)
        if (!on) body.put("on", false)
        if (item.type != "movie") {
            val parts = videoId.split(':')
            body.put("season", parts.getOrNull(1)?.toIntOrNull() ?: return)
            body.put("episode", parts.getOrNull(2)?.toIntOrNull() ?: return)
        }
        post("/trakt/watched", body)
    }

    // ---- Thumbs up / down (Bikram, 2026-11-28) ----

    /** Thumbs by IMDb id ("up" or "down"), kept on the TV so they show at once; the server's list wins when it answers */
    private val thumbs: MutableMap<String, String> by lazy {
        java.util.concurrent.ConcurrentHashMap<String, String>().apply {
            try { val o = JSONObject(Prefs.text("thumbs").ifEmpty { "{}" }); o.keys().forEach { k -> put(k, o.optString(k)) } } catch (_: Exception) {}
        }
    }

    private fun saveThumbs() = Prefs.setText("thumbs", JSONObject(thumbs.toMap()).toString())

    /** "up", "down" or "" for a film or a whole show */
    fun thumb(id: String): String = thumbs[id.substringBefore(':')].orEmpty()

    /** Sets thumbs up or down, or clears it (""): here at once, and on Trakt as a rating through the server */
    fun setThumb(item: Item, value: String) {
        val tt = item.id.substringBefore(':')
        if (!tt.startsWith("tt")) return
        if (value.isEmpty()) thumbs.remove(tt) else thumbs[tt] = value
        saveThumbs()
        post("/trakt/ratings", mark(item).put("thumb", value))
    }

    /** Reads the account's thumbs from the server (Trakt ratings); false when it couldn't */
    suspend fun loadThumbs(): Boolean = withContext(Dispatchers.IO) {
        // a server not signed in to Trakt answers none: keep this TV's thumbs then
        if (!available || userName.isEmpty()) return@withContext false
        try {
            MarqueeServer.http.newCall(Request.Builder().url("$base/trakt/ratings").cacheControl(CacheControl.FORCE_NETWORK).build()).execute().use { r ->
                if (!r.isSuccessful) return@use false
                val o = JSONObject(r.body?.string().orEmpty()).optJSONObject("ratings") ?: return@use false
                val fresh = HashMap<String, String>()
                o.keys().forEach { k -> o.optString(k).takeIf { it == "up" || it == "down" }?.let { fresh[k] = it } }
                thumbs.clear(); thumbs.putAll(fresh); saveThumbs()
                true
            }
        } catch (_: Exception) { false }
    }

    /**
     * The player's report to the Marquee server, which tells Trakt (Bikram, 2026-11-29: "server-led, like
     * Emby"): every 10 s while it plays ("playing"), and at once on a pause ("paused") or when it closes
     * ("stopped"). A TV that goes quiet while playing (crash, power off) is sent on by the server itself.
     */
    fun playing(item: Item, videoId: String, ms: Long, durationMs: Long, state: String, cut: String) {
        if (!item.id.startsWith("tt") || durationMs <= 0) return
        val body = mark(item).put("progress", (100.0 * ms / durationMs).coerceIn(0.1, 99.0)).put("state", state)
            .put("cut", cut).put("ms", ms).put("durationMs", durationMs)
        if (item.type != "movie") {
            val parts = videoId.split(':')
            body.put("season", parts.getOrNull(1)?.toIntOrNull() ?: return)
            body.put("episode", parts.getOrNull(2)?.toIntOrNull() ?: return)
        }
        post("/trakt/playing", body)
    }
}
