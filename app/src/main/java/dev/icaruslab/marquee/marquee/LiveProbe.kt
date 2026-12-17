package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.launch
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Quiet checks of a live channel's other sources.
 * Like tasting each pot on the stove one spoon at a time, only while the meal on the table is going fine.
 * One source at a time, off the main thread: its playlist (picture size, bitrate, sound language), then the newest
 * segment, timed (delivery = seconds of video per second of download; start = until its first byte).
 * A host that refuses (401/403/429) is never asked again, so a one-connection account never loses the playing stream.
 * Results are kept 6 h per source address. Logs hosts only, never addresses.
 */
object LiveProbe {
    /** Background reads (playlist, guide, server and probe checks) run here, not on raw threads, so they can be cancelled */
    private val work = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    class Result(val height: Int, val bits: Long?, val delivery: Float?, val startMs: Long?, val lang: String?, val error: String? = null) {
        val res get() = if (height > 0) "${height}p" else ""
    }

    private const val KEEP_MS = 6 * 60 * 60_000L
    private class Kept(val at: Long, val r: Result)
    private val kept = ConcurrentHashMap<String, Kept>()
    private val refused = ConcurrentHashMap.newKeySet<String>()
    private val main = Handler(Looper.getMainLooper())
    private val http = UrlLogin.on(OkHttpClient.Builder()).connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    @Volatile private var call: Call? = null
    @Volatile private var gen = 0
    /** A check is running */
    @Volatile var busy = false; private set

    fun host(url: String) = try { java.net.URI(url).let { u -> u.host.orEmpty() + if (u.port > 0) ":${u.port}" else "" } } catch (err: Exception) { LogFile.failed("LiveProbe.host", err); "" } // why: an unreadable value reads as the default
    fun known(url: String): Result? = kept[url]?.takeIf { SystemClock.elapsedRealtime() - it.at < KEEP_MS }?.r
    fun refuses(url: String) = host(url) in refused
    /** A source whose check failed in the last 5 min (kept across source switches; then it is checked again) */
    private val failed = ConcurrentHashMap<String, Long>()
    /** Hold OK on a source: what is known about it is dropped, so it is checked again */
    fun forget(url: String) { kept.remove(url); failed.remove(url) }
    fun bad(url: String) = failed[url]?.let { SystemClock.elapsedRealtime() - it < badMs() } == true
    /** 5 min; debug builds can shorten it (debug.marquee.probebad, seconds) for sports-probe.sh P5 */
    fun badMs() = debugProp("probebad").toLongOrNull()?.times(1000L) ?: (5 * 60_000L)

    /** Stops the running check (a stall, a new channel); its result is dropped */
    fun cancel(why: String) {
        if (!busy) return
        gen++
        call?.cancel()
        busy = false
        if (LogFile.debugLogging) Timber.tag("MarqueeLive").d("probe stopped: $why")
    }

    /** Checks [url] on a worker thread; [done] runs on the main thread, unless it was cancelled */
    fun start(url: String, label: String, done: (Result) -> Unit) {
        if (busy) return
        busy = true
        val my = ++gen
        work.launch {
            val r = try { probe(url, my) } catch (e: Exception) { Result(0, null, null, null, null, e.javaClass.simpleName) }
            main.post {
                if (my != gen) return@post
                busy = false
                if (r.error != null) failed[url] = SystemClock.elapsedRealtime()
                if (r.error == null) kept[url] = Kept(SystemClock.elapsedRealtime(), r)
                if (LogFile.debugLogging) Timber.tag("MarqueeLive").d(
                    if (r.error == "refused") "probe $label: host ${host(url)} refused this source (others still checked)"
                    else "probe $label: res ${r.res.ifEmpty { "?" }}, bitrate ${r.bits?.let { "%.1f Mbps".format(Locale.US, it / 1e6) } ?: "?"}, " +
                        "delivery ${r.delivery?.let { "%.2f".format(Locale.US, it) } ?: "?"}, start ${r.startMs ?: "?"} ms, audio ${r.lang ?: "?"}" +
                        (r.error?.let { ", failed $it" } ?: "") + ", host ${host(url)}")
                done(r)
            }
        }
    }

    private class Got(val code: Int, val text: String?, val bytes: Long, val firstMs: Long, val ms: Long, val finalUrl: String)

    private fun get(url: String, my: Int, text: Boolean, t0: Long): Got {
        if (my != gen) throw InterruptedException()
        val c = http.newCall(Request.Builder().url(url).build())
        call = c
        c.execute().use { r ->
            val first = SystemClock.elapsedRealtime() - t0
            if (!r.isSuccessful) return Got(r.code, null, 0, first, 0, url)
            val body = r.body ?: return Got(r.code, null, 0, first, 0, url)
            val began = SystemClock.elapsedRealtime()
            if (text) {
                val src = body.source()
                src.request(512 * 1024L)
                val s = src.buffer.readUtf8()
                return Got(r.code, s, s.length.toLong(), first, SystemClock.elapsedRealtime() - began, r.request.url.toString())
            }
            val src = body.source()
            val buf = okio.Buffer()
            var n = 0L
            while (true) {
                if (my != gen) throw InterruptedException()
                val k = src.read(buf, 64 * 1024L)
                if (k < 0) break
                n += k
                buf.clear()
            }
            return Got(r.code, null, n, first, SystemClock.elapsedRealtime() - began, r.request.url.toString())
        }
    }

