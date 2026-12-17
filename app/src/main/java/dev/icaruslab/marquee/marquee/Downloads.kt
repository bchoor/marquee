package dev.icaruslab.marquee.marquee

import android.app.Activity
import android.content.Context
import android.content.Intent
import dev.icaruslab.marquee.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Downloads, through your Marquee server's one generic door (marquee-server docs/extensions.md, "Download"): the app
 * never names the service behind it. The server lists the extensions that download (GET /downloads/extensions) and what
 * each takes (movie, episode, event); for a title the library doesn't have the extension finds its own item, lists
 * releases, takes the one picked, and says how far it is (GET /downloads). Whatever is behind it, the app shows one
 * DOWNLOAD badge and one DOWNLOADING n% card.
 */
object Downloads {
    /** Background reads (playlist, guide, server and probe checks) run here, not on raw threads, so they can be cancelled */
    private val work = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    private val JSON = "application/json".toMediaType()
    private val http by lazy { MarqueeServer.http.newBuilder().readTimeout(20, TimeUnit.SECONDS).build() }
    /** A release search can take a minute or more */
    private val slow by lazy { http.newBuilder().readTimeout(150, TimeUnit.SECONDS).build() }
    private val base get() = MarqueeServer.normal(MarqueeServer.address)

    /** A build and server address that can download at all; the Play build has no Download button */
    val enabledBuild get() = !BuildConfig.PLAY && Prefs.ready && MarqueeServer.connected

    /** What a download extension takes: [kinds] are "movie", "episode" and "event"; [send] is true when it takes another add-on's stream */
    class Extension(val id: String, val name: String, val kinds: Set<String>, val send: Boolean)

    @Volatile private var known: List<Extension> = emptyList()
    @Volatile private var knownAt = 0L
    @Volatile private var knownFor = ""
    @Volatile private var asking = false

    /**
     * The server's download extensions (GET /downloads/extensions), as last read; read again in the background every few
     * minutes (every 30 s while there are none, so an extension installed meanwhile shows at once), like MarqueeServer.has.
     */
    fun extensions(): List<Extension> {
        if (!MarqueeServer.connected) return emptyList()
        val keep = if (known.isNotEmpty()) 5 * 60_000L else 30_000L
        val stale = knownFor != MarqueeServer.address || System.currentTimeMillis() - knownAt > keep
        if (stale && !asking) { asking = true; work.launch { try { refreshExtensions() } finally { asking = false } } }
        return if (knownFor == MarqueeServer.address) known else emptyList()
    }

    /** Reads the extension list now (blocking) */
    fun refreshExtensions() {
        val a = MarqueeServer.address
        if (a.isEmpty()) return
        try {
            http.newCall(Request.Builder().url(MarqueeServer.normal(a) + "/downloads/extensions").header("Accept", "application/json").build()).execute().use { r ->
                if (!r.isSuccessful) { known = emptyList(); knownAt = System.currentTimeMillis(); knownFor = a; return }
                val text = r.body?.string().orEmpty().trim()
                val arr = if (text.startsWith("[")) JSONArray(text) else JSONObject(text.ifEmpty { "{}" }).optJSONArray("extensions")
                known = arr.objects().map { p ->
                    Extension(p.optString("id"), p.optString("name").ifEmpty { p.optString("id") }, p.optJSONArray("kinds").strings().toSet(), p.optBoolean("send"))
                }.filter { it.id.isNotEmpty() }
                knownAt = System.currentTimeMillis()
                knownFor = a
            }
        } catch (err: Exception) { LogFile.failed("extensions read", err) }
    }

    /** Whether this build and server can download a [kind] ("movie", "episode", "event") */
    fun enabled(kind: String) = enabledBuild && extensions().any { kind in it.kinds }
    /** Whether any download extension is there */
    val any get() = enabledBuild && extensions().isNotEmpty()
    /** Whether an extension takes another add-on's stream (the "download first" sources) */
    val canSend get() = enabledBuild && extensions().any { it.send }

    /** The server answered a call it doesn't have (an older server): the feature stays hidden */
    class Unsupported : Exception("your Marquee server can't do this yet")

