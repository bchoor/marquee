package com.notdxbi.dxbi.tv.marquee

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Pictures for the timeline while scrubbing (Netflix-style).
 * Emby: the film's preview file (BIF: one small JPEG a minute, made by Emby's "Video preview images"),
 * read once when playback starts and kept in memory only; it's one small download from our own server.
 */
class ScrubThumbs private constructor(
    private val data: ByteArray,
    /** Each picture's time in the film, in ms, ascending */
    private val times: LongArray,
    /** Where each picture starts in [data]; one more entry than [times], for the end of the last */
    private val offsets: IntArray,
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
        val start = offsets[lo]
        val len = offsets[lo + 1] - start
        if (start < 0 || len <= 0 || start + len > data.size) return null
        return BitmapFactory.decodeByteArray(data, start, len)?.also { decoded.put(lo, it) }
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

        /** The scrub pictures for this stream, or null when it has none (not Emby, or not made yet) */
        suspend fun load(streamUrl: String): ScrubThumbs? {
            val url = embyBifUrl(streamUrl) ?: return null
            return withContext(Dispatchers.IO) {
                try {
                    http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        if (!r.isSuccessful) null else parse(r.body?.bytes() ?: return@use null)
                    }
                } catch (_: Exception) { null }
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
            return ScrubThumbs(b, times, offsets)
        }
    }
}
