@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package dev.icaruslab.marquee

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import timber.log.Timber
import dev.icaruslab.marquee.marquee.LogFile
import dev.icaruslab.marquee.marquee.MkvIndex
import dev.icaruslab.marquee.marquee.Ebml

/**
 * Fast start: a cold file answers its first bytes fast but can take 1 to 3 minutes to
 * answer a read far into it, the index at the end of a Matroska file (its Cues) included. So:
 * - the picture starts at once, without the index (R1): the file is read from the front, and a seek before the index
 *   lands by byte position, read on to the next cluster (R3);
 * - the index is read on its own thread by one patient request, and swaps in quietly: later seeks use it, nothing
 *   playing is touched (R2, R4);
 * - whichever comes first, the index or the first picture, decides how a resume starts (R9, R5): both start together
 *   ([start] as the player opens the file), see [PlayerActivity].
 * It serves every non-live film when Settings > Player > Fast start is on (a Matroska file may name its Cues only
 * through a second SeekHead, which Media3 does not follow).
 */
class FastIndex(http: OkHttpClient, private val url: String, private val headers: Map<String, String>) {
    /** Patient: a cold far read can take minutes, so no read timeout (a close cancels the calls instead) */
    // its own connections (as the scrub reader has), so the side reads never queue behind or share the player's
    private val patient = http.newBuilder().readTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
        .dispatcher(okhttp3.Dispatcher()).connectionPool(okhttp3.ConnectionPool(2, 30, java.util.concurrent.TimeUnit.SECONDS)).build()
    private val calls = java.util.concurrent.CopyOnWriteArrayList<Call>()
    @Volatile private var closed = false

    /** The file's own index (from its Cues): every seek uses it once it is in */
    @Volatile var exact: SeekMap? = null
        private set
    /** The front reader's own index (its Cues came before the clusters, or the file is not Matroska) */
    @Volatile var own = false
        private set
    /** Where the front reader's byte positions come from: the first cluster, the file's length and its duration */
    @Volatile private var start = -1L
    @Volatile private var length = -1L
    @Volatile private var durationUs = -1L

    /** The byte a seek to [timeMs] asks for before the index is in (the same guess the front reader makes); -1: no guess */
    fun byteFor(timeMs: Long): Long {
        val s = start; val l = length; val d = durationUs
        if (s < 0 || l <= 0 || d <= 0) return -1L
        val t = (timeMs * 1000).coerceIn(0, d)
        return if (t == 0L) s else s + ((l - s).toDouble() * t / d).toLong()
    }

    /** The film's final index is in ([own] or [exact]): until then every seek waits for its spot, and no scrub pictures are made */
    val ready get() = exact != null || own
    /** The index read ended with no index: the file has none (or it could not be found) */
    @Volatile var missing = false
        private set

    private val waiting = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** [f] runs once the index is in (on the loading thread), or now when it already is */
    fun whenIndexed(f: () -> Unit) { if (ready) f() else { waiting += f; if (ready && waiting.remove(f)) f() } }

    private fun indexed() { if (closed) return; val all = waiting.toList(); waiting.clear(); all.forEach { it() } }

    /** The byte a seek to [timeMs] reads first: the index's own when it is in, else the front reader's guess; -1 when neither */
    fun byteAt(timeMs: Long): Long = exact?.getSeekPoints(timeMs * 1000)?.first?.position ?: byteFor(timeMs)