    /** [soft] answers null for a 404 (nothing there) instead of failing */
    private suspend fun call(path: String, method: String = "GET", body: JSONObject? = null, long: Boolean = false, soft: Boolean = false): Any? =
        withContext(Dispatchers.IO) {
            val b = Request.Builder().url(base + path).header("Accept", "application/json")
            val payload = body?.toString()?.toRequestBody(JSON)
            when (method) {
                "POST" -> b.post(payload ?: "{}".toRequestBody(JSON))
                "DELETE" -> b.delete()
            }
            (if (long) slow else http).newCall(b.build()).execute().use { r ->
                val text = r.body?.string().orEmpty().trim()
                val why = try { JSONObject(text).optString("error") } catch (err: Exception) { LogFile.failed("Downloads.call", err); "" }.trim() // why: an unreadable value reads as the default
                if (r.code == 404 && soft) return@use null
                // a route this server doesn't have answers a bare 404 (no error text)
                if ((r.code == 404 || r.code == 405) && why.isEmpty()) throw Unsupported()
                if (!r.isSuccessful) throw ApiError(why.ifEmpty { "your Marquee server answered ${r.code}" })
                if (text.startsWith("[")) JSONArray(text) else JSONObject(text.ifEmpty { "{}" })
            }
        }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // ---- an item: the extension's own thing for a film, an episode or an event ----

    /** The ids the app has for a title; only what is set goes to the extension */
    class Ids(val imdb: String = "", val tmdb: Int = 0, val tvdb: Int = 0, val season: Int = 0, val episode: Int = 0,
              val event: String = "", val day: String = "", val name: String = "")

    /** The extension's item: its id there, where it is ("missing", "queued", "downloading", "ready") and whether it has its file */
    class Found(val extension: Extension, val kind: String, val ids: Ids, val id: String, val title: String, val state: String, val hasFile: Boolean)

    /** The extension that takes this [kind] finds its item for the ids; null when it has none (or no extension takes the kind) */
    suspend fun item(kind: String, ids: Ids): Found? {
        val p = extensions().firstOrNull { kind in it.kinds } ?: return null
        val q = buildList {
            if (ids.tmdb > 0) add("tmdb=${ids.tmdb}")
            if (ids.imdb.isNotEmpty()) add("imdb=" + enc(ids.imdb))
            if (ids.tvdb > 0) add("tvdb=${ids.tvdb}")
            if (ids.season > 0) add("season=${ids.season}")
            if (ids.episode > 0) add("episode=${ids.episode}")
            if (ids.event.isNotEmpty()) add("event=" + enc(ids.event))
            if (ids.day.isNotEmpty()) add("day=" + enc(ids.day))
            if (ids.name.isNotEmpty()) add("name=" + enc(ids.name))
        }.joinToString("&")
        val o = (call("/extensions/${p.id}/download/item?$q", soft = true) as? JSONObject)?.optJSONObject("item") ?: return null
        val id = o.optString("id").ifEmpty { return null }
        return Found(p, kind, ids, id, o.optString("title"), o.optString("state"), o.optBoolean("has_file"))
    }

    /** The same item asked again (its state and file) */
    suspend fun fresh(f: Found): Found? = item(f.kind, f.ids)

    // ---- releases ----

    /** The item's releases as sources (a search can take a minute or more); the extension's own rejected ones are left out */
    suspend fun releases(f: Found): List<Source> {
        val o = call("/extensions/${f.extension.id}/download/releases?item=" + enc(f.id), long = true) as JSONObject
        return o.optJSONArray("releases").objects().filter { !it.optBoolean("rejected") }.map { source(f, it) }
    }

