package dev.icaruslab.marquee.marquee

import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

/** One chapter as the file names it: where it starts (ms) and its name ("" when the file gives none) */
data class Chapter(val startMs: Long, val name: String)

/**
 * A film's chapters, read from the file itself (an MKV's Chapters element), so every source that hands over a file has
 * them, whatever it is. Only the file's first bytes are read, plus the Chapters element where its SeekHead says it is.
 * The first edition that is not hidden is used; hidden and disabled chapters are left out. Nothing is guessed: a file
 * that names no chapters has none.
 */
object FileChapters {
    private const val TAG = "MarqueeChapters"
    private const val CHAPTERS = 0x1043_A770
    private const val CLUSTER = 0x1F43_B675
    private const val EDITION = 0x45B9
    private const val EDITION_HIDDEN = 0x45BD
    private const val ATOM = 0xB6
    private const val START = 0x91
    private const val HIDDEN = 0x98
    private const val ENABLED = 0x4598
    private const val DISPLAY = 0x80
    private const val STRING = 0x85
    /** The first bytes hold the EBML header, the SeekHead, and often the Chapters too */
    private const val FRONT = 64 shl 10
    /** A Chapters element past this is not read (a few KB is usual; 50 chapters with names is well under) */
    private const val MOST = 1 shl 20

    /** Its own client, as the player's: no cache, no Marquee headers; a link's own login handled by UrlLogin */
    private val http by lazy { UrlLogin.on(OkHttpClient.Builder()).connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).followRedirects(true).build() }

    /** [url]'s chapters, in order; empty when the file names none or is not an MKV. Blocking: call off the main thread */
    fun read(url: String): List<Chapter> {
        val host = android.net.Uri.parse(url).host.orEmpty()
        val t = android.os.SystemClock.elapsedRealtime()
        return try {
            val head = range(url, 0, FRONT) ?: return emptyList()
            val front = MkvIndex.front(head) ?: return emptyList()
            // in the front, before the first Cluster, or where the SeekHead says
            var found: List<Chapter>? = null
            var past = false
            Ebml(head).each(front.segData.toInt(), head.size) { id, data, end ->
                if (id == CLUSTER) past = true
                if (!past && found == null && id == CHAPTERS && end <= head.size) found = parse(head, data, end.toInt())
            }
            val pos = front.seek[CHAPTERS]
            if (found == null && pos != null && pos > 0) {
                // the element's header first (at most 12 bytes), then exactly its payload
                val h = range(url, pos, 12)
                val e = h?.let { Ebml(it) }
                if (e != null && e.head(0) && e.id == CHAPTERS && e.size in 1..MOST.toLong()) {
                    val body = range(url, pos + e.data, e.size.toInt())
                    if (body != null) found = parse(body, 0, body.size)
                }
            }
            val out = found.orEmpty()
            Timber.tag(TAG).i("%d chapters, read in %d ms (%s)", out.size, android.os.SystemClock.elapsedRealtime() - t, host)
            out
        } catch (e: Exception) {
            Timber.tag(TAG).i("chapters read failed: %s (%s)", e.javaClass.simpleName, host)
            emptyList()
        }
    }

    /** The Chapters payload [a, z) of [b]: the first edition not hidden that has chapters */
    fun parse(b: ByteArray, a: Int, z: Int): List<Chapter> {
        val e = Ebml(b)
        var out: List<Chapter> = emptyList()
        e.each(a, z) { id, data, end ->
            if (id != EDITION || out.isNotEmpty() || end > b.size) return@each
            var hidden = false
            val list = ArrayList<Chapter>()
            Ebml(b).each(data, end.toInt()) { cid, cdata, cend ->
                when (cid) {
                    EDITION_HIDDEN -> hidden = Ebml(b).uint(cdata, cend) == 1L
                    ATOM -> atom(b, cdata, cend.toInt())?.let { list += it }
                }
            }
            if (!hidden && list.isNotEmpty()) out = list.sortedBy { it.startMs }.distinctBy { it.startMs }
        }
        return out
    }

    private fun atom(b: ByteArray, a: Int, z: Int): Chapter? {
        var start = -1L
        var name = ""
        var shown = true
        Ebml(b).each(a, z) { id, data, end ->
            when (id) {
                START -> start = Ebml(b).uint(data, end) / 1_000_000
                HIDDEN -> if (Ebml(b).uint(data, end) == 1L) shown = false
                ENABLED -> if (Ebml(b).uint(data, end) == 0L) shown = false
                DISPLAY -> if (name.isEmpty()) Ebml(b).each(data, end.toInt()) { did, ddata, dend ->
                    if (did == STRING && name.isEmpty() && dend <= b.size) name = String(b, ddata, (dend - ddata).toInt(), Charsets.UTF_8).trim()
                }
            }
        }
        return if (shown && start >= 0) Chapter(start, name) else null
    }

    /** Bytes [from, from + count) of [url], or null when the server sends none */
    private fun range(url: String, from: Long, count: Int): ByteArray? {
        val req = Request.Builder().url(url).header("Range", "bytes=$from-${from + count - 1}").build()
        return http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val src = r.body?.source() ?: return null
            val buf = okio.Buffer()
            // a server that ignores Range sends the whole file from byte 0: only a reply from byte 0 can be used then
            if (r.code != 206 && from != 0L) return null
            while (buf.size < count) if (src.read(buf, count - buf.size) < 0) break
            buf.readByteArray(minOf(buf.size, count.toLong()))
        }
    }
}