    fun extractors(inner: ExtractorsFactory): ExtractorsFactory {
        if (inner is androidx.media3.extractor.DefaultExtractorsFactory) inner.setMatroskaExtractorFlags(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)
        return object : ExtractorsFactory by inner {
            override fun createExtractors(): Array<Extractor> = inner.createExtractors().map { Front(it) }.toTypedArray()
            override fun createExtractors(uri: android.net.Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
                inner.createExtractors(uri, responseHeaders).map { Front(it) }.toTypedArray()
        }
    }

    /** How many bytes [seconds] of the film take, on average (its length over its duration); one buffer when not known */
    fun bytesFor(seconds: Int): Long {
        val s = start; val l = length; val d = durationUs
        if (s < 0 || l <= 0 || d <= 0) return BUFFER
        return maxOf(BUFFER, ((l - s).toDouble() * seconds * 1_000_000 / d).toLong())
    }

    /**
     * One read from [byte] on its own thread; [onReady] runs (on that thread) once [want] bytes of the spot have come,
     * the spot ends, or the read fails: a server can answer a spot's first bytes at once and the rest only minutes later,
     * so the film plays on where it is until the spot holds enough to play. The bytes read are dropped as they come.
     */
    fun readAt(byte: Long, want: Long, onReady: () -> Unit) {
        val call = patient.newCall(request(byte))
        calls += call
        early = call
        firstWait = true
        val t = SystemClock.elapsedRealtime()
        log("early read sent at byte $byte, ready at $want bytes")
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: Call, e: java.io.IOException) {
                calls -= call; done(call)
                if (!closed && !call.isCanceled()) { step("early read failed after ${SystemClock.elapsedRealtime() - t} ms: ${e.javaClass.simpleName}"); onReady() }
            }
            override fun onResponse(call: Call, response: okhttp3.Response) {
                var got = 0L
                try {
                    response.use { r ->
                        val src = r.body?.source() ?: return
                        val buf = okio.Buffer()
                        var first = true
                        while (got < want && !closed && !call.isCanceled()) {
                            val n = src.read(buf, BUFFER)
                            if (n < 0) break
                            if (first) { first = false; firstWait = false; step("spot: first bytes after ${SystemClock.elapsedRealtime() - t} ms (${r.request.url.host})") }
                            got += n
                            buf.clear()
                        }
                    }
                } catch (e: java.io.IOException) {
                    if (closed || call.isCanceled()) return
                    step("early read broke after $got bytes: ${e.javaClass.simpleName}")
                } finally { calls -= call; done(call) }
                if (closed || call.isCanceled()) return
                step("spot: $got bytes in after ${SystemClock.elapsedRealtime() - t} ms")
                onReady()
            }
        })
    }

    @Volatile private var early: Call? = null
    private fun done(call: Call) { if (early === call) { early = null; firstWait = false } }
    /** The early read waits for its spot's first bytes: the index read steps aside until then (it reads on beside the rest) */
    @Volatile private var firstWait = false

    /** The player is waiting for data (after the first picture): the side reads step aside until it plays again */
    @Volatile var hold = false

    /** The index read pauses here while the player waits for data, and while the early read waits for its first bytes */
    private fun gate() { while (!closed && (hold || firstWait)) Thread.sleep(100) }

    /** The resume's jump is off: its early read stops (the index read goes on) */
    fun cancelEarly() { early?.let { it.cancel(); calls -= it }; early = null; firstWait = false }

    fun close() { closed = true; waiting.clear(); calls.forEach { it.cancel() }; calls.clear() }

    /** Where the link's redirects end (the file on whichever server holds it), once a read has followed them: later reads go straight there */
    @Volatile private var direct: okhttp3.HttpUrl? = null

    private fun request(from: Long): Request {
        val b = Request.Builder().url(direct ?: url.toHttpUrl()).header("Range", "bytes=$from-")
        for ((k, v) in headers) b.header(k, v)
        return b.build()
    }

    // ---- the index, on its own thread ----

    /**
     * The file's index, read by Media3's own Matroska reader (nothing parsed here): it reads the front of the file,
     * says where the Cues are, and reads them from there. The front is the part the player has just read (warm);
     * the Cues are the one patient request.
     */
    /** The race starts with playback: the index read goes out as the player opens the file (R9) */
    fun start() = readIndex(C.LENGTH_UNSET.toLong())

    private fun readIndex(length: Long) {
        kotlin.concurrent.thread(name = "marquee-fast-index") {
            val t = SystemClock.elapsedRealtime()
            try {
                val reader = MatroskaExtractor(androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED)
                var found: SeekMap? = null
                reader.init(object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput = DiscardingTrackOutput()
                    override fun endTracks() = Unit
                    override fun seekMap(seekMap: SeekMap) { found = seekMap }
                })
                val holder = PositionHolder()
                var at = 0L
                // each spot read once: a file that points back where it was read stops here
                val visited = mutableSetOf<Long>()
                while (!closed && visited.add(at)) {
                    gate()
                    val call = patient.newCall(request(at)); calls += call
                    val seekTo = call.execute().use { r ->
                        if (r.isSuccessful) direct = r.request.url
                        val src = r.body?.source() ?: throw java.io.IOException("no body (${r.code})")
                        val from = at
                        val input = DefaultExtractorInput(DataReader { b, o, n -> gate(); src.read(b, o, n).let { if (it < 0) C.RESULT_END_OF_INPUT else it } }, from, length)
                        var next = -1L
                        while (!closed) {
                            val res = reader.read(input, holder)
                            if (found != null) break
                            if (res == Extractor.RESULT_SEEK) { next = holder.position; break }
                            if (res == Extractor.RESULT_END_OF_INPUT) break
                        }
                        next
                    }
                    calls -= call
                    val map = found
                    if (map != null) {
                        if (map.isSeekable) { exact = map; step("index in after ${SystemClock.elapsedRealtime() - t} ms"); indexed() }
                        // no direct Cues pointer: the SeekHead may name a second one that names them (MkvIndex)
                        else if (!chained(t) && !closed) { missing = true; log("the file has no index: seeks stay by byte position") }
                        return@thread
                    }
                    if (seekTo < 0) { missing = true; log("the index was not found: seeks stay by byte position"); return@thread }
                    log("index: its Cues are at byte $seekTo")
                    at = seekTo
                }
                if (!closed) { missing = true; log("the index pointed back to a spot already read: seeks stay by byte position") }
            } catch (e: Exception) { if (!closed) log("index read failed after ${SystemClock.elapsedRealtime() - t} ms: ${e.javaClass.simpleName}") }
        }
    }

    /**
     * The index through a second SeekHead (MkvIndex): the front names a SeekHead at the file's end, which names the Cues.
     * Read in three patient requests (the front, warm; the second SeekHead; the Cues), built as Media3 builds its own.
     */
    private fun chained(t: Long): Boolean = try {
        val f = bytes(0, FRONT)?.let { MkvIndex.front(it) }
        val second = f?.seek?.get(MkvIndex.SEEK_HEAD)
        if (f == null || second == null || MkvIndex.CUES in f.seek) false else {
            log("index: the SeekHead names a second one at byte $second")
            val sh = element(second, 4 shl 10, 1 shl 20)
            val cuesAt = sh?.let { b -> Ebml(b).let { x -> if (x.head(0) && x.id == MkvIndex.SEEK_HEAD) MkvIndex.seekEntries(b, x.data, b.size, f.segData)[MkvIndex.CUES] else null } }
            if (cuesAt == null) false else {
                log("index: its Cues are at byte $cuesAt (named by the second SeekHead)")
                val map = element(cuesAt, 256 shl 10, 32 shl 20)?.let { MkvIndex.seekMap(it, f, fileLength) }
                if (map == null || closed) false else { exact = map; step("index in after ${SystemClock.elapsedRealtime() - t} ms"); indexed(); true }
            }
        }
    } catch (e: Exception) { if (!closed) log("second SeekHead read failed: ${e.javaClass.simpleName}"); false }

    /** The file's length, from the last ranged answer's Content-Range (-1: not seen) */
    @Volatile private var fileLength = -1L

    /** Up to [n] bytes from [from] (fewer at the file's end); null when closed */
    private fun bytes(from: Long, n: Int): ByteArray? {
        gate()
        if (closed) return null
        val call = patient.newCall(request(from)); calls += call
        try {
            call.execute().use { r ->
                if (from > 0 && r.code != 206) throw java.io.IOException("no range (${r.code})")
                r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()?.let { fileLength = it }
                val src = r.body?.source() ?: throw java.io.IOException("no body (${r.code})")
                val buf = okio.Buffer()
                while (buf.size < n && !closed) { gate(); if (src.read(buf, n - buf.size) < 0) break }
                return if (closed) null else buf.readByteArray(minOf(buf.size, n.toLong()))
            }
        } finally { calls -= call }
    }

    /** The whole element at [at] ([guess]: its likely size, [cap]: the most it may be); null when it is not all there */
    private fun element(at: Long, guess: Int, cap: Int): ByteArray? {
        var b = bytes(at, guess) ?: return null
        val x = Ebml(b)
        if (!x.head(0) || x.size < 0) return null
        val total = x.data + x.size
        if (total > cap) return null
        if (total > b.size) b += bytes(at + b.size, (total - b.size).toInt()) ?: return null
        return if (b.size < total) null else b.copyOf(total.toInt())
    }

    // ---- the front reader ----

    /** Playback's reader: Matroska read from the front; until the index is in, its seeks land by byte position */
    private inner class Front(private val inner: Extractor) : Extractor by inner {
        private var input: ExtractorInput? = null
        /** A byte position this reader guessed: the seek there is read on to the next cluster */
        @Volatile private var guessed = -1L
        private var resync = false

        override fun init(output: ExtractorOutput) = inner.init(object : ExtractorOutput by output {
            override fun seekMap(seekMap: SeekMap) {
                val len = input?.length ?: C.LENGTH_UNSET.toLong()
                val start = input?.position ?: 0L
                val dur = seekMap.durationUs
                if (seekMap.isSeekable || inner !is MatroskaExtractor || len <= 0 || dur == C.TIME_UNSET || dur <= 0) {
                    if (seekMap.isSeekable) { own = true; log("the file's own index came with its front"); indexed() }
                    output.seekMap(seekMap); return
                }
                this@FastIndex.start = start; this@FastIndex.length = len; this@FastIndex.durationUs = dur
                log("playing from the front; the index is read on its own (${len / 1_000_000} MB)")
                output.seekMap(object : SeekMap {
                    override fun isSeekable() = true
                    override fun getDurationUs() = dur
                    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                        exact?.let { return it.getSeekPoints(timeUs) }
                        val t = timeUs.coerceIn(0, dur)
                        val byte = byteFor(t / 1000).takeIf { it >= 0 } ?: start
                        if (t > 0) guessed = byte
                        return SeekMap.SeekPoints(SeekPoint(t, byte))
                    }
                })
            }
        })

        override fun seek(position: Long, timeUs: Long) {
            inner.seek(position, timeUs)
            resync = position > 0 && timeUs > 0 && position == guessed
        }

        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
            this.input = input
            if (resync) {
                // a guessed byte lands inside a cluster: read on to the next Cluster's ID (1F 43 B6 75), in the same request.
                // Bytes before it are skipped as they are looked at, so nothing piles up however far it is
                val buf = ByteArray(BUFFER.toInt())
                while (true) {
                    val n = input.peek(buf, 0, buf.size)
                    if (n == C.RESULT_END_OF_INPUT) return Extractor.RESULT_END_OF_INPUT
                    var at = -1
                    for (i in 0..n - CLUSTER.size) if (buf[i] == CLUSTER[0] && buf[i + 1] == CLUSTER[1] && buf[i + 2] == CLUSTER[2] && buf[i + 3] == CLUSTER[3]) { at = i; break }
                    input.resetPeekPosition()
                    if (at >= 0) {
                        input.skipFully(at)
                        resync = false
                        inner.seek(input.position, 0)
                        break
                    }
                    // keep the last 3 bytes: an ID may straddle two looks
                    input.skipFully(maxOf(1, n - (CLUSTER.size - 1)))
                }
            }
            return inner.read(input, seekPosition)
        }
    }

    companion object {
        const val TAG = "MarqueeFast"
        private const val BUFFER = 65_536L
        /** How much of the file's front holds its SeekHead and Info (they come before the first cluster) */
        private const val FRONT = 256 shl 10
        private val CLUSTER = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75)
        /** Debug builds: what happened, for the emulator checks (byte positions and hosts, never addresses) */
        fun log(s: String) { if (LogFile.debugLogging) Timber.tag(TAG).d(s) }
        /** Every build: the resume's and the index's steps (byte positions, times and hosts, never addresses) */
        fun step(s: String) = Timber.tag(TAG).i(s)
    }
}