    /** One release written out the way add-ons describe their streams, so the same ranking, cards and filters read it */
    internal fun source(f: Found, r: JSONObject): Source {
        val from = r.optString("source").ifEmpty { f.extension.name }
        val slug = from.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        val addon = Addon("download://${f.extension.id}", JSONObject().put("id", "download.${f.extension.id}.$slug").put("name", from))
        val size = r.optLong("size").takeIf { it > 0 }?.let { "%.2f GB".format(it / 1e9) }.orEmpty()
        val peers = r.optInt("peers", -1).takeIf { it >= 0 }?.let { "👤 $it" }.orEmpty()
        val title = r.optString("title")
        val json = JSONObject()
            .put("name", from)
            .put("title", listOf(title, listOf(size, r.optString("quality"), peers).filter { it.isNotEmpty() }.joinToString("  ")).filter { it.isNotEmpty() }.joinToString("\n"))
            .put("behaviorHints", JSONObject().put("filename", title))
            .put("release", JSONObject().put("id", r.optString("id")).put("extension", f.extension.id))
        return Source(addon, json)
    }

    /** Sends that exact release to the extension; the extension says it forgot an old search, so the same release is searched for again */
    suspend fun grab(f: Found, s: Source) {
        val r = s.json.optJSONObject("release") ?: throw ApiError("not a release")
        fun body(id: String) = JSONObject().put("item", f.id).put("release", id)
        try {
            call("/extensions/${f.extension.id}/download/grab", "POST", body(r.optString("id")), long = true)
        } catch (e: ApiError) {
            if (!e.message.orEmpty().contains("expired", true)) throw e
            val again = releases(f).firstOrNull { it.fileName == s.fileName }?.json?.optJSONObject("release") ?: throw ApiError("that release is gone now")
            call("/extensions/${f.extension.id}/download/grab", "POST", body(again.optString("id")), long = true)
        }
    }

    /** Removes the item and its files from the extension (for a download again) */
    suspend fun remove(f: Found, files: Boolean) {
        call("/extensions/${f.extension.id}/download/item/" + enc(f.id) + if (files) "?files=1" else "", "DELETE")
    }

    /** Hands another add-on's stream to the extension that takes streams, for [item] (the page's video id); returns where it went */
    suspend fun send(item: String, stream: JSONObject): String {
        val p = extensions().firstOrNull { it.send } ?: throw ApiError("no extension takes a stream")
        val o = call("/extensions/${p.id}/download/send", "POST", JSONObject().put("item", item).put("stream", stream), long = true) as JSONObject
        return o.optString("to").ifEmpty { p.name }
    }

    // ---- the queue ----

    /** One line of GET /downloads */
    class Entry(val extension: String, val key: String, val item: String, val title: String, val percent: Int, val speed: Long, val etaS: Long,
                val size: Long, val done: Long, val state: String, val peers: Int, val cancelInS: Long)

    private fun entry(o: JSONObject): Entry {
        val size = o.optLong("size")
        // "done" is the bytes fetched (an extension may say true for all of it)
        val done = when (val d = o.opt("done")) { is Number -> d.toLong(); is Boolean -> if (d) size else 0L; else -> 0L }
        return Entry(o.optString("extension"), o.optString("key"), o.optString("item"), o.optString("title"),
            o.optDouble("percent", 0.0).toInt().coerceIn(0, 100), o.optLong("speed"), o.optLong("eta_s"), size, done,
            o.optString("state"), o.optInt("peers", -1), o.optLong("cancel_in_s", -1))
    }

    /** The queue of every extension (GET /downloads), or only the entries for [keys] (item ids or stream keys) */
    suspend fun queue(keys: Collection<String>? = null): List<Entry> {
        val q = if (keys.isNullOrEmpty()) "" else "?keys=" + keys.joinToString(",") { enc(it) }
        return (call("/downloads$q") as JSONObject).optJSONArray("queue").objects().map { entry(it) }
    }

    /** Stops the download [key] on [extension]; false when it held nothing */
    suspend fun cancel(extension: String, key: String): Boolean =
        (call("/extensions/$extension/download/queue/" + enc(key), "DELETE", soft = true) as? JSONObject)?.optBoolean("ok", true) ?: false

    // ---- where one item is, as the page's line ----

    /** "⬇ Downloading 42% · 12.4 MB/s · 12 min left", "⏳ Queued", or null once it has left the queue; [done] when it has its file. [keys] name it in the queue (item id, stream key) */
    class Progress(val line: String?, val done: Boolean, val pct: Int = -1)

