@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package dev.icaruslab.marquee.marquee

import androidx.media3.extractor.ChunkIndex
import androidx.media3.extractor.SeekMap

/**
 * An MKV's index, for files whose first SeekHead names a second SeekHead, and only that one names the Cues
 * (proven 2026-12-08 on a replay file: the second SeekHead sat 364 bytes before the end, the Cues just before it).
 * Media3's Matroska reader (1.5.1) and ScrubMaker followed only a direct Cues pointer, so such files read as having no
 * index ("None in file", no scrub pictures). Nothing here changes what the file says: it reads one more pointer.
 */
internal object MkvIndex {
    const val SEEK_HEAD = 0x114D_9B74
    const val CUES = 0x1C53_BB6B
    private const val INFO = 0x1549_A966
    private const val TRACKS = 0x1654_AE6B
    private const val CLUSTER = 0x1F43_B675

    /** The places a SeekHead's payload [a, z) in [b] names: element ID to absolute byte ([segData] + its SeekPosition) */
    fun seekEntries(b: ByteArray, a: Int, z: Int, segData: Long): Map<Int, Long> {
        val out = HashMap<Int, Long>()
        Ebml(b).each(a, z) { sid, sdata, send ->
            if (sid == 0x4DBB && send <= b.size) {
                var kid = 0
                var pos = -1L
                Ebml(b).each(sdata, send.toInt()) { fid, fdata, fend ->
                    when (fid) {
                        0x53AB -> kid = Ebml(b).uint(fdata, fend).toInt()
                        0x53AC -> pos = Ebml(b).uint(fdata, fend)
                    }
                }
                if (kid != 0 && pos >= 0 && kid !in out) out[kid] = segData + pos
            }
        }
        return out
    }

    /** The file's front: where the Segment's payload starts, its size (-1: unknown), the first SeekHead's places, Info's timescale and duration (-1: none) */
    class Front(val segData: Long, val segSize: Long, val seek: Map<Int, Long>, val scaleNs: Long, val durationUs: Long,
        /** Each audio track's language as the file states it (LanguageIETF, else Language), in track order; "und" and unstated left out */
        val audioLangs: List<String> = emptyList())

    /** [head]: the file's first bytes (from byte 0); null when it is not an MKV */
    fun front(head: ByteArray): Front? {
        val e = Ebml(head)
        if (!e.head(0) || e.id != 0x1A45_DFA3 || e.size < 0) return null
        if (!e.head((e.data + e.size).toInt()) || e.id != 0x1853_8067) return null
        val segData = e.data
        val segSize = e.size
        val seek = HashMap<Int, Long>()
        var scale = 1_000_000L
        var duration = -1.0
        var past = false
        val langs = ArrayList<String>()
        Ebml(head).each(segData, head.size) { id, data, end ->
            if (id == CLUSTER) past = true
            if (!past && end <= head.size) when (id) {
                SEEK_HEAD -> if (seek.isEmpty()) seek.putAll(seekEntries(head, data, end.toInt(), segData.toLong()))
                INFO -> Ebml(head).each(data, end.toInt()) { iid, idata, iend ->
                    when (iid) {
                        0x2AD7B1 -> scale = Ebml(head).uint(idata, iend).takeIf { it > 0 } ?: scale
                        0x4489 -> duration = Ebml(head).float(idata, iend)
                    }
                }
                TRACKS -> Ebml(head).each(data, end.toInt()) { tid, tdata, tend ->
                    if (tid == 0xAE && tend <= head.size) {
                        var type = 0L
                        var lang = ""
                        var ietf = ""
                        Ebml(head).each(tdata, tend.toInt()) { fid, fdata, fend ->
                            when (fid) {
                                0x83 -> type = Ebml(head).uint(fdata, fend)
                                0x22B59C -> lang = String(head, fdata, (fend - fdata).toInt(), Charsets.US_ASCII).trimEnd('\u0000')
                                0x22B59D -> ietf = String(head, fdata, (fend - fdata).toInt(), Charsets.US_ASCII).trimEnd('\u0000')
                            }
                        }
                        val l = ietf.ifEmpty { lang }
                        if (type == 2L && l.isNotEmpty() && !l.equals("und", true)) langs += l
                    }
                }
            }
        }
        val durUs = if (duration > 0) (duration * scale / 1000).toLong() else -1L
        return Front(segData.toLong(), segSize, seek, scale, durUs, langs)
    }

    /** Where the first Cluster starts and what the file names only after it: [fetch] (element ID, absolute byte or -1), [chain] a second SeekHead's byte or -1 */
    class Plan(val segData: Long, val clusterPos: Long, val fetch: List<Pair<Int, Long>>, val chain: Long)

