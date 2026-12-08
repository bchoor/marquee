package com.notdxbi.dxbi.tv.marquee

import android.os.Handler
import android.os.Looper
import okhttp3.Request
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/**
 * A feednet (streammount) source's own running time, read from its file (Bikram, 2026-12-08 card "The app, per focused
 * card"): streammount's links carry no length, so a card showed the title's guess ("≈ 4h 0m" for a 4h 22m and a 2h 04m
 * file alike). Only the card the remote rests on is read: its first bytes, where an MKV's Info holds the Duration
 * (MkvIndex.front). Kept in memory for the app's life; nothing is guessed when the file says nothing.
 */
object FileRuns {
    private const val TAG = "MarqueeRuns"
    /** The first bytes hold the EBML header, the SeekHead and Info */
    private const val FRONT = 64 shl 10
    private val minutes = ConcurrentHashMap<String, Int>()
    private val asked = ConcurrentHashMap.newKeySet<String>()
    /** Pages waiting on a read that is already running: each is told when it ends, so none keeps a stale card */
    private val waiting = ConcurrentHashMap<String, MutableList<() -> Unit>>()
    private val main = Handler(Looper.getMainLooper())
    /** Its own client, as the player's: no cache, no Marquee headers; a link's login (searchsrc-style) handled by UrlLogin */
    private val http by lazy { UrlLogin.on(okhttp3.OkHttpClient.Builder()).connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).followRedirects(true).build() }

    /** The file's own running time in minutes, once read; null before (or when the file had none) */
    fun of(url: String): Int? = minutes[url]

    /** Sources read this way: a feednet card whose add-on states no running time of its own */
    fun wants(s: Source): Boolean = s.minutes == 0 && s.provider == "feednet" && s.url.startsWith("http")

    /** Reads [s]'s file once, off the main thread; [done] runs on the main thread when its length is in */
    fun read(s: Source, done: () -> Unit) {
        val url = s.url
        if (!wants(s)) return
        waiting.computeIfAbsent(url) { java.util.concurrent.CopyOnWriteArrayList() }.add(done)
        if (!asked.add(url)) return
        kotlin.concurrent.thread(name = "marquee-file-runs") {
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
                val us = MkvIndex.front(head)?.durationUs ?: -1L
                val min = ((us + 30_000_000) / 60_000_000).toInt()
                if (us > 0 && min in 1..600) {
                    minutes[url] = min
                    Timber.tag(TAG).i("length %d min read in %d ms (%s)", min, android.os.SystemClock.elapsedRealtime() - t, host)
                    waiting.remove(url)?.forEach { main.post(it) }
                } else Timber.tag(TAG).i("no length in the file's front (%s)", host)
            } catch (e: Exception) {
                // a failed read may be tried again on the next rest
                asked.remove(url)
                waiting.remove(url)
                Timber.tag(TAG).i("length read failed: %s (%s)", e.javaClass.simpleName, host)
            }
        }
    }
}