    suspend fun progress(keys: List<String>, f: Found?): Progress {
        val queued = queue(keys).firstOrNull { it.item in keys || it.key in keys }
        if (queued == null) {
            val has = try { f != null && fresh(f)?.hasFile == true } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (err: Exception) { LogFile.failed("Downloads.progress", err); false } // why: no answer leaves this part out; the screen shows what it has
            return Progress(if (has) "✓ Downloaded · ${Emby.serverName} adds it shortly" else null, has)
        }
        return progressOf(queued)
    }

    /** Stops whatever the queue holds for [keys] (else the item's own key on its extension); false when nothing was queued */
    suspend fun cancelFor(keys: List<String>, f: Found?): Boolean {
        val held = queue(keys).filter { it.item in keys || it.key in keys }
        if (held.isEmpty()) return f != null && cancel(f.extension.id, f.id)
        return held.map { cancel(it.extension.ifEmpty { f?.extension?.id.orEmpty() }, it.key) }.any { it }
    }

    internal fun progressOf(e: Entry): Progress {
        if (e.speed > 0) lastSpeed = e.speed.toDouble()
        val eta = e.etaS.takeIf { it > 0 }?.let { s ->
            val d = s / 86400; val h = (s % 86400) / 3600; val m = (s % 3600) / 60
            when { d > 0 -> "$d d $h h left"; h > 0 -> "$h h $m min left"; else -> "${maxOf(1, m)} min left" }
        }
        return when (e.state) {
            "ready" -> Progress("✓ Downloaded · ${Emby.serverName} adds it shortly", true)
            "failed" -> Progress("⚠ Download failed · ✕ to remove it", false)
            "stuck" -> Progress("⚠ Download stalled · ✕ to stop it", false)
            "queued" -> Progress("⏳ Queued", false)
            else -> Progress("⬇ " + listOfNotNull("Downloading ${e.percent}%", e.speed.takeIf { it > 0 }?.let { speedName(it.toDouble()) }, eta).joinToString(" · "), false, e.percent)
        }
    }

    /** The last speed a download ran at on this TV (bytes a second), for the picker's time estimates */
    var lastSpeed: Double
        get() = Prefs.text("dl_speed").toDoubleOrNull() ?: 0.0
        set(v) { if (v > 0) Prefs.setText("dl_speed", v.toLong().toString()) }

    /** "~25 min", "~2 h 10 min": how long [bytes] takes at the last speed seen; "" before any download */
    fun estimate(bytes: Double): String {
        val bps = lastSpeed.takeIf { it > 0 } ?: return ""
        if (bytes <= 0) return ""
        val min = maxOf(1, (bytes / bps / 60).toInt())
        return if (min >= 60) "~${min / 60} h ${min % 60} min" else "~$min min"
    }

    private val DISC = Regex("""\.(m2ts|iso)\b|\bBDMV\b|\bCOMPLETE[ ._-]?(UHD[ ._-]?)?BLU-?RAY\b|\bBD(25|50|66|100)\b|\bDISC\b|\bFULL[ ._-]?DISC\b""", RegexOption.IGNORE_CASE)
    /** A disc image (BDMV folders, m2ts, ISO): the library and the TV can't play it as one film file */
    fun disc(s: Source) = DISC.containsMatchIn(s.fileName + "\n" + s.json.optString("title"))

