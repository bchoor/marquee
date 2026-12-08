package com.notdxbi.dxbi.tv.marquee

import android.os.Handler
import android.os.Looper
import okhttp3.Request
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/**
 * A feednet (streammount) source's own running time and audio languages, read from its file. streammount's links carry no
 * length, so a card showed the title's guess ("≈ 4h 0m" for a 4h 22m and a 2h 04m file alike).
 * Every such card on the page is read automatically, one at a time, in list order (Bikram, 2026-12-08: "just do one
 * at a time ... go in sequence one at a time. Aram se"): only its first bytes, where an MKV's Info holds the Duration
 * and Tracks the languages (MkvIndex.front). Kept in memory for the app's life; nothing is guessed when the file says nothing.
 */
object FileRuns {
    private const val TAG = "MarqueeRuns"
    /** The first bytes hold the EBML header, the SeekHead, Info and Tracks */
    private const val FRONT = 64 shl 10
    private val minutes = ConcurrentHashMap<String, Int>()
    private val langs = ConcurrentHashMap<String, List<String>>()
    /** Links already read: not read again */
    private val tried = ConcurrentHashMap.newKeySet<String>()
    /** Links whose read failed, and when: tried again after [RETRY_MS] (on the page's next queue) */
    private val failed = ConcurrentHashMap<String, Long>()
    private const val RETRY_MS = 5 * 60_000L
    private val main = Handler(Looper.getMainLooper())
    /** Its own client, as the player's: no cache, no Marquee headers; a link's login (searchsrc-style) handled by UrlLogin */
    private val http by lazy { UrlLogin.on(okhttp3.OkHttpClient.Builder()).connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).followRedirects(true).build() }

    /** The links still to read, in the page's order; the main thread sets it, the one reader takes from its head */
    @Volatile private var pending: List<String> = emptyList()
    @Volatile private var changed: () -> Unit = {}
    /** The link being read now (its card pulses); null when idle */
    @Volatile var reading: String? = null
        private set
    private var running = false

    /** The file's own running time in minutes, once read; null before (or when the file had none) */
    fun of(url: String): Int? = minutes[url]

    /** The file's audio-track languages as flags, once read */
    fun langsOf(url: String): List<String> = langs[url].orEmpty()

    /** Sources read this way: a feednet card whose add-on states no running time of its own */
    fun wants(s: Source): Boolean = s.minutes == 0 && s.provider == "feednet" && s.url.startsWith("http")

    /** True while [s] waits for or is in its read (its card shows the pulse) */
    fun waits(s: Source): Boolean = wants(s) && (s.url == reading || (s.url !in tried && !failedLately(s.url)))

    private fun failedLately(url: String) = failed[url]?.let { android.os.SystemClock.elapsedRealtime() - it < RETRY_MS } ?: false

    /**
     * The page's sources: every feednet card not read yet is queued in this order, replacing what an earlier page queued.
     * One read at a time on one background thread; [onChange] runs on the main thread when a read starts and ends.
     */
    fun queue(sources: List<Source>, onChange: () -> Unit) {
        changed = onChange
        synchronized(this) {
            pending = sources.filter { waits(it) }.map { it.url }.distinct()
            if (pending.isEmpty() || running) return
            running = true
        }
        kotlin.concurrent.thread(name = "marquee-file-runs") {
            while (true) {
                val url = synchronized(this) {
                    // marked read and "reading" together, so its card keeps pulsing for the whole read
                    pending.firstOrNull { it !in tried && !failedLately(it) }?.also { tried += it; reading = it } ?: run { running = false; null }
                } ?: break
                Timber.tag(TAG).i("reading a file's front, %d more waiting (%s)", pending.count { it !in tried }, android.net.Uri.parse(url).host.orEmpty())
                main.post { changed() }
                val ok = readOne(url)
                synchronized(this) {
                    if (!ok) { tried -= url; failed[url] = android.os.SystemClock.elapsedRealtime() }
                    reading = null
                }
                main.post { changed() }
            }
        }
    }

    /** The page that queued [onChange] went away: nothing more is read for it (the read in flight finishes) */
    fun stop(onChange: () -> Unit) { synchronized(this) { if (changed === onChange) { pending = emptyList(); changed = {} } } }

    /** Reads one file's front; false when the read failed (tried again later) */
    private fun readOne(url: String): Boolean {
        val t = android.os.SystemClock.elapsedRealtime()
        val host = android.net.Uri.parse(url).host.orEmpty()
        try {
            val req = Request.Builder().url(url).header("Range", "bytes=0-${FRONT - 1}").build()
            val head = http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw java.io.IOException("status ${r.code}")
                val src = r.body?.source() ?: throw java.io.IOException("no body (${r.code})")
                val buf = okio.Buffer()
                while (buf.size < FRONT) if (src.read(buf, FRONT - buf.size) < 0) break
                buf.readByteArray(minOf(buf.size, FRONT.toLong()))
            }
            val f = MkvIndex.front(head)
            val us = f?.durationUs ?: -1L
            val min = ((us + 30_000_000) / 60_000_000).toInt()
            val flags = Langs.ofTracks(f?.audioLangs.orEmpty())
            if (flags.isNotEmpty()) langs[url] = flags
            if (us > 0 && min in 1..600) minutes[url] = min
            Timber.tag(TAG).i("length %s, %d languages, read in %d ms (%s)", if (minutes[url] != null) "$min min" else "none",
                flags.size, android.os.SystemClock.elapsedRealtime() - t, host)
            return true
        } catch (e: Exception) {
            Timber.tag(TAG).i("length read failed: %s (%s)", e.javaClass.simpleName, host)
            return false
        }
    }
}
