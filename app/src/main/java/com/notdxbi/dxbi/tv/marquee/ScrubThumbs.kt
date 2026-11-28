package com.notdxbi.dxbi.tv.marquee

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

/**
 * Pictures for the timeline while scrubbing (Netflix-style), read once when playback starts and kept in memory only.
 * - Jellyfin: the film's trickplay tiles (grids of small pictures, made by our Fast Trickplay plugin), a few downloads
 *   from our own server; each picture is cut out of its tile when it's shown.
 * - Emby: the film's preview file (BIF: one small JPEG per picture, made by Emby's "Video preview images").
 * - marquee-server streams: BIF too, see [ServerScrub].
 */
class ScrubThumbs private constructor(
    /** Each picture's time in the film, in ms, ascending */
    private val times: LongArray,
    /** Where the pictures come from, for the stats line ("Jellyfin", "Emby") */
    val from: String,
    /** Decodes picture [n] */
    private val picture: (Int) -> Bitmap?,
) {
    private val decoded = LruCache<Int, Bitmap>(12)

    val count get() = times.size

    /** The picture at or just before [ms] (null when there's none) */
    fun at(ms: Long): Bitmap? {
        if (times.isEmpty()) return null
        var lo = 0
        var hi = times.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (times[mid] <= ms) lo = mid else hi = mid - 1
        }
        decoded.get(lo)?.let { return it }
        return try { picture(lo) } catch (_: Exception) { null }?.also { decoded.put(lo, it) }
    }

    companion object {
        private val http by lazy { Api.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }
        private val EMBY_STREAM = Regex("""^(https?://.+)/Videos/([^/?]+)/stream[^?]*\?(.*)$""", RegexOption.IGNORE_CASE)

        /** The preview file's address for an Emby stream address, or null when it isn't one */
        fun embyBifUrl(streamUrl: String): String? {
            val m = EMBY_STREAM.find(streamUrl) ?: return null
            val key = m.groupValues[3].split('&').firstOrNull { it.startsWith("api_key=", true) } ?: return null
            return "${m.groupValues[1]}/Videos/${m.groupValues[2]}/index.bif?Width=320&$key"
        }

        /** True for a stream from our own media server (Emby or Jellyfin), which makes its own pictures */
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
                    // Jellyfin takes its token as ApiKey, Emby as api_key (see Emby.kt)
                    val jfKey = m.groupValues[3].split('&').firstOrNull { it.startsWith("ApiKey=") }?.substringAfter('=')
                    if (jfKey != null) jellyfin(m.groupValues[1], m.groupValues[2], params["mediasourceid"], jfKey)
                    else embyBifUrl(streamUrl)?.let { url -> fetch(url)?.let(::parse) }
                } catch (_: Exception) { null }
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

        private fun u32(b: ByteArray, at: Int): Long =
            (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
                ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)

        /**
         * BIF (Roku's format, which Emby serves): 8-byte magic, version, picture count, ms per time unit,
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
            return ScrubThumbs(times, "Emby") { n ->
                val start = offsets[n]
                val len = offsets[n + 1] - start
                if (start < 0 || len <= 0 || start + len > b.size) null else BitmapFactory.decodeByteArray(b, start, len)
            }
        }
    }
}