    /**
     * A Matroska reader needs Info and Tracks before the first Cluster. Some files keep them after it and name them in
     * the SeekHead (proven 2026-12-11: a ripped episode with Tracks in the last 5 KB, so Media3 read all 892 MB to find them).
     * [head] (the file's first bytes): the plan to read each such element from where the SeekHead says; null when nothing is out of place.
     */
    fun plan(head: ByteArray): Plan? {
        val e = Ebml(head)
        if (!e.head(0) || e.id != 0x1A45_DFA3 || e.size < 0) return null
        if (!e.head((e.data + e.size).toInt()) || e.id != 0x1853_8067) return null
        val segData = e.data.toLong()
        val seek = HashMap<Int, Long>()
        val seen = HashSet<Int>()
        var cluster = -1L
        val w = Ebml(head)
        w.each(e.data, head.size) { id, data, end ->
            if (cluster >= 0) return@each
            if (id == CLUSTER) cluster = w.at.toLong()
            else if (id == SEEK_HEAD && end <= head.size) { if (seek.isEmpty()) seek.putAll(seekEntries(head, data, end.toInt(), segData)) }
            else seen += id
        }
        if (cluster < 0) return null
        val need = listOf(INFO, TRACKS).filter { it !in seen }
        if (need.isEmpty()) return null
        val chain = seek[SEEK_HEAD] ?: -1L
        if (need.any { it !in seek } && chain < 0) return null
        return Plan(segData, cluster, need.map { it to (seek[it] ?: -1L) }, chain)
    }

    /**
     * The Cues element [cues] (whole, from its ID) as the same seek map Media3 builds from them
     * (MatroskaExtractor.buildSeekMap, 1.5.1: each CuePoint's time and its first cluster position); null when unusable.
     * [fileLength] stands in for the Segment's end when its size is unknown.
     */
    fun seekMap(cues: ByteArray, f: Front, fileLength: Long): SeekMap? {
        val x = Ebml(cues)
        if (!x.head(0) || x.id != CUES || f.durationUs <= 0) return null
        val times = ArrayList<Long>()
        val offsets = ArrayList<Long>()
        x.each(x.data, cues.size) { id, data, end ->
            if (id == 0xBB && end <= cues.size) {
                var t = -1L
                var c = -1L
                Ebml(cues).each(data, end.toInt()) { fid, fdata, fend ->
                    when (fid) {
                        0xB3 -> t = Ebml(cues).uint(fdata, fend)
                        0xB7 -> if (c < 0) Ebml(cues).each(fdata, fend.toInt()) { gid, gdata, gend -> if (gid == 0xF1 && c < 0) c = Ebml(cues).uint(gdata, gend) }
                    }
                }
                if (t >= 0 && c >= 0) { times += t * f.scaleNs / 1000; offsets += f.segData + c }
            }
        }
        if (times.isEmpty()) return null
        val segEnd = if (f.segSize >= 0) f.segData + f.segSize else fileLength
        if (segEnd <= 0) return null
        var last = times.size - 1
        while (last > 0 && times[last] > f.durationUs) last--
        val n = last + 1
        val sizes = IntArray(n)
        val durations = LongArray(n)
        for (i in 0 until n - 1) { sizes[i] = (offsets[i + 1] - offsets[i]).toInt(); durations[i] = times[i + 1] - times[i] }
        sizes[last] = (segEnd - offsets[last]).toInt()
        durations[last] = f.durationUs - times[last]
        return ChunkIndex(sizes, offsets.subList(0, n).toLongArray(), durations, times.subList(0, n).toLongArray())
    }
}

/** Walks EBML elements in a byte array */
internal class Ebml(val b: ByteArray) {
    /** The element read last: where it starts, its ID, its payload's size and start */
    var at = 0
    var id = 0
    var size = 0L
    var data = 0

    private fun lengthOf(first: Int): Int {
        var n = 1
        var mask = 0x80
        while (n <= 8 && first and mask == 0) { n++; mask = mask shr 1 }
        return if (n > 8) 0 else n
    }

    /** Reads the element header at [p] into [id], [size] (-1: unknown) and [data]; false when it isn't all there */
    fun head(p: Int): Boolean {
        if (p < 0 || p >= b.size) return false
        val n = lengthOf(b[p].toInt() and 0xFF)
        if (n == 0 || n > 4 || p + n >= b.size) return false
        var v = 0
        for (i in 0 until n) v = (v shl 8) or (b[p + i].toInt() and 0xFF)
        val q = p + n
        val first = b[q].toInt() and 0xFF
        val m = lengthOf(first)
        if (m == 0 || q + m > b.size) return false
        var s = (first and (0xFF shr m)).toLong()
        var ones = s == (0xFF shr m).toLong()
        for (i in 1 until m) {
            val x = b[q + i].toInt() and 0xFF
            s = (s shl 8) or x.toLong()
            if (x != 0xFF) ones = false
        }
        at = p
        id = v
        size = if (ones) -1 else s
        data = q + m
        return true
    }

    /** Each element in [a, z): its id, where its payload starts and where it ends (past the array when it's cut short) */
    inline fun each(a: Int, z: Int, f: (id: Int, data: Int, end: Long) -> Unit) {
        var p = a
        while (p < z && head(p)) {
            val end = if (size < 0) z.toLong() else data + size
            f(id, data, end)
            if (end <= p || end > Int.MAX_VALUE) break
            p = end.toInt()
        }
    }

    fun uint(data: Int, end: Long): Long {
        var v = 0L
        for (i in data until minOf(end, b.size.toLong()).toInt()) v = (v shl 8) or (b[i].toLong() and 0xFF)
        return v
    }

    fun float(data: Int, end: Long): Double = when (end - data) {
        4L -> java.lang.Float.intBitsToFloat(uint(data, end).toInt()).toDouble()
        8L -> java.lang.Double.longBitsToDouble(uint(data, end))
        else -> 0.0
    }
}

