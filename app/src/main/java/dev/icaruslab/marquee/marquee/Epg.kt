package dev.icaruslab.marquee.marquee

import kotlinx.coroutines.launch
import android.content.Context
import android.util.Xml
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.text.SimpleDateFormat
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import timber.log.Timber

/**
 * What's on now and next for Live TV, from the free playlist's own guide (XMLTV, gzipped).
 * Only the programmes around now are kept (a few per channel), never the whole guide.
 */
object Epg {
    /** Background reads (playlist, guide, server and probe checks) run here, not on raw threads, so they can be cancelled */
    private val work = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** The channel guide (XMLTV): one pasted in Settings, else the build's own (none in the Play build) */
    val URL: String get() = Prefs.text("live_epg")
    private const val MAX_AGE_MS = 8 * 60 * 60 * 1000L

    /** A programme; [icon] is its own picture when the guide gives one, else "" */
    class Prog(val title: String, val sub: String, val start: Long, val stop: Long, val icon: String = "") {
        /** The share of it already aired at [t], 0 to 1 */
        fun elapsed(t: Long = System.currentTimeMillis()) = if (stop <= start) 0f else ((t - start).toFloat() / (stop - start)).coerceIn(0f, 1f)
    }

    @Volatile private var byChannel: Map<String, List<Prog>> = emptyMap()
    /** Each channel's own picture from the guide (XMLTV <channel><icon src>), by channel id */
    @Volatile private var icons: Map<String, String> = emptyMap()

    /** The guide's picture for a channel (by its tvg-id), or "" */
    fun icon(tvgId: String) = icons[tvgId].orEmpty()
    @Volatile private var keptUntil = 0L

    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private fun cache(ctx: Context) = File(ctx.filesDir, "live-epg.xml.gz")

    /** Now and next on a channel (by its tvg-id), or nulls when the guide has nothing */
    fun nowNext(tvgId: String): Pair<Prog?, Prog?> {
        val list = byChannel[tvgId] ?: return null to null
        val t = System.currentTimeMillis()
        val i = list.indexOfFirst { it.start <= t && t < it.stop }
        if (i < 0) return null to list.firstOrNull { it.start > t }
        return list[i] to list.getOrNull(i + 1)
    }

    /** True once a guide has been read */
    val ready get() = byChannel.isNotEmpty()

    /** A channel's programmes that overlap from..to */
    fun around(tvgId: String, from: Long, to: Long): List<Prog> = byChannel[tvgId]?.filter { it.stop > from && it.start < to }.orEmpty()

    /** How many channels the guide covers */
    val channelCount get() = byChannel.size

    /** When the guide kept on the TV was last downloaded (0: never) */
    fun updatedAt(ctx: Context) = cache(ctx).takeIf { it.exists() }?.lastModified() ?: 0L

    /** Reads the guide kept on the TV, refreshes it when older than 8 h (or now, [force]), then calls done on the main thread */
    fun load(ctx: Context, force: Boolean = false, done: () -> Unit) {
        val file = cache(ctx)
        work.launch { reading.withLock {
            val before = file.lastModified()
            try {
                val stale = force || !file.exists() || System.currentTimeMillis() - file.lastModified() > MAX_AGE_MS
                if (stale) {
                    http.newCall(Request.Builder().url(URL).build()).execute().use { r ->
                        val body = r.body
                        if (r.isSuccessful && body != null) {
                            val tmp = File(file.path + ".part")
                            tmp.outputStream().use { body.byteStream().copyTo(it) }
                            tmp.renameTo(file)
                        }
                    }
                }
            } catch (err: Exception) { LogFile.failed("Epg.load", err) } // why: the guide download failed; the copy kept on the TV stays
            if (LogFile.debugLogging && force) Timber.tag("MarqueeLive").d("guide refreshed: ${file.lastModified() != before}")
            if (file.exists() && (byChannel.isEmpty() || System.currentTimeMillis() > keptUntil || (force && file.lastModified() != before))) {
                try { parse(file) } catch (err: Exception) { LogFile.failed("Epg.load", err) } // why: an unreadable guide leaves the last good one
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { done() }
        } }
    }

    /** One load at a time: two would write the same download, and [fmt] can't be shared between threads */
    private val reading = Mutex()
    private val fmt = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)

    private fun time(s: String?): Long = if (s == null) 0 else try { fmt.parse(s.trim())?.time ?: 0 } catch (err: Exception) { LogFile.failed("Epg.time", err); 0 } // why: an unreadable value reads as the default

    /** Streams the file and keeps only programmes from 1 h ago to 12 h ahead */
    private fun parse(file: File) {
        val now = System.currentTimeMillis()
        val from = now - 60 * 60 * 1000L
        val to = now + 12 * 60 * 60 * 1000L
        val out = HashMap<String, MutableList<Prog>>()
        val pics = HashMap<String, String>()
        GZIPInputStream(file.inputStream().buffered()).use { input ->
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(input, "UTF-8")
            var ch: String? = null; var start = 0L; var stop = 0L; var title = ""; var sub = ""; var icon = ""
            // the <channel> being read (its <icon> is the channel's picture)
            var channel: String? = null
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) when (p.name) {
                    "channel" -> channel = p.getAttributeValue(null, "id")
                    "icon" -> p.getAttributeValue(null, "src")?.trim()?.takeIf { it.startsWith("http") }?.let { src ->
                        val c = channel
                        if (c != null) pics.putIfAbsent(c, src) else if (ch != null && icon.isEmpty()) icon = src
                    }
                    "programme" -> {
                        start = time(p.getAttributeValue(null, "start")); stop = time(p.getAttributeValue(null, "stop"))
                        ch = if (stop > from && start < to) p.getAttributeValue(null, "channel") else null
                        title = ""; sub = ""; icon = ""
                    }
                    "title" -> if (ch != null && title.isEmpty()) title = p.nextText().trim()
                    "sub-title" -> if (ch != null && sub.isEmpty()) sub = p.nextText().trim()
                } else if (ev == XmlPullParser.END_TAG && p.name == "channel") channel = null
                else if (ev == XmlPullParser.END_TAG && p.name == "programme") {
                    val c = ch
                    if (c != null && title.isNotEmpty()) out.getOrPut(c) { ArrayList() }.add(Prog(title, sub, start, stop, icon))
                    ch = null
                }
                ev = p.next()
            }
        }
        out.values.forEach { it.sortBy { p -> p.start } }
        byChannel = out
        icons = pics
        keptUntil = now + 6 * 60 * 60 * 1000L
    }

    fun clock(ms: Long): String = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))
}
