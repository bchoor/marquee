package com.notdxbi.dxbi.tv.marquee

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * marquee-server: the self-hosted server Marquee can connect to (Settings > Local library).
 * Without it Marquee works as before; with it, streams (Real-Debrid, Easynews) get scrub pictures.
 */
object MarqueeServer {
    val address: String get() = Prefs.text("server_url")
    val connected get() = address.isNotEmpty()

    fun normal(u: String) = u.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }

    internal val http by lazy { Api.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }

    /** Why [base] is not a working marquee-server with scrub pictures, or null when it is */
    suspend fun test(base: String): String? = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(normal(base) + "/server.json").build()).execute().use { r ->
                if (!r.isSuccessful) return@use "The server answered ${r.code}"
                val doc = JSONObject(r.body?.string().orEmpty())
                when {
                    doc.optString("name") != "marquee-server" -> "That isn't a marquee-server"
                    doc.optJSONObject("features")?.optBoolean("scrub") != true -> "The server has scrub pictures turned off"
                    else -> null
                }
            }
        } catch (e: Exception) { "Couldn't reach it (${e.message ?: e.javaClass.simpleName})" }
    }

    /**
     * The server's name for the file a source plays: bt-<infoHash>-<fileIdx> for a torrent, else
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

/**
 * Scrub pictures for one stream from marquee-server. The server makes them (one a minute first, then every
 * 10 s) and keeps them for good, so a second play is instant. This asks, waits as the server says, hands each
 * finished set to [onPictures] and reports how far it is in [progress]. [pause] (stopping playback) tells
 * the server to pause the job; the next play resumes it.
 */
class ServerScrub(
    private val key: String,
    private val streamUrl: String,
    private val title: String,
    /** The film's length once the player knows it (0 before) */
    private val lengthMs: () -> Long,
    private val onPictures: (ScrubThumbs) -> Unit,
) {
    /** How far the server is; [final] once the every-10-seconds set is in */
    data class Progress(val done: Int = 0, val total: Int = 0, val final: Boolean = false, val coarse: Boolean = false, val problem: String? = null) {
        val percent get() = if (total > 0) (done * 100 / total).coerceIn(0, 99) else 0
    }

    @Volatile var progress = Progress()
        private set
    private var job: Job? = null
    private val base = MarqueeServer.normal(MarqueeServer.address)

    fun start(scope: CoroutineScope) {
        job = scope.launch(Dispatchers.IO) {
            // the length lets the server reuse another file of the same title at once; wait a little for it
            var waited = 0
            while (lengthMs() <= 0 && waited < 15_000) { delay(500); waited += 500 }
            var first = true
            var tries = 0
            while (true) {
                val wait = try { ask(first).also { tries = 0 } } catch (e: Exception) {
                    if (++tries >= 4) { progress = progress.copy(problem = "can't reach the server"); return@launch }
                    10L
                }
                first = false
                if (wait < 0) return@launch
                delay(wait * 1000)
            }
        }
    }

    /** One request; the seconds to wait before the next, or -1 when there's nothing more to wait for */
    private fun ask(first: Boolean): Long {
        val u = (base + "/scrub/$key.bif").toHttpUrlOrNull()?.newBuilder() ?: return -1
        u.addQueryParameter("url", streamUrl).addQueryParameter("partial", "1")
        if (title.isNotEmpty()) u.addQueryParameter("title", title)
        lengthMs().takeIf { it > 0 }?.let { u.addQueryParameter("durationMs", it.toString()) }
        MarqueeServer.http.newCall(Request.Builder().url(u.build()).build()).execute().use { r ->
            val retry = r.header("Retry-After")?.toLongOrNull()
            when (r.code) {
                200 -> {
                    val final = r.header("X-Scrub-Final") != "0"
                    val bytes = r.body?.bytes() ?: return -1
                    ScrubThumbs.parse(bytes)?.let(onPictures)
                    if (final) { progress = Progress(final = true); return -1 }
                    progress = status() ?: progress.copy(coarse = true)
                    return (retry ?: 30).coerceIn(5, 60)
                }
                202 -> {
                    val j = JSONObject(r.body?.string().orEmpty())
                    progress = Progress(j.optInt("done"), j.optInt("total"), coarse = progress.coarse)
                    return (retry ?: 5).coerceIn(2, 60)
                }
                429 -> { progress = progress.copy(problem = "server busy"); return (retry ?: 60).coerceIn(10, 300) }
                else -> {
                    val why = try { JSONObject(r.body?.string().orEmpty()).optString("error") } catch (_: Exception) { "" }
                    progress = progress.copy(problem = why.ifEmpty { "server answered ${r.code}" })
                    return -1
                }
            }
        }
    }

    /** The job's progress while the one-a-minute set is already showing */
    private fun status(): Progress? = try {
        MarqueeServer.http.newCall(Request.Builder().url("$base/scrub/$key.json").build()).execute().use { r ->
            if (!r.isSuccessful) null else JSONObject(r.body?.string().orEmpty()).let { Progress(it.optInt("done"), it.optInt("total"), coarse = true) }
        }
    } catch (_: Exception) { null }

    /** Playback stopped: stop asking, and let the server pause the job (it keeps the pictures so far) */
    fun pause() {
        job?.cancel()
        job = null
        if (progress.final) return
        Thread {
            try { MarqueeServer.http.newCall(Request.Builder().url("$base/scrub/$key").delete().build()).execute().close() } catch (_: Exception) {}
        }.start()
    }
}
