package dev.icaruslab.marquee.marquee

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import timber.log.Timber

/**
 * Scrub pictures for a stream that says how to get them (its `scrub` hint, marquee-server docs/extensions.md), for one this
 * TV cannot read itself (an encrypted stream). `kind: "images"`: [url] gives one JPEG for the second put in place of
 * `{s}`, one every [everyS] seconds. Each picture is fetched, made small like [ScrubMaker]'s, shown as soon as it lands,
 * and the set goes to the Marquee server the same way (a part set about once a minute and on close, the full set at the
 * end), so the next play on any TV reuses it. Pictures wait while playback's buffer is low ([ready]). The link is never logged.
 */
class ScrubImages private constructor(
    private val url: String,
    private val everyS: Int,
    /** The server's name for this file and the title it is ("" when there is none) */
    private val key: String,
    private val title: String,
    private val lengthMs: () -> Long,
    private val positionMs: () -> Long,
    /** True while playback's buffer has room to spare: pictures are fetched only then */
    private val ready: () -> Boolean,
    private val onPictures: (ScrubThumbs) -> Unit,
    private val onCannot: (String) -> Unit,
    private val partEveryMs: Long,
) {
    @Volatile var progress = ScrubMaker.Progress()
        private set
    @Volatile private var stopped = false
    private var worker: Thread? = null
    private val unitMs = everyS * 1000L

    private fun log(s: String) { Timber.tag(SourceReads.TAG).i(s) }

    fun start() {
        worker = thread(name = "ScrubImages") {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST)
            try { run() } catch (_: InterruptedException) {} catch (t: Throwable) {
                if (!stopped) { log("images failed: ${t.javaClass.simpleName}"); Diagnostics.problem(Diagnostics.Kind.THUMBNAILS, "images failed: ${t.javaClass.simpleName}"); onCannot(t.javaClass.simpleName) }
            }
        }
    }

    fun stop() {
        stopped = true
        worker?.interrupt()
    }

    private val server get() = key.isNotEmpty() && MarqueeServer.connected

    /** Waits until playback has room to spare; false once stopped */
    private fun await(): Boolean {
        var waiting = false
        while (!stopped && !ready()) {
            if (!waiting) { waiting = true; progress = progress.copy(waiting = true) }
            Thread.sleep(250)
        }
        if (waiting) progress = progress.copy(waiting = false)
        return !stopped
    }

    private fun run() {
        while (lengthMs() <= 0) { Thread.sleep(500); if (stopped) return }
        val length = lengthMs()
        val n = (length / unitMs).toInt() + 1
        progress = ScrubMaker.Progress(total = n, waiting = true)
        val pics = arrayOfNulls<ByteArray>(n)
        // the server first (our own, on the home network): a whole set is used as it is, a part set is carried on
        if (server) {
            val had = try { askServer(length) } catch (err: Exception) { LogFile.failed("ScrubImages.run", err); null } // why: no server copy: the pictures are made on the TV
            val whole = had?.takeIf { it.second }?.first?.let { ScrubThumbs.parse(it) }
            if (whole != null) {
                onPictures(whole)
                log("images reuse: the server had ${whole.count} pictures")
                progress = ScrubMaker.Progress(final = true)
                return
            }
            (try { askPart(length, n) } catch (err: Exception) { LogFile.failed("ScrubImages.run", err); null })?.let { part -> // why: no answer leaves this part out; the screen shows what it has
                for (i in 0 until n) pics[i] = part[i]
                show(pics)
                log("images resumed: ${pics.count { it != null }} of $n pictures from the server")
            }
        }
        val now = (positionMs() / unitMs).toInt().coerceIn(0, n - 1)
        val each = (60_000L / unitMs).toInt().coerceAtLeast(1)
        // one a minute first, nearest the spot being watched; then the rest, onward from that spot and round
        val coarse = (0 until n step each).sortedBy { kotlin.math.abs(it - now) }
        val order = (coarse + (0 until n).map { (now + it) % n }.filter { it % each != 0 }).filter { pics[it] == null }
        var done = n - order.size
        progress = ScrubMaker.Progress(done, n, waiting = true)
        var sent = pics.count { it != null }
        var sentAt = SystemClock.elapsedRealtime()
        var logged = 0
        fun sendPart(why: String) {
            val have = pics.count { it != null }
            if (!server || have <= sent) return
            val bif = ScrubThumbs.partBif(pics, unitMs.toInt()) ?: return
            Thread.interrupted() // a close interrupts this thread; the send still goes
            try { log("images part sent ($why): ${put(bif, length, ".part.bif")}, $have of $n pictures, ${bif.size} bytes"); sent = have } catch (e: Exception) { log("images part send failed: ${e.javaClass.simpleName}") }
            sentAt = SystemClock.elapsedRealtime()
        }
        var finished = false
        try {
            for (i in order) {
                if (!await()) return
                pics[i] = try { picture(i * unitMs / 1000) } catch (e: InterruptedException) { throw e } catch (e: Exception) { log("image $i skipped: ${e.javaClass.simpleName}"); null }
                done++
                progress = ScrubMaker.Progress(done, n)
                if (pics[i] != null) {
                    show(pics)
                    val have = pics.count { it != null }
                    if (logged == 0 || have - logged >= 10) { logged = have; log("images $have/$n") }
                }
                if (SystemClock.elapsedRealtime() - sentAt >= partEveryMs) sendPart("minute")
            }
            finished = true
        } finally {
            if (!finished) sendPart("close")
        }
        val real = pics.count { it != null }
        log("images $real/$n final")
        progress = ScrubMaker.Progress(final = true)
        // a set with holes stays a part set: the server would hand it to every TV as the full set
        if (real * 100 < n * 95) { log("images upload skipped: $real of $n pictures"); sendPart("holes") }
        else if (server) ScrubThumbs.bif(pics, unitMs.toInt())?.let { bif ->
            try { log("images upload: ${put(bif, length, ".bif")}, $n pictures, ${bif.size} bytes") } catch (e: Exception) { log("images upload failed: ${e.javaClass.simpleName}") }
        }
    }

    /** The picture at second [s], made [WIDTH] wide like the ones this TV makes itself */
    private fun picture(s: Long): ByteArray? {
        val u = url.replace("{s}", s.toString())
        val bytes = http.newCall(Request.Builder().url(u).build()).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null } ?: return null
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        if (raw.width <= WIDTH) return bytes
        val small = Bitmap.createScaledBitmap(raw, WIDTH, ((WIDTH.toLong() * raw.height / raw.width).toInt()).coerceAtLeast(2), true)
        raw.recycle()
        return ByteArrayOutputStream(32 shl 10).also { small.compress(Bitmap.CompressFormat.JPEG, 85, it); small.recycle() }.toByteArray()
    }

    private fun show(pics: Array<ByteArray?>) {
        val have = pics.indices.filter { pics[it] != null }
        if (have.isEmpty()) return
        onPictures(ScrubThumbs.of(LongArray(have.size) { have[it] * unitMs }, Array(have.size) { pics[have[it]]!! }, "Stream's pictures"))
    }

    // ---- the server, as ScrubMaker asks it ----

    private fun serverUrl(length: Long, ext: String): okhttp3.HttpUrl? {
        val u = (MarqueeServer.normal(MarqueeServer.address) + "/scrub/$key$ext").toHttpUrlOrNull()?.newBuilder() ?: return null
        if (title.isNotEmpty()) u.addQueryParameter("title", title)
        if (length > 0) u.addQueryParameter("durationMs", length.toString())
        return u.build()
    }

    /** The server's set and whether it is whole; null when it has none (it is never asked to make one) */
    private fun askServer(length: Long): Pair<ByteArray?, Boolean>? {
        val u = serverUrl(length, ".bif")?.newBuilder()?.addQueryParameter("partial", "1")?.addQueryParameter("make", "0")?.build() ?: return null
        MarqueeServer.http.newCall(Request.Builder().url(u).build()).execute().use { r ->
            return if (r.code == 200) r.body?.bytes() to (r.header("X-Scrub-Final") != "0") else null
        }
    }

    private fun askPart(length: Long, n: Int): Array<ByteArray?>? {
        val u = serverUrl(length, ".part.bif") ?: return null
        MarqueeServer.http.newCall(Request.Builder().url(u).build()).execute().use { r ->
            if (r.code != 200) return null
            return ScrubThumbs.spots(r.body?.bytes() ?: return null, n, unitMs)
        }
    }

    private fun put(bif: ByteArray, length: Long, ext: String): Int {
        val u = serverUrl(length, ext) ?: return -1
        MarqueeServer.http.newCall(Request.Builder().url(u).put(bif.toRequestBody("application/octet-stream".toMediaType())).build()).execute().use { return it.code }
    }

    companion object {
        private const val WIDTH = 320
        private val http by lazy { Api.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build() }

        /**
         * The maker a stream's `scrub` hint asks for, or why there is none ("unknown kind" for a way this app does not
         * know: it makes nothing). Only `images` with a `{s}` link and a step of 1 s or more is known.
         */
        fun of(hint: JSONObject, key: String, title: String, lengthMs: () -> Long, positionMs: () -> Long, ready: () -> Boolean,
               onPictures: (ScrubThumbs) -> Unit, onCannot: (String) -> Unit, partEveryMs: Long): Pair<ScrubImages?, String?> {
            val kind = hint.optString("kind")
            if (kind != "images") return null to "unknown kind"
            val url = hint.optString("url")
            val every = hint.optInt("every", 10)
            if (!url.contains("{s}") || url.replace("{s}", "0").toHttpUrlOrNull() == null || every < 1) return null to "images hint without a usable link"
            return ScrubImages(url, every, key, title, lengthMs, positionMs, ready, onPictures, onCannot, partEveryMs) to null
        }
    }
}
