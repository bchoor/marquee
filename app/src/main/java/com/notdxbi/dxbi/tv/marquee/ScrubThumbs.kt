package com.notdxbi.dxbi.tv.marquee

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Pictures for the timeline while scrubbing (Netflix-style), read once when playback starts and kept in memory only;
 * they're small downloads from our own server.
 * - Emby: the film's preview file (BIF: one small JPEG per step, made by Emby's "Video preview images").
 * - Jellyfin: its trickplay sheets (each a JPEG grid of pictures, 10 x 10 by default); one picture is cut out of
 *   its sheet when it's shown, so no whole sheet is ever decoded.
 */
abstract class ScrubThumbs {
    /** The picture at or just before [ms] (null when there's none) */
    abstract fun at(ms: Long): Bitmap?
    abstract val count: Int

    /** Emby's BIF: every picture's JPEG one after another in [data] */
    private class Bif(
        private val data: ByteArray,
        /** Each picture's time in the film, in ms, ascending */
        private val times: LongArray,
        /** Where each picture starts in [data]; one more entry than [times], for the end of the last */
        private val offsets: IntArray,
    ) : ScrubThumbs() {
        private val decoded = LruCache<Int, Bitmap>(12)
        override val count get() = times.size

        override fun at(ms: Long): Bitmap? {
            if (times.isEmpty()) return null
            var lo = 0
            var hi = times.size - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (times[mid] <= ms) lo = mid else hi = mid - 1
            }
            decoded.get(lo)?.let { return it }
            val start = offsets[lo]
            val len = offsets[lo + 1] - start
            if (start < 0 || len <= 0 || start + len > data.size) return null
            return BitmapFactory.decodeByteArray(data, start, len)?.also { decoded.put(lo, it) }
        }
    }

    /** Jellyfin's trickplay: picture i is at i x [interval] ms, in sheet i / (cols x rows), read left to right, top to bottom */
    private class Sheets(
        private val sheets: List<ByteArray>,
        override val count: Int,
        private val interval: Long,
        private val width: Int,
        private val height: Int,
        private val cols: Int,
        private val rows: Int,
    ) : ScrubThumbs() {
        private val decoded = LruCache<Int, Bitmap>(12)
        private val decoders = arrayOfNulls<BitmapRegionDecoder>(sheets.size)

        @Suppress("DEPRECATION")
        private fun decoder(i: Int): BitmapRegionDecoder? = decoders[i] ?: try {
            val b = sheets[i]
            (if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(b, 0, b.size) else BitmapRegionDecoder.newInstance(b, 0, b.size, false))
                ?.also { decoders[i] = it }
        } catch (_: Exception) { null }

        override fun at(ms: Long): Bitmap? {
            if (count <= 0 || interval <= 0) return null
            val i = (ms / interval).toInt().coerceIn(0, count - 1)
            decoded.get(i)?.let { return it }
            val perSheet = cols * rows
            val sheet = i / perSheet
            if (sheet >= sheets.size) return null
            val cell = i % perSheet
            val x = (cell % cols) * width
            val y = (cell / cols) * height
            val d = decoder(sheet) ?: return null
            val r = Rect(x, y, (x + width).coerceAtMost(d.width), (y + height).coerceAtMost(d.height))
            if (r.isEmpty) return null
            return try { d.decodeRegion(r, null)?.also { decoded.put(i, it) } } catch (_: Exception) { null }
        }
    }

    companion object {
        private val http by lazy { Api.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }
        private val STREAM = Regex("""^(https?://.+)/Videos/([^/?]+)/stream[^?]*\?(.*)$""", RegexOption.IGNORE_CASE)
        /** The picture width asked for (both servers make 320 by default) */
        private const val WIDTH = 320

        private fun param(query: String, name: String) =
            query.split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

        /** The preview file's address for an Emby stream address, or null when it isn't one */
        fun embyBifUrl(streamUrl: String): String? {
            val m = STREAM.find(streamUrl) ?: return null
            val key = param(m.groupValues[3], "api_key") ?: return null
            return "${m.groupValues[1]}/Videos/${m.groupValues[2]}/index.bif?Width=$WIDTH&api_key=$key"
        }

        private fun get(url: String): ByteArray? =
            http.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }

        /** The scrub pictures for this stream, or null when it has none (not our server's, or not made yet) */
        suspend fun load(streamUrl: String): ScrubThumbs? = withContext(Dispatchers.IO) {
            try {
                val m = STREAM.find(streamUrl) ?: return@withContext null
                val query = m.groupValues[3]
                // Marquee writes ApiKey into Jellyfin's stream addresses and api_key into Emby's (Emby.source)
                val jellyKey = param(query, "ApiKey")
                if (jellyKey != null) jellyfin(m.groupValues[1], m.groupValues[2], param(query, "MediaSourceId"), jellyKey)
                else embyBifUrl(streamUrl)?.let { get(it) }?.let(::parse)
            } catch (_: Exception) { null }
        }

        /** Jellyfin: the item's Trickplay field says how its sheets are laid out; then every sheet is read */
        private suspend fun jellyfin(server: String, item: String, source: String?, key: String): ScrubThumbs? {
            val info = get("$server/Items/$item?Fields=Trickplay&ApiKey=$key")?.let { JSONObject(String(it)) } ?: return null
            val all = info.optJSONObject("Trickplay") ?: return null
            val forSource = (source?.let { all.optJSONObject(it) } ?: all.keys().asSequence().firstOrNull()?.let { all.optJSONObject(it) }) ?: return null
            val t = forSource.optJSONObject("$WIDTH") ?: forSource.keys().asSequence().firstOrNull()?.let { forSource.optJSONObject(it) } ?: return null
            val width = t.optInt("Width")
            val height = t.optInt("Height")
            val cols = t.optInt("TileWidth")
            val rows = t.optInt("TileHeight")
            val count = t.optInt("ThumbnailCount")
            val interval = t.optLong("Interval")
            if (width <= 0 || height <= 0 || cols <= 0 || rows <= 0 || count <= 0 || interval <= 0) return null
            val n = (count + cols * rows - 1) / (cols * rows)
            val src = source?.let { "&MediaSourceId=$it" }.orEmpty()
            val sheets = coroutineScope {
                (0 until n).map { i -> async { get("$server/Videos/$item/Trickplay/$width/$i.jpg?ApiKey=$key$src") } }.awaitAll()
            }
            if (sheets.any { it == null }) return null
            return Sheets(sheets.filterNotNull(), count, interval, width, height, cols, rows)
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
            return Bif(b, times, offsets)
        }
    }
}
