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

    // ---- Send queue (Bikram, 2026-11-29: "track it locally live and push it to trakt on some sort of basis") ----
    // Every change for Trakt waits in a queue kept on the TV until the server takes it, so a spot or a watched
    // mark made while the server or the network is away is sent later, not lost. One entry per title or
    // episode: a newer change replaces the older one (a watched mark replaces a spot).

    private const val OUTBOX = "trakt_outbox"
    private const val OUTBOX_MAX = 400
    private val lock = Any()
    @Volatile private var flushing = false
    @Volatile private var retryMs = 0L

    private fun outbox() = try { JSONObject(Prefs.text(OUTBOX).ifEmpty { "{}" }) } catch (_: Exception) { JSONObject() }

    private fun post(path: String, body: JSONObject, key: String = path + "|" + body.optString("id")) {
        if (!available) return
        synchronized(lock) {
            val all = outbox()
            all.put(key, JSONObject().put("path", path).put("body", body).put("at", System.currentTimeMillis()))
            if (all.length() > OUTBOX_MAX) all.keys().asSequence().toList().sortedBy { all.optJSONObject(it)?.optLong("at") ?: 0 }
                .take(all.length() - OUTBOX_MAX).forEach { all.remove(it) }
            Prefs.setText(OUTBOX, all.toString())
        }
        flush()
    }

    /** Sends what waits, oldest first; on a failure keeps the rest and tries again later (30 s, doubling to 10 min) */
    fun flush() {
        if (!available || flushing) return
        flushing = true
        scope.launch {
            var failed = false
            try {
                val waiting = synchronized(lock) { outbox() }
                for (key in waiting.keys().asSequence().toList().sortedBy { waiting.optJSONObject(it)?.optLong("at") ?: 0 }) {
                    val entry = waiting.optJSONObject(key) ?: continue
                    val ok = try {
                        MarqueeServer.http.newCall(Request.Builder().url(base + entry.optString("path"))
                            .post(entry.optJSONObject("body").toString().toRequestBody(JSON)).build()).execute().use { it.isSuccessful }
                    } catch (_: Exception) { false }
                    if (!ok) { failed = true; break }
                    synchronized(lock) {
                        val all = outbox()
                        // only when no newer change came in while this one was on its way
                        if (all.optJSONObject(key)?.optLong("at") == entry.optLong("at")) { all.remove(key); Prefs.setText(OUTBOX, all.toString()) }
                    }
                }
            } finally { flushing = false }
            if (failed) {
                retryMs = (retryMs * 2).coerceIn(30_000L, 600_000L)
                kotlinx.coroutines.delay(retryMs)
                flush()
            } else {
                retryMs = 0L
                if (synchronized(lock) { outbox().length() } > 0) flush()
            }
        }
    }

    private fun mark(item: Item) = JSONObject().put("id", item.id.substringBefore(':')).put("type", if (item.type == "movie") "movie" else "series")

    /** My List's + and ✓ also add to and take off the Trakt watchlist */
    fun setWatchlist(item: Item, on: Boolean) {
        if (!item.id.startsWith("tt")) return
        post("/trakt/watchlist", mark(item).put("on", on))
    }

    /** A finished film, or an episode ("tt…:season:episode"), marked watched */
    fun watched(item: Item, videoId: String) {
        if (!item.id.startsWith("tt")) return
        val body = mark(item)
        if (item.type != "movie") {
            val parts = videoId.split(':')
            body.put("season", parts.getOrNull(1)?.toIntOrNull() ?: return)
            body.put("episode", parts.getOrNull(2)?.toIntOrNull() ?: return)
        }
        post("/trakt/watched", body, key = "watch|" + videoId.ifEmpty { item.id })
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

    /** Where a film or episode was stopped, in percent, so the other TV picks up there; 0 forgets it */
    fun paused(item: Item, videoId: String, percent: Double) {
        if (!item.id.startsWith("tt")) return
        val body = mark(item).put("progress", percent.coerceIn(0.0, 99.0))
        if (item.type != "movie") {
            val parts = videoId.split(':')
            body.put("season", parts.getOrNull(1)?.toIntOrNull() ?: return)
            body.put("episode", parts.getOrNull(2)?.toIntOrNull() ?: return)
        }
        post("/trakt/progress", body, key = "watch|" + videoId.ifEmpty { item.id })
    }
}
