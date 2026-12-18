package dev.icaruslab.marquee.marquee

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import timber.log.Timber

/**
 * Pictures for the timeline while scrubbing (Netflix-style), read once when playback starts and kept in memory only.
 * - Jellyfin: the film's trickplay tiles (grids of small pictures, made by our Fast Trickplay plugin), a few downloads
 *   from our own server; each picture is cut out of its tile when it's shown.
 * - films from a link: BIF too, made on this TV or held by a Marquee server, see [ScrubMaker].
 */
class ScrubThumbs private constructor(
    /** Each picture's time in the film, in ms, ascending */
    private val times: LongArray,
    /** Where the pictures come from, for the stats line ("Jellyfin", "Marquee server") */
    val from: String,
    /** Pictures made on this TV: the maker's own array, one slot per spot, read as it fills (null: not made yet) */
    private val live: Array<ByteArray?>? = null,
    /** Decodes picture [n] */
    private val picture: (Int) -> Bitmap?,
) {
    /** Each picture's real time in ms (the keyframe it is of, seldom on its slot; -1: not known), same length as [times] */
    @Volatile var real: LongArray? = null

    private val decoded = LruCache<Int, Bitmap>(12)

    val count get() = live?.count { it != null } ?: times.size

    /** Picture [want] is the one asked for last; one decode runs at a time, always for the newest ask */
    @Volatile private var want = -1
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var shown: Bitmap? = null

    /**
     * The picture at or just before [ms] (null when there's none). Decoding (and finding the bars, once) runs on a
     * background thread: until it is in, the picture shown last
     * stands, and [ready] runs on the main thread once the new one can be shown.
     */
    fun at(ms: Long, ready: () -> Unit = {}): Bitmap? {
        val lo = slot(ms)
        if (lo < 0) return null
        decoded.get(lo)?.let { shown = it; return it }
        ask(lo, ready)
        return shown
    }

    /** Like [at], but only the picture of [ms]'s own spot once it is decoded: null until then (a chapter card shows no other spot's picture) */
    fun exact(ms: Long, ready: () -> Unit = {}): Bitmap? {
        val lo = slot(ms)
        if (lo < 0) return null
        decoded.get(lo)?.let { return it }
        ask(lo, ready)
        return null
    }

    /**
     * A chapter's card picture: the best of the scrub pictures made inside [from, to) ms, so a chapter that opens on a
     * fade does not show black. Until they are scored (on the decode thread) it is the picture of [from]'s own spot,
     * and [ready] runs once a better one can be shown. The rule is in docs/chapter-pictures.md.
     */
    fun best(from: Long, to: Long, ready: () -> Unit = {}): Bitmap? {
        val inside = times.indices.filter { times[it] in from until to && (live == null || live[it] != null) }
        if (inside.any { !scores.containsKey(it) }) rate(from, inside, ready)
        val top = inside.filter { (scores[it] ?: DUD) > DUD }.maxByOrNull { scores[it]!! }
        return top?.let { t -> chosen[from]?.takeIf { it.first == t }?.second } ?: exact(from, ready)
    }

    /** Each spot's score as a chapter picture ([DUD]: black, a fade or flat), and per chapter start its best spot's picture */
    private val scores = java.util.concurrent.ConcurrentHashMap<Int, Float>()
    private val chosen = java.util.concurrent.ConcurrentHashMap<Long, Pair<Int, Bitmap>>()
    private val rating = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /** Scores the chapter's spots not scored yet and keeps its best picture; one run per chapter at a time */
    private fun rate(from: Long, inside: List<Int>, ready: () -> Unit) {
        if (!rating.add(from)) return
        decoder.execute {
            try {
                for (n in inside) {
                    if (scores.containsKey(n)) continue
                    val pic = cut(n) ?: run { scores[n] = DUD; null } ?: continue
                    val s = score(pic)
                    scores[n] = s
                    val now = chosen[from]
                    if (s > DUD && (now == null || s > (scores[now.first] ?: DUD))) chosen[from] = n to pic
                }
            } finally { rating.remove(from) }
            if (LogFile.debugLogging) Timber.tag("MarqueeChapters").d("chapter at $from: best spot ${chosen[from]?.first}")
            main.post(ready)
        }
    }

    /** Picture [n] with its bars cut, decoded now on the decode thread (scoring leaves the scrub cache alone); null when it can't be read */
    private fun cut(n: Int): Bitmap? = decoded.get(n) ?: make(n)

    private fun make(n: Int): Bitmap? {
        val raw = try { picture(n) } catch (err: Exception) { LogFile.failed("ScrubThumbs.decode", err); null } ?: return null // why: a picture that cannot be read is skipped
        val cut = bars
        return if (cut > 0 && raw.height > 2 * cut) Bitmap.createBitmap(raw, 0, cut, raw.width, raw.height - 2 * cut) else raw
    }

    /** The spot whose picture stands for [ms]; -1 when there is none yet */
    private fun slot(ms: Long): Int {
        if (times.isEmpty()) return -1
        var lo = 0
        var hi = times.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (times[mid] <= ms) lo = mid else hi = mid - 1
        }
        // a spot not made yet shows the nearest earlier one that is
        if (live != null) { while (lo >= 0 && live[lo] == null) lo-- ; if (lo < 0) return -1 }
        // a picture is of a keyframe, whose real time is not its slot's: of this slot's and the next one's (the keyframe
        // before the slot after, which may lie between the position and it), the one whose real time is nearer wins
        real?.let { r ->
            val next = lo + 1
            if (r.size == times.size && lo < r.size && next < times.size && r[lo] >= 0 && r[next] >= 0 && (live == null || live[next] != null) &&
                kotlin.math.abs(r[next] - ms) < kotlin.math.abs(r[lo] - ms)) lo = next
            if (lo < r.size && dev.icaruslab.marquee.BuildConfig.DEBUG) Timber.tag("MarqueeScrub").d("at $ms: slot $lo, keyframe ${r[lo]}")
        }
        return lo
    }

    private fun ask(n: Int, ready: () -> Unit) {
        want = n
        if (!running.compareAndSet(false, true)) return
        decoder.execute {
            try {
                while (true) {
                    val w = want
                    if (decoded.get(w) == null) decode(w)
                    if (want == w) break
                }
            } finally { running.set(false) }
            main.post(ready)
            // asked for another while this one finished
            if (decoded.get(want) == null) ask(want, ready)
        }
    }

    private fun decode(n: Int) {
        val pic = make(n) ?: return
        decoded.put(n, pic)
        if (LogFile.debugLogging) Timber.tag("MarqueeScrub").d("decoded picture $n on ${Thread.currentThread().name}")
    }

    /**
     * Black bars baked into the pictures (a wide film letterboxed in 16:9), in rows cut from the top and the bottom.
     * Found once from a few pictures across the film: the thinnest dark edge any of them has, so a dark scene can't
     * make it bigger. The scrub card then sizes itself to what's left, so it shows the film's own shape, no bars.
     */
    private val bars: Int get() {
        if (barsFound >= 0) return barsFound
        val have = live?.let { l -> l.indices.filter { l[it] != null } } ?: times.indices.toList()
        val b = findBars(have)
        // pictures still being made: a guess from a few is not kept, and pictures cut by an older guess are cut again
        if (live == null || have.size >= 9 || have.size == live.size) { if (b != guess) decoded.evictAll(); barsFound = b } else guess = b
        return b
    }
    @Volatile private var barsFound = -1
    @Volatile private var guess = 0

    private fun findBars(have: List<Int>): Int {
        val n = have.size
        if (n == 0) return 0
        var best = Int.MAX_VALUE
        var height = 0
        for (i in (1..9).map { have[(n * it / 10).coerceIn(0, n - 1)] }.distinct()) {
            val b = try { picture(i) } catch (err: Exception) { LogFile.failed("ScrubThumbs.findBars", err); null } ?: continue // why: a picture that cannot be read is skipped
            height = b.height
            val top = darkRows(b, top = true)
            // an all-dark picture (a fade) says nothing about the bars
            if (top >= b.height / 2) continue
            best = minOf(best, top, darkRows(b, top = false))
        }
        // under 3% of the height is JPEG edge noise, not bars
        return if (best == Int.MAX_VALUE || best * 100 < height * 3) 0 else best
    }

    /** How many rows from the top (or bottom) of [b] are near black */
    private fun darkRows(b: Bitmap, top: Boolean): Int {
        val row = IntArray(b.width)
        for (k in 0 until b.height / 2) {
            b.getPixels(row, 0, b.width, 0, if (top) k else b.height - 1 - k, b.width, 1)
            if (row.any { p -> maxOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF) > 32 }) return k
        }
        return b.height / 2
    }

    companion object {
        /** A spot that can't be a chapter picture */
        private const val DUD = -1f

        /**
         * How good [b] is as a chapter picture: brightness + contrast + 2 x detail, each 0..1 (detail = the mean of a
         * 3x3 edge filter on the brightness). Black, a fade or a flat frame (brightness under 8% or contrast under 5%) is
         * a [DUD]. See docs/chapter-pictures.md.
         */
        fun score(b: Bitmap): Float {
            val w = b.width; val h = b.height
            if (w < 3 || h < 3) return DUD
            val px = IntArray(w * h)
            b.getPixels(px, 0, w, 0, 0, w, h)
            val luma = FloatArray(px.size) { val p = px[it]; 0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF) }
            val mean = luma.average().toFloat()
            val sd = kotlin.math.sqrt(luma.fold(0.0) { a, v -> a + (v - mean) * (v - mean) } / luma.size).toFloat()
            var edges = 0.0
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                var around = 0f
                for (dy in -1..1) for (dx in -1..1) if (dx != 0 || dy != 0) around += luma[i + dy * w + dx]
                edges += (8 * luma[i] - around).coerceIn(0f, 255f)
            }
            val bright = mean / 255; val contrast = sd / 255; val detail = (edges / (w * h) / 255).toFloat()
            return if (bright < 0.08f || contrast < 0.05f) DUD else bright + contrast + 2 * detail
        }


        /** Every scrub picture is decoded here, one at a time */
        private val decoder = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "marquee-scrub-decode") }
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private val http by lazy { Api.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }
        private val EMBY_STREAM = Regex("""^(https?://.+)/Videos/([^/?]+)/stream[^?]*\?(.*)$""", RegexOption.IGNORE_CASE)

        /** True for a stream from our own media server (Jellyfin), which makes its own pictures */
        fun isLibrary(streamUrl: String) = EMBY_STREAM.matches(streamUrl)

        /** The scrub pictures for this stream, or null when it has none (not our media server, or not made yet) */
        suspend fun load(streamUrl: String): ScrubThumbs? {
            val m = EMBY_STREAM.find(streamUrl) ?: return null
            val params = m.groupValues[3].split('&').mapNotNull { p ->
                val i = p.indexOf('=')
                if (i <= 0) null else p.substring(0, i).lowercase() to p.substring(i + 1)
            }.toMap()
            return withContext(Dispatchers.IO) {
                try {
                    // Jellyfin takes its token as ApiKey (see Emby.kt)
                    val jfKey = m.groupValues[3].split('&').firstOrNull { it.startsWith("ApiKey=") }?.substringAfter('=')
                    jfKey?.let { jellyfin(m.groupValues[1], m.groupValues[2], params["mediasourceid"], it) }
                } catch (err: Exception) { LogFile.failed("ScrubThumbs.load", err); null } // why: no answer leaves this part out; the screen shows what it has
            }
        }

        private fun fetch(url: String): ByteArray? =
            http.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }

        /**
         * Jellyfin trickplay: the item's "Trickplay" field says, per media source and width, the picture size, the tile grid
         * (TileWidth x TileHeight pictures per tile), the count and the interval. Tile t is /Videos/{id}/Trickplay/{width}/{t}.jpg;
         * picture n is in tile n / (grid), at column (n % grid) % TileWidth, row (n % grid) / TileWidth, shown at n x interval.
         * The tiles are fetched all at once (a 2 h film at 320 px is about 7 tiles, ~8 MB) and kept as JPEG bytes.
         */
        private suspend fun jellyfin(base: String, itemId: String, sourceId: String?, key: String): ScrubThumbs? {
            val k = URLEncoder.encode(java.net.URLDecoder.decode(key, "UTF-8"), "UTF-8")
            val item = fetch("$base/Items/$itemId?Fields=Trickplay&ApiKey=$k")?.let { JSONObject(String(it)) } ?: return null
            val all = item.optJSONObject("Trickplay") ?: return null
            val forSource = (sourceId?.let { all.optJSONObject(java.net.URLDecoder.decode(it, "UTF-8")) }
                ?: all.keys().asSequence().firstOrNull()?.let { all.optJSONObject(it) }) ?: return null
            // the width nearest 320 (the scrub card shows them at 176 dp)
            val width = forSource.keys().asSequence().mapNotNull { it.toIntOrNull() }.minByOrNull { kotlin.math.abs(it - 320) } ?: return null
            val info = forSource.optJSONObject(width.toString()) ?: return null
            val w = info.optInt("Width"); val h = info.optInt("Height")
            val cols = info.optInt("TileWidth"); val rows = info.optInt("TileHeight")
            val count = info.optInt("ThumbnailCount"); val every = info.optLong("Interval")
            if (w <= 0 || h <= 0 || cols <= 0 || rows <= 0 || count <= 0 || every <= 0) return null
            val grid = cols * rows
            val tiles = coroutineScope {
                (0 until (count + grid - 1) / grid).map { t ->
                    async { fetch("$base/Videos/$itemId/Trickplay/$width/$t.jpg?ApiKey=$k") }
                }.awaitAll()
            }
            // the pictures up to the first missing tile
            val have = tiles.indexOfFirst { it == null }.let { if (it < 0) count else minOf(count, it * grid) }
            if (have <= 0) return null
            val decoders = arrayOfNulls<BitmapRegionDecoder>(tiles.size)
            return ScrubThumbs(LongArray(have) { it * every }, "Jellyfin") { n ->
                val t = n / grid
                val d = decoders[t] ?: tiles[t]!!.let { b ->
                    @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(b, 0, b.size, false)
                }!!.also { decoders[t] = it }
                val col = (n % grid) % cols
                val row = (n % grid) / cols
                d.decodeRegion(Rect(col * w, row * h, col * w + w, row * h + h), null)
            }
        }

        /** Pictures made on this TV ([ScrubMaker]): [jpegs]\[i] is shown from [times]\[i] ms */
        fun of(times: LongArray, jpegs: Array<ByteArray>, from: String): ScrubThumbs =
            ScrubThumbs(times, from) { n -> BitmapFactory.decodeByteArray(jpegs[n], 0, jpegs[n].size) }

        /** The maker's pictures as it makes them: [spots]\[i] is the picture at i x [unitMs], read from memory as it fills */
        fun live(spots: Array<ByteArray?>, real: LongArray, unitMs: Long, from: String): ScrubThumbs =
            ScrubThumbs(LongArray(spots.size) { it * unitMs }, from, spots) { n -> spots[n]?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.also { it.real = real }

        /**
         * The keyframe times kept beside a set, one little-endian uint32 ms per spot (all ones: no picture there). [filled]
         * lays a spot without a picture onto the one before, as [bif] does with the pictures. The BIF itself stays standard.
         */
        fun times(pics: Array<ByteArray?>, real: LongArray, filled: Boolean): ByteArray {
            val out = java.nio.ByteBuffer.allocate(4 * pics.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var last = real.firstOrNull { it >= 0 } ?: 0L
            for (i in pics.indices) {
                val t = if (pics[i] != null && real[i] >= 0) real[i] else -1L
                if (t >= 0) last = t
                out.putInt(if (t >= 0) t.toInt() else if (filled) last.toInt() else -1)
            }
            return out.array()
        }

        /** A spot with no picture in a times file: all ones */
        private const val UNSET = (1L shl 32) - 1

        /** The times of [spots] spots from [times]; null when the count does not fit */
        fun readTimes(b: ByteArray, spots: Int): LongArray? {
            if (b.size != 4 * spots) return null
            return LongArray(spots) { u32(b, 4 * it).let { v -> if (v >= UNSET) -1L else v } }
        }

        /**
         * The BIF file for [pics] (picture i at i x [unitMs]), laid out as marquee-server writes it: a spot with no
         * picture repeats the one before it. Null when there is no picture at all.
         */
        fun bif(pics: Array<ByteArray?>, unitMs: Int): ByteArray? {
            var last = pics.firstOrNull { it != null } ?: return null
            val filled = Array(pics.size) { i -> pics[i]?.also { last = it } ?: last }
            val n = filled.size
            val out = java.nio.ByteBuffer.allocate(64 + 8 * (n + 1) + filled.sumOf { it.size }).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            out.put(byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A)).putInt(0).putInt(n).putInt(unitMs)
            out.position(64)
            var at = 64 + 8 * (n + 1)
            for (i in 0 until n) { out.putInt(i).putInt(at); at += filled[i].size }
            out.putInt(-1).putInt(at)
            for (p in filled) out.put(p)
            return out.array()
        }

        /**
         * The pictures made so far, as marquee-server keeps them (`.part.bif`): one entry per spot (picture i at
         * i x [unitMs]), an empty entry for a spot not made yet. Null when there is no picture at all.
         */
        fun partBif(pics: Array<ByteArray?>, unitMs: Int): ByteArray? {
            if (pics.none { it != null }) return null
            val n = pics.size
            val out = java.nio.ByteBuffer.allocate(64 + 8 * (n + 1) + pics.sumOf { it?.size ?: 0 }).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            out.put(byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A)).putInt(0).putInt(n).putInt(unitMs)
            out.position(64)
            var at = 64 + 8 * (n + 1)
            for (i in 0 until n) { out.putInt(i).putInt(at); at += pics[i]?.size ?: 0 }
            out.putInt(-1).putInt(at)
            for (p in pics) if (p != null) out.put(p)
            return out.array()
        }

        /** Each spot's JPEG of a part set ([partBif]) laid onto [n] spots of [unitMs]; null when it is not one */
        fun spots(b: ByteArray, n: Int, unitMs: Long): Array<ByteArray?>? {
            val magic = byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A)
            if (b.size < 72 || !b.copyOfRange(0, 8).contentEquals(magic)) return null
            val count = u32(b, 12).toInt()
            val unit = u32(b, 16).takeIf { it > 0 } ?: 1000L
            if (count <= 0 || 64 + (count + 1) * 8 > b.size) return null
            val out = arrayOfNulls<ByteArray>(n)
            for (e in 0 until count) {
                val start = u32(b, 64 + e * 8 + 4).toInt()
                val end = u32(b, 64 + (e + 1) * 8 + 4).toInt()
                if (end <= start || start < 0 || end > b.size) continue
                val i = (u32(b, 64 + e * 8) * unit / unitMs).toInt()
                if (i in 0 until n) out[i] = b.copyOfRange(start, end)
            }
            return out
        }

        private fun u32(b: ByteArray, at: Int): Long =
            (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
                ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)

        /**
         * BIF (Roku's format, which marquee-server serves): 8-byte magic, version, picture count, ms per time unit,
         * then from byte 64 a (time, offset) pair per picture and a closing pair whose time is all ones (end marker).
         */
        fun parse(b: ByteArray): ScrubThumbs? {
            val magic = byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0D, 0x0A, 0x1A, 0x0A)
            if (b.size < 72 || !b.copyOfRange(0, 8).contentEquals(magic)) return null
            val count = u32(b, 12).toInt()
            val unit = u32(b, 16).takeIf { it > 0 } ?: 1000L
            if (count <= 0 || 64 + (count + 1) * 8 > b.size) return null
            val times = LongArray(count) { u32(b, 64 + it * 8) * unit }
            val offsets = IntArray(count + 1) { u32(b, 64 + it * 8 + 4).toInt() }
            return ScrubThumbs(times, "Marquee server") { n ->
                val start = offsets[n]
                val len = offsets[n + 1] - start
                if (start < 0 || len <= 0 || start + len > b.size) null else BitmapFactory.decodeByteArray(b, start, len)
            }
        }
    }
}