    private fun refusedCode(c: Int) = c == 401 || c == 403 || c == 429

    private fun attrs(line: String): Map<String, String> = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""").findAll(line.substringAfter(':'))
        .associate { it.groupValues[1] to it.groupValues[2].trim('"') }

    private fun probe(url: String, my: Int): Result {
        val t0 = SystemClock.elapsedRealtime()
        val top = get(url, my, true, t0)
        if (refusedCode(top.code)) return Result(0, null, null, null, null, "refused")
        val text = top.text ?: return Result(0, null, null, null, null, "HTTP ${top.code}")
        if (!text.trimStart().startsWith("#EXTM3U")) return Result(0, null, null, top.firstMs, null, "not HLS")
        val lines = text.lines().map { it.trim() }
        var height = 0; var bits: Long? = null; var lang: String? = null
        var media = text; var mediaUrl = top.finalUrl
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            // a multivariant playlist: its best variant (the player climbs to it on a good line), and that variant's sound
            val variants = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }.mapNotNull { i ->
                val uri = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return@mapNotNull null
                attrs(lines[i]) to uri
            }
            val (a, uri) = variants.maxByOrNull { it.first["BANDWIDTH"]?.toLongOrNull() ?: 0 } ?: return Result(0, null, null, null, null, "no variants")
            height = a["RESOLUTION"]?.substringAfter('x')?.toIntOrNull() ?: 0
            bits = a["BANDWIDTH"]?.toLongOrNull()
            val audios = lines.filter { it.startsWith("#EXT-X-MEDIA") }.map { attrs(it) }.filter { it["TYPE"] == "AUDIO" && (a["AUDIO"] == null || it["GROUP-ID"] == a["AUDIO"]) }
            lang = (audios.firstOrNull { it["DEFAULT"] == "YES" } ?: audios.firstOrNull())?.get("LANGUAGE")?.ifEmpty { null }
            mediaUrl = java.net.URI(top.finalUrl).resolve(uri).toString()
            val m = get(mediaUrl, my, true, t0)
            if (refusedCode(m.code)) return Result(height, bits, null, null, lang, "refused")
            media = m.text ?: return Result(height, bits, null, null, lang, "HTTP ${m.code}")
        }
        // the newest segment: the one a player would fetch next
        val ml = media.lines().map { it.trim() }
        val last = ml.indices.lastOrNull { ml[it].startsWith("#EXTINF") } ?: return Result(height, bits, null, null, lang, "no segments")
        val secs = ml[last].substringAfter(':').substringBefore(',').toFloatOrNull() ?: return Result(height, bits, null, null, lang, "no length")
        val seg = ml.drop(last + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return Result(height, bits, null, null, lang, "no segments")
        val s = get(java.net.URI(mediaUrl).resolve(seg).toString(), my, false, t0)
        if (refusedCode(s.code)) return Result(height, bits, null, null, lang, "refused")
        if (s.bytes <= 0) return Result(height, bits, null, null, lang, "HTTP ${s.code}")
        val delivery = secs * 1000f / maxOf(s.ms + 1, 1)
        return Result(height, bits ?: (s.bytes * 8 / secs).toLong(), delivery, s.firstMs, lang)
    }

    /** A checked source's details for a card or a list line: 1080p · English · 2.4× (empty: not checked, or it failed) */
    fun summary(url: String): String = known(url)?.takeIf { it.error == null }?.let { r ->
        listOf(r.res, langName(r.lang), r.delivery?.let { "%.1f×".format(Locale.US, it) } ?: "").filter { it.isNotEmpty() }.joinToString(" · ")
    }.orEmpty()

    /** Two language codes name the same language ("en", "eng", "en-US") */
    fun sameLang(a: String?, b: String?): Boolean {
        if (a.isNullOrEmpty() || b.isNullOrEmpty()) return false
        fun three(l: String) = try { Locale.forLanguageTag(l.replace('_', '-')).isO3Language } catch (err: Exception) { LogFile.failed("LiveProbe.three", err); l.lowercase() } // why: an unreadable value reads as the default
        return three(a).equals(three(b), ignoreCase = true)
    }

    /** "English" for "en" */
    fun langName(l: String?): String = if (l.isNullOrEmpty()) "" else Locale.forLanguageTag(l).getDisplayLanguage(Locale.ENGLISH).ifEmpty { l }
}
