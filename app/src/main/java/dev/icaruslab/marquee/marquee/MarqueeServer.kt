package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * marquee-server: the self-hosted server Marquee can connect to (Settings > Local library).
 * Without it Marquee works as before; with it, streams get scrub pictures.
 */
object MarqueeServer {
    /** Background reads (playlist, guide, server and probe checks) run here, not on raw threads, so they can be cancelled */
    private val work = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    val address: String get() = Prefs.text("server_url")
    val connected get() = address.isNotEmpty()

    fun normal(u: String) = u.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }

    /** The server's token (Settings > Server token): SERVER_TOKEN, or the server-token file in its data folder */
    val token: String get() = Prefs.text("server_token").trim()

    /** Whether [url] is this server: same scheme, host and port, so the token never goes anywhere else */
    fun isServer(url: okhttp3.HttpUrl, base: String = address): Boolean {
        val s = base.takeIf { it.isNotEmpty() }?.let { normal(it).toHttpUrlOrNull() } ?: return false
        return url.scheme == s.scheme && url.host == s.host && url.port == s.port
    }

    /** Sends the token to this server as a Bearer header (every client that can call the server adds it) */
    val auth = okhttp3.Interceptor { chain ->
        val req = chain.request()
        val t = token
        if (t.isEmpty() || req.header("Authorization") != null || !isServer(req.url)) chain.proceed(req)
        else chain.proceed(req.newBuilder().header("Authorization", "Bearer $t").build())
    }

    internal val http by lazy { Api.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }

    /** The server's features (its /server.json), as last read: "tmdb", "omdb", "jellyfin", … */
    @Volatile private var features: JSONObject? = null
    @Volatile private var featuresAt = 0L
    @Volatile private var featuresFor = ""

    /** Whether the server said it has [name]; reads /server.json again in the background every few minutes */
    fun has(name: String): Boolean {
        if (!connected) return false
        // a feature it lacked is asked again after 30 s, so one added by a deploy shows at once
        val keep = if (features?.optBoolean(name) == true) 5 * 60_000L else 30_000L
        val stale = featuresFor != address || System.currentTimeMillis() - featuresAt > keep
        if (stale) work.launch { refreshFeatures() }
        return featuresFor == address && features?.optBoolean(name) == true
    }

    /** Reads the server's features now (blocking); Settings calls it after the address changes */
    fun refreshFeatures() {
        val a = address
        if (a.isEmpty()) return
        try {
            http.newCall(Request.Builder().url(normal(a) + "/server.json").build()).execute().use { r ->
                if (!r.isSuccessful) return
                features = JSONObject(r.body?.string().orEmpty()).optJSONObject("features") ?: JSONObject()
                featuresAt = System.currentTimeMillis()
                featuresFor = a
            }
        } catch (err: Exception) { LogFile.failed("server features read", err) }
    }

    /**
     * Why [base] is not a working marquee-server with scrub pictures, or null when it is.
     * With [pairing], a server that answers 401 to a TV with no token passes: the TV pairs next.
     */
    suspend fun test(base: String, tok: String = token, pairing: Boolean = false): String? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(normal(base) + "/server.json").apply { if (tok.isNotEmpty()) header("Authorization", "Bearer $tok") }
            http.newCall(req.build()).execute().use { r ->
                if (r.code == 401 && pairing && tok.isEmpty()) return@use null
                if (r.code == 401) return@use if (tok.isEmpty()) "That server needs its token: add it under Server token." else "The server refused that token."
                if (!r.isSuccessful) return@use "That address didn't answer as a Marquee server."
                val doc = JSONObject(r.body?.string().orEmpty())
                when {
                    doc.optString("name") != "marquee-server" -> "That isn't a Marquee server."
                    doc.optJSONObject("features")?.optBoolean("scrub") != true -> "That server has preview pictures turned off."
                    else -> null
                }
            }
        } catch (err: Exception) { LogFile.failed("MarqueeServer.test", err); "Marquee couldn't reach that address." } // why: an unreadable value reads as the default
    }

    /** Asks the server for a pairing code: (id, code), or null when it can't be reached or is out of codes */
    suspend fun pairStart(): Pair<String, String>? = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject().put("name", Api.tvName).toString().toRequestBody("application/json".toMediaType())
            http.newCall(Request.Builder().url(normal(address) + "/pair/start").post(body).build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val j = JSONObject(r.body?.string().orEmpty())
                j.optString("id") to j.optString("code")
            }
        } catch (err: Exception) { LogFile.failed("MarqueeServer.pairStart", err); null } // why: an unreadable value reads as the default
    }

    /** One look at a pairing: "approved" (the token is saved), "denied", "gone", "pending", or "error" */
    suspend fun pairPoll(id: String): String = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(normal(address) + "/pair/poll?id=$id").build()).execute().use { r ->
                if (r.code == 404) return@use "gone"
                if (!r.isSuccessful) return@use "error"
                val j = JSONObject(r.body?.string().orEmpty())
                val st = j.optString("status")
                if (st == "approved" && j.optString("token").isNotEmpty()) Prefs.setText("server_token", j.getString("token"))
                st
            }
        } catch (err: Exception) { LogFile.failed("MarqueeServer.pairPoll", err); "error" } // why: not reachable: the pairing screen keeps polling
    }

    /** Whether the server wants a token this TV doesn't have (so it should pair) */
    suspend fun needsPairing(): Boolean = connected && token.isEmpty() && withContext(Dispatchers.IO) {
        try { http.newCall(Request.Builder().url(normal(address) + "/server.json").build()).execute().use { it.code == 401 } } catch (err: Exception) { LogFile.failed("MarqueeServer.needsPairing", err); false } // why: not reachable: no pairing is asked for
    }

    /**
     * The server's event stream (GET /events): [onEvent] gets each event's name, such as "trakt.rows",
     * on the main thread, plus "connected" each time the stream (re)opens, so the caller can catch up on
     * what it missed. Reconnects by itself until the returned job is cancelled.
     */
    fun events(scope: CoroutineScope, onEvent: (String) -> Unit): Job = scope.launch(Dispatchers.IO) {
        val stream = http.newBuilder().readTimeout(70, TimeUnit.SECONDS).build()
        var wait = 2_000L
        while (true) {
            if (!connected) return@launch
            var open = false // why: whether this attempt got a stream, which the error alone can't say
            try {
                val call = stream.newCall(Request.Builder().url(normal(address) + "/events").build())
                // a blocked read ignores cancellation, so cancelling the job closes the connection
                val stop = coroutineContext[Job]?.invokeOnCompletion { call.cancel() }
                try { call.execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("events ${r.code}")
                    val src = r.body?.source() ?: throw java.io.IOException("no body")
                    wait = 2_000L
                    open = true
                    withContext(Dispatchers.Main) { onEvent("connected") }
                    while (true) {
                        val line = src.readUtf8Line() ?: break
                        if (line.startsWith("event:")) {
                            val name = line.removePrefix("event:").trim()
                            withContext(Dispatchers.Main) { onEvent(name) }
                        }
                    }
                } } finally { stop?.dispose() }
            } catch (err: Exception) {
                // cancelling closes the connection under the read, and an open stream drops when the TV sleeps or the
                // server restarts: both are normal (it reconnects after a growing wait). Failing to open one is not
                ensureActive()
                if (!open) LogFile.failed("MarqueeServer.events", err)
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(60_000L)
        }
    }

    /**
     * The server's name for the file a source plays: bt-<infoHash>-<fileIdx> for a file with an infoHash, else
     * fn-<sha1 of "filename|size"> (the file's name and byte size, from the add-on). Null when there's neither.
     */
    fun fileKey(json: JSONObject, fileName: String): String? {
        val hash = json.optString("infoHash").lowercase()
        if (Regex("^[0-9a-f]{40}$").matches(hash)) return "bt-$hash-${json.optInt("fileIdx", 0)}"
        if (fileName.isEmpty()) return null
        val size = json.optJSONObject("behaviorHints")?.optLong("videoSize", 0L) ?: 0L
        val sha = MessageDigest.getInstance("SHA-1").digest("$fileName|$size".toByteArray()).joinToString("") { "%02x".format(it) }
        return "fn-$sha"
    }
}