    /** 12.4 MB/s, 850 KB/s */
    private fun speedName(bytesPerSec: Double): String = when {
        bytesPerSec >= 1e6 -> String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSec / 1e6)
        else -> "${maxOf(1, (bytesPerSec / 1e3).toInt())} KB/s"
    }

    // ---- replays: the streams an extension offers for an event, through its add-on view ----

    /**
     * A replay's streams from the extension that takes events: the server shows the extension as an add-on
     * (/extensions/{id}/stremio) when it streams, so they rank and show like any add-on's, and OK plays one.
     * The extension may search live (a minute or more); empty when it has no item for the replay or no streams.
     */
    suspend fun replays(t: Item, day: String): List<Source> = offMain {
        if (!enabled("event")) return@offMain emptyList()
        val f = item("event", Ids(event = t.id, day = day, name = t.name)) ?: return@offMain emptyList()
        val manifestUrl = "$base/extensions/${f.extension.id}/stremio/manifest.json"
        val manifest = Api.read(manifestUrl, 10_000) { it }
        val addon = Addon(manifestUrl, JSONObject(manifest.toString()).put("id", "marquee.extension.${f.extension.id}").put("name", f.extension.name))
        val type = manifest.optJSONArray("types").strings().firstOrNull() ?: "movie"
        Api.read(addon.streamUrl(type, "${f.extension.id}:${f.id}"), 150_000) { j -> j.optJSONArray("streams").objects().map { Source(addon, it) } }
            .filter { it.url.isNotEmpty() }
    }

    /** A replay's copy in your library, once the extension says it has the file: Jellyfin's item by the event's name */
    suspend fun librarySources(t: Item, day: String): List<Source> {
        if (!enabled("event")) return emptyList()
        val f = item("event", Ids(event = t.id, day = day, name = t.name))?.takeIf { it.hasFile } ?: return emptyList()
        return Emby.byNames(listOf(f.title, t.name))
    }

    // ---- "download first" streams: an add-on's stream that isn't ready, which the extension fetches ----

    /** One download as the extension last said, for a source that waits for it */
    data class Status(val percent: Int, val speed: Long, val size: Long, val done: Long, val eta: Long, val ready: Boolean, val state: String, val peers: Int = -1, val cancelIn: Long = -1) {
        /** Nobody is sharing it or it failed: it will not finish (the extension cancels it after [cancelIn] s) */
        val stuck get() = !ready && (state == "stuck" || state == "failed")
        /** Sent from this TV, not on the extension's list yet */
        val sent get() = state == SENT
        /** Minutes until the extension cancels a stuck download, rounded up; null when it hasn't said */
        val cancelMin get() = if (cancelIn >= 0) (cancelIn + 59) / 60 else null
        /** The Sources card's flag */
        val badge get() = when {
            sent -> "SENT · WAITING"
            state == "failed" -> "FAILED"
            state == "stuck" -> "STUCK" + (cancelMin?.let { " · CANCELLING IN $it MIN" } ?: "")
            state == "queued" -> "QUEUED"
            else -> "DOWNLOADING $percent%"
        }
    }

    private const val SENT = "sent"
    /** How long a download this TV sent is remembered while the extension doesn't list it (debug builds: testDownloadSentMs) */
    @Volatile internal var sentFor = 30 * 60_000L

    /** By lower-case key: when this TV sent it, until the extension lists it, it is stopped, or [sentFor] passes (memory only) */
    private val sent = ConcurrentHashMap<String, Long>()

    /** Download was pressed: the card says SENT at once and picking it again never offers Download */
    fun markSent(key: String) { sent[key] = System.currentTimeMillis(); note("sent $key: remembered locally") }

    /** The send failed: the local note that it was sent goes */
    fun forgetSent(key: String) { sent.remove(key) }

    private fun sentStatus(key: String): Status? {
        val at = sent[key] ?: return null
        if (System.currentTimeMillis() - at > sentFor) { sent.remove(key); note("sent $key: dropped, never listed in ${sentFor / 1000} s"); return null }
        return Status(0, 0, 0, 0, 0, false, SENT)
    }

    /** By lower-case key: every download this TV has seen */
    private val seen = ConcurrentHashMap<String, Status>()
    /** Which extension listed a key last, for cancelling it */
    private val owner = ConcurrentHashMap<String, String>()
    @Volatile private var askedAt = 0L

    private val HASH = Regex("""(?<![0-9a-fA-F])[0-9a-fA-F]{40}(?![0-9a-fA-F])""")

    /** The stream's key: its info hash (a standard field of an add-on's stream), else the 40 hex characters in its link */
    fun keyOf(s: Source): String? =
        s.json.optString("infoHash").lowercase().takeIf { it.length == 40 } ?: HASH.find(s.url)?.value?.lowercase()

    /** A source that isn't ready yet, with an extension that can fetch it */
    fun waits(s: Source): Boolean = s.pending && keyOf(s) != null && canSend

    /** The download's progress for a source, as last read; null when nothing is downloading it */
    fun status(s: Source): Status? = if (s.pending) keyOf(s)?.let { statusOf(it) } else null

    private fun statusOf(key: String): Status? = seen[key] ?: sentStatus(key)

    /** Reads the given keys from the server (blocking, off the main thread); what it says is kept for [status] */
    fun fetch(keys: Collection<String>): Map<String, Status> {
        if (keys.isEmpty() || !MarqueeServer.connected) return emptyMap()
        val url = base + "/downloads?keys=" + keys.joinToString(",")
        http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("downloads ${r.code}")
            val all = JSONObject(r.body?.string().orEmpty()).optJSONArray("queue").objects().map { entry(it) }
            val out = HashMap<String, Status>()
            for (e in all) {
                val k = listOf(e.key, e.item).map { it.lowercase() }.firstOrNull { it in keys } ?: continue
                val s = Status(e.percent, e.speed, e.size, e.done, e.etaS, e.state == "ready", e.state, e.peers, e.cancelInS)
                out[k] = s
                seen[k] = s
                if (e.extension.isNotEmpty()) owner[k] = e.extension
                // the extension lists it now: the local entry has done its job
                if (sent.remove(k) != null) note("sent $k: listed, local entry dropped")
            }
            // asked about and not listed (stopped, or cancelled while stuck): back to DOWNLOAD FIRST
            for (k in keys) if (k !in out) seen.remove(k)
            return out
        }
    }

    /** Stops the download of [key]; null when done, else what went wrong */
    fun cancelStream(key: String): String? = try {
        val extension = owner[key] ?: extensions().firstOrNull { it.send }?.id ?: throw ApiError("no extension takes this")
        val req = Request.Builder().url(base + "/extensions/$extension/download/queue/" + enc(key)).delete().build()
        http.newCall(req).execute().use { r ->
            // 404: it no longer holds it, which is what Stop asked for
            if (r.isSuccessful || r.code == 404) { seen.remove(key); sent.remove(key); null } else "HTTP ${r.code}"
        }
    } catch (e: Exception) { e.message ?: e.javaClass.simpleName }

    /**
     * The Sources cards: reads the progress of the downloads among [sources] in the background (at most once
     * every 5 s) and calls [changed] on the main thread when any of them says something new.
     */
    fun refresh(scope: CoroutineScope, sources: List<Source>, changed: () -> Unit) {
        val keys = sources.filter { it.pending }.mapNotNull { keyOf(it) }.distinct()
        if (keys.isEmpty() || !MarqueeServer.connected) return
        val now = System.currentTimeMillis()
        if (now - askedAt < 4_000L) return
        askedAt = now
        scope.launch {
            // the local notes count too: one that runs out (never listed) redraws its card as DOWNLOAD FIRST
            val before = keys.associateWith { seen[it] to sent.containsKey(it) }
            try {
                withContext(Dispatchers.IO) {
                    // the first look after the app starts: read the extension list now, never skip because it isn't in yet
                    if (extensions().none { it.send }) refreshExtensions()
                    if (extensions().any { it.send }) fetch(keys)
                }
            } catch (err: Exception) { LogFile.failed("Downloads.refresh", err); return@launch } // why: no answer: the card keeps its last state
            keys.forEach { sentStatus(it) } // drops the notes that ran out
            if (keys.any { (seen[it] to sent.containsKey(it)) != before[it] }) changed()
        }
    }

    /** What the screen plays once the download is ready (Play.start again, past this screen); kept while it is up */
    @Volatile internal var onReady: ((Activity) -> Unit)? = null
    @Volatile internal var waiting: Source? = null
    @Volatile internal var waitingTitle = ""
    @Volatile internal var waitingItem = ""

    /** Opens the screen for [source] in the player's place; [item] is the page's video id, which the extension files it under */
    fun open(context: Context, source: Source, title: String, item: String, play: (Activity) -> Unit) {
        waiting = source
        waitingTitle = title
        waitingItem = item
        onReady = play
        val intent = Intent(context, DownloadActivity::class.java)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun note(text: String) { if (LogFile.debugLogging) Timber.tag("MarqueeDownload").d(text) }
}
